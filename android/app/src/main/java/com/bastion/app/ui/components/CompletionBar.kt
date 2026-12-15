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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.bastion.app.data.CompletionSuggestion
import com.bastion.app.data.ScriptMacro
import com.bastion.app.data.Shortcut
import com.bastion.app.data.appendSpeech
import com.bastion.app.ui.theme.BastionColors
import com.bastion.app.ui.theme.BastionShapes
import com.bastion.app.ui.theme.BastionType
import com.bastion.app.ui.theme.GlassEdge
import com.bastion.app.ui.theme.blackGlass
import com.bastion.app.ui.theme.glassPill
import com.bastion.app.ui.theme.glassSeam

/** The top row switches between command hints, saved actions and a local writing surface. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CompletionBar(
    tabId: Long,
    pins: List<Shortcut>,
    chat: Boolean,
    onChat: () -> Unit,
    onCustomize: () -> Unit,
    suggestions: List<CompletionSuggestion>,
    macros: List<ScriptMacro>,
    history: List<String>,
    remote: Boolean,
    picker: Boolean,
    ctrlArmed: Boolean,
    altArmed: Boolean,
    promptBarOpen: Boolean,
    addingMacro: Boolean,
    onMacroEditor: (Boolean) -> Unit,
    autoFocus: Boolean,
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
    onSelectLines: () -> Unit,
    onSendRaw: (ByteArray) -> Unit,
    onArrow: (Char, Boolean) -> Unit,
    promptDraft: String,
    onDraftChange: (String) -> Unit,
    onSendPromptLine: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var macroNameDraft by remember { mutableStateOf("") }
    var macroCmdDraft by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassSeam()
    ) {
        if (!promptBarOpen) Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (suggestions.isNotEmpty() && !addingMacro) {
                suggestions.forEachIndexed { idx, item ->
                    val highlighted = idx == 0
                    Row(
                        modifier = Modifier
                            .glassPill(selected = highlighted)
                            .clickable(role = Role.Button, onClickLabel = "Insert suggestion") { onApplySuggestion(item) }
                            .heightIn(min = 36.dp)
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
                        val badge = when (item.kind.lowercase()) {
                            "path", "provideritem" -> "FILE"
                            "dir", "providercontainer" -> "DIR"
                            "parametername" -> "FLAG"
                            "parametervalue", "arg" -> "ARG"
                            "macro" -> "MACRO"
                            else -> null
                        }
                        if (badge != null) Text(
                            text = badge,
                            style = BastionType.Badge,
                            color = if (highlighted) BastionColors.Bone else BastionColors.Steel400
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
                        .glassPill(selected = addingMacro)
                        .clickable(role = Role.Button) { onMacroEditor(!addingMacro) }
                        .semantics { contentDescription = if (addingMacro) "Close macro editor" else "Add macro" }
                        .size(36.dp),
                    contentAlignment = Alignment.Center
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
                            .glassPill()
                            .combinedClickable(
                                role = Role.Button,
                                onClickLabel = "Preview command",
                                onClick = { onRunMacro(m) },
                                onLongClickLabel = "Delete macro",
                                onLongClick = { onDeleteMacro(m) }
                            )
                            .heightIn(min = 36.dp)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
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
                                .glassPill()
                                .clickable(role = Role.Button, onClickLabel = "Insert command") { onRunHistory(cmd) }
                                .heightIn(min = 36.dp)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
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
        if (addingMacro && !promptBarOpen) {
            val focus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(focus) {
                focus.requestFocus()
                keyboard?.show()
            }
            val name = macroNameDraft.trim()
            val command = macroCmdDraft.trim()
            val ready = name.isNotEmpty() && command.isNotEmpty()
            val replacing = macros.any { it.name.equals(name, ignoreCase = true) }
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
                    onValueChange = { macroNameDraft = it.filterNot(Char::isWhitespace) },
                    placeholder = "tag",
                    editor = Modifier.focusRequester(focus).semantics { contentDescription = "Macro name" },
                    modifier = Modifier.width(82.dp)
                )
                InlineDraftBox(
                    value = macroCmdDraft,
                    onValueChange = { macroCmdDraft = it },
                    placeholder = "command",
                    editor = Modifier.semantics { contentDescription = "Macro command" },
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .blackGlass(edge = if (ready) GlassEdge.Active else GlassEdge.Disabled)
                        .clickable(enabled = ready, role = Role.Button) {
                            onAddMacro(name, command)
                            macroNameDraft = ""
                            macroCmdDraft = ""
                            onMacroEditor(false)
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (replacing) "Replace" else "Save", style = BastionType.Label,
                        color = if (ready) BastionColors.Bone else BastionColors.Steel400)
                }
            }
        }

        if (promptBarOpen) {
            val focus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(focus, autoFocus) {
                if (autoFocus) {
                    focus.requestFocus()
                    keyboard?.show()
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InlineDraftBox(
                    value = promptDraft,
                    onValueChange = onDraftChange,
                    placeholder = if (chat) "Message this session" else "Write a message",
                    maxLines = 4,
                    modifier = Modifier.weight(1f),
                    editor = Modifier.focusRequester(focus)
                        .semantics { contentDescription = "Message draft" }
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && it.isAltPressed && it.key == Key.DirectionUp) {
                                onArrow('A', true)
                                true
                            } else false
                        },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = true)
                )
                DictationButton(tabId) { words -> onDraftChange(appendSpeech(promptDraft, words)) }
                val ready = promptDraft.isNotBlank()
                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .blackGlass(edge = if (ready) GlassEdge.Active else GlassEdge.Disabled)
                        .clickable(enabled = ready, role = Role.Button) { onSendPromptLine(promptDraft) }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Send", style = BastionType.Label,
                        color = if (ready) BastionColors.Bone else BastionColors.Steel400)
                }
            }
        }

        // Keep Write and the remote Alt+Up shortcut within reach on the cover display.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExtraKey("Write", selected = promptBarOpen) { onTogglePromptBar() }
            if (remote) ExtraKey("Alt ↑", description = "Alt plus Up") { onArrow('A', true) }
            if (remote) {
                ExtraKey(if (chat) "Term" else "Chat", selected = chat) { onChat() }
                pins.forEach { key -> ExtraKey(key.label) { onSendRaw(key.sequence.toByteArray()) } }
            }
            if (picker || chat) {
                ExtraKey("↑", description = "Up") { onArrow('A', false) }
                ExtraKey("↓", description = "Down") { onArrow('B', false) }
                ExtraKey("Enter") { onSendRaw(byteArrayOf(13)) }
            }
            if (remote) ExtraKey("ESC") { onSendRaw(byteArrayOf(0x1B)) }
            ExtraKey("TAB", accent = true) { onRequestTabComplete() }
            if (!remote) ArrowKeys(onArrow)
            ExtraKey("CTRL", selected = ctrlArmed) { onToggleCtrl() }
            if (remote) ExtraKey("ALT", selected = altArmed) { onToggleAlt() }
            if (promptBarOpen && remote) {
                QuickActionKey("y", BastionColors.StatusOnline) { onSendRaw("y\r".toByteArray()) }
                QuickActionKey("n", BastionColors.StatusCritical) { onSendRaw("n\r".toByteArray()) }
            }
            ExtraKey("^C", destructive = true) { onSendRaw(byteArrayOf(0x03)) }
            ExtraKey(if (promptBarOpen) "APPEND" else "PASTE") { onPasteClipboard() }
            ExtraKey("SELECT") { onSelectLines() }
            if (remote && !picker && !chat) ArrowKeys(onArrow)
            if (remote) ExtraKey("Keys", description = "Customize tab and pinned keys") { onCustomize() }
            ExtraKey("|") { onSendRaw("|".toByteArray()) }
            ExtraKey("~") { onSendRaw("~".toByteArray()) }
            ExtraKey("/") { onSendRaw("/".toByteArray()) }
            ExtraKey("-") { onSendRaw("-".toByteArray()) }
        }
    }
}

@Composable
private fun ArrowKeys(onArrow: (Char, Boolean) -> Unit) {
    ExtraKey("←", description = "Left") { onArrow('D', false) }
    ExtraKey("↓", description = "Down") { onArrow('B', false) }
    ExtraKey("↑", description = "Up") { onArrow('A', false) }
    ExtraKey("→", description = "Right") { onArrow('C', false) }
}

@Composable
private fun InlineDraftBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    editor: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    Box(
        modifier = modifier
            .clip(BastionShapes.RadiusXs)
            .background(BastionColors.Void)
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
        // Keep IME composition during typing. Put the caret after externally appended speech or paste.
        var editorState by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
        val field = if (editorState.text == value) editorState else TextFieldValue(value, TextRange(value.length))
        SideEffect { if (editorState.text != value) editorState = field }
        BasicTextField(
            value = field,
            onValueChange = {
                editorState = it
                if (it.text != value) onValueChange(it.text)
            },
            textStyle = BastionType.Term.copy(color = BastionColors.Bone),
            cursorBrush = SolidColor(BastionColors.Bone),
            maxLines = maxLines,
            keyboardOptions = keyboardOptions,
            modifier = editor.fillMaxWidth()
        )
    }
}

@Composable
private fun ExtraKey(
    label: String,
    selected: Boolean = false,
    accent: Boolean = false,
    destructive: Boolean = false,
    description: String = label,
    onClick: () -> Unit
) {
    val edge = when {
        selected -> GlassEdge.Active
        destructive -> GlassEdge.Danger
        accent -> GlassEdge.Panel
        else -> GlassEdge.Standard
    }
    val fg = when {
        selected || accent -> BastionColors.Bone
        destructive -> BastionColors.StatusCritical
        else -> BastionColors.Steel300
    }
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .widthIn(min = 44.dp)
            .blackGlass(edge = edge)
            .semantics { if (description != label) contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick)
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
            .heightIn(min = 44.dp)
            .widthIn(min = 44.dp)
            .blackGlass()
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = BastionType.Term, color = color)
    }
}
