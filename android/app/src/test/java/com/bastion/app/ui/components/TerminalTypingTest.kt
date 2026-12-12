package com.bastion.app.ui.components

import com.bastion.app.data.SessionKind
import com.bastion.app.data.SessionState
import com.bastion.app.data.TerminalTab
import org.junit.Assert.*
import org.junit.Test

class TerminalTypingTest {
    private val remote = TerminalTab(termId = 2, title = "Test shell", kind = SessionKind.AGENT,
        shellId = "powershell", connId = 8)
    private val line = CommandLine(remote, "Get-Pr", revision = 3)

    @Test fun conptyBackspaceIsDelAndCompletionUsesItToo() {
        assertEquals(127, TerminalKeys.BACKSPACE.toInt())
        assertArrayEquals(byteArrayOf(127), TerminalKeys.replaceSuffix("bastion", "bastio"))
        assertArrayEquals(byteArrayOf(127, 127, 97), TerminalKeys.replaceSuffix("b😺z", "ba"))
        assertArrayEquals("llo".toByteArray(), TerminalKeys.replaceSuffix("he", "hello"))
    }

    @Test fun modifiedArrowsCarryModifiersInOneSequence() {
        assertEquals("\u001b[A", String(TerminalKeys.arrow('A')))
        assertEquals("\u001b[1;3A", String(TerminalKeys.arrow('A', alt = true)))
        assertEquals("\u001b[1;5D", String(TerminalKeys.arrow('D', ctrl = true)))
        assertEquals("\u001b[1;7C", String(TerminalKeys.arrow('C', ctrl = true, alt = true)))
        assertEquals("\u001b[1;2B", String(TerminalKeys.arrow('B', shift = true)))
    }

    @Test fun hintsOnlyAppendAndNeverSubmit() {
        val hints = CommandHints.remote(line)!!
        val item = hints.items.single { it.displayText == "Get-Process" }
        assertEquals("ocess", String(hints.accept(line, item)!!))
        val lower = line.copy(text = "get-pr")
        val lowerHints = CommandHints.remote(lower)!!
        assertEquals("ocess", String(lowerHints.accept(lower, lowerHints.items.first())!!))
        val git = line.copy(text = "git ", tab = remote.copy(shellId = "bash"))
        val gitHints = CommandHints.remote(git)!!
        assertEquals("status", String(gitHints.accept(git, gitHints.items.first())!!))
    }

    @Test fun discardStaleItemsAcrossEditsAndReconnects() {
        val hints = CommandHints.remote(line)!!
        val item = hints.items.first()
        assertNull(hints.accept(line.copy(revision = 5), item))
        assertNull(hints.accept(line.copy(text = "Get-Pro"), item))
        assertNull(hints.accept(line.copy(tab = remote.copy(termId = 9)), item))
        assertNull(hints.accept(line.copy(tab = remote.copy(connId = 19)), item))
        assertNull(hints.accept(line.copy(tab = remote.copy(state = SessionState.DETACHED)), item))
        assertNull(hints.accept(line, item.copy()))
    }

    @Test fun predictionsRequireAShellAndKnownPrefix() {
        assertEquals("Get-Pr", CommandHints.afterPrompt("PS C:\\work> Get-Pr"))
        assertEquals("dir", CommandHints.afterPrompt("C:\\work>dir"))
        assertEquals("ls ", CommandHints.afterPrompt("user@box:~$ ls "))
        assertNull(CommandHints.afterPrompt("Password: "))
        assertNull(CommandHints.remote(line.copy(tab = remote.copy(isHarness = true))))
        assertNull(CommandHints.remote(line.copy(text = "g")))
        assertNull(CommandHints.remote(line.copy(text = "echo private")))
        assertNull(CommandHints.remote(line.copy(text = "GET-PR",tab = remote.copy(shellId = "bash"))))
    }

    @Test fun completionHonorsUtf8BoundariesAndRejectsControls() {
        val local = CommandLine(remote.copy(kind = SessionKind.LOCAL), "é he", 0)
        val json = """{"replace_start":3,"items":[{"insert_text":"help ","display_text":"help"},{"insert_text":"run\r"},{"insert_text":"\u001b[A"}]}"""
        val hints = CommandHints.fromJson(local, json, automatic = true)!!
        assertEquals("lp ", String(hints.accept(local, hints.items.single())!!))
        assertNull(CommandHints.fromJson(local, json.replace(":3", ":1")))
        assertNull(CommandHints.fromJson(local, json.replace(":3", ":99")))
        assertNull(CommandHints.fromJson(local, "{}"))
    }
}
