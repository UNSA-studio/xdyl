package www.xdyl.hygge.com

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.IOException

/** App-process only. Bind and change state on Main, dispatch all file operations on IO. */
internal object ShizukuAccess {
    const val MANAGER = "moe.shizuku.privileged.api"
    private const val ENABLED = "game_storage_shizuku"
    private const val REQUEST = 21507
    private lateinit var prefs: SharedPreferences
    private lateinit var args: Shizuku.UserServiceArgs
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var ready = false
    private var pending = false
    private var denied = false
    private var connection: Connection? = null
    private val timeout = Runnable {
        pending = false
        notifyChanged()
    }

    enum class State(val message: String) {
        OFF("已关闭"), OFFLINE("Shizuku 未运行或尚未连接"), OLD("请升级至 Shizuku 13 或更高版本"),
        ASK("未授权，开启后将请求权限"), ASKING("等待 Shizuku 授权…"),
        DENIED("未获授权，请在 Shizuku 的「已授权应用」中允许本应用"),
        READY("已授权 · 选择游戏目录时检查实际访问权限")
    }

    fun initialize(context: Context) {
        prefs = context.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
        args = Shizuku.UserServiceArgs(ComponentName(context, GameStorageService::class.java))
            .daemon(false).processNameSuffix("game_storage").tag("game_storage_${context.applicationInfo.uid / 100000}").version(1)
        Shizuku.addBinderDeadListener {
            ready = false
            stopRequest()
            disconnect(false)
            notifyChanged()
        }
        Shizuku.addRequestPermissionResultListener { code, result ->
            if (code == REQUEST && pending) {
                stopRequest()
                denied = result != PackageManager.PERMISSION_GRANTED
                prefs.edit().putBoolean(ENABLED, !denied).apply()
                notifyChanged()
            }
        }
        Shizuku.addBinderReceivedListenerSticky {
            ready = true
            denied = false
            notifyChanged()
        }
    }

    fun observe(listener: () -> Unit) { listeners.add(listener) }
    fun remove(listener: () -> Unit) { listeners.remove(listener) }
    private fun notifyChanged() = listeners.toList().forEach { it() }
    private fun stopRequest() {
        main.removeCallbacks(timeout)
        pending = false
    }

    fun enabled() = prefs.getBoolean(ENABLED, false)

    fun state(): State = try {
        when {
            !ready || !Shizuku.pingBinder() -> State.OFFLINE
            Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> State.OLD
            pending -> State.ASKING
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                if (prefs.getBoolean(ENABLED, false)) State.READY else State.OFF
            denied || Shizuku.shouldShowRequestPermissionRationale() -> State.DENIED
            else -> State.ASK
        }
    } catch (_: RuntimeException) { State.OFFLINE }

    fun setEnabled(enable: Boolean) {
        stopRequest()
        if (!enable) {
            denied = false
            prefs.edit().putBoolean(ENABLED, false).apply()
            disconnect(true)
        } else when (state()) {
            State.READY, State.OFF -> prefs.edit().putBoolean(ENABLED, true).apply()
            State.ASK, State.DENIED -> try {
                if (!Shizuku.shouldShowRequestPermissionRationale()) {
                    pending = true
                    main.postDelayed(timeout, 60_000)
                    Shizuku.requestPermission(REQUEST)
                }
            } catch (_: RuntimeException) { stopRequest(); denied = true }
            else -> Unit
        }
        notifyChanged()
    }

    private class Connection : ServiceConnection {
        val result = CompletableDeferred<IGameStorage>()
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (connection !== this) return
            if (binder.isBinderAlive) result.complete(IGameStorage.Stub.asInterface(binder))
            else onServiceDisconnected(name)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            if (connection === this) {
                disconnect(false)
                notifyChanged()
            }
        }
    }

    private fun disconnect(remove: Boolean) {
        val old = connection ?: return
        connection = null
        old.result.completeExceptionally(IOException("Shizuku 目录服务已断开，请重试"))
        if (remove) runCatching { Shizuku.unbindUserService(args, old, true) }
    }

    suspend fun service(): IGameStorage = withContext(Dispatchers.Main.immediate) {
        val status = state()
        check(status == State.READY) { "${status.message}。请在设置中开启 Shizuku 目录访问" }
        val current = connection ?: Connection().also {
            connection = it
            try { Shizuku.bindUserService(args, it) }
            catch (e: RuntimeException) {
                disconnect(true)
                throw IOException("无法启动 Shizuku 目录服务：${e.message}", e)
            }
        }
        val service = withTimeoutOrNull(12_000) { current.result.await() }
        if (service == null || !service.asBinder().isBinderAlive || current !== connection) {
            if (connection === current) disconnect(true)
            throw IOException("Shizuku 目录服务连接失败，请检查授权并重试")
        }
        service
    }

    fun requireEnabled() {
        check(prefs.getBoolean(ENABLED, false) && Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "Shizuku 已断开或授权已关闭，请重新授权" }
    }
}