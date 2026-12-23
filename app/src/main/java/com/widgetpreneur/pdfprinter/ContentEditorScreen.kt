package com.widgetpreneur.pdfprinter

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class PdfContentSession(val scratch: File) {
    var page by mutableIntStateOf(0)
    internal var changes by mutableStateOf<Map<ContentLocation, ContentChange>>(emptyMap())
        private set
    val dirty get() = changes.isNotEmpty()
    /** The part whose replacement is being typed or picked. */
    internal var editing by mutableStateOf<Draft<PdfContentItem>?>(null)
    internal var pickingImage by mutableStateOf<PdfContentItem.Image?>(null)

    internal fun edit(item: PdfContentItem?) {
        editing = item?.let { Draft(it, (changes[it.location] as? ContentChange.Text)?.value ?: (it as? PdfContentItem.Text)?.text.orEmpty()) }
    }

    internal fun set(location: ContentLocation, change: ContentChange?) {
        changes = if (change == null) changes - location else changes + (location to change)
    }
}

private data class ContentPage(val items: List<PdfContentItem>? = null, val error: String? = null)

@Composable
fun ContentEditorScreen(document: OpenDocument, session: PdfContentSession, model: WorkspaceModel) {
    val page = session.page
    var showList by remember { mutableStateOf(false) }
    var images by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = session.pickingImage
        session.pickingImage = null
        if (uri != null && target != null) model.replaceContentImage(session, target.location, uri)
    }
    val state by produceState(ContentPage(), document.file, page) {
        value = ContentPage()
        value = try {
            ContentPage(withContext(Dispatchers.IO) { model.engine.contentItems(document.file, page) })
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (failure: Exception) {
            ContentPage(error = (failure as? FileProblem)?.message ?: "Couldn’t read the editable objects on this page.")
        }
    }
    val editsForPage = remember(session.changes, page) { session.changes.filterKeys { it.page == page } }
    var previewIssue by remember { mutableStateOf<String?>(null) }
    val preview by produceState(PreviewBitmap(), document.file, page, editsForPage) {
        value = PreviewBitmap()
        previewIssue = null
        value = try {
            PreviewBitmap(model.contentPreview(document, session, page, editsForPage))
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (failure: Exception) {
            previewIssue = (failure as? FileProblem)?.message ?: "Couldn’t preview these changes."
            val original = withContext(Dispatchers.IO) {
                runCatching { model.engine.thumbnail(document.file, page, 1500) }.getOrNull()
            }
            PreviewBitmap(original, missing = original == null)
        }
    }
    val editable = state.items.orEmpty().filter { if (images) it is PdfContentItem.Image else it is PdfContentItem.Text }
    val current by rememberUpdatedState(editable)
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { session.page-- }, enabled = page > 0) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Previous page")
            }
            Text("Page " + (page + 1) + " of " + document.pages, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            IconButton(onClick = { session.page++ }, enabled = page + 1 < document.pages) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Next page")
            }
            IconButton(onClick = { showList = true }, enabled = editable.isNotEmpty()) {
                Icon(Icons.AutoMirrored.Rounded.ListAlt, "List editable objects")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!images, onClick = { images = false }, label = { Text("Text") })
            FilterChip(images, onClick = { images = true }, label = { Text("Images") })
        }

        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap == null) PreviewStatus(preview)
            else FittedPdfPage(bitmap, "Edit content page " + (page + 1)) {
                Canvas(Modifier.fillMaxSize().pointerInput(page, images) {
                    detectTapGestures { point ->
                        val x = point.x / size.width
                        val y = point.y / size.height
                        session.edit(current.filter { entry ->
                            val bounds = entry.bounds
                            x in (bounds.left - .014f)..(bounds.right + .014f) &&
                                y in (bounds.top - .012f)..(bounds.bottom + .012f)
                        }.minByOrNull { it.bounds.width * it.bounds.height })
                    }
                }) {
                    for (entry in editable) {
                        val box = entry.bounds
                        if (entry.location in editsForPage) paintRegion(box, accent.copy(alpha = .16f))
                        drawRect(accent.copy(alpha = .6f), Offset(box.left * size.width, box.top * size.height),
                            Size(box.width * size.width, box.height * size.height), style = Stroke(1.dp.toPx()))
                    }
                }
            }
        }
        val status = previewIssue ?: state.error ?: when {
            state.items == null -> "Finding editable objects…"
            editable.isEmpty() && images -> "There are no individually editable images on this page."
            editable.isEmpty() -> "There is no editable text on this page. You can add text from the PDF editor."
            images -> "Tap an outlined image to replace or remove it."
            else -> "Tap an outlined text block to change it."
        }
        Text(status, style = MaterialTheme.typography.bodySmall,
            color = if (state.error == null && previewIssue == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        PrimaryAction("Save edited copy", icon = Icons.Rounded.Save, enabled = session.dirty && preview.image != null && previewIssue == null) {
            model.saveContent(document, session)
        }
    }

    val draft = session.editing
    when (val item = draft?.subject) {
        is PdfContentItem.Text -> {
            val saved = session.changes[item.location] as? ContentChange.Text
            AlertDialog(onDismissRequest = { session.editing = null }, properties = keepOpen, title = { Text("Edit existing text") },
                text = {
                    Column {
                        OutlinedTextField(draft.text, { draft.text = it.take(2000) }, label = { Text("Replacement text") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = {
                            session.set(item.location, ContentChange.Text(""))
                            session.editing = null
                        }) { Text("Remove text") }
                        if (saved != null) TextButton(onClick = {
                            session.set(item.location, null)
                            session.editing = null
                        }) { Text("Restore original") }
                    }
                },
                confirmButton = { TextButton(onClick = {
                    session.set(item.location, if (draft.text == item.text) null else ContentChange.Text(draft.text))
                    session.editing = null
                }) { Text("Apply") } },
                dismissButton = { TextButton(onClick = { session.editing = null }) { Text("Cancel") } })
        }
        is PdfContentItem.Image -> AlertDialog(onDismissRequest = { session.editing = null }, title = { Text("Edit existing image") },
            text = {
                Column {
                    TextButton(onClick = {
                        session.set(item.location, ContentChange.RemoveImage)
                        session.editing = null
                    }) { Text("Remove image") }
                    if (item.location in session.changes) TextButton(onClick = {
                        session.set(item.location, null)
                        session.editing = null
                    }) { Text("Restore original") }
                }
            },
            confirmButton = { TextButton(onClick = {
                session.editing = null
                session.pickingImage = item
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) { Text("Replace image") } },
            dismissButton = { TextButton(onClick = { session.editing = null }) { Text("Cancel") } })
        null -> Unit
    }
    if (showList) {
        AlertDialog(onDismissRequest = { showList = false }, title = { Text(if (images) "Images on this page" else "Text on this page") },
            text = {
                LazyColumn {
                    items(editable, key = { it.location.operator }) { item ->
                        val text = when (item) {
                            is PdfContentItem.Image -> "Image " + (editable.indexOf(item) + 1)
                            is PdfContentItem.Text -> (session.changes[item.location] as? ContentChange.Text)?.value
                                ?.ifBlank { "Removed text" } ?: item.text
                        }
                        Text(text, Modifier.fillMaxWidth().clickable { showList = false; session.edit(item) }.padding(vertical = 12.dp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showList = false }) { Text("Done") } })
    }
}
