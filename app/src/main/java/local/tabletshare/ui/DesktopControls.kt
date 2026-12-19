// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View
import android.widget.LinearLayout

/** Shared by the in-app screen and the service-owned system window. */
class DesktopIconButton(context: Context, var glyph: String, label: String, action: Runnable) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    init {
        contentDescription = label; isClickable = true; isFocusable = true
        minimumWidth = dp(48); minimumHeight = dp(48)
        background = RippleDrawable(ColorStateList.valueOf(0x20000000), null, ColorDrawable(Color.WHITE))
        setOnClickListener { action.run() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ink.color = if (dark) 0xffeeeeee.toInt() else 0xff252525.toInt(); ink.alpha = if (isEnabled) 255 else 80
        val scale = dp(24) / 24f
        canvas.save(); canvas.translate((width - dp(24)) / 2f, (height - dp(24)) / 2f); canvas.scale(scale, scale)
        ink.strokeWidth = 1.8f
        val path = Path()
        when (glyph) {
            "back" -> { path.moveTo(15f, 5f); path.lineTo(8f, 12f); path.lineTo(15f, 19f); canvas.drawPath(path, ink) }
            "home", "maximize" -> canvas.drawRoundRect(5f, 5f, 19f, 19f, if (glyph == "home") 3f else 1f, if (glyph == "home") 3f else 1f, ink)
            "recent" -> for (y in listOf(6f, 12f, 18f)) canvas.drawLine(5f, y, 19f, y, ink)
            "minimize" -> canvas.drawLine(5f, 12f, 19f, 12f, ink)
            "close" -> { canvas.drawLine(6f, 6f, 18f, 18f, ink); canvas.drawLine(18f, 6f, 6f, 18f, ink) }
            "restore" -> { canvas.drawRoundRect(4f, 8f, 16f, 20f, 1f, 1f, ink); path.moveTo(8f, 5f); path.lineTo(8f, 3f); path.lineTo(21f, 3f); path.lineTo(21f, 16f); path.lineTo(19f, 16f); canvas.drawPath(path, ink) }
            "apps" -> for (x in listOf(5f, 14f)) for (y in listOf(5f, 14f)) canvas.drawRoundRect(x, y, x + 5f, y + 5f, 1f, 1f, ink)
            "resize" -> { canvas.drawLine(10f, 19f, 19f, 10f, ink); canvas.drawLine(16f, 19f, 19f, 16f, ink) }
            "up", "down" -> { val y = if (glyph == "up") 14f else 10f; val tip = if (glyph == "up") 10f else 14f; path.moveTo(7f, y); path.lineTo(12f, tip); path.lineTo(17f, y); canvas.drawPath(path, ink) }
            "handle-up" -> { canvas.translate(0f, -12f); path.moveTo(8f, 14f); path.lineTo(12f, 10f); path.lineTo(16f, 14f); canvas.drawPath(path, ink) }
            "phone" -> { canvas.drawRoundRect(6f, 2f, 18f, 22f, 3f, 3f, ink); canvas.drawLine(10f, 5f, 14f, 5f, ink); canvas.drawLine(10f, 19f, 14f, 19f, ink) }
        }
        canvas.restore()
    }
}

class PhoneNavigationBar(context: Context, recent: Runnable, home: Runnable, back: Runnable) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        listOf(Triple("recent", "手机多任务", recent), Triple("home", "手机主页", home), Triple("back", "手机返回", back)).forEach { (glyph, label, action) ->
            addView(DesktopIconButton(context, glyph, label, action), LayoutParams(0, (48 * resources.displayMetrics.density).toInt(), 1f))
        }
    }
    fun setControlsEnabled(value: Boolean) { for (i in 0 until childCount) getChildAt(i).isEnabled = value }
}

object DesktopStatus {
    fun display(raw: String, connected: Boolean, ready: Boolean): String = when {
        ready -> "已连接"
        raw.contains("授权") || raw.contains("允许") -> if (raw.contains("未完成") || raw.contains("未收到")) "请解锁手机并允许连接后重试" else if (raw.contains("已允许")) "正在准备手机画面…" else "请在手机上允许连接"
        connected -> "正在连接手机…"
        raw.contains("息屏") || raw.contains("锁屏") -> "手机已锁屏，解锁后可重新连接"
        raw.contains("断开") || raw.contains("关闭") || raw.contains("中断") -> "连接已断开，可重新选择手机"
        raw.contains("失败") || raw.contains("停止") -> "暂时无法连接，请重试"
        raw.contains("未找到") -> "暂未发现手机"
        raw.contains("结束") -> "选择要连接的手机"
        else -> "正在搜索附近的手机…"
    }
}
