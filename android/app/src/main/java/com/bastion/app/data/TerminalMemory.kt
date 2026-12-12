package com.bastion.app.data

import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal val HOLD_HOURS = listOf(0, 1, 24, 72)
internal val MEMORY_DAYS = listOf(0, 1, 7, 30)
internal fun holdLabel(hours: Int) = if (hours == 0) "Until closed" else "$hours h"

/** Never interpolate text from a prompt, transcript or draft into a shell command. */
internal enum class Recovery(val label: String, val command: String?, val tool: String?) {
    SHELL("New shell", null, null),
    CODEX("Codex", "codex resume --all", "codex"),
    CLAUDE("Claude", "claude --resume", "claude");

    fun available(snapshot: HostSnapshotData?) = snapshot != null && snapshot.shells.isNotEmpty() &&
        (tool == null || snapshot.harnesses.any { it.id == tool && it.kind != "http_api" })
}

internal data class Transcript(val savedAt: Long, val lines: List<String>, private val earlier: List<String> = emptyList(),
    val screenStart: Int = 0) {
    fun lastScreen() = lines.drop(screenStart.coerceIn(0, lines.size)).dropWhile(String::isBlank)
    // Only rendered prompts. Password keystrokes and unsent Write drafts are never intercepted.
    fun commands(): List<String> = (lines.asReversed().mapNotNull {
        prompt.matchEntire(it)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotBlank)
    } + earlier).distinct().take(120)

    companion object {
        private val prompt = Regex("""^\s*(?:PS [^>]*>|[A-Za-z]:\\[^>]*>|[^ ]{0,100}[$#❯>])\s+(.+)$""")
    }
}

/** Encrypted, bounded checkpoint of displayed text. Never replay saved content into a PTY. */
internal class TerminalMemory(private val dir: File, private val cipher: StateCipher) {
    companion object {
        // Serialize reads, writes and erasure across Activity recreation, away from the UI thread.
        val io = Dispatchers.IO.limitedParallelism(1)
        private const val DAY = 86_400_000L
        private const val MAX_LINES = 2200
        private const val MAX_CHARS = 256 * 1024
        fun bounded(lines: List<String>): List<String> {
            var budget = MAX_CHARS
            return lines.dropWhile(String::isBlank).dropLastWhile(String::isBlank).takeLast(MAX_LINES).asReversed().takeWhile {
                budget -= it.length + 1
                budget >= 0
            }.asReversed()
        }
    }

    private fun path(id: Long) = File(dir, "$id.enc")
    fun erase(id: Long) { Files.deleteIfExists(path(id).toPath()) }

    fun prune(tabs: List<TerminalTab>, now: Long) {
        val kept = tabs.filter { it.kind == SessionKind.AGENT && it.memoryDays > 0 }.associateBy { it.termId }
        dir.listFiles()?.forEach { f ->
            val tab = kept[f.name.removeSuffix(".enc").toLongOrNull()]
            if (tab == null || now - f.lastModified() >= DAY * tab.memoryDays) Files.deleteIfExists(f.toPath())
        }
    }

    fun load(tab: TerminalTab, now: Long): Transcript? {
        val file = path(tab.termId)
        if (!file.exists() || tab.memoryDays == 0) return null
        val obj = JSONObject(cipher.open(file.readText()))
        check(obj.getLong("id") == tab.termId && obj.getString("host") == tab.hostId)
        val saved = obj.getLong("saved")
        if (now - saved >= tab.memoryDays * DAY) {
            erase(tab.termId)
            return null
        }
        val lines = obj.getJSONArray("lines")
        val recent = obj.optJSONArray("commands") ?: JSONArray()
        return Transcript(saved, List(lines.length()) { lines.getString(it) },
            List(recent.length()) { recent.getString(it) }, obj.optInt("first"))
    }

    fun save(tab: TerminalTab, rendered: List<String>, now: Long, first: Int = 0) {
        require(tab.kind == SessionKind.AGENT && !tab.hostId.isNullOrBlank())
        if (tab.memoryDays !in MEMORY_DAYS || tab.memoryDays == 0) return
        val lines = bounded(rendered)
        if (lines.isEmpty()) return // Empty grid while reconnecting must not erase the last usable view.
        // Keep recent commands searchable even after the host clears or redraws the window.
        val removed = rendered.indexOfLast { it.isNotBlank() } + 1 - lines.size
        val screenStart = (first - removed).coerceIn(0, lines.lastIndex)
        val previous = load(tab, now)
        if (previous != null && lines == previous.lines && screenStart == previous.screenStart) return
        val recent = Transcript(now, lines, previous?.commands().orEmpty()).commands()
        val payload = JSONObject().put("id", tab.termId).put("host", tab.hostId)
            .put("commands", JSONArray(recent)).put("first", screenStart)
            .put("saved", now).put("lines", JSONArray(lines))
        val sealed = cipher.seal(payload.toString())
        check(dir.isDirectory || dir.mkdirs())
        val temp = File.createTempFile("screen-", ".tmp", dir)
        try {
            FileOutputStream(temp).use {
                it.write(sealed.toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), path(tab.termId).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}
