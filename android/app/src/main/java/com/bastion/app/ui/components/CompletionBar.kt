package com.bastion.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.bastion.app.data.CompletionSuggestion
import com.bastion.app.data.ScriptMacro
import com.bastion.app.ui.theme.BastionColors
import com.bastion.app.ui.theme.BastionShapes
import com.bastion.app.ui.theme.BastionType
import kotlinx.coroutines.delay

/**
 * 3-Layer Floating Completion & Control Bar directly above the mobile keyboard:
 *   Layer 1: Live remote shell completions (PowerShell TabExpansion2 / CMD / local) + Macros (+ inline add / long-press remove) + Recent command history.
 *   Layer 2: Optional clean multi-line Harness Prompt composer (`y`, `n`, `Send`) for CLI harnesses.
 *   Layer 3: Compact terminal extra-key strip (ESC, TAB, CTRL, ALT, ^C, PASTE, COPY, arrows, |, ~, /, -, Prompt).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompletionBar(
    suggestions: List<CompletionSuggestion>,
    macros: List<ScriptMacro>,
    history: List<String>,
    ctrlArmed: Boolean,
    altArmed: Boolean,
    promptBarOpen: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onTogglePromptBar: () -> Unit,
    onApplySuggestion: (CompletionSuggestion) -> Unit,
    onRunMacro: (ScriptMacro) -> Unit,
    onAddMacro: (String, String) -> Unit,
    onDeleteMacro: (ScriptMacro) -> Unit,
    onRunHistory: (String) -> Unit,
    onRequestTabComplete: () -> Unit,
    onPasteClipboard: () -> Unit,
    onCopyViewport: () -> Unit,
    onSendRaw: (ByteArray) -> Unit,
    onSendPromptLine: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var promptDraft by remember { mutableStateOf("") }
    var addingMacro by remember { mutableStateOf(false) }
    var macroNameDraft by remember { mutableStateOf("") }
    var macroCmdDraft by remember { mutableStateOf("") }
    var copiedFlash by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFlash) {
        if (copiedFlash) {
            delay(1200)
            copiedFlash = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(BastionColors.Obsidian100)
            .border(1.dp, BastionColors.Hairline)
    ) {
        // --- Layer 1: Live Shell Completions + Saved Script Macros + Recent History ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (suggestions.isNotEmpty()) {
                suggestions.take(14).forEachIndexed { idx, item ->
                    val highlighted = idx == 0
                    Row(
                        modifier = Modifier
                            .clip(BastionShapes.RadiusPill)
                            .background(if (highlighted) BastionColors.VioletWash else BastionColors.Obsidian200)
                            .border(
                                1.dp,
                                if (highlighted) BastionColors.Violet600 else BastionColors.Hairline,
                                BastionShapes.RadiusPill
                            )
                            .clickable { onApplySuggestion(item) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.displayText,
                            style = BastionType.TermSm,
                            color = BastionColors.Bone,
                            maxLines = 1
                        )
                        Text(
                            text = item.kind.uppercase().take(4),
                            style = BastionType.Badge,
                            color = if (highlighted) BastionColors.Violet400 else BastionColors.Steel400
                        )
                    }
                }
            } else {
                Text(
                    text = "MACROS",
                    style = BastionType.Overline,
                    modifier = Modifier.padding(end = 2.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusPill)
                        .background(if (addingMacro) BastionColors.VioletWash else BastionColors.Obsidian200)
                        .border(
                            1.dp,
                            if (addingMacro) BastionColors.Violet600 else BastionColors.Hairline,
                            BastionShapes.RadiusPill
                        )
                        .clickable { addingMacro = !addingMacro }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (addingMacro) "×" else "+",
                        style = BastionType.TermSm,
                        color = BastionColors.Bone
                    )
                }
                macros.forEach { m ->
                    Box(
                        modifier = Modifier
                            .clip(BastionShapes.RadiusPill)
                            .background(BastionColors.Obsidian200)
                            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusPill)
                            .combinedClickable(
                                onClick = { onRunMacro(m) },
                                onLongClick = { onDeleteMacro(m) }
                            )
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "@${m.name}",
                            style = BastionType.TermSm,
                            color = BastionColors.Steel300,
                            maxLines = 1
                        )
                    }
                }

                if (history.isNotEmpty()) {
                    Text(
                        text = "RECENT",
                        style = BastionType.Overline,
                        modifier = Modifier.padding(start = 6.dp, end = 2.dp)
                    )
                    history.take(8).forEach { cmd ->
                        val shortLabel = if (cmd.length > 26) cmd.take(25) + "…" else cmd
                        Box(
                            modifier = Modifier
                                .clip(BastionShapes.RadiusPill)
                                .background(BastionColors.Obsidian200)
                                .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusPill)
                                .clickable { onRunHistory(cmd) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = shortLabel,
                                style = BastionType.TermSm,
                                color = BastionColors.Steel300,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // --- Inline Add Macro Bar ---
        if (addingMacro) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BastionColors.Void)
                    .border(1.dp, BastionColors.Hairline)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InlineDraftBox(
                    value = macroNameDraft,
                    onValueChange = { macroNameDraft = it.replace(" ", "") },
                    placeholder = "tag",
                    modifier = Modifier.width(82.dp)
                )
                InlineDraftBox(
                    value = macroCmdDraft,
                    onValueChange = { macroCmdDraft = it },
                    placeholder = "command (long-press pill to delete)",
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusSm)
                        .background(BastionColors.Violet400)
                        .clickable {
                            val n = macroNameDraft.trim()
                            val c = macroCmdDraft.trim()
                            if (n.isNotEmpty() && c.isNotEmpty()) {
                                onAddMacro(n, c)
                                macroNameDraft = ""
                                macroCmdDraft = ""
                                addingMacro = false
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(text = "Save", style = BastionType.Label, color = BastionColors.OnViolet)
                }
            }
        }

        // --- Layer 2: Compact Harness Prompt Bar (for Codex / Claude / OpenCode / Hermes) ---
        if (promptBarOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BastionColors.Void)
                    .border(1.dp, BastionColors.Hairline)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InlineDraftBox(
                    value = promptDraft,
                    onValueChange = { promptDraft = it },
                    placeholder = "Prompt or command",
                    maxLines = 3,
                    modifier = Modifier.weight(1f)
                )
                QuickActionKey("y", BastionColors.StatusOnline) { onSendRaw("y\r".toByteArray()) }
                QuickActionKey("n", BastionColors.StatusCritical) { onSendRaw("n\r".toByteArray()) }
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusSm)
                        .background(BastionColors.Violet400)
                        .clickable {
                            if (promptDraft.isNotBlank()) {
                                onSendPromptLine(promptDraft)
                                promptDraft = ""
                            } else {
                                onSendRaw("\r".toByteArray())
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = "Send",
                        style = BastionType.Label,
                        color = BastionColors.OnViolet
                    )
                }
            }
        }

        // --- Layer 3: Terminal Extra-Key Strip ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExtraKey("ESC") { onSendRaw(byteArrayOf(0x1B)) }
            ExtraKey("TAB", accent = true) { onRequestTabComplete() }
            ExtraKey("CTRL", selected = ctrlArmed) { onToggleCtrl() }
            ExtraKey("ALT", selected = altArmed) { onToggleAlt() }
            ExtraKey("^C", destructive = true) { onSendRaw(byteArrayOf(0x03)) }
            ExtraKey("PASTE") { onPasteClipboard() }
            ExtraKey(if (copiedFlash) "COPIED" else "COPY", selected = copiedFlash) {
                onCopyViewport()
                copiedFlash = true
            }
            ExtraKey("←") { onSendRaw("\u001B[D".toByteArray()) }
            ExtraKey("↓") { onSendRaw("\u001B[B".toByteArray()) }
            ExtraKey("↑") { onSendRaw("\u001B[A".toByteArray()) }
            ExtraKey("→") { onSendRaw("\u001B[C".toByteArray()) }
            ExtraKey("|") { onSendRaw("|".toByteArray()) }
            ExtraKey("~") { onSendRaw("~".toByteArray()) }
            ExtraKey("/") { onSendRaw("/".toByteArray()) }
            ExtraKey("-") { onSendRaw("-".toByteArray()) }
            ExtraKey("Prompt", selected = promptBarOpen) { onTogglePromptBar() }
        }
    }
}

@Composable
private fun InlineDraftBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    maxLines: Int = 1,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(BastionShapes.RadiusXs)
            .background(BastionColors.Obsidian100)
            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusXs)
            .padding(horizontal = 8.dp, vertical = 7.dp)
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = BastionType.TermSm,
                color = BastionColors.Steel400,
                maxLines = 1
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = BastionType.Term.copy(color = BastionColors.Bone),
            cursorBrush = SolidColor(BastionColors.Violet400),
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ExtraKey(
    label: String,
    selected: Boolean = false,
    accent: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val bg = when {
        selected -> BastionColors.VioletWash
        else -> BastionColors.Obsidian200
    }
    val border = when {
        selected || accent -> BastionColors.Violet600
        destructive -> BastionColors.Oxblood500
        else -> BastionColors.Hairline
    }
    val fg = when {
        selected -> BastionColors.Violet400
        accent -> BastionColors.Bone
        else -> BastionColors.Steel300
    }
    Box(
        modifier = Modifier
            .height(32.dp)
            .widthIn(min = 38.dp)
            .clip(BastionShapes.RadiusSm)
            .background(bg)
            .border(1.dp, border, BastionShapes.RadiusSm)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = BastionType.TermSm, color = fg)
    }
}

@Composable
private fun QuickActionKey(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .widthIn(min = 32.dp)
            .clip(BastionShapes.RadiusSm)
            .background(BastionColors.Obsidian200)
            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusSm)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = BastionType.Term, color = color)
    }
}
