package com.bastion.app.ui.components

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bastion.app.data.*
import com.bastion.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TerminalOptionsDialog(
    tab: TerminalTab, shortcuts: List<Shortcut>, onDismiss: () -> Unit,
    onSave: (String, TabMarker, List<Shortcut>) -> Unit
) {
    var name by remember(tab.termId) { mutableStateOf(tab.nickname) }
    var marker by remember(tab.termId) { mutableStateOf(tab.marker) }
    var keys by remember { mutableStateOf(shortcuts) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Customize tab", style = BastionType.Title) },
        containerColor = BastionColors.Obsidian100, shape = BastionShapes.RadiusSm,
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tab.title, style = BastionType.TermSm, color = BastionColors.Steel300)
                OutlinedTextField(value = name, onValueChange = { if (it.codePointCount(0, it.length) <= 28) name = it },
                    singleLine = true, label = { Text("Tab name") }, placeholder = { Text("Default") },
                    textStyle = BastionType.Term, modifier = Modifier.fillMaxWidth())
                Text("Color · " + marker.name, style = BastionType.Label)
                FlowRow {
                    TabMarker.entries.forEach { color ->
                        Box(Modifier.size(42.dp).clickable(role = Role.RadioButton) { marker = color }
                            .semantics { selected = marker == color; contentDescription = color.name },
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.size(30.dp).border(if (color == marker) 2.dp else 0.dp,
                                if (color == marker) BastionColors.Bone else Color.Transparent, CircleShape)
                                .padding(5.dp).background(Color(color.ink), CircleShape))
                        }
                    }
                }
                if (tab.kind == SessionKind.AGENT) {
                    HorizontalDivider(color = BastionColors.Hairline)
                    Text("Pinned keys · " + keys.size + " / " + Shortcut.LIMIT, style = BastionType.Heading)
                    Text("Choose up to four in order for all workstation tabs. Tap again to remove.",
                        style = BastionType.TermSm, color = BastionColors.Steel300)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Shortcut.entries.forEach { key ->
                            val ix = keys.indexOf(key)
                            FilterChip(selected = ix >= 0, enabled = ix >= 0 || keys.size < Shortcut.LIMIT,
                                shape = BastionShapes.RadiusSm,
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = BastionColors.Obsidian200,
                                    selectedContainerColor = BastionColors.Bone,
                                    selectedLabelColor = BastionColors.Void
                                ),
                                onClick = { keys = if (ix >= 0) keys - key else keys + key },
                                label = { Text(if (ix < 0) key.label else "${ix + 1} · ${key.label}") })
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { onSave(cleanTabName(name), marker, keys) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
internal fun DictationButton(tabId: Long, onWords: (String) -> Unit) {
    val context = LocalContext.current
    var target by rememberSaveable { mutableStateOf<Long?>(null) }
    val current by rememberUpdatedState(tabId)
    val onResult by rememberUpdatedState(onWords)
    fun show(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val matches = target == current
        target = null
        val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        when {
            result.resultCode != Activity.RESULT_OK -> show("Dictation canceled")
            !matches -> show("Tab changed. Dictation discarded.")
            words.isNullOrBlank() -> show("No speech recognized")
            else -> onResult(words)
        }
    }
    IconButton(enabled = target == null, onClick = {
        target = tabId
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Dictate a draft")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            speech.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            target = null
            show("Voice typing unavailable. Try your keyboard microphone.")
        } catch (_: SecurityException) {
            target = null
            show("Voice typing is disabled on this device")
        }
    }) {
        Icon(Icons.Outlined.Mic, contentDescription = "Dictate into draft",
            tint = if (target == null) BastionColors.Bone else BastionColors.Steel400)
    }
}

/** The host application owns the conversation. Read its rendered text without inventing message roles. */
@Composable
internal fun ConversationReader(tab: TerminalTab, fontSp: Float, renderTick: Long, onExit: () -> Unit) {
    val tick by rememberUpdatedState(renderTick)
    var view by remember(tab.termId) { mutableStateOf<ConversationView?>(null) }
    val list = rememberLazyListState()
    var follow by remember(tab.termId) { mutableStateOf(true) }
    val viewport by remember { derivedStateOf { list.layoutInfo.viewportSize } }
    LaunchedEffect(follow, view, viewport) {
        val output = view?.rows.orEmpty()
        if (follow && output.isNotEmpty() && viewport.height > 0 && !list.isScrollInProgress) {
            list.scrollToItem(output.lastIndex, viewport.height * 2)
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, below) ->
            if (moving) follow = !below
        }
    }
    LaunchedEffect(tab.termId) {
        // Coalesce bursts and avoid decoding scrollback again while the terminal is idle.
        snapshotFlow { tick }.conflate().collect {
            view = withContext(Dispatchers.Default) {
                val output = CopyLines.read(tab.termId, 0, null)
                conversationView(output?.lines.orEmpty(), output?.first ?: 0)
            }
            delay(160)
        }
    }
    Column(Modifier.fillMaxSize().background(BastionColors.Void).padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("CONVERSATION", style = BastionType.Overline, maxLines = 1)
                Text(tab.title, style = BastionType.TermSm, color = BastionColors.Steel300,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!follow) TextButton(onClick = { follow = true }) {
                Text("Latest")
            }
            TextButton(onClick = onExit) { Text("Terminal") }
        }
        HorizontalDivider(color = BastionColors.Hairline)
        val snapshot = view
        val rows = snapshot?.rows
        when {
            rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            rows.isEmpty() -> Text("Waiting for host output…", style = BastionType.TermSm, modifier = Modifier.padding(12.dp))
            else -> SelectionContainer {
                LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 10.dp)) {
                    itemsIndexed(rows) { index, line ->
                        if (index == snapshot?.liveStart) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("LIVE SCREEN", style = BastionType.Overline)
                                HorizontalDivider(Modifier.weight(1f), color = BastionColors.Hairline)
                            }
                        }
                        val prompt = line.startsWith('›') || line.startsWith('❯')
                        val size = (fontSp + 3f).coerceAtLeast(15f)
                        Text(line.ifEmpty { " " }, style = BastionType.Body,
                            fontSize = size.sp, lineHeight = (size + 6f).sp,
                            color = if (prompt) BastionColors.StatusOnline else BastionColors.Bone,
                            modifier = if (prompt) Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .background(BastionColors.Obsidian200, BastionShapes.RadiusSm)
                                .padding(8.dp) else Modifier)
                    }
                }
            }
        }
    }
}
