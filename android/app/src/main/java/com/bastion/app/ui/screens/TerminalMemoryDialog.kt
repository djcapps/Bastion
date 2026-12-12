package com.bastion.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bastion.app.data.*
import com.bastion.app.ui.components.CopyLines
import com.bastion.app.ui.theme.*
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal enum class MemoryPage { Session, Output, Commands }

@Composable
internal fun SessionNotice(
    tab: TerminalTab, connecting: Boolean, onRetry: () -> Unit, onOutput: () -> Unit, onRecover: () -> Unit
) {
    val ended = tab.state == SessionState.ENDED
    Row(Modifier.fillMaxWidth().background(BastionColors.Obsidian100).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(when {
                ended -> "READ-ONLY"
                tab.closePending -> "CLOSING"
                connecting || tab.state == SessionState.OPENING -> "CONNECTING"
                else -> "DISCONNECTED"
            }, style = BastionType.Badge, color = if (ended) BastionColors.StatusWarn else BastionColors.Steel300)
            Text(tab.statusText, style = BastionType.TermSm, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (!tab.closePending) TextButton(onClick = onOutput) { Text("Output") }
        if (ended) TextButton(onClick = onRecover) { Text("Recover") }
        else if (tab.state == SessionState.DETACHED) TextButton(enabled = !connecting, onClick = onRetry) { Text("Retry") }
    }
}

@Composable
private fun Choices(values: List<Int>, selected: Int?, label: (Int) -> String, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        values.forEach { v ->
            FilterChip(selected = selected == v, onClick = { if (selected != v) change(v) },
                label = { Text(label(v), style = BastionType.Term, color =
                    if (selected == v) BastionColors.Void else BastionColors.Bone) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = BastionColors.Bone))
        }
    }
}

@Composable
internal fun TerminalMemoryDialog(
    tab: TerminalTab, snapshot: HostSnapshotData?, connecting: Boolean, memory: TerminalMemory,
    error: String?, initial: MemoryPage, onRetry: () -> Unit, onRecover: (Recovery) -> Unit,
    onRetention: (Int) -> Unit, onMemory: (Int) -> Unit,
    onDraft: (String) -> Unit, onDismiss: () -> Unit
) {
    var page by remember { mutableStateOf(initial) }
    var confirmOff by remember { mutableStateOf(false) }
    val attached = tab.state == SessionState.ATTACHED && !tab.closePending
    val ended = tab.state == SessionState.ENDED
    if (confirmOff) AlertDialog(onDismissRequest = { confirmOff = false },
        title = { Text("Delete saved output?") },
        text = { Text("This turns off saving for this tab. The live shell and AI conversations stay on the host.") },
        confirmButton = { TextButton(onClick = { confirmOff = false; onMemory(0) }) { Text("Delete and turn off") } },
        dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } })
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(10.dp).widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 640.dp)
            .fillMaxHeight().imePadding(), shape = BastionShapes.RadiusSm, color = BastionColors.Obsidian100,
            border = BorderStroke(1.dp, BastionColors.Hairline)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Terminal memory", style = BastionType.Title)
                        Text(tab.title, style = BastionType.TermSm, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                Row(Modifier.fillMaxWidth()) {
                    MemoryPage.entries.forEach { item ->
                        Tab(selected = page == item, onClick = { page = item }, modifier = Modifier.weight(1f)
                            .background(if (page == item) BastionColors.VioletWash else BastionColors.Obsidian100),
                            text = { Text(item.name, style = BastionType.Term, maxLines = 1,
                                color = if (page == item) BastionColors.Bone else BastionColors.Steel300) })
                    }
                }
                HorizontalDivider(color = BastionColors.Hairline)
                if (error != null) Text(error, style = BastionType.Term, color = BastionColors.StatusWarn)
                if (page != MemoryPage.Session) {
                    BrowseTranscript(memory, tab, page, attached, onDraft)
                } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(when {
                                ended -> "Read-only"
                                connecting -> "Connecting"
                                attached -> "Live shell"
                                tab.state == SessionState.OPENING -> "Opening shell"
                                else -> "Disconnected"
                            }, style = BastionType.Heading, color = if (attached) BastionColors.StatusOnline else BastionColors.Bone)
                            if (tab.statusText.isNotEmpty()) Text(tab.statusText, style = BastionType.TermSm)
                        }
                        if (!ended || snapshot == null) TextButton(enabled = !connecting, onClick = onRetry) {
                            Text(if (connecting) "Connecting…" else "Reconnect")
                        }
                    }
                    if (attached) {
                        Text("Keep this shell after disconnect", style = BastionType.Label)
                        if (tab.confirmedHours == null) {
                            Text("The host sets the timeout. Update the workstation agent to choose a duration.",
                                style = BastionType.Term)
                        } else {
                            Choices(HOLD_HOURS, tab.confirmedHours, ::holdLabel, onRetention)
                            Text("Closing this tab or restarting the agent ends the shell.", style = BastionType.TermSm)
                        }
                    }
                    HorizontalDivider(color = BastionColors.Hairline)
                    Text("Resume a conversation", style = BastionType.Heading)
                    Text("Choose a saved chat on this workstation. It opens in a new tab.", style = BastionType.TermSm,
                        color = BastionColors.Steel300)
                    if (snapshot == null) {
                        Text("Reconnect to see available tools.", style = BastionType.Term)
                    } else {
                        val actions = Recovery.entries.filter { it.available(snapshot) }
                        if (actions.none { it.tool != null }) Text("No supported AI tools detected.", style = BastionType.TermSm)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            actions.sortedBy { it.tool == null }.forEach { action ->
                                OutlinedButton(onClick = { onRecover(action) }, enabled = !connecting,
                                    shape = BastionShapes.RadiusSm, contentPadding = PaddingValues(horizontal = 12.dp)) {
                                    Text(action.label, style = BastionType.Term)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = BastionColors.Hairline)
                    Text("Save output on this phone", style = BastionType.Heading)
                    Text("Encrypted per tab. Includes visible commands and any secrets printed on screen. " +
                        "Expires after inactivity or when you close the tab.", style = BastionType.TermSm,
                        color = BastionColors.Steel300)
                    Choices(MEMORY_DAYS, tab.memoryDays, { if (it == 0) "Off" else "$it d" }) {
                        if (it == 0) confirmOff = true else onMemory(it)
                    }
                }
            }
        }
    }
}

/** Use a read-only text view when the Android process has lost its terminal grid. */
@Composable
internal fun SavedOutputFallback(tab: TerminalTab, memory: TerminalMemory) {
    var archive by remember(tab.termId, tab.memoryDays) { mutableStateOf<Transcript?>(null) }
    var message by remember(tab.termId, tab.memoryDays) { mutableStateOf<String?>(null) }
    LaunchedEffect(tab.termId, tab.memoryDays) {
        val result = withContext(TerminalMemory.io) {
            if (CopyLines.read(tab.termId, 0, null)?.lines?.any { it.isNotBlank() } == true) return@withContext null
            runCatching { memory.load(tab, System.currentTimeMillis()) }
        } ?: return@LaunchedEffect
        archive = result.getOrNull()
        message = when {
            result.isFailure -> "Could not open encrypted output."
            archive == null -> "No saved output. Use Recover to open a shell or choose a saved chat."
            else -> "Saved screen · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(archive!!.savedAt))
        }
    }
    message?.let { label ->
        Column(Modifier.fillMaxSize().background(BastionColors.Void).padding(10.dp)) {
            Text(label, style = BastionType.TermSm, modifier = Modifier.padding(bottom = 8.dp))
            val lines = archive?.lastScreen().orEmpty()
            val scroll = rememberLazyListState()
            LaunchedEffect(lines.size) { if (lines.isNotEmpty()) scroll.scrollToItem(lines.lastIndex) }
            LazyColumn(state = scroll) {
                items(lines) { Text(it.ifEmpty { " " }, style = BastionType.Term) }
            }
        }
    }
}

@Composable
private fun ColumnScope.BrowseTranscript(
    memory: TerminalMemory, tab: TerminalTab, page: MemoryPage, attached: Boolean, onDraft: (String) -> Unit
) {
    val context = LocalContext.current
    var query by remember(page) { mutableStateOf("") }
    var saved by remember { mutableStateOf<Transcript?>(null) }
    var screen by remember { mutableStateOf<Transcript?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var showSaved by remember { mutableStateOf(false) }
    LaunchedEffect(tab.termId, tab.memoryDays) {
        val (live, archive) = withContext(TerminalMemory.io) {
            val rendered = CopyLines.read(tab.termId, 0, null)?.lines.orEmpty().dropWhile(String::isBlank).dropLastWhile(String::isBlank)
            rendered to runCatching { memory.load(tab, System.currentTimeMillis()) }
        }
        screen = Transcript(0, live)
        saved = archive.getOrNull()
        failed = archive.isFailure
        showSaved = (live.isEmpty() || page == MemoryPage.Commands) && saved != null
        loading = false
    }
    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (failed) Text("Could not open encrypted output.", color = BastionColors.StatusWarn)
    val source = if (showSaved) saved else screen
    val commands = page == MemoryPage.Commands
    val lines = remember(source, commands, query) {
        val all = if (commands) source?.commands() else source?.lines?.dropWhile(String::isBlank)
        all.orEmpty().filter { query.isEmpty() || it.contains(query, ignoreCase = true) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (showSaved) "Saved " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(source?.savedAt ?: 0L)) else "Current screen and scrollback",
            style = BastionType.TermSm, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        if (saved != null) TextButton(onClick = { showSaved = !showSaved }) { Text(if (showSaved) "Screen" else "Saved") }
    }
    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
        placeholder = { Text(if (commands) "Find a command" else "Find text", style = BastionType.TermSm) },
        textStyle = BastionType.Term, modifier = Modifier.fillMaxWidth())
    Text(when {
        lines.isEmpty() && query.isNotEmpty() -> "No matches"
        lines.isEmpty() && commands -> "No recognizable shell prompts"
        lines.isEmpty() -> "No output available for this tab"
        commands && attached -> "Tap to append a command to Write. Review before sending."
        else -> "Tap a line to copy"
    }, style = BastionType.TermSm, modifier = Modifier.padding(vertical = 10.dp))
    key(source, page, query) {
        val scroll = rememberLazyListState()
        LaunchedEffect(scroll) {
            if (!commands && query.isEmpty() && lines.isNotEmpty()) scroll.scrollToItem(lines.lastIndex)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).background(BastionColors.Void), state = scroll) {
            items(lines) { line ->
                Text(line.ifEmpty { " " }, style = BastionType.Term, modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = line.isNotBlank(), role = Role.Button) {
                        if (commands && attached) onDraft(line) else {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Bastion", line))
                            Toast.makeText(context, "Line copied", Toast.LENGTH_SHORT).show()
                        }
                    }.padding(horizontal = 8.dp, vertical = if (commands) 14.dp else 6.dp))
            }
        }
    }
}
