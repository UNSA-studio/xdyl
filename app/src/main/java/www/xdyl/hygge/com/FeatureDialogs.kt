package www.xdyl.hygge.com

import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import www.xdyl.hygge.com.appearance.UiDialogBuilder as MaterialAlertDialogBuilder
import com.google.android.material.loadingindicator.LoadingIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 社区功能集合（支持两种呈现方式）：
 * · 页面模式：renderXxxPage(activity, container) —— 直接渲染进社区页内容容器（整页）
 * · 弹窗模式：listDialog(...)                    —— 需要时弹出的列表
 *
 * 覆盖接口：
 *  /forum/categories  /memorials  /server/players  /tasks(+claim)  /user/items
 *  /titles/mine  /titles/catalog  /titles/wear  /titles/buy
 *  /user/change-username  /user/password
 *  /forum/post/{id}/tip  /notifications/read  /shop/buy  /redeem/game-coins
 */
object FeatureDialogs {

    /** 由 MainActivity 注入的 API 客户端 */
    lateinit var api: ApiClient

    // ==================== 通用工具 ====================

    private fun dp(a: AppCompatActivity, v: Int): Int =
        (v * a.resources.displayMetrics.density).toInt()

    /**
     * 先弹一个只有转圈的弹窗，等数据回来再 dismiss，避免"点一下什么反馈都没有"。
     * 返回的 MaterialAlertDialog 由调用方在拿到数据后 dismiss。
     */
    fun showLoadingDialog(a: AppCompatActivity, text: String = "加载中…"): androidx.appcompat.app.AlertDialog {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 24), dp(a, 20), dp(a, 24), dp(a, 20))
            addView(loadingRow(a, text), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return MaterialAlertDialogBuilder(a).setView(box).setCancelable(false).show()
    }

    /**
     * 统一的加载占位行：MD 转圈 + "加载中…"。
     * 替代原先只有一行灰字的写法，进入加载态时能看到动画在跑。
     */
    /**
     * 列表/弹窗内的加载占位。
     *
     * M3 规范：加载"容器"时指示器应居中于该区域，所以这里是垂直居中的一列
     * （spinner 在上、说明文字在下），而不是挤在左边一行。
     * 尺寸用 24dp —— 局部区域的规范下限（全局页面级才用 48dp）。
     */
    /** 加载占位行的标记 tag，用于统一淡出移除 */
    private const val TAG_LOADING = "xdyl_loading_row"

    /**
     * 淡出并移除加载行。
     * 直接 removeViewAll 会让 spinner 瞬间消失（小尺寸下尤其突兀），
     * 这里先缩放淡出再摘掉。
     */
    /**
     * 清空列表；若只有加载行，就让它淡出 150ms 后再真正移除，
     * 避免 spinner 直接消失（小尺寸下尤其生硬）。
     *
     * 调用方紧接着会 addView 新内容，这里只摘掉"加载行"，
     * 新内容自然排在它后面；淡出期间两者短暂共存，形成过渡。
     */
    fun removeAllViewsFaded(parent: LinearLayout) {
        val first: android.view.View? = if (parent.childCount > 0) parent.getChildAt(0) else null
        if (first == null || first.tag != TAG_LOADING) {
            parent.removeAllViews()
            return
        }
        for (i in parent.childCount - 1 downTo 1) {
            parent.removeViewAt(i)
        }
        first.animate()
            .alpha(0f).scaleX(0.85f).scaleY(0.85f)
            .setDuration(150L)
            .withEndAction { parent.removeView(first) }
            .start()
    }

    fun loadingRow(a: AppCompatActivity, text: String = "加载中…"): LinearLayout =
        LinearLayout(a).apply {
            tag = TAG_LOADING
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(a, 20), 0, dp(a, 20))
            // 必须调用 show() 才会启动形变动画；只 setVisibility 会停在静止形状（看起来是个方块）
            val ind = LoadingIndicator(a).apply {
                indicatorSize = dp(a, 24)
                setIndicatorColor(0xFFA0C4FF.toInt())
                show()
                // 24dp 仍属小尺寸：小幅度缩放淡入，避免"啪"地出现
                scaleX = 0.35f
                scaleY = 0.35f
                alpha = 0f
                animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(200L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                    .start()
            }
            addView(ind)
            addView(TextView(a).apply {
                this.text = text
                textSize = 13f
                setTextColor(0xFF9AA0A6.toInt())
                setPadding(0, dp(a, 10), 0, 0)
            })
        }

    /** 归一化 data → JSONArray（兼容多种包裹方式） */
    private fun toArray(root: JSONObject): JSONArray? {
        val data = root.opt("data")
        return when (data) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("items")
                ?: data.optJSONArray("list")
                ?: data.optJSONArray("posts")
                ?: data.optJSONArray("players")
                ?: data.optJSONArray("titles")
                ?: data.optJSONArray("catalog")
                ?: data.optJSONArray("shop")
                ?: data.optJSONArray("data")
                ?: run {
                    // 兜底：取 data 里第一个非空数组
                    for (k in data.keys()) {
                        val a = data.optJSONArray(k)
                        if (a != null && a.length() > 0) return a
                    }
                    null
                }
            else -> root.optJSONArray("data")
        }
    }

    /** 剥离服务端数据里自带的 emoji / 装饰符号（按 Unicode 码点过滤，避免正则转义问题） */
    private fun stripEmoji(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!isEmojiOrSymbol(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString().trim()
    }

    private fun isEmojiOrSymbol(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF ||   // Emoji 区
        cp in 0x2600..0x27BF ||     // 杂项符号 / 装饰符号
        cp in 0x2B00..0x2BFF ||     // 杂项符号与箭头
        cp in 0xFE00..0xFE0F ||     // 变体选择符
        cp == 0x200D ||             // 零宽连接符
        cp in 0x1F1E6..0x1F1FF ||   // 区域指示符（旗帜）
        cp in 0x2190..0x21FF        // 箭头

    private fun itemTitle(o: JSONObject): String =
        stripEmoji(firstNonBlank(o, "title", "name", "nickname", "username", "player_name", "id") ?: "条目")

    private fun itemSubtitle(o: JSONObject): String {
        val parts = mutableListOf<String>()
        firstNonBlank(o, "description", "desc", "content", "subtitle", "detail")?.let { parts.add(it.take(80)) }
        firstNonBlank(o, "reward_coins", "reward")?.let { parts.add("奖励 $it 喵币") }
        firstNonBlank(o, "price", "cost", "price_coins", "need_coins", "coin_cost", "cost_coins")
            ?.let { parts.add("价格 $it 喵币") }
        firstNonBlank(o, "created_at", "time", "date")?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    private fun firstNonBlank(o: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            val v = o.opt(k)?.toString()?.trim() ?: continue
            if (v.isNotEmpty() && v != "null" && v != "0") return v
        }
        return null
    }

    private fun textView(a: AppCompatActivity, s: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(a).apply {
            textSize = size
            setTextColor(color)
            RichText.apply(this, s)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    /** 统一卡片（列表项） */
    private fun makeCard(
        a: AppCompatActivity,
        title: String,
        subtitle: String,
        onClick: (() -> Unit)?
    ): LinearLayout {
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 18), dp(a, 14), dp(a, 18), dp(a, 14))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(a, 14).toFloat()
                setColor(0xFF2A2A2A.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(a, 10) }
            isClickable = onClick != null
            if (onClick != null) setOnClickListener { onClick() }
        }
        card.addView(textView(a, title, 15f, 0xFFA0C4FF.toInt(), bold = true))
        if (subtitle.isNotBlank()) {
            card.addView(textView(a, subtitle, 12f, 0xFF9AA0A6.toInt()).apply {
                setPadding(0, dp(a, 6), 0, 0)
            })
        }
        return card
    }

    /** 带操作按钮的卡片：左侧文字 + 右侧按钮（支持禁用=灰色不可点） */
    private fun makeCardWithAction(
        a: AppCompatActivity,
        title: String,
        subtitle: String,
        actionText: String,
        onAction: () -> Unit,
        enabled: Boolean = true,
        disabledTip: String? = null
    ): LinearLayout {
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(a, 18), dp(a, 14), dp(a, 18), dp(a, 14))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(a, 14).toFloat()
                setColor(0xFF2A2A2A.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(a, 10) }
        }
        val textCol = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(textView(a, title, 15f, 0xFFA0C4FF.toInt(), bold = true))
        if (subtitle.isNotBlank()) {
            textCol.addView(textView(a, subtitle, 12f, 0xFF9AA0A6.toInt()).apply {
                setPadding(0, dp(a, 6), 0, 0)
            })
        }
        card.addView(textCol)
        card.addView(MaterialButton(a).apply {
            text = actionText
            textSize = 13f
            minWidth = 0
            setPadding(dp(a, 16), 0, dp(a, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(a, 38)
            )
            if (enabled) {
                // 可点击：正常配色
                setTextColor(0xFF10131A.toInt())
                setBackgroundColor(0xFFA0C4FF.toInt())
                isEnabled = true
                setOnClickListener { onAction() }
            } else {
                // 灰色外观，但仍可点击 → 弹出提示
                setTextColor(0xFF6B6B6B.toInt())
                setBackgroundColor(0xFF3A3A3A.toInt())
                isEnabled = true
                setOnClickListener {
                    if (disabledTip != null) {
                        AppDialogs.tip(a, "尚未完成任务目标", disabledTip)
                    }
                }
            }
        })
        return card
    }

    // ==================== 页面模式（整页渲染） ====================

    /**
     * 通用功能页：渲染到社区页的 featureContainer 中。
     * 自带「标题 + 刷新按钮 + 可滚动列表」。
     */
    fun renderPage(
        activity: AppCompatActivity,
        container: LinearLayout,
        title: String,
        path: String,
        actionText: String? = null,
        itemMapper: ((JSONObject) -> Triple<String, String, (() -> Unit)?>)? = null
    ) {
        container.removeAllViews()

        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, title, 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val refresh = MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36)
            )
        }
        head.addView(refresh)
        container.addView(head)
        container.addView(listCol)

        fun doLoad() {
            removeAllViewsFaded(listCol)
            listCol.addView(loadingRow(activity))
            activity.lifecycleScope.launch {
                try {
                    val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get(path) } }
                    LogManager.log("[PAGE] $path => " + root.toString().take(500))
                    val arr = toArray(root)
                    removeAllViewsFaded(listCol)
                    if (arr == null || arr.length() == 0) {
                        listCol.addView(textView(activity, "暂无数据", 13f, 0xFF9AA0A6.toInt()))
                        return@launch
                    }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val mapped = itemMapper?.invoke(o)
                            ?: Triple(itemTitle(o), itemSubtitle(o), null)
                        if (mapped.third != null && actionText != null) {
                            // 带按钮（购买 / 佩戴等）
                            listCol.addView(
                                makeCardWithAction(
                                    activity, mapped.first, mapped.second, actionText,
                                    mapped.third!!
                                )
                            )
                        } else {
                            listCol.addView(makeCard(activity, mapped.first, mapped.second, mapped.third))
                        }
                    }
                } catch (e: Exception) {
                    removeAllViewsFaded(listCol)
                    handleError(activity, e)
                    listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
                }
            }
        }
        refresh.setOnClickListener { doLoad() }
        doLoad()
    }

    /** 任务中心（页面）：完成的点一下领取 */
    fun renderTasksPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "任务中心", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val refresh = MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36)
            )
        }
        head.addView(refresh)
        container.addView(head)
        container.addView(listCol)

        fun doLoad() {
            removeAllViewsFaded(listCol)
            listCol.addView(loadingRow(activity))
            activity.lifecycleScope.launch {
                try {
                    val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/tasks") } }
                    val arr = toArray(root)
                    removeAllViewsFaded(listCol)
                    if (arr == null || arr.length() == 0) {
                        listCol.addView(textView(activity, "暂无任务", 13f, 0xFF9AA0A6.toInt()))
                        return@launch
                    }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optInt("id", -1)
                        // 真实字段：is_completed / progress / target_count / reward_coins / reward_exp
                        val done = o.optInt("is_completed", 0) == 1 || o.optBoolean("is_completed", false) ||
                                o.optInt("completed", 0) == 1 || o.optBoolean("completed", false)
                        val claimed = o.optInt("claimed", 0) == 1 || o.optBoolean("claimed", false) ||
                                o.optInt("received", 0) == 1 || o.optBoolean("received", false)
                        LogManager.log("[TASK] $o")
                        val desc = firstNonBlank(o, "description", "desc", "content") ?: ""
                        val rewardCoins = o.optInt("reward_coins", 0)
                        val rewardExp = o.optInt("reward_exp", 0)
                        val progress = o.optInt("progress", 0)
                        val targetCount = o.optInt("target_count", 0)
                        val sub = buildString {
                            append(desc)
                            if (targetCount > 0) append(" · 进度 ").append(progress).append("/").append(targetCount)
                            if (rewardCoins > 0 || rewardExp > 0) {
                                append(" · 奖励 ")
                                if (rewardCoins > 0) append(rewardCoins).append(" 喵币")
                                if (rewardExp > 0) {
                                    if (rewardCoins > 0) append(" + ")
                                    append(rewardExp).append(" 经验")
                                }
                            }
                            if (claimed) {
                                append(" · 已领取")
                            } else if (done) {
                                append(" · 可领取")
                            }
                        }
                        val canClaim = done && !claimed && id > 0
                        val btnText = if (claimed) "已领取" else "领取"
                        listCol.addView(
                            makeCardWithAction(
                                activity, itemTitle(o), sub, btnText,
                                onAction = { if (canClaim) claimTask(activity, id, itemTitle(o)) },
                                enabled = canClaim,
                                disabledTip = if (claimed) null else "完成之后再来领取吧"
                            )
                        )
                    }
                } catch (e: Exception) {
                    removeAllViewsFaded(listCol)
                    handleError(activity, e)
                    listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
                }
            }
        }
        refresh.setOnClickListener { doLoad() }
        doLoad()
    }

    /** 我的称号（页面）：点一下佩戴。返回 {items:[{title,count,first_at,wearing}]} */
    fun renderTitlesPage(activity: AppCompatActivity, container: LinearLayout) {
        renderPage(activity, container, "我的称号", "/titles/mine", actionText = "佩戴") { o ->
            val title = titleText(o)
            val wearing = o.optInt("wearing", 0) == 1 || o.optBoolean("wearing", false)
            val count = o.optInt("count", 0)
            val firstAt = firstNonBlank(o, "first_at", "created_at") ?: ""
            val sub = buildString {
                if (count > 0) append("拥有 ").append(count).append(" 次")
                if (firstAt.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append("最早获得 ").append(firstAt.take(19))
                }
                if (wearing) {
                    if (isNotEmpty()) append(" · ")
                    append("佩戴中")
                }
            }
            Triple(title, sub, if (!wearing) ({ wearTitle(activity, title) }) else null)
        }
    }

    /** 称号原文（title 优先，去 emoji 但保留颜色代码，因为服务端按原文匹配） */
    private fun titleRaw(o: JSONObject): String =
        firstNonBlank(o, "title", "name") ?: ""

    /** 展示用称号（去掉颜色代码后显示） */
    private fun titleText(o: JSONObject): String = stripTitleColors(titleRaw(o)).ifBlank { "称号" }

    /** 去掉 Minecraft 颜色代码（&a / &#rrggbb） */
    private fun stripTitleColors(s: String): String =
        s.replace(Regex("&#[0-9a-fA-F]{6}|&[0-9a-fA-Fk-oK-ORr]"), "")

    /** 可见字符数（去色码后） */
    private fun titleVisibleLength(s: String): Int = stripTitleColors(s).length

    /** 账户信息（页面）：改用户名 / 改密码 */
    fun renderAccountPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        container.addView(
            textView(activity, "更改账户信息", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
                setPadding(0, dp(activity, 4), 0, dp(activity, 12))
            }
        )
        container.addView(
            makeCard(activity, "修改资料", "修改昵称和个人简介", { editProfile(activity) })
        )
        container.addView(
            makeCard(activity, "修改用户名", "修改你的账号昵称", { changeUsername(activity) })
        )
        container.addView(
            makeCard(activity, "修改密码", "修改登录密码", { changePassword(activity) })
        )
    }

    /** 在线玩家（页面）：显示 name / username */
    fun renderPlayersPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "在线玩家", "/server/players") { o ->
            val name = firstNonBlank(o, "name", "player_name", "nickname", "username") ?: "未知玩家"
            val account = firstNonBlank(o, "username", "account") ?: ""
            val sub = if (account.isNotBlank() && account != name) "账号：$account" else ""
            Triple(name, sub, null)
        }

    /** 纪念堂（页面） */
    fun renderMemorialsPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "纪念堂", "/memorials")

    /** 我的物品（页面）
     *  /user/items 返回 {data:{items:[{id, item_id, item_name, code, price, status, created_at}]}}
     *  之前用通用 mapper 把标题取成了数字 id（出现「26」这种条目），这里按真实字段写。
     */
    fun renderMyItemsPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "我的物品", "/user/items") { o ->
            val name = firstNonBlank(o, "item_name", "name", "title")
                ?: (o.optInt("item_id", 0).let { if (it > 0) "物品 #$it" else "兑换码物品" })
            val code = firstNonBlank(o, "code", "redeem_code", "key") ?: ""
            val price = o.optInt("price", -1)
            val status = firstNonBlank(o, "status", "state") ?: ""
            val created = firstNonBlank(o, "created_at", "time", "date") ?: ""
            val sub = buildString {
                if (status.isNotBlank()) append(if (status == "unused" || status == "available") "未使用" else status)
                if (price >= 0) { if (isNotEmpty()) append(" · "); append("价格 ").append(price).append(" 喵币") }
                if (created.isNotBlank()) { if (isNotEmpty()) append(" · "); append(created.take(19)) }
            }
            val action: (() -> Unit)? = if (code.isNotBlank()) ({
                Toast.makeText(activity, "兑换码：$code", Toast.LENGTH_LONG).show()
            }) else null
            Triple(name, sub, action)
        }

    // ==================== 第一批新功能 ====================

    /** 时长奖励（页面） /playtime/rewards
     *  真实结构：data.milestones[] = { hours, coins, exp, reached, claimable, claimed }
     *  claim 参数：{"hours": N}
     */
    fun renderPlaytimeRewardsPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "时长奖励", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val refresh = MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36)
            )
        }
        head.addView(refresh)
        container.addView(head)
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)

        fun load() {
            removeAllViewsFaded(listCol)
            listCol.addView(loadingRow(activity))
            activity.lifecycleScope.launch {
                try {
                    val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/playtime/rewards") } }
                    LogManager.log("[PAGE] /playtime/rewards => " + root.toString().take(400))
                    val data = root.optJSONObject("data")
                    val arr = data?.optJSONArray("milestones")
                    val totalSec = data?.optLong("total_seconds", 0L) ?: 0L
                    removeAllViewsFaded(listCol)
                    listCol.addView(
                        textView(
                            activity,
                            "累计游戏时长：" + (totalSec / 3600) + " 小时 " + ((totalSec % 3600) / 60) + " 分",
                            13f, 0xFF9AA0A6.toInt()
                        ).apply { setPadding(0, 0, 0, dp(activity, 10)) }
                    )
                    if (arr == null || arr.length() == 0) {
                        listCol.addView(textView(activity, "暂无数据", 13f, 0xFF9AA0A6.toInt()))
                        return@launch
                    }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val hours = o.optInt("hours", 0)
                        val coins = o.optInt("coins", 0)
                        val exp = o.optInt("exp", 0)
                        val reached = o.optBoolean("reached", false)
                        val claimed = o.optBoolean("claimed", false)
                        val claimable = !claimed && (o.optBoolean("claimable", false) || reached)
                        val title = "累计 $hours 小时"
                        val sub = buildString {
                            append("奖励 ").append(coins).append(" 喵币")
                            if (exp > 0) append(" + ").append(exp).append(" 经验")
                            append(if (reached) " · 已达成" else " · 未达成")
                            if (claimed) append(" · 已领取") else if (claimable) append(" · 可领取")
                        }
                        val btnText = if (claimed) "已领取" else "领取"
                        listCol.addView(
                            makeCardWithAction(
                                activity, title, sub, btnText,
                                onAction = {
                                    if (claimable) {
                                        postJsonThen(
                                            activity, "/playtime/rewards/claim",
                                            JSONObject().put("hours", hours), "领取奖励"
                                        ) { load() }
                                    }
                                },
                                enabled = claimable,
                                disabledTip = if (claimed) null else "完成之后再来领取吧"
                            )
                        )
                    }
                } catch (e: Exception) {
                    handleError(activity, e)
                    removeAllViewsFaded(listCol)
                    listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
                }
            }
        }
        refresh.setOnClickListener { load() }
        load()
    }

    /** 市场行情（页面） /market/preview */
    fun renderMarketPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "市场行情", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val refresh = MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36)
            )
        }
        head.addView(refresh)
        container.addView(head)
        container.addView(listCol)

        fun fmtCents(v: Long): String = String.format(java.util.Locale.US, "%.2f", v / 100.0)
        fun sectionTitle(s: String) = textView(activity, s, 15f, 0xFFA0C4FF.toInt(), bold = true).apply {
            setPadding(0, dp(activity, 8), 0, dp(activity, 4))
        }
        fun muted(s: String) = textView(activity, s, 12f, 0xFF9AA0A6.toInt()).apply {
            setPadding(0, 0, 0, dp(activity, 8))
        }

        /** 旧版 /market/preview 回退结构 */
        fun renderOld(arr: JSONArray?) {
            if (arr == null || arr.length() == 0) {
                listCol.addView(muted("暂无行情数据"))
                return
            }
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = firstNonBlank(o, "name", "item_name", "id") ?: "物品"
                val buy = o.optDouble("buy", 0.0)
                val change = o.optDouble("change", 0.0)
                val arrow = if (change > 0) "↑" else if (change < 0) "↓" else "—"
                val sub = "买价 " + String.format(java.util.Locale.US, "%.3f", buy) +
                        " · " + arrow + " " + String.format(java.util.Locale.US, "%.2f", kotlin.math.abs(change)) + "%"
                listCol.addView(makeCard(activity, name, sub, null))
            }
        }

        /** 新版 /game/market：{trading, stocks[], corps[], shop:{categories[], items[]}, shop_error, ts} */
        fun renderNew(market: JSONObject) {
            val data = market.optJSONObject("data") ?: market
            val trading = data.optBoolean("trading", false)

            // ── 上市公司行情 ──
            listCol.addView(sectionTitle("📈 上市公司行情"))
            val stocks = data.optJSONArray("stocks")
            if (stocks == null || stocks.length() == 0) {
                listCol.addView(muted("还没有公司上市。游戏内公司执行 /corp ipo <价格> <股数> 后，这里就有行情。"))
            } else {
                for (i in 0 until stocks.length()) {
                    val o = stocks.optJSONObject(i) ?: continue
                    val nm = o.optString("name", "公司")
                    val last = o.optLong("last_price", 0L)
                    val open = o.optLong("day_open", 0L)
                    val bps = o.optLong("change_bps", 0L)
                    val vol = o.optLong("volume_today", 0L)
                    val pct = String.format(java.util.Locale.US, "%.2f", bps / 100.0)
                    val sub = "现价 ${fmtCents(last)} · 今开 ${fmtCents(open)} · ${if (bps >= 0) "+" else ""}$pct% · 今日量 $vol"
                    listCol.addView(makeCard(activity, nm, sub, null))
                }
            }

            // ── 公司名录（之前漏了）──
            listCol.addView(sectionTitle("🏢 公司名录"))
            val corps = data.optJSONArray("corps")
            if (corps == null || corps.length() == 0) {
                listCol.addView(muted("还没有公司。游戏内输入 /corp create <名字> <金额> 即可成立第一家公司。"))
            } else {
                for (i in 0 until corps.length()) {
                    val o = corps.optJSONObject(i) ?: continue
                    val nm = o.optString("name", "公司")
                    val owner = o.optString("owner", "").ifBlank {
                        o.optString("owner_uuid", "").take(8).let { if (it.isNotEmpty()) "$it…" else "未知" }
                    }
                    val cap = o.optLong("capital", 0L)
                    val members = o.optLong("members", 0L)
                    listCol.addView(makeCard(activity, nm,
                        "老板 $owner · 实缴 ${fmtCents(cap)} 星 · 成员 $members 人", null))
                }
            }

            // ── 物价市场（系统收购/出售价）──
            listCol.addView(sectionTitle("🛒 物价市场"))
            val shopError = data.optString("shop_error", "")
            val shopObj = data.optJSONObject("shop")
            val shopArr = shopObj?.optJSONArray("items") ?: data.optJSONArray("items")
            if (shopError.isNotBlank()) {
                listCol.addView(textView(activity, "物价行情暂不可用：$shopError", 13f, 0xFFE57373.toInt()))
            } else if (shopArr == null || shopArr.length() == 0) {
                listCol.addView(muted("暂无可交易物品"))
            } else {
                for (i in 0 until shopArr.length()) {
                    val o = shopArr.optJSONObject(i) ?: continue
                    val nm = o.optString("name", o.optString("key", "物品"))
                    val catName = o.optString("category_name", "")
                    val ask = o.optLong("ask", 0L)
                    val bid = o.optLong("bid", 0L)
                    val mid = o.optLong("mid", 0L)
                    val stock = o.optLong("stock", 0L)
                    val bps = o.optLong("change_bps", 0L)
                    val pct = String.format(java.util.Locale.US, "%.2f", bps / 100.0)
                    val sub = buildString {
                        if (catName.isNotBlank()) append(catName).append(" · ")
                        append("买入 ${fmtCents(ask)} · 卖出 ${fmtCents(bid)} · 均价 ${fmtCents(mid)} · 库存 $stock · ${if (bps >= 0) "+" else ""}$pct%")
                    }
                    listCol.addView(makeCard(activity, nm, sub, null))
                }
            }
            // 分类汇总（categories）——官方页面把它作为筛选，这里做成一行提示
            val cats = shopObj?.optJSONArray("categories")
            if (cats != null && cats.length() > 0) {
                val parts = mutableListOf<String>()
                for (i in 0 until cats.length()) {
                    val c = cats.optJSONObject(i) ?: continue
                    val cn = c.optString("name", c.optString("key", ""))
                    if (cn.isNotBlank()) parts.add("$cn(${c.optInt("enabled", 0)})")
                }
                if (parts.isNotEmpty()) {
                    listCol.addView(muted("分类：" + parts.joinToString("  ")))
                }
            }
            if (!trading) {
                listCol.addView(textView(activity, "🔒 行情预览版：交易通道上线后开放下单（游戏内 /stock、/shop 不受影响）", 12f, 0xFF9AA0A6.toInt()))
            }
        }

        fun doLoad() {
            removeAllViewsFaded(listCol)
            listCol.addView(loadingRow(activity))
            activity.lifecycleScope.launch {
                try {
                    val market = withContext(Dispatchers.IO) {
                        LoadingOverlay.quiet {
                            try {
                                api.get("/game/market")
                            } catch (e: Exception) {
                                // 404/503 回退旧市场
                                val code = (e as? ApiClient.ApiException)?.code ?: 0
                                if (code == 404 || code == 503) api.get("/market/preview", requiresAuth = false) else throw e
                            }
                        }
                    }
                    removeAllViewsFaded(listCol)
                    val data = market.opt("data")
                    if (data is JSONObject && (data.has("stocks") || data.has("shop") || data.has("items") || data.has("corps"))) {
                        renderNew(market)
                    } else {
                        renderOld(toArray(market))
                    }
                } catch (e: Exception) {
                    removeAllViewsFaded(listCol)
                    handleError(activity, e)
                    listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
                }
            }
        }
        refresh.setOnClickListener { doLoad() }
        doLoad()
    }

    /** 投票（页面 + 投票按钮） /polls + POST /polls/{id}/vote {option_id} */
    fun renderPollsPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "投票", "/polls", actionText = "投票") { o ->
            val id = o.optInt("id", -1)
            val opts = o.optJSONArray("options")
            Triple(itemTitle(o), itemSubtitle(o), {
                val choices = ArrayList<Triple<String, String, () -> Unit>>()
                if (opts != null) {
                    for (i in 0 until opts.length()) {
                        val it = opts.optJSONObject(i) ?: continue
                        val oid = it.optInt("id", -1)
                        val nm = it.optString("name", "选项 ${i + 1}")
                        val votes = it.optInt("votes", 0)
                        if (oid > 0) {
                            choices.add(Triple(nm, "$votes 票", {
                                postJsonThen(activity, "/polls/$id/vote", JSONObject().put("option_id", oid), "投票", null)
                            }))
                        }
                    }
                }
                if (choices.isEmpty()) {
                    choices.add(Triple("赞成", "", { postJsonThen(activity, "/polls/$id/vote", JSONObject().put("option_id", 1), "投票", null) }))
                    choices.add(Triple("反对", "", { postJsonThen(activity, "/polls/$id/vote", JSONObject().put("option_id", 2), "投票", null) }))
                }
                listDialog(activity, "投票：" + itemTitle(o), choices)
            })
        }

    /** 周目（页面） /seasons */
    fun renderSeasonsPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "周目", "/seasons")

    /** 意见箱（页面 + 提交意见） /suggestions */
    fun renderSuggestionsPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "意见箱", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(MaterialButton(activity).apply {
            text = "提交意见"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36)
            )
            setOnClickListener {
                val et = EditText(activity).apply {
                    hint = "写下你的建议…"
                    minLines = 4
                    gravity = android.view.Gravity.TOP
                    setTextColor(0xFFEDEDED.toInt())
                    setHintTextColor(0xFF6B6B6B.toInt())
                }
                MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
                    .setTitle("提交意见")
                    .setView(et)
                    .setPositiveButton("提交") { _, _ ->
                        val t = et.text.toString().trim()
                        if (t.isEmpty()) return@setPositiveButton
                        postJsonThen(activity, "/suggestions", JSONObject().put("content", t), "提交意见") {
                            renderSuggestionsPage(activity, container)
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        })
        container.addView(head)

        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)
        listCol.addView(loadingRow(activity))
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/suggestions") } }
                LogManager.log("[PAGE] /suggestions => " + root.toString().take(400))
                val arr = toArray(root)
                removeAllViewsFaded(listCol)
                if (arr == null || arr.length() == 0) {
                    listCol.addView(textView(activity, "暂无意见", 13f, 0xFF9AA0A6.toInt()))
                } else {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val sid = o.optInt("id", -1)
                        if (sid > 0) {
                            listCol.addView(makeCardWithAction(activity, itemTitle(o), itemSubtitle(o), "删除", {
                                MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
                                    .setTitle("删除意见")
                                    .setMessage("确定删除这条意见吗？")
                                    .setPositiveButton("删除") { _, _ ->
                                        activity.lifecycleScope.launch {
                                            try {
                                                LoadingOverlay.quiet { api.deleteSuggestion(sid) }
                                                Toast.makeText(activity, "已删除", Toast.LENGTH_SHORT).show()
                                                renderSuggestionsPage(activity, container)
                                            } catch (e: Exception) {
                                                Toast.makeText(activity, "删除失败：" + e.message, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                    .setNegativeButton("取消", null)
                                    .show()
                            }))
                        } else {
                            listCol.addView(makeCard(activity, itemTitle(o), itemSubtitle(o), null))
                        }
                    }
                }
            } catch (e: Exception) {
                removeAllViewsFaded(listCol)
                handleError(activity, e)
                listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
            }
        }
    }

    /** POST 并支持成功回调 */
    private fun postJsonThen(
        activity: AppCompatActivity,
        path: String,
        body: JSONObject,
        label: String,
        onDone: (() -> Unit)?
    ) {
        activity.lifecycleScope.launch {
            try {
                val r = LoadingOverlay.quiet { api.request("POST", path, body) }
                Toast.makeText(activity, "$label：" + friendly(r, "成功"), Toast.LENGTH_LONG).show()
                onDone?.invoke()
            } catch (e: Exception) {
                Toast.makeText(activity, "${label}失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ==================== 第二批新功能 ====================

    /** 统一错误处理：登录失效 → 清理会话并提示重新登录 */
    private fun handleError(activity: AppCompatActivity, e: Exception) {
        val msg = e.message ?: "未知错误"
        if (msg.contains("登录已失效") || msg.contains("未登录") || msg.contains("token") || msg.contains("Token")) {
            (activity as? MainActivity)?.onSessionExpired()
        } else {
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        }
    }

    /** 在容器末尾追加一个"标题 + 列表"区块（不清空容器，用于多区块页面） */
    private fun appendSection(
        activity: AppCompatActivity,
        container: LinearLayout,
        title: String,
        path: String,
        actionText: String? = null,
        itemMapper: ((JSONObject) -> Triple<String, String, (() -> Unit)?>)? = null
    ) {
        container.addView(textView(activity, title, 16f, 0xFFA0C4FF.toInt(), bold = true).apply {
            setPadding(0, dp(activity, 12), 0, dp(activity, 8))
        })
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)
        listCol.addView(loadingRow(activity))
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get(path) } }
                LogManager.log("[PAGE] $path => " + root.toString().take(300))
                val arr = toArray(root)
                removeAllViewsFaded(listCol)
                if (arr == null || arr.length() == 0) {
                    listCol.addView(textView(activity, "暂无数据", 12f, 0xFF9AA0A6.toInt()))
                    return@launch
                }
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val m = itemMapper?.invoke(o) ?: Triple(itemTitle(o), itemSubtitle(o), null)
                    if (m.third != null && actionText != null) {
                        listCol.addView(makeCardWithAction(activity, m.first, m.second, actionText, m.third!!))
                    } else {
                        listCol.addView(makeCard(activity, m.first, m.second, m.third))
                    }
                }
            } catch (e: Exception) {
                removeAllViewsFaded(listCol)
                handleError(activity, e)
                listCol.addView(textView(activity, "加载失败：" + e.message, 12f, 0xFFE57373.toInt()))
            }
        }
    }

    /** 决斗场（页面）：对齐朋友端布局 —— 我的排位 / 近期对局 / 排位匹配 / 在线对手 / 收到的挑战 / 排行榜 */
    fun renderPvpPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()

        // 1) 我的排位
        appendSection(activity, container, "我的排位", "/pvp/me") { o ->
            val rank = o.optInt("rank_position", o.optInt("rank", o.optInt("position", 0)))
            val name = firstNonBlank(o, "name", "nickname", "username", "player_name") ?: ""
            val tier = firstNonBlank(o, "tier", "rank_name", "dan") ?: ""
            val pts = o.optInt("rating", o.optInt("points", o.optInt("score", 0)))
            val peak = o.optInt("peak_rating", o.optInt("max_points", o.optInt("highest", 0)))
            val wins = o.optInt("wins", o.optInt("win_count", 0))
            val losses = o.optInt("losses", o.optInt("lose_count", 0))
            val matches = o.optInt("matches", o.optInt("total", o.optInt("games", 0)))
            val totalPlayers = o.optInt("total_players", 0)
            val nextTier = o.optJSONObject("next_tier")
            val nextTierName = nextTier?.optString("tier", "") ?: ""
            val nextNeed = nextTier?.optInt("need", 0) ?: 0
            val title = buildString {
                append("#").append(rank)
                if (totalPlayers > 0) append(" / ").append(totalPlayers)
                if (name.isNotBlank()) append(" ").append(name)
                if (tier.isNotBlank()) append(" · ").append(tier)
                append(" · ").append(pts).append(" 分")
            }
            val sub = buildString {
                append(wins).append("胜 · ").append(losses).append("负 · ").append(matches).append("场")
                if (peak > 0) append(" · 最高 ").append(peak).append(" 分")
                if (nextTierName.isNotBlank()) append(" · 距").append(nextTierName).append("还需 ").append(nextNeed)
            }
            Triple(title, sub, null)
        }

        // 2) 近期对局
        appendSection(activity, container, "近期对局", "/pvp/history")

        // 3) 排位匹配（自定义区块：绑定提示 + 偏好 + 状态 + 开始匹配）
        container.addView(textView(activity, "排位匹配", 16f, 0xFFA0C4FF.toInt(), bold = true).apply {
            setPadding(0, dp(activity, 12), 0, dp(activity, 8))
        })
        val matchInfo = textView(activity, "", 13f, 0xFF9AA0A6.toInt())
        val matchLoading = loadingRow(activity)
        container.addView(matchLoading)
        container.addView(matchInfo)
        val matchBtn = MaterialButton(activity).apply {
            text = "开始匹配"
            textSize = 13f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 18), 0, dp(activity, 18), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 40)
            ).apply { topMargin = dp(activity, 10) }
            setOnClickListener {
                postJsonThen(activity, "/pvp/match/join", JSONObject(), "开始匹配") {
                    renderPvpPage(activity, container)
                }
            }
        }
        container.addView(matchBtn)
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/pvp/match/status") } }
                LogManager.log("[PAGE] /pvp/match/status => " + root.toString().take(300))
                val d = root.optJSONObject("data") ?: root
                val bound = d.optBoolean("bound", false) || d.optBoolean("game_bound", false)
                val pref = firstNonBlank(d, "time_preference", "preference", "time") ?: "未设置"
                val rawState = firstNonBlank(d, "state", "status") ?: ""
                val status = when (rawState.lowercase()) {
                    "idle" -> "未在匹配"
                    "matching" -> "匹配中"
                    "matched" -> "已匹配"
                    "in_game", "playing" -> "对局中"
                    else -> rawState.ifBlank { "未知" }
                }
                matchInfo.text = buildString {
                    if (!bound) append("请先在游戏内绑定游戏账号\n\n")
                    append("时间偏好：").append(pref).append("\n\n")
                    append("状态：").append(status)
                }
                matchLoading.visibility = ViewGroup.GONE
            } catch (e: Exception) {
                handleError(activity, e)
                matchLoading.visibility = ViewGroup.GONE
                matchInfo.text = "加载失败：" + e.message
            }
        }

        // 4) 在线对手（发起挑战）
        appendSection(activity, container, "发起挑战（在线对手）", "/pvp/online", actionText = "挑战") { o ->
            val name = firstNonBlank(o, "player_name", "name", "nickname", "username") ?: "玩家"
            val id = o.optInt("id", o.optInt("account_id", -1))
            Triple(name, itemSubtitle(o), {
                postJsonThen(
                    activity, "/pvp/challenge",
                    JSONObject().put("opponent_id", id).put("target_id", id),
                    "发起挑战", null
                )
            })
        }

        // 5) 挑战（收到的 / 已发出的）
        container.addView(textView(activity, "挑战", 16f, 0xFFA0C4FF.toInt(), bold = true).apply {
            setPadding(0, dp(activity, 12), 0, dp(activity, 8))
        })
        val chalCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(chalCol)
        val chalLoading = loadingRow(activity)
        chalCol.addView(chalLoading)
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/pvp/incoming") } }
                LogManager.log("[PAGE] /pvp/incoming => " + root.toString().take(300))
                val d = root.optJSONObject("data")
                val incoming = d?.optJSONArray("incoming")
                val outgoing = d?.optJSONArray("outgoing")

                chalCol.removeView(chalLoading)
                fun renderList(title: String, arr: org.json.JSONArray?, canAccept: Boolean) {
                    chalCol.addView(textView(activity, title, 13f, 0xFF9AA0A6.toInt()).apply {
                        setPadding(0, dp(activity, 8), 0, dp(activity, 4))
                    })
                    if (arr == null || arr.length() == 0) {
                        chalCol.addView(textView(activity, "暂无", 12f, 0xFF6B6B6B.toInt()))
                        return
                    }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optInt("id", -1)
                        val t = itemTitle(o)
                        val s = itemSubtitle(o)
                        if (canAccept && id > 0) {
                            chalCol.addView(makeCardWithAction(activity, t, s, "接受", {
                                postJsonThen(
                                    activity, "/pvp/challenge/respond",
                                    JSONObject().put("challenge_id", id).put("accept", true),
                                    "接受挑战", null
                                )
                            }))
                        } else {
                            chalCol.addView(makeCard(activity, t, s, null))
                        }
                    }
                }
                renderList("收到的挑战", incoming, true)
                renderList("已发出的挑战", outgoing, false)
            } catch (e: Exception) {
                handleError(activity, e)
                chalCol.addView(textView(activity, "加载失败：" + e.message, 12f, 0xFFE57373.toInt()))
            }
        }

        // 6) 排行榜
        appendSection(activity, container, "排行榜", "/pvp/rank") { o ->
            val rank = o.optInt("rank", o.optInt("position", 0))
            val name = firstNonBlank(o, "nickname", "player_name", "username", "name", "player")
                ?: ""
            val tier = firstNonBlank(o, "tier", "rank_name", "dan", "level_name", "level") ?: ""
            val pts = o.optInt("points", o.optInt("score", o.optInt("rating", o.optInt("mmr", 0))))
            val title = buildString {
                append("#").append(rank)
                if (name.isNotBlank()) append(" ").append(name)
                if (tier.isNotBlank()) append(" · ").append(tier)
                append(" · ").append(pts).append(" 分")
            }
            Triple(title, itemSubtitle(o), null)
        }
    }

    /** YSM 皮肤（页面）：刷新 / 上传 / 列表 */
    /**
     * YSM 皮肤（页面）
     *
     * 接口（地址见 YsmApi.kt 私有常量，不在 UI 暴露）：
     *   GET  /history?player={player}  → 该玩家已上传的皮肤列表
     *   POST /upload_v2 (multipart)     → code / player_name / is_public / skin_file
     *   POST /confirm_duplicate        → 重复皮肤二次授权
     */
    /** 我的角色（GET /gamebind/status → bindings[]：game_name / verified） */
    fun renderCharacterPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "我的角色", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
        }.also { it.setOnClickListener { renderCharacterPage(activity, container) } })
        container.addView(head)
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)
        listCol.addView(textView(activity, "加载中…", 13f, 0xFF9AA0A6.toInt()))
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.gameBindStatus() } }
                removeAllViewsFaded(listCol)
                val arr = root.optJSONArray("bindings") ?: root.optJSONObject("data")?.optJSONArray("bindings") ?: root.optJSONArray("data")
                if (arr == null || arr.length() == 0) {
                    listCol.addView(textView(activity, "还没有绑定游戏角色。到「账号绑定」获取验证码，进服在聊天栏输入 /lwbind 验证码完成绑定。", 13f, 0xFF9AA0A6.toInt()))
                } else {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = firstNonBlank(o, "game_name", "name", "player_name") ?: "角色"
                        val verified = o.optInt("verified", 0) == 1 || o.optBoolean("verified", false)
                        val sub = if (verified) "已绑定" else "未验证"
                        listCol.addView(makeCard(activity, name, sub, null))
                    }
                }
            } catch (e: Exception) {
                removeAllViewsFaded(listCol)
                handleError(activity, e)
                listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
            }
        }
    }

    /** 我的表情（GET /user/emojis） */
    fun renderEmojisPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "我的表情", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
        }.also { it.setOnClickListener { renderEmojisPage(activity, container) } })
        container.addView(head)
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)
        listCol.addView(textView(activity, "加载中…", 13f, 0xFF9AA0A6.toInt()))
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.userEmojis() } }
                removeAllViewsFaded(listCol)
                val arr = root.optJSONArray("data") ?: root.optJSONArray("emojis") ?: root.optJSONArray("items") ?: toArray(root)
                if (arr == null || arr.length() == 0) {
                    listCol.addView(textView(activity, "还没有表情", 13f, 0xFF9AA0A6.toInt()))
                } else {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = firstNonBlank(o, "name", "emoji", "id") ?: "表情"
                        val url = firstNonBlank(o, "url", "src", "path") ?: ""
                        listCol.addView(makeCard(activity, name, url, null))
                    }
                }
            } catch (e: Exception) {
                removeAllViewsFaded(listCol)
                handleError(activity, e)
                listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
            }
        }
    }

    fun renderYsmPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()

        // 顶部：标题 + 服务器地址
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 8))
        }
        head.addView(textView(activity, "YSM 皮肤", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        container.addView(head)


        // 操作按钮行
        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(activity, 10))
        }
        val btnUpload = com.google.android.material.button.MaterialButton(activity).apply {
            text = "上传皮肤"
            textSize = 13f
            setTextColor(android.graphics.Color.BLACK)
            setBackgroundColor(0xFFA0C4FF.toInt())
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10))
        }
        val btnRefresh = com.google.android.material.button.MaterialButton(activity).apply {
            text = "刷新"
            textSize = 13f
            setTextColor(0xFFA0C4FF.toInt())
            setBackgroundColor(0xFF2A2A2A.toInt())
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(activity, 8) }
            setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10))
        }
        btnRow.addView(btnUpload)
        btnRow.addView(btnRefresh)
        container.addView(btnRow)

        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)

        fun myName(): String {
            val prefs = activity.getSharedPreferences("xdyl_settings", android.content.Context.MODE_PRIVATE)
            return prefs.getString("my_player_name", "") ?: ""
        }

        fun load() {
            removeAllViewsFaded(listCol)
            listCol.addView(loadingRow(activity))
            activity.lifecycleScope.launch {
                try {
                    // 先确保有玩家名
                    var name = myName()
                    if (name.isBlank()) {
                        val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/user/profile") } }
                        val d = root.optJSONObject("data") ?: root
                        name = d.optString("nickname", d.optString("username", ""))
                        if (name.isNotBlank()) {
                            activity.getSharedPreferences("xdyl_settings", android.content.Context.MODE_PRIVATE)
                                .edit().putString("my_player_name", name).apply()
                        }
                    }
                    if (name.isBlank()) {
                        removeAllViewsFaded(listCol)
                        listCol.addView(textView(activity, "未获取到玩家名，请先到「我的」刷新资料", 13f, 0xFFE57373.toInt()))
                        return@launch
                    }

                    val skins = withContext(Dispatchers.IO) { YsmApi.history(activity, name) }
                    removeAllViewsFaded(listCol)
                    if (skins == null) {
                        listCol.addView(textView(activity, "YSM 服务连接失败，请稍后重试", 13f, 0xFFE57373.toInt()))
                        return@launch
                    }
                    if (skins.isEmpty()) {
                        listCol.addView(textView(activity, "还没有上传过皮肤", 13f, 0xFF9AA0A6.toInt()))
                        return@launch
                    }
                    skins.forEach { sk ->
                        val sub = buildString {
                            append("模型：").append(sk.modelId.ifBlank { "-" })
                            if (sk.isDuplicate) append(" · 重复")
                            if (sk.uploadTime.isNotBlank()) append(" · ").append(sk.uploadTime.replace('T', ' ').take(16))
                            append("\nMD5：").append(sk.fileMd5.take(16))
                        }
                        listCol.addView(makeCard(activity, sk.modelId.ifBlank { "皮肤" }, sub, null))
                    }
                } catch (e: Exception) {
                    handleError(activity, e)
                    removeAllViewsFaded(listCol)
                    listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
                }
            }
        }

        btnRefresh.setOnClickListener { load() }

        btnUpload.setOnClickListener {
            val name = myName()
            if (name.isBlank()) {
                AppDialogs.tip(activity, "未获取到玩家名", "请先到「我的」页刷新资料")
                return@setOnClickListener
            }
            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), 0)
            }
            wrap.addView(textView(activity, "玩家：$name", 12f, 0xFF888888.toInt()))
            val etCode = android.widget.EditText(activity).apply {
                hint = "皮肤兑换码"
                setTextColor(android.graphics.Color.WHITE)
            }
            wrap.addView(etCode)
            val cbPublic = android.widget.CheckBox(activity).apply {
                text = "公开可见"
                setTextColor(0xFFCCCCCC.toInt())
                isChecked = false
            }
            wrap.addView(cbPublic)

            www.xdyl.hygge.com.appearance.UiDialogBuilder(activity, R.style.DialogAnimation)
                .setTitle("上传 YSM 皮肤")
                .setView(wrap)
                .setPositiveButton("选择文件") { _, _ ->
                    val code = etCode.text.toString().trim()
                    if (code.isBlank()) {
                        AppDialogs.tip(activity, "缺少兑换码", "请输入皮肤兑换码")
                        return@setPositiveButton
                    }
                    FileManagerDialog.show(
                        activity,
                        title = "选择皮肤文件",
                        startDir = android.os.Environment.getExternalStorageDirectory().absolutePath,
                        extensions = arrayOf("zip", "ysm", "json", "png"),
                        mode = FileManagerDialog.MODE_FILE
                    ) { f ->
                        AppDialogs.tip(activity, "开始上传", "文件：${f.name}\n请稍候…")
                        activity.lifecycleScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                YsmApi.upload(activity, code, name, cbPublic.isChecked, f)
                            }
                            when (res) {
                                is YsmApi.UploadResult.Ok -> {
                                    AppDialogs.tip(activity, "上传成功", "模型 ID：" + (firstNonBlank(res.raw, "model_id", "model") ?: "-"))
                                    load()
                                }
                                is YsmApi.UploadResult.Duplicate -> {
                                    val orig = firstNonBlank(res.raw, "original_model_id", "model_id") ?: ""
                                    AppDialogs.confirm(
                                        activity,
                                        "检测到重复皮肤",
                                        "这个模型已存在（原始 ID：" + (if (orig.isBlank()) "未知" else orig) + "），是否继续授权替换？",
                                        onConfirm = {
                                            activity.lifecycleScope.launch {
                                                val ok = withContext(Dispatchers.IO) {
                                                    YsmApi.confirmDuplicate(activity, code, name, orig)
                                                }
                                                AppDialogs.tip(activity, if (ok) "已授权" else "授权失败", if (ok) "请稍后刷新查看" else "请检查兑换码")
                                                if (ok) load()
                                            }
                                        }
                                    )
                                }
                                is YsmApi.UploadResult.Fail -> AppDialogs.tip(activity, "上传失败", res.message)
                            }
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        load()
    }

    /** 游戏账号绑定（页面 + 解除按钮） */
    fun renderGameBindingsPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "游戏账号绑定", "/user/game-bindings", actionText = "解除") { o ->
            val id = o.optInt("id", -1)
            // 标题显示游戏账号名（game_name），不是绑定记录主键 id
            val gameName = firstNonBlank(o, "game_name", "gameName", "name", "player_name")
                ?: "未命名账号"
            val sub = buildString {
                val t = firstNonBlank(o, "created_at", "created", "buy_time") ?: ""
                if (t.isNotBlank()) append("绑定于 ").append(t)
                val uuid = firstNonBlank(o, "uuid", "player_uuid") ?: ""
                if (uuid.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("UUID ").append(uuid)
                }
            }
            Triple(
                gameName, sub,
                if (id > 0) ({ postJsonThen(activity, "/user/game-bindings/delete", JSONObject().put("id", id), "解除绑定", null) }) else null
            )
        }

    /** 爱发电（页面 + 领取按钮）：POST /afdian/status {out_trade_no}、POST /afdian/claim {out_trade_no} */
    fun renderAfdianPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        container.addView(textView(activity, "爱发电", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            setPadding(0, dp(activity, 4), 0, dp(activity, 10))
        })
        val etOrder = EditText(activity).apply {
            hint = "爱发电订单号（out_trade_no）"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
            setSingleLine(true)
        }
        container.addView(etOrder)
        val tv = textView(activity, "", 13f, 0xFF9AA0A6.toInt())
        container.addView(tv)
        container.addView(MaterialButton(activity).apply {
            text = "查询订单状态"
            textSize = 13f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 18), 0, dp(activity, 18), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 40)
            ).apply { topMargin = dp(activity, 10) }
            setOnClickListener {
                val no = etOrder.text.toString().trim()
                if (no.isEmpty()) { Toast.makeText(activity, "请输入订单号", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                activity.lifecycleScope.launch {
                    try {
                        val root = withContext(Dispatchers.IO) {
                            LoadingOverlay.quiet { api.request("POST", "/afdian/status", JSONObject().put("out_trade_no", no)) }
                        }
                        LogManager.log("[PAGE] /afdian/status => " + root.toString().take(300))
                        tv.text = friendly(root, "已加载")
                    } catch (e: Exception) {
                        tv.text = "查询失败：" + e.message
                    }
                }
            }
        })
        container.addView(MaterialButton(activity).apply {
            text = "领取赞助奖励"
            textSize = 13f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 18), 0, dp(activity, 18), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 40)
            ).apply { topMargin = dp(activity, 10) }
            setOnClickListener {
                val no = etOrder.text.toString().trim()
                if (no.isEmpty()) { Toast.makeText(activity, "请输入订单号", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                postJsonThen(activity, "/afdian/claim", JSONObject().put("out_trade_no", no), "领取赞助奖励", null)
            }
        })
    }
    /** 密码找回（弹窗：邮箱 → 验证码 → 新密码） */
    fun showPasswordReset(activity: AppCompatActivity) {
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0)
        }
        val etEmail = EditText(activity).apply {
            hint = "邮箱"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
        }
        val etCode = EditText(activity).apply {
            hint = "验证码"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
        }
        val etNew = EditText(activity).apply {
            hint = "新密码"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
        }
        col.addView(etEmail)
        col.addView(etCode)
        col.addView(etNew)

        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("重置密码")
            .setView(col)
            .setNeutralButton("发送验证码") { _, _ ->
                val em = etEmail.text.toString().trim()
                if (em.isNotEmpty()) {
                    // 忘记密码流程用 /forgot-password（官方客户端）；/send-verify-code 是注册/改用户名用的
                    postJsonThen(activity, "/forgot-password", JSONObject().put("email", em), "发送验证码", null)
                } else {
                    Toast.makeText(activity, "请先填写邮箱", Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton("重置") { _, _ ->
                val em = etEmail.text.toString().trim()
                val code = etCode.text.toString().trim()
                val np = etNew.text.toString().trim()
                if (em.isEmpty() || code.isEmpty() || np.isEmpty()) {
                    Toast.makeText(activity, "邮箱/验证码/新密码都不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                postJsonThen(
                    activity, "/reset-password",
                    // 官方客户端用的字段名是 new_password（不是 password）
                    JSONObject().put("email", em).put("code", code).put("new_password", np),
                    "重置密码", null
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 论坛分类（页面） */
    fun renderCategoriesPage(activity: AppCompatActivity, container: LinearLayout) =
        renderPage(activity, container, "论坛分类", "/forum/categories")

    /** 称号商店（页面）：GET /titles/catalog → {presets[], custom{price_per_char,max_len}, my_title, coins} */
    fun renderTitleShopPage(activity: AppCompatActivity, container: LinearLayout) {
        container.removeAllViews()
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 12))
        }
        head.addView(textView(activity, "称号商店", 18f, 0xFFA0C4FF.toInt(), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(MaterialButton(activity).apply {
            text = "刷新"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
        }.also { it.setOnClickListener { renderTitleShopPage(activity, container) } })
        container.addView(head)

        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        container.addView(listCol)
        listCol.addView(textView(activity, "加载中…", 13f, 0xFF9AA0A6.toInt()))

        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/titles/catalog") } }
                removeAllViewsFaded(listCol)
                val data = root.optJSONObject("data") ?: root
                val presets = data.optJSONArray("presets") ?: data.optJSONArray("items")
                val custom = data.optJSONObject("custom")
                val pricePerChar = custom?.optInt("price_per_char", 0) ?: 0
                val maxLen = custom?.optInt("max_len", 0) ?: 0
                val myTitle = firstNonBlank(data, "my_title", "title") ?: ""
                val coins = data.optInt("coins", -1)

                // 当前佩戴 + 喵喵币
                val info = buildString {
                    if (myTitle.isNotBlank()) append("当前称号：").append(stripTitleColors(myTitle))
                    if (coins >= 0) {
                        if (isNotEmpty()) append(" · ")
                        append("喵喵币 ").append(coins)
                    }
                }
                if (info.isNotBlank()) {
                    listCol.addView(textView(activity, info, 12.5f, 0xFF9AA0A6.toInt()).apply {
                        setPadding(0, 0, 0, dp(activity, 8))
                    })
                }

                // 自定义称号输入
                val etCustom = EditText(activity).apply {
                    hint = "输入自定义称号"
                    setTextColor(0xFFEDEDED.toInt())
                    setHintTextColor(0xFF6B6B6B.toInt())
                    textSize = 14f
                }
                val tvCustomHint = textView(activity, "", 12f, 0xFF9AA0A6.toInt())
                val btnCustomBuy = MaterialButton(activity).apply {
                    text = "购买自定义称号"
                    textSize = 13f
                    setTextColor(0xFF10131A.toInt())
                    setBackgroundColor(0xFFA0C4FF.toInt())
                }
                listCol.addView(etCustom)
                listCol.addView(tvCustomHint)
                listCol.addView(btnCustomBuy)

                fun refreshHint() {
                    val raw = etCustom.text.toString().trim()
                    if (raw.isEmpty()) {
                        tvCustomHint.text = if (pricePerChar > 0) "每个可见字符 " + pricePerChar + " 喵喵币" + (if (maxLen > 0) "，最长 " + maxLen + " 字" else "") else ""
                        btnCustomBuy.isEnabled = false
                        return
                    }
                    val visible = titleVisibleLength(raw)
                    val ok = visible in 1..(if (maxLen > 0) maxLen else 64) && raw.length <= 64
                    tvCustomHint.text = if (ok) {
                        if (pricePerChar > 0) "将花费 " + (visible * pricePerChar) + " 喵喵币（" + visible + " 个可见字符）" else ""
                    } else {
                        "自定义称号仅支持中文、字母、数字、_、·、×（可穿插色码 &e / &#ffaa00），最长 " + (if (maxLen > 0) maxLen else 64) + " 字"
                    }
                    tvCustomHint.setTextColor(if (ok) 0xFF9AA0A6.toInt() else 0xFFE57373.toInt())
                    btnCustomBuy.isEnabled = ok
                }
                etCustom.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshHint() }
                    override fun afterTextChanged(s: android.text.Editable?) {}
                })
                refreshHint()
                btnCustomBuy.setOnClickListener {
                    val raw = etCustom.text.toString().trim()
                    if (raw.isNotEmpty()) confirmBuyTitle(activity, raw, pricePerChar, true)
                }

                // 预设称号
                if (presets != null && presets.length() > 0) {
                    listCol.addView(textView(activity, "预设称号", 14f, 0xFFA0C4FF.toInt(), bold = true).apply {
                        setPadding(0, dp(activity, 10), 0, dp(activity, 6))
                    })
                    for (i in 0 until presets.length()) {
                        val o = presets.optJSONObject(i) ?: continue
                        val name = titleRaw(o)
                        val price = o.optInt("price", 0)
                        // 传原文（带 &#RRGGBB / &a 色码）→ textView 内部 RichText.apply 会渲染颜色；
                        // 之前传的是 stripTitleColors(name)，把色码全剥了，所以颜色不显示。
                        listCol.addView(makeCardWithAction(activity, name, "喵喵币 " + price, "购买", {
                            confirmBuyTitle(activity, name, 0, false, price)
                        }))
                    }
                } else {
                    listCol.addView(textView(activity, "暂无预设称号", 13f, 0xFF9AA0A6.toInt()))
                }
            } catch (e: Exception) {
                removeAllViewsFaded(listCol)
                handleError(activity, e)
                listCol.addView(textView(activity, "加载失败：" + e.message, 13f, 0xFFE57373.toInt()))
            }
        }
    }

    /** 输入自定义称号 → 校验 → 二次确认购买 */
    private fun askCustomTitle(activity: AppCompatActivity, pricePerChar: Int, maxLen: Int) {
        val et = EditText(activity).apply {
            hint = "输入自定义称号"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
            textSize = 14f
        }
        val limit = if (maxLen > 0) maxLen else 64
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("自定义称号")
            .setMessage("支持中文、字母、数字、_、·、×，可穿插色码 &e / &#ffaa00；最长 " + limit + " 字" +
                (if (pricePerChar > 0) "，每个可见字符 " + pricePerChar + " 喵喵币" else ""))
            .setView(et)
            .setPositiveButton("下一步") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isEmpty()) {
                    Toast.makeText(activity, "称号不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val visible = titleVisibleLength(raw)
                if (visible < 1 || visible > limit) {
                    Toast.makeText(activity, "可见字符数需在 1~" + limit + " 之间", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                confirmBuyTitle(activity, raw, pricePerChar, true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 购买称号前的二次确认 */
    private fun confirmBuyTitle(activity: AppCompatActivity, rawTitle: String, pricePerChar: Int, isCustom: Boolean, presetPrice: Int = 0) {
        val visible = titleVisibleLength(rawTitle)
        val price = if (isCustom) visible * pricePerChar else presetPrice
        val msg = if (isCustom) {
            "自定义称号「" + stripTitleColors(rawTitle) + "」需要 " + price + " 喵喵币（" + visible + " 个可见字符 × " + pricePerChar + "/字），确定购买？"
        } else {
            "花费 " + price + " 喵喵币购买称号「" + stripTitleColors(rawTitle) + "」？"
        }
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("确认购买")
            .setMessage(msg)
            .setPositiveButton("购买") { _, _ -> buyTitle(activity, rawTitle) }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 弹窗模式（保留） ====================

    fun listDialog(
        activity: AppCompatActivity,
        title: String,
        rows: List<Triple<String, String, (() -> Unit)?>>
    ) {
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 8))
        }
        val scroll = ScrollView(activity).apply { addView(col) }
        val dialog = MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .create()
        if (rows.isEmpty()) {
            col.addView(textView(activity, "暂无数据", 14f, 0xFF9AA0A6.toInt()))
        }
        for ((t, s, onClick) in rows) {
            col.addView(makeCard(activity, t, s, onClick))
        }
        dialog.show()
    }

    /** 我的称号（弹窗版，供「我的」页称号胶囊点击使用） */
    fun showMyTitles(activity: AppCompatActivity) {
        val dlg = showLoadingDialog(activity, "正在加载称号…")
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/titles/mine") } }
                val arr = toArray(root)
                val rows = mutableListOf<Triple<String, String, (() -> Unit)?>>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val title = titleRaw(o)
                        val wearing = o.optInt("wearing", 0) == 1 || o.optBoolean("wearing", false)
                        val count = o.optInt("count", 0)
                        val sub = buildString {
                            if (count > 0) append("拥有 ").append(count).append(" 次")
                            if (wearing) { if (isNotEmpty()) append(" · "); append("佩戴中") }
                        }
                        rows.add(Triple(title, sub, if (!wearing) ({ wearTitle(activity, title) }) else null))
                    }
                }
                if (rows.isEmpty()) {
                    rows.add(Triple("还没有称号", "点下面进称号商店看看", { showTitleShop(activity) }))
                } else {
                    rows.add(0, Triple("称号商店", "购买新的称号", { showTitleShop(activity) }))
                }
                dlg.dismiss()
                listDialog(activity, "我的称号（点击佩戴）", rows)
            } catch (e: Exception) {
                dlg.dismiss()
                Toast.makeText(activity, "加载失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 称号商店（弹窗版） */
    private fun showTitleShop(activity: AppCompatActivity) {
        val dlg = showLoadingDialog(activity, "正在加载称号商店…")
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/titles/catalog") } }
                val data = root.optJSONObject("data") ?: root
                val arr = data.optJSONArray("presets") ?: toArray(root)
                val custom = data.optJSONObject("custom")
                val pricePerChar = custom?.optInt("price_per_char", 0) ?: 0
                val maxLen = custom?.optInt("max_len", 0) ?: 0
                val coins = data.optInt("coins", -1)
                val rows = mutableListOf<Triple<String, String, (() -> Unit)?>>()
                // 自定义称号入口（之前这个弹窗版里根本没有）
                rows.add(Triple(
                    "自定义称号",
                    (if (pricePerChar > 0) "每个可见字符 " + pricePerChar + " 喵喵币" else "输入任意称号") +
                        (if (maxLen > 0) "，最长 " + maxLen + " 字" else "") +
                        (if (coins >= 0) " · 当前 " + coins + " 喵喵币" else ""),
                    { askCustomTitle(activity, pricePerChar, maxLen) }
                ))
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = titleRaw(o)
                        val price = o.optInt("price", 0)
                        // 原文（带色码）交给 RichText 渲染
                        rows.add(Triple(name, "喵喵币 " + price, { confirmBuyTitle(activity, name, 0, false, price) }))
                    }
                }
                dlg.dismiss()
                listDialog(activity, "称号商店（点击购买）", rows)
            } catch (e: Exception) {
                dlg.dismiss()
                Toast.makeText(activity, "加载失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 账户设置（弹窗版，保留兼容） */
    fun showAccountSettings(activity: AppCompatActivity) {
        listDialog(
            activity, "更改账户信息",
            listOf(
                Triple("修改资料", "修改昵称和个人简介", { editProfile(activity) }),
                Triple("修改用户名", "修改你的账号昵称", { changeUsername(activity) }),
                Triple("修改密码", "修改登录密码", { changePassword(activity) }),
                Triple("忘记原密码", "通过邮箱验证码重置密码", { showPasswordReset(activity) }),
                Triple("解绑 QQ", "解除 QQ 账号绑定", { unbindQq(activity) }),
                Triple("聊天密钥备份", "加密备份密钥，可用于换机/重装后恢复", { showKeyBackup(activity) }),
                Triple("查看我的恢复码", "忘了恢复码？输入登录密码即可回看", { showRevealCode(activity) }),
                Triple("用恢复码恢复密钥", "密钥丢失、重装后用它找回聊天记录", { showRestoreByCode(activity) })
            )
        )
    }

    /**
     * 手动触发密钥备份。
     *
     * 为什么需要手动入口：自动备份只挂在"密码登录成功"那一刻，
     * 已登录的用户如果不退出重登就永远触发不到；QQ 登录更是没有密码。
     * 所以这里提供一个独立入口，用户自己输入一次密码即可。
     */
    fun showKeyBackup(activity: AppCompatActivity) {
        AppDialogs.input(
            activity,
            title = "聊天密钥备份",
            message = "会把你的聊天私钥用这个密码加密后存到服务器。\n" +
                    "服务器只拿到密文，解不开。\n\n" +
                    "备份后会生成一串恢复码，请务必抄下来。",
            hint = "请输入当前登录密码",
            positive = "备份"
        ) { pwd ->
            if (pwd.isEmpty()) {
                Toast.makeText(activity, "密码不能为空", Toast.LENGTH_SHORT).show()
                return@input
            }
            activity.lifecycleScope.launch {
                val oldCode = ChatKeyBackupService.savedCode(activity)
                val code = withContext(Dispatchers.IO) {
                    ChatKeyBackupService.backup(activity, pwd)
                }
                if (code == null) {
                    Toast.makeText(activity, "备份失败：密码不对或网络异常", Toast.LENGTH_LONG).show()
                } else if (oldCode != null) {
                    Toast.makeText(activity, "备份已更新（恢复码不变）", Toast.LENGTH_SHORT).show()
                } else {
                    showRecoveryCode(activity, code)
                }
            }
        }
    }

    /** 查看恢复码：输入登录密码，解密服务端保存的密码加密副本后显示 */
    fun showRevealCode(activity: AppCompatActivity) {
        AppDialogs.input(
            activity,
            title = "查看我的恢复码",
            message = "输入当前登录密码，验证通过后会显示你的恢复码。",
            hint = "请输入当前登录密码",
            positive = "查看"
        ) { pwd ->
            if (pwd.isEmpty()) {
                Toast.makeText(activity, "密码不能为空", Toast.LENGTH_SHORT).show()
                return@input
            }
            activity.lifecycleScope.launch {
                val code = withContext(Dispatchers.IO) {
                    ChatKeyBackupService.revealCode(activity, pwd)
                }
                if (code == null) {
                    Toast.makeText(activity, "密码错误，或此账号未保存可回看的恢复码备份", Toast.LENGTH_LONG).show()
                } else {
                    showRecoveryCode(activity, code)
                }
            }
        }
    }
    /** 用恢复码恢复密钥 */
    private fun showRestoreByCode(activity: AppCompatActivity) {
        AppDialogs.input(
            activity,
            title = "用恢复码恢复密钥",
            message = "输入备份时拿到的恢复码。\n\n" +
                    "恢复成功后，之前的聊天记录就能正常解密了。",
            hint = "XXXX-XXXX-XXXX-XXXX-XXXX",
            positive = "恢复"
        ) { code ->
            if (code.isBlank()) {
                Toast.makeText(activity, "请输入恢复码", Toast.LENGTH_SHORT).show()
                return@input
            }
            activity.lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    ChatKeyBackupService.restoreWithCode(activity, code)
                }
                if (ok) {
                    Toast.makeText(activity, "密钥已恢复，重新打开私聊即可", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(activity, "恢复失败：恢复码不对或没有备份", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 展示恢复码（手动备份首次生成时调用） */
    private fun showRecoveryCode(activity: AppCompatActivity, code: String) {
        val formatted = ChatKeyBackup.formatCode(code)
        AppDialogs.tip(
            activity,
            title = "请保存恢复码",
            message = "备份完成。请把这串恢复码抄下来，离线保存：\n\n" +
                    formatted + "\n\n" +
                    "忘记登录密码、或重装应用时，凭它就能恢复密钥。\n" +
                    "服务器只有密文，没有这串码谁也恢复不了。",
            button = "我已抄好"
        )
        // 复制动作不占弹窗按钮位：提示框出现的同时直接把码放进剪贴板，
        // 用户想存就长按粘贴，不需要额外点击。
        val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("恢复码", formatted))
        Toast.makeText(activity, "恢复码已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    // ==================== 动作实现 ====================

    private fun claimTask(activity: AppCompatActivity, id: Int, name: String) {
        activity.lifecycleScope.launch {
            try {
                val r = LoadingOverlay.quiet { api.request("POST", "/tasks/$id/claim") }
                Toast.makeText(activity, "已领取：$name（" + friendly(r, "成功") + "）", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(activity, "领取失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun wearTitle(activity: AppCompatActivity, rawTitle: String) {
        activity.lifecycleScope.launch {
            try {
                val body = JSONObject().put("title", rawTitle)
                val r = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.request("POST", "/titles/wear", body) } }
                val granted = r.optBoolean("granted", true)
                val shown = stripTitleColors(rawTitle)
                if (granted) {
                    Toast.makeText(activity, "已佩戴：" + shown, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(activity, "已佩戴：" + shown + "（游戏内同步稍后补发）", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(activity, "佩戴失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun buyTitle(activity: AppCompatActivity, rawTitle: String) {
        activity.lifecycleScope.launch {
            try {
                val body = JSONObject().put("title", rawTitle)
                val r = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.request("POST", "/titles/buy", body) } }
                val shown = stripTitleColors(rawTitle)
                val coins = firstNonBlank(r, "new_coins", "coins")
                val granted = r.optBoolean("granted_in_game", true)
                val extra = if (granted) "" else "（游戏内发放暂未送达，请联系管理员补发）"
                val msg = if (coins != null) "称号购买成功：" + shown + "，剩余喵喵币 " + coins + extra
                          else "称号购买成功：" + shown + extra
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(activity, "购买失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 解绑 QQ（POST /user/unbind-qq） */
    private fun unbindQq(activity: AppCompatActivity) {
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("解绑 QQ")
            .setMessage("确定解除 QQ 账号绑定吗？")
            .setPositiveButton("解绑") { _, _ ->
                activity.lifecycleScope.launch {
                    try {
                        val r = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.request("POST", "/user/unbind-qq") } }
                        Toast.makeText(activity, "解绑：" + friendly(r, "成功"), Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(activity, "解绑失败：" + e.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 修改个人资料（PUT /user/profile：昵称 + 个人简介） */
    fun editProfile(activity: AppCompatActivity) {
        activity.lifecycleScope.launch {
            var curNick = ""
            var curBio = ""
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/user/profile") } }
                val data = root.optJSONObject("data") ?: root
                curNick = firstNonBlank(data, "nickname", "nick_name") ?: ""
                curBio = firstNonBlank(data, "bio", "signature", "sign") ?: ""
            } catch (_: Exception) { }
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0)
            }
            val etNick = EditText(activity).apply {
                hint = "昵称"
                setText(curNick)
                setTextColor(0xFFEDEDED.toInt())
                setHintTextColor(0xFF6B6B6B.toInt())
            }
            val etBio = EditText(activity).apply {
                hint = "个人简介"
                setText(curBio)
                minLines = 3
                gravity = android.view.Gravity.TOP
                setTextColor(0xFFEDEDED.toInt())
                setHintTextColor(0xFF6B6B6B.toInt())
            }
            col.addView(etNick)
            col.addView(etBio)
            MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
                .setTitle("修改资料")
                .setView(col)
                .setPositiveButton("保存") { _, _ ->
                    val nick = etNick.text.toString().trim()
                    val bio = etBio.text.toString().trim()
                    if (nick.isEmpty()) {
                        Toast.makeText(activity, "昵称不能为空", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    activity.lifecycleScope.launch {
                        try {
                            val body = JSONObject().put("nickname", nick).put("bio", bio)
                            val r = withContext(Dispatchers.IO) {
                                LoadingOverlay.quiet { api.request("PUT", "/user/profile", body) }
                            }
                            Toast.makeText(activity, "资料已保存：" + friendly(r, "成功"), Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            Toast.makeText(activity, "保存失败：" + e.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun changeUsername(activity: AppCompatActivity) {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val et = EditText(activity).apply { hint = "新的用户名" }
        val etPw = EditText(activity).apply { hint = "登录密码（验证身份）" }
        col.addView(et)
        col.addView(etPw)
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("修改用户名")
            .setView(col)
            .setPositiveButton("提交") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val body = JSONObject().put("new_username", name)
                val pw = etPw.text.toString().trim()
                if (pw.isNotEmpty()) body.put("password", pw)
                postJson(activity, "/user/change-username", body, "用户名")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun changePassword(activity: AppCompatActivity) {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val etOld = EditText(activity).apply { hint = "当前密码" }
        val etNew = EditText(activity).apply { hint = "新密码" }
        col.addView(etOld)
        col.addView(etNew)
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("修改密码")
            .setView(col)
            .setPositiveButton("提交") { _, _ ->
                val oldPwd = etOld.text.toString().trim()
                val pwd = etNew.text.toString().trim()
                if (pwd.isEmpty()) return@setPositiveButton
                activity.lifecycleScope.launch {
                    try {
                        val body = JSONObject().put("old_password", oldPwd).put("new_password", pwd)
                        withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.request("PUT", "/user/password", body) } }
                        Toast.makeText(activity, "密码修改成功", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(activity, "修改失败：" + (e.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 商城购买 /shop/buy */
    fun buyShopItem(activity: AppCompatActivity, itemId: Int, itemName: String) {
        postJson(
            activity, "/shop/buy",
            JSONObject().put("item_id", itemId),
            "购买 $itemName"
        )
    }

    /** 兑换游戏币 /redeem/game-coins */
    fun redeemGameCoins(activity: AppCompatActivity, amount: Int) {
        postJson(activity, "/redeem/game-coins", JSONObject().put("coins", amount), "兑换游戏币")
    }

    /** 发布帖子：POST /forum/post {title, content, category_id...} */
    fun showNewPost(activity: AppCompatActivity, onDone: () -> Unit = {}) {
        var selectedCategoryId = -1
        var selectedCategoryName = ""

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0)
        }

        // 版块选择（点击弹出列表）
        val tvCategory = TextView(activity).apply {
            text = "版块：加载中…"
            textSize = 14f
            setTextColor(0xFFEDEDED.toInt())
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(activity, 10).toFloat()
                setColor(0xFF2A2A2A.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 10) }
        }
        val etTitle = EditText(activity).apply {
            hint = "标题"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
        }
        val etContent = EditText(activity).apply {
            hint = "正文（支持 Markdown 图片语法）"
            setTextColor(0xFFEDEDED.toInt())
            setHintTextColor(0xFF6B6B6B.toInt())
            minLines = 4
            gravity = android.view.Gravity.TOP
        }
        col.addView(tvCategory)
        col.addView(etTitle)
        col.addView(etContent)

        // 标记提示 + 插入颜色按钮
        val hintRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 8), 0, 0)
        }
        hintRow.addView(textView(activity, "支持 &#RRGGBB 颜色 / **加粗** / ~~删除线~~", 11f, 0xFF6B6B6B.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hintRow.addView(MaterialButton(activity).apply {
            text = "插入颜色"
            textSize = 12f
            minWidth = 0
            setTextColor(0xFF10131A.toInt())
            setBackgroundColor(0xFFA0C4FF.toInt())
            setPadding(dp(activity, 14), 0, dp(activity, 14), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 34)
            )
            setOnClickListener {
                val names = arrayOf("红 FF0000", "橙 FF8800", "黄 FFD700", "绿 00CC66", "蓝 3399FF", "紫 AA66FF", "白 FFFFFF")
                val hexes = arrayOf("FF0000", "FF8800", "FFD700", "00CC66", "3399FF", "AA66FF", "FFFFFF")
                MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
                    .setTitle("插入颜色")
                    .setItems(names) { _, w ->
                        val mark = "&#" + hexes[w]
                        val start = etContent.selectionStart
                        if (start >= 0) etContent.text.insert(start, mark) else etContent.append(mark)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        })
        col.addView(hintRow)

        // 拉取版块列表
        activity.lifecycleScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { LoadingOverlay.quiet { api.get("/forum/categories") } }
                val arr = toArray(root)
                val names = mutableListOf<String>()
                val ids = mutableListOf<Int>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optInt("id", -1)
                        if (id <= 0) continue
                        ids.add(id)
                        names.add(itemTitle(o))
                    }
                }
                if (ids.isEmpty()) {
                    tvCategory.text = "版块：无可用版块"
                    return@launch
                }
                selectedCategoryId = ids[0]
                selectedCategoryName = names[0]
                tvCategory.text = "版块：${names[0]}"
                tvCategory.setOnClickListener {
                    MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
                        .setTitle("选择版块")
                        .setItems(names.toTypedArray()) { _, w ->
                            selectedCategoryId = ids[w]
                            selectedCategoryName = names[w]
                            tvCategory.text = "版块：${names[w]}"
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            } catch (e: Exception) {
                tvCategory.text = "版块：加载失败（" + e.message + "）"
            }
        }

        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("发布帖子")
            .setView(col)
            .setPositiveButton("发布") { _, _ ->
                val title = etTitle.text.toString().trim()
                val content = etContent.text.toString().trim()
                if (selectedCategoryId <= 0) {
                    Toast.makeText(activity, "请先选择版块", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (title.isEmpty() || content.isEmpty()) {
                    Toast.makeText(activity, "标题和正文都不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                // 服务端要求 版块+标题+内容；字段名做多别名兼容
                val body = JSONObject()
                    .put("title", title)
                    .put("content", content)
                    .put("category_id", selectedCategoryId)
                    .put("category", selectedCategoryId)
                    .put("board_id", selectedCategoryId)
                    .put("board", selectedCategoryId)
                    .put("section_id", selectedCategoryId)
                activity.lifecycleScope.launch {
                    try {
                        LoadingOverlay.quiet { api.request("POST", "/forum/post", body) }
                        Toast.makeText(activity, "发布成功", Toast.LENGTH_SHORT).show()
                        onDone()
                    } catch (e: Exception) {
                        Toast.makeText(activity, "发布失败：" + e.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 帖子打赏 /forum/post/{id}/tip */
    fun tipPost(activity: AppCompatActivity, postId: Int) {
        val et = EditText(activity).apply {
            hint = "打赏金额（喵币）"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("打赏帖子")
            .setView(et)
            .setPositiveButton("打赏") { _, _ ->
                val amount = et.text.toString().trim().toIntOrNull() ?: return@setPositiveButton
                postJson(
                    activity, "/forum/post/$postId/tip",
                    JSONObject().put("amount", amount), "打赏 $amount 喵币"
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 通知标记已读 /notifications/read */
    fun markNotificationsRead(activity: AppCompatActivity, id: Int? = null) {
        val body = JSONObject()
        if (id != null) body.put("notification_id", id) else body.put("all", true)
        postJson(activity, "/notifications/read", body, "通知已读")
    }

    /** 更换头像：本地选择 / 使用默认 */
    fun pickAvatar(activity: AppCompatActivity) {
        val items = arrayOf("从本地文件选择", "使用默认头像（无头像）")
        MaterialAlertDialogBuilder(activity, R.style.DialogAnimation)
            .setTitle("更换头像")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> (activity as? MainActivity)?.startAvatarPick()
                    1 -> postJson(activity, "/user/avatar", JSONObject().put("avatar", ""), "使用默认头像")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 把服务端响应解析成可读文案（取 message，并附带余额等附加信息） */
    private fun friendly(resp: JSONObject, fallback: String): String {
        val data = resp.optJSONObject("data")
        val msg = resp.optString("message", "").ifBlank {
            data?.optString("message", "") ?: ""
        }.ifBlank { fallback }
        // 附带余额（服务端可能返回 new_coins / coins / balance）
        val coins = when {
            resp.has("new_coins") -> resp.optInt("new_coins", -1)
            data?.has("new_coins") == true -> data.optInt("new_coins", -1)
            data?.has("coins") == true -> data.optInt("coins", -1)
            else -> -1
        }
        return if (coins >= 0) "$msg（余额 $coins 喵币）" else msg
    }

    /** 通用 POST JSON */
    fun postJson(activity: AppCompatActivity, path: String, body: JSONObject, label: String) {
        activity.lifecycleScope.launch {
            try {
                val r = LoadingOverlay.quiet { api.request("POST", path, body) }
                Toast.makeText(activity, "$label：" + friendly(r, "成功"), Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(activity, "${label}失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }
}