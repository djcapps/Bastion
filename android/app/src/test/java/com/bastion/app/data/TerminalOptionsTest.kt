package com.bastion.app.data

import org.junit.Assert.*
import org.junit.Test

class TerminalOptionsTest {
    private val ps = TerminalTab(termId = 1L, title = "Test:PowerShell", hostId = "host-a",
        connId = 31L, shellId = "powershell", kind = SessionKind.AGENT)
    private val shells = listOf(ShellOption("powershell", "PowerShell", "pwsh"))

    @Test fun newTabRequiresMatchingLiveShell() {
        assertTrue(ps.canOpenShell("host-a", 31L, shells))
        assertTrue(ps.copy(isHarness = true, picker = "Codex").canOpenShell("host-a", 31L, shells))
        assertFalse(ps.canOpenShell("host-b", 31L, shells))
        assertFalse(ps.canOpenShell("host-a", 32L, shells))
        assertFalse(ps.canOpenShell("host-a", null, shells))
        assertFalse(ps.canOpenShell("host-a", 31L, null))
        assertFalse(ps.copy(shellId = "cmd").canOpenShell("host-a", 31L, shells))
        assertFalse(ps.copy(closePending = true).canOpenShell("host-a", 31L, shells))
        SessionState.entries.filterNot { it == SessionState.ATTACHED }.forEach {
            assertFalse(ps.copy(state = it).canOpenShell("host-a", 31L, shells))
        }
    }

    @Test fun duplicateTitlesGetNumbersAndCustomNamesWin() {
        val named = ps.copy(termId = 2L, nickname = "Build")
        val second = ps.copy(termId = 3L)
        val all = listOf(ps, named, second)
        assertEquals(ps.title, ps.tabLabel(all))
        assertEquals("Build", named.tabLabel(all))
        assertEquals("Test:PowerShell · 2", second.tabLabel(all))
        assertEquals(ps.title, second.tabLabel(listOf(named, second)))
    }

    @Test fun keepsUserShortcutOrderWithoutDuplicates() {
        assertEquals(listOf(Shortcut.CtrlA, Shortcut.AltDown, Shortcut.ReverseTab, Shortcut.WordLeft),
            Shortcut.restore("CtrlA,AltDown,Removed,CtrlA,ReverseTab,WordLeft,CtrlE"))
        assertTrue(Shortcut.restore("").isEmpty())
    }

    @Test fun pinnedShortcutsCannotSubmitCommands() {
        assertEquals("\u001b[1;3B", Shortcut.AltDown.sequence)
        assertEquals("\u001b[1;5C", Shortcut.WordRight.sequence)
        assertTrue(Shortcut.entries.all { it.sequence.isNotEmpty() && '\r' !in it.sequence && '\n' !in it.sequence })
    }

    @Test fun tabNamesAreSingleLineAndKeepWholeCharacters() {
        assertEquals("Build", cleanTabName("  B\u202eui\nld\t"))
        assertEquals("x".repeat(27) + "🚀", cleanTabName("x".repeat(27) + "🚀abc"))
        assertEquals("", cleanTabName("\n  "))
    }

    @Test fun supportsOldAndUnknownTabColors() {
        assertEquals(TabMarker.Default, TabMarker.parse(""))
        assertEquals(TabMarker.Default, TabMarker.parse("Unknown"))
        TabMarker.entries.forEach { assertEquals(it, TabMarker.parse(it.name)) }
    }

    @Test fun readerSeparatesRedrawsWithoutDroppingHistory() {
        val view = conversationView(listOf("", "first", "second", "first", "second", "  "), 3)
        assertEquals(listOf("first", "second", "first", "second"), view.rows)
        assertEquals(2, view.liveStart)
        assertNull(conversationView(listOf(" ", "visible", " "), 0).liveStart)
        assertTrue(conversationView(listOf("", "  "), 1).rows.isEmpty())
    }

    @Test fun dictationAppendsPlainWordsAndKeepsTheDraft() {
        assertEquals("first line\nmore text", appendSpeech("first line\n", " more\ntext "))
        assertEquals("keep this", appendSpeech("keep", "this"))
        assertEquals("first", appendSpeech("", "first"))
        assertEquals("draft", appendSpeech("draft", "\t\r\n"))
        assertEquals("a b", appendSpeech("a", "\u001bb"))
    }
}
