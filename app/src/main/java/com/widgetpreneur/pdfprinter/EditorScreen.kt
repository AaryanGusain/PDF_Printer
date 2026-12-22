package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

private data class Placement(val text: String, val existing: PdfNote?)
private data class TextDialog(val existing: PdfNote?)

@Composable
fun EditorScreen(document: OpenDocument, session: EditorState, model: WorkspaceModel) {
    var pagesOpen by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<TextDialog?>(null) }
    var placement by remember { mutableStateOf<Placement?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val page = session.current
    val initial = session.initial.first { it.source == page.source }
    val preview = loadPreview(document.file, page.source) { model.engine.editorThumbnail(document.file, initial) }
    val largeText = LocalDensity.current.fontScale >= 1.45f

    fun place(x: Float, y: Float) {
        val pending = placement ?: return
        val note = pending.existing
        session.putNote(if (note == null) page.noteAt(pending.text, x, y) else page.noteAt(pending.text, x, y, note.id))
        placement = null
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap != null) EditCanvas(page, bitmap, "Page " + (session.currentIndex + 1) + " preview") { x, y ->
                if (session.canAnnotate) {
                    if (placement != null) place(x, y)
                    else page.notes.lastOrNull { page.placement(it).contains(x, y) }?.let { draft = TextDialog(it) }
                }
            } else PreviewStatus(preview)
        }
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(11.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (placement != null) {
                Text("Tap the page to place your text.", fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { placement = null }) { Text("Cancel") }
                    TextButton(onClick = { place(.5f, .5f) }) { Text("Place in center") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconButton(enabled = session.currentIndex > 0, onClick = { session.select(session.currentIndex - 1) }) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous page")
                    }
                    Text("Page " + (session.currentIndex + 1) + " of " + session.pages.size)
                    IconButton(enabled = session.currentIndex < session.pages.lastIndex, onClick = { session.select(session.currentIndex + 1) }) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next page")
                    }
                }
                val actions = @Composable {
                    OutlinedButton(enabled = session.canAnnotate, onClick = { draft = TextDialog(null) }) {
                        Icon(Icons.Rounded.TextFields, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Add Text")
                    }
                    OutlinedButton(onClick = { pagesOpen = true }) {
                        Icon(Icons.Rounded.Layers, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Pages")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreHoriz, "Page actions") }
                        DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(enabled = session.canOrganize, text = { Text("Rotate page") },
                                leadingIcon = { Icon(Icons.Rounded.RotateRight, null) },
                                onClick = { session.update(page.copy(rotation = (page.rotation + 90) % 360)); menuOpen = false })
                            page.notes.forEach { note ->
                                DropdownMenuItem(enabled = session.canAnnotate, text = { Text(note.text.take(45)) },
                                    onClick = { menuOpen = false; draft = TextDialog(note) })
                            }
                        }
                    }
                }
                if (largeText) Column(horizontalAlignment = Alignment.CenterHorizontally) { actions() }
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) { actions() }
                PrimaryAction("Save a Copy", icon = Icons.Rounded.Save, enabled = session.dirty) { model.saveEdit(document, session) }
            }
        }
    }
    if (pagesOpen) PageOrganizer(session) { pagesOpen = false }
    draft?.let { dialog ->
        val existing = dialog.existing
        TextNoteDialog(existing, onDismiss = { draft = null },
            save = { text ->
                if (existing == null) placement = Placement(text, null)
                else {
                    val bounds = page.placement(existing)
                    session.putNote(page.noteAt(text, bounds.centerX(), bounds.centerY(), existing.id))
                }
                draft = null
            },
            onMove = { text -> placement = Placement(text, existing); draft = null },
            onRemove = {
                session.update(page.copy(notes = page.notes.filterNot { it.id == existing?.id }))
                draft = null
            }
        )
    }
}

@Composable
private fun EditCanvas(page: EditablePage, bitmap: Bitmap, description: String, onTap: (Float, Float) -> Unit) {
    val updatedTap = rememberUpdatedState(onTap)
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val overlays = remember(page.notes) { page.notes.associate { it.id to notePreviewBitmap(it).asImageBitmap() } }
    Canvas(Modifier.aspectRatio((page.displayedWidth / page.displayedHeight).coerceIn(.15f, 7f))
        .background(Color.White).semantics { contentDescription = description }
        .pointerInput(page.source) {
            detectTapGestures { tap ->
                updatedTap.value((tap.x / size.width).coerceIn(0f, 1f), (tap.y / size.height).coerceIn(0f, 1f))
            }
        }) {
        val delta = (page.rotation - page.originalRotation).toFloat()
        drawTurned(image, delta, Offset(size.width / 2, size.height / 2), size.width, size.height)
        page.notes.forEach { note ->
            val region = page.placement(note)
            val layer = overlays[note.id] ?: return@forEach
            val center = Offset(region.centerX() * size.width, region.centerY() * size.height)
            drawTurned(layer, page.rotation.toFloat(), center, region.width() * size.width, region.height() * size.height)
        }
    }
}

private fun DrawScope.drawTurned(image: ImageBitmap, degrees: Float, pivot: Offset, shownWidth: Float, shownHeight: Float) {
    val quarterTurn = abs(degrees) % 180f != 0f
    val width = if (quarterTurn) shownHeight else shownWidth
    val height = if (quarterTurn) shownWidth else shownHeight
    rotate(degrees, pivot = pivot) {
        drawImage(image, dstOffset = IntOffset((pivot.x - width / 2).roundToInt(), (pivot.y - height / 2).roundToInt()),
            dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)))
    }
}

@Composable
private fun PageOrganizer(session: EditorState, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Pages") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(session.pages.size) { index ->
                    val name = "Page " + (index + 1)
                    Row(
                        Modifier.fillMaxWidth().background(
                            if (session.currentIndex == index) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(10.dp)
                        ).padding(start = 7.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(name, Modifier.weight(1f).clickable { session.select(index); onClose() }.padding(vertical = 14.dp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton(enabled = session.canOrganize && index > 0, onClick = { session.move(index, -1) }) {
                            Icon(Icons.Rounded.ArrowUpward, "Move " + name.lowercase() + " up")
                        }
                        IconButton(enabled = session.canOrganize && index < session.pages.lastIndex, onClick = { session.move(index, 1) }) {
                            Icon(Icons.Rounded.ArrowDownward, "Move " + name.lowercase() + " down")
                        }
                        IconButton(enabled = session.canOrganize && session.pages.size > 1, onClick = { session.delete(index) }) {
                            Icon(Icons.Rounded.DeleteOutline, "Remove " + name.lowercase())
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Done") } })
}

@Composable
private fun TextNoteDialog(existing: PdfNote?, onDismiss: () -> Unit, save: (String) -> Unit,
                           onMove: (String) -> Unit, onRemove: () -> Unit) {
    var draft by remember(existing?.id) { mutableStateOf(existing?.text.orEmpty()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "Add Text" else "Edit Text") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                OutlinedTextField(draft, { draft = it.take(320) }, label = { Text("Text") }, minLines = 3, maxLines = 6)
                if (existing != null) {
                    TextButton(enabled = draft.isNotBlank(), onClick = { onMove(draft.trim()) }) { Text("Move text box") }
                    TextButton(onClick = onRemove) { Text("Remove text box", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.isNotBlank(), onClick = { save(draft.trim()) }) { Text(if (existing == null) "Place" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
