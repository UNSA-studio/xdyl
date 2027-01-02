package www.xdyl.hygge.com

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

/**
 * 【私聊页面】（Material Design 3 风格）
 *
 * 会话列表：MaterialCardView（大圆角 + 描边 + 涟漪）+ 圆形字母头像 + 未读胶囊
 * 聊天窗口：MaterialToolbar 顶栏 + 圆角气泡 + TextInputLayout 输入框 + FAB 发送
 *
 * 身份标识统一用主站 username（/player/info/{username} 的键）。
 */
object ChatPage {

    // 沿用 App 既有配色（与其它页面完全一致，不引入新的底色层）
    private val SURFACE = 0xFF1E1E1E.toInt()          // = background_dark
    private val SURFACE_CONTAINER = 0xFF1E1E1E.toInt() // 不再额外铺一层
    private val SURFACE_HIGH = 0xFF2A2A2A.toInt()      // = card_background
    private val PRIMARY = 0xFFA0C4FF.toInt()
    private val ON_PRIMARY = 0xFF0A1929.toInt()
    private val ON_SURFACE = 0xFFFFFFFF.toInt()
    private val ON_SURFACE_VARIANT = 0xFF888888.toInt()
    private val HINT_COLOR = 0xFF6B6B6B.toInt()  // 与项目其他对话框的 hint 一致
    private val OUTLINE = 0xFF3A3A3A.toInt()
    private val OUT_BUBBLE = 0xFF333333.toInt()        // 与对方气泡同底色，靠右区分即可

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    // ==================== 头像 ====================
    /** 玩家 username -> avatar 文件名（内存 + 磁盘持久化，重启后不用重新查） */
    private val avatarCache = java.util.concurrent.ConcurrentHashMap<String, String>().apply {
        try {
            App.ctx.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                if (k != null && v is String && v.isNotBlank()) put(k, v)
            }
        } catch (e: Throwable) {
        }
    }

    private const val AVATAR_PREFS = "xdyl_avatar_map"

    private fun rememberAvatar(username: String, file: String) {
        avatarCache[username] = file
        try {
            App.ctx.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE)
                .edit().putString(username, file).apply()
        } catch (e: Throwable) {
        }
    }

    /** 清理全局缓存时调用：清空头像映射（内存 + 磁盘） */
    fun clearAvatarCache() {
        avatarCache.clear()
        try {
            App.ctx.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        } catch (e: Throwable) {
        }
    }
    private val avatarLoading = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val avatarWaiters = mutableMapOf<String, MutableList<(String) -> Unit>>()
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val avatarClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 取某玩家的头像文件名；未命中时后台请求，拿到后回调 */
    fun peerAvatar(username: String, onReady: (String) -> Unit) {
        if (username.isBlank()) return
        avatarCache[username]?.let { onReady(it); return }
        synchronized(avatarLoading) {
            avatarWaiters.getOrPut(username) { mutableListOf() }.add(onReady)
            if (avatarLoading.putIfAbsent(username, true) != null) return
        }
        Thread {
            var result: String? = null
            try {
                val url = "https://login.lanternwaves.fun/player/info/" + android.net.Uri.encode(username)
                avatarClient.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) {
                        val value = org.json.JSONObject(r.body?.string().orEmpty()).optJSONObject("data")
                            ?.optString("avatar", "")?.trim().orEmpty()
                        if (value.isNotEmpty()) { rememberAvatar(username, value); result = value }
                    }
                }
            } catch (e: Exception) { LogManager.w("[CHAT] avatar fetch failed ${e.message}") }
            finally {
                val waiters = synchronized(avatarLoading) {
                    avatarLoading.remove(username)
                    avatarWaiters.remove(username).orEmpty().toList()
                }
                result?.let { avatar -> uiHandler.post { waiters.forEach { it(avatar) } } }
            }
        }.start()
    }

    // ==================== 会话列表 ====================

    private var convRefreshHandler: android.os.Handler? = null
    private var convNetTick = 0
    private val convRefreshTask = object : Runnable {
        override fun run() {
            val c = lastConvContainer
            if (c != null && c.isAttachedToWindow) {
                refreshConversationList(c)
                // 每 8 个 tick（约 32 秒）向后端同步一次：
                // 以前只在进入聊天窗口时才 pull，停在列表页永远收不到新消息。
                convNetTick++
                if (convNetTick % 8 == 0) {
                    val act = c.context as? AppCompatActivity
                    if (act != null) {
                        Thread {
                            val outcome = try {
                                pullMessages(act, "")
                            } catch (e: Exception) {
                                LogManager.w("[CHAT] list sync failed: ${e.message}")
                                PullOutcome(false, false)
                            }
                            if (outcome.updated) {
                                act.runOnUiThread {
                                    lastConvContainer?.let { refreshConversationList(it) }
                                }
                            }
                        }.start()
                    }
                }
            }
            convRefreshHandler?.postDelayed(this, 4000L)
        }
    }

    @Volatile
    private var lastConvContainer: LinearLayout? = null

    fun startConversationAutoRefresh() {
        stopConversationAutoRefresh()
        convRefreshHandler = android.os.Handler(android.os.Looper.getMainLooper()).also {
            it.postDelayed(convRefreshTask, 1500L)
        }
    }

    fun stopConversationAutoRefresh() {
        convRefreshHandler?.removeCallbacks(convRefreshTask)
        convRefreshHandler = null
    }

    private var activeDialog: android.app.Dialog? = null

    fun resumeIfVisible() {
        if (lastConvContainer?.isShown == true) startConversationAutoRefresh()
    }

    fun detach(activity: AppCompatActivity) {
        if (lastConvContainer?.context === activity) {
            stopConversationAutoRefresh()
            lastConvContainer = null
        }
        if (activeDialog?.context === activity) { activeDialog?.dismiss(); activeDialog = null }
    }

    fun resetForAccountChange() {
        stopConversationAutoRefresh()
        uiHandler.post {
            activeDialog?.dismiss()
            activeDialog = null
            lastConvContainer?.removeAllViews()
            lastConvContainer = null
        }
        ChatCrypto.clearSessionKeys()
    }

    fun renderConversations(activity: AppCompatActivity, container: LinearLayout) {
        lastConvContainer = container
        container.removeAllViews()
        container.setBackgroundColor(SURFACE)

        // 顶部：标题 + 新建按钮（MD 风格）
        val headerWrap = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 12), dp(activity, 8))
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = "私聊"
            setTextColor(ON_SURFACE)
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val server = ChatApi.serverBase(activity)
        titleCol.addView(TextView(activity).apply {
            text = if (server.isBlank()) "未配置服务器" else server
            setTextColor(if (server.isBlank()) 0xFFE57373.toInt() else ON_SURFACE_VARIANT)
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        header.addView(titleCol)

        val btnNew = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_edit)
            background = circleRipple(activity, SURFACE_HIGH)
            imageTintList = android.content.res.ColorStateList.valueOf(PRIMARY)
            setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 12))
            layoutParams = LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48))
            contentDescription = "新建会话"
            setOnClickListener { showNewChatDialog(activity, container) }
        }
        header.addView(btnNew)
        headerWrap.addView(header)
        headerWrap.addView(compatBar(activity))
        container.addView(headerWrap)

        val peers = ChatStore.loadIndex(activity)
        if (peers.isEmpty()) {
            container.addView(emptyState(activity, "还没有会话\n点右上角新建，输入对方的 username"))
            startConversationAutoRefresh()
            return
        }
        container.tag = peers.hashCode()
        peers.forEach { peer ->
            container.addView(peerCard(activity, peer))
        }
        startConversationAutoRefresh()
    }

    /** 「更好的兼容性」全局开关（账号级设置）+ 圆圈问号帮助按钮。 */
    private fun compatBar(activity: AppCompatActivity): View {
        val prefs = activity.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), 0, dp(activity, 8), dp(activity, 4))
        }
        row.addView(TextView(activity).apply {
            text = "更好的兼容性"
            setTextColor(ON_SURFACE)
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = com.google.android.material.switchmaterial.SwitchMaterial(activity).apply {
            isChecked = prefs.getBoolean("chat_compatibility_mode", false)
            contentDescription = "更好的兼容性"
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("chat_compatibility_mode", checked).apply()
                if (checked) showCompatibilityDialog(activity)
                Thread {
                    try {
                        if (checked) {
                            val priv = ChatCrypto.exportPrivateKeyPkcs8() ?: return@Thread
                            val pub = ChatCrypto.exportPublicKeySpki() ?: return@Thread
                            val blob = ChatKeyBackup.encrypt(priv, "compat:" + android.provider.Settings.Secure.getString(
                                activity.contentResolver, android.provider.Settings.Secure.ANDROID_ID) + ":" + activity.packageName)
                            ChatApi.uploadCompatKey(activity, blob, "pbkdf2-sha256:210000:aes256-gcm",
                                ChatCrypto.currentAlgorithm(),
                                android.util.Base64.encodeToString(pub, android.util.Base64.NO_WRAP))
                        } else {
                            ChatApi.deleteCompatKey(activity)
                        }
                    } catch (e: Exception) { LogManager.w("[CHAT] compat switch sync failed: ${e.message}") }
                }.start()
            }
        }
        row.addView(sw)
        row.addView(ImageButton(activity).apply {
            setImageResource(R.drawable.ic_help_circle)
            background = circleRipple(activity, Color.TRANSPARENT)
            imageTintList = android.content.res.ColorStateList.valueOf(PRIMARY)
            setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10))
            layoutParams = LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40))
            contentDescription = "更多消息"
            setOnClickListener { showCompatibilityDialog(activity) }
        })
        return row
    }

    private fun refreshConversationList(container: LinearLayout) {
        val peers = ChatStore.loadIndex(container.context)
        val existing = container.tag as? Int ?: -1
        if (existing == peers.hashCode()) return
        container.tag = peers.hashCode()
        // 保留 header（第 0 个），清掉后面的
        while (container.childCount > 1) container.removeViewAt(container.childCount - 1)
        if (peers.isEmpty()) {
            container.addView(emptyState(container.context, "还没有会话\n点右上角新建，输入对方的 username"))
            return
        }
        val activity = container.context as AppCompatActivity
        peers.forEach { peer ->
            container.addView(peerCard(activity, peer))
        }
    }

    private fun emptyState(c: Context, text: String): View =
        TextView(c).apply {
            this.text = text
            setTextColor(ON_SURFACE_VARIANT)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(c, 32), dp(c, 64), dp(c, 32), 0)
        }

    /** 单个会话卡片（MD 风格：圆角 16dp + 描边 + 涟漪） */
    private fun peerCard(activity: AppCompatActivity, peer: ChatStore.Peer): View {
        val card = MaterialCardView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(activity, 8)
                marginStart = dp(activity, 12)
                marginEnd = dp(activity, 12)
            }
            radius = dp(activity, 16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(activity, 1)
            strokeColor = OUTLINE
            setCardBackgroundColor(SURFACE_HIGH)
            rippleColor = android.content.res.ColorStateList.valueOf(0x1FFFFFFF)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                ChatStore.clearUnread(activity, peer.peerKey)
                openChat(activity, peer.peerKey, peer.nickname)
            }
        }

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
        }

        // 圆形头像：优先真实图片，失败回退首字母
        val avatar = AvatarView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(activity, 44), dp(activity, 44))
        }
        avatar.bind(peer.nickname, avatarCache[peer.peerKey], 17f, PRIMARY, ON_PRIMARY)
        peerAvatar(peer.peerKey) { av -> avatar.bind(peer.nickname, av, 17f, PRIMARY, ON_PRIMARY) }
        row.addView(avatar)

        val mid = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), 0, dp(activity, 8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mid.addView(TextView(activity).apply {
            text = peer.nickname
            setTextColor(ON_SURFACE)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        mid.addView(TextView(activity).apply {
            text = peer.lastText.ifBlank { "（暂无消息）" }
            setTextColor(ON_SURFACE_VARIANT)
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(activity, 3), 0, 0)
        })
        row.addView(mid)

        val right = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        if (peer.lastTime > 0) {
            right.addView(TextView(activity).apply {
                text = formatTime(peer.lastTime)
                setTextColor(ON_SURFACE_VARIANT)
                textSize = 10.5f
            })
        }
        if (peer.unread > 0) {
            right.addView(TextView(activity).apply {
                text = if (peer.unread > 99) "99+" else peer.unread.toString()
                setTextColor(ON_PRIMARY)
                textSize = 10.5f
                gravity = Gravity.CENTER
                minWidth = dp(activity, 20)
                setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 10).toFloat()
                    setColor(PRIMARY)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 4) }
            })
        }
        row.addView(right)

        card.addView(row)
        return card
    }

    private fun showNewChatDialog(activity: AppCompatActivity, container: LinearLayout) {
        // 与项目其他对话框保持一致：裸 EditText + hint，不用 TextInputLayout
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 24), dp(activity, 0), dp(activity, 24), 0)
        }
        val etUser = EditText(activity).apply {
            hint = "对方 username（如 OvalXD_chen）"
            setTextColor(ON_SURFACE)
            setHintTextColor(HINT_COLOR)
            textSize = 15f
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        val etName = EditText(activity).apply {
            hint = "备注名（可留空）"
            setTextColor(ON_SURFACE)
            setHintTextColor(HINT_COLOR)
            textSize = 15f
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        wrap.addView(etUser, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        wrap.addView(etName, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(activity, 8) })
        www.xdyl.hygge.com.appearance.UiDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("新建私聊")
            .setView(wrap)
            .setPositiveButton("开始") { _, _ ->
                val key = etUser.text.toString().trim()
                if (key.isBlank()) {
                    AppDialogs.tip(activity, "玩家名无效", "请输入对方的 username（如 OvalXD_chen）")
                    return@setPositiveButton
                }
                if (isSelf(key, meName(activity))) {
                    AppDialogs.tip(activity, "无法发送", "无法给自己发送消息")
                    return@setPositiveButton
                }
                val manual = etName.text.toString().trim()
                ChatStore.setPeerNickname(activity, key, manual.ifBlank { key })
                openChat(activity, key, manual.ifBlank { key })
                Thread {
                    val info = ChatApi.fetchPlayerName("https://login.lanternwaves.fun", key)
                    if (info != null) {
                        val (name, registered) = info
                        if (registered) {
                            ChatStore.setPeerNickname(activity, key, name)
                            LogManager.i("[CHAT] resolve player $key -> $name")
                        } else {
                            LogManager.w("[CHAT] player $key not registered")
                        }
                    }
                }.start()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 聊天窗口 ====================

    private fun meName(activity: AppCompatActivity): String {
        val prefs = activity.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
        return prefs.getString("my_player_name", "") ?: ""
    }
    /** 对端是不是自己（username 大小写不敏感）。 */
    private fun isSelf(peerKey: String, myName: String): Boolean =
        myName.isNotBlank() && peerKey.trim().equals(myName.trim(), ignoreCase = true)

    private fun token(activity: AppCompatActivity): String =
        try { SessionStore(activity).accessToken } catch (e: Exception) { "" }

    /** 「更好的兼容性」说明页：点击私聊顶栏的更多(ⓘ)或开启开关时弹出。 */
    fun showCompatibilityDialog(activity: AppCompatActivity) {
        val msg = "什么是「更好的兼容性」？\n\n" +
            "其原理是服务器存储您的私钥。在双方设备加密算法不同时，" +
            "服务端可以承担转译的任务，从而提供更好的兼容性。\n\n" +
            "但这会降低部分安全性：服务端一旦被攻破，您的密钥就有可能泄露" +
            "（通常这种情况很少发生）。\n\n" +
            "它同样能带来额外的好处：为您提供更好的数据备份。" +
            "服务器将会为您存储聊天原文（默认存储 30 天），" +
            "在您迁移到新设备后，无需立刻寻找恢复码，即可获得聊天记录。\n\n" +
            "该功能为自愿开启。如有人要求您强制开启，请不要相信，" +
            "除非您确认对方是开发组的人。"
        www.xdyl.hygge.com.appearance.UiDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("更好的兼容性")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .show()
    }
    fun openChat(activity: AppCompatActivity, peerKey: String, nickname: String) {
        val owner = ChatIdentity.current(activity) ?: run {
            AppDialogs.tip(activity, "请先登录", "请先登录并在「我的」页刷新资料后重试")
            return
        }
        if (isSelf(peerKey, meName(activity))) {
            AppDialogs.tip(activity, "无法发送", "无法给自己发送消息")
            return
        }
        activeDialog?.dismiss()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SURFACE)
        }

        // ---- 顶栏（MaterialToolbar 语义：返回 + 标题 + 副标题）----
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 12), dp(activity, 8))
        }
        val btnBack = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_arrow_back)
            background = circleRipple(activity, Color.TRANSPARENT)
            imageTintList = android.content.res.ColorStateList.valueOf(ON_SURFACE)
            setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 12))
            layoutParams = LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48))
            contentDescription = "返回"
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(activity, 4), 0, 0, 0)
        }
        titleCol.addView(TextView(activity).apply {
            text = nickname
            setTextColor(ON_SURFACE)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(activity).apply {
            text = peerKey
            setTextColor(ON_SURFACE_VARIANT)
            textSize = 11f
            maxLines = 1
        })
        top.addView(btnBack)
        top.addView(titleCol)
        val btnMore = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_info)
            background = circleRipple(activity, Color.TRANSPARENT)
            imageTintList = android.content.res.ColorStateList.valueOf(ON_SURFACE_VARIANT)
            setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 12))
            layoutParams = LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48))
            contentDescription = "信息"
            setOnClickListener {
                AppDialogs.tip(
                    activity,
                    "会话信息",
                    "对端：$peerKey\n昵称：$nickname\n服务：${ChatApi.serverBase(activity)}"
                )
            }
        }
        top.addView(btnMore)
        root.addView(top)

        // 分隔线
        root.addView(View(activity).apply {
            setBackgroundColor(OUTLINE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1))
        })

        // ---- 消息区 ----
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 12))
        }
        scroll.addView(list)
        root.addView(scroll)

        // ---- 输入区（圆角输入框 + 圆形发送按钮）----
        val inputBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 10))
        }
        val etInput = EditText(activity).apply {
            hint = "发送消息"
            setTextColor(ON_SURFACE)
            setHintTextColor(ON_SURFACE_VARIANT)
            textSize = 14.5f
            maxLines = 5
            minLines = 1
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 22).toFloat()
                setColor(SURFACE_HIGH)
                setStroke(dp(activity, 1), OUTLINE)
            }
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_send)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(PRIMARY)
                },
                null
            )
            imageTintList = android.content.res.ColorStateList.valueOf(ON_PRIMARY)
            setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 12))
            contentDescription = "发送"
            layoutParams = LinearLayout.LayoutParams(dp(activity, 44), dp(activity, 44)).apply {
                marginStart = dp(activity, 8)
            }
        }
        inputBar.addView(etInput)
        inputBar.addView(btnSend)
        root.addView(inputBar)

        val dialog = android.app.Dialog(activity).apply {
            www.xdyl.hygge.com.appearance.UiAppearance.attach(this)
            setContentView(root)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // MD 页面转场：进场从下往上滑入，退场滑回下方
            window?.setWindowAnimations(R.style.DialogAnimation)
        }
        btnBack.setOnClickListener { dialog.dismiss() }

        fun render() {
            list.removeAllViews()
            val msgs = ChatStore.loadMessages(activity, peerKey, owner)
            if (msgs.isEmpty()) {
                list.addView(TextView(activity).apply {
                    text = "还没有消息，打个招呼吧"
                    setTextColor(ON_SURFACE_VARIANT)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(activity, 48), 0, 0)
                })
            }
            var lastDay = ""
            msgs.forEach { m ->
                val day = formatDay(m.time)
                if (day != lastDay) {
                    lastDay = day
                    list.addView(TextView(activity).apply {
                        text = day
                        setTextColor(ON_SURFACE_VARIANT)
                        textSize = 11f
                        gravity = Gravity.CENTER
                        setPadding(0, dp(activity, 12), 0, dp(activity, 8))
                    })
                }
                list.addView(bubble(activity, m, nickname))
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            // 让「点击失败消息重试」能在任意线程触发重绘
            activeRender = { render() }
        }


        /**
         * 捡起遗留的 pending 消息重新投递。
         *
         * 场景：发消息途中应用被更新/重启，本地已写 pending 但没发出，
         * 重启后气泡会一直显示"发送中"且永不结束。
         * 打开会话时扫一遍，逐条重发（服务端按 msgId 幂等，重复不会造成双发）；
         * 重发失败就把状态落成 failed，让用户看到"发送失败"而不是一直转。
         */
        fun redeliverPending() {
            if (!ChatIdentity.isCurrent(activity, owner)) return
            val myName = meName(activity)
            if (myName.isBlank()) return
            if (!ChatApi.isConfigured(activity)) return
            val stale = ChatStore.loadMessages(activity, peerKey, owner)
                .filter { it.outgoing && it.state == "pending" }
            if (stale.isEmpty()) return
            LogManager.w("[CHAT] found ${stale.size} stale pending, retrying")
            Thread {
                var changed = false
                stale.forEach { m ->
                    if (!ChatIdentity.isCurrent(activity, owner)) return@Thread
                    val ok = try {
                        val key = ensureSessionKey(activity, peerKey, myName)
                        if (key == null) {
                            ChatStore.updateMessageState(activity, peerKey, m.id, "failed", owner)
                            changed = true
                            false
                        } else {
                            val cipher = ChatCrypto.encrypt(key, m.text)
                            val (sent, err) = ChatApi.send(activity, myName, peerKey, m.id, cipher, m.time)
                            ChatStore.updateMessageState(activity, peerKey, m.id, if (sent) "sent" else "failed", owner)
                            LogManager.log("[CHAT] resend ${m.id.take(8)} => $sent ($err)")
                            changed = true
                            sent
                        }
                    } catch (e: Exception) {
                        ChatStore.updateMessageState(activity, peerKey, m.id, "failed", owner)
                        changed = true
                        LogManager.w("[CHAT] resend error: ${e.message}")
                        false
                    }
                    if (!ok && !NetState.isOnline(activity)) return@Thread
                }
                if (changed) {
                    activity.runOnUiThread { if (ChatIdentity.isCurrent(activity, owner)) render() }
                }
            }.start()
        }

        fun send() {
            if (!ChatIdentity.isCurrent(activity, owner)) { dialog.dismiss(); return }
            val text = etInput.text.toString().trim()
            if (text.isEmpty()) return
            val myName = meName(activity)
            if (myName.isBlank()) {
                AppDialogs.tip(activity, "未获取到玩家名", "请先在「我的」页刷新资料后重试")
                return
            }
            if (isSelf(peerKey, myName)) {
                AppDialogs.tip(activity, "无法发送", "无法给自己发送消息")
                return
            }
            if (!ChatApi.isConfigured(activity)) {
                AppDialogs.tip(activity, "私聊服务器未配置", "请到「扩展设置」里填写私聊服务器地址")
                return
            }
            val msgId = ChatStore.newMessageId()
            val now = System.currentTimeMillis()
            if (!ChatStore.appendMessage(
                activity, peerKey,
                ChatStore.Message(msgId, myName, peerKey, text, now, outgoing = true, state = "pending"), owner
            )) {
                AppDialogs.tip(activity, "未发送", "无法保存本地消息，请检查剩余空间后重试")
                return
            }
            ChatStore.setPeerNickname(activity, peerKey, nickname, owner)
            etInput.setText("")
            render()

            Thread {
                try {
                if (!ChatIdentity.isCurrent(activity, owner)) return@Thread
                val key = ensureSessionKey(activity, peerKey, myName)
                if (key == null) {
                    ChatStore.updateMessageState(activity, peerKey, msgId, "failed", owner)
                    val why = lastKeyError.ifBlank { "无法建立会话密钥" }
                    activity.runOnUiThread {
                        AppDialogs.tip(activity, "发送失败", why)
                        render()
                    }
                    return@Thread
                }
                val cipher = ChatCrypto.encrypt(key, text)
                val (ok, err) = ChatApi.send(activity, myName, peerKey, msgId, cipher, now)
                if (ok && activity.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
                        .getBoolean("chat_compatibility_mode", false)) {
                    try {
                        ChatApi.uploadCompatMessage(activity, msgId, peerKey, text, ChatCrypto.currentAlgorithm())
                    } catch (_: Exception) { }
                }
                ChatStore.updateMessageState(activity, peerKey, msgId, if (ok) "sent" else "failed", owner)
                activity.runOnUiThread { if (ChatIdentity.isCurrent(activity, owner)) render() }
                if (!ok) {
                    val tip = when {
                        isSelf(peerKey, myName) -> "无法给自己发送消息"
                        err == "USER_NOT_FOUND" || err == "recipient not found" ->
                            "对方还没有上传公钥：让对方装新版并打开一次私聊页"
                        err == "NETWORK" -> "网络不通（ECH 与备用通道都失败了）"
                        else -> "发送失败：" + err
                    }
                    LogManager.w("[CHAT] send failed: " + err)
                    // 弹窗必须在主线程创建（这里在 Thread 里跑，之前漏了 runOnUiThread 会崩）
                    activity.runOnUiThread { AppDialogs.tip(activity, "消息未发出", tip) }
                }
                } finally {
                    // 状态回写后 render() 会重建气泡，spinner 随之消失
                }
            }.start()
        }

        btnSend.setOnClickListener { send() }
        render()
        redeliverPending()
        dialog.show()
        activeDialog = dialog

        // 轮询：基础 15 秒；连续失败时指数退避（最多 60 秒）
        // 背景：这条网络对高频连接会直接 RST，避免上一轮未结束时又创建下一轮连接。
        val pollHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var pollFail = 0
        var polling = false
        var stopped = false
        val poller = object : Runnable {
            override fun run() {
                if (stopped || !dialog.isShowing || !ChatIdentity.isCurrent(activity, owner)) return
                if (polling) {
                    pollHandler.postDelayed(this, 1000L)
                    return
                }
                polling = true
                val nextPoll = this
                Thread {
                    var got = false
                    var success = false
                    if (ChatIdentity.isCurrent(activity, owner)) {
                        val outcome = try {
                            pullMessages(activity, peerKey)
                        } catch (_: Throwable) {
                            PullOutcome(false, false)
                        }
                        success = outcome.success
                        got = outcome.updated
                        if (success) pollFail = 0 else pollFail++
                    }
                    val factor = when {
                        pollFail <= 1 -> 1L
                        pollFail == 2 -> 2L
                        else -> 4L
                    }
                    val next = (15000L * factor).coerceAtMost(60000L)
                    activity.runOnUiThread {
                        polling = false
                        if (stopped || !dialog.isShowing || !ChatIdentity.isCurrent(activity, owner)) return@runOnUiThread
                        if (got) {
                            ChatStore.clearUnread(activity, peerKey, owner)
                            render()
                        }
                        pollHandler.postDelayed(nextPoll, next)
                    }
                }.start()
            }
        }
        dialog.setOnDismissListener {
            stopped = true
            pollHandler.removeCallbacks(poller)
            activeRender = null
            if (activeDialog === dialog) activeDialog = null
        }
        dialog.setOnShowListener {
        }
        pollHandler.post(poller)
    }

    /**
     * 消息气泡。
     *
     * 规格取自 Material 3 的 Chat 模式 + 主流 IM（Telegram / WhatsApp / 微信）的通用做法：
     *   - 圆角 20dp，靠自己那一侧的底部是 4dp（形成“尖角”），用官方 ShapeAppearanceModel 描述，
     *     不再手写 cornerRadii 数组（之前 8 个数的顺序写错，导致两个角同时变尖）。
     *   - 自己：右对齐、深灰底 + 1dp 描边；对方：左对齐、更暗底 + 描边，并带 32dp 圆形头像。
     *   - 时间放进气泡内右下角（11sp，alpha 0.55），发送状态跟在时间前面。
     *   - 气泡最大宽度 76%，内边距 12x8，行距 +3dp。
     */
    private fun bubble(activity: AppCompatActivity, m: ChatStore.Message, peerName: String): View {
        val out = m.outgoing

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (out) Gravity.END else Gravity.START
            setPadding(dp(activity, 12), dp(activity, 3), dp(activity, 12), dp(activity, 3))
        }

        // 对方侧头像
        if (!out) {
            val avatar = AvatarView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32)).apply {
                    topMargin = dp(activity, 2)
                    marginEnd = dp(activity, 8)
                }
            }
            val username = m.from
            avatar.bind(peerName, avatarCache[username], 13f)
            peerAvatar(username) { av -> avatar.bind(peerName, av, 13f) }
            row.addView(avatar)
        }

        // 气泡本体
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val radii = com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setTopLeftCornerSize(dp(activity, 20).toFloat())
                .setTopRightCornerSize(dp(activity, 20).toFloat())
                .setBottomLeftCornerSize(dp(activity, if (out) 20 else 4).toFloat())
                .setBottomRightCornerSize(dp(activity, if (out) 4 else 20).toFloat())
                .build()
            background = com.google.android.material.shape.MaterialShapeDrawable(radii).apply {
                fillColor = android.content.res.ColorStateList.valueOf(
                    if (out) 0xFF383838.toInt() else 0xFF242424.toInt()
                )
                strokeWidth = dp(activity, 1).toFloat()
                strokeColor = android.content.res.ColorStateList.valueOf(
                    if (out) 0xFF4A4A4A.toInt() else 0xFF333333.toInt()
                )
            }
            setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 7))
        }

        box.addView(TextView(activity).apply {
            setTextColor(ON_SURFACE)
            textSize = 15f
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            // 聊天内容也支持 &3 / &a 这类 MC 颜色码
            RichText.apply(this, m.text)
            maxWidth = (activity.resources.displayMetrics.widthPixels * 0.76f).toInt()
        })

        // 时间 + 状态（气泡内右下角）
        val meta = buildString {
            if (out) {
                when (m.state) {
                    "pending" -> append("发送中 · ")
                    "failed" -> append("发送失败 · ")
                }
            }
            append(formatClock(m.time))
        }
        box.addView(TextView(activity).apply {
            text = meta
            textSize = 10.5f
            setTextColor(if (m.state == "failed") 0xFFE57373.toInt() else 0xFF9E9E9E.toInt())
            alpha = 0.9f
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 2) }
        })

        // 发送中的消息：在气泡左侧显示一个小 loading（M3 LoadingIndicator）
        if (out && m.state == "pending") {
            val dens = activity.resources.displayMetrics.density
            val size = (14 * dens).toInt()
            val ind = com.google.android.material.loadingindicator.LoadingIndicator(activity).apply {
                indicatorSize = size
                setIndicatorColor(0xFFA0C4FF.toInt())
                show()   // 必须 show() 才启动形变+旋转
                // 14dp 属于小尺寸，缩放幅度要大才看得出"长出来"
                scaleX = 0.2f
                scaleY = 0.2f
                alpha = 0f
                animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                    .start()
            }
            row.addView(ind, LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = (8 * dens).toInt()
            })
        }
        // 发送失败的消息可以点一下重试。
        //
        // 以前失败只能干看着，用户唯一的出路是重新打一遍字再发送；
        // 但那条消息本来就完整存在本地，重算一次密文即可。
        if (out && m.state == "failed") {
            box.isClickable = true
            box.isFocusable = true
            box.foreground = circleRipple(activity, 0x33FFFFFF)
            box.setOnClickListener { retryMessage(activity, m) }
        }
        row.addView(box)
        return row
    }

    /**
     * 重试一条发送失败的消息。
     *
     * 服务端按 (from, msgId) 幂等，所以沿用同一个 msgId 重发不会产生重复消息；
     * 这里刻意不换新 msgId —— 换了对端会收到两条一模一样的文本。
     */
    private fun retryMessage(activity: AppCompatActivity, m: ChatStore.Message) {
        val owner = ChatIdentity.current(activity) ?: return
        val peerKey = m.to
        val myName = meName(activity)
        if (myName.isBlank()) {
            AppDialogs.tip(activity, "未获取到玩家名", "请先在「我的」页刷新资料后重试")
            return
        }
        if (isSelf(peerKey, myName)) {
            AppDialogs.tip(activity, "无法发送", "无法给自己发送消息")
            return
        }
        // 先回到 pending，界面立刻能看到转圈
        ChatStore.updateMessageState(activity, peerKey, m.id, "pending", owner)
        renderChatList()
        Thread {
            try {
                if (!ChatIdentity.isCurrent(activity, owner)) return@Thread
                val key = ensureSessionKey(activity, peerKey, myName)
                if (key == null) {
                    ChatStore.updateMessageState(activity, peerKey, m.id, "failed", owner)
                    val why = lastKeyError.ifBlank { "无法建立会话密钥" }
                    LogManager.w("[CHAT] retry failed (negotiate): " + why)
                    activity.runOnUiThread {
                        if (ChatIdentity.isCurrent(activity, owner)) {
                            AppDialogs.tip(activity, "重试失败", why)
                            renderChatList()
                        }
                    }
                    return@Thread
                }
                val cipher = ChatCrypto.encrypt(key, m.text)
                val (ok, err) = ChatApi.send(activity, myName, peerKey, m.id, cipher, m.time)
                ChatStore.updateMessageState(activity, peerKey, m.id, if (ok) "sent" else "failed", owner)
                if (!ok) {
                    val tip = when {
                        isSelf(peerKey, myName) || err == "INVALID_REQUEST" -> "无法给自己发送消息"
                        err == "USER_NOT_FOUND" || err == "recipient not found" ->
                            "对方还没有上传公钥：让对方装新版并打开一次私聊页"
                        err == "NETWORK" -> "网络不通（ECH 与备用通道都失败了）"
                        else -> "发送失败：" + err
                    }
                    LogManager.w("[CHAT] retry failed (send): " + err)
                    activity.runOnUiThread {
                        if (ChatIdentity.isCurrent(activity, owner)) {
                            AppDialogs.tip(activity, "重试失败", tip)
                            renderChatList()
                        }
                    }
                } else {
                    activity.runOnUiThread { renderChatList() }
                }
            } catch (e: Exception) {
                ChatStore.updateMessageState(activity, peerKey, m.id, "failed", owner)
                LogManager.e("[CHAT] retry error: " + e.message)
                activity.runOnUiThread { renderChatList() }
            }
        }.start()
    }

    /** 主线程重建当前会话列表（重试用；不动游标、不重启轮询） */
    private fun renderChatList() {
        val cb = activeRender ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post { cb() }
    }

    /** 当前打开会话的重绘回调；会话关闭时置空 */
    @Volatile
    private var activeRender: (() -> Unit)? = null


    // ==================== 工具 ====================

    private fun circleRipple(c: Context, color: Int): android.graphics.drawable.Drawable {
        val tv = android.util.TypedValue()
        c.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return ContextCompat.getDrawable(c, tv.resourceId) ?: GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(color)
        }
    }

    private fun formatClock(ms: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        return String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
    }

    private fun formatDay(ms: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val now = java.util.Calendar.getInstance()
        val sameDay = cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
                cal.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
        if (sameDay) return "今天"
        val yest = (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
        if (cal.get(java.util.Calendar.YEAR) == yest.get(java.util.Calendar.YEAR) &&
            cal.get(java.util.Calendar.DAY_OF_YEAR) == yest.get(java.util.Calendar.DAY_OF_YEAR)
        ) return "昨天"
        return String.format(
            "%d-%02d-%02d",
            cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH)
        )
    }

    private fun formatTime(ms: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val now = java.util.Calendar.getInstance()
        if (cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
            cal.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
        ) return formatClock(ms)
        return "${cal.get(java.util.Calendar.MONTH) + 1}/${cal.get(java.util.Calendar.DAY_OF_MONTH)}"
    }

    // ==================== 加密 / 收发 ====================

    /**
     * 协商会话密钥。
     *
     * 返回 null 有四种完全不同的原因，绝不能一律报成"对方不存在（404）"：
     *   ① 未登录                  → 会话失效
     *   ② 对端公钥查不到（真 404）→ 对方没登记过
     *   ③ 对端公钥算法与本机不同   → 需要双方都升级到同一曲线
     *   ④ 登记被拒（409）         → 密钥换代没通过自证
     * 所以这里把原因写进 [lastKeyError]，由调用方原样展示给用户。
     */
    @Volatile
    var lastKeyError: String = ""

    private fun ensureSessionKey(activity: AppCompatActivity, peerKey: String, myId: String): ByteArray? {
        lastKeyError = ""
        val owner = ChatIdentity.current(activity)
        if (owner == null) { lastKeyError = "登录状态已失效，请重新登录"; return null }
        ChatCrypto.init(activity)
        ChatCrypto.getCachedKey(peerKey, owner.scope)?.let { return it }
        // 登记本机公钥（失败不致命，但记录原因）
        val uploaded = ChatApi.uploadKey(activity, myId, ChatCrypto.publicKeyBase64())
        if (!uploaded) {
            lastKeyError = "本机公钥登记失败（服务端拒绝），请稍后重试"
            LogManager.w("[CHAT] local key register failed: $peerKey previous upload rejected")
        }
        val peerPub = ChatApi.fetchPeerKey(activity, peerKey)
        // 诊断：把对端公钥的真实长度与前缀记下来。
        // 跨端解不开时，第一个要看的就是"服务端到底给了我什么曲线"。
        if (peerPub != null) {
            // 公钥完整性走 DEBUG 级别，受 debug_log 开关控制。
            // 开关关着时这行连内存缓冲都不会进，"导出日志"也导不出任何密钥材料；
            // 开关开着时保留完整原文，下次再遇到跨端曲线问题时直接就能比对。
            val curve = try {
                val raw = android.util.Base64.decode(peerPub, android.util.Base64.NO_WRAP)
                val head = raw.take(12).joinToString("") { String.format("%02x", it) }
                "len=" + raw.size + " head=" + head
            } catch (e: Exception) { "base64 解码失败" }
            LogManager.d("[CHAT] peer " + peerKey + " public key curve " + curve)
            LogManager.d("[CHAT] peer " + peerKey + " public key (SPKI) " + peerPub)
            LogManager.d("[CHAT] local public key (SPKI) " + runCatching { ChatCrypto.publicKeyBase64() }.getOrNull())
        }
        if (peerPub == null) {
            lastKeyError = "对端账号 $peerKey 未在私聊服务端登记，或账号名写错了（列表里显示的名字不是账号名）"
            LogManager.w("[CHAT] peer $peerKey public key not found (404)")
            return null
        }
        if (!ChatIdentity.isCurrent(activity, owner)) { lastKeyError = "登录状态已切换"; return null }
        val key = try {
            ChatCrypto.deriveSessionKey(peerPub)
        } catch (e: Exception) {
            // 这里最常见的就是"对端还是 P-256、本机已经是 X25519"。
            // 以前异常被 runCatching 吞掉，用户只看到误导性的 404 弹窗。
            lastKeyError = e.message ?: "协商失败"
            LogManager.w("[CHAT] negotiate with $peerKey failed: ${e.message}")
            null
        } ?: return null
        ChatCrypto.cacheKey(peerKey, key, owner.scope)
        LogManager.d("[CHAT] session key fingerprint ${ChatCrypto.fingerprint(key)} (peer $peerKey )")
        return key
    }

    /**
     * 同步消息：按服务端 seq 游标分页拉取，一次拿到全部新消息。
     *
     * 与旧版区别：
     *   1. 旧版只拉一页、按毫秒时间过滤 → 旧消息会把新消息挤掉（漏信）。
     *   2. 新版按 seq 严格递增，has_more 时继续翻页，直到拉完。
     *   3. 收件箱 + 发件箱都同步，多设备能看到自己发出的消息。
     */
    private val pullLock = java.util.concurrent.locks.ReentrantLock()

    private data class PullOutcome(val success: Boolean, val updated: Boolean)

    private fun pullMessages(activity: AppCompatActivity, peerKey: String): PullOutcome {
        if (!pullLock.tryLock()) return PullOutcome(true, false)
        try {
            val owner = ChatIdentity.current(activity) ?: return PullOutcome(false, false)
            if (owner.server.isBlank()) return PullOutcome(false, false)
            try {
                var updated = false
                val keyAttempts = mutableMapOf<String, ByteArray?>()
                fun deliver(o: org.json.JSONObject, retry: Boolean): Boolean {
                    if (!ChatIdentity.isCurrent(activity, owner)) return false
                    val from = o.optString("from")
                    val to = o.optString("to")
                    val peer = when { to == owner.username -> from; from == owner.username -> to; else -> return true }
                    if (peer.isBlank() || peer == owner.username) return true
                    val id = o.optString("msgId").ifBlank { "srv-${o.optLong("seq")}" }
                    val existing = ChatStore.loadMessages(activity, peer, owner).firstOrNull { it.id == id }
                    if (existing != null) {
                        val saved = ChatStore.appendMessage(activity, peer,
                            existing.copy(state = if (existing.outgoing) "sent" else existing.state), owner)
                        if (saved) ChatStore.removePending(activity, owner, o)
                        return saved
                    }
                    val key = if (keyAttempts.containsKey(peer)) keyAttempts[peer] else {
                        ensureSessionKey(activity, peer, owner.username).also { keyAttempts[peer] = it }
                    }
                    val plain = key?.let { ChatCrypto.decrypt(it, o.optString("cipher")) }
                    if (plain == null) {
                        ChatCrypto.invalidateSessionKey(peer, owner.scope)
                        // The cursor may advance ONLY after this ciphertext is durable and retryable.
                        return if (retry) false else ChatStore.defer(activity, owner, o)
                    }
                    val saved = ChatStore.appendMessage(activity, peer,
                        ChatStore.Message(id, from, to, plain, o.optLong("ts", System.currentTimeMillis()),
                            outgoing = from == owner.username, state = if (from == owner.username) "sent" else "delivered"), owner)
                    if (saved) { updated = true; ChatStore.removePending(activity, owner, o) }
                    return saved
                }
                ChatStore.pending(activity, owner).take(50).forEach { deliver(it, retry = true) }
                var cursor = ChatStore.cursor(activity, owner)
                repeat(50) {
                    if (!ChatIdentity.isCurrent(activity, owner)) return PullOutcome(false, updated)
                    val page = ChatApi.pullPage(activity, cursor) ?: return PullOutcome(false, updated)
                    if (!ChatIdentity.isCurrent(activity, owner)) return PullOutcome(false, updated)
                    // 之前这里只要有一条解不开就 return false，整页中断、游标不动
                    // → 重装/换设备/对端算法不同时，永远卡在第一批，表现为「对话根本拉不下来」。
                    // 现在解不开的那条已由 deliver 存入 pending-ciphertext 等以后重试，
                    // 其余照常入本地，游标继续前进。
                    for (item in page.items) {
                        if (!deliver(item, retry = false)) {
                            LogManager.w("[CHAT] deferred undecryptable message, keep syncing")
                        }
                    }
                    if (page.nextCursor > cursor) {
                        if (!ChatStore.saveCursor(activity, owner, page.nextCursor)) return PullOutcome(false, updated)
                        cursor = page.nextCursor
                    } else return PullOutcome(true, updated)
                    if (!page.hasMore || page.items.isEmpty()) return PullOutcome(true, updated)
                }
                return PullOutcome(true, updated)
            } catch (e: Exception) {
                LogManager.w("[CHAT] sync incomplete, cursor/pending kept: ${e.message}")
                return PullOutcome(false, false)
            }
        } finally { pullLock.unlock() }
    }
}
