package com.bastion.app.ui.components

import com.bastion.app.data.CompletionSuggestion
import com.bastion.app.data.SessionKind
import com.bastion.app.data.SessionState
import com.bastion.app.data.TerminalTab
import org.json.JSONObject

/** A completion belongs to exactly one editor state, including its connection and cursor prefix. */
internal data class CommandLine(val tab: TerminalTab, val text: String, val revision: Long)

internal class CommandHints private constructor(
    val origin: CommandLine,
    private val start: Int,
    val items: List<CompletionSuggestion>
) {
    fun accept(current: CommandLine, item: CompletionSuggestion): ByteArray? {
        if (current != origin || current.tab.state != SessionState.ATTACHED || current.tab.closePending ||
            items.none { it === item }) return null
        return TerminalKeys.replaceSuffix(current.text.substring(start), item.insertText)
    }

    companion object {
        private val common = listOf("git status", "git log", "git diff", "git branch", "docker ps",
            "docker compose ps", "docker logs", "kubectl get pods", "nvidia-smi", "ssh", "ping", "whoami")
        private val powershell = listOf("Get-Process", "Get-Service", "Get-ChildItem", "Get-Content",
            "Get-Command", "Get-Help", "Get-Location", "Get-Date", "Select-Object", "Where-Object",
            "Test-Connection", "Test-Path", "Set-Location", "Measure-Object", "ipconfig", "systeminfo")
        private val cmd = listOf("dir", "cd", "cls", "ipconfig", "systeminfo", "tasklist", "hostname", "ver")
        private val unix = listOf("ls -la", "cd", "pwd", "cat", "grep", "tail -f", "df -h", "du -sh",
            "free -h", "uptime", "top", "htop", "uname -a", "systemctl status", "journalctl -u",
            "ip addr", "hostname", "history", "which", "clear", "echo", "man")
        private val prompt = Regex("""(?:[❯>$#]\s*|%\s+)([^❯>$#]*)$""")

        // Autocomplete uses displayed text at a familiar shell prompt. Never collect raw keystrokes
        // or send speculative completion requests to a host. Tab remains available everywhere.
        fun afterPrompt(row: String): String? = prompt.find(row)?.groupValues?.get(1)

        fun remote(line: CommandLine): CommandHints? {
            val tab = line.tab
            val prefix = line.text
            if (tab.isHarness || tab.kind != SessionKind.AGENT || prefix.length !in 2..40) return null
            val shell = when (tab.shellId) {
                "powershell", "pwsh" -> powershell
                "cmd" -> cmd
                "bash", "sh", "zsh", "fish", "wsl" -> unix
                else -> return null
            }
            val insensitive = shell !== unix
            val items = (shell + common).asSequence()
                .filter { it.length > prefix.length && it.startsWith(prefix, ignoreCase = insensitive) }
                .take(4).map { command ->
                    // Even case-insensitive shells keep the user's original spelling.
                    CompletionSuggestion(prefix + command.drop(prefix.length), command, "cmd")
                }.toList()
            return if (items.isEmpty()) null else CommandHints(line, 0, items)
        }

        fun fromJson(line: CommandLine, json: String, automatic: Boolean = false): CommandHints? {
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val offset = obj.optInt("replace_start", -1)
            // Local completion returns UTF-8 offsets. Non-ASCII remote lines go to the native Tab key.
            val bytes = line.text.toByteArray()
            if (offset !in 0..bytes.size || (offset < bytes.size && bytes[offset].toInt() and 0xc0 == 0x80)) return null
            val start = String(bytes, 0, offset, Charsets.UTF_8).length
            val suffix = line.text.substring(start)
            val arr = obj.optJSONArray("items") ?: return null
            val items = (0 until arr.length()).asSequence().mapNotNull { index ->
                val row = arr.optJSONObject(index) ?: return@mapNotNull null
                val insert = row.optString("insert_text")
                if (insert.isBlank() || insert.any { it.isISOControl() }) return@mapNotNull null
                if (automatic && (suffix.isEmpty() || !insert.startsWith(suffix, true) || insert == suffix))
                    return@mapNotNull null
                CompletionSuggestion(insert, row.optString("display_text").ifBlank { insert },
                    row.optString("kind", "cmd"), row.optString("detail").takeIf { it.isNotBlank() && it != "null" })
            }.take(if (automatic) 4 else 14).toList()
            return if (items.isEmpty()) null else CommandHints(line, start, items)
        }
    }
}
