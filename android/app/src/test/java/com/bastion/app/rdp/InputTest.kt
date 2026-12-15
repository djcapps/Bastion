package com.bastion.app.rdp

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class InputTest {
    private data class Command(val op: Int, val a: Int, val b: Int, val c: Int)
    private val sent = mutableListOf<Command>()
    private val route = RemoteInput { op, a, b, c -> sent.add(Command(op, a, b, c)) }.apply { focus() }
    private val view = Viewport(800, 600, 800, 600)
    private fun pointer(trackpad: Boolean = true, viewport: Viewport = view) =
        DesktopPointer(route, viewport, trackpad, null, 1f, 8f)
    private val buttons get() = sent.filter { it.op == 1 }.map { it.c }
    private val scroll get() = sent.filter { it.op == 2 }.map { it.c }
    private val keys get() = sent.filter { it.op == 3 }.map { if (it.b == 1) it.a else -it.a }

    @Test fun directTapHoldDragAndReleaseShareTheTextureMapping() {
        val pointer = pointer(false, Viewport(800, 600, 1600, 900))
        assertFalse(pointer.begin(100f, 50f, 0))
        assertTrue(pointer.begin(100f, 150f, 1))
        pointer.end(102f, 151f, 20)
        assertEquals(Command(1, 200, 150, 0x1000), sent.last())
        pointer.begin(110f, 200f, 40)
        assertTrue(pointer.hold())
        assertFalse(pointer.hold())
        pointer.end(110f, 200f, 600)
        pointer.begin(120f, 200f, 700)
        pointer.move(140f, 220f, 710)
        assertFalse(pointer.hold())
        pointer.move(160f, 590f, 720)
        pointer.end(140f, 220f, 730)
        assertEquals(listOf(0x9000, 0x1000, 0xa000, 0x2000, 0x9000, 0x1000), buttons)
        assertEquals(Command(1, 280, 290, 0x1000), sent.last())
    }

    @Test fun trackpadRepositionsFingerWithoutMovingCursorOrClickingAfterASwipe() {
        val pointer = pointer()
        pointer.begin(80f, 80f, 0)
        pointer.move(160f, 100f, 80)
        pointer.end(160f, 100f, 100)
        assertTrue(buttons.isEmpty())
        val target = pointer.cursor
        assertTrue(target.first > 400 && target.second > 300)
        pointer.begin(500f, 400f, 110)
        pointer.end(502f, 401f, 140)
        assertEquals(target, pointer.cursor)
        assertEquals(listOf(0x9000, 0x1000), buttons)
        assertEquals(Command(1, target.first, target.second, 0x1000), sent.last())
    }

    @Test fun nearbyDirectDoubleTapUsesOneRemotePixelAndNeverDelaysTheFirstClick() {
        val pointer = pointer(false, Viewport(800, 600, 3200, 2400))
        fun tap(x: Float, now: Long) {
            assertTrue(pointer.begin(x, 100f, now))
            pointer.end(x, 100f, now + 25)
        }
        tap(100f, 0)
        assertEquals(listOf(0x9000, 0x1000), buttons)
        tap(104f, 140)
        assertTrue(sent.all { it.a == 400 && it.b == 400 })
        tap(106f, 600)
        tap(120f, 670)
        pointer.cancel()
        tap(123f, 720)
        assertEquals(listOf(400, 400, 424, 480, 492),
            sent.filter { it.op == 1 && it.c == 0x9000 }.map { it.a })
    }

    private fun nearbySecondPress(): DesktopPointer {
        val pointer = pointer(false, Viewport(800, 600, 3200, 2400))
        pointer.begin(100f, 100f, 0)
        pointer.end(100f, 100f, 25)
        sent.clear()
        pointer.begin(104f, 100f, 140)
        assertEquals(416 to 400, pointer.cursor)
        return pointer
    }

    @Test fun nearbyHoldOpensContextMenuAtTheSecondPoint() {
        val pointer = nearbySecondPress()
        assertTrue(pointer.hold())
        pointer.end(104f, 100f, 700)
        assertEquals(listOf(Command(0, 416, 400, 0),
            Command(1, 416, 400, 0xa000), Command(1, 416, 400, 0x2000)), sent)
    }

    @Test fun nearbyDragStartsAtTheSecondPointAndCancelReleasesOnlyAPressedButton() {
        val pending = nearbySecondPress()
        pending.cancel()
        pending.end(120f, 100f, 180)
        assertTrue(sent.isEmpty())

        val drag = nearbySecondPress()
        drag.move(120f, 100f, 160)
        drag.cancel()
        drag.cancel()
        drag.end(122f, 100f, 180)
        assertEquals(listOf(Command(0, 416, 400, 0), Command(1, 416, 400, 0x9000),
            Command(0, 480, 400, 0), Command(1, 480, 400, 0x1000)), sent)
    }

    @Test fun interveningGesturesInvalidateThePreviousTap() {
        fun checkGesture(gesture: DesktopPointer.() -> Unit) {
            val pointer = nearbySecondPress()
            pointer.gesture()
            pointer.end(104f, 100f, 190)
            val point = pointer.viewport.point(105f, 100f)!!
            pointer.begin(105f, 100f, 200)
            pointer.end(105f, 100f, 225)
            assertEquals(Command(1, point.first, point.second, 0x1000), sent.last())
        }
        checkGesture { reset(false) }
        checkGesture { resize(viewport.copy(zoom = 2f)) }
        checkGesture {
            mouse(104f, 100f, 1, true, 0f, 0f)
            mouseExit()
        }
        checkGesture {
            pair(104f, 100f, 160f, 100f, 150)
            pairMove(104f, 140f, 160f, 140f)
            pairEnd(104f, 140f, 180)
        }

        val pointer = nearbySecondPress()
        pointer.mouse(105f, 100f, 0, false, 0f, 0f)
        pointer.end(104f, 100f, 180)
        assertEquals(Command(1, 416, 400, 0x1000), sent.last())
        pointer.mouse(106f, 100f, 0, false, 0f, 1f)
        pointer.begin(105f, 100f, 200)
        pointer.end(105f, 100f, 225)
        assertEquals(Command(1, 420, 400, 0x1000), sent.last())
    }

    @Test fun mouseDoubleClickUsesHardwarePositionsAndNeverDuplicatesPressEdges() {
        val pointer = pointer(false)
        for (x in listOf(100f, 101f)) {
            pointer.mouse(x, 70f, 1, true, 0f, 0f)
            pointer.mouse(x, 70f, 1, true, 0f, 0f)
            pointer.mouse(x, 70f, 0, false, 0f, 0f)
            pointer.mouse(x, 70f, 0, false, 0f, 0f)
        }
        assertEquals(listOf(0x9000, 0x1000, 0x9000, 0x1000), buttons)
        assertEquals(listOf(100, 100, 101, 101), sent.filter { it.op == 1 }.map { it.a })
    }

    @Test fun accessibleClickRequiresAVisibleIdleTrackpadAndFocusedDesktop() {
        val pointer = pointer()
        assertTrue(pointer.clickCursor(right = false))
        assertTrue(pointer.clickCursor(right = true))
        pointer.begin(70f, 40f, 0)
        assertFalse(pointer.clickCursor(right = true))
        pointer.reset(trackpad = false)
        assertFalse(pointer.clickCursor(right = false))
        pointer.reset(trackpad = true)
        route.blur()
        assertFalse(pointer.clickCursor(right = false))
        assertEquals(listOf(0x9000, 0x1000, 0xa000, 0x2000), buttons)
    }

    @Test fun slowSubpixelTravelAccumulatesAndFastTravelAccelerates() {
        fun swipe(milliseconds: Long): Pair<Int, Int> {
            val pointer = pointer()
            pointer.begin(0f, 0f, 0)
            pointer.move(5f, 0f, milliseconds)
            repeat(20) { pointer.move(6f + it, 0f, milliseconds * (it + 2)) }
            return pointer.cursor
        }
        val slow = swipe(20)
        val quick = swipe(1)
        assertTrue(slow.first in 409..411)
        assertTrue(quick.first > slow.first + 12)
        assertEquals(300, quick.second)
    }

    @Test fun holdStartsDragAndModeChangeCancelsExactlyOnceWithoutDroppingCtrl() {
        val pointer = pointer()
        route.key(29, true)
        pointer.begin(80f, 80f, 0)
        assertTrue(pointer.hold())
        pointer.move(140f, 110f, 650)
        pointer.reset(trackpad = false)
        pointer.end(140f, 110f, 700)
        pointer.cancel()
        route.key(29, false)
        assertEquals(listOf(0x9000, 0x1000), buttons)
        assertEquals(listOf(29, -29), keys)
        assertFalse(pointer.showCursor)
    }

    @Test fun rightClickWaitsForBothFingersAndRejectsLateDriftOrRelanding() {
        val pointer = pointer()
        fun tap(second: Long = 30) {
            pointer.begin(180f, 100f, 0)
            pointer.pair(180f, 100f, 260f, 100f, second)
            pointer.pairEnd(180f, 100f, second + 15)
        }
        tap()
        assertTrue(buttons.isEmpty())
        pointer.end(181f, 101f, 55)
        tap()
        pointer.end(211f, 100f, 60)
        tap()
        pointer.pair(180f, 100f, 260f, 100f, 50)
        pointer.pairEnd(180f, 100f, 55)
        pointer.end(180f, 100f, 60)
        tap(300)
        pointer.end(180f, 100f, 330)
        tap()
        pointer.end(180f, 100f, 410)
        pointer.begin(80f, 100f, 500)
        pointer.pair(180f, 100f, 260f, 100f, 520)
        pointer.pairEnd(180f, 100f, 535)
        pointer.end(180f, 100f, 550)
        assertEquals(listOf(0xa000, 0x2000), buttons)
        assertEquals(400 to 300, pointer.cursor)
    }

    @Test fun twoFingerScrollAccumulatesAndLocksDespiteSpanDriftAndLift() {
        val pointer = pointer()
        pointer.begin(200f, 100f, 0)
        pointer.pair(200f, 100f, 300f, 100f, 40)
        pointer.pairMove(201f, 115f, 299f, 115f)
        pointer.pairMove(200f, 127f, 300f, 127f)
        assertTrue(scroll.isEmpty())
        pointer.pairMove(166f, 165f, 334f, 165f)
        pointer.pairEnd(166f, 165f, 120)
        pointer.move(500f, 500f, 130)
        pointer.end(500f, 500f, 140)
        assertEquals(listOf(0x200 or 240), scroll)
        assertEquals(view, pointer.viewport)
        assertEquals(400 to 300, pointer.cursor)
        assertTrue(buttons.isEmpty())
    }

    @Test fun horizontalScrollDoesNotLeakRemaindersIntoTheNextGesture() {
        val pointer = pointer(false)
        repeat(2) {
            pointer.begin(200f, 100f, 0)
            pointer.pair(200f, 100f, 300f, 100f, 30)
            pointer.pairMove(256f, 101f, 356f, 101f)
            pointer.pairEnd(256f, 101f, 90)
        }
        assertEquals(listOf(0x588, 0x588), scroll)
        assertEquals(250 to 100, pointer.cursor)
    }

    @Test fun pinchAnchorsTheOriginalCentroidAndZoomedPanIgnoresScaleJitter() {
        val pointer = pointer()
        pointer.begin(250f, 200f, 0)
        pointer.pair(250f, 200f, 350f, 200f, 30)
        pointer.pairMove(220f, 210f, 420f, 210f)
        pointer.pairEnd(220f, 210f, 70)
        assertEquals(2f, pointer.viewport.zoom)
        assertEquals(view.point(300f, 200f), pointer.viewport.point(320f, 210f))
        pointer.begin(270f, 210f, 100)
        pointer.pair(270f, 210f, 370f, 210f, 130)
        pointer.pairMove(290f, 220f, 390f, 220f)
        pointer.pairMove(260f, 230f, 440f, 230f)
        pointer.pairEnd(260f, 230f, 200)
        assertEquals(2f, pointer.viewport.zoom)
        assertEquals(view.point(300f, 200f), pointer.viewport.point(350f, 230f))
        assertTrue(scroll.isEmpty() && buttons.isEmpty())
    }

    @Test fun trackpadKeepsTheCursorVisibleAndBoundedWhenZoomedAndResized() {
        val pointer = pointer(viewport = view.copy(zoom = 3f))
        pointer.begin(20f, 20f, 0)
        repeat(5) { pointer.move((it + 1) * 500f, 10f, it * 20L + 20) }
        val zoom = pointer.viewport
        assertEquals(799, pointer.cursor.first)
        assertTrue(zoom.left + (pointer.cursor.first + .5f) * zoom.scale < zoom.width)
        pointer.resize(view.copy(remoteW = 1600, remoteH = 1200))
        assertTrue(pointer.cursor.first in 1598..1599)
        pointer.end(200f, 20f, 120)
        assertTrue(buttons.isEmpty())
    }

    @Test fun mouseHoverNeverAcquiresFocusOrInventsAButtonAfterExit() {
        val pointer = pointer()
        route.blur()
        sent.clear()
        fun mouse(mask: Int, press: Boolean = false) = pointer.mouse(100f, 80f, mask, press, 0f, 0f)
        mouse(1)
        assertFalse(route.focused)
        assertFalse(pointer.showCursor)
        route.focus()
        route.key(42, true)
        mouse(1, true)
        mouse(1, true)
        mouse(7, true)
        mouse(6)
        pointer.mouseExit()
        pointer.mouseExit()
        mouse(7)
        route.key(42, false)
        assertEquals(listOf(0x9000, 0xa000, 0xc000, 0x1000, 0x2000, 0x4000), buttons)
        assertEquals(listOf(42, -42), keys)
        pointer.begin(10f, 10f, 0)
        assertTrue(pointer.showCursor)
        assertEquals(100 to 80, pointer.cursor)
    }

    @Test fun fractionalAndFastWheelDeltasPreserveBothAxesAndDirection() {
        val pointer = pointer()
        repeat(4) { pointer.mouse(40f, 20f, 0, false, .0025f, -.0025f) }
        assertEquals(listOf(0x401, 0x3ff), scroll)
        sent.clear()
        route.scroll(50 to 60, 840)
        route.scroll(50 to 60, -480, horizontal = true)
        assertEquals(listOf(0x2f0, 0x2f0, 0x2f0, 0x278, 0x510, 0x510), scroll)
    }

    @Test fun shortcutsPreserveBothPhysicalModifierSidesAndHeldNonModifiers() {
        route.key(0x11d, true)
        route.key(54, true)
        route.chord(29, 42, 46)
        route.key(54, false)
        route.key(46, true)
        route.chord(29, 46)
        route.key(46, false)
        route.key(0x11d, false)
        assertEquals(listOf(0x11d, 54, 46, -46, -54, 46, -46, -0x11d), keys)
    }

    @Test fun staleUpAndRepeatCannotAffectAnIdenticalKeyInTheNextFocusEpoch() {
        route.key(30, true, downTime = 10)
        route.blur()
        route.focus()
        route.key(30, true, downTime = 100)
        route.key(30, false, downTime = 10)
        route.key(30, true, repeat = true, downTime = 10)
        route.key(30, true, repeat = true, downTime = 100)
        route.key(30, false, downTime = 100)
        assertEquals(listOf(30, 30, 30, -30), keys)
        assertEquals(1, sent.count { it.op == 3 && it.c == 1 })
    }

    @Test fun compositionIsReplacedAndCommittedExactlyOnceWithCodePointDeletion() {
        val ime = RemoteComposition(route)
        ime.pending = "a"
        ime.pending = "a😀"
        assertTrue(ime.delete(1, 0, codePoints = true))
        assertEquals("a", ime.pending)
        ime.commit("á")
        ime.finish()
        ime.pending = "🎯"
        ime.delete(1, 0)
        ime.finish()
        assertEquals(listOf(Command(4, 'á'.code, 0, 0)), sent)
        ime.delete(2, 1)
        assertFalse(ime.delete(1, -1))
        assertFalse(ime.delete(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(listOf(14, -14, 14, -14, 0x153, -0x153), keys)
    }

    @Test fun unicodeRunsStayIntactAcrossBatchedPasteAndCrLfIsOneEnter() {
        val runs = mutableListOf<String>()
        val input = RemoteInput({ runs.add(it) }) { op, a, b, c -> sent.add(Command(op, a, b, c)) }
        val paste = "x".repeat(2047) + "🎯漢字"
        input.text("unfocused")
        input.focus()
        input.text("$paste\r\nA\tB\b\u0000")
        assertEquals(listOf(paste, "A", "B"), runs)
        assertEquals(listOf(28, -28, 15, -15, 14, -14), keys)
        sent.clear()
        route.text("😀")
        assertEquals("😀".toList(), sent.map { it.a.toChar() })
    }

    @Test fun androidExtendedAndKeypadCodesAreTranslatedEvenWithoutPhysicalScanCodes() {
        assertEquals(0x11d, rdpScanCode(KeyEvent.KEYCODE_CTRL_RIGHT, 97))
        assertEquals(0x153, rdpScanCode(KeyEvent.KEYCODE_FORWARD_DEL, 111))
        assertEquals(0x148, rdpScanCode(KeyEvent.KEYCODE_DPAD_UP, 103))
        assertEquals(0x11c, rdpScanCode(KeyEvent.KEYCODE_NUMPAD_ENTER, 96))
        assertEquals(0x135, rdpScanCode(KeyEvent.KEYCODE_NUMPAD_DIVIDE, 98))
        assertEquals(79, rdpScanCode(KeyEvent.KEYCODE_NUMPAD_1, 0))
        assertEquals(51, rdpScanCode(KeyEvent.KEYCODE_COMMA, 0))
        assertEquals(0, rdpScanCode(KeyEvent.KEYCODE_UNKNOWN, 500))
    }
}
