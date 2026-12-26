package www.xdyl.hygge.com.appearance

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** 不替换弹窗内容或业务监听器，只在 create 时挂接统一界面层。 */
class UiDialogBuilder @JvmOverloads constructor(context: Context, theme: Int = 0) :
    MaterialAlertDialogBuilder(context, theme) {
    override fun create(): AlertDialog = super.create().also { UiAppearance.attach(it) }
}
