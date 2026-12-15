package com.bastion.app.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Routing and retention preferences only. The optional encrypted transcript lives separately. */
class SessionTabs(context: Context) {
    private val prefs = context.getSharedPreferences("terminal_tabs", Context.MODE_PRIVATE)

    fun restore(hosts: List<SavedHost>): List<TerminalTab> {
        val entries = runCatching { JSONArray(prefs.getString("sessions", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until entries.length()).mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val host = hosts.find { it.id == entry.optString("host") } ?: return@mapNotNull null
            val tid = entry.optLong("id")
            if (tid <= 0L) return@mapNotNull null
            val ended = entry.optString("ended")
            val closing = entry.optBoolean("close_pending")
            val shell = entry.optString("shell", "shell")
            val picker = entry.optString("picker").takeIf { it == "Codex" || it == "Claude" }
            TerminalTab(termId = tid, title = "${host.label}:${picker ?: shell}", kind = SessionKind.AGENT,
                hostId = host.id, shellId = shell, epoch = entry.optString("epoch"),
                state = if (ended.isBlank()) SessionState.DETACHED else SessionState.ENDED,
                statusText = ended.ifBlank { if (closing) "Close pending reconnection" else "Waiting to reconnect" },
                nickname = cleanTabName(entry.optString("nickname")),
                marker = TabMarker.parse(entry.optString("marker")),
                holdHours = entry.optInt("hold_hours", 0).takeIf { it in HOLD_HOURS } ?: 1,
                memoryDays = entry.optInt("memory_days").takeIf { it in MEMORY_DAYS } ?: 0,
                picker = picker,
                isHarness = entry.optBoolean("harness"), closePending = closing)
        }.distinctBy { it.termId }
    }

    fun selected(): Long = prefs.getLong("selected", 0)

    fun save(tabs: List<TerminalTab>, selected: Long?) {
        val sessions = JSONArray()
        for (tab in tabs.filter { it.kind == SessionKind.AGENT }) {
            sessions.put(JSONObject().apply {
                put("id", tab.termId)
                put("host", tab.hostId)
                put("shell", tab.shellId)
                put("epoch", tab.epoch)
                put("harness", tab.isHarness)
                put("nickname", tab.nickname)
                put("marker", tab.marker.name)
                put("hold_hours", tab.holdHours)
                put("memory_days", tab.memoryDays)
                put("picker", tab.picker)
                put("close_pending", tab.closePending)
                if (tab.state == SessionState.ENDED) put("ended", tab.statusText)
            })
        }
        prefs.edit { putString("sessions", sessions.toString()).putLong("selected", selected ?: 0L) }
    }
}
