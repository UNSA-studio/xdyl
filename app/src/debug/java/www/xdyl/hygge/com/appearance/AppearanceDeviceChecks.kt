package www.xdyl.hygge.com.appearance

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.widget.TextView

/** 无额外依赖的真机回归。只操作 debug 隔离测试页，不读写用户配置。 */
open class AppearanceDeviceChecks : Instrumentation() {
    private var passed = 0
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    private fun mutate(action: () -> Unit) { runOnMainSync(action); waitForIdleSync(); Thread.sleep(120); waitForIdleSync() }
    private fun verify(name: String, assertion: () -> Boolean) {
        var ok = false
        runOnMainSync { ok = assertion() }
        check(ok) { name }; passed++
    }
    override fun onStart() {
        var activity: AppearanceProbeActivity? = null
        var failure: Throwable? = null
        try {
            val a = startActivitySync(Intent(targetContext, AppearanceProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppearanceProbeActivity
            activity = a
            waitForIdleSync()
            verify("默认外观未改变") { a.label.currentTextColor == Color.WHITE && a.label.text.toString() == "原标签" }
            mutate { UiAppearance.submit(UiRequest("probe.low", palette = mapOf(Color.WHITE to Color.CYAN), rules = listOf(
                UiRule(UiTarget(key = "probe.icon"), UiStyle(icon = UiDrawable.color(Color.RED))),
                UiRule(UiTarget(key = "probe.title"), UiStyle(alpha = 0.6f))
            ))) }
            verify("全局调色") { a.label.currentTextColor == Color.CYAN }
            verify("精确图标替换") { (a.icon.drawable as? ColorDrawable)?.color == Color.RED }
            mutate { UiAppearance.submit(UiRequest("probe.high", priority = 10, rules = listOf(UiRule(UiTarget(key = "probe.title"), UiStyle(textColor = ColorStateList.valueOf(Color.GREEN), alpha = 0.4f))))) }
            verify("高优先级覆盖") { a.label.currentTextColor == Color.GREEN && a.label.alpha == 0.4f }
            mutate { UiAppearance.remove("probe.high") }
            verify("撤回一层后恢复下层") { a.label.currentTextColor == Color.CYAN && a.label.alpha == 0.6f }
            mutate { a.icon.setImageDrawable(ColorDrawable(Color.YELLOW)) }
            verify("业务动态换图后仍保持替换") { (a.icon.drawable as? ColorDrawable)?.color == Color.RED }
            mutate { UiAppearance.remove("probe.low") }
            verify("撤回后保留业务最新图标") { (a.icon.drawable as? ColorDrawable)?.color == Color.YELLOW }
            verify("恢复原色和透明度") { a.label.currentTextColor == Color.WHITE && a.label.alpha == 1f }
            lateinit var dynamic: TextView
            mutate {
                UiAppearance.submit(UiRequest("probe.dynamic", rules = listOf(UiRule(UiTarget(type = TextView::class.java), UiStyle(textColor = ColorStateList.valueOf(Color.MAGENTA))))))
                dynamic = TextView(a).apply { text = "动态节点" }
                a.root.addView(dynamic)
            }
            verify("动态创建的节点自动接入") { dynamic.currentTextColor == Color.MAGENTA }
            verify("输入内容没有被替换") { a.input.text.toString() == "保留输入" }
            mutate { a.button.performClick() }
            verify("原点击行为保留") { a.clicks == 1 }
            mutate { UiAppearance.remove("probe.dynamic") }
            var dialog: androidx.appcompat.app.AlertDialog? = null
            var message: TextView? = null
            mutate {
                UiAppearance.submit(UiRequest("probe.dialog", rules = listOf(UiRule(UiTarget(id = "message"), UiStyle(textColor = ColorStateList.valueOf(Color.RED))))))
                dialog = UiDialogBuilder(a).setMessage("弹窗测试").create().also { it.show() }
                message = dialog?.findViewById(android.R.id.message)
            }
            verify("弹窗内容自动接入") { message?.currentTextColor == Color.RED }
            mutate { dialog?.dismiss(); UiAppearance.remove("probe.dialog") }
            mutate {
                UiAppearance.registerAdapter("probe.adapter", TextView::class.java, UiAdapter { v, style, p ->
                    style.dimensions["probe.rotation"]?.let { p.set("probe.rotation", it, { v.rotation }, { v.rotation = it }) }
                })
                UiAppearance.submit(UiRequest("probe.adapter", rules = listOf(UiRule(UiTarget(key = "probe.title"), UiStyle(dimensions = mapOf("probe.rotation" to 12f))))))
            }
            verify("自定义适配器接入") { a.label.rotation == 12f }
            mutate { UiAppearance.unregisterAdapter("probe.adapter") }
            verify("注销适配器自动恢复") { a.label.rotation == 0f }
            mutate { UiAppearance.remove("probe.adapter") }
            val inventory = mutableListOf<UiAppearance.Element>()
            runOnMainSync { inventory += UiAppearance.inspect(a.root) }
            verify("可枚举元素稳定标识") { inventory.any { it.key == "probe.title" } }
            mutate { a.label.visibility = View.GONE; UiAppearance.submit(UiRequest("probe.hidden", rules = listOf(UiRule(UiTarget(key = "probe.title"), UiStyle(alpha = 0.9f))))) }
            verify("不改变业务可见状态") { a.label.visibility == View.GONE }
            mutate { UiAppearance.reset() }
        } catch (error: Throwable) {
            failure = error
        } finally {
            runOnMainSync { UiAppearance.reset(); activity?.finish() }
        }
        val error = failure
        val result = Bundle().apply {
            putInt("passed", passed)
            putString("stream", if (error == null) "PASS: $passed appearance device checks" else "FAIL after $passed: ${error.javaClass.simpleName}: ${error.message}")
        }
        finish(if (error == null) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }
}
