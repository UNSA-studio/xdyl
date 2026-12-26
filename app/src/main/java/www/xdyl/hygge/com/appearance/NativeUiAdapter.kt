package www.xdyl.hygge.com.appearance

import android.content.res.ColorStateList
import android.graphics.drawable.*
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlin.math.roundToInt

/** 保留原 View 和监听器，仅接管请求声明的视觉属性。 */
internal object NativeUiAdapter {
    private val colorLists = java.util.IdentityHashMap<ColorStateList, ColorStateList>()
    fun clearCache() = colorLists.clear()
    private fun mapColor(color: Int): Int = UiAppearance.palette[color] ?: color

    // 保留 enabled/pressed/focused/checked/selected/activated 标准状态组合。
    // 自定义 drawable state 的控件应传入显式 ColorStateList，或注册专门适配器。
    private fun mapColors(source: ColorStateList): ColorStateList {
        if (UiAppearance.palette.isEmpty()) return source
        return colorLists.getOrPut(source) {
            if (!source.isStateful) ColorStateList.valueOf(mapColor(source.defaultColor)) else {
                val attrs = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed, android.R.attr.state_focused,
                    android.R.attr.state_checked, android.R.attr.state_selected, android.R.attr.state_activated)
                val states = Array(65) { mask -> if (mask == 64) intArrayOf() else IntArray(6) { bit -> if (mask and (1 shl bit) != 0) attrs[bit] else -attrs[bit] } }
                val colors = IntArray(65) { mapColor(if (it == 64) source.defaultColor else source.getColorForState(states[it].filter { s -> s > 0 }.toIntArray(), source.defaultColor)) }
                ColorStateList(states, colors)
            }
        }.also { if (colorLists.size > 256) colorLists.clear() }
    }

    private fun recolor(drawable: Drawable?): Boolean {
        var changed = false
        when (drawable) {
            is ColorDrawable -> { val c = mapColor(drawable.color); if (c != drawable.color) { drawable.color = c; changed = true } }
            is GradientDrawable -> {
                drawable.color?.let { old -> val new = mapColors(old); if (new != old) { drawable.setColor(new); changed = true } }
                drawable.colors?.let { old -> val new = old.map(::mapColor).toIntArray(); if (!old.contentEquals(new)) { drawable.colors = new; changed = true } }
            }
            is LayerDrawable -> {
                for (i in 0 until drawable.numberOfLayers) changed = recolor(drawable.getDrawable(i)) || changed
            }
            is InsetDrawable -> { changed = recolor(drawable.drawable) }
            is StateListDrawable -> if (Build.VERSION.SDK_INT >= 29) for (i in 0 until drawable.stateCount) changed = recolor(drawable.getStateDrawable(i)) || changed
        }
        return changed
    }

    fun apply(v: View, s: UiStyle, p: UiProperties) {
        val density = v.resources.displayMetrics.density
        fun px(dp: Float) = dp * density
        fun dp(value: Int) = (value * density).roundToInt()
        fun list(name: String, explicit: ColorStateList?, read: () -> ColorStateList?, write: (ColorStateList?) -> Unit) {
            if (explicit != null) p.set(name, explicit as ColorStateList?, read, write)
            else if (UiAppearance.palette.isNotEmpty()) {
                val base = p.baseline(name, read, write)
                if (base != null) p.set(name, mapColors(base) as ColorStateList?, read, write)
            }
        }
        if (s.background != null) p.drawable("background", s.background, { v.background }, { v.background = it })
        else if (v !is MaterialCardView && v !is MaterialButton && (UiAppearance.palette.isNotEmpty() || s.cornerDp != null || s.strokeDp != null || s.strokeColor != null)) {
            val original = p.baseline("background", { v.background }, { v.background = it })
            if (original != null) {
                val key = listOf(original, UiAppearance.palette, s.cornerDp, s.strokeDp, s.strokeColor)
                val mapped = p.remember("background.copy", key) {
                    original.constantState?.newDrawable(v.resources)?.mutate()?.let { copy ->
                        var changed = recolor(copy)
                        if (copy is GradientDrawable) {
                            s.cornerDp?.let { copy.cornerRadius = px(it); changed = true }
                            if (s.strokeDp != null && s.strokeColor != null) { copy.setStroke(px(s.strokeDp).roundToInt(), s.strokeColor); changed = true }
                        }
                        if (changed) copy else null
                    }
                }
                if (mapped != null) p.set("background", mapped as Drawable?, { v.background }, { v.background = it })
            }
        }
        s.foreground?.let { p.drawable("foreground", it, { v.foreground }, { v.foreground = it }) }
        list("backgroundTint", s.backgroundTint, { v.backgroundTintList }, { v.backgroundTintList = it })
        s.alpha?.let { p.set("alpha", it, { v.alpha }, { v.alpha = it }) }
        s.elevationDp?.let { p.set("elevation", px(it), { v.elevation }, { v.elevation = it }) }
        s.rotation?.let { p.set("rotation", it, { v.rotation }, { v.rotation = it }) }
        s.scaleX?.let { p.set("scaleX", it, { v.scaleX }, { v.scaleX = it }) }
        s.scaleY?.let { p.set("scaleY", it, { v.scaleY }, { v.scaleY = it }) }
        s.translationXDp?.let { p.set("translationX", px(it), { v.translationX }, { v.translationX = it }) }
        s.translationYDp?.let { p.set("translationY", px(it), { v.translationY }, { v.translationY = it }) }
        s.paddingDp?.let { inset ->
            p.set("padding", UiInsets(dp(inset.left), dp(inset.top), dp(inset.right), dp(inset.bottom)),
                { UiInsets(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom) }, { v.setPadding(it.left, it.top, it.right, it.bottom) })
        }
        fun size(n: String, value: Int?, width: Boolean) {
            if (value != null && v.layoutParams != null) {
                p.set(n, if (value < 0) value else dp(value), { if (width) v.layoutParams.width else v.layoutParams.height }, { x ->
                    v.layoutParams = v.layoutParams.apply { if (width) this.width = x else this.height = x }
                })
            }
        }
        size("width", s.widthDp, true); size("height", s.heightDp, false)
        s.marginsDp?.let { inset ->
            if (v.layoutParams is ViewGroup.MarginLayoutParams) {
                p.set("margins", UiInsets(dp(inset.left), dp(inset.top), dp(inset.right), dp(inset.bottom)), {
                    (v.layoutParams as ViewGroup.MarginLayoutParams).let { UiInsets(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin) }
                }, { x -> v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply { setMargins(x.left, x.top, x.right, x.bottom) } })
            }
        }
        if (v is TextView) {
            list("textColor", s.textColor, { v.textColors }, { if (it != null) v.setTextColor(it) })
            list("hintColor", s.hintColor, { v.hintTextColors }, { v.setHintTextColor(it) })
            s.textSizeSp?.let { p.set("textSize", it * v.resources.displayMetrics.scaledDensity, { v.textSize }, { v.setTextSize(TypedValue.COMPLEX_UNIT_PX, it) }) }
            s.typeface?.let { p.set("typeface", it, { v.typeface }, { v.typeface = it }) }
            // 输入内容从不进入外观层；仅支持精确定位的静态标签替换。
            if (v !is EditText) s.label?.let { p.set("label", it as CharSequence, { v.text }, { v.text = it }) }
            if (s.icon != null && v !is MaterialButton) {
                p.drawable("compoundIcon", s.icon, { v.compoundDrawablesRelative[0] }, { icon ->
                    val others = v.compoundDrawablesRelative
                    v.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, others[1], others[2], others[3])
                })
            }
            list("compoundTint", s.tint, { v.compoundDrawableTintList }, { v.compoundDrawableTintList = it })
        }
        if (v is ImageView) {
            s.icon?.let { p.drawable("icon", it, { v.drawable }, { v.setImageDrawable(it) }) }
            list("imageTint", s.tint, { v.imageTintList }, { v.imageTintList = it })
        }
        if (v is MaterialButton) {
            list("buttonRipple", null, { v.rippleColor }, { v.rippleColor = it })
            s.icon?.let { p.drawable("buttonIcon", it, { v.icon }, { v.icon = it }) }
            list("buttonIconTint", s.tint, { v.iconTint }, { v.iconTint = it })
            s.cornerDp?.let { p.set("buttonCorner", px(it).roundToInt(), { v.cornerRadius }, { v.cornerRadius = it }) }
            s.strokeDp?.let { p.set("buttonStrokeWidth", px(it).roundToInt(), { v.strokeWidth }, { v.strokeWidth = it }) }
            list("buttonStrokeColor", s.strokeColor?.let(ColorStateList::valueOf), { v.strokeColor }, { v.strokeColor = it })
            s.backgroundTint?.let { p.set("buttonBackground", it, { v.backgroundTintList }, { v.backgroundTintList = it }) }
        }
        if (v is MaterialCardView) {
            list("cardRipple", null, { v.rippleColor }, { v.rippleColor = it })
            list("cardBackground", s.backgroundTint, { v.cardBackgroundColor }, { if (it != null) v.setCardBackgroundColor(it) })
            list("cardStrokeColor", s.strokeColor?.let(ColorStateList::valueOf), { v.strokeColorStateList }, { v.setStrokeColor(it) })
            s.cornerDp?.let { p.set("cardCorner", px(it), { v.radius }, { v.radius = it }) }
            s.strokeDp?.let { p.set("cardStrokeWidth", px(it).roundToInt(), { v.strokeWidth }, { v.strokeWidth = it }) }
        }
        if (v is CompoundButton) list("buttonTint", s.tint, { v.buttonTintList }, { v.buttonTintList = it })
        if (v is SwitchCompat) {
            list("switchThumb", s.tint, { v.thumbTintList }, { v.thumbTintList = it })
            list("switchTrack", null, { v.trackTintList }, { v.trackTintList = it })
        }
        if (v is ProgressBar) {
            list("progressTint", s.tint, { v.progressTintList }, { v.progressTintList = it })
            list("indeterminateTint", s.tint, { v.indeterminateTintList }, { v.indeterminateTintList = it })
            list("progressBackground", null, { v.progressBackgroundTintList }, { v.progressBackgroundTintList = it })
        }
        if (v is SeekBar) list("seekThumb", s.tint, { v.thumbTintList }, { v.thumbTintList = it })
        if (v is Toolbar) s.icon?.let { p.drawable("navigationIcon", it, { v.navigationIcon }, { v.navigationIcon = it }) }
    }
}
