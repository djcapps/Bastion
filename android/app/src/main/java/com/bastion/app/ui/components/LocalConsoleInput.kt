package com.bastion.app.ui.components

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One input stream per phone console. A slow diagnostic suspends only this stream. */
internal class LocalConsoleInput {
    private val stream = Mutex()
    private val buffer = StringBuilder()
    private var closed = false
    private var cursor = 0
    private var position = -1
    private var draft = ""
    private var draftCursor = 0
    var columns = 96
        set(value) { field = value.coerceAtLeast(10) }
    private var drawnColumns = columns

    // Completion replaces a suffix with backspaces. It is only safe at the end.
    val line: String? get() = if (closed || stream.isLocked || cursor != buffer.length) null else buffer.toString()

    fun close() { closed = true }

    suspend fun send(
        input: String, history: List<String>, echo: (String) -> Unit,
        execute: suspend (String) -> Unit
    ) = stream.withLock {
        if (closed) return@withLock
        val output = StringBuilder()
        fun flush() {
            if (output.isNotEmpty()) {
                echo(output.toString())
                output.clear()
            }
        }
        // The native VT uses one cell per Unicode scalar. Buffer offsets are UTF-16.
        fun cell(index: Int) = PROMPT_CELLS + buffer.codePointCount(0, index)
        fun place(from: Int, to: Int) {
            if (from == to && columns == drawnColumns) return
            val rows = to / columns - from / drawnColumns
            if (rows != 0) output.append("\u001b[").append(kotlin.math.abs(rows)).append(if (rows < 0) 'A' else 'B')
            output.append("\u001b[").append(to % columns + 1).append('G')
            drawnColumns = columns
        }
        fun move(to: Int) {
            if (cursor == to) return
            place(cell(cursor), cell(to))
            cursor = to
        }
        fun draw(start: Int) {
            if (start == buffer.length) return
            output.append(buffer, start, buffer.length)
            val end = cell(buffer.length)
            // Printing the last cell leaves the VT in pending wrap until the next printable character.
            if (end % columns == 0) output.append("\r\n")
            if (cursor != buffer.length) place(end, cell(cursor))
        }
        fun edit(start: Int, end: Int, text: String = "") {
            move(start)
            if (end > start) output.append("\u001b[J")
            buffer.replace(start, end, text)
            cursor = start + text.length
            draw(start)
        }
        fun recall(delta: Int) {
            val next = (position + delta).coerceIn(-1, history.lastIndex)
            if (position == next) return
            if (position == -1) {
                draft = buffer.toString()
                draftCursor = cursor
            }
            position = next
            edit(0, buffer.length, history.getOrNull(next)?.filterNot(Char::isISOControl) ?: draft)
            if (next == -1) move(draftCursor)
        }
        fun reset() {
            buffer.clear()
            cursor = 0
            position = -1
            draft = ""
        }
        if (drawnColumns != columns) {
            if (buffer.isNotEmpty()) {
                place(cell(cursor), PROMPT_CELLS)
                output.append("\u001b[J")
                draw(0)
            } else drawnColumns = columns
        }
        for (part in tokens.findAll(input)) {
            when (val key = part.value) {
                "\r", "\n", "\r\n" -> {
                    move(buffer.length)
                    if (cell(cursor) % columns != 0) output.append("\r\n")
                    flush()
                    val command = buffer.toString()
                    reset()
                    execute(command)
                    if (closed) return@withLock
                    drawnColumns = columns
                }
                "\u001b[A", "\u001bOA" -> recall(1)
                "\u001b[B", "\u001bOB" -> recall(-1)
                "\u001b[D", "\u001bOD" -> if (cursor > 0) move(buffer.offsetByCodePoints(cursor, -1))
                "\u001b[C", "\u001bOC" -> if (cursor < buffer.length) move(buffer.offsetByCodePoints(cursor, 1))
                "\u0001", "\u001b[H", "\u001bOH", "\u001b[1~", "\u001b[7~" -> move(0)
                "\u0005", "\u001b[F", "\u001bOF", "\u001b[4~", "\u001b[8~" -> move(buffer.length)
                "\u001b[3~" -> if (cursor < buffer.length) edit(cursor, buffer.offsetByCodePoints(cursor, 1))
                "\u007f", "\b" -> if (cursor > 0) edit(buffer.offsetByCodePoints(cursor, -1), cursor)
                "\u0015" -> if (cursor > 0) edit(0, cursor)
                "\u000b" -> if (cursor < buffer.length) edit(cursor, buffer.length)
                "\u0003" -> {
                    move(buffer.length)
                    output.append("^C\r\n").append(PROMPT)
                    reset()
                }
                else -> if (!key[0].isISOControl()) edit(cursor, cursor, key)
            }
        }
        flush()
    }

    companion object {
        // Consume complete CSI and SS3 keys, including unsupported keys, before printable runs.
        private val tokens = Regex("""\u001b(?:\[\[[A-E]|[\[O][0-?]*[ -/]*[@-~]?|[^\p{Cc}])?|\r\n|\p{Cc}|[^\p{Cc}]+""")
        private const val PROMPT_CELLS = 12
        const val PROMPT = "\u001B[1;38;2;154;150;214mbastion\u001B[0m \u001B[38;2;154;159;165m~\u001B[0m \u001B[1;38;2;103;197;135m>\u001B[0m "
    }
}
