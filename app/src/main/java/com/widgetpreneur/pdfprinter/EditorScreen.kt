package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withSave
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.runtime.produceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private class TextToChange(val at: PagePoint?)
internal data class Placement(val text: String, val existing: PdfNote?)

@Composable
fun EditorScreen(document: OpenDocument, session: EditorState, model: WorkspaceModel) {
    var pagesOpen by remember { mutableStateOf(false) }
    val placement = session.placement
    var menuOpen by remember { mutableStateOf(false) }
    val page = session.current
    val initial = session.initial.first { it.source == page.source }
    val preview = loadPreview(document.file, page.source) { model.engine.editorThumbnail(document.file, initial) }
    val largeText = LocalDensity.current.fontScale >= 1.45f

    val mayChangeText = document.security?.refusal(PdfUse.CONTENT) == null
    // Only helps to hit a line. Where the page can’t be read, "Change Text" opens the screen that says why.
    val lines by produceState(emptyList<PdfContentItem>(), document.file, page.source, mayChangeText) {
        value = emptyList()
        if (mayChangeText) value = withContext(Dispatchers.IO) {
            try { model.engine.contentItems(document.file, page.source).filterIsInstance<PdfContentItem.Text>() }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { emptyList() }
        }
    }
    /** Waits for an answer: the text that was tapped can only be changed in a copy that has the other changes. */
    var savingFirst by remember { mutableStateOf<TextToChange?>(null) }
    fun changeText(at: PagePoint?) {
        if (session.dirty && mayChangeText) savingFirst = TextToChange(at) else model.editContent(document, page.source, at)
    }

    fun change(note: PdfNote) {
        session.style = note.style
        session.dialog = Draft(note, note.text)
    }

    fun place(x: Float, y: Float) {
        val pending = session.placement ?: return
        val note = pending.existing
        session.putNote(if (note == null) page.noteAt(pending.text, x, y, style = session.style) else page.noteAt(pending.text, x, y, note.id, session.style))
        session.placement = null
    }

    PageWorkspace(spacing = 0.dp, page = { room ->
        Box(room.padding(12.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap != null) EditCanvas(page, bitmap, "Page " + (session.currentIndex + 1) + " preview") { x, y, reachX, reachY ->
                val note = if (session.canAnnotate && placement == null) page.noteNear(x, y, reachX, reachY) else null
                when {
                    placement != null -> place(x, y)
                    note != null -> change(note)
                    // The lines were found on the page as it is in the file, before it was turned here.
                    lines.at(PagePoint(x, y).turned((360 + page.originalRotation - page.rotation) % 360)) != null -> changeText(PagePoint(x, y))
                }
            } else PreviewStatus(preview)
        }
    }, below = {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(11.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (placement != null) {
                Text("Tap the page to place your text.", fontWeight = FontWeight.SemiBold)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { session.placement = null }) { Text("Cancel") }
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
                if (lines.isNotEmpty()) Text("Tap a line on the page to change its words.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val actions = @Composable {
                    OutlinedButton(onClick = { changeText(null) }) {
                        Icon(Icons.Rounded.EditNote, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Change Text")
                    }
                    OutlinedButton(enabled = session.canAnnotate, onClick = { session.dialog = Draft(null) }) {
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
                                    onClick = { menuOpen = false; change(note) })
                            }
                        }
                    }
                }
                if (largeText) Column(horizontalAlignment = Alignment.CenterHorizontally) { actions() }
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally)) { actions() }
                PrimaryAction("Save a Copy", icon = Icons.Rounded.Save, enabled = session.dirty) { model.saveEdit(document, session) }
            }
        }
    })
    savingFirst?.let { wanted ->
        AppDialog("Save your changes first?", { savingFirst = null },
            confirmButton = { TextButton(onClick = { savingFirst = null; model.saveEditAndChangeText(document, session, wanted.at) }) { Text("Save and continue") } },
            dismissButton = { TextButton(onClick = { savingFirst = null }) { Text("Cancel") } }) {
            Text("What you did here is saved as a copy. Then you can change the printed text in that copy.")
        }
    }
    if (pagesOpen) PageOrganizer(document.file, session, model.engine) { pagesOpen = false }
    session.dialog?.let { typing ->
        val existing = typing.subject
        TextNoteDialog(session, typing, onDismiss = { session.dialog = null },
            save = { text ->
                if (existing == null) session.placement = Placement(text, null)
                else session.putNote(page.rewritten(existing, text, session.style))
                session.dialog = null
            },
            onMove = { text -> session.placement = Placement(text, existing); session.dialog = null },
            onRemove = {
                session.update(page.copy(notes = page.notes.filterNot { it.id == existing?.id }))
                session.dialog = null
            }
        )
    }
}

@Composable
private fun EditCanvas(page: EditablePage, bitmap: Bitmap, description: String, onTap: (x: Float, y: Float, reachX: Float, reachY: Float) -> Unit) {
    val updatedTap = rememberUpdatedState(onTap)
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(Modifier.aspectRatio(page.shape)
        .background(Color.White).semantics { contentDescription = description }
        .pointerInput(page.source) {
            detectTapGestures { tap ->
                val reach = 24.dp.toPx()
                updatedTap.value((tap.x / size.width).coerceIn(0f, 1f), (tap.y / size.height).coerceIn(0f, 1f), reach / size.width, reach / size.height)
            }
        }) {
        drawEdited(page, image)
    }
}

internal val EditablePage.shape: Float get() = (displayedWidth / displayedHeight).coerceIn(.15f, 7f)

/** The page as it will be saved: turned, and with its text boxes. */
internal fun DrawScope.drawEdited(page: EditablePage, image: ImageBitmap) {
    drawTurned(image, (page.rotation - page.originalRotation).toFloat(), Offset(size.width / 2, size.height / 2), size.width, size.height)
    val scale = size.width / page.displayedWidth
    page.notes.forEach { note ->
        val region = page.placement(note)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                translate(region.centerX() * size.width, region.centerY() * size.height)
                rotate((page.rotation - note.angle).toFloat())
                scale(scale, scale)
                translate(-note.uprightWidth / 2, -note.uprightHeight / 2)
                note.draw(this)
            }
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
private fun TextNoteDialog(session: EditorState, typing: Draft<PdfNote?>, onDismiss: () -> Unit, save: (String) -> Unit,
                           onMove: (String) -> Unit, onRemove: () -> Unit) {
    val existing = typing.subject
    val draft = typing.text
    val style = session.style
    AppDialog(if (existing == null) "Add Text" else "Edit Text", onDismiss, closeOutside = false, confirmButton = {
        TextButton(enabled = draft.isNotBlank(), onClick = { save(draft.trim()) }) { Text(if (existing == null) "Place" else "Save") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        OutlinedTextField(draft, { typing.text = it.take(320) }, Modifier.fillMaxWidth(), label = { Text("Text") }, minLines = 2, maxLines = 6)
        SettingChoices("Size", (TextBoxStyle.SIZES + style.size).distinct().sorted(), style.size, { it.roundToInt().toString() }) { session.style = style.copy(size = it) }
        SettingChoices("Color", TextInk.entries, style.ink, TextInk::label) { session.style = style.copy(ink = it) }
        SettingChoices("Background", TextFill.entries, style.fill, TextFill::label) { session.style = style.copy(fill = it) }
        if (existing != null) {
            TextButton(enabled = draft.isNotBlank(), onClick = { onMove(draft.trim()) }) { Text("Move text box") }
            TextButton(onClick = onRemove) { Text("Remove text box", color = MaterialTheme.colorScheme.error) }
        }
    }
}
