package com.bastion.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalPasteTest {
    @Test fun normalizesLineEndingsIncludingTrailingReturn() {
        val preview = pasteText("echo α\r\necho β\r")
        assertEquals("echo α\necho β\n", preview)
        assertEquals("echo α\recho β\r", encodePaste(preview, false).toString(Charsets.UTF_8))
    }

    @Test fun bracketedPasteIsOneTextOperation() {
        val preview = pasteText("one\t\ntwo\u001b[201~three\u0003")
        assertEquals("one\t\ntwo[201~three", preview)
        assertEquals("\u001b[200~one\t\rtwo[201~three\u001b[201~", encodePaste(preview, true).toString(Charsets.UTF_8))
    }
}
