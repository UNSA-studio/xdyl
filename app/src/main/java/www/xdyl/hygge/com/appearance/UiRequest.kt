package www.xdyl.hygge.com.appearance

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View

/** 每次创建独立 Drawable；不要共享已绑定其他 View 的实例。可返回 Animatable。 */
fun interface UiDrawable {
    fun create(context: Context): Drawable
    companion object {
        fun resource(id: Int) = UiDrawable { androidx.appcompat.content.res.AppCompatResources.getDrawable(it, id)!! }
        fun color(color: Int) = UiDrawable { android.graphics.drawable.ColorDrawable(color) }
    }
}

data class UiInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** 匹配条件取交集。id 为资源名，key 为 bind() 指定的稳定标识；不支持任意代码/远程脚本。 */
data class UiTarget(
    val id: String? = null,
    val key: String? = null,
    val screen: String? = null,
    val type: Class<out View>? = null
) {
    internal fun matches(view: View, screenName: String, resourceName: String?, elementKey: String?): Boolean =
        (id == null || id == resourceName) && (key == null || key == elementKey) &&
            (screen == null || screen == screenName) && (type == null || type.isInstance(view))
}

/**
 * 可替换的视觉属性。null 表示本层不覆盖；ColorStateList 保留按下/禁用等状态。
 * 不提供 enabled、visibility、点击监听器、输入框内容、权限和调试开关。
 * 尺寸与间距为 dp，字体为 sp；width/height 同时支持 -1/-2。
 */
data class UiStyle(
    val background: UiDrawable? = null,
    val foreground: UiDrawable? = null,
    val icon: UiDrawable? = null,
    val tint: ColorStateList? = null,
    val backgroundTint: ColorStateList? = null,
    val textColor: ColorStateList? = null,
    val hintColor: ColorStateList? = null,
    val textSizeSp: Float? = null,
    val typeface: Typeface? = null,
    val label: String? = null,
    val paddingDp: UiInsets? = null,
    val marginsDp: UiInsets? = null,
    val widthDp: Int? = null,
    val heightDp: Int? = null,
    val cornerDp: Float? = null,
    val strokeDp: Float? = null,
    val strokeColor: Int? = null,
    val elevationDp: Float? = null,
    val alpha: Float? = null,
    val rotation: Float? = null,
    val scaleX: Float? = null,
    val scaleY: Float? = null,
    val translationXDp: Float? = null,
    val translationYDp: Float? = null,
    val colors: Map<String, Int> = emptyMap(),
    val dimensions: Map<String, Float> = emptyMap()
) {
    init {
        require(alpha == null || alpha.isFinite() && alpha in 0f..1f)
        require(textSizeSp == null || textSizeSp.isFinite() && textSizeSp > 0f)
        listOf(cornerDp, strokeDp, elevationDp, scaleX, scaleY).forEach { require(it == null || it.isFinite() && it >= 0f) }
        listOf(rotation, translationXDp, translationYDp).forEach { require(it == null || it.isFinite()) }
        listOf(widthDp, heightDp).forEach { require(it == null || it >= -2) }
        require(dimensions.values.all { it.isFinite() && it >= 0f })
    }

    internal fun over(b: UiStyle) = UiStyle(
        background ?: b.background, foreground ?: b.foreground, icon ?: b.icon,
        tint ?: b.tint, backgroundTint ?: b.backgroundTint, textColor ?: b.textColor,
        hintColor ?: b.hintColor, textSizeSp ?: b.textSizeSp, typeface ?: b.typeface, label ?: b.label,
        paddingDp ?: b.paddingDp, marginsDp ?: b.marginsDp, widthDp ?: b.widthDp, heightDp ?: b.heightDp,
        cornerDp ?: b.cornerDp, strokeDp ?: b.strokeDp, strokeColor ?: b.strokeColor,
        elevationDp ?: b.elevationDp, alpha ?: b.alpha, rotation ?: b.rotation, scaleX ?: b.scaleX, scaleY ?: b.scaleY,
        translationXDp ?: b.translationXDp, translationYDp ?: b.translationYDp,
        b.colors + colors, b.dimensions + dimensions
    )
}

data class UiRule(val target: UiTarget, val style: UiStyle)

/** 同 owner 再次 submit 是整体替换，不会叠加旧规则。高 priority / 后提交者覆盖冲突属性。 */
data class UiRequest(
    val owner: String,
    val priority: Int = 0,
    val palette: Map<Int, Int> = emptyMap(),
    val rules: List<UiRule> = emptyList(),
    val statusBarColor: Int? = null,
    val navigationBarColor: Int? = null
)

/** 自绘/第三方控件的受控扩展接口，所有改动必须通过 properties 以支持撤回。 */
fun interface UiAdapter {
    fun apply(view: View, style: UiStyle, properties: UiProperties)
}
