package com.bastion.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.bastion.app.data.HarnessOption
import com.bastion.app.data.SavedHost
import com.bastion.app.ui.theme.*

/**
 * Thin streaming prompt view for host-side HTTP AI endpoints (Ollama / LM Studio / vLLM).
 * Zero phone AI runtime — streams directly over the paired host tunnel.
 */
@Composable
fun HttpHarnessSheet(
    host: SavedHost,
    harness: HarnessOption,
    outputText: String,
    streaming: Boolean,
    errorMsg: String?,
    onSendPrompt: (model: String, prompt: String) -> Unit,
    onClose: () -> Unit
) {
    var selectedModel by remember(harness) { mutableStateOf(harness.models.firstOrNull() ?: "") }
    var prompt by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "${host.name.uppercase()} · HTTP ENDPOINT", style = BastionType.Overline)
                Text(text = harness.label, style = BastionType.Title)
            }
            BastionPill(label = "Close", selected = false, onClick = onClose)
        }

        if (harness.models.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                harness.models.forEach { m ->
                    BastionPill(
                        label = m,
                        selected = m == selectedModel,
                        onClick = { selectedModel = m }
                    )
                }
            }
        }

        BastionCard(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                if (!errorMsg.isNullOrBlank()) {
                    Text(text = errorMsg, style = BastionType.Term, color = BastionColors.StatusCritical)
                } else if (outputText.isEmpty()) {
                    Text(
                        text = if (streaming) "Waiting for host..." else "Endpoint: ${harness.command}",
                        style = BastionType.TermSm
                    )
                } else {
                    Text(text = outputText, style = BastionType.Term, color = BastionColors.Bone)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(BastionShapes.RadiusXs)
                    .background(BastionColors.Obsidian100)
                    .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusXs)
                    .padding(horizontal = 10.dp, vertical = 10.dp)
            ) {
                if (prompt.isEmpty()) {
                    Text(text = "Prompt", style = BastionType.Term, color = BastionColors.Steel400)
                }
                BasicTextField(
                    value = prompt,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = true),
                    onValueChange = { prompt = it },
                    textStyle = BastionType.Term.copy(color = BastionColors.Bone),
                    cursorBrush = SolidColor(BastionColors.Violet400),
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Box(
                modifier = Modifier
                    .clip(BastionShapes.RadiusSm)
                    .background(if (streaming) BastionColors.Obsidian200 else BastionColors.Violet400)
                    .clickable(enabled = !streaming && prompt.isNotBlank()) {
                        onSendPrompt(selectedModel, prompt)
                        prompt = ""
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = if (streaming) "..." else "Send",
                    style = BastionType.Label,
                    color = if (streaming) BastionColors.Steel400 else BastionColors.OnViolet
                )
            }
        }
    }
}
