package com.widgetpreneur.pdfprinter

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/** Says where a file is that was just made. Every tool that makes a file ends with this above its result. */
@Composable
internal fun SavedCard(
    saved: SavedFile, file: File, id: String, model: WorkspaceModel, modifier: Modifier = Modifier,
    reduction: PdfSizeReduction? = null, deleteScan: (() -> Unit)? = null,
) {
    var renaming by rememberSaveable(id) { mutableStateOf(false) }
    val folder = model.libraryState.run { placement(id).folderId?.let { id -> folders.firstOrNull { it.id == id }?.name } }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer) {
        val low = lowWindow()
        val actions = @Composable {
            TextButton(onClick = { renaming = true }) { Text("Rename") }
            if (deleteScan != null) TextButton(onClick = deleteScan) { Text("Delete scan") }
        }
        Column(modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))) {
            Row(verticalAlignment = if (low) Alignment.CenterVertically else Alignment.Top) {
                Column(Modifier.weight(1f).padding(start = 12.dp, top = if (low) 0.dp else 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(if (folder == null) "Saved to My Files as “${file.name}”" else "Saved to the folder “$folder” as “${file.name}”",
                        fontWeight = FontWeight.Bold, maxLines = if (low) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                    reduction?.let {
                        val context = LocalContext.current
                        fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
                        Text("${size(it.before)} → ${size(it.after)} · ${size(it.before - it.after)} saved", style = MaterialTheme.typography.bodyMedium)
                    }
                    saved.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                if (low) actions()
                IconButton(onClick = model::hideSaved) { Icon(Icons.Rounded.Close, "Hide message") }
            }
            if (!low) FlowRow { actions() }
        }
    }
    if (renaming) NameDialog("Rename file", "File name", file.nameWithoutExtension, "Save", { renaming = false }) { model.renameOpen(id, file, it) }
}

@Composable
internal fun NameDialog(title: String, label: String, initial: String, button: String, close: () -> Unit, save: (String) -> Unit) {
    // The old name is selected, so that typing replaces it.
    var name by rememberSaveable(initial, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    AppDialog(title, close,
        confirmButton = { TextButton(enabled = cleanName(name.text).isNotBlank(), onClick = { close(); save(name.text) }) { Text(button) } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }) {
        OutlinedTextField(name, { name = it.copy(text = it.text.take(200)) }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(label) }, singleLine = true)
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
