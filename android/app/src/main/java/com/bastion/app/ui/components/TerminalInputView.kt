package com.bastion.app.ui.components

import android.content.Context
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

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    fun focusAndShowKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // TYPE_NULL puts Android IMEs into raw keystroke mode (no word buffer, no whole-word backspace, no auto-cap)
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE

        return object : BaseInputConnection(this, true) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""

            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""

            override fun getSelectedText(flags: Int): CharSequence? = null

            override fun performContextMenuAction(id: Int): Boolean {
                if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
                    onPasteClipboard?.invoke()
                    return true
                }
                return super.performContextMenuAction(id)
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val s = text?.toString() ?: ""
                emitString(s)
                return true
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val s = text?.toString() ?: ""
                if (s.isNotEmpty()) {
                    emitString(s)
                    finishComposingText()
                }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                // Strictly one character per Backspace press — never let an IME erase an entire word
                if (beforeLength > 0) {
                    onBackspace?.invoke()
                }
                return true
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0) {
                    onBackspace?.invoke()
                }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (handleKeyDown(event)) return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleKeyDown(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    private fun emitString(s: String) {
        if (s.isEmpty()) return
        if (s.length > 1) {
            onPasteText?.invoke(s)
            return
        }
        for (ch in s) {
            when (ch) {
                '\n', '\r' -> onEnter?.invoke()
                '\t' -> onTab?.invoke()
                '\b', '\u007F' -> onBackspace?.invoke()
                else -> onCommitText?.invoke(ch.toString())
            }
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
                val uni = event.unicodeChar
                if (uni != 0 && !event.isSystem) {
                    if (event.isCtrlPressed && uni in 'a'.code..'z'.code) {
                        onCommitText?.invoke((uni - 'a'.code + 1).toChar().toString())
                    } else if (event.isCtrlPressed && uni in 'A'.code..'Z'.code) {
                        onCommitText?.invoke((uni - 'A'.code + 1).toChar().toString())
                    } else {
                        onCommitText?.invoke(String(Character.toChars(uni)))
                    }
                    true
                } else {
                    false
                }
            }
        }
    }
}
