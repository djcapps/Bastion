package com.bastion.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persist routing only. Output stays in the bounded agent history and in the live grid. */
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
            TerminalTab(termId = tid, title = "${host.name}:$shell", kind = SessionKind.AGENT,
                hostId = host.id, shellId = shell, epoch = entry.optString("epoch"),
                state = if (ended.isBlank()) SessionState.DETACHED else SessionState.ENDED,
                statusText = ended.ifBlank { if (closing) "Close pending reconnection" else "Waiting to reconnect" },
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
                put("close_pending", tab.closePending)
                if (tab.state == SessionState.ENDED) put("ended", tab.statusText)
            })
        }
        prefs.edit().putString("sessions", sessions.toString()).putLong("selected", selected ?: 0L).apply()
    }
}
