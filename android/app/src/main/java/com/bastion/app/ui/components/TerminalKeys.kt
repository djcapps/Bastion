package com.bastion.app.ui.components

/** ConPTY maps BS (0x08) to Ctrl+Backspace. DEL is ordinary Backspace on both PTYs. */
internal object TerminalKeys {
    const val BACKSPACE: Byte = 0x7F

    fun arrow(direction: Char, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false): ByteArray {
        require(direction in 'A'..'D')
        val modifier = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val params = if (modifier == 1) "" else "1;$modifier"
        return "\u001b[$params$direction".toByteArray()
    }

    /** Preserve the common prefix so accepting an ordinary suggestion only appends text. */
    fun replaceSuffix(suffix: String, replacement: String): ByteArray {
        val same = suffix.commonPrefixWith(replacement).length
        val erase = suffix.codePointCount(same, suffix.length)
        return ByteArray(erase) { BACKSPACE } + replacement.substring(same).toByteArray()
    }
}
