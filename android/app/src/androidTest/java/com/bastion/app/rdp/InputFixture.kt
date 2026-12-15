package com.bastion.app.rdp

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.components.TerminalInputView

/** Recording transport under real Android input events. No credentials, network or device injection. */
internal object InputFixture {
    fun run(context: Context) {
        val sent = mutableListOf<List<Int>>()
        val route = RemoteInput { op, a, b, c -> sent.add(listOf(op, a, b, c)) }
        val pointer = DesktopPointer(route, Viewport(800, 600, 1600, 1200), false, null, 1f, 8f)
        fun mouse(action: Int, buttons: Int = 0, scroll: Boolean = false) {
            event(action, intArrayOf(0), floatArrayOf(40f), mouse = true, buttons, scroll) {
                pointer.mouse(it)
            }
        }
        fun touch(action: Int, vararg ids: Int, x: FloatArray = floatArrayOf(200f, 260f)) {
            event(action, ids, x) { pointer.touch(it) }
        }
        fun flags() = sent.filter { it[0] == 1 }.map { it[3] }
        mouse(MotionEvent.ACTION_HOVER_MOVE)
        check(!route.focused && sent.single() == listOf(0, 80, 160, 0))
        route.focus()
        mouse(MotionEvent.ACTION_DOWN, 1)
        mouse(MotionEvent.ACTION_BUTTON_PRESS, 1)
        mouse(MotionEvent.ACTION_BUTTON_PRESS, 3)
        mouse(MotionEvent.ACTION_BUTTON_RELEASE, 2)
        mouse(MotionEvent.ACTION_HOVER_EXIT)
        check(flags() == listOf(0x9000, 0xa000, 0x1000, 0x2000))
        mouse(MotionEvent.ACTION_SCROLL, scroll = true)
        check(sent.takeLast(2).map { it[3] } == listOf(0x478, 0x388))

        sent.clear()
        touch(MotionEvent.ACTION_DOWN, 7)
        touch(MotionEvent.ACTION_UP, 7)
        check(flags() == listOf(0x9000, 0x1000))
        check(sent.last().subList(1, 3) == listOf(400, 160))

        sent.clear()
        pointer.reset(trackpad = true)
        touch(MotionEvent.ACTION_DOWN, 7)
        touch(MotionEvent.ACTION_MOVE, 7, x = floatArrayOf(220f))
        touch(MotionEvent.ACTION_UP, 7, x = floatArrayOf(220f))
        check(flags().isEmpty() && pointer.cursor.first > 400)
        val before = pointer.cursor
        touch(MotionEvent.ACTION_DOWN, 7)
        touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 7, 3)
        // Android may change array order between events. The second finger lifts first.
        touch(MotionEvent.ACTION_POINTER_UP, 3, 7, x = floatArrayOf(260f, 200f))
        check(flags().isEmpty())
        touch(MotionEvent.ACTION_UP, 7)
        check(flags() == listOf(0xa000, 0x2000) && pointer.cursor == before)
        touch(MotionEvent.ACTION_DOWN, 7)
        check(pointer.hold())
        val cancel = MotionEvent.obtain(125, 125, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { pointer.touch(cancel) } finally { cancel.recycle() }
        check(flags().takeLast(2) == listOf(0x9000, 0x1000))
        touch(MotionEvent.ACTION_UP, 7)
        check(flags().size == 4)

        sent.clear()
        check(route.routeKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_RIGHT)))
        route.chord(29, 46)
        check(route.routeKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_RIGHT)))
        check(sent.map { it[1] } == listOf(0x11d, 46, 46, 0x11d))
        check(!route.routeKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))

        sent.clear()
        var current = true
        val connection = DesktopConnection(View(context), route) { current }
        check(connection.setComposingText("hel", 1))
        check(connection.setComposingText("hello", 1))
        check(connection.commitText("hello!", 1))
        check(connection.finishComposingText())
        check(sent.map { it[1].toChar() }.joinToString("") == "hello!")
        check(connection.deleteSurroundingTextInCodePoints(2, 1))
        check(sent.takeLast(6).map { it[1] } == listOf(14, 14, 14, 14, 0x153, 0x153))
        sent.clear()
        check(connection.setComposingText("never committed", 1))
        check(!connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        current = false
        check(!connection.commitText("stale", 1))
        check(!connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        connection.closeConnection()
        current = true
        check(!connection.commitText("closed", 1) && sent.isEmpty())
        compositionHandoff(context)
        terminal(context)
    }

    private fun compositionHandoff(context: Context) {
        val events = mutableListOf<String>()
        val input = RemoteInput({ events.add(it) }) { op, code, down, _ ->
            if (op == 3 && down == 1) events.add("key $code")
            if (op == 1) events.add("button")
        }.apply { focus() }
        fun composing() = DesktopConnection(View(context), input) { true }.apply {
            check(setComposingText("ab😀", 1))
        }
        val keyboard = composing()
        check(keyboard.finishForAction(backspace = false))
        check(input.routeKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        check(input.routeKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        check(!keyboard.commitText("ab😀", 1))
        val strip = composing()
        check(strip.finishForAction(backspace = false))
        input.chord(15)
        check(!strip.finishComposingText())
        val backspace = composing()
        check(backspace.finishForAction(backspace = true))
        check(!backspace.commitText("ab😀", 1))
        val click = composing()
        val pointer = DesktopPointer(input, Viewport(800, 600, 800, 600), false, null, 1f, 8f) {
            check(click.finishForAction(backspace = false))
        }
        pointer.begin(100f, 100f, 0)
        pointer.end(100f, 100f, 20)
        check(!click.commitText("ab😀", 1))
        check(events == listOf("ab😀", "key 28", "ab😀", "key 15", "ab", "ab😀", "button", "button"))
        listOf(keyboard, strip, backspace, click).forEach { it.closeConnection() }
    }

    private fun terminal(context: Context) {
        check(!BastionNative.agentIsConnected(-1))
        val id = BastionNative.termCreate(24, 8)
        try {
            val cells = IntArray(24 * 8)
            val fg = IntArray(cells.size)
            val bg = IntArray(cells.size)
            val meta = IntArray(6)
            BastionNative.termFeed(id, "A🚀界Z".toByteArray())
            check(!BastionNative.termSnapshot(id, 0, IntArray(4), fg, bg, meta))
            check(BastionNative.termSnapshot(id, 0, cells, fg, bg, meta))
            check(cells.take(4) == listOf(65, 0x1F680, 0x754C, 90) && meta[2] == 4)
            check(BastionNative.termCurrentLine(id) == "A🚀界Z")
        } finally {
            BastionNative.termDestroy(id)
        }
        val events = mutableListOf<String>()
        val terminal = TerminalInputView(context).apply {
            onCommitText = { events.add("key $it") }
            onPasteText = { events.add("paste $it") }
            onPasteClipboard = { events.add("clipboard") }
            onBackspace = { events.add("backspace") }
            onEnter = { events.add("enter") }
        }
        var owner = 1
        val first = TerminalInputView.Connection(terminal) { owner == 1 }
        check(first.setComposingText("te", 1))
        check(first.setComposingText("tes", 1))
        check(events.isEmpty())
        check(first.commitText("test", 1))
        check(first.finishComposingText())
        check(first.setComposingText("é😀", 1))
        check(first.deleteSurroundingTextInCodePoints(99, 0))
        check(first.finishComposingText())
        check(first.deleteSurroundingText(99, 0))
        check(first.performContextMenuAction(android.R.id.paste))
        val enter = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        check(first.setComposingText("one\ntwo", 1))
        check(first.sendKeyEvent(enter))
        check(events == listOf("paste test", "key é", "backspace", "clipboard", "paste one\ntwo"))

        events.clear()
        for (key in listOf(KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_FORWARD_DEL)) {
            check(first.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
        }
        check(first.deleteSurroundingText(0, 1))
        check(events == listOf("key \u001b[H", "key \u001b[F", "key \u001b[3~", "key \u001b[3~"))
        first.setComposingText("abandoned", 1)
        events.clear()
        check(!first.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        owner = 2
        val second = TerminalInputView.Connection(terminal) { owner == 2 }
        check(!first.finishComposingText() && !first.commitText("old", 1))
        check(!first.sendKeyEvent(enter) && !first.performContextMenuAction(android.R.id.paste))
        check(second.sendKeyEvent(enter))
        check(second.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        check(!second.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        second.closeConnection()
        check(!second.commitText("closed", 1) && events == listOf("enter"))
        first.closeConnection()
    }

    private fun event(
        action: Int, ids: IntArray, positions: FloatArray, mouse: Boolean = false,
        buttons: Int = 0, scroll: Boolean = false, run: (MotionEvent) -> Unit
    ) {
        val props = Array(ids.size) { index -> MotionEvent.PointerProperties().apply {
            id = ids[index]
            toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = Array(ids.size) { index -> MotionEvent.PointerCoords().apply {
            x = positions[index]
            y = 80f
            if (scroll) {
                setAxisValue(MotionEvent.AXIS_HSCROLL, 1f)
                setAxisValue(MotionEvent.AXIS_VSCROLL, -1f)
            }
        } }
        val source = if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(100, 120, action, ids.size, props, coords, 0, buttons,
            1f, 1f, 0, 0, source, 0)
        try { run(event) } finally { event.recycle() }
    }
}
