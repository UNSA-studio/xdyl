package www.xdyl.hygge.com.appearance

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inspector.WindowInspector
import java.lang.ref.WeakReference
import www.xdyl.hygge.com.R

/**
 * 应用内的统一界面请求入口。仅接受进程内调用，不暴露广播、网络接口或动态代码加载。
 * 无请求时不改动原界面；ViewBinding / 监听器 / 业务内容 / 权限状态保持原样。
 */
object UiAppearance {
    private val main = Handler(Looper.getMainLooper())
    private val cascade = UiCascade<UiRequest>()
    private val roots = mutableListOf<WeakReference<Root>>()
    private val adapters = linkedMapOf<String, Pair<Class<out View>, UiAdapter>>()
    @Volatile internal var palette: Map<Int, Int> = emptyMap()
        private set
    private var requests = emptyList<UiRequest>()
    private var installed = false
    private var generation = 0L
    private var foreground = 0
    private var polling = false
    internal fun isForeground() = foreground > 0

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }

    @JvmStatic fun install(app: Application) = onMain {
        if (!installed) {
            installed = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(a: Activity, state: Bundle?) { attach(a.window, a.javaClass.simpleName) }
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityResumed(a: Activity) {
                    foreground++
                    attach(a.window, a.javaClass.simpleName)
                    liveRoots().forEach { it.resume() }
                    discover()
                    startPolling()
                }
                override fun onActivityPaused(a: Activity) {
                    foreground = (foreground - 1).coerceAtLeast(0)
                    if (foreground == 0) {
                        main.removeCallbacks(poll)
                        polling = false
                        liveRoots().forEach { it.animate(false) }
                    }
                }
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
                override fun onActivityDestroyed(a: Activity) {
                    (a.window.decorView.getTag(R.id.ui_appearance_root) as? Root)?.dispose()
                }
            })
        }
    }

    @JvmStatic fun submit(request: UiRequest) {
        require(request.owner.isNotBlank() && request.owner.length <= 120)
        // 跨线程交付前复制集合，调用方随后修改原集合不能偷偷改变已发布请求。
        require(request.rules.size <= 4096)
        require(request.rules.none { it.style.label != null && it.target.id == null && it.target.key == null }) { 
            "静态标签替换必须精确指定 id 或 key"
        }
        val frozen = request.copy(palette = request.palette.toMap(), rules = request.rules.map {
            it.copy(style = it.style.copy(colors = it.style.colors.toMap(), dimensions = it.style.dimensions.toMap()))
        })
        onMain { cascade.put(frozen.owner, frozen.priority, frozen); changed() }
    }

    @JvmStatic fun remove(owner: String) = onMain { if (cascade.remove(owner)) changed() }
    @JvmStatic fun reset() = onMain { cascade.clear(); changed() }

    /** 业务在原 View 上直接修改了属性后，可显式要求重新求值；不会重建 Activity。 */
    @JvmStatic fun refresh() = onMain { liveRoots().forEach { it.schedule() } }

    /** 无资源 ID 的动态元素使用稳定 key；不占用调用方普通 view.tag。 */
    @JvmStatic fun bind(view: View, key: String) = onMain {
        require(key.isNotBlank())
        view.setTag(R.id.ui_appearance_key, key)
        refresh()
    }

    @JvmStatic fun registerAdapter(name: String, type: Class<out View>, adapter: UiAdapter) = onMain {
        require(name.isNotBlank())
        adapters[name] = type to adapter
        changed()
    }
    @JvmStatic fun unregisterAdapter(name: String) = onMain { if (adapters.remove(name) != null) changed() }

    /** 弹窗 create 后即可挂接，不占用它的 onShow / onDismiss 业务监听器。 */
    @JvmStatic fun attach(dialog: Dialog) = onMain {
        dialog.window?.let { attach(it, screen(dialog.context)) }
    }

    @JvmStatic fun attach(window: Window, screenName: String) = onMain { attachRoot(window.decorView, screenName, window) }
    @JvmStatic fun attachRoot(view: View, screenName: String) = onMain { attachRoot(view, screenName, null) }

    /** 自绘控件在 onDraw 中使用，不改原控件保存的业务属性。 */
    @JvmStatic fun color(view: View, token: String, fallback: Int): Int =
        (view.getTag(R.id.ui_appearance_node) as? Node)?.style?.colors?.get(token) ?: palette[fallback] ?: fallback
    @JvmStatic fun dimension(view: View, token: String, fallbackPx: Float): Float =
        (view.getTag(R.id.ui_appearance_node) as? Node)?.style?.dimensions?.get(token) ?: fallbackPx

    data class Element(val id: String?, val key: String?, val type: String, val screen: String)
    /** 只返回定位元数据，不收集聊天内容、输入框文本等隐私数据。仅主线程调用。 */
    @JvmStatic fun inspect(root: View): List<Element> {
        check(Looper.myLooper() == Looper.getMainLooper())
        val result = mutableListOf<Element>()
        walk(root) { v -> result += Element(resourceName(v), v.getTag(R.id.ui_appearance_key) as? String, v.javaClass.name, screen(v.context)) }
        return result
    }

    private fun changed() {
        generation++
        requests = cascade.ordered()
        palette = buildMap { requests.forEach { putAll(it.palette) } }
        NativeUiAdapter.clearCache()
        discover()
        liveRoots().forEach { it.schedule() }
        startPolling()
    }

    private val poll = object : Runnable {
        override fun run() {
            polling = false
            if (foreground > 0 && requests.isNotEmpty()) { discover(); startPolling() }
        }
    }
    private fun startPolling() {
        if (!polling && foreground > 0 && requests.isNotEmpty()) { polling = true; main.postDelayed(poll, 400L) }
    }
    private fun discover() {
        // Android 10+ 通过公开 API 捕获第三方弹窗和 PopupWindow；低版本走显式挂接入口。
        if (Build.VERSION.SDK_INT >= 29 && requests.isNotEmpty()) {
            WindowInspector.getGlobalWindowViews().forEach { attachRoot(it, screen(it.context), null) }
        }
    }
    private fun liveRoots(): List<Root> {
        roots.removeAll { it.get() == null || it.get()?.disposed == true }
        return roots.mapNotNull { it.get() }
    }
    private fun attachRoot(view: View, screenName: String, window: Window?) {
        val existing = view.getTag(R.id.ui_appearance_root) as? Root
        if (existing != null && !existing.disposed) {
            if (window != null) existing.window = WeakReference(window)
            return
        }
        if (view.getTag(R.id.ui_appearance_key) == null) view.setTag(R.id.ui_appearance_key, "window.root")
        val root = Root(view, screenName, window)
        view.setTag(R.id.ui_appearance_root, root)
        roots += WeakReference(root)
        root.resume()
    }
    private fun resourceName(view: View): String? = if (view.id == View.NO_ID) null else
        runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
    private fun screen(context: Context): String {
        var current = context
        repeat(16) {
            if (current is Activity) return current.javaClass.simpleName
            current = (current as? ContextWrapper)?.baseContext ?: return context.javaClass.simpleName
        }
        return context.javaClass.simpleName
    }
    internal fun walk(root: View, action: (View) -> Unit) {
        val stack = java.util.ArrayDeque<View>()
        stack.add(root)
        while (!stack.isEmpty()) {
            val v = stack.removeLast()
            action(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
        }
    }
    private class Node(val properties: UiProperties, var style: UiStyle = UiStyle(), var generation: Long = -1, var failedGeneration: Long = -1)

    private class Root(val view: View, val screen: String, window: Window?) : View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener {
        var window = window?.let { WeakReference(it) }
        var disposed = false
        private var queued = false
        private var wasActive = false
        private var tree: ViewTreeObserver? = null
        private val windowProperties = UiProperties(view)
        private val pass = Runnable { queued = false; if (!disposed && view.isAttachedToWindow) applyTree() }
        init { view.addOnAttachStateChangeListener(this) }
        fun resume() {
            if (disposed) return
            val current = view.viewTreeObserver
            if (tree !== current && current.isAlive) {
                tree?.takeIf { it.isAlive }?.let { it.removeOnGlobalLayoutListener(this); it.removeOnPreDrawListener(this) }
                tree = current
                current.addOnGlobalLayoutListener(this)
                current.addOnPreDrawListener(this)
            }
            schedule()
            animate(foreground > 0)
        }
        fun schedule() {
            if (!queued && !disposed && (requests.isNotEmpty() || wasActive)) { queued = true; view.postOnAnimation(pass) }
        }
        override fun onGlobalLayout() = schedule()
        override fun onPreDraw(): Boolean {
            if (requests.isNotEmpty() && !queued) {
                var dirty = false
                walk(view) { if (!dirty && (it.getTag(R.id.ui_appearance_node) as? Node)?.properties?.hasExternalChanges() == true) dirty = true }
                if (dirty) schedule()
            }
            return true
        }
        override fun onViewAttachedToWindow(v: View) = resume()
        override fun onViewDetachedFromWindow(v: View) {
            animate(false)
            view.removeCallbacks(pass)
            queued = false
            tree?.takeIf { it.isAlive }?.let { it.removeOnGlobalLayoutListener(this); it.removeOnPreDrawListener(this) }
            tree = null
            // Dialog 可重复 show；保留原值，不强引用已脱离的窗口。
        }
        fun animate(running: Boolean) = walk(view) { (it.getTag(R.id.ui_appearance_node) as? Node)?.properties?.animate(running && it.isShown) }
        fun dispose() {
            view.removeCallbacks(pass)
            tree?.takeIf { it.isAlive }?.let { it.removeOnGlobalLayoutListener(this); it.removeOnPreDrawListener(this) }
            view.removeOnAttachStateChangeListener(this)
            walk(view) { (it.getTag(R.id.ui_appearance_node) as? Node)?.properties?.restore(); it.setTag(R.id.ui_appearance_node, null) }
            windowProperties.restore()
            view.setTag(R.id.ui_appearance_root, null)
            disposed = true
        }
        private fun applyTree() {
            wasActive = requests.isNotEmpty()
            walk(view) { target ->
                val old = target.getTag(R.id.ui_appearance_node) as? Node
                if (requests.isEmpty()) {
                    old?.properties?.restore()
                    if (old != null) { target.setTag(R.id.ui_appearance_node, null); target.invalidate() }
                } else {
                    val id = resourceName(target)
                    val key = target.getTag(R.id.ui_appearance_key) as? String
                    var style = UiStyle()
                    requests.forEach { request -> request.rules.forEach { rule -> if (rule.target.matches(target, screen, id, key)) style = rule.style.over(style) } }
                    val node = old ?: Node(UiProperties(target)).also { target.setTag(R.id.ui_appearance_node, it) }
                    if (node.failedGeneration == generation) return@walk
                    val customChanged = node.generation != generation || node.style.colors != style.colors || node.style.dimensions != style.dimensions
                    node.generation = generation
                    node.style = style
                    node.properties.begin()
                    try {
                        NativeUiAdapter.apply(target, style, node.properties)
                        adapters.values.forEach { (type, adapter) -> if (type.isInstance(target)) adapter.apply(target, style, node.properties) }
                        node.properties.finish()
                        if (customChanged) target.invalidate()
                    } catch (error: Exception) {
                        node.properties.restore()
                        node.failedGeneration = generation
                        // 只记录异常类型，不输出可能含业务内容的异常 message。
                        Log.w("UiAppearance", "界面替换已回退: ${target.javaClass.simpleName} / ${error.javaClass.simpleName}")
                    }
                }
            }
            windowProperties.begin()
            window?.get()?.let { w ->
                requests.mapNotNull { it.statusBarColor }.lastOrNull()?.let { windowProperties.set("statusBar", it, { w.statusBarColor }, { c -> w.statusBarColor = c }) }
                requests.mapNotNull { it.navigationBarColor }.lastOrNull()?.let { windowProperties.set("navigationBar", it, { w.navigationBarColor }, { c -> w.navigationBarColor = c }) }
            }
            windowProperties.finish()
        }
    }
}
