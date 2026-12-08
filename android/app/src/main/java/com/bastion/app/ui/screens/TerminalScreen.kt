package com.bastion.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bastion.app.data.*
import com.bastion.app.ui.components.CompletionBar
import com.bastion.app.ui.components.TerminalCanvas
import com.bastion.app.ui.components.TerminalInputView
import com.bastion.app.ui.theme.*

/**
 * Full-screen OLED VT100 terminal view with:
 * - Multi-session tab bar (Local Rust shell, bastion-agent PowerShell/CMD/WSL/Harnesses, Standard SSH).
 * - Native Android raw TerminalInputView (zero auto-cap, zero swallowed chars, zero predictive interference).
 * - 3-Layer Floating CompletionBar directly above IME.
 */
@Composable
fun TerminalScreen(
    tabs: List<TerminalTab>,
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
    onPasteClipboard: (TerminalTab) -> Unit,
    onCopyViewport: (TerminalTab) -> Unit,
    onSendPromptLine: (TerminalTab, String) -> Unit
) {
    val activeTab = tabs.find { it.termId == activeTermId } ?: tabs.firstOrNull()
    var ctrlArmed by remember { mutableStateOf(false) }
    var altArmed by remember { mutableStateOf(false) }
    var promptBarOpen by remember(activeTab?.termId) {
        mutableStateOf(activeTab?.isHarness == true)
    }

    var inputViewRef by remember { mutableStateOf<TerminalInputView?>(null) }

    // Keep latest callbacks bound into native TerminalInputView cleanly
    val latestTab by rememberUpdatedState(activeTab)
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
                            .clickable { onCloseTab(tab.termId) }
                            .padding(horizontal = 3.dp)
                    )
                }
            }
            BastionPill(label = "+ Local", selected = false, onClick = onNewLocalTab)
        }

        // --- Live 120Hz OLED VT100 Terminal Surface ---
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (activeTab != null) {
                TerminalCanvas(
                    termId = activeTab.termId,
                    renderTick = renderTick,
                    fontSp = fontSp,
                    onFontSpChange = onFontSpChange,
                    onGridResized = { c, r -> onGridResized(activeTab, c, r) },
                    onTapFocus = {
                        inputViewRef?.focusAndShowKeyboard()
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
                            view.post { view.focusAndShowKeyboard() }
                        }
                    },
                    update = { view ->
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

        // --- 3-Layer Floating Completion & Extra-Key Bar ---
        if (activeTab != null) {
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
                onPasteClipboard = { onPasteClipboard(activeTab) },
                onCopyViewport = { onCopyViewport(activeTab) },
                onSendRaw = { onSendBytes(activeTab, it) },
                onSendPromptLine = { onSendPromptLine(activeTab, it) }
            )
        }
    }
}
