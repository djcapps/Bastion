package com.bastion.app.data

import android.content.Context
import androidx.core.content.edit
import android.net.Uri
import android.provider.OpenableColumns
import java.nio.ByteBuffer
import java.nio.charset.Charset

enum class ArtMode(val label: String) { COMPACT("Compact"), SHOWCASE("Showcase"), OFF("Off") }

class DeckAppearance(context: Context) {
    private val prefs = context.getSharedPreferences("deck_appearance", Context.MODE_PRIVATE)
    var mode: ArtMode
        get() = ArtMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: ArtMode.COMPACT
        set(value) { prefs.edit { putString("mode", value.name) } }
    var lastHost: String?
        get() = prefs.getString("last_host", null)
        set(value) { prefs.edit { putString("last_host", value) } }

    fun hostMode(hostId: String): ArtMode? = ArtMode.entries.firstOrNull {
        it.name == prefs.getString("mode_$hostId", null)
    }
    fun setHostMode(hostId: String, mode: ArtMode?) {
        prefs.edit { putString("mode_$hostId", mode?.name) }
    }

    private val latestSeen = mutableMapOf<String, Long>()
    fun lastSeen(hostId: String): Long = latestSeen[hostId] ?: prefs.getLong("seen_$hostId", 0L)
    fun noteSeen(hostId: String) {
        val now = System.currentTimeMillis()
        latestSeen[hostId] = now
        if (now - prefs.getLong("seen_$hostId", 0L) >= 60_000L) {
            prefs.edit { putLong("seen_$hostId", now) }
        }
    }

    fun forget(hostId: String) {
        latestSeen.remove(hostId)
        prefs.edit { remove("mark_$hostId"); remove("seen_$hostId"); remove("mode_$hostId") }
    }

    fun mark(hostId: String): String? = prefs.getString("mark_$hostId", null)
    fun setMark(hostId: String, value: String?) {
        prefs.edit { putString("mark_$hostId", value) }
    }
}

object MarkImport {
    private const val MAX_BYTES = 32 * 1024
    private val sgr = Regex("""\u001b\[[0-9;:]*m""")

    fun read(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        require(extension == "txt" || extension == "ans") { "Choose a .txt or .ans file." }
        val bytes = resolver.openInputStream(uri)?.buffered()?.use { input ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var count = 0
            while (count < buffer.size) {
                val n = input.read(buffer, count, buffer.size - count)
                if (n <= 0) break
                count += n
            }
            require(count <= MAX_BYTES) { "Marks can be up to 32 KiB." }
            buffer.copyOf(count)
        } ?: error("The file could not be opened.")
        val decoded = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
            .getOrElse {
                require(extension == "ans") { "Text marks must use UTF-8." }
                bytes.toString(Charset.forName("IBM437"))
            }
        return clean(decoded)
    }

    fun clean(input: String): String {
        val art = input.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            .replace(sgr, "").trimEnd('\n')
        require(art.none { it.isISOControl() && it != '\n' && it != '\t' }) {
            "Only static text and ANSI color codes are supported."
        }
        val lines = art.lines().map { line -> buildString {
            line.forEach { if (it == '\t') append(" ".repeat(8 - length % 8)) else append(it) }
        } }
        require(lines.any { it.isNotBlank() } && lines.size <= 64 && lines.all { it.length <= 160 }) {
            "Choose a visible mark up to 160 columns and 64 lines."
        }
        return lines.joinToString("\n")
    }
}
