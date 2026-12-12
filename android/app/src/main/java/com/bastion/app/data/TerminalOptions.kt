package com.bastion.app.data

/** A stale connection or missing shell must never silently open a different workstation. */
internal fun TerminalTab.canOpenShell(host: String, connection: Long?, shells: List<ShellOption>?): Boolean =
    kind == SessionKind.AGENT && !closePending && state == SessionState.ATTACHED &&
        hostId == host && connId == connection && shells?.any { it.id == shellId } == true

internal fun TerminalTab.tabLabel(tabs: List<TerminalTab>): String {
    if (nickname.isNotBlank()) return nickname
    val earlier = tabs.takeWhile { it.termId != termId }.count { it.title == title && it.nickname.isBlank() }
    return if (earlier == 0) title else "$title · ${earlier + 1}"
}

enum class TabMarker(val ink: Long) {
    Default(0xFF8E959E), Sky(0xFF59BFF8), Mint(0xFF65D5A0), Amber(0xFFF5B553),
    Rose(0xFFF77D94), Iris(0xFFB49AFA);

    companion object {
        fun parse(value: String) = entries.find { it.name == value } ?: Default
    }
}

internal fun cleanTabName(raw: String): String {
    val value = raw.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.trim()
    return value.take(value.offsetByCodePoints(0, value.codePointCount(0, value.length).coerceAtMost(28)))
}

internal enum class Shortcut(val label: String, val sequence: String) {
    CopyLineStart("Home", "\u001b[H"), LineEnd("End", "\u001b[F"),
    PageUp("PgUp", "\u001b[5~"), PageDown("PgDn", "\u001b[6~"),
    ReverseTab("Shift Tab", "\u001b[Z"), WordLeft("Ctrl ←", "\u001b[1;5D"),
    WordRight("Ctrl →", "\u001b[1;5C"), AltDown("Alt ↓", "\u001b[1;3B"),
    CtrlA("Ctrl A", "\u0001"), CtrlE("Ctrl E", "\u0005"), CtrlL("Ctrl L", "\u000c"),
    CtrlR("Ctrl R", "\u0012"), CtrlU("Ctrl U", "\u0015"), Esc("Esc", "\u001b");

    companion object {
        const val LIMIT = 4
        fun restore(value: String) = value.split(',').mapNotNull { raw -> entries.find { it.name == raw } }
            .distinct().take(LIMIT)
    }
}

/** Keep scrollback available. Some hosts redraw earlier lines on resize or reattach. */
internal data class ConversationView(val rows: List<String>, val liveStart: Int?)

internal fun conversationView(lines: List<String>, firstLive: Int): ConversationView {
    val start = lines.indexOfFirst { it.isNotBlank() }
    if (start < 0) return ConversationView(emptyList(), null)
    val end = lines.indexOfLast { it.isNotBlank() }
    val divider = if (firstLive > start && firstLive <= end) firstLive - start else null
    return ConversationView(lines.subList(start, end + 1), divider)
}

internal fun appendSpeech(draft: String, speech: String): String {
    val words = speech.replace(Regex("""\s+"""), " ").filterNot(Char::isISOControl).trim()
    if (words.isBlank()) return draft
    return draft + (if (draft.isEmpty() || draft.last().isWhitespace()) "" else " ") + words
}
