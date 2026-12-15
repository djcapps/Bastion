package com.bastion.app.rdp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.text.InputType
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import kotlin.math.ceil

/** One transform handles the desktop texture, input coordinates and local trackpad cursor. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class DesktopView(context: Context, private val desktop: DesktopSession) :
    FrameLayout(context), TextureView.SurfaceTextureListener {
    private val route get() = desktop.input
    private val density = resources.displayMetrics.density
    private val texture = TextureView(context)
    private var surface: Surface? = null
    private val matrix = Matrix()
    private var viewport = Viewport(0, 0, desktop.remote.first, desktop.remote.second)
    private val pointer = DesktopPointer(route, viewport, desktop.trackpad, desktop.cursor,
        density, ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        ViewConfiguration.getDoubleTapTimeout().toLong(),
        beforePress = { finishIme() })
    private var drawCursor = false
    private var clickAction = NO_ID
    private var rightClickAction = NO_ID
    private var epoch = 0L
    private var editor: DesktopConnection? = null
    private val imm get() = context.getSystemService(InputMethodManager::class.java)
    private val live get() = desktop.view === this && desktop.interactive && desktop.status == RdpStatus.LIVE &&
        isShown && hasWindowFocus()
    private val active get() = live && isFocused && route.focused
    private var pendingFocus = false
    private val hold = Runnable {
        if (active && pointer.hold()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    private val arrow by lazy(LazyThreadSafetyMode.NONE) {
        val pixels = createBitmap(ceil(12 * density).toInt(), ceil(16 * density).toInt())
        val canvas = Canvas(pixels)
        canvas.scale(density, density)
        val path = Path().apply {
            moveTo(1f,1f); lineTo(1f,12f); lineTo(4f,9.5f); lineTo(6.5f,15f)
            lineTo(8.5f,14f); lineTo(6f,8.8f); lineTo(10.8f,8.8f); close()
        }
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.6f
            color = Color.BLACK
        }
        canvas.drawPath(path, brush)
        brush.style = Paint.Style.FILL
        brush.color = Color.WHITE
        canvas.drawPath(path, brush)
        pixels
    }
    private val compactArrow by lazy(LazyThreadSafetyMode.NONE) { PointerIcon.create(arrow, density, density) }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        contentDescription = "Remote desktop"
        setOnClickListener { keyboard() }
        ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_CLICK,
            "Show remote keyboard") { _, _ -> performClick() }
        texture.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        texture.isOpaque = false
        texture.surfaceTextureListener = this
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? =
        if (desktop.profile.compactPointer && event.mouse &&
            viewport.point(event.getX(pointerIndex), event.getY(pointerIndex)) != null) compactArrow
        else super.onResolvePointerIcon(event, pointerIndex)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!drawCursor) return
        val x = viewport.left + (pointer.cursor.first + .5f) * viewport.scale
        val y = viewport.top + (pointer.cursor.second + .5f) * viewport.scale
        val size = if (desktop.profile.compactPointer) 1f else 1.5f
        val sx = if (x + arrow.width * size > width) -size else size
        val sy = if (y + arrow.height * size > height) -size else size
        val hotspot = -density
        canvas.withTranslation(x, y) {
            scale(sx, sy)
            drawBitmap(arrow, hotspot, hotspot, null)
        }
    }

    fun reattach() {
        if (desktop.view === this && desktop.interactive && isAttachedToWindow) {
            surface?.takeIf { it.isValid }?.let(desktop::attach)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (desktop.view !== this) desktop.view?.deactivate()
        desktop.view = this
        reattach()
        focusForWindowMode()
    }

    fun focusForWindowMode() {
        pendingFocus = desktop.window.mode == DesktopMode.MAX || desktop.window.mode == DesktopMode.FULL
        if (pendingFocus) post { focusWhenReady() }
    }

    private fun focusWhenReady() {
        if (!pendingFocus || !live) return
        pendingFocus = false
        val other = rootView.findFocus()
        if (other !== this && other?.onCheckIsTextEditor() == true) return
        if (desktop.window.mode == DesktopMode.MAX || desktop.window.mode == DesktopMode.FULL) acquire()
    }

    override fun onDetachedFromWindow() {
        deactivate()
        if (desktop.view === this) {
            desktop.attach(null)
            desktop.view = null
        }
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
        surface = Surface(texture)
        reattach()
        update(desktop.remote)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (desktop.view === this) desktop.attach(null)
        surface?.release()
        surface = null
        return true
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = update(desktop.remote)
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        update(desktop.remote)
    }

    fun update(size: Pair<Int, Int>) {
        if (width <= 0 || height <= 0 || size.first <= 0 || size.second <= 0) return
        pointer.resize(viewport.copy(width=width, height=height, remoteW=size.first, remoteH=size.second))
        render()
    }

    private fun render() {
        if (!pointer.canHold) removeCallbacks(hold)
        val changed = viewport != pointer.viewport
        viewport = pointer.viewport
        if (changed) with(viewport) {
            matrix.setScale(remoteW * scale / width, remoteH * scale / height)
            matrix.postTranslate(left, top)
            texture.setTransform(matrix)
        }
        if (drawCursor != pointer.showCursor) {
            drawCursor = pointer.showCursor
            if (drawCursor) {
                clickAction = ViewCompat.addAccessibilityAction(this, "Click at pointer") { _, _ ->
                    acquire() && pointer.clickCursor(right = false)
                }
                rightClickAction = ViewCompat.addAccessibilityAction(this, "Right-click at pointer") { _, _ ->
                    acquire() && pointer.clickCursor(right = true)
                }
            } else {
                ViewCompat.removeAccessibilityAction(this, clickAction)
                ViewCompat.removeAccessibilityAction(this, rightClickAction)
            }
            invalidate()
        } else if (drawCursor && (changed || desktop.cursor != pointer.cursor)) invalidate()
        desktop.cursor = pointer.cursor
    }

    fun resetZoom() {
        pointer.resize(viewport.copy(zoom=1f, panX=0f, panY=0f))
        render()
    }

    fun resetPointer() {
        pointer.reset(desktop.trackpad)
        render()
    }

    private fun acquire(): Boolean {
        if (!live || !requestFocus()) return false
        pendingFocus = false
        if (!route.focused) {
            route.focus()
            imm.restartInput(this)
        }
        return active
    }

    fun keyboard() {
        if (acquire()) imm.showSoftInput(this, 0)
    }

    fun shortcut(vararg scan: Int) {
        if (acquire() && !finishIme(scan.singleOrNull() == 14)) route.chord(*scan)
    }

    private fun finishIme(backspace: Boolean = false): Boolean {
        if (editor?.finishForAction(backspace) != true) return false
        editor = null
        imm.restartInput(this)
        return backspace
    }

    private fun release() {
        epoch++
        editor = null
        removeCallbacks(hold)
        if (desktop.view === this) {
            route.blur()
            pointer.cancel()
        }
    }

    fun deactivate() {
        pendingFocus = false
        release()
        if (isFocused) clearFocus()
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, old: Rect?) {
        super.onFocusChanged(gain, direction, old)
        if (!gain) release()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) deactivate() else if (pendingFocus) post { focusWhenReady() }
    }

    private val MotionEvent.mouse get() = isFromSource(InputDevice.SOURCE_MOUSE) ||
        getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE

    private fun mouse(e: MotionEvent): Boolean {
        if (!live) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            if (viewport.point(e.x, e.y) == null) {
                deactivate()
                return true
            }
            if (!acquire()) return false
        }
        pointer.mouse(e)
        render()
        return true
    }

    override fun onHoverEvent(event: MotionEvent) =
        if (event.mouse) mouse(event) else super.onHoverEvent(event)

    override fun onGenericMotionEvent(event: MotionEvent) =
        if (event.mouse) mouse(event) else super.onGenericMotionEvent(event)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.mouse) return mouse(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            removeCallbacks(hold)
            if (!pointer.trackpad && viewport.point(e.x, e.y) == null) {
                deactivate()
                return true
            }
            if (!acquire()) return false
            parent.requestDisallowInterceptTouchEvent(true)
            postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
        }
        if (active) {
            pointer.touch(e)
            render()
        }
        return true
    }

    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(out: EditorInfo): DesktopConnection {
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        val token = ++epoch
        return DesktopConnection(this, route) { token == epoch && active }.also { editor = it }
    }

    fun routeKey(event: KeyEvent): Boolean {
        if (!active || event.localKey) return false
        if (event.action != KeyEvent.ACTION_UP && finishIme(event.keyCode == KeyEvent.KEYCODE_DEL)) return true
        return route.routeKey(event)
    }
    override fun dispatchKeyEvent(event: KeyEvent) = routeKey(event) || super.dispatchKeyEvent(event)
}
