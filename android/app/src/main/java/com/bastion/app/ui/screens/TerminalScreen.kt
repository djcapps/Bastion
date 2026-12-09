package com.bastion.app.ui.screens

import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bastion.app.data.*
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.components.CopyLines
import com.bastion.app.ui.components.SelectLinesDialog
import com.bastion.app.ui.components.PastePreview
import com.bastion.app.ui.components.pasteText
import com.bastion.app.ui.components.encodePaste
import com.bastion.app.ui.components.CompletionBar
import com.bastion.app.ui.components.TerminalCanvas
import com.bastion.app.ui.components.TerminalInputView
import com.bastion.app.ui.theme.*

/**
 * Full-screen OLED VT100 terminal view with:
 * - Multi-session tab bar (Android local console and paired workstation shells).
 * - Native Android raw TerminalInputView (zero auto-cap, zero swallowed chars, zero predictive interference).
 * - 3-Layer Floating CompletionBar directly above IME.
 */
@Composable
fun TerminalScreen(
    tabs: List<TerminalTab>,
    snapshots: Map<String, HostSnapshotData>,
    activeTermId: Long?,
    renderTick: Long,
    fontSp: Float,
    suggestions: List<CompletionSuggestion>,
    macros: List<ScriptMacro>,
    history: List<String>,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (Long) -> Unit,
    onNewLocalTab: () -> Unit,
    onBackToDeck: () -> Unit,
    onFontSpChange: (Float) -> Unit,
    onGridResized: (TerminalTab, Int, Int) -> Unit,
    onSendBytes: (TerminalTab, ByteArray) -> Unit,
    onRequestComplete: (TerminalTab) -> Unit,
    onApplySuggestion: (TerminalTab, CompletionSuggestion) -> Unit,
    onRunMacro: (TerminalTab, ScriptMacro) -> Unit,
    onAddMacro: (String, String) -> Unit,
    onDeleteMacro: (ScriptMacro) -> Unit,
    onRunHistory: (TerminalTab, String) -> Unit,
    onSendPromptLine: (TerminalTab, String) -> Unit
) {
    val activeTab = tabs.find { it.termId == activeTermId } ?: tabs.firstOrNull()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(keyboard) { onDispose { keyboard?.hide() } }
    var scrollOffset by remember(activeTab?.termId) { mutableIntStateOf(0) }
    var selection by remember(activeTab?.termId) { mutableStateOf<CopyLines?>(null) }
    var pendingPaste by remember(activeTab?.termId, activeTab?.state) { mutableStateOf<String?>(null) }

    fun sendPaste(tab: TerminalTab, text: String) {
        val bracketed = tab.kind == SessionKind.AGENT && BastionNative.termBracketedPaste(tab.termId)
        onSendBytes(tab, encodePaste(text, bracketed))
    }
    fun requestPaste(raw: String) {
        if (activeTab == null || activeTab.state != SessionState.ATTACHED) return
        val text = pasteText(raw)
        when {
            text.isEmpty() -> Toast.makeText(context, "No text to paste", Toast.LENGTH_SHORT).show()
            '\n' in text -> pendingPaste = text
            else -> sendPaste(activeTab, text)
        }
    }
    fun pasteClipboard() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        requestPaste(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
    }
    selection?.let { SelectLinesDialog(it, activeTab?.title.orEmpty()) { selection = null } }
    pendingPaste?.let { text ->
        if (activeTab != null) PastePreview(activeTab.title, text, onConfirm = {
            pendingPaste = null
            sendPaste(activeTab, text)
        }, onDismiss = { pendingPaste = null })
    }
    var ctrlArmed by remember { mutableStateOf(false) }
    var altArmed by remember { mutableStateOf(false) }
    var promptBarOpen by remember(activeTab?.termId) {
        mutableStateOf(activeTab?.isHarness == true)
    }

    var closing by remember { mutableStateOf<TerminalTab?>(null) }
    var inputViewRef by remember { mutableStateOf<TerminalInputView?>(null) }

    // Keep latest callbacks bound into native TerminalInputView cleanly
    val latestTab by rememberUpdatedState(activeTab)
    LaunchedEffect(inputViewRef, activeTab?.termId, activeTab?.state) {
        val view = inputViewRef ?: return@LaunchedEffect
        if (activeTab?.state == SessionState.ATTACHED) {
            val id = activeTab.termId
            view.post {
                if (view.isAttachedToWindow && view.isEnabled && latestTab?.termId == id &&
                    latestTab?.state == SessionState.ATTACHED) view.focusAndShowKeyboard()
            }
        }
    }
    val latestCtrl by rememberUpdatedState(ctrlArmed)
    val latestAlt by rememberUpdatedState(altArmed)

    fun backspaceBytesFor(tab: TerminalTab): ByteArray {
        val isWinShell = tab.kind == SessionKind.AGENT &&
            (tab.shellId == "cmd" || tab.shellId == "powershell" || tab.shellId == "pwsh")
        return if (isWinShell) byteArrayOf(0x08) else byteArrayOf(0x7F)
    }

    fun sendTextWithMods(tab: TerminalTab, text: String) {
        if (text.isEmpty()) return
        if (latestCtrl && text.length == 1) {
            val ch = text[0].uppercaseChar()
            if (ch in 'A'..'Z') {
                onSendBytes(tab, byteArrayOf((ch.code - 64).toByte()))
                ctrlArmed = false
                return
            }
        }
        if (latestAlt) {
            onSendBytes(tab, byteArrayOf(0x1B) + text.toByteArray(Charsets.UTF_8))
            altArmed = false
            return
        }
        onSendBytes(tab, text.toByteArray(Charsets.UTF_8))
    }

    closing?.let { tab ->
        AlertDialog(onDismissRequest = { closing = null },
            title = { Text("Close " + tab.title + "?") },
            text = { Text(if (tab.state == SessionState.ENDED) "Remove this tab from the deck."
                else "This ends the shell. Return to the deck to keep it open.") },
            confirmButton = { TextButton(onClick = { closing = null; onCloseTab(tab.termId) }) { Text("Close tab") } },
            dismissButton = { TextButton(onClick = { closing = null }) { Text("Cancel") } })
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // --- Top Session Tab Bar ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(BastionColors.Obsidian100)
                .border(1.dp, BastionColors.Hairline)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BastionPill(label = "Deck", selected = false, onClick = onBackToDeck)
            tabs.forEach { tab ->
                val isSel = tab.termId == activeTab?.termId
                Row(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusPill)
                        .background(if (isSel) BastionColors.VioletWash else BastionColors.Obsidian200)
                        .border(
                            1.dp,
                            if (isSel) BastionColors.Violet600 else BastionColors.Hairline,
                            BastionShapes.RadiusPill
                        )
                        .clickable { onSelectTab(tab.termId) }
                        .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = tab.title,
                        style = BastionType.TermSm,
                        color = if (isSel) BastionColors.Bone else BastionColors.Steel300,
                        maxLines = 1
                    )
                    Text(
                        text = "×",
                        style = BastionType.TermSm,
                        color = BastionColors.Steel400,
                        modifier = Modifier
                            .clickable { closing = tab }
                            .padding(horizontal = 3.dp)
                    )
                }
            }
            BastionPill(label = "+ Local", selected = false, onClick = onNewLocalTab)
        }

        if (activeTab != null && activeTab.statusText.isNotBlank()) {
            Text(activeTab.statusText, style = BastionType.TermSm, color = BastionColors.Steel300,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val sidePanel = maxWidth >= 640.dp && activeTab?.kind == SessionKind.AGENT
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (activeTab != null) {
                        TerminalCanvas(
                            termId = activeTab.termId,
                            renderTick = renderTick,
                            sessionState = activeTab.state,
                            fontSp = fontSp,
                            onFontSpChange = onFontSpChange,
                            onGridResized = { c, r -> onGridResized(activeTab, c, r) },
                            scrollOffset = scrollOffset,
                            onScroll = { scrollOffset = it },
                            onSelectLine = { offset, row -> selection = CopyLines.read(activeTab.termId, offset, row) },
                            onTapFocus = {
                                if (activeTab.state == SessionState.ATTACHED) inputViewRef?.focusAndShowKeyboard()
                            }
                        )

                        // Native 1dp raw InputConnection receiver (zero predictive/auto-cap/sentinel bugs)
                        AndroidView(
                            factory = { ctx ->
                                TerminalInputView(ctx).also { view ->
                                    view.onCommitText = { txt ->
                                        latestTab?.let { sendTextWithMods(it, txt) }
                                    }
                                    view.onBackspace = {
                                        latestTab?.let { onSendBytes(it, backspaceBytesFor(it)) }
                                    }
                                    view.onEnter = {
                                        latestTab?.let { onSendBytes(it, byteArrayOf('\r'.code.toByte())) }
                                    }
                                    view.onTab = {
                                        latestTab?.let { onRequestComplete(it) }
                                    }
                                    view.onEscape = {
                                        latestTab?.let { onSendBytes(it, byteArrayOf(0x1B)) }
                                    }
                                    view.onArrow = { seq ->
                                        latestTab?.let { onSendBytes(it, seq) }
                                    }
                                    inputViewRef = view
                                }
                            },
                            update = { view ->
                                view.onPasteText = ::requestPaste
                                view.onPasteClipboard = ::pasteClipboard
                                view.isEnabled = activeTab.state == SessionState.ATTACHED
                                inputViewRef = view
                            },
                            modifier = Modifier.size(1.dp)
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(text = "No active sessions.", style = BastionType.TermSm)
                        }
                    }
                }

                if (sidePanel) {
                    Column(Modifier.width(228.dp).fillMaxHeight().background(BastionColors.Obsidian100)
                        .verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val snap = snapshots[activeTab?.hostId]
                        Text(snap?.hostName ?: activeTab?.title.orEmpty(), style = BastionType.Title)
                        if (snap != null) LiveReadings(snap) else Text("Telemetry disconnected", style = BastionType.Body)
                    }
                }
            }
        }
        // --- 3-Layer Floating Completion & Extra-Key Bar ---
        if (activeTab != null && activeTab.state == SessionState.ATTACHED) {
            CompletionBar(
                suggestions = suggestions,
                macros = macros,
                history = history,
                ctrlArmed = ctrlArmed,
                altArmed = altArmed,
                promptBarOpen = promptBarOpen,
                onToggleCtrl = { ctrlArmed = !ctrlArmed },
                onToggleAlt = { altArmed = !altArmed },
                onTogglePromptBar = { promptBarOpen = !promptBarOpen },
                onApplySuggestion = { onApplySuggestion(activeTab, it) },
                onRunMacro = { onRunMacro(activeTab, it) },
                onAddMacro = onAddMacro,
                onDeleteMacro = onDeleteMacro,
                onRunHistory = { onRunHistory(activeTab, it) },
                onRequestTabComplete = { onRequestComplete(activeTab) },
                onPasteClipboard = ::pasteClipboard,
                onSelectLines = { selection = CopyLines.read(activeTab.termId, scrollOffset, null) },
                onSendRaw = { onSendBytes(activeTab, it) },
                onSendPromptLine = { onSendPromptLine(activeTab, it) }
            )
        }
    }
}
