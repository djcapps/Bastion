package com.bastion.app.ui.screens

import android.content.ClipboardManager
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.edit
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.text.style.TextOverflow
import com.bastion.app.ui.theme.GlassAlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bastion.app.data.*
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.components.CopyLines
import com.bastion.app.ui.components.ConversationReader
import com.bastion.app.ui.components.TerminalOptionsDialog
import com.bastion.app.ui.components.SelectLinesDialog
import com.bastion.app.ui.components.PastePreview
import com.bastion.app.ui.components.pasteText
import com.bastion.app.ui.components.encodePaste
import com.bastion.app.ui.components.CompletionBar
import com.bastion.app.ui.components.TerminalCanvas
import com.bastion.app.ui.components.TerminalInputView
import com.bastion.app.ui.components.TerminalKeys
import com.bastion.app.ui.theme.*

/** One live terminal and one in-memory Write draft per session. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun TerminalScreen(
    tabs: List<TerminalTab>,
    hosts: List<SavedHost>,
    appearance: DeckAppearance,
    onCustomizeTab: (TerminalTab, String, TabMarker) -> Unit,
    memory: TerminalMemory,
    memoryErrors: Map<Long, String>,
    connecting: Set<String>,
    onRetry: (TerminalTab) -> Unit,
    onDesktop: (SavedHost) -> Unit,
    desktopVisible: Boolean,
    onRecover: (TerminalTab, Recovery) -> Unit,
    onRetention: (TerminalTab, Int) -> Unit,
    onMemory: (TerminalTab, Int) -> Unit,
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
    onNewTab: () -> Unit,
    onBackToDeck: () -> Unit,
    onFontSpChange: (Float) -> Unit,
    onGridResized: (TerminalTab, Int, Int) -> Unit,
    onSendBytes: (TerminalTab, ByteArray) -> Boolean,
    onRequestComplete: (TerminalTab) -> Unit,
    onApplySuggestion: (TerminalTab, CompletionSuggestion) -> Unit,
    onRunMacro: (TerminalTab, ScriptMacro) -> Unit,
    onAddMacro: (String, String) -> Unit,
    onDeleteMacro: (ScriptMacro) -> Unit,
    onRunHistory: (TerminalTab, String) -> Unit,
    drafts: MutableMap<Long, String>
) {
    val activeTab = tabs.find { it.termId == activeTermId } ?: tabs.firstOrNull()
    // The direct input view and the Compose draft editor have separate key dispatch paths.
    fun handleShortcut(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_T) return false
        val handler = when {
            event.hasModifiers(KeyEvent.META_CTRL_ON) -> onNewTab
            event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON) -> onBackToDeck
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) handler()
        return true
    }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestDesktop by rememberUpdatedState(desktopVisible)
    DisposableEffect(keyboard) { onDispose { if (!latestDesktop) keyboard?.hide() } }
    val prefs = remember(context) { context.getSharedPreferences("terminal_tools", 0) }
    var pins by remember { mutableStateOf(Shortcut.restore(prefs.getString("pins", "").orEmpty())) }
    var customTab by remember { mutableStateOf<TerminalTab?>(null) }
    var chat by remember(activeTab?.termId) { mutableStateOf(false) }
    val reading = chat && activeTab?.state == SessionState.ATTACHED
    var pendingMacro by remember(activeTab?.termId, activeTab?.state, activeTab?.connId) {
        mutableStateOf<ScriptMacro?>(null)
    }
    var deleting by remember { mutableStateOf(false) }
    var scrollOffset by remember(activeTab?.termId) { mutableIntStateOf(0) }
    var memoryPage by remember(activeTab?.termId) { mutableStateOf<MemoryPage?>(null) }
    LaunchedEffect(activeTab?.termId, activeTab?.state) {
        if (activeTab?.state == SessionState.ATTACHED) scrollOffset = 0
        else if (!desktopVisible) keyboard?.hide()
    }
    var selection by remember(activeTab?.termId) { mutableStateOf<CopyLines?>(null) }
    var pendingPaste by remember(activeTab?.termId, activeTab?.state) { mutableStateOf<String?>(null) }

    var pendingDraft by remember(activeTab?.termId, activeTab?.state) { mutableStateOf(false) }

    fun sendPaste(tab: TerminalTab, text: String, submit: Boolean = false) {
        val bracketed = tab.kind == SessionKind.AGENT && BastionNative.termBracketedPaste(tab.termId)
        val paste = encodePaste(text, bracketed)
        if (onSendBytes(tab, if (submit) paste + byteArrayOf(13) else paste)) {
            if (submit) drafts.remove(tab.termId)
        } else {
            Toast.makeText(context, "Text was not sent. Check the session.", Toast.LENGTH_SHORT).show()
        }
    }
    fun requestPaste(raw: String, submit: Boolean = false) {
        if (activeTab == null || activeTab.state != SessionState.ATTACHED) return
        val text = pasteText(raw)
        when {
            text.isEmpty() -> Toast.makeText(context, "No text to paste", Toast.LENGTH_SHORT).show()
            '\n' in text -> {
                pendingDraft = submit
                pendingPaste = text
            }
            else -> sendPaste(activeTab, text, submit)
        }
    }
    var promptBarOpen by remember(activeTab?.termId) {
        mutableStateOf((activeTab?.isHarness == true && activeTab.picker == null) || activeTab?.termId?.let { drafts[it] } != null)
    }

    fun pasteClipboard() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val text = pasteText(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
        if (promptBarOpen && activeTab != null && text.isNotEmpty()) {
            drafts[activeTab.termId] = drafts[activeTab.termId].orEmpty() + text
        } else {
            requestPaste(text)
        }
    }
    if (activeTab != null && memoryPage != null) {
        TerminalMemoryDialog(activeTab, snapshots[activeTab.hostId], activeTab.hostId in connecting,
            memory, memoryErrors[activeTab.termId], memoryPage!!,
            onRetry = { memoryPage = null; onRetry(activeTab) },
            onRecover = { memoryPage = null; onRecover(activeTab, it) },
            onRetention = { onRetention(activeTab, it) },
            onMemory = { onMemory(activeTab, it) },
            onDraft = {
                drafts[activeTab.termId] = drafts[activeTab.termId].orEmpty().let { current ->
                    if (current.isBlank()) it else "$current\n$it"
                }
                promptBarOpen = true
                memoryPage = null
            },
            onDismiss = { memoryPage = null })
    }
    selection?.let { SelectLinesDialog(it, activeTab?.title.orEmpty()) { selection = null } }
    pendingPaste?.let { text ->
        if (activeTab != null) PastePreview(activeTab.title, text, onConfirm = {
            pendingPaste = null
            sendPaste(activeTab, text, pendingDraft)
        }, onDismiss = { pendingPaste = null }, submit = pendingDraft)
    }
    var ctrlArmed by remember(activeTab?.termId, activeTab?.state) { mutableStateOf(false) }
    var altArmed by remember(activeTab?.termId, activeTab?.state) { mutableStateOf(false) }
    var closing by remember { mutableStateOf<TerminalTab?>(null) }
    var addingMacro by remember(activeTab?.termId, activeTab?.state) { mutableStateOf(false) }
    val rawInput = activeTab?.state == SessionState.ATTACHED && !reading && !promptBarOpen && !addingMacro
    var inputViewRef by remember(activeTab?.termId, activeTab?.connId, activeTab?.epoch, rawInput) {
        mutableStateOf<TerminalInputView?>(null)
    }
    var tappedTerminal by remember(activeTab?.termId, desktopVisible) { mutableStateOf(false) }
    LaunchedEffect(inputViewRef, desktopVisible) {
        val view = inputViewRef ?: return@LaunchedEffect
        if (desktopVisible && !tappedTerminal) {
            view.clearFocus()
            return@LaunchedEffect
        }
        // Let the outgoing Write editor dispose its IME. A tab switch cancels this effect.
        withFrameNanos { }
        view.focusAndShowKeyboard()
        tappedTerminal = false
    }
    fun sendArrow(tab: TerminalTab, direction: Char, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false) {
        val keys = if (tab.kind == SessionKind.AGENT)
            TerminalKeys.arrow(direction, ctrl || ctrlArmed, alt || altArmed, shift)
        else TerminalKeys.arrow(direction)
        onSendBytes(tab, keys)
        ctrlArmed = false
        altArmed = false
    }

    fun sendTextWithMods(tab: TerminalTab, text: String) {
        if (text.isEmpty()) return
        if (ctrlArmed && text.length == 1) {
            val ch = text[0].uppercaseChar()
            if (ch in 'A'..'Z') {
                onSendBytes(tab, byteArrayOf((ch.code - 64).toByte()))
                ctrlArmed = false
                return
            }
        }
        if (altArmed) {
            onSendBytes(tab, byteArrayOf(0x1B) + text.toByteArray(Charsets.UTF_8))
            altArmed = false
            return
        }
        onSendBytes(tab, text.toByteArray(Charsets.UTF_8))
    }

    fun toggleChat() {
        ctrlArmed = false
        altArmed = false
        addingMacro = false
        chat = !chat
        promptBarOpen = chat
        scrollOffset = 0
    }

    customTab?.let { tab ->
        TerminalOptionsDialog(tab, pins, onDismiss = { customTab = null }) { name, color, keys ->
            onCustomizeTab(tab, name, color)
            pins = keys
            prefs.edit { putString("pins", keys.joinToString(",") { it.name }) }
            customTab = null
        }
    }
    pendingMacro?.let { macro ->
        if (activeTab != null) GlassAlertDialog(
            onDismissRequest = { pendingMacro = null },
            title = { Text(if (deleting) "Delete @${macro.name}?" else "Run @${macro.name}?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (deleting) {
                        if (activeTab.kind == SessionKind.LOCAL) "Remove this command from all phone consoles."
                        else "Remove this command from all workstation tabs."
                    }
                        else "Run in ${activeTab.nickname.ifBlank { activeTab.title }} on the current command line.", style = BastionType.Body)
                    Text(macro.command, style = BastionType.Term, modifier = Modifier.fillMaxWidth()
                        .background(BastionColors.Void).padding(12.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pendingMacro != macro) return@TextButton
                    pendingMacro = null
                    if (deleting) onDeleteMacro(macro) else onRunMacro(activeTab, macro)
                }) { Text(if (deleting) "Delete" else "Run") }
            },
            dismissButton = { TextButton(onClick = { pendingMacro = null }) { Text("Cancel") } }
        )
    }
    closing?.let { tab ->
        GlassAlertDialog(onDismissRequest = { closing = null },
            title = { Text("Close " + tab.title + "?") },
            text = { Text(if (tab.state == SessionState.ENDED) "Remove this tab and its saved output."
                else "This ends the shell and deletes its saved output. Return to the deck to keep it open.") },
            confirmButton = { TextButton(onClick = { closing = null; onCloseTab(tab.termId) }) { Text("Close tab") } },
            dismissButton = { TextButton(onClick = { closing = null }) { Text("Cancel") } })
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { handleShortcut(it.nativeKeyEvent) }
            .background(BastionColors.Void)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // --- Top Session Tab Bar ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glassSeam(atTop = false)
                .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BastionPill(label = "Deck", selected = false, onClick = onBackToDeck)
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSel = tab.termId == activeTab?.termId
                    val requester = remember(tab.termId) { BringIntoViewRequester() }
                    LaunchedEffect(isSel, requester) {
                        if (isSel) {
                            withFrameNanos { }
                            requester.bringIntoView()
                        }
                    }
                    Row(
                        modifier = Modifier
                            .bringIntoViewRequester(requester)
                            .glassPill(isSel)
                            .combinedClickable(
                                onClickLabel = if (isSel) "Customize tab" else "Select tab",
                                onClick = { if (isSel) customTab = tab else onSelectTab(tab.termId) },
                                onLongClickLabel = "Customize tab", onLongClick = { customTab = tab }
                            )
                            .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (tab.marker != TabMarker.Default) {
                            Box(Modifier.size(8.dp).background(Color(tab.marker.ink), CircleShape))
                        }
                        Text(
                            text = tab.tabLabel(tabs),
                            modifier = Modifier.widthIn(max = 214.dp),
                            overflow = TextOverflow.Ellipsis,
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
            if (activeTab?.kind == SessionKind.AGENT) {
                hosts.find { it.id == activeTab.hostId }?.let { host ->
                    BastionPill("RDP", onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        onDesktop(host)
                    })
                }
                TextButton(onClick = { keyboard?.hide(); memoryPage = MemoryPage.Session },
                    modifier = Modifier.padding(end = 4.dp)) { Text("Memory", style = BastionType.Label) }
            }
        }

        if (activeTab != null && activeTab.statusText.isNotBlank()) {
            SessionNotice(activeTab, activeTab.hostId in connecting, onRetry = { onRetry(activeTab) },
                onOutput = { memoryPage = MemoryPage.Output }, onRecover = { memoryPage = MemoryPage.Session })
        }
        if (activeTab != null && memoryErrors[activeTab.termId] != null) {
            Text(memoryErrors.getValue(activeTab.termId), style = BastionType.TermSm, color = BastionColors.StatusWarn,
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
                            onSelectLine = { offset, row -> if (!reading) selection = CopyLines.read(activeTab.termId, offset, row) },
                            onTapFocus = {
                                if (!reading && activeTab.state == SessionState.ATTACHED) {
                                    scrollOffset = 0
                                    if (promptBarOpen || addingMacro) {
                                        tappedTerminal = true
                                        promptBarOpen = false
                                        addingMacro = false
                                    } else inputViewRef?.focusAndShowKeyboard()
                                }
                            }
                        )

                        // Never rebind an old IME connection to a different shell.
                        if (rawInput) key(activeTab.termId, activeTab.connId, activeTab.epoch) {
                            AndroidView(
                                factory = { TerminalInputView(it).also { view -> inputViewRef = view } },
                                update = { view ->
                                    view.onShortcut = ::handleShortcut
                                    view.onCommitText = { sendTextWithMods(activeTab, it) }
                                    view.onBackspace = { onSendBytes(activeTab, byteArrayOf(TerminalKeys.BACKSPACE)) }
                                    view.onEnter = { onSendBytes(activeTab, byteArrayOf(13)) }
                                    view.onTab = { onRequestComplete(activeTab) }
                                    view.onEscape = { onSendBytes(activeTab, byteArrayOf(27)) }
                                    view.onArrow = { dir, ctrl, alt, shift -> sendArrow(activeTab, dir, ctrl, alt, shift) }
                                    view.onPasteText = { requestPaste(it) }
                                    view.onPasteClipboard = ::pasteClipboard
                                },
                                modifier = Modifier.size(1.dp)
                            )
                        }
                        if (activeTab.state == SessionState.ENDED) {
                            SavedOutputFallback(activeTab, memory)
                        }
                        if (reading) key(activeTab.termId) {
                            ConversationReader(activeTab, fontSp, renderTick, ::toggleChat)
                        }
                        if (!reading && scrollOffset > 0 && activeTab.state == SessionState.ATTACHED) {
                            BastionPill("Back to live", selected = true, onClick = { scrollOffset = 0 },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(text = "No active sessions.", style = BastionType.TermSm)
                        }
                    }
                }

                if (sidePanel) key(activeTab.hostId) {
                    val host = hosts.find { it.id == activeTab.hostId }
                    val mode = host?.let { appearance.hostMode(it.id) } ?: appearance.mode
                    WorkstationPanel(host, snapshots[activeTab.hostId], mode != ArtMode.OFF)
                }
            }
        }
        // Keep drafts and modifier state isolated between sessions.
        if (activeTab != null && activeTab.state == SessionState.ATTACHED) {
            key(activeTab.termId) {
                CompletionBar(
                    tabId = activeTab.termId,
                    pins = pins,
                    chat = reading,
                    onChat = ::toggleChat,
                    onCustomize = { customTab = activeTab },
                    suggestions = suggestions,
                    remote = activeTab.kind == SessionKind.AGENT,
                    picker = activeTab.picker != null,
                    macros = macros,
                    history = history,
                    ctrlArmed = ctrlArmed,
                    altArmed = altArmed,
                    promptBarOpen = promptBarOpen,
                    addingMacro = addingMacro,
                    onMacroEditor = { addingMacro = it },
                    autoFocus = !desktopVisible,
                    onToggleCtrl = { ctrlArmed = !ctrlArmed },
                    onToggleAlt = { altArmed = !altArmed },
                    onTogglePromptBar = {
                        ctrlArmed = false
                        altArmed = false
                        chat = false
                        addingMacro = false
                        promptBarOpen = !promptBarOpen
                    },
                    onApplySuggestion = { onApplySuggestion(activeTab, it) },
                    onRunMacro = { deleting = false; pendingMacro = it },
                    onAddMacro = onAddMacro,
                    onDeleteMacro = { deleting = true; pendingMacro = it },
                    onRunHistory = { onRunHistory(activeTab, it) },
                    onRequestTabComplete = { onRequestComplete(activeTab) },
                    onPasteClipboard = ::pasteClipboard,
                    onSelectLines = { selection = CopyLines.read(activeTab.termId, scrollOffset, null) },
                    onSendRaw = {
                        ctrlArmed = false
                        altArmed = false
                        onSendBytes(activeTab, it)
                    },
                    onArrow = { dir, alt -> sendArrow(activeTab, dir, alt = alt) },
                    promptDraft = drafts[activeTab.termId].orEmpty(),
                    onDraftChange = {
                        if (it.isEmpty()) drafts.remove(activeTab.termId) else drafts[activeTab.termId] = it
                    },
                    onSendPromptLine = { requestPaste(it, submit = true) }
                )
            }
        }
    }
}
