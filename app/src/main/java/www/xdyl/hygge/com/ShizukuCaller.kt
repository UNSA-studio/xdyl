package www.xdyl.hygge.com

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException

/**
 * 所有 Shizuku 相关逻辑集中在这里。
 *
 * 设计：
 *  - 只使用 Shizuku 的公开权限 API + IShizukuService.newProcess 执行固定 shell 命令。
 *  - 不引入 AIDL / UserService，不修改更新事务。
 *  - Android 11 以下默认不使用 Shizuku，除非用户在设置页手动开启。
 *  - 文件浏览器本身固定以 /storage/emulated/0 为根，返回上级按钮在根目录灰掉，因此这里不再做路径白名单。
 */
object ShizukuCaller {

    const val MANAGER = "moe.shizuku.privileged.api"
    private const val PREF_ENABLED = "shizuku_enabled"
    private const val REQUEST_CODE = 21507

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var binderReady = false
    private var pending = false
    private var denied = false

    enum class State(val message: String) {
        OFF("未开启"),
        OFFLINE("Shizuku 未运行"),
        OLD("请升级 Shizuku 至 13 或更高版本"),
        ASK("未授权，开启后将请求权限"),
        ASKING("等待 Shizuku 授权…"),
        DENIED("未获授权，请在 Shizuku 中允许本应用"),
        READY("已授权")
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)

    fun initialize(context: Context) {
        Shizuku.addBinderReceivedListenerSticky {
            binderReady = true
            denied = false
            notifyChanged()
        }
        Shizuku.addBinderDeadListener {
            binderReady = false
            pending = false
            notifyChanged()
        }
        Shizuku.addRequestPermissionResultListener { code, result ->
            if (code == REQUEST_CODE && pending) {
                pending = false
                denied = result != PackageManager.PERMISSION_GRANTED
                prefs(context).edit().putBoolean(PREF_ENABLED, !denied).apply()
                notifyChanged()
            }
        }
    }

    fun observe(listener: () -> Unit) { listeners.add(listener) }
    fun remove(listener: () -> Unit) { listeners.remove(listener) }
    private fun notifyChanged() = main.post { listeners.toList().forEach { it() } }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(PREF_ENABLED, false)

    /** Android 11 以下默认不启用，除非用户手动打开。 */
    fun canUse(context: Context): Boolean = isEnabled(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun state(context: Context): State = try {
        when {
            !binderReady || !Shizuku.pingBinder() -> State.OFFLINE
            Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> State.OLD
            pending -> State.ASKING
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                if (isEnabled(context)) State.READY else State.OFF
            denied || Shizuku.shouldShowRequestPermissionRationale() -> State.DENIED
            else -> State.ASK
        }
    } catch (_: RuntimeException) {
        State.OFFLINE
    }

    fun setEnabled(context: Context, enable: Boolean) {
        val p = prefs(context)
        if (!enable) {
            pending = false
            denied = false
            p.edit().putBoolean(PREF_ENABLED, false).apply()
            notifyChanged()
            return
        }
        when (state(context)) {
            State.OFF, State.READY -> p.edit().putBoolean(PREF_ENABLED, true).apply()
            State.ASK, State.DENIED -> try {
                if (!Shizuku.shouldShowRequestPermissionRationale()) {
                    pending = true
                    main.postDelayed({ pending = false; notifyChanged() }, 60_000)
                    Shizuku.requestPermission(REQUEST_CODE)
                } else {
                    denied = true
                }
            } catch (_: RuntimeException) { pending = false; denied = true }
            else -> Unit
        }
        notifyChanged()
    }

    // ===== 实际执行能力 =====
    /** 执行固定 shell 命令（以 Shizuku 的 shell 身份），返回 stdout 行。 */
    fun execLines(context: Context, cmd: List<String>): List<String> {
        check(canUse(context)) { "Shizuku 未开启或未授权" }
        check(Shizuku.pingBinder()) { "Shizuku 未连接" }
        val binder = Shizuku.getBinder() ?: throw IOException("Shizuku 未连接")
        val service = IShizukuService.Stub.asInterface(binder) ?: throw IOException("Shizuku 服务不可用")
        var proc: moe.shizuku.server.IRemoteProcess? = null
        try {
            proc = service.newProcess(cmd.toTypedArray(), null, "/storage/emulated/0")
            val out = try {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(proc.getInputStream())
                    .bufferedReader().use { it.readLines() }
            } catch (_: Exception) { emptyList() }
            val err = try {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(proc.getErrorStream())
                    .bufferedReader().use { it.readText() }
            } catch (_: Exception) { "" }
            val code = proc.waitFor()
            if (code != 0) throw IOException(err.trim().ifEmpty { "shell 退出码 $code" })
            return out
        } finally {
            try { proc?.destroy() } catch (_: Exception) {}
        }
    }

    /** 列出目录项（可按目录过滤），通过 shell 的 ls 读取。 */
    fun listDir(context: Context, dir: File): List<File> {
        val out = execLines(context, listOf("ls", "-1A", "--", dir.absolutePath))
        return out.filter { it.isNotBlank() }.map { File(dir, it) }
    }
}
