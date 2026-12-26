package www.xdyl.hygge.com.appearance

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.widget.*

/** 仅 debug 构建存在的隔离测试页；无导出入口，不访问账号、聊天或设置。 */
class AppearanceProbeActivity : Activity() {
    lateinit var root: LinearLayout
    lateinit var label: TextView
    lateinit var icon: ImageView
    lateinit var button: Button
    lateinit var input: EditText
    var clicks = 0
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        label = TextView(this).apply { text = "原标签"; setTextColor(Color.WHITE) }
        icon = ImageView(this).apply { setImageDrawable(ColorDrawable(Color.BLUE)) }
        button = Button(this).apply { text = "按钮"; setOnClickListener { clicks++ } }
        input = EditText(this).apply { setText("保留输入") }
        root.addView(label); root.addView(icon, LinearLayout.LayoutParams(100, 100))
        root.addView(button); root.addView(input)
        setContentView(root)
        UiAppearance.bind(root, "probe.root")
        UiAppearance.bind(label, "probe.title")
        UiAppearance.bind(icon, "probe.icon")
        UiAppearance.bind(button, "probe.button")
        UiAppearance.bind(input, "probe.input")
    }
}
