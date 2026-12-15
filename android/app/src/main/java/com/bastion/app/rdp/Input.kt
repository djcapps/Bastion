package com.bastion.app.rdp

import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection

/** Hover is allowed before focus. Keyboard and button ownership require an explicit click. */
internal class RemoteInput(
    private val sendText: ((String) -> Unit)? = null,
    private val send: (Int, Int, Int, Int) -> Unit
) {
    var focused = false
        private set
    private var buttons = 0
    private val held = mutableMapOf<Int, Long>()

    fun focus() { focused = true }
    fun blur() {
        if (focused || buttons != 0) send(5, 0, 0, 0)
        focused = false
        held.clear()
        buttons = 0
    }

    fun key(scan: Int, down: Boolean, repeat: Boolean = false, downTime: Long = 0) {
        if (!focused || scan !in 1..511) return
        val since = held[scan]
        if (down && !repeat) {
            if (since != null) return
            held[scan] = downTime
        } else {
            if (since == null || downTime < since) return
            if (!down) held.remove(scan)
        }
        send(3, scan, if (down) 1 else 0, if (down && repeat) 1 else 0)
    }

    // A shortcut borrows a physically held modifier, including its right-hand equivalent.
    fun chord(vararg keys: Int) {
        if (!focused) return
        var count = 0
        for (scan in keys) {
            val other = when (scan) {
                29, 56, 0x11d, 0x138 -> scan xor 0x100
                42 -> 54
                54 -> 42
                0x15b -> 0x15c
                0x15c -> 0x15b
                else -> scan
            }
            if (scan !in 1..511 || scan in held || other in held) continue
            key(scan, true)
            keys[count++] = scan
        }
        while (count > 0) key(keys[--count], false)
    }

    fun text(text: CharSequence) {
        if (!focused) return
        var start = 0
        fun flush(end: Int) {
            if (end == start) return
            if (sendText != null) sendText(text.substring(start, end))
            else for (i in start until end) send(4, text[i].code, 0, 0)
        }
        text.forEachIndexed { i, char ->
            if (!char.isISOControl()) return@forEachIndexed
            flush(i)
            start = i + 1
            when (char) {
                '\r' -> chord(28)
                '\n' -> if (i == 0 || text[i - 1] != '\r') chord(28)
                '\t' -> chord(15)
                '\b' -> chord(14)
            }
        }
        flush(text.length)
    }

    fun move(p: Pair<Int, Int>?) {
        if (p != null) send(0, p.first, p.second, 0) else leave()
    }

    fun button(p: Pair<Int, Int>, mask: Int, down: Boolean) {
        if (!focused || (buttons and mask != 0) == down) return
        buttons = if (down) buttons or mask else buttons and mask.inv()
        send(1, p.first, p.second, mask or if (down) 0x8000 else 0)
    }

    fun leave() {
        if (buttons != 0) {
            held.clear()
            send(5, 0, 0, 0)
            buttons = 0
        }
    }

    fun scroll(p: Pair<Int, Int>, units: Int, horizontal: Boolean = false) {
        // Signed 9-bit RDP deltas. Split fast flings on whole detents, never truncate to one event.
        var remaining = units.coerceIn(-120 * 64, 120 * 64)
        while (remaining != 0) {
            val step = remaining.coerceIn(-240, 240)
            send(2, p.first, p.second, (if (horizontal) 0x400 else 0x200) or (step and 511))
            remaining -= step
        }
    }
}

/** Hold only the current IME composition. Committed remote text is never mirrored locally. */
internal class RemoteComposition(private val input: RemoteInput) {
    var pending = ""
    fun finish() = commit(pending)
    fun commit(text: CharSequence) {
        pending = ""
        if (text.isNotEmpty()) input.text(text)
    }

    fun delete(before: Int, after: Int, codePoints: Boolean = false): Boolean {
        if (before < 0 || after < 0) return false
        val available = if (codePoints) pending.codePointCount(0, pending.length) else pending.length
        // An IME can request Int.MAX_VALUE to clear a local editor. Never replay that on a host.
        if (before - available > 128 || after > 128) return false
        val keep = (available - before).coerceAtLeast(0)
        var end = if (codePoints) pending.offsetByCodePoints(0, keep) else keep
        if (end in 1 until pending.length && pending[end].isLowSurrogate()) end--
        pending = pending.substring(0, end)
        repeat((before - available).coerceAtLeast(0)) { input.chord(14) }
        repeat(after) { input.chord(0x153) }
        return true
    }
}

internal class DesktopConnection(view: View, private val input: RemoteInput, private val current: () -> Boolean) :
    BaseInputConnection(view, true) {
    private val composition = RemoteComposition(input)
    private var closed = false
    private fun active() = !closed && input.focused && current()

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active()) return false
        composition.pending = text?.toString().orEmpty()
        return true
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active()) return false
        composition.commit(text ?: "")
        return true
    }

    override fun finishComposingText(): Boolean {
        if (!active()) return false
        composition.finish()
        return true
    }

    // Hardware, the key strip and pointer clicks can change the focused remote field.
    // Retire this connection before emitting so its queued commit cannot type a second copy.
    fun finishForAction(backspace: Boolean): Boolean {
        if (!active() || composition.pending.isEmpty()) return false
        closed = true
        if (backspace) composition.delete(1, 0, codePoints = true)
        composition.finish()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
        active() && composition.delete(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
        active() && composition.delete(beforeLength, afterLength, codePoints = true)

    override fun performEditorAction(actionCode: Int): Boolean {
        if (!finishComposingText()) return false
        input.chord(28)
        return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (!active() || event.localKey) return false
        if (event.action == KeyEvent.ACTION_DOWN && composition.pending.isNotEmpty()) {
            if (event.keyCode == KeyEvent.KEYCODE_DEL) return composition.delete(1, 0, codePoints = true)
            composition.finish()
        }
        return input.routeKey(event, injected = true)
    }

    override fun closeConnection() {
        closed = true
        composition.pending = ""
        super.closeConnection()
    }
}

internal val KeyEvent.localKey get() = keyCode == KeyEvent.KEYCODE_BACK ||
    (isSystem && keyCode != KeyEvent.KEYCODE_TAB && keyCode != KeyEvent.KEYCODE_ESCAPE)

@Suppress("DEPRECATION")
internal fun RemoteInput.routeKey(event: KeyEvent, injected: Boolean = false): Boolean {
    val code = event.keyCode
    if (!focused || event.localKey) return false
    if (event.action == KeyEvent.ACTION_MULTIPLE) {
        text(event.characters ?: return false)
        return true
    }
    val down = event.action == KeyEvent.ACTION_DOWN
    val scan = rdpScanCode(code, event.scanCode)
    if (scan == 0) {
        if (down && event.repeatCount == 0) {
            val scalar = event.unicodeChar
            if (scalar > 0 && Character.isValidCodePoint(scalar)) text(String(Character.toChars(scalar)))
        }
    } else if (!injected) {
        key(scan, down, event.repeatCount > 0, event.downTime)
    } else if (down) {
        chord(if (event.isCtrlPressed) 29 else 0, if (event.isAltPressed) 56 else 0,
            if (event.isShiftPressed) 42 else 0, if (event.isMetaPressed) 0x15b else 0, scan)
    }
    return true
}

private val letters = intArrayOf(30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44)
private val keypad = intArrayOf(82,79,80,81,75,76,77,71,72,73)

// Windows set 1. Android's Linux scan codes differ for extended keys and the number pad.
internal fun rdpScanCode(code: Int, hardware: Int): Int = when (code) {
    KeyEvent.KEYCODE_DPAD_UP -> 0x148
    KeyEvent.KEYCODE_DPAD_DOWN -> 0x150
    KeyEvent.KEYCODE_DPAD_LEFT -> 0x14b
    KeyEvent.KEYCODE_DPAD_RIGHT -> 0x14d
    KeyEvent.KEYCODE_MOVE_HOME -> 0x147
    KeyEvent.KEYCODE_MOVE_END -> 0x14f
    KeyEvent.KEYCODE_PAGE_UP -> 0x149
    KeyEvent.KEYCODE_PAGE_DOWN -> 0x151
    KeyEvent.KEYCODE_INSERT -> 0x152
    KeyEvent.KEYCODE_FORWARD_DEL -> 0x153
    KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x11c
    KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x135
    KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 55
    KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 74
    KeyEvent.KEYCODE_NUMPAD_ADD -> 78
    KeyEvent.KEYCODE_NUMPAD_DOT -> 83
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keypad[code - KeyEvent.KEYCODE_NUMPAD_0]
    KeyEvent.KEYCODE_CTRL_LEFT -> 29
    KeyEvent.KEYCODE_CTRL_RIGHT -> 0x11d
    KeyEvent.KEYCODE_ALT_LEFT -> 56
    KeyEvent.KEYCODE_ALT_RIGHT -> 0x138
    KeyEvent.KEYCODE_META_LEFT -> 0x15b
    KeyEvent.KEYCODE_META_RIGHT -> 0x15c
    KeyEvent.KEYCODE_SHIFT_LEFT -> 42
    KeyEvent.KEYCODE_SHIFT_RIGHT -> 54
    KeyEvent.KEYCODE_CAPS_LOCK -> 58
    KeyEvent.KEYCODE_NUM_LOCK -> 69
    KeyEvent.KEYCODE_SCROLL_LOCK -> 70
    KeyEvent.KEYCODE_SYSRQ -> 0x137
    KeyEvent.KEYCODE_ENTER -> 28
    KeyEvent.KEYCODE_SPACE -> 57
    KeyEvent.KEYCODE_TAB -> 15
    KeyEvent.KEYCODE_ESCAPE -> 1
    KeyEvent.KEYCODE_DEL -> 14
    KeyEvent.KEYCODE_MINUS -> 12
    KeyEvent.KEYCODE_EQUALS -> 13
    KeyEvent.KEYCODE_LEFT_BRACKET -> 26
    KeyEvent.KEYCODE_RIGHT_BRACKET -> 27
    KeyEvent.KEYCODE_SEMICOLON -> 39
    KeyEvent.KEYCODE_APOSTROPHE -> 40
    KeyEvent.KEYCODE_GRAVE -> 41
    KeyEvent.KEYCODE_BACKSLASH -> 43
    KeyEvent.KEYCODE_COMMA -> 51
    KeyEvent.KEYCODE_PERIOD -> 52
    KeyEvent.KEYCODE_SLASH -> 53
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> letters[code - KeyEvent.KEYCODE_A]
    in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_1 + 2
    KeyEvent.KEYCODE_0 -> 11
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F10 -> code - KeyEvent.KEYCODE_F1 + 59
    KeyEvent.KEYCODE_F11 -> 87
    KeyEvent.KEYCODE_F12 -> 88
    else -> hardware.takeIf { it in 1..88 } ?: 0
}
