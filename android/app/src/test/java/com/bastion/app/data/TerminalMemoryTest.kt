package com.bastion.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class TerminalMemoryTest {
    @get:Rule val temp = TemporaryFolder()
    // JVM fixture substitutes a disposable AES key for Android Keystore.
    private val cipher = object : StateCipher {
        val key = KeyGenerator.getInstance("AES").generateKey()
        override fun seal(plain: String): String {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key)
            return Base64.getEncoder().encodeToString(c.iv + c.doFinal(plain.toByteArray()))
        }
        override fun open(sealed: String): String {
            val bytes = Base64.getDecoder().decode(sealed)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            return c.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
        }
    }
    private val tab = TerminalTab(termId = 99553366778899123, kind = SessionKind.AGENT, title = "QA", hostId = "a", memoryDays = 1)
    private val now = System.currentTimeMillis()
    private val output = listOf("PS C:\\QA> echo test", "test", "λ")

    @Test fun restartPreservesEncryptedTextAndEmptyGridDoesNotEraseIt() {
        val memory = TerminalMemory(temp.root, cipher)
        memory.save(tab, output, now)
        memory.save(tab, listOf("", "  "), now + 5)
        assertFalse(temp.root.listFiles()!!.single().readText().contains("echo test"))
        val restarted = TerminalMemory(temp.root, cipher)
        assertEquals(output, restarted.load(tab, now + 10)?.lines)
        assertThrows(IllegalStateException::class.java) { restarted.load(tab.copy(hostId = "b"), now) }
        assertNull(restarted.load(tab.copy(termId = 7), now))
    }

    @Test fun optOutExpirationAndRemovalEraseOutput() {
        val memory = TerminalMemory(temp.root, cipher)
        memory.save(tab.copy(memoryDays = 0), output, now)
        assertNull(memory.load(tab, now))
        memory.save(tab, output, now)
        assertNull(memory.load(tab, now + 86_400_000L))
        assertTrue(temp.root.listFiles()!!.isEmpty())
        memory.save(tab, output, now)
        memory.prune(emptyList(), now)
        assertNull(memory.load(tab, now))
        memory.save(tab, output, now)
        memory.erase(tab.termId)
        assertNull(memory.load(tab, now))
    }

    @Test fun commandsSurviveAHostScreenClearWithoutRepeating() {
        val memory = TerminalMemory(temp.root, cipher)
        memory.save(tab, output, now)
        memory.save(tab, listOf("PS C:\\QA> whoami", "QA"), now + 1000L)
        val later = memory.load(tab, now + 2000L)!!
        assertEquals(listOf("whoami", "echo test"), later.commands())
        assertFalse(later.lines.contains("test"))
    }

    @Test fun lastScreenIsDistinctFromFullScrollbackEvenAfterTrimming() {
        val memory = TerminalMemory(temp.root, cipher)
        memory.save(tab, listOf("", "earlier", "", "latest", "prompt", "", ""), now, first = 3)
        val saved = memory.load(tab, now)!!
        assertEquals(listOf("latest", "prompt"), saved.lastScreen())
        assertEquals(listOf("earlier", "", "latest", "prompt"), saved.lines)
    }

    @Test fun corruptArchiveFailsClosed() {
        val memory = TerminalMemory(temp.root, cipher)
        memory.save(tab, output, now)
        temp.root.listFiles()!!.single().writeText("unsealed plain text")
        assertTrue(runCatching { memory.load(tab, now) }.isFailure)
    }

    @Test fun promptsAreDistinctInReverseOrderAndOutputIsBounded() {
        val lines = output + listOf("PS C:\\QA> whoami", "QA", "PS C:\\QA> echo test", "Password:", "PS C:\\QA>")
        assertEquals(listOf("echo test", "whoami"), Transcript(now, lines).commands())
        val tail = TerminalMemory.bounded(List(4000) { "X".repeat(239) } + "last")
        assertEquals("last", tail.last())
        assertTrue(tail.sumOf { it.length + 1 } <= 256 * 1024)
    }

    @Test fun pickersUseFixedCommandsOnSupportedHostsOnly() {
        val snap = HostSnapshotData.fromJson(JSONObject("""{"shells":[{"id":"powershell"}],"harnesses":[{"id":"codex","kind":"cli","command":"untrusted"}]}"""))
        assertTrue(Recovery.CODEX.available(snap))
        assertFalse(Recovery.CLAUDE.available(snap))
        assertFalse(Recovery.SHELL.available(null))
        assertEquals("codex resume --all", Recovery.CODEX.command)
        assertEquals("claude --resume", Recovery.CLAUDE.command)
    }

    @Test fun newTabsKeepShellAndRequireOptInForSaving() {
        val fresh = TerminalTab(termId = 1, kind = SessionKind.AGENT, title = "QA")
        assertEquals("Until closed", holdLabel(fresh.holdHours))
        assertEquals(0, fresh.memoryDays)
        assertNull(fresh.confirmedHours)
    }
}
