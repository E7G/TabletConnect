// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.Activity
import android.content.Context
import android.view.View
import kotlin.math.roundToInt

/** Interop helpers for native video surfaces and the independent navigation view. */
object Ui {
    @JvmStatic fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density).roundToInt()
    @JvmStatic fun dp(context: Context, value: Int): Int = dp(context, value.toFloat())
    @JvmStatic fun drawable(context: Context, name: String): Int = context.resources.getIdentifier(name, "drawable", context.packageName)
    @JvmStatic fun window(activity: Activity) {
        activity.window.statusBarColor = 0xfff5f5f5.toInt()
        activity.window.navigationBarColor = 0xfff5f5f5.toInt()
        activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }
}
