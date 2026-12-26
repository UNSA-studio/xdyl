package www.xdyl.hygge.com.appearance

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View

/** 适配器属性事务：未在下一次 apply 中声明的属性自动恢复。仅在主线程使用。 */
class UiProperties internal constructor(private val view: View) : View.OnAttachStateChangeListener {
    private val values = linkedMapOf<String, UiOwnedValue<*>>()
    private val touched = hashSetOf<String>()
    private val drawables = hashMapOf<String, Pair<UiDrawable, Drawable>>()
    private val memo = hashMapOf<String, Pair<Any?, Any?>>()

    @Suppress("UNCHECKED_CAST")
    internal fun <T> remember(name: String, key: Any?, create: () -> T): T {
        val cached = memo[name]
        if (cached != null && cached.first == key) return cached.second as T
        return create().also { memo[name] = key to it }
    }

    private var listening = false
    internal fun begin() {
        touched.clear()
        if (!listening) { view.addOnAttachStateChangeListener(this); listening = true }
    }
    override fun onViewAttachedToWindow(v: View) = animate(UiAppearance.isForeground())
    override fun onViewDetachedFromWindow(v: View) = animate(false)

    @Suppress("UNCHECKED_CAST")
    fun <T> baseline(name: String, read: () -> T, write: (T) -> Unit): T {
        val property = values.getOrPut(name) { UiOwnedValue(read, write) } as UiOwnedValue<T>
        return property.baseline()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> set(name: String, value: T, read: () -> T, write: (T) -> Unit) {
        val property = values.getOrPut(name) { UiOwnedValue(read, write) } as UiOwnedValue<T>
        touched.add(name)
        drawables[name]?.takeIf { it.second !== value }?.let {
            (it.second as? Animatable)?.stop()
            drawables.remove(name)
        }
        property.apply(value)
    }

    internal fun drawable(name: String, source: UiDrawable, read: () -> Drawable?, write: (Drawable?) -> Unit) {
        val previous = drawables[name]
        val cached = previous?.takeIf { it.first === source } ?: run {
            (previous?.second as? Animatable)?.stop()
            (source to source.create(view.context).mutate()).also { drawables[name] = it }
        }
        set(name, cached.second as Drawable?, read, write)
        animate(UiAppearance.isForeground() && view.isShown && view.windowVisibility == View.VISIBLE)
    }

    internal fun animate(running: Boolean) {
        drawables.values.forEach { (_, drawable) ->
            (drawable as? Animatable)?.let { if (running && !it.isRunning) it.start() else if (!running && it.isRunning) it.stop() }
        }
    }

    internal fun hasExternalChanges(): Boolean = values.values.any { it.hasExternalChange() }

    internal fun finish() {
        values.keys.toList().filterNot(touched::contains).forEach { name ->
            values.remove(name)?.restore()
            (drawables.remove(name)?.second as? Animatable)?.stop()
        }
    }

    internal fun restore() {
        drawables.values.forEach { (it.second as? Animatable)?.stop() }
        values.values.toList().asReversed().forEach { it.restore() }
        values.clear()
        memo.clear()
        if (listening) { view.removeOnAttachStateChangeListener(this); listening = false }
        drawables.clear()
        touched.clear()
    }
}
