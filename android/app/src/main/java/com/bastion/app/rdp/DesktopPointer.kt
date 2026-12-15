package com.bastion.app.rdp

import android.os.Build
import android.view.MotionEvent
import kotlin.math.*

private const val LEFT = 0x1000
private const val RIGHT = 0x2000
private const val MIDDLE = 0x4000

/** One gesture owns the buttons until its final up, cancellation, or a mode change. */
internal class DesktopPointer(
    private val route: RemoteInput, viewport: Viewport, trackpad: Boolean, saved: Pair<Int, Int>?,
    private val density: Float, private val slop: Float, private val doubleTapMs: Long = 300,
    private val beforePress: () -> Unit = {}
) {
    private enum class Phase { IDLE, TAP, MOVE, DRAG, PAIR, RELEASE, PINCH, PAN, SCROLL_X, SCROLL_Y }
    private var phase = Phase.IDLE
    val canHold get() = phase == Phase.TAP
    var viewport = viewport
        private set
    var trackpad = trackpad
        private set
    var cursor = saved ?: (viewport.remoteW / 2 to viewport.remoteH / 2)
        private set
    private var mouse = false
    val showCursor get() = trackpad && !mouse
    private var mouseButtons = 0
    private var fractionX = 0f
    private var fractionY = 0f
    private var wheelX = 0f
    private var wheelY = 0f
    private var x = 0f
    private var y = 0f
    private var time = 0L
    private var span = 0f
    private var pairTap = false
    private var firstX = 0f
    private var firstY = 0f
    private var finger = -1
    private var downTime = 0L
    private var tapAnchor: Pair<Int, Int>? = null

    fun touch(e: MotionEvent) {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            finger = e.getPointerId(0)
            downTime = e.downTime
            begin(e.x, e.y, e.eventTime)
            return
        }
        if (phase == Phase.IDLE) return
        // A parent can synthesize CANCEL with a fresh downTime when it intercepts a drag.
        if (action == MotionEvent.ACTION_CANCEL) {
            if (e.eventTime >= downTime) cancel()
            return
        }
        if (e.downTime != downTime) return
        val i = e.findPointerIndex(finger)
        if (i < 0 || e.pointerCount > 2 ||
            (Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0)) return cancel()
        if (e.pointerCount == 2) {
            val ax = e.getX(i)
            val ay = e.getY(i)
            val bx = e.getX(1 - i)
            val by = e.getY(1 - i)
            if (action == MotionEvent.ACTION_POINTER_DOWN) return pair(ax, ay, bx, by, e.eventTime)
            for (sample in 0 until e.historySize) {
                pairMove(e.getHistoricalX(i, sample), e.getHistoricalY(i, sample),
                    e.getHistoricalX(1 - i, sample), e.getHistoricalY(1 - i, sample))
            }
            pairMove(ax, ay, bx, by)
            if (action == MotionEvent.ACTION_POINTER_UP) {
                val remaining = 1 - e.actionIndex
                finger = e.getPointerId(remaining)
                pairEnd(e.getX(remaining), e.getY(remaining), e.eventTime)
            }
        } else {
            for (sample in 0 until e.historySize) {
                move(e.getHistoricalX(sample), e.getHistoricalY(sample), e.getHistoricalEventTime(sample))
            }
            if (action == MotionEvent.ACTION_UP) end(e.x, e.y, e.eventTime)
            else if (action == MotionEvent.ACTION_MOVE) move(e.x, e.y, e.eventTime)
        }
    }

    fun cancel() {
        phase = Phase.IDLE
        tapAnchor = null
        buttons(0)
        wheelX = 0f
        wheelY = 0f
    }

    fun reset(trackpad: Boolean) {
        cancel()
        this.trackpad = trackpad
        mouse = false
        ensureVisible()
    }

    fun resize(next: Viewport) {
        if (viewport == next) return
        cancel()
        val old = viewport
        viewport = next
        if (old.remoteW != next.remoteW || old.remoteH != next.remoteH) {
            position(cursor.first * next.remoteW / old.remoteW to cursor.second * next.remoteH / old.remoteH)
        }
        ensureVisible()
    }

    private fun position(p: Pair<Int, Int>) {
        cursor = p
        fractionX = 0f
        fractionY = 0f
    }

    private fun ensureVisible() = with(viewport) {
        if (!trackpad || scale <= 0) return
        val px = left + (cursor.first + .5f) * scale
        val py = top + (cursor.second + .5f) * scale
        if (point(px, py) == null) position(point(width / 2f, height / 2f) ?: return)
    }

    private fun press(mask: Int) {
        if (tapAnchor != null) {
            route.move(cursor)
            tapAnchor = null
        }
        beforePress()
        route.button(cursor, mask, true)
    }

    private fun click(mask: Int) {
        press(mask)
        route.button(cursor, mask, false)
    }

    fun clickCursor(right: Boolean): Boolean {
        if (!showCursor || !route.focused || phase != Phase.IDLE) return false
        ensureVisible()
        route.move(cursor)
        click(if (right) RIGHT else LEFT)
        return true
    }

    fun begin(px: Float, py: Float, now: Long): Boolean {
        // Keep the real down point for a hold or drag. Only a completed tap can reuse the first pixel.
        val nearby = tapAnchor?.takeIf { now - time in 0..doubleTapMs && hypot(px - x, py - y) <= slop }
        cancel()
        if (!route.focused || viewport.scale <= 0) return false
        if (trackpad) ensureVisible() else {
            val target = viewport.point(px, py) ?: return false
            tapAnchor = nearby
            position(target)
        }
        mouse = false
        phase = Phase.TAP
        x = px
        y = py
        time = now
        if (tapAnchor == null) route.move(cursor)
        return true
    }

    fun hold(): Boolean {
        if (!canHold || !route.focused) return false
        if (trackpad) {
            phase = Phase.DRAG
            press(LEFT)
        } else {
            phase = Phase.IDLE
            click(RIGHT)
        }
        return true
    }

    fun move(px: Float, py: Float, now: Long) {
        if (phase == Phase.RELEASE) {
            if (now - time > 250 || hypot(px - x, py - y) > slop) cancel()
            return
        }
        if (phase != Phase.TAP && phase != Phase.MOVE && phase != Phase.DRAG) return
        val dx = px - x
        val dy = py - y
        val distance = hypot(dx, dy)
        var travel = distance
        if (phase == Phase.TAP) {
            val threshold = if (trackpad) min(slop, 4f * density) else slop
            if (distance <= threshold) return
            if (trackpad) {
                phase = Phase.MOVE
                travel -= threshold
            } else {
                if (viewport.point(px, py) == null) return cancel()
                phase = Phase.DRAG
                press(LEFT)
            }
        }
        val previous = cursor
        if (trackpad) {
            if (distance == 0f) return
            val speed = distance / density / (now - time).coerceIn(1, 80)
            val boost = ((speed - .08f) / 1.4f).coerceIn(0f, 1f)
            val precision = min(.55f, .45f / viewport.scale)
            val gain = (precision + (2f / viewport.scale - precision) * boost) * travel / distance
            val cx = (cursor.first + fractionX + dx * gain).coerceIn(0f, viewport.remoteW - 1f)
            val cy = (cursor.second + fractionY + dy * gain).coerceIn(0f, viewport.remoteH - 1f)
            cursor = cx.roundToInt() to cy.roundToInt()
            fractionX = cx - cursor.first
            fractionY = cy - cursor.second
            if (cursor != previous && viewport.zoom > 1f) followCursor()
        } else position(viewport.point(px, py) ?: return cancel())
        if (cursor != previous) route.move(cursor)
        x = px
        y = py
        time = now
    }

    private fun followCursor() = with(viewport) {
        val px = left + (cursor.first + .5f) * scale
        val py = top + (cursor.second + .5f) * scale
        val margin = min(12 * density, min(width, height) / 2f)
        val dx = px.coerceIn(margin, width - margin) - px
        val dy = py.coerceIn(margin, height - margin) - py
        if (dx != 0f || dy != 0f) viewport = transform(px, py, 1f, dx, dy)
    }

    fun end(px: Float, py: Float, now: Long) {
        if (phase == Phase.IDLE) return
        move(px, py, now)
        val tap = phase == Phase.TAP && (trackpad || viewport.point(px, py) != null)
        if (tap) {
            tapAnchor?.let(::position)
            click(LEFT)
        }
        if (phase == Phase.RELEASE) {
            route.move(cursor)
            click(RIGHT)
        }
        cancel()
        if (tap && !trackpad) {
            tapAnchor = cursor
            time = now
        }
    }

    fun pair(ax: Float, ay: Float, bx: Float, by: Float, now: Long) {
        if (phase == Phase.IDLE) return
        if (phase == Phase.RELEASE) return cancel()
        pairTap = phase == Phase.TAP && now - time <= 250 && hypot(ax - x, ay - y) <= slop
        cancel()
        phase = Phase.PAIR
        time = now
        firstX = ax
        firstY = ay
        x = (ax + bx) / 2
        y = (ay + by) / 2
        span = hypot(ax - bx, ay - by).coerceAtLeast(1f)
        if (!trackpad) position(viewport.point(x, y) ?: return cancel())
    }

    // Lock intent after slop. A drifting span during a scroll must never switch to zoom.
    fun pairMove(ax: Float, ay: Float, bx: Float, by: Float) {
        val cx = (ax + bx) / 2
        val cy = (ay + by) / 2
        val dx = cx - x
        val dy = cy - y
        val distance = hypot(ax - bx, ay - by).coerceAtLeast(1f)
        if (phase == Phase.PAIR) {
            val shift = hypot(dx, dy)
            val spread = abs(distance - span)
            if (hypot(ax - firstX, ay - firstY) > slop ||
                hypot(bx - (2 * x - firstX), by - (2 * y - firstY)) > slop) pairTap = false
            phase = when {
                spread > 1.5f * slop && spread > 1.25f * shift -> Phase.PINCH
                shift <= slop -> return
                viewport.zoom > 1f -> Phase.PAN
                abs(dx) > abs(dy) -> Phase.SCROLL_X
                else -> Phase.SCROLL_Y
            }
            if (phase == Phase.SCROLL_X || phase == Phase.SCROLL_Y) route.move(cursor)
        }
        when (phase) {
            Phase.PINCH -> viewport = viewport.transform(x, y, distance / span, dx, dy)
            Phase.PAN -> viewport = viewport.transform(x, y, 1f, dx, dy)
            Phase.SCROLL_X -> wheel(-dx / (32f * density), 0f, touch = true)
            Phase.SCROLL_Y -> wheel(0f, dy / (32f * density), touch = true)
            else -> return
        }
        x = cx
        y = cy
        span = distance
    }

    fun pairEnd(remainingX: Float, remainingY: Float, now: Long) {
        if (phase == Phase.PAIR && pairTap && now - time <= 250) {
            phase = Phase.RELEASE
            x = remainingX
            y = remainingY
            return
        }
        cancel()
        ensureVisible()
    }

    private fun wheel(horizontal: Float, vertical: Float, touch: Boolean) {
        val step = if (touch) 120 else 1
        wheelX += horizontal * 120
        wheelY += vertical * 120
        val dx = (wheelX / step).toInt() * step
        val dy = (wheelY / step).toInt() * step
        if (dx != 0) route.scroll(cursor, dx, horizontal = true)
        if (dy != 0) route.scroll(cursor, dy)
        wheelX -= dx
        wheelY -= dy
    }

    private fun buttons(mask: Int) {
        if (mask and mouseButtons.inv() and 7 != 0) beforePress()
        mouseButtons = mask
        route.button(cursor, LEFT, mask and 1 != 0)
        route.button(cursor, RIGHT, mask and 2 != 0)
        route.button(cursor, MIDDLE, mask and 4 != 0)
    }

    fun mouse(e: MotionEvent) {
        val action = e.actionMasked
        val press = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS
        val mask = when (action) {
            MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_CANCEL -> return mouseExit()
            MotionEvent.ACTION_DOWN -> e.buttonState.takeIf { it != 0 } ?: MotionEvent.BUTTON_PRIMARY
            MotionEvent.ACTION_BUTTON_PRESS -> e.buttonState or e.actionButton
            MotionEvent.ACTION_BUTTON_RELEASE -> e.buttonState and e.actionButton.inv()
            MotionEvent.ACTION_UP -> 0
            else -> e.buttonState
        }
        mouse(e.x, e.y, mask, press, e.getAxisValue(MotionEvent.AXIS_HSCROLL),
            e.getAxisValue(MotionEvent.AXIS_VSCROLL))
    }

    fun mouse(px: Float, py: Float, mask: Int, press: Boolean, horizontal: Float, vertical: Float) {
        tapAnchor = null
        if (phase != Phase.IDLE) {
            if (!press) return
            cancel()
        }
        val p = viewport.point(px, py) ?: return mouseExit()
        mouse = true
        position(p)
        route.move(p)
        // Hover and move events cannot create a press that began outside the viewport.
        buttons(if (press && route.focused) mask else mouseButtons and mask)
        wheel(horizontal, vertical, touch = false)
    }

    fun mouseExit() {
        tapAnchor = null
        if (mouse) cancel()
    }
}
