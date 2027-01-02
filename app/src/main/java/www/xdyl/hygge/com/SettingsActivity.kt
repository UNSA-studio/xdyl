package www.xdyl.hygge.com

import com.google.android.material.loadingindicator.LoadingIndicator

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import www.xdyl.hygge.com.appearance.UiDialogBuilder as MaterialAlertDialogBuilder
import kotlinx.coroutines.*
import www.xdyl.hygge.com.databinding.ActivitySettingsBinding
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var renderingShizuku = false
    private val shizukuChanged: () -> Unit = { renderShizuku() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = getSharedPreferences("xdyl_settings", MODE_PRIVATE)

        // 返回按钮保存并退出
        binding.btnBack.setOnClickListener {
            savePrefs()
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
        }

        // 先加载设置（此时监听器尚未绑定）
        loadPrefs()

        // 绑定扩展模式开关监听器（确保在 loadPrefs 之后，避免初始化时触发）
        ShizukuCaller.observe(shizukuChanged)
        binding.swShizuku.setOnCheckedChangeListener { _, checked ->
            if (!renderingShizuku) { ShizukuCaller.setEnabled(this, checked); renderShizuku() }
        }
        binding.swExtensionMode.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                    .setTitle("警告!")
                    .setMessage("您正在开启扩展模式，重启后生效。")
                    .setPositiveButton("开启并重启") { _, _ ->
                        prefs.edit().putBoolean("extension_mode", true).commit()
                        finishAffinity()
                        System.exit(0)
                    }
                    .setNegativeButton("取消") { _, _ ->
                        // 取消时恢复开关为关闭状态
                        prefs.edit().putBoolean("extension_mode", false).commit()
                        binding.swExtensionMode.isChecked = false
                        binding.btnExtensionPage.visibility = View.GONE
                    }
                    .setOnCancelListener {
                        // 点击空白处取消，同样恢复
                        prefs.edit().putBoolean("extension_mode", false).commit()
                        binding.swExtensionMode.isChecked = false
                        binding.btnExtensionPage.visibility = View.GONE
                    }
                    .show()
            } else {
                prefs.edit().putBoolean("extension_mode", false).apply()
                binding.btnExtensionPage.visibility = View.GONE
            }
        }

        binding.btnExportLog.setOnClickListener {
            // 之前是"打标记 + finish()"，借用主界面 onResume 导出，
            // 结果点一下就被弹回主界面。改成在本页直接导出，页面保持不动。
            exportLogHere()
        }
        binding.btnHistoryLog.setOnClickListener { showHistoryLogs() }

        binding.btnPingServer.setOnClickListener {
            startPing("82.157.155.86", binding.tvPingServerResult, true, binding.ldPingServer)
        }
        binding.btnPingWifi.setOnClickListener {
            startPing("8.8.8.8", binding.tvPingWifiResult, false, binding.ldPingWifi)
        }

        // MC 服务器 Ping：需要 Python + mcstatus 扩展包
        binding.btnPingMcServer.setOnClickListener {
            if (TerminalActivity.isPythonReady(this)) {
                pingMcServer()
            } else {
                MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                    .setTitle("Ping (MC服务器)")
                    .setMessage("此功能需要下载扩展程序包（Python 运行包 + mcstatus，约 21MB）。\n\n确认后将跳转到终端自动安装，期间无法操作，请耐心等待。")
                    .setPositiveButton("开始安装") { _, _ ->
                        prefs.edit().putBoolean("terminal_auto_setup", true).commit()
                        startActivity(Intent(this, TerminalActivity::class.java))
                        @Suppress("DEPRECATION")
                        overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }

        binding.btnExtensionPage.setOnClickListener {
            startActivity(Intent(this, ExtensionSettingsActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }

        // ===== 每日歌曲（主设置） =====
        binding.swDailySong.isChecked = prefs.getBoolean("daily_song_enabled", false)
        updateSongPackStatus()

        binding.swDailySong.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSongSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                if (MusicPack.isReady()) {
                    prefs.edit().putBoolean("daily_song_enabled", true).commit()
                    askRestartForSong()
                } else {
                    MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                        .setTitle("每日歌曲")
                        .setMessage("需要先下载音乐包（约 224 MB，35 首）。\n\n下载并解压完成后需要重启应用才能生效。")
                        .setPositiveButton("开始下载") { _, _ -> startSongPackDownload() }
                        .setNegativeButton("取消") { _, _ -> binding.swDailySong.isChecked = false }
                        .setOnCancelListener { binding.swDailySong.isChecked = false }
                        .show()
                }
            } else {
                prefs.edit().putBoolean("daily_song_enabled", false).commit()
                MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                    .setTitle("每日歌曲")
                    .setMessage("已关闭每日歌曲。\n\n需要重启应用后才会恢复显示「今日名言」。")
                    .setPositiveButton("立即重启") { _, _ -> restartApp() }
                    .setNegativeButton("稍后", null)
                    .show()
            }
        }

        binding.btnSongPack.setOnClickListener {
            if (MusicPack.isReady()) {
                prefs.edit().putBoolean("daily_song_enabled", true).commit()
                updateSongPackStatus()
                askRestartForSong()
            } else {
                startSongPackDownload()
            }
        }

        // ===== 缓存与维护 =====
        binding.btnClearCache.setOnClickListener { confirmClearCache() }
        binding.btnReinstallMusic.setOnClickListener { confirmReinstallMusic() }
        updateCacheInfo()

        binding.btnErrorCodes.setOnClickListener { showErrorCodes() }
        binding.btnAbout.setOnClickListener { showAbout() }
    }

    // ===== 每日歌曲：状态与下载 =====

    private fun updateSongPackStatus() {
        val ready = MusicPack.isReady()
        val enabled = prefs.getBoolean("daily_song_enabled", false)
        binding.tvSongPackStatus.text = when {
            ready -> "音乐包已就绪（" + MusicPack.songs().size + " 首）· 当前状态：" +
                    (if (enabled) "已开启" else "已关闭")
            MusicPack.archiveFile().exists() -> "音乐包已下载，尚未解压"
            else -> "音乐包未下载（约 224 MB，35 首）"
        }
        if (ready) {
            binding.btnSongPack.visibility = View.GONE
        } else {
            binding.btnSongPack.visibility = View.VISIBLE
            binding.btnSongPack.text =
                if (MusicPack.archiveFile().exists()) "继续解压音乐包" else "下载音乐包"
        }
    }

    private fun askRestartForSong() {
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("每日歌曲已开启")
            .setMessage("设置已保存，需要重启应用才能生效。\n\n重启后首页的「今日名言」会换成「今日歌曲」。")
            .setPositiveButton("立即重启") { _, _ -> restartApp() }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun restartApp() {
        finishAffinity()
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            startActivity(intent)
        }
        System.exit(0)
    }

    private var songInstallJob: Job? = null
    private var updatingSongSwitch = false

    private fun startSongPackDownload(force: Boolean = false) {
        if (songInstallJob?.isActive == true || MusicPack.isInstalling) {
            Toast.makeText(this, "音乐资源安装正在进行，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        binding.btnSongPack.isEnabled = false
        binding.btnReinstallMusic.isEnabled = false
        binding.swDailySong.isEnabled = false
        binding.pbSongPack.visibility = View.VISIBLE
        binding.pbSongPack.isIndeterminate = false
        binding.pbSongPack.progress = 0
        binding.tvSongPackStatus.text = "正在验证/下载音乐包…"
        songInstallJob = scope.launch {
            try {
                val ok = MusicPack.install(force, onProgress = { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing && !binding.pbSongPack.isIndeterminate && pct >= binding.pbSongPack.progress) {
                            binding.pbSongPack.progress = pct
                            binding.tvSongPackStatus.text = "正在下载音乐包… $pct%（${done / 1048576} / ${total / 1048576} MB）"
                        }
                    }
                }, onExtract = {
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing) {
                            binding.pbSongPack.isIndeterminate = true
                            binding.tvSongPackStatus.text = "正在解压并验证音乐资源…"
                        }
                    }
                })
                if (ok) {
                    if (force) prefs.edit().remove("song_date").remove("song_name").apply()
                    prefs.edit().putBoolean("daily_song_enabled", true).commit()
                    updatingSongSwitch = true
                    try { binding.swDailySong.isChecked = true } finally { updatingSongSwitch = false }
                    updateSongPackStatus()
                    updateCacheInfo()
                    askRestartForSong()
                } else {
                    binding.tvSongPackStatus.text = "安装失败，原有资源保留，可点击重试"
                    binding.btnSongPack.visibility = View.VISIBLE
                    binding.btnSongPack.text = "重新安装音乐包"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                binding.tvSongPackStatus.text = "安装失败：${e.message}"
                binding.btnSongPack.visibility = View.VISIBLE
            } finally {
                binding.pbSongPack.visibility = View.GONE
                binding.pbSongPack.isIndeterminate = false
                binding.btnSongPack.isEnabled = true
                binding.btnReinstallMusic.isEnabled = true
                binding.swDailySong.isEnabled = true
            }
        }
    }

    // ===== 缓存与维护：实现 =====

    private fun fmtBytes(b: Long): String = when {
        b >= (1L shl 30) -> String.format(java.util.Locale.US, "%.1f GB", b / 1073741824.0)
        b >= (1L shl 20) -> String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun dirSize(f: File?): Long {
        if (f == null || !f.exists()) return 0L
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun musicDir() = File(android.os.Environment.getExternalStorageDirectory(), "NebulaUpdater")

    private fun updateCacheInfo() {
        scope.launch {
            val sizes = withContext(Dispatchers.IO) {
                val c = dirSize(cacheDir) + dirSize(externalCacheDir) + SimpleImageLoader.diskCacheBytes(this@SettingsActivity)
                val m = dirSize(musicDir())
                c to m
            }
            binding.tvCacheInfo.text = "缓存 " + fmtBytes(sizes.first) +
                    " · 音乐资源 " + fmtBytes(sizes.second)
        }
    }

    private fun confirmClearCache() {
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("清理全局缓存")
            .setMessage("将删除：\n\n· 图片缓存（含私聊头像）\n· 模糊背景等临时文件\n· 头像地址映射表\n\n不会删除登录状态、设置项和已下载的音乐资源。")
            .setPositiveButton("清理") { _, _ -> doClearCache() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doClearCache() {
        binding.btnClearCache.isEnabled = false
        scope.launch {
            try {
                val freed = withContext(Dispatchers.IO) {
                    var removed = SimpleImageLoader.clearAll(this@SettingsActivity) + AvatarLoader.clearAll(this@SettingsActivity)
                    listOf(cacheDir, externalCacheDir).forEach { dir ->
                        val before = dirSize(dir)
                        dir?.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                        removed += (before - dirSize(dir)).coerceAtLeast(0L)
                    }
                    removed
                }
                ChatPage.clearAvatarCache()
                updateCacheInfo()
                Toast.makeText(this@SettingsActivity, "已清理 " + fmtBytes(freed), Toast.LENGTH_SHORT).show()
            } finally { binding.btnClearCache.isEnabled = true }
        }
    }

    private fun confirmReinstallMusic() {
        val count = MusicPack.songs().size
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("重新安装音乐资源")
            .setMessage("将重新下载并完整安装音乐资源（当前 " + count +
                    " 首）。\n\n成功后替换旧资源并重置今日选歌缓存；下载或验证失败时保留旧资源。需要联网，约 224 MB。")
            .setPositiveButton("重新安装") { _, _ -> doReinstallMusic() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doReinstallMusic() {
        startSongPackDownload(force = true)
    }

    private fun loadPrefs() {
        binding.etVersionName.setText(prefs.getString("version_folder", Constants.TARGET_VERSION_DIR) ?: Constants.TARGET_VERSION_DIR)
        val currentThreads = prefs.getInt("thread_limit", 256)
        binding.etThreadCount.setText(currentThreads.toString())
        binding.ivThreadInfo.setOnClickListener { showThreadInfo() }
        val extensionEnabled = prefs.getBoolean("extension_mode", false)
        // 注意：设置开关状态时不会触发监听器，因为监听器尚未绑定
        binding.swExtensionMode.isChecked = extensionEnabled
        binding.btnExtensionPage.visibility = if (extensionEnabled) View.VISIBLE else View.GONE
    }

    override fun onPause() {
        super.onPause()
        savePrefs()
    }

    private fun savePrefs() {
        val version = binding.etVersionName.text.toString().ifBlank { Constants.TARGET_VERSION_DIR }
        val threads = binding.etThreadCount.text.toString().toIntOrNull() ?: 256
        val unlocked = prefs.getBoolean("unlock_thread_limit", false)
        val maxVal = if (unlocked) 1024 else 128
        val finalThreads = threads.coerceIn(20, maxVal)
        prefs.edit()
            .putString("version_folder", version)
            .putInt("thread_limit", finalThreads)
            .apply()
    }

    private fun updateThreadHint() {
        val unlocked = prefs.getBoolean("unlock_thread_limit", false)
        val hint = if (unlocked) "下载线程数 (20-1024)" else "下载线程数 (20-128)"
        binding.threadInputLayout.hint = hint
    }

    override fun onResume() {
        super.onResume()
        updateThreadHint()
        renderShizuku()
    }

    /** 历史日志：列出 Android/data 下的每日日志文件，可导出当天合并文本 */
    private fun showHistoryLogs() {
        val dir = LogManager.historyDir()
        val files = LogManager.historyFiles()
        val sb = StringBuilder()
        sb.append("目录：").append(dir?.absolutePath ?: "(未初始化)").append("\n\n")
        if (files.isEmpty()) {
            sb.append("还没有历史日志（保留 10 天，隔天自动打包为 zip）")
        } else {
            for (f in files) {
                val d = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(f.lastModified()))
                val size = when {
                    f.length() > 1 shl 20 -> String.format(java.util.Locale.US, "%.1f MB", f.length() / 1048576.0)
                    f.length() > 1024 -> (f.length() / 1024).toString() + " KB"
                    else -> f.length().toString() + " B"
                }
                sb.append(f.name).append("    ").append(size).append("    ").append(d).append("\n")
            }
        }
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("历史日志")
            .setMessage(sb.toString())
            .setPositiveButton("导出当前日志", { _, _ -> exportLogHere() })
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 就地导出日志：留在设置页，完成后 Toast 提示路径 */
    private fun exportLogHere() {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val log = LogManager.getFullLog()
                val dir = java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), "NebulaUpdater"
                )
                if (!dir.exists()) dir.mkdirs()
                val name = "nebula_log_" + java.text.SimpleDateFormat(
                    "yyyyMMdd_HHmmss", java.util.Locale.getDefault()
                ).format(java.util.Date()) + ".txt"
                val f = java.io.File(dir, name)
                java.io.FileOutputStream(f).use { it.write(log.toByteArray()) }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (!isFinishing) {
                        Toast.makeText(
                            this@SettingsActivity,
                            "日志已导出：" + f.absolutePath,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (!isFinishing) {
                        Toast.makeText(
                            this@SettingsActivity,
                            "导出失败：" + e.message,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun startPing(
        address: String,
        textView: TextView,
        hideIp: Boolean,
        indicator: LoadingIndicator
    ) {
        runPingFlow(textView, indicator, "Pinging...") { executePing(address, hideIp) }
    }

    /**
     * 统一的 ping 流程：展开结果框 → 显示 spinner → 执行 → 收起 spinner。
     *
     * 关键：**必须处理竞态**。
     * MC ping 有时几十毫秒就返回，而结果框的展开动画要 1200ms。
     * 如果只是"展开完成 → show()"，请求结果早已回来、spinner 也已经 hide 过，
     * 之后回调再把它 show 出来，就永远停在一个转圈上。
     *
     * 这里用 done 标记做同步：请求结束时置 done=true；
     * 展开回调若发现已完成，就跳过显示（或立刻反向收起）。
     */
    /**
     * 统一的 ping 流程：展开结果框 → 显示 spinner → 执行 → 收起 spinner。
     *
     * 两个坑都要处理：
     *  1. 结果框展开要 1200ms，MC ping 可能几十毫秒就回来 —— spinner 不能提前点亮，
     *     但也不能因为"已经完成"就完全不亮（那样用户什么都看不到）。
     *     这里改成：请求完成后，等展开动画结束再决定 ——
     *     若耗时够长就正常显示并收起；若太快则补一段最短展示时间，保证看得见。
     *  2. 收起时必须淡出缩放，不能直接 GONE。
     */
    private fun runPingFlow(
        textView: TextView,
        indicator: LoadingIndicator,
        loadingText: String,
        work: suspend () -> String
    ) {
        // 上一次若还在跑，先复位
        indicator.animate().cancel()
        indicator.visibility = View.GONE
        indicator.scaleX = 1f
        indicator.scaleY = 1f
        indicator.alpha = 1f

        textView.layoutParams.height = 0
        textView.visibility = View.VISIBLE
        textView.text = loadingText

        val d = resources.displayMetrics.density
        indicator.indicatorSize = (12 * d).toInt()

        // 结果框展开 → 然后点亮 spinner
        var resultText: String? = null
        var expandDone = false

        fun showSpinner() {
            indicator.visibility = View.VISIBLE
            indicator.scaleX = 0.2f
            indicator.scaleY = 0.2f
            indicator.alpha = 0f
            indicator.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(220L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                .start()
            indicator.show()   // M3：必须 show() 才启动形变+旋转
        }

        fun hideSpinner() {
            indicator.animate().cancel()
            indicator.animate().scaleX(0.2f).scaleY(0.2f).alpha(0f)
                .setDuration(200L)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.8f))
                .withEndAction {
                    indicator.hide()
                    indicator.visibility = View.GONE
                    indicator.scaleX = 1f
                    indicator.scaleY = 1f
                    indicator.alpha = 1f
                }
                .start()
        }

        expandView(textView) {
            expandDone = true
            // 展开完成。如果结果已经回来，说明是"快请求"，
            // 补一个最短可见时间，避免用户只看到结果没有任何加载反馈
            if (resultText != null) {
                showSpinner()
                textView.postDelayed({ hideSpinner() }, 420L)
            } else {
                showSpinner()
            }
        }

        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { work() }
            } catch (e: Exception) {
                "错误：" + e.message
            }
            resultText = result
            textView.text = result
            expandView(textView)
            if (expandDone) {
                // 展开已完成但 spinner 还在显示 → 正常收起
                hideSpinner()
            }
        }
    }

    // 结果区域自身展开动画（1.2秒）
    private fun expandView(v: View, onFinished: (() -> Unit)? = null) {
        v.post {
            v.measure(
                View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val targetH = v.measuredHeight
            val animator = android.animation.ValueAnimator.ofInt(v.height, targetH)
            animator.duration = 1200
            animator.interpolator = android.view.animation.DecelerateInterpolator()
            animator.addUpdateListener {
                v.layoutParams.height = it.animatedValue as Int
                v.requestLayout()
            }
            // 展开动画走完再通知：spinner 提前出现会在框还没撑开时"穿壳"
            animator.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onFinished?.invoke()
                }
            })
            animator.start()
        }
    }

    // MC 服务器 Ping：通过 Python + mcstatus 查询
    private fun pingMcServer() {
        runPingFlow(binding.tvPingMcResult, binding.ldPingMc, "查询中...") { executeMcPing() }
    }

    private fun executeMcPing(): String {
        return try {
            val exe = TerminalActivity.pythonExePath(this) ?: return "错误: Python 未安装"
            val root = File(filesDir, "python_root")
            val script = """
import sys
try:
    from mcstatus import JavaServer
    # Android 没有 /etc/resolv.conf，必须手动配置 DNS 解析器
    import dns.resolver
    import dns.query
    _r = dns.resolver.Resolver(configure=False)
    _r.nameservers = ['223.5.5.5', '8.8.8.8', '1.1.1.1']
    dns.resolver.DefaultResolver = _r
    dns.query._resolver = _r
    s = JavaServer.lookup('mc.lanternwaves.fun:25565')
    st = s.status()
    print('状态: 在线')
    try:
        print('延迟: %d ms' % round(s.ping()))
    except Exception:
        pass
    desc = str(st.description)
    import re
    desc = re.sub(r'[§\u00a7][0-9a-fk-or]', '', desc)
    print('描述: %s' % desc[:120])
except ImportError:
    print('错误: mcstatus 未安装')
except Exception as e:
    print('查询失败: %s' % e)
""".trimIndent()
            val scriptFile = File(cacheDir, "mc_ping.py")
            scriptFile.writeText(script)
            val env = arrayOf(
                "PATH=${exe.substringBeforeLast('/')}:/sbin:/system/bin",
                "PYTHONPATH=${root.absolutePath}/lib:${root.absolutePath}/lib/site-packages:${root.absolutePath}/lib/lib-dynload",
                "PYTHONHOME=${root.absolutePath}",
                "LD_LIBRARY_PATH=${root.absolutePath}/bin"
            )
            val p = Runtime.getRuntime().exec(
                arrayOf("/system/bin/sh", "-c", "\"$exe\" \"${scriptFile.absolutePath}\""),
                env
            )
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            p.waitFor()
            scriptFile.delete()
            if (out.isNotBlank()) out.trimEnd() else "查询失败: ${err.trimEnd().ifBlank { "未知错误" }}"
        } catch (e: Exception) { "查询异常: ${e.message}" }
    }

    private fun executePing(address: String, hideIp: Boolean): String {
        try {
            val process = Runtime.getRuntime().exec(arrayOf("ping", "-c", "4", address))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val output = reader.readText()
            // 最多等 15 秒，防止 ping 挂起导致无限等待
            if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return "Ping error: 超时"
            }
            val loss = Regex("(\\d+)% packet loss").find(output)?.groupValues?.get(1) ?: "N/A"
            val rtt = Regex("min/avg/max/mdev = (\\d+\\.?\\d*)/(\\d+\\.?\\d*)/(\\d+\\.?\\d*)/(\\d+\\.?\\d*)").find(output)
            val analysis = buildString {
                append("Packet loss: $loss%\n")
                if (rtt != null) append("Min/Avg/Max/mdev: ${rtt.groupValues[1]}/${rtt.groupValues[2]}/${rtt.groupValues[3]}/${rtt.groupValues[4]} ms\n")
            }
            val raw = if (hideIp) output.replace(Regex("\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b"), "***") else output
            return "$analysis\n$raw"
        } catch (e: Exception) { return "Ping error: ${e.message}" }
    }

    private fun showErrorCodes() {
        val sb = StringBuilder()
        Constants.errorDescriptions.forEach { (code, desc) -> sb.append("$code: $desc\n\n") }
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("ERROR 错误代码")
            .setMessage(sb.toString().trim())
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showThreadInfo() {
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("线程与分块说明")
            .setMessage("「下载线程数」指的是同时下载的文件数量，越大的值会让更多文件并行下载。\n\n「分块规则」是适应性的：≤1MB 的文件默认用 2 个 HTTP 下载块，大于 1MB 的每多 0.5MB 就多分配 1 个下载块。例如 3MB 的文件会被拆成 6 块同时下载。\n\n下载线程数不是越大越好，请根据网络带宽和设备性能合理设置。")
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showAbout() {
        val view = layoutInflater.inflate(R.layout.dialog_about, null)
        val ivIcon = view.findViewById<ImageView>(R.id.ivIcon)
        ivIcon.setImageResource(R.mipmap.ic_launcher)

        val tvRepo = view.findViewById<TextView>(R.id.tvRepo)
        tvRepo.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/UNSA-studio/xdyl"))) }
        val tvSBA = view.findViewById<TextView>(R.id.tvSBA)
        tvSBA.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/UNSA-studio/Supply-By-Airdrop-SBA"))) }
        val tvST = view.findViewById<TextView>(R.id.tvST)
        tvST.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/UNSA-studio/Shortcut-Terminal"))) }
        val tvJE404 = view.findViewById<TextView>(R.id.tvJE404)
        tvJE404.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/UNSA-studio/Java-ERROR-404"))) }

        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("关于软件")
            .setView(view)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun renderShizuku() {
        if (isFinishing || isDestroyed) return
        renderingShizuku = true
        binding.swShizuku.isChecked = ShizukuCaller.isEnabled(this)
        renderingShizuku = false
    }
    override fun onDestroy() { ShizukuCaller.remove(shizukuChanged); super.onDestroy(); scope.cancel() }
}
