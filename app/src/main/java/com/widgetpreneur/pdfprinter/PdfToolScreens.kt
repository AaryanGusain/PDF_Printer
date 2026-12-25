package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun MergePdfScreen(draft: PdfMergeDraft, saved: () -> Unit, browse: () -> Unit, merge: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("Add at least two PDFs, then put them in the order you want.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item { ActionRow("My Files", "Add PDFs saved in PDF Printer", Icons.Rounded.Folder, tone = ActionTone.VIOLET, onClick = saved) }
            item { ActionRow("Browse Files", "Add PDFs from your device", Icons.Rounded.FolderOpen, tone = ActionTone.APRICOT, onClick = browse) }
            if (draft.files.isEmpty()) {
                item { EmptyCard("No PDFs selected", "Choose a source to add files.") }
            }
            itemsIndexed(draft.files, key = { index, file -> file.path + ":" + draft.files.take(index).count { it == file } }) { index, file ->
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(15.dp))
                        .padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text((index + 1).toString(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(file.name, Modifier.weight(1f).padding(start = 8.dp), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    IconButton(enabled = index > 0, onClick = { draft.move(index, -1) }) {
                        Icon(Icons.Rounded.ArrowUpward, "Move file " + (index + 1) + " up")
                    }
                    IconButton(enabled = index < draft.files.lastIndex, onClick = { draft.move(index, 1) }) {
                        Icon(Icons.Rounded.ArrowDownward, "Move file " + (index + 1) + " down")
                    }
                    IconButton(onClick = { draft.remove(index) }) {
                        Icon(Icons.Rounded.Close, "Remove file " + (index + 1))
                    }
                }
            }
        }
        PrimaryAction("Merge files", enabled = draft.files.size >= 2, icon = Icons.Rounded.Description, onClick = merge)
    }
}

@Composable
fun ExtractPagesScreen(document: OpenDocument, engine: PdfEngine, extract: (Set<Int>) -> Unit) {
    var selected by rememberSaveable(document.file.path) { mutableStateOf(IntArray(0)) }
    val pages = selected.toSet()

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(document.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(pages.size.toString() + " selected", Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val allSelected = pages.size == document.pages
            TextButton(onClick = { selected = if (allSelected) IntArray(0) else IntArray(document.pages) { it } }) {
                Text(if (allSelected) "Clear selection" else "Select all")
            }
        }
        LazyVerticalGrid(columns = GridCells.Adaptive(128.dp), modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            items(document.pages) { index ->
                val checked = index in pages
                val shape = RoundedCornerShape(14.dp)
                val preview = loadPreview(document.file, index) { engine.thumbnail(document.file, index, maximum = 420) }
                Column(
                    Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                        .selectable(checked, role = Role.Checkbox, onClick = {
                            selected = if (checked) (pages - index).toIntArray() else (pages + index).toIntArray()
                        }).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(Modifier.fillMaxWidth().height(134.dp), contentAlignment = Alignment.Center) {
                        val bitmap = preview.image
                        if (bitmap != null) Image(bitmap.asImageBitmap(), null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else PreviewStatus(preview)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Page " + (index + 1), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        Icon(if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        PrimaryAction("Extract selected pages", enabled = pages.isNotEmpty(), icon = Icons.Rounded.Description) {
            extract(pages)
        }
    }
}
