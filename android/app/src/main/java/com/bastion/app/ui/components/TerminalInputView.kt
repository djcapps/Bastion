package com.bastion.app.ui.components

import android.content.Context
import android.graphics.Rect
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/** Raw terminal input. The separate Write editor owns IME composition and word predictions. */
class TerminalInputView(context: Context) : View(context) {
    var onShortcut: ((KeyEvent) -> Boolean)? = null
    var onPasteText: ((String) -> Unit)? = null
    var onPasteClipboard: (() -> Unit)? = null
    var onCommitText: ((String) -> Unit)? = null
    var onBackspace: (() -> Unit)? = null
    var onEnter: (() -> Unit)? = null
    var onTab: (() -> Unit)? = null
    var onEscape: (() -> Unit)? = null
    var onArrow: ((direction: Char, ctrl: Boolean, alt: Boolean, shift: Boolean) -> Unit)? = null
    private var generation = 0L
    private val active get() = isFocused && hasWindowFocus() && isEnabled && isShown

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
    }

    override fun onCheckIsTextEditor(): Boolean = true

    fun focusAndShowKeyboard() {
        if (!isShown || !isEnabled || !requestFocus()) return
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, old: Rect?) {
        if (!gain) generation++
        super.onFocusChanged(gain, direction, old)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) generation++
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        generation++
        super.onDetachedFromWindow()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // TYPE_NULL puts Android IMEs into raw keystroke mode (no word buffer, no whole-word backspace, no auto-cap)
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_ACTION_NONE
        val token = ++generation
        return Connection(this) { token == generation && active }
    }

    internal class Connection(private val terminal: TerminalInputView, private val current: () -> Boolean) :
        BaseInputConnection(terminal, true) {
        private var pending = ""
        private var closed = false
        private fun active() = !closed && current()

        override fun performContextMenuAction(id: Int): Boolean {
            if (!active() || (id != android.R.id.paste && id != android.R.id.pasteAsPlainText)) return false
            terminal.onPasteClipboard?.invoke()
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!active()) return false
            pending = text?.toString().orEmpty()
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!active()) return false
            pending = ""
            terminal.emitString(text?.toString().orEmpty())
            return true
        }

        override fun finishComposingText() = commitText(pending, 1)

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (!active() || beforeLength < 0 || afterLength < 0) return false
            // Raw terminal backspace always removes one character, even on word-delete requests.
            if (beforeLength > 0) {
                if (pending.isEmpty()) terminal.onBackspace?.invoke()
                else pending = pending.substring(0, pending.offsetByCodePoints(pending.length, -1))
            }
            if (beforeLength == 0 && afterLength > 0) terminal.onCommitText?.invoke("\u001b[3~")
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
            deleteSurroundingText(beforeLength, afterLength)

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (!active() || event.keyCode == KeyEvent.KEYCODE_BACK) return false
            if (event.action != KeyEvent.ACTION_DOWN) return event.action == KeyEvent.ACTION_UP
            if (pending.isNotEmpty()) {
                if (event.keyCode == KeyEvent.KEYCODE_DEL) return deleteSurroundingText(1, 0)
                val preview = pending.length > 1 && ('\n' in pending || '\r' in pending)
                finishComposingText()
                if (preview || !active()) return true
            }
            // BaseInputConnection would post this to the window, possibly after focus has changed.
            return terminal.handleKeyDown(event)
        }

        override fun closeConnection() {
            closed = true
            pending = ""
            super.closeConnection()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (active && handleKeyDown(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    private fun emitString(s: String) {
        if (s.isEmpty()) return
        if (s.length > 1) {
            onPasteText?.invoke(s)
            return
        }
        when (s[0]) {
            '\n', '\r' -> onEnter?.invoke()
            '\t' -> onTab?.invoke()
            '\b', '\u007F' -> onBackspace?.invoke()
            else -> onCommitText?.invoke(s)
        }
    }

    private fun handleKeyDown(event: KeyEvent): Boolean {
        if (onShortcut?.invoke(event) == true) return true
        if (event.keyCode == KeyEvent.KEYCODE_V && event.isCtrlPressed && event.isShiftPressed) {
            onPasteClipboard?.invoke()
            return true
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                onBackspace?.invoke()
                true
            }
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_FORWARD_DEL -> {
                val key = when (event.keyCode) {
                    KeyEvent.KEYCODE_MOVE_HOME -> "H"
                    KeyEvent.KEYCODE_MOVE_END -> "F"
                    else -> "3~"
                }
                onCommitText?.invoke("\u001b[$key")
                true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                onEnter?.invoke()
                true
            }
            KeyEvent.KEYCODE_TAB -> {
                onTab?.invoke()
                true
            }
            KeyEvent.KEYCODE_ESCAPE -> {
                onEscape?.invoke()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                onArrow?.invoke('A', event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                onArrow?.invoke('B', event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                onArrow?.invoke('C', event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onArrow?.invoke('D', event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
                true
            }
            else -> {
                if (event.isSystem) return false
                val uni = if (event.isCtrlPressed && !event.isAltPressed &&
                    event.keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
                    event.keyCode - KeyEvent.KEYCODE_A + 1
                } else event.unicodeChar
                if (uni <= 0 || !Character.isValidCodePoint(uni)) return false
                onCommitText?.invoke(String(Character.toChars(uni)))
                true
            }
        }
    }
}
