// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.*
import android.view.animation.PathInterpolator
import kotlin.math.*

/** A short-lived local copy animates while the decoder keeps its original Surface. */
internal class DesktopDockMotion(private val context: Context, private val manager: WindowManager) {
    private var generation = 0
    private var animator: ValueAnimator? = null
    private var overlay: View? = null
    private var finish: (() -> Unit)? = null
    var running = false
        private set

    fun cancel(settle: Boolean = true) {
        generation++
        animator?.removeAllListeners(); animator?.cancel(); animator = null
        overlay?.let { runCatching { manager.removeViewImmediate(it) } }; overlay = null
        val completed = finish; finish = null; running = false
        if (settle) completed?.invoke()
    }

    fun start(root: View, surface: TextureView, viewport: View, window: Rect, icon: Rect,
              iconView: View, opening: Boolean, hideLive: () -> Unit, completed: () -> Unit) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || root.width <= 0 || root.height <= 0) { completed(); return }
        running = true; finish = completed
        val token = generation
        val frame = Bitmap.createBitmap(window.width(), window.height(), Bitmap.Config.ARGB_8888)
        val origin = IntArray(2); val videoAt = IntArray(2)
        root.getLocationOnScreen(origin); surface.getLocationOnScreen(videoAt)
        val canvas = Canvas(frame)
        canvas.save(); canvas.translate((origin[0] - window.left).toFloat(), (origin[1] - window.top).toFloat())
        root.draw(canvas); canvas.restore()
        var started = false
        fun launch(video: Bitmap?) {
            if (token != generation || started) return
            started = true
            // Do not animate an empty Surface if capture is unavailable; settle directly instead.
            if (video == null) { cancel(); return }
            // Software View.draw() omits TextureView content. Add its frame using the same
            // viewport clip as the live UI; controls already belong to root and are drawn once.
            val at = IntArray(2); viewport.getLocationOnScreen(at)
            val videoClip = Path().apply {
                addRoundRect(RectF((at[0] - window.left).toFloat(), (at[1] - window.top).toFloat(),
                    (at[0] - window.left + viewport.width).toFloat(), (at[1] - window.top + viewport.height).toFloat()),
                    14f * context.resources.displayMetrics.density, 14f * context.resources.displayMetrics.density, Path.Direction.CW)
            }
            canvas.save(); canvas.clipPath(videoClip)
            val pictureClip = Path().apply {
                addRoundRect(RectF((videoAt[0] - window.left).toFloat(), (videoAt[1] - window.top).toFloat(),
                    (videoAt[0] - window.left + surface.width).toFloat(), (videoAt[1] - window.top + surface.height).toFloat()),
                    14f * context.resources.displayMetrics.density, 14f * context.resources.displayMetrics.density, Path.Direction.CW)
            }
            canvas.clipPath(pictureClip)
            canvas.drawBitmap(video, (videoAt[0] - window.left).toFloat(), (videoAt[1] - window.top).toFloat(), null)
            canvas.restore()
            val area = Rect(window).apply { union(icon) }
            val from = RectF(if (opening) icon else window).apply { offset(-area.left.toFloat(), -area.top.toFloat()) }
            val to = RectF(if (opening) window else icon).apply { offset(-area.left.toFloat(), -area.top.toFloat()) }
            val density = context.resources.displayMetrics.density
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val clip = Path(); val box = RectF()
            var progress = 0f
            val drawing = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    val t = progress
                    box.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t,
                        from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t)
                    val radius = density * (if (opening) 20f - 4f * t else 16f + 4f * t)
                    clip.reset(); clip.addRoundRect(box, radius, radius, Path.Direction.CW)
                    canvas.save(); canvas.clipPath(clip)
                    paint.alpha = (255 * if (opening) (t / .3f).coerceIn(0f, 1f) else ((1f - t) / .22f).coerceIn(0f, 1f)).roundToInt()
                    canvas.drawBitmap(frame, null, box, paint); canvas.restore()
                }
            }
            val layout = WindowManager.LayoutParams(area.width(), area.height(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; x = area.left; y = area.top; title = "互联服务 · 小窗收放" }
            try { manager.addView(drawing, layout); overlay = drawing }
            catch (_: RuntimeException) { cancel(); return }
            hideLive()
            val curve = PathInterpolator(.32f, .72f, 0f, 1f)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                // This is a window transition: the last part lets the edge icon settle.
                duration = if (opening) 360 else 420
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val time = it.animatedValue as Float
                    progress = curve.getInterpolation((time / .82f).coerceAtMost(1f))
                    if (opening) {
                        iconView.alpha = (1f - time / .35f).coerceAtLeast(0f)
                        iconView.scaleX = 1f - .1f * progress; iconView.scaleY = iconView.scaleX
                    } else {
                        val arrival = ((time - .36f) / .64f).coerceIn(0f, 1f)
                        // Damped spring (mass 1, stiffness 100, damping 10), with a small landing bounce.
                        val seconds = arrival * .5f
                        val spring = 1f - exp(-5f * seconds) * (cos(8.660254f * seconds) + .5773503f * sin(8.660254f * seconds))
                        iconView.alpha = (arrival * 4f).coerceAtMost(1f)
                        iconView.scaleX = .9f + .1f * spring; iconView.scaleY = iconView.scaleX
                        iconView.translationX = (if (icon.centerX() < window.centerX()) -1 else 1) * density * 12f * (1f - spring)
                    }
                    drawing.invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { if (token == generation) this@DesktopDockMotion.cancel() }
                })
                start()
            }
        }
        val video = if (surface.isAvailable) runCatching { surface.bitmap }.getOrNull() else null
        launch(video); video?.recycle()
    }
}
