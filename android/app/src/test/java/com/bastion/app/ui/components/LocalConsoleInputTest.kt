package com.bastion.app.ui.components

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalConsoleInputTest {
    private val console = LocalConsoleInput()
    private val sent = mutableListOf<String>()
    private val echo = StringBuilder()
    private suspend fun type(input: String) =
        console.send(input, listOf("date", "help"), { echo.append(it) }, sent::add)

    @Test fun waitsPerTabAndNeverLetsQueuedTypingPassAnUnfinishedCommand() = runBlocking {
        val console = LocalConsoleInput()
        val slow = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            console.send("hosts\r\n", emptyList(), events::add) { command ->
                assertEquals("hosts", command)
                slow.await()
                events.add("reply")
            }
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            console.send("help", emptyList(), events::add) { fail("Unsubmitted line") }
        }
        assertEquals(listOf("hosts\r\n"), events)
        assertNull(console.line)
        val other = LocalConsoleInput()
        other.send("hello", emptyList(), {}) { fail() }
        assertEquals("hello", other.line)
        slow.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf("hosts\r\n", "reply", "help"), events)
        assertEquals("help", console.line)
    }

    @Test fun closingDiscardsQueuedInputIncludingTheRestOfAPaste() = runBlocking {
        val console = LocalConsoleInput()
        val submitted = mutableListOf<String>()
        console.send("first\nsecond\n", emptyList(), {}) {
            submitted.add(it)
            console.close()
        }
        console.send("third\n", emptyList(), { fail() }) { fail() }
        assertEquals(listOf("first"), submitted)
        assertNull(console.line)
    }

    @Test fun editingAndHistoryKeepCodePointsAndUnsentDraftsIntact() = runBlocking {
        type("echo \uD83C\uDF12\u007fok")
        type("\u001b[A")
        assertEquals("date", console.line)
        type("\u001b[A")
        assertEquals("help", console.line)
        repeat(3) { type("\u001b[B") }
        assertEquals("echo ok", console.line)
        type("\rfoo\u0015help\rbar\u0003")
        assertEquals(listOf("echo ok", "help"), sent)
        assertEquals("", console.line)
    }

    @Test fun editsInsideUnicodeTextAndOnlyCompletesAtTheEnd() = runBlocking {
        type("a😀界\u001b[D")
        assertNull(console.line)
        assertEquals("a😀界\u001b[15G", echo.toString())
        type("\bç\u001b[3~")
        assertEquals("aç", console.line)
        type("🌙\u001b[D\u001b[3~")
        assertEquals("aç", console.line)
        type("\u001b[H\u007f\u001b[CΩ\u001b[F\u001b[3~\r")
        assertEquals(listOf("aΩç"), sent)
    }

    @Test fun controlEditsKeepTheOtherSideAndCancelRestartsAtThePrompt() = runBlocking {
        type("abCD\u001b[D\u001b[D\u0015")
        assertNull(console.line)
        type("x\u000b")
        assertEquals("x", console.line)
        type("\u0001word \u0005!\r\nbad\u0001\u0003")
        assertEquals(listOf("word x!"), sent)
        assertTrue(echo.endsWith("^C\r\n" + LocalConsoleInput.PROMPT))
        assertEquals("", console.line)
    }

    @Test fun historyRoundTripRestoresTheDraftCaret() = runBlocking {
        type("hepl\u001b[D\u001b[D")
        type("\u001b[A\u001b[H\u001b[A")
        assertEquals("help", console.line)
        type("\u001b[B\u001b[B")
        assertNull(console.line)
        type("l\u001b[C\u001b[3~")
        assertEquals("help", console.line)
    }

    @Test fun unsupportedTerminalKeysNeverBecomeCommandText() = runBlocking {
        type("ec\u001b[1;5D\u001b[Z\u001b[15~\u001bOP\u001b[[A")
        type("\u001b")
        type("ho ok\u001b[6~\r")
        assertEquals(listOf("echo ok"), sent)
        assertEquals("echo ok\r\n", echo.toString())
    }

    @Test fun exactWrapEditsThePreviousRowAndEnterAdvancesOnlyOnce() = runBlocking {
        console.columns = 24
        type("0123456789ab")
        type("\u001b[D\u001b[3~X\r")
        assertEquals(listOf("0123456789aX"), sent)
        assertEquals("0123456789ab\r\n\u001b[1A\u001b[24G\u001b[JX\r\n", echo.toString())
    }

    @Test fun resizingRedrawsFromTheOldRowBeforeEditing() = runBlocking {
        console.columns = 24
        type("0123456789abcd")
        console.columns = 32
        type("\u001b[D\u000b")
        assertEquals("0123456789abc", console.line)
        assertTrue(echo.endsWith("\u001b[1A\u001b[13G\u001b[J0123456789abcd\u001b[26G\u001b[J"))
    }
}
