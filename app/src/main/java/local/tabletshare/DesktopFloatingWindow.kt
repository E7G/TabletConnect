// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.content.res.Configuration
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.widget.*
import local.tabletshare.lyra.DesktopSession
import local.tabletshare.lyra.LyraDesktopProtocol
import local.tabletshare.ui.DesktopIconButton
import local.tabletshare.ui.PhoneNavigationBar
import kotlin.math.*

/** One service-owned window; it keeps its video surface when the app leaves the foreground. */
class DesktopFloatingWindow @JvmOverloads constructor(private val owner: DesktopConnectionService, private val appScreenId: Int = -1) : TextureView.SurfaceTextureListener, DesktopSession.Listener {
    private val appScreen = owner.screen(appScreenId)
    private val isAppWindow = appScreenId >= 0
    private fun screenId() = if (isAppWindow) appScreenId else owner.session()?.mainScreen() ?: -1
    private val manager = owner.getSystemService(WindowManager::class.java)
    private val dockMotion = DesktopDockMotion(owner, manager)
    private val root = object : FrameLayout(owner) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (dockMotion.running) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { interacting = true; removeCallbacks(hideControls) }
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) { interacting = false; armControls() }
            return handled
        }
    }
    private val top = LinearLayout(owner).apply { gravity = Gravity.CENTER_VERTICAL }
    private val title = TextView(owner).apply { text = appScreen?.app?.name ?: owner.target()?.name ?: "妙享桌面"; textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; contentDescription = "拖动手机窗口" }
    private val picture = FrameLayout(owner)
    private val viewport = FrameLayout(owner).apply { setBackgroundColor(Color.BLACK) }
    private val surface = TextureView(owner).apply {
        contentDescription = "悬浮手机画面"; isOpaque = false
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
            }
        }
        clipToOutline = true
    }
    private var videoSurface: Surface? = null
    private val footer = FrameLayout(owner)
    // These are ordinary clipped children of the picture's ONE WindowManager window.
    private val topWindow = FrameLayout(owner)
    private val bottomWindow = FrameLayout(owner)
    private val navigation = PhoneNavigationBar(owner, Runnable { navigate(2) }, Runnable { navigate(0) }, Runnable { navigate(1) })
    private val minimize = DesktopIconButton(owner, "minimize", "最小化手机窗口", Runnable { toggleMinimized() })
    private val maximize = DesktopIconButton(owner, "maximize", "放大手机窗口", Runnable { toggleMaximized() })
    private val topArrow = DesktopIconButton(owner, "handle-up", "展开上下工具栏", Runnable { showControls(true, true) })
    private val dockRoot = FrameLayout(owner)
    private val dockIcon = DesktopIconButton(owner, "phone", "还原手机窗口", Runnable { restoreDock() })
    private val params = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT; title = if (isAppWindow) "互联服务 · ${appScreen?.app?.name}" else "互联服务 · 手机小窗"
    }
    // params always describes the phone picture. Only windowParams is submitted to WMS.
    private val windowParams = WindowManager.LayoutParams()
    private var controlsProgress = 1f
    private var controlsAnimator: ValueAnimator? = null
    private var remoteWidth = appScreen?.width ?: 1200
    private var remoteHeight = appScreen?.height ?: 2608
    private var attached = false
    private var docked = false
    private var dockAttached = false
    private var dockLeft = false
    private var handleAttached = false
    private var topExpanded = true
    private var bottomExpanded = true
    private var interacting = false
    private var maximized = false
    private var normalBounds: Rect? = null
    private var dockRestoreBounds: Rect? = null
    private val dockParams = WindowManager.LayoutParams(dp(56), dp(64), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; title = "互联服务 · 贴边手机" }
    private val handleParams = WindowManager.LayoutParams(dp(48), dp(48), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; title = "互联服务 · 工具栏" }
    private val hideControls = Runnable {
        if (!closed && !docked && !interacting && !owner.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) showControls(false, false)
    }
    private val easeOut = PathInterpolator(.23f, 1f, .32f, 1f)
    private var lastTouch: MotionEvent? = null
    private var closed = false
    private var framePosted = false
    private val updateFrame = Runnable { framePosted = false; if (attached) runCatching { syncChrome(); syncHandle() }.onFailure { android.util.Log.e("DesktopWindow", "Cannot update floating window", it); closeRemoteWindow() } }
    init {
        val dark = owner.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val background = if (dark) 0xff242424.toInt() else 0xfff7f7f7.toInt()
        title.setTextColor(if (dark) Color.WHITE else 0xff252525.toInt())
        root.background = GradientDrawable().apply { setColor(background); cornerRadius = dp(16).toFloat(); setStroke(1, if (dark) 0xff555555.toInt() else 0xffd2d2d2.toInt()) }
        root.clipToOutline = true; root.elevation = dp(14).toFloat()
        // A quiet 2dp rim and a real video clip replace the former square Surface layer.
        viewport.background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(14).toFloat() }
        viewport.clipToOutline = true
        picture.addView(viewport, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        root.addView(topWindow); root.addView(picture); root.addView(bottomWindow)
        topWindow.addView(top, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM))
        top.addView(DesktopIconButton(owner, "apps", "手机应用", Runnable { owner.startActivity(Intent(owner, MainActivity::class.java).putExtra("tab", 1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }), LinearLayout.LayoutParams(dp(48), -1))
        top.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        top.addView(minimize, LinearLayout.LayoutParams(dp(48), -1))
        top.addView(maximize, LinearLayout.LayoutParams(dp(48), -1))
        top.addView(DesktopIconButton(owner, "close", if (isAppWindow) "关闭应用窗口" else "断开手机连接", Runnable { closeRemoteWindow() }), LinearLayout.LayoutParams(dp(48), -1))
        viewport.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        bottomWindow.addView(footer, FrameLayout.LayoutParams(-1, dp(48), Gravity.TOP))
        footer.addView(navigation, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(48); rightMargin = dp(48) })
        listOf(false, true).forEach { left ->
            val grip = DesktopIconButton(owner, "resize", if (left) "从左下角调整窗口大小" else "从右下角调整窗口大小", Runnable {})
            if (left) grip.scaleX = -1f
            footer.addView(grip, FrameLayout.LayoutParams(dp(48), -1, if (left) Gravity.LEFT else Gravity.RIGHT))
            grip.setOnTouchListener(windowGesture(if (left) -1 else 1))
        }
        title.setOnTouchListener(windowGesture(0))
        val tab = GradientDrawable().apply { setColor(background); val radius = dp(8).toFloat(); cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f) }
        val tabShape = android.graphics.drawable.InsetDrawable(tab, dp(4), 0, dp(4), dp(24))
        topArrow.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(if (dark) 0x30ffffff else 0x20000000), tabShape, tabShape.constantState!!.newDrawable().mutate())
        val handleGesture = windowGesture(0)
        topArrow.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { interacting = true; root.removeCallbacks(hideControls) }
            val handled = handleGesture.onTouch(view, event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) { interacting = false; armControls() }
            handled
        }
        dockRoot.background = GradientDrawable().apply { setColor(background); cornerRadius = dp(20).toFloat(); setStroke(dp(1), if (dark) 0xff555555.toInt() else 0xffd2d2d2.toInt()) }
        dockRoot.elevation = dp(8).toFloat(); dockRoot.clipToOutline = true
        dockRoot.addView(dockIcon, FrameLayout.LayoutParams(-1, -1))
        dockIcon.setOnTouchListener(dockGesture())
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        surface.surfaceTextureListener = this
        surface.setOnTouchListener { _, event -> phoneTouch(event) }
        navigation.setControlsEnabled(false)
    }
    private fun dp(value: Int) = (value * owner.resources.displayMetrics.density).roundToInt()
    private fun safeBounds(): Rect {
        val metrics = manager.maximumWindowMetrics
        val inset = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Rect(metrics.bounds).apply { left += inset.left + dp(8); top += inset.top + dp(8); right -= inset.right + dp(8); bottom -= inset.bottom + dp(8) }
    }
    private fun defaultBounds(): Rect {
        val safe = safeBounds()
        safe.top += dp(48); safe.bottom -= dp(48)
        val rim = dp(4)
        val ratio = remoteWidth.toFloat() / remoteHeight
        val maxWidth = min(safe.width(), ((safe.height() - rim) * ratio).roundToInt() + rim).coerceAtLeast(1)
        val preferred = if (remoteWidth > remoteHeight)
            min((safe.width() * if (isAppWindow) .55f else .82f).roundToInt(), dp(if (isAppWindow) 520 else 800))
        else ((min((safe.height() * .82f).roundToInt(), dp(640)) - rim) * ratio).roundToInt() + rim
        val width = preferred.coerceIn(min(dp(200), maxWidth), maxWidth)
        val height = ((width - rim).coerceAtLeast(1) / ratio).roundToInt() + rim
        val left = safe.centerX() - width / 2; val top = safe.centerY() - height / 2
        return Rect(left, top, left + width, top + height)
    }
    fun show() {
        if (attached || closed) return
        val initial = defaultBounds()
        params.width = initial.width(); params.height = initial.height()
        params.x = initial.left; params.y = initial.top
        if (isAppWindow) { val offset = dp(owner.appWindows().indexOfFirst { it.id == appScreenId }.coerceAtLeast(0) * 32); params.x += offset; params.y += offset }
        clamp(); layoutWindow(); manager.addView(root, windowParams); attached = true; owner.observe(this); ready(); armControls()
    }
    fun reveal() {
        if (closed) return
        if (docked) restoreDock() else {
            // Reinsert this window's existing surface at the top without recreating the decoder.
            if (attached) { manager.removeViewImmediate(root); attached = false; layoutWindow(); manager.addView(root, windowParams); attached = true }
            showControls(true, true)
        }
    }
    private fun closeRemoteWindow() { if (isAppWindow) owner.closeAppWindow(appScreenId) else owner.disconnect("已断开妙享桌面") }
    private fun clamp() {
        val safe = safeBounds()
        // Leave room for both bars even while folded, so revealing them cannot push the picture.
        safe.top += dp(48); safe.bottom -= dp(48)
        val rim = dp(4)
        val ratio = remoteWidth.toFloat() / remoteHeight
        val maxWidth = min(safe.width(), ((safe.height() - rim) * ratio).roundToInt() + rim).coerceAtLeast(1)
        params.width = params.width.coerceIn(min(dp(200), maxWidth), maxWidth)
        params.height = ((params.width - rim).coerceAtLeast(1) / ratio).roundToInt() + rim
        params.x = params.x.coerceIn(safe.left, max(safe.left, safe.right - params.width))
        params.y = params.y.coerceIn(safe.top, max(safe.top, safe.bottom - params.height))
    }
    private fun update() { clamp(); if (attached && !framePosted) { framePosted = true; root.postOnAnimation(updateFrame) } }
    private fun bounds() = Rect(params.x, params.y, params.x + params.width, params.y + params.height)
    private fun useBounds(rect: Rect) { params.x = rect.left; params.y = rect.top; params.width = rect.width(); params.height = rect.height(); update() }
    private fun windowGesture(edge: Int): View.OnTouchListener {
        var startX = 0f; var startY = 0f; var start = Rect(); var moved = false
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { releasePointer(); startX = event.rawX; startY = event.rawY; start = bounds(); moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startX).roundToInt(); val dy = (event.rawY - startY).roundToInt()
                    moved = moved || abs(dx) + abs(dy) > ViewConfiguration.get(owner).scaledTouchSlop
                    if (moved) {
                        if (edge == 0) { params.x = start.left + dx; params.y = start.top + dy }
                        else {
                            maximized = false
                            // Project the corner gesture onto the picture's aspect ratio.
                            // No stretching, cropping, or letterbox area around the video.
                            val ratio = remoteWidth.toFloat() / remoteHeight
                            val horizontal = if (edge < 0) -dx else dx
                            val deltaHeight = (dy + horizontal * ratio) / (1f + ratio * ratio)
                            params.width = (start.width() + deltaHeight * ratio).roundToInt()
                            clamp()
                            if (edge < 0) params.x = start.right - params.width
                        }
                        update()
                    }; true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val safe = safeBounds()
                        if (moved && edge == 0 && !maximized && (params.x <= safe.left + dp(24) || params.x + params.width >= safe.right - dp(24))) dock(params.x + params.width / 2 < safe.centerX())
                        else if (!moved) view.performClick()
                    }; true
                }
                else -> true
            }
        }
    }
    private fun duration() = if (ValueAnimator.areAnimatorsEnabled()) 180L else 0L
    private fun armControls() { root.removeCallbacks(hideControls); if (attached && !closed && !docked && !interacting && (topExpanded || bottomExpanded)) root.postDelayed(hideControls, 3000) }
    private fun syncHandle() {
        if (!attached || closed || docked || topExpanded || bottomExpanded || controlsProgress > 0f) {
            if (handleAttached) { handleAttached = false; manager.removeViewImmediate(topArrow) }
            return
        }
        handleParams.x = params.x + (params.width - handleParams.width) / 2
        handleParams.y = max(safeBounds().top, params.y - dp(24))
        if (handleAttached) manager.updateViewLayout(topArrow, handleParams)
        else { manager.addView(topArrow, handleParams); handleAttached = true }
    }
    private fun layoutWindow() {
        val extent = (dp(48) * controlsProgress).roundToInt()
        fun place(view: View, height: Int, y: Int) {
            val old = view.layoutParams as? FrameLayout.LayoutParams
            if (old == null || old.width != params.width || old.height != height || old.topMargin != y) {
                view.layoutParams = FrameLayout.LayoutParams(params.width, height).apply { topMargin = y }
            }
        }
        place(topWindow, extent, 0)
        place(picture, params.height, extent)
        place(bottomWindow, extent, extent + params.height)
        topWindow.visibility = if (extent > 0) View.VISIBLE else View.INVISIBLE
        bottomWindow.visibility = topWindow.visibility
        top.alpha = controlsProgress; footer.alpha = controlsProgress
        top.translationY = dp(12) * (1f - controlsProgress)
        footer.translationY = -dp(12) * (1f - controlsProgress)
        windowParams.copyFrom(params)
        windowParams.y = params.y - extent
        windowParams.height = params.height + extent * 2
    }
    private fun syncChrome() {
        layoutWindow()
        if (attached && !closed) manager.updateViewLayout(root, windowParams)
    }
    private fun showControls(showTop: Boolean, showBottom: Boolean) {
        topExpanded = showTop || showBottom; bottomExpanded = topExpanded
        controlsAnimator?.removeAllListeners(); controlsAnimator?.cancel()
        val target = if (topExpanded) 1f else 0f
        syncHandle()
        controlsAnimator = ValueAnimator.ofFloat(controlsProgress, target).apply {
            duration = duration(); interpolator = easeOut
            addUpdateListener { controlsProgress = it.animatedValue as Float; syncChrome() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { syncHandle() }
            })
            start()
        }
        armControls()
    }
    private fun toggleMinimized() = dock(bounds().centerX() < safeBounds().centerX())
    private fun positionDock() {
        val safe = safeBounds()
        dockParams.x = if (dockLeft) safe.left - dp(8) else safe.right + dp(8) - dockParams.width
        (dockRoot.background as GradientDrawable).cornerRadii = if (dockLeft) floatArrayOf(0f,0f,dp(20).toFloat(),dp(20).toFloat(),dp(20).toFloat(),dp(20).toFloat(),0f,0f) else floatArrayOf(dp(20).toFloat(),dp(20).toFloat(),0f,0f,0f,0f,dp(20).toFloat(),dp(20).toFloat())
        dockParams.y = dockParams.y.coerceIn(safe.top, max(safe.top, safe.bottom - dockParams.height))
        if (dockAttached) manager.updateViewLayout(dockRoot, dockParams)
    }
    private fun dock(left: Boolean) {
        if (docked || closed) return
        dockMotion.cancel()
        releasePointer(); root.removeCallbacks(hideControls); dockRestoreBounds = bounds(); dockLeft = left; docked = true
        syncHandle()
        dockParams.y = params.y + (params.height - dockParams.height) / 2; positionDock()
        // Keep the original video surface alive. A fully transparent, non-touchable window lets other apps receive touches.
        params.flags = (params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()) or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        update()
        dockRoot.alpha = 0f
        try { manager.addView(dockRoot, dockParams); dockAttached = true }
        catch (_: RuntimeException) { restoreDock(); return }
        animateDock(false)
    }
    private fun restoreDock() {
        if (!docked || closed) return
        dockMotion.cancel()
        dockRoot.animate().cancel()
        docked = false; params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        dockRestoreBounds?.let { params.width = it.width(); params.height = it.height(); params.x = it.left; params.y = dockParams.y + dockParams.height / 2 - it.height() / 2 }
        update(); showControls(true, true); root.removeCallbacks(hideControls)
        root.postOnAnimation { if (!closed && !docked) animateDock(true) }
    }
    private fun animateDock(opening: Boolean) {
        val icon = Rect(dockParams.x, dockParams.y, dockParams.x + dockParams.width, dockParams.y + dockParams.height)
        syncChrome()
        val window = Rect(windowParams.x, windowParams.y, windowParams.x + windowParams.width, windowParams.y + windowParams.height)
        dockMotion.start(root, surface, viewport, window, icon, dockRoot, opening,
            hideLive = { params.alpha = 0f; syncChrome() },
            completed = {
                dockRoot.alpha = 1f; dockRoot.scaleX = 1f; dockRoot.scaleY = 1f; dockRoot.translationX = 0f
                if (!closed) {
                    params.alpha = if (docked) 0f else 1f
                    if (!docked) {
                        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                        if (dockAttached) { dockAttached = false; manager.removeViewImmediate(dockRoot) }
                    }
                    update(); armControls()
                }
            })
    }
    private fun dockGesture(): View.OnTouchListener {
        var startX = 0f; var startY = 0f; var startTop = 0; var moved = false
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dockMotion.cancel(); startX = event.rawX; startY = event.rawY; startTop = dockParams.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> { moved = moved || abs(event.rawX - startX) + abs(event.rawY - startY) > ViewConfiguration.get(owner).scaledTouchSlop; if (moved) { dockParams.y = startTop + (event.rawY - startY).roundToInt(); positionDock() }; true }
                MotionEvent.ACTION_UP -> { if (!moved) view.performClick(); true }
                else -> true
            }
        }
    }
    private fun toggleMaximized() {
        releasePointer()
        if (!maximized) { normalBounds = bounds(); maximized = true; useBounds(safeBounds()) }
        else { maximized = false; useBounds(normalBounds ?: defaultBounds()) }
        maximize.contentDescription = if (maximized) "还原窗口大小" else "放大手机窗口"
        maximize.glyph = if (maximized) "restore" else "maximize"; maximize.invalidate()
    }
    fun configurationChanged() { dockMotion.cancel(); releasePointer(); if (maximized) useBounds(safeBounds()) else update(); if (docked) positionDock() }
    private fun fit() {
        if (viewport.width <= 0 || viewport.height <= 0) return
        val scale = min(viewport.width.toFloat() / remoteWidth, viewport.height.toFloat() / remoteHeight)
        val nextWidth = max(1, (remoteWidth * scale).roundToInt()); val nextHeight = max(1, (remoteHeight * scale).roundToInt())
        val layout = surface.layoutParams as FrameLayout.LayoutParams
        if (layout.width != nextWidth || layout.height != nextHeight) { releasePointer(); layout.width = nextWidth; layout.height = nextHeight; surface.layoutParams = layout }
    }
    private fun phoneTouch(event: MotionEvent): Boolean {
        val session = owner.session() ?: return false
        if (!session.ready(screenId()) || surface.width <= 0 || surface.height <= 0) return false
        val action = event.actionMasked
        if (action !in listOf(0, 1, 2, 3, 5, 6)) return false
        if (action == MotionEvent.ACTION_DOWN) releasePointer() else if (lastTouch == null) return true
        val sent = sendTouch(event)
        lastTouch?.recycle(); lastTouch = null
        if (sent && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) lastTouch = if (action == MotionEvent.ACTION_POINTER_UP) DesktopActivity.remainingTouches(event) else MotionEvent.obtainNoHistory(event)
        return true
    }
    private fun sendTouch(event: MotionEvent): Boolean {
        val session = owner.session() ?: return false
        if (surface.width <= 0 || surface.height <= 0) return false
        val count = event.pointerCount
        return session.touch(screenId(), event.action, IntArray(count) { event.getPointerId(it) }, IntArray(count) { LyraDesktopProtocol.mapCoordinate(event.getX(it), surface.width, remoteWidth) }, IntArray(count) { LyraDesktopProtocol.mapCoordinate(event.getY(it), surface.height, remoteHeight) }, event.xPrecision * remoteWidth / surface.width, event.yPrecision * remoteHeight / surface.height)
    }
    private fun releasePointer() { val event = lastTouch ?: return; lastTouch = null; event.action = MotionEvent.ACTION_CANCEL; try { sendTouch(event) } finally { event.recycle() } }
    private fun navigate(key: Int) { releasePointer(); val session = owner.session() ?: return; if (isAppWindow || key == 2) session.keyPair(screenId(), if (key == 2) KeyEvent.KEYCODE_APP_SWITCH else if (key == 0) KeyEvent.KEYCODE_HOME else KeyEvent.KEYCODE_BACK, 0) else session.navigate(key == 0) }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        videoSurface?.release()
        videoSurface = Surface(texture).also { owner.attach(screenId(), it) }
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releasePointer(); if (!closed) owner.detach(screenId())
        videoSurface?.release(); videoSurface = null
        return true
    }
    override fun status(text: String) = Unit
    override fun size(width: Int, height: Int) {
        if (!isAppWindow) applyRemoteSize(width, height)
    }
    override fun appSize(id: Int, width: Int, height: Int) {
        if (isAppWindow && appScreenId == id) applyRemoteSize(width, height)
    }
    private fun applyRemoteSize(width: Int, height: Int) {
        if (closed || (width == remoteWidth && height == remoteHeight)) return
        val rotated = (remoteWidth > remoteHeight) != (width > height)
        if (rotated) dockMotion.cancel()
        releasePointer(); remoteWidth = width.coerceAtLeast(1); remoteHeight = height.coerceAtLeast(1)
        if (rotated && !docked && !maximized) { showControls(true, true); useBounds(defaultBounds()) }
        else update()
        fit()
    }
    override fun ready() { navigation.setControlsEnabled(owner.session()?.ready(screenId()) == true) }
    override fun appReady(id: Int) { if (isAppWindow && id == appScreenId) ready() }
    override fun appClosed(id: Int, reason: String) { if (isAppWindow && id == appScreenId) close() }
    override fun ended(reason: String) { close() }
    fun close() {
        if (closed) return
        releasePointer(); closed = true; owner.forget(this); root.removeCallbacks(updateFrame); root.removeCallbacks(hideControls)
        // Remove legacy bounds as well; future windows always derive their initial geometry.
        owner.getSharedPreferences(if (isAppWindow) "phone_window_${appScreen?.app?.id}" else "desktop_window", 0).edit().clear().apply()
        dockMotion.cancel(false)
        controlsAnimator?.removeAllListeners(); controlsAnimator?.cancel(); dockRoot.animate().cancel()
        syncHandle()
        syncChrome()
        if (dockAttached) { dockAttached = false; manager.removeViewImmediate(dockRoot) }
        if (attached) { attached = false; manager.removeViewImmediate(root) }
    }
}
