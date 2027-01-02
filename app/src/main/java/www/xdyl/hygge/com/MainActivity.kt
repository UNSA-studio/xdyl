package www.xdyl.hygge.com

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import androidx.transition.ChangeBounds
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import www.xdyl.hygge.com.appearance.UiDialogBuilder as MaterialAlertDialogBuilder
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import www.xdyl.hygge.com.databinding.ActivityMainBinding
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var targetModsDir: File? = null
    private var isProcessing = false
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var prefs: SharedPreferences
    private val client = OkHttpClient.Builder().dns(NetDns)
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private var fileBrowserDialog: AlertDialog? = null
    private var currentBrowseDir: File = Environment.getExternalStorageDirectory()
    private var fileAdapter: FileAdapter? = null
    private var tvPath: TextView? = null
    private var tvRestrictWarning: TextView? = null
    private var recyclerView: RecyclerView? = null

    private val quoteCategories = listOf("WH", "RW", "HC", "ED", "CE", "AC")
    private val categoryNames = mapOf(
        "WH" to "警世箴言",
        "RW" to "理性思辨",
        "HC" to "心灵疗愈",
        "ED" to "存在哲思",
        "CE" to "人际纽带",
        "AC" to "行动召唤"
    )

    // ==================== 新页面体系（社区/商城/我的） ====================
    private lateinit var communityBinding: HomeHolders.Community
    private lateinit var shopBinding: HomeHolders.Shop
    private lateinit var profileBinding: HomeHolders.Profile
    private lateinit var audioBinding: HomeHolders.Audio
    private lateinit var session: SessionStore
    private lateinit var api: ApiClient
    private var communityLoaded = false
    private var shopLoaded = false
    /** 帖子标题 → 帖子ID（用于打开帖子详情） */
    private val communityPostIds = mutableMapOf<String, Int>()
    // QQ 绑定式登录：记录登录框中的账号密码（服务端要求 temp_token 配合账号完成绑定）
    private var pendingAccount = ""
    private var pendingPassword = ""

    private val qqLoginLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        when (result.resultCode) {
            QqWebviewActivity.RESULT_LOGGED_IN -> {
                refreshProfileUI()
                profileBinding.tvProfileStatus.text = "QQ 登录成功"
                shopLoaded = false
                Toast.makeText(this, "欢迎，" + session.username, Toast.LENGTH_SHORT).show()
            }
            QqWebviewActivity.RESULT_NEED_BIND -> {
                // 服务端返回 temp_token：
                //  · 已登录 → 直接 /user/bind-qq 绑定 QQ（免账号密码，一键绑定）
                //  · 未登录 → 用登录框中的账号密码完成"绑定式登录"（首次）
                val temp = result.data?.getStringExtra(QqWebviewActivity.EXTRA_TEMP_TOKEN) ?: ""
                val qqNick = result.data?.getStringExtra(QqWebviewActivity.EXTRA_QQ_NICKNAME) ?: "QQ"
                LogManager.log("[QQ] bind flow: tempToken=${temp.take(8)}… loggedIn=${session.isLoggedIn} account=$pendingAccount")
                if (temp.isBlank()) {
                    profileBinding.tvProfileStatus.text = "QQ 绑定失败：缺少临时令牌"
                    return@registerForActivityResult
                }
                if (session.isLoggedIn) {
                    // 已登录：一键绑定
                    profileBinding.tvProfileStatus.text = "QQ($qqNick) 授权完成，正在绑定…"
                    scope.launch {
                        try {
                            api.bindQQ(temp)
                            profileBinding.tvProfileStatus.text = "QQ 绑定成功，以后可直接 QQ 一键登录"
                            Toast.makeText(
                                this@MainActivity,
                                "QQ（$qqNick）绑定成功！以后扫码即可一键登录",
                                Toast.LENGTH_LONG
                            ).show()
                        } catch (e: Exception) {
                            profileBinding.tvProfileStatus.text = "QQ 绑定失败：" + e.message
                            Toast.makeText(this@MainActivity, "QQ 绑定失败：" + e.message, Toast.LENGTH_LONG).show()
                        }
                    }
                    return@registerForActivityResult
                }
                // 未登录：服务端要求"先登录再绑定"（/login 只带 temp 时若QQ未绑定会回"账户未绑定"）
                MaterialAlertDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                    .setTitle("QQ 尚未绑定账号")
                    .setMessage(
                        "QQ（$qqNick）还未绑定任何账号。\n\n" +
                            "请先用【账号密码登录】，然后在「我的」页点「绑定 QQ」完成绑定。\n" +
                            "绑定成功后，以后即可扫码免密登录。"
                    )
                    .setPositiveButton("去登录") { _, _ -> showLoginDialog() }
                    .setNegativeButton("取消", null)
                    .show()
                return@registerForActivityResult
            }
            QqWebviewActivity.RESULT_FAILED -> {
                profileBinding.tvProfileStatus.text = "QQ 登录未完成"
                Toast.makeText(this, "QQ 登录未完成或已超时", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        var instance: MainActivity? = null
        private val modUpdateMutex = kotlinx.coroutines.sync.Mutex()
    }

    data class ModInfo(val fileName: String, val size: Long, val md5: String, val sha256: String)
    data class Quote(val chinese: String, val english: String, val author: String, val authorEn: String, val source: String, val sourceEn: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogManager.log("MainActivity created")
        Thread { ChatApi.echSelfTest(this) }.start()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        instance = this
        binding.pageHome.tvTitleLine1.text = "Nebula Updater-NU"
        binding.pageHome.tvTitleLine2.text = "星云更新器-Android端"
        prefs = getSharedPreferences("xdyl_settings", MODE_PRIVATE)
        session = SessionStore(this)
        api = ApiClient(session)
        // 扩展功能模块共用同一个 API 客户端
        FeatureDialogs.api = api
        // 内页 binding：include 的各页
        communityBinding = HomeHolders.Community(binding.viewFlipper.getChildAt(1))
        shopBinding = HomeHolders.Shop(binding.viewFlipper.getChildAt(2))
        profileBinding = HomeHolders.Profile(binding.viewFlipper.getChildAt(3))
        // 音频播放器分页（仅当扩展设置里开启后才显示导航入口）
        audioBinding = HomeHolders.Audio(binding.viewFlipper.getChildAt(4))
        if (prefs.getBoolean("audio_player_enabled", false)) {
            binding.bottomNav.menu.add(0, R.id.nav_audio, 4, "音频").setIcon(R.drawable.ic_audio)
        }
        setupAudioPage()
        // 恢复上次所在分页（避免重启后被强制拉回主页）
        val lastPage = prefs.getInt("last_page", 0)
        val audioOk = prefs.getBoolean("audio_player_enabled", false)
        val target = if (lastPage == 4 && !audioOk) 0 else lastPage
        if (target in 0..4) {
            binding.viewFlipper.displayedChild = target
            binding.bottomNav.selectedItemId = when (target) {
                0 -> R.id.nav_home
                1 -> R.id.nav_community
                2 -> R.id.nav_shop
                3 -> R.id.nav_profile
                else -> R.id.nav_audio
            }
            // 恢复分页时必须把该页的数据加载也补上，否则界面停在 XML 默认值
            when (target) {
                1 -> ensureCommunityLoaded()
                2 -> ensureShopLoaded()
                3 -> refreshProfileUI()
            }
            // 已登录时后台预加载资料，任何页面切过来都不会再看到「未登录」
            if (target != 3 && session.isLoggedIn) refreshProfileUI()
        }
        binding.pageHome.tvLog.movementMethod = ScrollingMovementMethod()

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            val sw = StringWriter()
            ex.printStackTrace(PrintWriter(sw))
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val report = "崩溃时间: " + stamp + "\n线程: " + thread.name + "\n" + sw.toString()
            LogManager.log("crash: " + sw.toString())
            // ① 同步落盘到公共目录（LogManager 是异步的，进程被杀时可能丢）
            try {
                val dir = java.io.File("/sdcard/Download/NebulaUpdater")
                dir.mkdirs()
                java.io.File(dir, "crash_" + System.currentTimeMillis() + ".txt").writeText(report)
            } catch (e: Exception) {
            }
            // ② 同时进 logcat 的 crash buffer，方便 adb 抓
            try {
                android.util.Log.e("NebulaUpdater", report)
            } catch (e: Exception) {
            }
            defaultHandler?.uncaughtException(thread, ex)
        }

        requestStoragePermissions()
        loadDailyQuote()

        // 云端 CSV 版本检查
        val versionManager = VersionManager(this)
        scope.launch {
            LogManager.log("[CSV] Checking cloud version...")
            versionManager.checkAndUpdate(
                onUpdateAvailable = { diff ->
                    LogManager.log("[CSV] New version detected: ${diff.version}, added=${diff.added.size}, removed=${diff.removed.size}, updated=${diff.updated.size}")
                    MaterialAlertDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                        .setTitle("CSV 需要更新 (${diff.version})")
                        .setMessage(
                            buildString {
                                appendLine("【新增】")
                                diff.added.forEach { appendLine("  • ${it.name}") }
                                appendLine()
                                appendLine("【移除】")
                                diff.removed.forEach { appendLine("  • ${it.name}") }
                                appendLine()
                                appendLine("【更新】")
                                diff.updated.forEach {
                                    appendLine("  • ${it.name} (${it.oldVersion} → ${it.newVersion})")
                                }
                            }.trim()
                        )
                        .setPositiveButton("更新") { _, _ ->
                            scope.launch {
                                LogManager.log("[CSV] User accepted, downloading...")
                                if (versionManager.downloadNewCsv(diff.version)) {
                                    LogManager.log("[CSV] Download complete")
                                    Toast.makeText(this@MainActivity, "CSV 更新完成", Toast.LENGTH_LONG).show()
                                    loadCsv()
                                } else {
                                    Toast.makeText(this@MainActivity, "CSV 更新失败，保留原有清单，请重试", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        .setCancelable(false)
                        .show()
                },
                onComplete = {
                    LogManager.log("[CSV] No update needed (local=${versionManager.getLocalVersion()})")
                    loadCsv()
                }
            )
        }

        binding.pageHome.btnSelectDir.setOnClickListener {
            it.startAnimation(AnimationUtils.loadAnimation(this, android.R.anim.fade_in))
            showFileBrowser()
        }
        binding.pageHome.btnStartDownload.setOnClickListener {
            it.startAnimation(AnimationUtils.loadAnimation(this, android.R.anim.fade_in))
            if (isProcessing) return@setOnClickListener
            val target = refreshTargetModsDir() ?: run {
                showError(Constants.ERROR01)
                return@setOnClickListener
            }
            if (prefs.getBoolean("neoforge_check_enabled", true)) {
                verifyNeoforgeVersion(target) { verified ->
                    if (verified) startUpdateProcess(target)
                    else {
                        MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                            .setTitle("NeoForge 版本过低")
                            .setMessage("需要更新 NeoForge 驱动至 21.1.235 或更高版本。")
                            .setPositiveButton("确定", null).show()
                    }
                }
            } else {
                startUpdateProcess(target)
            }
        }
        binding.pageHome.btnSettings.setOnClickListener {
            it.animate().rotationBy(180f).setDuration(300).start()
            val intent = Intent(this, SettingsActivity::class.java)
            @Suppress("DEPRECATION")
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }

        // 「我的」页按钮
        profileBinding.btnLogin.setOnClickListener { showLoginDialog() }
        // 点头像卡片 → 查看账户详细信息
        profileBinding.profileCard.setOnClickListener { showProfileDetail() }
        // 点击头像 → 更换头像（本地选择 / 默认无头像）
        profileBinding.ivAvatar.setOnClickListener { FeatureDialogs.pickAvatar(this) }
        profileBinding.btnRefreshProfile.setOnClickListener {
            if (!session.isLoggedIn) { Toast.makeText(this, "请先登录", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            refreshProfileUI()
            profileBinding.tvProfileStatus.text = "资料已刷新"
        }
        profileBinding.btnNotifications.setOnClickListener { showNotifications() }
        // 账户数据更改统一入口（改用户名 / 改密码 / 换头像）
        profileBinding.btnAccountSettings.setOnClickListener { FeatureDialogs.showAccountSettings(this) }
        // 点击昵称下的称号 → 选择 / 切换称号
        profileBinding.tvMyTitle.setOnClickListener { FeatureDialogs.showMyTitles(this) }
        profileBinding.btnOpenSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        profileBinding.btnLogout.setOnClickListener {
            session.logout()
            refreshProfileUI()
            shopLoaded = false
            Toast.makeText(this, "已退出登录", Toast.LENGTH_SHORT).show()
        }
        // 底部导航切换
        binding.bottomNav.setOnItemSelectedListener { item ->
            // 切出社区页时，发帖按钮必须一并收起，否则会“挂在”其它页面上
            if (item.itemId != R.id.nav_community) hideForumFab()
            when (item.itemId) {
                R.id.nav_home -> { binding.viewFlipper.displayedChild = 0; prefs.edit().putInt("last_page", 0).apply(); true }
                R.id.nav_community -> { binding.viewFlipper.displayedChild = 1; prefs.edit().putInt("last_page", 1).apply(); ensureCommunityLoaded(); true }
                R.id.nav_shop -> { binding.viewFlipper.displayedChild = 2; prefs.edit().putInt("last_page", 2).apply(); ensureShopLoaded(); true }
                R.id.nav_profile -> { binding.viewFlipper.displayedChild = 3; prefs.edit().putInt("last_page", 3).apply(); refreshProfileUI(); true }
                R.id.nav_audio -> { binding.viewFlipper.displayedChild = 4; prefs.edit().putInt("last_page", 4).apply(); true }
                else -> false
            }
        }
    }

    // ===== LRC 歌词（Canvas 自绘视图） =====

    /** 逐帧驱动（Choreographer，与屏幕刷新同步），只在播放中推进歌词 */
    private var lastLyricLogAt = 0L

    private val lyricFrameCallback = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (AudioPlayer.isPlaying && binding.viewFlipper.displayedChild == 4) {
                val pos = AudioPlayer.currentPositionNow()
                audioBinding.lyricView.updateTime(pos.toLong())
                // 诊断日志：每 2 秒打一次
                val now = System.currentTimeMillis()
                if (now - lastLyricLogAt > 2000L) {
                    lastLyricLogAt = now
                    LogManager.log("[LRC] pos=$pos playing=${AudioPlayer.isPlaying} dur=${AudioPlayer.durationMs} hasLrc=${audioBinding.lyricView.hasLrc()}")
                }
            }
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * 加载与音频同名的 .lrc
     *
     * 双语处理：LrcView 要求「主歌词 + 译词」分成两份数据分别传，
     * 否则同一时间戳的两行会被当成两行歌词。这里用 LrcParser 先拆出译文，
     * 再按相同时间戳生成两份 LRC 文本交给控件。
     */
    private fun loadLyrics(audio: File) {
        audioLyricsJob?.cancel()
        audioLyricsJob = scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { LrcParser.findSidecar(audio)?.readText(Charsets.UTF_8) }.getOrNull()
            }
            if (AudioPlayer.currentSourcePath() != audio.absolutePath) return@launch
            audioBinding.lyricView.setLabel("纯音乐，请欣赏")
            audioBinding.lyricView.loadLrc(text.orEmpty())
            audioBinding.lyricView.updateTime(AudioPlayer.currentPositionNow().toLong())
        }
    }

    private fun updatePlaybackUi(state: String) {
        val source = AudioPlayer.currentSourcePath()
        if (source.isNotEmpty() && source != audioLyricsSource) {
            audioLyricsSource = source
            audioBinding.tvAudioTitle.text = File(source).name
            loadLyrics(File(source))
        }
        audioBinding.tvAudioState.text = when {
            state == "playing" -> "播放中"
            state == "loading" -> "缓冲中…"
            state == "completed" -> "播放结束"
            state == "stopped" -> "已停止"
            state == "ready" -> "就绪"
            state.startsWith("error") -> "播放失败"
            else -> "已暂停"
        }
        audioBinding.btnAudioPlay.text = if (AudioPlayer.isPlaying) "暂停" else "播放"
        val icon = if (source == cardSourcePath && AudioPlayer.isPlaying && state == "playing") R.drawable.ic_pause else R.drawable.ic_play
        animatePlayIcon(binding.pageHome.ivSongPlayIcon, icon)
        renderPlaybackProgress(AudioPlayer.currentPositionNow(), AudioPlayer.durationMs)
    }

    private fun renderPlaybackProgress(current: Int, duration: Int) {
        val progress = if (duration > 0) (current * 1000L / duration).toInt().coerceIn(0, 1000) else 0
        audioBinding.sbAudioProgress.progress = progress
        audioBinding.tvAudioTime.text = fmtTime(current) + " / " + fmtTime(duration)
        audioBinding.lyricView.updateTime(current.toLong())
        val same = cardSourcePath.isNotEmpty() && AudioPlayer.currentSourcePath() == cardSourcePath
        val ph = binding.pageHome
        ph.sbSong.progress = if (same) progress else 0
        ph.ringSong.progress = if (same) progress / 1000f else 0f
        ph.tvSongTime.text = if (same) fmtTime(current) + " / " + fmtTime(duration) else "0:00 / 0:00"
        if (!same) ph.lvSong.updateTime(0)
    }

    /** 毫秒 -> [mm:ss.xx] */
    private fun formatLrcTime(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val cent = (ms % 1000) / 10
        return "[%02d:%02d.%02d]".format(min, sec, cent)
    }

    /** 音频播放器页：选择文件 + 播放控制 + 进度同步 */
    private fun setupAudioPage() {
        AudioPlayer.observe(this, onState = { updatePlaybackUi(it) },
            onProgress = { cur, total -> renderPlaybackProgress(cur, total) })
        // 进度条：max 与计算公式必须同量级（默认 max=100 会造成快 10 倍）
        audioBinding.sbAudioProgress.max = 1000
        audioBinding.sbAudioProgress.setOnSeekBarChangeListener(
            object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && AudioPlayer.durationMs > 0) {
                        AudioPlayer.seekTo(PlaybackProgress.position(progress, AudioPlayer.durationMs))
                    }
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            }
        )
        audioBinding.btnPickAudio.setOnClickListener {
            FileManagerDialog.show(
                this,
                title = "选择音频文件",
                startDir = android.os.Environment.getExternalStorageDirectory().absolutePath,
                extensions = AudioPlayer.SUPPORTED_EXTENSIONS,
                mode = FileManagerDialog.MODE_FILE
            ) { f ->
                audioBinding.tvAudioTitle.text = f.name
                audioBinding.tvAudioState.text = "加载中…"
                loadLyrics(f)
                AudioPlayer.play(this, f.absolutePath)
            }
        }
        audioBinding.btnAudioPlay.setOnClickListener {
            if (!AudioPlayer.isPlaying && AudioPlayer.currentPositionMs == 0 &&
                audioBinding.tvAudioTitle.text == "未选择音频") {
                Toast.makeText(this, "请先选择音频文件", Toast.LENGTH_SHORT).show()
            } else {
                AudioPlayer.toggle()
            }
        }
        audioBinding.btnAudioStop.setOnClickListener {
            AudioPlayer.stop()
            audioBinding.sbAudioProgress.progress = 0
            audioBinding.tvAudioTime.text = "0s / 0s"
        }
        // Frame callbacks are registered in onResume and removed in onStop/onDestroy.
    }

    override fun onResume() {
        super.onResume()
        maybeLogToken()
        if (prefs.getBoolean("request_export_log", false)) {
            prefs.edit().putBoolean("request_export_log", false).apply()
            exportLogToFile()
        }
        loadDailyQuote()
        // 设置页可能刚刚修改了版本目录；每次回到主页都重新解析，禁止复用旧缓存。
        refreshTargetModsDir()
        val choreographer = android.view.Choreographer.getInstance()
        choreographer.removeFrameCallback(lyricFrameCallback)
        choreographer.postFrameCallback(lyricFrameCallback)
        if (cardSourcePath.isNotEmpty()) startLyricTicker()
        ChatPage.resumeIfVisible()
        if (session.isLoggedIn) startUnreadPolling()
    }

    override fun onStop() {
        android.view.Choreographer.getInstance().removeFrameCallback(lyricFrameCallback)
        handler.removeCallbacks(lyricTicker)
        ChatPage.stopConversationAutoRefresh()
        stopUnreadPolling()
        super.onStop()
    }

    private fun requestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } else { restoreLastDirectory() }
        } else {
            val permissions = arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
            if (ContextCompat.checkSelfPermission(this, permissions[0]) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, permissions[1]) == PackageManager.PERMISSION_GRANTED) {
                restoreLastDirectory()
            } else {
                requestPermissionLauncher.launch(permissions)
            }
        }
    }

    /** 头像选择器（系统文件选择） */
    private val avatarPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            try {
                val up = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use {
                        MediaLimits.readBounded(it, MediaLimits.MAX_AVATAR_BYTES)
                    } ?: throw RuntimeException("无法读取所选文件")
                    // 新版：直接 multipart POST /user/avatar（字段名 avatar）
                    api.uploadAvatar(bytes, "avatar_${System.currentTimeMillis()}.jpg")
                }
                LogManager.log("[AVATAR] upload=$up")
                Toast.makeText(this@MainActivity, "头像已更新", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "头像上传失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 由 FeatureDialogs 调用：打开系统文件选择器挑选头像图片 */
    fun startAvatarPick() {
        avatarPicker.launch("image/*")
    }

    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        if (permissions.values.all { it }) { LogManager.log("storage permission granted"); restoreLastDirectory() }
        else { LogManager.log("storage permission denied"); Toast.makeText(this, "存储权限被拒绝，部分功能不可用", Toast.LENGTH_LONG).show() }
    }

    private fun restoreLastDirectory() {
        refreshTargetModsDir()
    }

    private fun refreshTargetModsDir(): UpdateTarget? {
        val settings = prefs.all
        val root = settings["launcher_root"] as? String
        val version = settings["version_folder"] as? String ?: Constants.TARGET_VERSION_DIR
        val target = root?.let { UpdateTarget.resolve(File(it), version) }
        targetModsDir = target?.modsDir
        binding.pageHome.btnStartDownload.isEnabled = target != null && !isProcessing
        LogManager.log("update target: ${target?.versionDir?.absolutePath ?: "current version dir not found"}")
        return target
    }
    // ===== \u6bcf\u65e5\u6b4c\u66f2 =====
    private var songLyric: List<Pair<Int, String>> = emptyList()
    private var autoPlayedSong: String = ""
    private var cardSourcePath: String = ""
    private var audioLyricsSource: String = ""
    private var audioLyricsJob: Job? = null
    private var songCardAnimator: android.animation.ValueAnimator? = null

    private fun fmtTime(ms: Int): String {
        if (ms < 0) return "0:00"
        val s = ms / 1000
        return (s / 60).toString() + ":" + String.format(Locale.US, "%02d", s % 60)
    }

    /** 每日歌曲卡片：展开 / 收起切换 */
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * 每日歌曲：展开 / 收起。
     * 卡片里只有一套视图，展开态与收起态是不同的 ConstraintLayout 约束，
     * 用 TransitionManager 的 ChangeBounds 让它们自己「滑」到新位置，而不是两套内容闪现替换。
     */
    private fun applySongCardCollapsed(collapsed: Boolean, animate: Boolean = false) {
        val ph = binding.pageHome
        if (animate) {
            // 只用 ChangeBounds：同一批视图靠约束补间移动/缩放。
            // 不加 Fade——Fade 默认 IN_OUT，会让整张卡片（含背景图）先淡出再淡入，
            // 观感上就是"闪一下"。确实需要淡入淡出的单个视图在下面单独处理。
            val set = TransitionSet().addTransition(ChangeBounds())
            set.duration = 260
            set.interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            TransitionManager.beginDelayedTransition(ph.songContainer, set)
        }
        ph.songContainer.layoutParams = ph.songContainer.layoutParams.also {
            it.height = dp(if (collapsed) 84 else 184)
        }

        // 封面浮层：挂在卡片外层，收起时 1/3 露到卡片上沿之外
        val hostLp = ph.coverHost.layoutParams as android.widget.FrameLayout.LayoutParams
        hostLp.gravity = android.view.Gravity.START or android.view.Gravity.TOP
        hostLp.marginStart = dp(if (collapsed) 12 else 14)
        hostLp.topMargin = dp(if (collapsed) -19 else 44)
        ph.coverHost.layoutParams = hostLp

        val animMs = if (animate) 260L else 0L
        animateTextSize(ph.tvSongName, if (collapsed) 14f else 19f, animMs)
        animateTextSize(ph.tvSongArtist, if (collapsed) 11f else 12.5f, animMs)
        // 环形进度只在收起态（小卡片）显示，展开后交给底部进度条
        if (animate) {
            ph.ringSong.animate().alpha(if (collapsed) 1f else 0f).setDuration(animMs).start()
        } else {
            ph.ringSong.animate().cancel()
            ph.ringSong.alpha = if (collapsed) 1f else 0f
        }
        ph.tvSongName.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = R.id.songCardRoot
            topToBottom = -1
            topMargin = dp(if (collapsed) 2 else 44)
            startToStart = R.id.songCardRoot
            startToEnd = -1
            marginStart = dp(if (collapsed) 80 else 82)
            endToEnd = -1
            endToStart = if (collapsed) R.id.btnSongPlay else -1
            marginEnd = dp(if (collapsed) 8 else 12)
        }
        ph.tvSongArtist.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = -1
            topToBottom = R.id.tvSongName
            topMargin = dp(2)
            startToStart = R.id.tvSongName
            endToEnd = R.id.tvSongName
        }

        // 歌词：展开填满中部；收起固定在歌手下方 26dp，右边给按钮让位
        ph.lvSong.updateLayoutParams<ConstraintLayout.LayoutParams> {
            startToStart = R.id.songCardRoot
            endToEnd = R.id.songCardRoot
            marginStart = dp(if (collapsed) 10 else 14)
            marginEnd = dp(if (collapsed) 78 else 10)
            topToTop = -1
            topToBottom = R.id.tvSongArtist
            topMargin = dp(1)
            if (collapsed) {
                height = dp(26)
                bottomToTop = -1
                bottomToBottom = -1
            } else {
                height = 0
                bottomToTop = R.id.sbSong
                bottomMargin = dp(2)
            }
        }

        // 进度条：展开贴底并显示时间；收起时只剩贴底细条
        ph.sbSong.updateLayoutParams<ConstraintLayout.LayoutParams> {
            bottomToBottom = R.id.songCardRoot
            bottomMargin = dp(if (collapsed) 1 else 8)
            startToStart = R.id.songCardRoot
            marginStart = dp(if (collapsed) 10 else 14)
            endToEnd = -1
            endToStart = if (collapsed) R.id.songCardRoot else R.id.tvSongTime
            marginEnd = dp(if (collapsed) 10 else 8)
        }
        ph.tvSongTime.animate()
            .alpha(if (collapsed) 0f else 1f)
            .setDuration(if (animate) 180L else 0L)
            .withEndAction {
                ph.tvSongTime.visibility = if (collapsed) View.GONE else View.VISIBLE
                ph.tvSongTime.alpha = 1f
            }
            .start()
        if (!collapsed) ph.tvSongTime.visibility = View.VISIBLE

        // 标题只在展开态出现；播放按钮从右上滑到右下
        ph.tvSongTitle.animate()
            .alpha(if (collapsed) 0f else 1f)
            .setDuration(if (animate) 180L else 0L)
            .withEndAction {
                ph.tvSongTitle.visibility = if (collapsed) View.GONE else View.VISIBLE
                ph.tvSongTitle.alpha = 1f
            }
            .start()
        if (!collapsed) ph.tvSongTitle.visibility = View.VISIBLE
        ph.btnSongPlay.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = if (collapsed) -1 else R.id.songCardRoot
            topMargin = dp(if (collapsed) 0 else 4)
            bottomToBottom = if (collapsed) R.id.songCardRoot else -1
            bottomMargin = dp(if (collapsed) 6 else 0)
            endToStart = R.id.btnSongToggle
            marginEnd = dp(2)
        }
        ph.btnSongToggle.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = if (collapsed) -1 else R.id.songCardRoot
            topMargin = dp(if (collapsed) 0 else 8)
            bottomToBottom = if (collapsed) R.id.songCardRoot else -1
            bottomMargin = dp(if (collapsed) 10 else 0)
            endToEnd = R.id.songCardRoot
            marginEnd = dp(8)
        }
        ph.btnSongToggle.rotation = if (collapsed) 90f else 270f
    }

    /** 字号补间：让歌名/歌手在展开收起时平滑缩放，而不是瞬变 */
    private fun animateTextSize(tv: android.widget.TextView, targetSp: Float, duration: Long) {
        val current = tv.textSize / resources.displayMetrics.scaledDensity
        if (duration <= 0L || kotlin.math.abs(current - targetSp) < 0.05f) {
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, targetSp)
            return
        }
        // 补间过程中宽度和字号同时变化，系统每帧都会重新判断是否溢出 → 省略号闪一下。
        // 整个卡片动画（含 ChangeBounds 的宽度补间）结束后才恢复 ellipsize。
        val oldEllipsize = tv.ellipsize
        tv.ellipsize = null
        val anim = android.animation.ValueAnimator.ofFloat(current, targetSp)
        anim.duration = duration
        anim.addUpdateListener {
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, it.animatedValue as Float)
        }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, targetSp)
                tv.postDelayed({ tv.ellipsize = oldEllipsize }, 140)
            }
        })
        anim.start()
    }

    /** 播放/暂停图标切换：只缩放淡入淡出图标层（其外层描边圈是独立的 View，不受影响） */
    private fun animatePlayIcon(iv: android.widget.ImageView, res: Int) {
        if (iv.tag == res) return
        iv.tag = res
        iv.animate().cancel()
        iv.animate()
            .alpha(0f).scaleX(0.72f).scaleY(0.72f)
            .setDuration(100)
            .withEndAction {
                iv.setImageResource(res)
                iv.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
            }
            .start()
    }

    /** 首页卡片歌词逐帧刷新（复用 LrcView，滚动才顺滑） */
    private val lyricTicker = object : Runnable {
        override fun run() {
            val ph = binding.pageHome
            if (ph.songContainer.isShown && AudioPlayer.currentSourcePath() == cardSourcePath) {
                val now = AudioPlayer.currentPositionNow().toLong()
                ph.lvSong.updateTime(now)
            }
            handler.postDelayed(this, 50)
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun startLyricTicker() {
        handler.removeCallbacks(lyricTicker)
        handler.post(lyricTicker)
    }

    private fun showSongCard() {
        val ph = binding.pageHome
        val song = MusicPack.dailySong(prefs)
        if (song == null) {
            ph.songContainer.visibility = View.GONE
            ph.cardQuote.visibility = View.VISIBLE
            return
        }
        cardSourcePath = song.absolutePath
        ph.cardQuote.visibility = View.GONE
        ph.songContainer.visibility = View.VISIBLE
        applySongCardCollapsed(prefs.getBoolean("song_card_collapsed", false), false)
        ph.tvSongTitle.text = "今日歌曲"
        ph.tvSongName.text = song.nameWithoutExtension
        ph.tvSongArtist.text = ""
        ph.tvSongArtist.visibility = View.INVISIBLE
        ph.tvSongTime.text = "0:00 / 0:00"
        ph.sbSong.max = 1000
        ph.sbSong.progress = 0
        val lrcFile = MusicPack.sidecar(song)
        songLyric = SongLyric.load(lrcFile)
        ph.lvSong.visibility = View.VISIBLE
        val lrcText = if (lrcFile.exists()) lrcFile.readText(Charsets.UTF_8) else ""
        if (lrcText.isNotEmpty()) {
            // 读成文本交给 LrcView，内部 LrcUtils 会把同时间戳的两行合并成「原文 + 译词」
            ph.lvSong.loadLrc(lrcText)
        } else {
            ph.lvSong.setLabel("纯音乐，请欣赏")
            ph.lvSong.loadLrc("")
        }
        startLyricTicker()

        // 封面 / 艺术家：读 ID3（IO 线程）
        scope.launch(Dispatchers.IO) {
            val meta = SongMeta.read(song)
            var bmp: android.graphics.Bitmap? = null
            if (meta.cover != null && meta.cover.isNotEmpty()) {
                bmp = try {
                    SafeImageDecoder.bitmap(meta.cover)
                } catch (e: Exception) {
                    null
                }
            }
            val artist = if (meta.artist.isBlank()) SongLyric.tag(lrcFile, "ar") else meta.artist
            val ms = resources.displayMetrics
            val bgW = ms.widthPixels
            val bgH = (184 * ms.density).toInt()
            val bg = if (bmp != null) Blur.blurForBackground(bmp, bgW, bgH) else null
            withContext(Dispatchers.Main) {
                if (bmp != null) {
                    ph.ivSongCover.setImageBitmap(bmp)
                }
                if (bg != null) ph.ivSongBg.setImageBitmap(bg)
                ph.tvSongArtist.text = artist
                ph.tvSongArtist.visibility = if (artist.isBlank()) View.INVISIBLE else View.VISIBLE
            }
            LogManager.log("[SONG] ID3 title=" + meta.title + " artist=" + artist + " coverBytes=" + (meta.cover?.size ?: 0))
        }

        ph.btnSongPlay.setOnClickListener {
            AudioPlayer.play(this, song.absolutePath)
        }

        ph.btnSongToggle.setOnClickListener {
            val next = !prefs.getBoolean("song_card_collapsed", false)
            prefs.edit().putBoolean("song_card_collapsed", next).apply()
            applySongCardCollapsed(next, true)
        }

        ph.sbSong.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = AudioPlayer.durationMs
                if (dur > 0 && AudioPlayer.currentSourcePath() == cardSourcePath) {
                    val target = (dur * progress.toLong() / 1000).toInt()
                    AudioPlayer.seekTo(target)
                    ph.tvSongTime.text = fmtTime(target) + " / " + fmtTime(dur)
                }
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })

        // 自动播放（同一首不重头播）
        if (autoPlayedSong != song.absolutePath) {
            autoPlayedSong = song.absolutePath
            // Recreating an Activity must not toggle an already-playing source or steal another track.
            if (AudioPlayer.currentSourcePath().isEmpty()) AudioPlayer.play(this, song.absolutePath)
        }

        updatePlaybackUi(AudioPlayer.state)
        LogManager.log("[SONG] home song: " + song.name + " lyrics " + songLyric.size + " lines")
    }

    // ========== 每日名言 ==========
    private var quoteLoading = false
    private var cachedQuote: Pair<String, Quote>? = null
    private var cachedQuoteDate: String = ""

    private fun loadDailyQuote() {
        // 每日歌曲开启且曲库就绪 → 用歌曲卡片替换名言
        if (prefs.getBoolean("daily_song_enabled", false) && MusicPack.isReady()) {
            showSongCard()
            return
        }

        binding.pageHome.songContainer.visibility = View.GONE
        binding.pageHome.cardQuote.visibility = View.VISIBLE
        cardSourcePath = ""
        if (quoteLoading) return
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        // 内存缓存命中，直接显示
        if (cachedQuote != null && cachedQuoteDate == today) {
            displayQuote(cachedQuote!!.first, cachedQuote!!.second)
            return
        }
        val lastDate = prefs.getString("quote_date", "")
        if (lastDate != today) {
            quoteLoading = true
            scope.launch(Dispatchers.IO) {
                try {
                    val allQuotes = mutableListOf<Triple<String, Int, Quote>>()
                    for (cat in quoteCategories) {
                        val jsonStr = assets.open("$cat.json").bufferedReader().readText()
                        val jsonObject = JSONObject(jsonStr)
                        val quotesArray = jsonObject.getJSONArray("quotes")
                        for (i in 0 until quotesArray.length()) {
                            val obj = quotesArray.getJSONObject(i)
                            allQuotes.add(Triple(cat, i, Quote(
                                obj.getString("chinese"), obj.getString("english"),
                                obj.getString("author"), obj.getString("author_en"),
                                obj.getString("source"), obj.getString("source_en")
                            )))
                        }
                    }
                    if (allQuotes.isNotEmpty()) {
                        val (cat, idx, quote) = allQuotes[Random().nextInt(allQuotes.size)]
                        cachedQuote = Pair(cat, quote)
                        cachedQuoteDate = today
                        withContext(Dispatchers.Main) { displayQuote(cat, quote) }
                        prefs.edit().putString("quote_date", today).putString("quote_cat", cat)
                            .putInt("quote_index", idx).commit()
                    }
                } catch (e: Exception) { LogManager.log("load quote failed: ${e.message}") }
                finally { quoteLoading = false }
            }
        } else {
            val cat = prefs.getString("quote_cat", quoteCategories[0]) ?: quoteCategories[0]
            val index = prefs.getInt("quote_index", 0)
            scope.launch(Dispatchers.IO) {
                try {
                    val jsonStr = assets.open("$cat.json").bufferedReader().readText()
                    val quotesArray = JSONObject(jsonStr).getJSONArray("quotes")
                    if (index in 0 until quotesArray.length()) {
                        val obj = quotesArray.getJSONObject(index)
                        val quote = Quote(
                            obj.getString("chinese"), obj.getString("english"),
                            obj.getString("author"), obj.getString("author_en"),
                            obj.getString("source"), obj.getString("source_en")
                        )
                        cachedQuote = Pair(cat, quote)
                        cachedQuoteDate = today
                        withContext(Dispatchers.Main) { displayQuote(cat, quote) }
                    } else { prefs.edit().putString("quote_date", "").apply(); loadDailyQuote() }
                } catch (e: Exception) { LogManager.log("restore quote failed: ${e.message}"); prefs.edit().putString("quote_date", "").apply(); loadDailyQuote() }
            }
        }
    }

    // ===== 修复：固定字体大小（dp），允许换行 =====
    private fun displayQuote(category: String, quote: Quote) {
        val title = "今日名言 - ${categoryNames[category] ?: category}"

        // Force system default sans-serif font for correct CJK text metrics
        binding.pageHome.tvQuoteChinese.typeface = android.graphics.Typeface.DEFAULT
        binding.pageHome.tvQuoteEnglish.typeface = android.graphics.Typeface.DEFAULT
        binding.pageHome.tvQuoteAuthor.typeface = android.graphics.Typeface.DEFAULT
        binding.pageHome.tvQuoteAuthorEn.typeface = android.graphics.Typeface.DEFAULT

        binding.pageHome.tvQuoteChinese.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
        binding.pageHome.tvQuoteEnglish.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
        binding.pageHome.tvQuoteAuthor.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
        binding.pageHome.tvQuoteAuthorEn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f)

        binding.pageHome.tvQuoteTitle.text = title
        binding.pageHome.tvQuoteChinese.text = quote.chinese
        binding.pageHome.tvQuoteEnglish.text = quote.english
        binding.pageHome.tvQuoteAuthor.text = "- ${quote.author} / ${quote.source}"
        binding.pageHome.tvQuoteAuthorEn.text = "- ${quote.authorEn} / ${quote.sourceEn}"

        binding.pageHome.tvQuoteChinese.requestLayout()
        binding.pageHome.tvQuoteEnglish.requestLayout()
    }

    // ========== 文件浏览器 ==========
    private class FileAdapter(private var files: List<File>, private val onItemClick: (File) -> Unit) : RecyclerView.Adapter<FileAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            tv.setBackgroundColor(0xFF1E1E1E.toInt()); tv.setTextColor(0xFFFFFFFF.toInt()); return VH(tv)
        }
        override fun onBindViewHolder(holder: VH, position: Int) { holder.tv.text = files[position].name; holder.itemView.setOnClickListener { onItemClick(files[position]) } }
        override fun getItemCount() = files.size
        fun setFiles(newFiles: List<File>) { files = newFiles; notifyDataSetChanged() }
    }

    private fun showFileBrowser() {
        currentBrowseDir = File(prefs.getString("launcher_root", Environment.getExternalStorageDirectory().absolutePath) ?: Environment.getExternalStorageDirectory().absolutePath)
        val view = layoutInflater.inflate(R.layout.dialog_file_browser, null)
        tvPath = view.findViewById(R.id.tvPath); tvRestrictWarning = view.findViewById(R.id.tvRestrictWarning); recyclerView = view.findViewById(R.id.recyclerView)
        recyclerView!!.layoutManager = LinearLayoutManager(this); recyclerView!!.itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator()
        val dialog = MaterialAlertDialogBuilder(this, R.style.DialogAnimation).setView(view)
            .setPositiveButton("选择此文件夹") { _, _ -> prefs.edit().putString("launcher_root", currentBrowseDir.absolutePath).apply(); handleSelectedFolder(currentBrowseDir) }
            .setNegativeButton("返回上级", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { navigateUp() }; loadDirectory(currentBrowseDir) }
        fileBrowserDialog = dialog; dialog.show()
    }

    private fun loadDirectory(dir: File) {
        // Android 11+ 限制访问检测
        val isRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                (dir.absolutePath.contains("/Android/data") || dir.absolutePath.contains("/Android/obb"))
        tvRestrictWarning?.visibility = if (isRestricted) View.VISIBLE else View.GONE
        scope.launch(Dispatchers.IO) {
            val files = if (isRestricted && ShizukuCaller.canUse(this@MainActivity)) {
                try {
                    ShizukuCaller.listDir(this@MainActivity, dir).sortedWith(compareBy<File> { it.isDirectory }.thenBy { it.name })
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "读取受限目录失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
                    emptyList()
                }
            } else {
                dir.listFiles()?.toList()?.sortedWith(compareBy<File> { it.isDirectory }.thenBy { it.name }) ?: emptyList()
            }
            withContext(Dispatchers.Main) {
                fileAdapter = FileAdapter(files) { if (it.isDirectory) navigateToDirectory(it) }
                recyclerView!!.adapter = fileAdapter; tvPath!!.text = dir.absolutePath; updateUpButtonState()
            }
        }
    }

    private fun navigateToDirectory(dir: File) {
        recyclerView!!.animate().translationX(-recyclerView!!.width.toFloat()).setDuration(250).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                currentBrowseDir = dir; loadDirectory(dir)
                recyclerView!!.translationX = recyclerView!!.width.toFloat()
                recyclerView!!.animate().translationX(0f).setDuration(250).setListener(null).start()
            }
        })
    }
    private fun navigateUp() {
        val parent = currentBrowseDir.parentFile ?: return
        recyclerView!!.animate().translationX(recyclerView!!.width.toFloat()).setDuration(250).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                currentBrowseDir = parent; loadDirectory(parent)
                recyclerView!!.translationX = -recyclerView!!.width.toFloat()
                recyclerView!!.animate().translationX(0f).setDuration(250).setListener(null).start()
            }
        })
    }

    private fun updateUpButtonState() {
        val btn = fileBrowserDialog?.getButton(AlertDialog.BUTTON_NEGATIVE) ?: return
        val isRoot = currentBrowseDir.absolutePath == Environment.getExternalStorageDirectory().absolutePath
        btn.isEnabled = !isRoot; btn.alpha = if (isRoot) 0.5f else 1.0f
    }

    private fun handleSelectedFolder(folder: File) {
        val modsDir = findMinecraftModsDir(folder)
        targetModsDir = modsDir
        binding.pageHome.btnStartDownload.isEnabled = modsDir != null && !isProcessing
        if (modsDir != null) Toast.makeText(this, "游戏目录已选择", Toast.LENGTH_SHORT).show()
        else showError(Constants.ERROR01)
        fileBrowserDialog?.dismiss()
    }

    private fun findMinecraftModsDir(launcherRoot: File): File? {
        val version = prefs.getString("version_folder", Constants.TARGET_VERSION_DIR) ?: Constants.TARGET_VERSION_DIR
        return UpdateTarget.resolve(launcherRoot, version)?.modsDir
    }
    private fun showError(errorCode: String) {
        LogManager.log("error: $errorCode")
        MaterialAlertDialogBuilder(this, R.style.DialogAnimation).setTitle("意外错误!").setMessage("错误码: $errorCode\n请查看是否是您的问题,如不是,请联系开发者").setPositiveButton("确定", null).show()
    }

    // ========== NeoForge 检查 ==========
    private fun verifyNeoforgeVersion(target: UpdateTarget, callback: (Boolean) -> Unit) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    if (!target.versionDir.isDirectory) return@withContext false
                    val jsonFile = target.versionJson
                    if (!jsonFile.isFile) return@withContext false
                    val jsonContent = jsonFile.readText()
                    val match = Regex("\"--fml\\.neoForgeVersion\",\\s*\"(\\d+\\.\\d+\\.\\d+)\"").find(jsonContent) ?: return@withContext false
                    compareVersion(match.groupValues[1], "21.1.235") >= 0
                } catch (e: Exception) { LogManager.log("NeoForge check error: ${e.message}"); false }
            }
            callback(result)
        }
    }
    private fun findMinecraftDir(start: File): File? {
        val mc = File(start, ".minecraft"); if (mc.exists()) return mc
        val mcAlt = File(start, "minecraft"); return if (mcAlt.exists()) mcAlt else null
    }
    private fun compareVersion(v1: String, v2: String): Int {
        val p1 = v1.split(".").map { it.toIntOrNull() ?: 0 }; val p2 = v2.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(p1.size, p2.size)) { val a = p1.getOrElse(i) { 0 }; val b = p2.getOrElse(i) { 0 }; if (a != b) return a - b }
        return 0
    }

    // ========== 下载与日志 ==========
    private suspend fun fetchServerFileList(): List<String> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(Constants.BASE_URL).build()
            val response = client.newCall(request).execute()
            val code = response.code
            LogManager.log("server status: $code")
            if (response.code != 200) {
                val errorBody = response.body?.string() ?: "无"
                LogManager.log("server error: $code, body: $errorBody")
                return@withContext emptyList()
            }
            val body = response.body?.string() ?: ""
            val matcher = Pattern.compile("<a href=\"([^\"]+)\">").matcher(body)
            val files = mutableListOf<String>()
            while (matcher.find()) matcher.group(1)?.let { if (it.endsWith(".jar")) files.add(java.net.URLDecoder.decode(it, "UTF-8")) }
            LogManager.log("fetched from server: ${files.size} files")
            files
        } catch (e: Exception) {
            LogManager.log("get server file list failed: ${e.javaClass.simpleName} - ${e.message}")
            emptyList()
        }
    }

    private fun getCsvContent(): String {
        // 优先使用用户指定的本地 CSV
        if (prefs.getBoolean("use_local_csv", false)) {
            val path = prefs.getString("local_csv_path", null)
            if (path != null) {
                val file = File(path)
                if (file.exists()) return file.readText()
            }
        }
        // 随后检查云端下载的 CSV，如果有且完整性 OK 就继续使用
        return loadCsvContent(this)
    }

    private suspend fun downloadWithRetry(url: String, mod: ModInfo, destFile: File, maxRetries: Int = 5) {
        var lastEx: Exception? = null
        val chunks = maxOf(2, (mod.size / 524288).toInt()).coerceAtMost(8)
        for (attempt in 1..maxRetries) {
            currentCoroutineContext().ensureActive()
            try {
                DownloadManager(url, mod.size, chunks, true).download(destFile) { }
                check(destFile.length() == mod.size) { "大小校验失败" }
                appendLog("[OK] ${mod.fileName}")
                return
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                lastEx = e
                destFile.delete()
                appendLog("[RETRY $attempt] ${mod.fileName}: ${e.message}")
                if (attempt < maxRetries) delay((1000L * attempt).coerceAtMost(5000))
            }
        }
        throw lastEx ?: java.io.IOException("Download failed")
    }

    private fun startUpdateProcess(target: UpdateTarget) {
        if (isProcessing) return
        // The exact target checked above stays fixed for this complete transaction.
        val modsDir = target.modsDir
        if (!modsDir.isDirectory) { showError(Constants.ERROR01); return }
        isProcessing = true
        binding.pageHome.btnStartDownload.isEnabled = false
        binding.pageHome.progressBar.visibility = View.VISIBLE
        binding.pageHome.progressBar.progress = 0
        binding.pageHome.tvLog.text = "Checking mods..."
        val threadCount = prefs.getInt("thread_limit", prefs.getInt("thread_count", 256)).coerceIn(1, 1024)
        scope.launch {
            try {
                modUpdateMutex.lock()
                try {
                    withContext(Dispatchers.IO + NonCancellable) { ModUpdateTransaction.recoverInterrupted(modsDir) }
                    val serverFiles = fetchServerFileList().toSet()
                    check(serverFiles.isNotEmpty()) { "无法读取服务器模组列表，未修改本地文件" }
                    val csvMods = withContext(Dispatchers.IO) {
                        ModManifest.parse(getCsvContent()).filter { it.name.endsWith(".jar", true) }
                            .map { ModInfo(it.name, it.size, it.md5, it.sha256) }
                    }
                    check(csvMods.isNotEmpty()) { "模组清单为空，未修改本地文件" }
                    val csvSet = csvMods.map { it.fileName }.toSet()
                    val toDownload = filterOutUnchangedMods(modsDir, csvMods)
                    val missing = toDownload.filter { it.fileName !in serverFiles }
                    check(missing.isEmpty()) { "服务器缺少清单中的文件：${missing.joinToString { it.fileName }}" }
                    val removals = withContext(Dispatchers.IO) {
                        if (prefs.getBoolean("clean_orphan_files", true)) {
                            val keep = prefs.getStringSet("mod_whitelist", emptySet()).orEmpty()
                            modsDir.listFiles().orEmpty().filter {
                                it.isFile && it.extension.equals("jar", true) && it.name !in csvSet && it.name !in keep
                            }.map { it.name }
                        } else emptyList()
                    }
                    val completed = AtomicInteger(0)
                    withContext(Dispatchers.IO) {
                        ModUpdateTransaction(modsDir).use { transaction ->
                            val sem = kotlinx.coroutines.sync.Semaphore(threadCount)
                            coroutineScope {
                                toDownload.map { mod -> async {
                                    sem.acquire()
                                    try {
                                        val encoded = URLEncoder.encode(mod.fileName, "UTF-8").replace("+", "%20")
                                        downloadWithRetry(Constants.BASE_URL + encoded, mod, transaction.staged(mod.fileName))
                                        val done = completed.incrementAndGet()
                                        withContext(Dispatchers.Main) {
                                            binding.pageHome.progressBar.progress = done * 100 / toDownload.size.coerceAtLeast(1)
                                            binding.pageHome.tvStatus.text = "$done/${toDownload.size}"
                                        }
                                    } finally { sem.release() }
                                } }.awaitAll()
                            }
                            currentCoroutineContext().ensureActive()
                            if (toDownload.isNotEmpty()) {
                                withContext(Dispatchers.Main) {
                                    binding.pageHome.ldVerify.visibility = View.VISIBLE
                                    binding.pageHome.tvStatus.text = "正在校验文件 SHA..."
                                }
                                withContext(Dispatchers.IO) {
                                    for (mod in toDownload) {
                                        currentCoroutineContext().ensureActive()
                                        val staged = transaction.staged(mod.fileName)
                                        check(FileVerifier().verifyFile(staged, mod.md5, mod.sha256)) {
                                            "SHA 校验失败: ${mod.fileName}"
                                        }
                                    }
                                }
                                withContext(Dispatchers.Main) {
                                    binding.pageHome.ldVerify.visibility = View.GONE
                                }
                            }
                            // A cancellation cannot interrupt the short backup/commit/rollback critical section.
                            withContext(NonCancellable) {
                                transaction.commit(toDownload.map { it.fileName }, removals)
                            }
                        }
                    }
                    appendLog(if (toDownload.isEmpty() && removals.isEmpty()) "All mods are up-to-date!"
                        else "Update completed: ${toDownload.size} installed, ${removals.size} obsolete files removed")
                    binding.pageHome.tvStatus.text = "更新完成"
                    offerResourcePack(target)
                } finally { modUpdateMutex.unlock() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                LogManager.log("update failed (keep/restore old files): ${e.message}")
                appendLog("[FAILED] ${e.message}")
                showError(Constants.ERROR05)
            } finally {
                isProcessing = false
                refreshTargetModsDir()
                binding.pageHome.progressBar.visibility = View.GONE
                binding.pageHome.ldVerify.visibility = View.GONE
            }
        }
    }

    private fun offerResourcePack(target: UpdateTarget) {
        val dest = target.resourcePack
        if (!dest.isFile) MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("安装服务器材质包")
            .setMessage("是否安装内置的服务器材质包？将写入 ${target.versionDir.name} 的 resourcepacks 目录。")
            .setPositiveButton("安装") { _, _ -> scope.launch { installResourcePack(dest) } }
            .setNegativeButton("取消", null).show()
    }

    private suspend fun installResourcePack(dest: File) {
        try {
            withContext(Dispatchers.IO) {
                dest.parentFile?.mkdirs()
                val part = File(dest.parentFile, ".generated-${UUID.randomUUID()}.zip")
                try {
                    resources.openRawResource(R.raw.generated).use { input -> part.outputStream().use { input.copyTo(it) } }
                    java.util.zip.ZipFile(part).use { zip ->
                        check(zip.getEntry("pack.mcmeta") != null) { "材质包缺少 pack.mcmeta" }
                    }
                    currentCoroutineContext().ensureActive()
                    FileSafety.publish(part, dest)
                } finally { part.delete() }
            }
            appendLog("材质包已安装: ${dest.absolutePath}")
            Toast.makeText(this, "材质包安装完成", Toast.LENGTH_SHORT).show()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            appendLog("材质包安装失败: ${e.message}")
            Toast.makeText(this, "材质包安装失败: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private suspend fun filterOutUnchangedMods(modsDir: File, csvMods: List<ModInfo>) = withContext(Dispatchers.IO) {
        csvMods.filterNot { mod -> val local = File(modsDir, mod.fileName); local.exists() && local.length() == mod.size && calculateMD5(local) == mod.md5 }
    }

    private fun calculateMD5(file: File) = try {
        val digest = MessageDigest.getInstance("MD5"); file.inputStream().use { fis -> val buf = ByteArray(8192); var len: Int
            while (fis.read(buf).also { len = it } != -1) digest.update(buf, 0, len) }; digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) { null }

    fun appendLog(msg: String) { runOnUiThread { binding.pageHome.tvLog.text = "${binding.pageHome.tvLog.text}\n$msg"; binding.pageHome.logScroll.post { binding.pageHome.logScroll.fullScroll(View.FOCUS_DOWN) } } }

    private fun exportLogToFile() {
        scope.launch(Dispatchers.IO) {
            try {
                val log = LogManager.getFullLog()
                val exportDir = File(Environment.getExternalStorageDirectory(), "NebulaUpdater")
                if (!exportDir.exists()) exportDir.mkdirs()
                val file = File(exportDir, "nebula_log_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())}.txt")
                FileOutputStream(file).use { it.write(log.toByteArray()) }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "日志已导出: ${file.absolutePath}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "导出失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun loadCsv() {
        val csv = loadCsvContent(this)
        LogManager.log("CSV loaded, length: ${csv.length}")
    }

    override fun onDestroy() {
        android.view.Choreographer.getInstance().removeFrameCallback(lyricFrameCallback)
        handler.removeCallbacks(lyricTicker)
        AudioPlayer.removeObserver(this)
        songCardAnimator?.cancel()
        ChatPage.detach(this)
        if (instance === this) instance = null
        job.cancel()
        super.onDestroy()
    }

    // ==================== 以下为内嵌页面逻辑（社区/商城/我的） ====================
    private fun ensureCommunityLoaded() {
        if (!communityLoaded) {
            communityLoaded = true
            communityBinding.communityRecycler.layoutManager = LinearLayoutManager(this)
            bindCommunityTabs()
            loadCommunityTab("ANNOUNCEMENTS")
        }
    }

    private fun bindCommunityTabs() {
        fun tab(view: TextView, key: String) {
            view.setOnClickListener {
                val tabs: List<TextView> = listOf(communityBinding.tabAnnounce, communityBinding.tabForum, communityBinding.tabRank, communityBinding.tabPlaytime)
                tabs.forEach { tb -> tb.alpha = if (tb == view) 1f else 0.5f }
                // 功能 chip 全部变暗
                listOf(
                    communityBinding.chipTasks, communityBinding.chipPlayers,
                    communityBinding.chipMemorials, communityBinding.chipMyItems,
                    communityBinding.chipPlaytime, communityBinding.chipMarket,
                    communityBinding.chipPolls, communityBinding.chipSeasons,
                    communityBinding.chipSuggestions,
                    communityBinding.chipPvp,
                    communityBinding.chipBindings,
                    communityBinding.chipAfdian,
                    communityBinding.chipYsm,
                    communityBinding.chipChat,
                    communityBinding.chipEmojis,
                    communityBinding.chipCharacter
                ).forEach { it.alpha = 0.5f }
                showCommunityList()
                loadCommunityTab(key)
            }
        }
        tab(communityBinding.tabAnnounce, "ANNOUNCEMENTS")
        tab(communityBinding.tabForum, "FORUM")
        tab(communityBinding.tabRank, "RANK")
        tab(communityBinding.tabPlaytime, "PLAYTIME")
        // 初始状态：第一个 Tab 选中（高亮），其余全部变暗
        communityBinding.tabAnnounce.alpha = 1f
        listOf(
            communityBinding.tabForum, communityBinding.tabRank, communityBinding.tabPlaytime,
            communityBinding.chipTasks, communityBinding.chipPlayers, communityBinding.chipMemorials,
            communityBinding.chipMyItems, communityBinding.chipPlaytime, communityBinding.chipMarket,
            communityBinding.chipPolls, communityBinding.chipSeasons, communityBinding.chipSuggestions,
            communityBinding.chipPvp, communityBinding.chipBindings, communityBinding.chipAfdian,
            communityBinding.chipYsm, communityBinding.chipChat, communityBinding.chipEmojis,
            communityBinding.chipCharacter
        ).forEach { it.alpha = 0.5f }
        // ===== 社区扩展功能入口（点击后整页展示，不是弹窗） =====
        communityBinding.chipTasks.setOnClickListener { openCommunityFeature("tasks") }
        communityBinding.chipPlayers.setOnClickListener { openCommunityFeature("players") }
        communityBinding.chipMemorials.setOnClickListener { openCommunityFeature("memorials") }
        communityBinding.chipMyItems.setOnClickListener { openCommunityFeature("items") }
        communityBinding.chipPlaytime.setOnClickListener { openCommunityFeature("playtime") }
        communityBinding.chipMarket.setOnClickListener { openCommunityFeature("market") }
        communityBinding.chipPolls.setOnClickListener { openCommunityFeature("polls") }
        communityBinding.chipSeasons.setOnClickListener { openCommunityFeature("seasons") }
        communityBinding.chipSuggestions.setOnClickListener { openCommunityFeature("suggestions") }
        communityBinding.chipPvp.setOnClickListener { openCommunityFeature("pvp") }
        communityBinding.chipBindings.setOnClickListener { openCommunityFeature("bindings") }
        communityBinding.chipAfdian.setOnClickListener { openCommunityFeature("afdian") }
        communityBinding.chipChat.setOnClickListener { openCommunityFeature("chat") }
        communityBinding.chipYsm.setOnClickListener { openCommunityFeature("ysm") }
        communityBinding.chipEmojis.setOnClickListener { openCommunityFeature("emojis") }
        communityBinding.chipCharacter.setOnClickListener { openCommunityFeature("character") }
        // 发帖按钮
        communityBinding.fabNewPost.setOnClickListener {
            FeatureDialogs.showNewPost(this) { loadCommunityTab("FORUM") }
        }
    }

    /** 打开社区功能页（整页展示，不是弹窗） */
    private fun openCommunityFeature(type: String) {
        // 高亮：4 个 Tab 与其它 chip 变暗，当前 chip 变亮
        val all = listOf(
            communityBinding.tabAnnounce, communityBinding.tabForum,
            communityBinding.tabRank, communityBinding.tabPlaytime,
            communityBinding.chipTasks, communityBinding.chipPlayers,
            communityBinding.chipMemorials, communityBinding.chipMyItems,
            communityBinding.chipPlaytime, communityBinding.chipMarket,
            communityBinding.chipPolls, communityBinding.chipSeasons,
            communityBinding.chipSuggestions,
            communityBinding.chipPvp,
            communityBinding.chipBindings,
            communityBinding.chipAfdian,
            communityBinding.chipYsm,
            communityBinding.chipChat,
            communityBinding.chipEmojis,
            communityBinding.chipCharacter
        )
        all.forEach { it.alpha = 0.5f }
        val active = when (type) {
            "tasks" -> communityBinding.chipTasks
            "players" -> communityBinding.chipPlayers
            "memorials" -> communityBinding.chipMemorials
            "items" -> communityBinding.chipMyItems
            "playtime" -> communityBinding.chipPlaytime
            "market" -> communityBinding.chipMarket
            "polls" -> communityBinding.chipPolls
            "seasons" -> communityBinding.chipSeasons
            "suggestions" -> communityBinding.chipSuggestions
            "pvp" -> communityBinding.chipPvp
            "bindings" -> communityBinding.chipBindings
            "afdian" -> communityBinding.chipAfdian
            "chat" -> communityBinding.chipChat
            "emojis" -> communityBinding.chipEmojis
            "character" -> communityBinding.chipCharacter
            else -> communityBinding.chipYsm
        }
        active.alpha = 1f

        // 进入功能页时隐藏发帖按钮（只属于论坛 Tab）
        communityBinding.fabNewPost.visibility = View.GONE
        communityBinding.communityRecycler.visibility = View.GONE
        communityBinding.communityEmpty.visibility = View.GONE
        communityBinding.communityProgress.visibility = View.GONE
        communityBinding.featureScroll.visibility = View.VISIBLE
        val c = communityBinding.featureContainer
        when (type) {
            "tasks" -> FeatureDialogs.renderTasksPage(this, c)
            "players" -> FeatureDialogs.renderPlayersPage(this, c)
            "memorials" -> FeatureDialogs.renderMemorialsPage(this, c)
            "items" -> FeatureDialogs.renderMyItemsPage(this, c)
            "playtime" -> FeatureDialogs.renderPlaytimeRewardsPage(this, c)
            "market" -> FeatureDialogs.renderMarketPage(this, c)
            "polls" -> FeatureDialogs.renderPollsPage(this, c)
            "seasons" -> FeatureDialogs.renderSeasonsPage(this, c)
            "suggestions" -> FeatureDialogs.renderSuggestionsPage(this, c)
            "pvp" -> FeatureDialogs.renderPvpPage(this, c)
            "bindings" -> FeatureDialogs.renderGameBindingsPage(this, c)
            "afdian" -> FeatureDialogs.renderAfdianPage(this, c)
            "ysm" -> FeatureDialogs.renderYsmPage(this, c)
            "chat" -> ChatPage.renderConversations(this, c)
            "emojis" -> FeatureDialogs.renderEmojisPage(this, c)
            "character" -> FeatureDialogs.renderCharacterPage(this, c)
        }
    }

    /** 切回社区列表视图 */
    private fun showCommunityList() {
        communityBinding.featureScroll.visibility = View.GONE
        communityBinding.communityRecycler.visibility = View.VISIBLE
    }

    /** 离开社区页（切到底部其它 tab）时也收起发帖按钮 */
    private fun hideForumFab() {
        communityBinding.fabNewPost.visibility = View.GONE
    }

    private fun loadCommunityTab(key: String) {
        // 发帖按钮仅在论坛 Tab 显示
        communityBinding.fabNewPost.visibility = if (key == "FORUM") View.VISIBLE else View.GONE
        communityBinding.communityProgress.visibility = View.VISIBLE
        communityBinding.communityEmpty.visibility = View.GONE
        scope.launch {
            try {
                val requiresAuth = false
                val path = when (key) {
                    "FORUM" -> "/forum/posts?page=1"
                    "RANK" -> "/rank/coins"
                    "PLAYTIME" -> "/rank/playtime"
                    else -> "/announcements"
                }
                val root = api.get(path, requiresAuth = requiresAuth)
                val items = api.extractList(root)
                val list: List<JSONObject> = (0 until items.length()).map { idx -> items.getJSONObject(idx) }
                val rendered: List<CommunityRow> = list.map { obj ->
                    when (key) {
                        "FORUM" -> {
                            val title = HtmlText.plain(api.firstString(obj, "title")).ifBlank { "(无标题)" }
                            communityPostIds[title] = obj.optInt("id", -1)
                            run {
                                val parts = ArrayList<String>()
                                Display.name(obj, "").takeIf { it.isNotBlank() }?.let { parts.add(it) }
                                TimeFmt.server(api.firstString(obj, "created_at")).takeIf { it.isNotBlank() }?.let { parts.add(it) }
                                val lk = obj.optInt("likes", 0)
                                if (lk > 0) parts.add("赞 " + lk)
                                val rc = obj.optInt("reply_count", 0)
                                if (rc > 0) parts.add("回复 " + rc)
                                CommunityRow(title, parts.joinToString(" · "), HtmlText.plain(api.firstString(obj, "content")), obj.optString("avatar", ""))
                            }
                        }
                        "RANK" -> CommunityRow(
                            "#" + obj.optInt("rank", 0) + "  " + (api.firstString(obj, "nickname", "player_name", "username") ?: ""),
                            obj.optInt("coins", 0).toString() + " 喵币", "", obj.optString("avatar", "")
                        )
                        "PLAYTIME" -> {
                            val seconds = obj.optLong("seconds", 0)
                            CommunityRow(
                                "#" + obj.optInt("rank", 0) + "  " + (api.firstString(obj, "player_name", "nickname") ?: ""),
                                (seconds / 3600).toString() + "小时" + ((seconds % 3600) / 60) + "分", "", obj.optString("avatar", "")
                            )
                        }
                        else -> CommunityRow(
                            HtmlText.plain(api.firstString(obj, "title")).ifBlank { "公告" },
                            TimeFmt.server(api.firstString(obj, "created_at")),
                            HtmlText.plain(api.firstString(obj, "content")), null
                        )
                    }
                }
                renderCommunity(rendered)
            } catch (e: Exception) {
                LogManager.log("[Community] load failed: " + e.message)
                communityBinding.communityProgress.visibility = View.GONE
                communityBinding.communityEmpty.visibility = View.VISIBLE
                communityBinding.communityEmpty.text = "加载失败：" + e.message
            }
        }
    }

    private fun renderCommunity(items: List<CommunityRow>) {
        communityBinding.communityProgress.visibility = View.GONE
        if (items.isEmpty()) {
            communityBinding.communityEmpty.visibility = View.VISIBLE
            communityBinding.communityEmpty.text = "暂无内容"
            communityBinding.communityRecycler.adapter = null
            return
        }
        communityBinding.communityEmpty.visibility = View.GONE
        communityBinding.communityRecycler.adapter = InlineItemAdapter(items.map { InlineItem(it.title, it.subtitle, it.detail, it.avatar) }) { item ->
            val pid = communityPostIds[item.title]
            if (pid != null && pid > 0) {
                // 论坛帖子 → 打开详情（含图片 / 点赞 / 回复）
                ForumPostDialog.show(this, api, pid)
            } else if (item.detail.isNotBlank()) {
                MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
                    .setTitle(item.title)
                    .setMessage(item.subtitle + "\n\n" + item.detail)
                    .setPositiveButton("好的", null)
                    .show()
            }
        }
    }

    // ==================== 商城（内嵌页） ====================

    private fun ensureShopLoaded() {
        if (!shopLoaded) {
            shopLoaded = true
            shopBinding.shopRecycler.layoutManager = LinearLayoutManager(this)
            loadRedeemRate()
            loadShopItems()
        }
    }

    private fun loadRedeemRate() {
        scope.launch {
            try {
                val root = LoadingOverlay.quiet { api.get("/redeem/rate", requiresAuth = false) }
                val rate = root.getJSONObject("data").optInt("rate", 10)
                shopBinding.tvRedeemRate.text = "兑换比例 1:$rate"
            } catch (e: Exception) {
                shopBinding.tvRedeemRate.text = "兑换比例未知"
            }
        }
    }

    private fun loadShopItems() {
        if (!session.isLoggedIn) {
            shopBinding.shopEmpty.visibility = View.VISIBLE
            shopBinding.shopEmpty.text = "商城需要登录后浏览\n\n点击「我的」页登录（支持 QQ 快捷登录）"

            shopBinding.shopRecycler.adapter = null
            return
        }
        shopBinding.shopProgress.visibility = View.VISIBLE
        shopBinding.shopEmpty.visibility = View.GONE
        scope.launch {
            try {
                val root = LoadingOverlay.quiet { api.get("/shop/items") }  // 商店页自带进度条
                val items = api.extractList(root)
                val list: List<JSONObject> = (0 until items.length()).map { idx -> items.getJSONObject(idx) }
                val rendered: List<InlineItem> = list.map { obj ->
                    val price = obj.optInt("price", -1)
                    val desc = api.firstString(obj, "description") ?: ""
                    val sub = buildString {
                        append(desc)
                        if (price >= 0) {
                            if (isNotEmpty()) append(" · ")
                            append("价格 ").append(price).append(" 喵币")
                        }
                    }
                    InlineItem(
                        api.firstString(obj, "name") ?: "商品",
                        sub,
                        "id=" + obj.optInt("id", 0)
                    )
                }
                shopBinding.shopProgress.visibility = View.GONE
                shopBinding.shopRecycler.adapter = InlineItemAdapter(rendered) { item ->
                    scope.launch {
                        try {
                            val id = item.detail.removePrefix("id=").toInt()
                            MaterialAlertDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                                .setTitle("确认购买")
                                .setMessage("购买「" + item.title + "」？\n\n" + item.subtitle)
                                .setPositiveButton("购买") { _, _ ->
                                    FeatureDialogs.buyShopItem(this@MainActivity, id, item.title)
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        } catch (e: Exception) { }
                    }
                }
            } catch (e: Exception) {
                shopBinding.shopProgress.visibility = View.GONE
                shopBinding.shopEmpty.visibility = View.VISIBLE
                shopBinding.shopEmpty.text = "加载失败：" + e.message
            }
        }
    }

    // ==================== 我的（登录/资料） ====================

    /** 刷新主页整合包状态卡 */
    private fun refreshProfileUI() {
        if (session.isLoggedIn) {
            val profileOwner = session.sessionId
            profileBinding.tvNickname.text = session.username
            profileBinding.tvBio.text = "已登录"
            // 已登录：保留 QQ 入口用于"绑定 / 更换 QQ"（一键绑定，无需账号密码）
            profileBinding.btnLogin.visibility = View.VISIBLE
            profileBinding.btnLogin.text = "绑定 QQ"
            profileBinding.btnLogout.visibility = View.VISIBLE
            // 检测 QQ 绑定状态与余额（字段名兼容：qq_nickname / qq / qqNickname / bound_qq…）
            scope.launch {
                try {
                    val root = LoadingOverlay.quiet { api.get("/user/profile") }
                    if (!session.isLoggedIn || session.sessionId != profileOwner) return@launch
                    val data = root.optJSONObject("data")
                    // 头像：avatar 是文件名，解析为 /user/avatar/{filename}
                    val av = data?.optString("avatar", "") ?: ""
                    if (av.isNotBlank()) {
                        AvatarLoader.load(profileBinding.ivAvatar, av)
                    } else {
                        // 无头像时回到默认人形图标，同时清掉旧图，避免残留方图
                        profileBinding.ivAvatar.setImageResource(R.drawable.ic_person)
                    }
                    // 遍历所有键，找出「含 qq 且值有效」的字段
                    var qq = ""
                    if (data != null) {
                        val keys = data.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (!k.contains("qq", ignoreCase = true)) continue
                            val v = data.opt(k)?.toString()?.trim() ?: ""
                            if (v.isNotEmpty() && v != "null" && v != "0" && v != "false") {
                                qq = v
                                break
                            }
                        }
                    }
                    // 余额字段兼容：服务端实际使用 coins（历史上有 balance 写法）
                    val balance = if (data != null)
                        (api.firstString(data, "coins", "balance", "coin", "money", "points") ?: "")
                    else ""
                    data?.optInt("id", 0)?.let { uid ->
                        if (uid > 0) {
                            prefs.edit().putInt("my_user_id", uid).apply()
                            // 拿到账号 ID → 设备码可派生 → 立即向私聊服务端登记。
                            // 幂等：登记过就直接返回；失败不影响本页功能，下次再试。
                            Thread { ChatDeviceRegistry.ensureRegistered(this@MainActivity) }.start()
                        }
                    }
                    // 私聊身份用 username（/player/info 的键）
                    val uname = data?.optString("username", "").orEmpty()
                    if (!uname.isNullOrBlank()) {
                        prefs.edit().putString("my_player_name", uname).apply()
                    }
                    LogManager.log("[PROFILE] raw=$data")
                    // 喵币数额显示在称号右侧
                    profileBinding.tvCoins.text =
                        if (balance.isNotBlank()) "$balance 喵币" else "-- 喵币"
                    val parts = mutableListOf<String>()
                    parts.add("已登录")
                    if (balance.isNotBlank()) parts.add("喵币 $balance")
                    if (qq.isNotBlank()) {
                        parts.add("已绑定 QQ：$qq")
                        // 已绑定 → 隐藏绑定按钮
                        profileBinding.btnLogin.visibility = View.GONE
                    } else {
                        // 未绑定 → 显示绑定按钮
                        profileBinding.btnLogin.visibility = View.VISIBLE
                        profileBinding.btnLogin.text = "绑定 QQ"
                    }
                    profileBinding.tvBio.text = parts.joinToString(" · ")
                    LogManager.log("[PROFILE] qq=$qq balance=$balance")
                    // 称号：优先 profile.title（服务端真实佩戴字段），兜底查 /titles/mine
                    var wornName = data?.optString("title", "") ?: ""
                    if (wornName.isBlank()) {
                        try {
                            val tRoot = LoadingOverlay.quiet { api.get("/titles/mine") }
                            val tData = tRoot.opt("data")
                            val arr = when (tData) {
                                is org.json.JSONArray -> tData
                                is org.json.JSONObject -> tData.optJSONArray("items")
                                    ?: tData.optJSONArray("titles") ?: tData.optJSONArray("list")
                                else -> null
                            }
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val o = arr.optJSONObject(i) ?: continue
                                    val worn = o.optInt("worn", 0) == 1 || o.optBoolean("worn", false)
                                    if (worn) {
                                        wornName = api.firstString(o, "name", "title", "title_name") ?: ""
                                        if (wornName.isNotBlank()) break
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            // 忽略，保持默认文案
                        }
                    }
                    profileBinding.tvMyTitle.text = if (wornName.isNotBlank()) wornName else "点击设置称号"
                } catch (e: Exception) {
                    // 检测失败忽略（按钮保持可见）
                    LogManager.log("[PROFILE] fetch failed: ${e.message}")
                }
            }
        } else {
            profileBinding.tvNickname.text = "未登录"
            profileBinding.tvBio.text = "登录星灯云浪，同步你的喵币与称号"
            profileBinding.tvMyTitle.text = "点击设置称号"
            profileBinding.tvCoins.text = "-- 喵币"
            profileBinding.btnLogin.visibility = View.VISIBLE
            profileBinding.btnLogin.text = "登录 / 注册"
            profileBinding.btnLogout.visibility = View.GONE
        }
    }

    /** 查看账户详细信息（/user/profile 全字段） */
    /** 调试开关开启时，把当前 token 打进日志（供 adb 抓取） */
    private fun maybeLogToken() {
        if (!LogManager.verboseEnabled) return
        val t = session.accessToken
        val r = session.refreshToken
        // 令牌是要害凭据，必须用 DEBUG 级别：
        // LogManager 会在 debug_log 关闭时直接丢弃 DEBUG，
        // 等于多一道保险 —— 即使哪天这个函数被别处调用，也不会漏进导出日志。
        if (t.isNotBlank()) LogManager.d("[Debug] USER-TOKEN: $t")
        if (r.isNotBlank()) LogManager.d("[Debug] USER-REFRESH: $r")
        LogManager.d("[Debug] ACCESS-INFO: ${jwtInfo(t)}")
        LogManager.d("[Debug] REFRESH-INFO: ${jwtInfo(r)}")
    }

    /** 解码 JWT payload（不校验签名）：输出 type / iat / exp / 有效期 / 剩余时间 */
    private fun jwtInfo(token: String): String {
        if (token.isBlank()) return "(空)"
        return try {
            val parts = token.split(".")
            if (parts.size < 2) return "(非 JWT：$token)"
            val payload = String(
                android.util.Base64.decode(
                    parts[1],
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                )
            )
            val o = org.json.JSONObject(payload)
            val exp = o.optLong("exp", 0L)
            val iat = o.optLong("iat", 0L)
            val now = System.currentTimeMillis() / 1000
            val ttl = if (exp > 0 && iat > 0) "${(exp - iat) / 60} 分钟" else "未知"
            val left = if (exp > 0) "${(exp - now) / 60} 分钟后过期" else "无 exp"
            "type=${o.optString("type")} iat=$iat exp=$exp 有效期=$ttl 剩余=$left payload=$payload"
        } catch (e: Exception) {
            "解析失败: ${e.message}"
        }
    }

    /** 登录已过期（refresh 也失败）：清理会话并刷新界面，提示重新登录 */
    fun onSessionExpired() {
        if (!session.isLoggedIn) return
        session.logout()
        refreshProfileUI()
        LogManager.log("[AUTH] session expired, login state cleared")
        Toast.makeText(this, "登录已过期，请重新登录", Toast.LENGTH_LONG).show()
    }

    private fun showProfileDetail() {
        if (!session.isLoggedIn) {
            Toast.makeText(this, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            try {
                val root = LoadingOverlay.quiet { api.get("/user/profile") }
                val data = root.optJSONObject("data") ?: root
                // 字段中文标签（原来直接打印 JSON key，全是英文，看不懂）
                val label = mapOf(
                    "id" to "用户 ID",
                    "username" to "用户名",
                    "nickname" to "昵称",
                    "email" to "邮箱",
                    "avatar" to "头像",
                    "bio" to "个人简介",
                    "coins" to "喵币",
                    "exp" to "经验值",
                    "level" to "等级",
                    "next_level_exp" to "升级所需经验",
                    "role" to "角色",
                    "title" to "当前称号",
                    "theme_color" to "主题色",
                    "qq_bound" to "已绑定 QQ",
                    "created_at" to "注册时间",
                    "last_login" to "上次登录",
                    "playtime" to "游玩时长"
                )
                val sb = StringBuilder()
                // 重要的先摆前面 → 等级 / 简介 / 喵币 / 称号
                val priority = listOf("level", "exp", "next_level_exp", "bio", "coins", "title",
                    "username", "nickname", "email", "role", "qq_bound", "created_at", "last_login", "id")
                val done = mutableSetOf<String>()
                fun appendKey(k: String) {
                    if (!done.add(k)) return
                    val v = data.opt(k)?.toString()?.trim() ?: ""
                    if (v.isBlank() || v == "null" || v == "{}" || v == "[]") return
                    val shown = when (k) {
                        "qq_bound" -> if (v == "true") "是" else "否"
                        else -> v
                    }
                    sb.append("• ").append(label[k] ?: k).append("：").append(shown).append("\n\n")
                }
                priority.forEach { appendKey(it) }
                val keys = data.keys()
                while (keys.hasNext()) appendKey(keys.next())
                if (sb.isEmpty()) sb.append("（暂无数据）")
                www.xdyl.hygge.com.appearance.UiDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                    .setTitle("账户详细信息")
                    .setMessage(sb.toString())
                    .setPositiveButton("关闭", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "获取失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showLoginDialog() {
        val input = android.widget.LinearLayout(this)
        input.orientation = android.widget.LinearLayout.VERTICAL
        input.setPadding(48, 24, 48, 0)
        val etUser = com.google.android.material.textfield.TextInputEditText(this)
        etUser.hint = "账号（邮箱或用户名）"
        etUser.setTextColor(0xFFFFFFFF.toInt())
        val etPass = com.google.android.material.textfield.TextInputEditText(this)
        etPass.hint = "密码"
        etPass.setTextColor(0xFFFFFFFF.toInt())
        etPass.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        input.addView(etUser)
        input.addView(etPass)
        val btnQQ = com.google.android.material.button.MaterialButton(this)
        btnQQ.text = "使用 QQ 登录"
        btnQQ.setTextColor(0xFFA0C4FF.toInt())
        btnQQ.setBackgroundColor(0xFF2A2A2A.toInt())
        val lp = android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = 24
        btnQQ.layoutParams = lp
        input.addView(btnQQ)

        val dialog = MaterialAlertDialogBuilder(this, R.style.DialogAnimation)
            .setTitle("登录星灯云浪")
            .setView(input)
            .setPositiveButton("登录", null)
            .setNeutralButton("忘记密码") { _, _ -> FeatureDialogs.showPasswordReset(this) }
            .setNegativeButton("取消", null)
            .create()

        btnQQ.setOnClickListener {
            LogManager.log("[QQ] user clicked QQ login button")
            dialog.dismiss()
            MaterialAlertDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                .setTitle("使用 QQ 登录")
                .setMessage(
                    "请确保该 QQ 账号已经绑定到你的账户。\n\n" +
                        "· 已绑定：扫码后直接登录\n" +
                        "· 未绑定：扫码后需用账号密码完成一次绑定\n\n" +
                        "如尚未绑定，请点【否】，先用账号密码登录后在「我的」页绑定 QQ。"
                )
                .setPositiveButton("是，继续") { _, _ -> beginQQLogin() }
                .setNegativeButton("否", null)
                .show()
        }

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val account = etUser.text?.toString()?.trim() ?: ""
                val password = etPass.text?.toString() ?: ""
                if (account.isEmpty() || password.isEmpty()) {
                    Toast.makeText(this, "请填写账号和密码", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                profileBinding.tvProfileStatus.text = "登录中..."
                scope.launch {
                    try {
                        api.login(account, password)

                        // 登录成功**不再**自动备份私钥。
                        //
                        // 曾经这里的做法是"登录成功即用登录密码加密并把私钥上传服务端"，
                        // 这样做的问题很明确：用户什么都没点，私钥就已经离开这台设备了。
                        // 私钥出设备必须是用户明确知情并主动发起的行为，因此改为：
                        // 「我的 → 账户设置 → 聊天密钥备份」里手动触发，且需要用户
                        // 单独输入一次备份密码，不复用登录密码。
                        refreshProfileUI()
                        profileBinding.tvProfileStatus.text = "登录成功"
                        shopLoaded = false
                        dialog.dismiss()
                        Toast.makeText(this@MainActivity, "欢迎，" + session.username, Toast.LENGTH_SHORT).show()
                        // 只提醒，不代替用户动手：私钥是否离开设备必须由用户自己决定。
                        // 已备份过（有恢复码记录）就不再打扰。
                        if (ChatKeyBackupService.savedCode(this@MainActivity) == null) {
                            AppDialogs.confirm(
                                this@MainActivity,
                                "建议备份聊天密钥",
                                "私聊密钥只保存在这台手机上。卸载应用、清除数据或换机后，" +
                                        "原密钥会永久丢失，之前的历史消息将无法再解密。\n\n" +
                                        "现在去「我的 → 账户设置 → 聊天密钥备份」做一次备份吗？",
                                "去备份",
                                "稍后再说"
                            ) {
                                FeatureDialogs.showKeyBackup(this@MainActivity)
                            }
                        }
                    } catch (e: Exception) {
                        profileBinding.tvProfileStatus.text = "登录失败：" + e.message
                        Toast.makeText(this@MainActivity, "登录失败：" + e.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        dialog.show()
    }

    /**
     * 展示一次性恢复码。
     *
     * 这个码只在生成时展示，之后只能去设置页再看（本地留了一份）。
     * 用户必须抄下来 —— 它是密码之外唯一能恢复私钥的凭据。
     */
    private fun showRecoveryCodeDialog(code: String) {
        val formatted = ChatKeyBackup.formatCode(code)
        // 弹窗出现的同时把码放进剪贴板，用户直接去粘贴保存即可
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("恢复码", formatted))
        Toast.makeText(this, "恢复码已复制到剪贴板", Toast.LENGTH_SHORT).show()
        AppDialogs.tip(
            this,
            title = "请保存恢复码",
            message = "聊天密钥已加密备份到服务器。\n" +
                    "请把下面这串恢复码抄下来，离线保存：\n" +
                    formatted + "\n" +
                    "它的作用：以后卸载重装、或忘记登录密码时，" +
                    "凭这串码就能把聊天密钥恢复回来。\n" +
                    "注意：服务器只存加密后的备份，没有这串码、" +
                    "也没有密码的话，任何人都无法恢复你的私钥。",
            button = "我已抄好"
        )
    }

    /** QQ 登录：内置 WebView 打开授权页，完成后自动返回 */
    private fun beginQQLogin() {
        LogManager.log("[QQ] beginQQLogin start")
        val sessionId = java.util.UUID.randomUUID().toString()
        profileBinding.tvProfileStatus.text = "正在打开 QQ 授权..."
        scope.launch {
            try {
                val url = api.startQQLogin(sessionId)
                withContext(Dispatchers.Main) {
                    val intent = android.content.Intent(this@MainActivity, QqWebviewActivity::class.java)
                        .putExtra(QqWebviewActivity.EXTRA_URL, url)
                        .putExtra(QqWebviewActivity.EXTRA_SESSION, sessionId)
                    qqLoginLauncher.launch(intent)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    profileBinding.tvProfileStatus.text = "QQ 登录失败：" + e.message
                    Toast.makeText(this@MainActivity, "QQ 登录失败：" + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 刷新「我的通知」按钮上的未读数徽标 */
    private fun refreshUnreadBadge(count: Int) {
        profileBinding.btnNotifications.text = if (count > 0) "我的通知（" + count + "）" else "我的通知"
    }

    private var unreadHandler: android.os.Handler? = null
    private var unreadTick = 0
    private val unreadPollTask = object : Runnable {
        override fun run() {
            if (session.isLoggedIn && !isFinishing && !isDestroyed) {
                scope.launch {
                    runCatching { LoadingOverlay.quiet { api.notificationsUnread() } }.onSuccess { u ->
                        val c = u.optInt("count", u.optJSONObject("data")?.optInt("count", 0) ?: 0)
                        refreshUnreadBadge(c)
                    }
                }
            }
            unreadHandler?.postDelayed(this, 30_000L)
        }
    }

    /** 启动未读通知轮询（每 30 秒，对齐官方客户端） */
    private fun startUnreadPolling() {
        stopUnreadPolling()
        unreadHandler = android.os.Handler(android.os.Looper.getMainLooper())
        unreadHandler?.post(unreadPollTask)
    }

    private fun stopUnreadPolling() {
        unreadHandler?.removeCallbacks(unreadPollTask)
        unreadHandler = null
    }

    private fun showNotifications() {
        if (!session.isLoggedIn) {
            Toast.makeText(this, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            try {
                val root = LoadingOverlay.quiet { api.get("/notifications") }
                runCatching { LoadingOverlay.quiet { api.notificationsUnread() } }.onSuccess { u ->
                    val c = u.optInt("count", u.optJSONObject("data")?.optInt("count", 0) ?: 0)
                    if (c > 0) profileBinding.btnNotifications.text = "我的通知（" + c + "）"
                }
                val items = api.extractList(root)
                val sb = StringBuilder()
                for (i in 0 until items.length()) {
                    val o = items.getJSONObject(i)
                    sb.append("• ").append(api.firstString(o, "title", "content") ?: "").append("\n")
                    if (sb.length > 800) { sb.append("..."); break }
                }
                // 与服务端契约：POST /notifications/read {all:true} 才会全部标记已读；
                // 参数不匹配时服务端返回 200 但不会改任何记录。
                // 另外打开通知窗口后应立即标记已读（官方客户端行为），而不是等点按钮。
                MaterialAlertDialogBuilder(this@MainActivity, R.style.DialogAnimation)
                    .setTitle("我的通知")
                    .setMessage(if (sb.isBlank()) "暂无通知" else sb.toString())
                    .setPositiveButton("标记已读") { _, _ ->
                        scope.launch {
                            runCatching { LoadingOverlay.quiet { api.post("/notifications/read", JSONObject().put("all", true)) } }
                            refreshUnreadBadge(0)
                        }
                    }
                    .setNegativeButton("关闭", null)
                    .show()
                scope.launch {
                    runCatching { LoadingOverlay.quiet { api.post("/notifications/read", JSONObject().put("all", true)) } }
                    refreshUnreadBadge(0)
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "通知加载失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 社区/榜单行数据（带头像） */
    data class CommunityRow(
        val title: String,
        val subtitle: String,
        val detail: String,
        val avatar: String? = null
    )

    data class InlineItem(val title: String, val subtitle: String, val detail: String, val avatar: String? = null)

    /** 通用行适配器（社区/商城共用） */
    inner class InlineItemAdapter(
        private val items: List<InlineItem>,
        private val onClick: (InlineItem) -> Unit
    ) : RecyclerView.Adapter<InlineItemAdapter.VH>() {

        inner class VH(val row: LinearLayout) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 28, 36, 28)
                // MD 观感：圆角卡片（12dp）
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 12 * ctx.resources.displayMetrics.density
                    setColor(0xFF2A2A2A.toInt())
                }
            }
            val lp = RecyclerView.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = 12
            row.layoutParams = lp
            return VH(row)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.row.removeAllViews()
            val ctx = holder.row.context
            // 标题行：头像 + 标题（排行榜 / 帖子都带头像）
            val titleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            if (!item.avatar.isNullOrBlank()) {
                val d = ctx.resources.displayMetrics.density
                val av = AvatarView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt()).apply {
                        marginEnd = (10 * d).toInt()
                    }
                }
                av.bind(item.title, item.avatar, 13f)
                titleRow.addView(av)
            }
            titleRow.addView(TextView(ctx).apply {
                setTextColor(0xFFA0C4FF.toInt())
                textSize = 16f
                RichText.apply(this, item.title)
            })
            holder.row.addView(titleRow)
            if (item.subtitle.isNotBlank()) {
                holder.row.addView(TextView(ctx).apply {
                    setTextColor(0xCCFFFFFF.toInt())
                    textSize = 13f
                    setPadding(0, 6, 0, 0)
                    RichText.apply(this, item.subtitle)
                })
            }
            if (item.detail.isNotBlank() && !item.detail.startsWith("id=")) {
                // 提取 Markdown 图片（表情 / 上传图），文字部分剥离语法
                val imgRegex = Regex("!\\[.*?]\\((.*?)\\)")
                val textOnly = item.detail.replace(imgRegex, "").trim()
                if (textOnly.isNotBlank()) {
                    holder.row.addView(TextView(ctx).apply {
                        setTextColor(0x99FFFFFF.toInt())
                        textSize = 12f
                        setPadding(0, 6, 0, 0)
                        RichText.apply(this, if (textOnly.length > 80) textOnly.take(80) + "…" else textOnly)
                    })
                }
                imgRegex.findAll(item.detail).take(2).forEach { m ->
                    val iv = android.widget.ImageView(ctx).apply {
                        adjustViewBounds = true
                        maxHeight = (140 * ctx.resources.displayMetrics.density).toInt()
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 16f
                            setColor(0xFF1E1E1E.toInt())
                            setStroke(2, 0xFF3A3A3A.toInt())
                        }
                        clipToOutline = true
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 10 }
                    }
                    holder.row.addView(iv)
                    SimpleImageLoader.load(ctx, m.groupValues[1], iv)
                    // 长按图片 → 图片操作菜单（查看源码/下载/指定下载/删除缓存）
                    iv.setOnLongClickListener {
                        ImageActions.showMenu(this@MainActivity, m.groupValues[1], m.value)
                        true
                    }
                }
            }
            holder.row.setOnClickListener { onClick(item) }
        }
    }

    // ==================== 一键全自动流程（mods.json 驱动） ====================

    /**
     * 全自动：拉 mods.json → 需要时装整合包（fclcore）→ 增量同步 new_mod/tacz → removed 清理。
     * 用户只需选过一次启动器根目录（.minecraft 所在处），其余全自动。
     */

}
