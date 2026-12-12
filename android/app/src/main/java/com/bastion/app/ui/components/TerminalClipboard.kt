package com.bastion.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.bastion.app.ui.theme.GlassAlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.theme.BastionColors
import com.bastion.app.ui.theme.BastionType
import org.json.JSONObject

internal data class CopyLines(val lines: List<String>, val first: Int, val rows: Int, val anchor: Int?) {
    companion object {
        fun read(termId: Long, offset: Int, row: Int?): CopyLines? {
            val data = JSONObject(BastionNative.termCopyLines(termId, offset))
            val array = data.optJSONArray("lines") ?: return null
            val first = data.getInt("first")
            return CopyLines(List(array.length()) { array.getString(it) }, first, data.getInt("rows"),
                row?.let { (it + first).coerceIn(0, array.length() - 1) })
        }
    }
}

@Composable
internal fun SelectLinesDialog(data: CopyLines, title: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var first by remember(data) { mutableStateOf(data.anchor) }
    var last by remember(data) { mutableStateOf(data.anchor) }
    val range = first?.let { minOf(it, last ?: it)..maxOf(it, last ?: it) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = data.first)
    fun copy(lines: List<String>) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Bastion terminal", lines.joinToString("\n")))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        onDismiss()
    }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select lines · $title", style = BastionType.Heading) },
        text = {
            Column {
                Text(if (first == null) "Tap the first line." else "Tap the last line to extend the selection.",
                    style = BastionType.TermSm)
                Spacer(Modifier.height(8.dp))
                LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    itemsIndexed(data.lines) { index, line ->
                        val inRange = range?.contains(index) == true
                        Text(
                            line.ifEmpty { " " }, style = BastionType.Term,
                            modifier = Modifier.fillMaxWidth()
                                .background(if (inRange) BastionColors.Selection else BastionColors.Void)
                                .drawBehind {
                                    if (inRange) drawRect(BastionColors.Bone, size = Size(2.dp.toPx(), size.height))
                                }
                                .semantics { selected = inRange }
                                .clickable {
                                    if (first == null) first = index
                                    last = index
                                }.padding(4.dp)
                        )
                    }
                }
                Row {
                    TextButton(onClick = { first = null; last = null }, enabled = first != null) { Text("Reset") }
                    TextButton(onClick = { copy(data.lines.drop(data.first).take(data.rows)) }) { Text("Copy view") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { range?.let { copy(data.lines.slice(it)) } }, enabled = range != null) {
                val count = range?.count() ?: 0
                Text(if (count == 1) "Copy line" else if (count > 1) "Copy $count lines" else "Copy")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Treat clipboard contents as text. Terminal controls, including injected bracket delimiters,
 * have no place in a paste. Tabs and line breaks survive normalization. */
internal fun pasteText(raw: String): String =
    raw.replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || it == '\t' || !it.isISOControl() }

internal fun encodePaste(text: String, bracketed: Boolean): ByteArray {
    val content = text.replace('\n', '\r')
    return (if (bracketed) "\u001b[200~$content\u001b[201~" else content).toByteArray(Charsets.UTF_8)
}

@Composable
internal fun PastePreview(
    title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit, submit: Boolean = false
) {
    GlassAlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (submit) "Send to $title?" else "Paste into $title?", style = BastionType.Heading) },
        text = {
            Column {
                Text("${text.count { it == '\n' } + 1} lines", style = BastionType.TermSm)
                Spacer(Modifier.height(8.dp))
                Text(text, style = BastionType.Term, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
                    .background(BastionColors.Void).verticalScroll(rememberScrollState()).padding(8.dp))
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (submit) "Send" else "Paste") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
