package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class PdfFindSession {
    var query by mutableStateOf("")
    var selected by mutableIntStateOf(0)
    var index by mutableStateOf<PdfTextIndex?>(null)
    var progress by mutableStateOf("Reading PDF text…")
    var error by mutableStateOf<String?>(null)
}

private class Found(val query: String = "", val matches: List<PdfSearchMatch> = emptyList())

/** Nobody waits for the matches of half a word. */
private const val TYPING_PAUSE = 200L

@Composable
fun FindPdfScreen(document: OpenDocument, session: PdfFindSession, model: WorkspaceModel) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(document.file, session, attempt) {
        if (session.index == null && session.error == null) {
            try {
                session.index = model.findText(document) { session.progress = it }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: Exception) {
                session.error = (failure as? FileProblem)?.message ?: "Couldn’t search this PDF."
            }
        }
    }
    val index = session.index
    // What was found last stays until the new words have been looked for, a moment after the last letter.
    val found by produceState(Found(), session.query, index) {
        val query = session.query
        if (index != null && query.isNotBlank()) {
            if (value.query.isNotEmpty()) delay(TYPING_PAUSE)
            value = withContext(Dispatchers.Default) { Found(query, index.find(query) { ensureActive() }) }
        } else value = Found()
    }
    val matches = found.matches
    val selected = session.selected.coerceIn(0, (matches.size - 1).coerceAtLeast(0))
    val result = matches.getOrNull(selected)
    val error = session.error

    val field = @Composable {
        OutlinedTextField(value = session.query, onValueChange = {
            session.query = it.take(200)
            session.selected = 0
        }, label = { Text("Search document") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = if (session.query.isEmpty()) null else {
                { IconButton(onClick = { session.query = ""; session.selected = 0 }) {
                    Icon(Icons.Rounded.Close, "Clear search")
                } }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }))
    }
    val results = @Composable {
        when {
            error != null -> {
                Text(error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    session.progress = "Reading PDF text…"
                    session.error = null
                    attempt++
                }) { Text("Retry") }
            }
            index == null -> {
                Text(session.progress, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            result != null -> {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((selected + 1).toString() + " of " + matches.size + if (matches.size == 1) " match" else " matches", fontWeight = FontWeight.Bold)
                        Text("Page " + (result.page + 1), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        keyboard?.hide()
                        focus.clearFocus()
                        model.openFindResult(result)
                    }) { Text("Open page") }
                    IconButton(enabled = matches.size > 1, onClick = {
                        focus.clearFocus()
                        session.selected = (selected + matches.size - 1) % matches.size
                    }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Previous match") }
                    IconButton(enabled = matches.size > 1, onClick = {
                        focus.clearFocus()
                        session.selected = (selected + 1) % matches.size
                    }) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Next match") }
                }
                Text(result.excerpt, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            found.query.isNotBlank() -> Text("No matches for “" + found.query.trim() + "”.")
            index.scannedPages > 0 -> Text("Search text recognized on " + index.scannedPages +
                if (index.scannedPages == 1) " scanned page." else " scanned pages.")
            else -> Text("Enter a word or phrase to search this PDF.")
        }
    }
    val picture = @Composable { room: Modifier ->
        val page = result?.page ?: 0
        val preview = loadPreview(document.file, page) { model.engine.thumbnail(document.file, page, 1400) }
        Box(room.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap == null) PreviewStatus(preview)
            else FittedPdfPage(bitmap, "Search result page " + (page + 1)) {
                if (result != null) Canvas(Modifier.fillMaxSize()) {
                    paintFound(result.boxes)
                }
            }
        }
    }
    val save = @Composable {
        if (index != null && index.scannedPages > 0 && index.mayMakeCopy) {
            PrimaryAction("Save searchable PDF", icon = Icons.Rounded.Save) {
                focus.clearFocus()
                model.saveSearchable(document, index)
            }
        }
    }

    // The frame around the pages already leaves room for the keyboard.
    val gap = Arrangement.spacedBy(10.dp)
    if (lowWindow()) Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Sideways the keyboard leaves room for one row, so what was found stands beside the field.
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = gap) { field(); picture(Modifier.weight(1f)) }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = gap) { results(); save() }
    } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = gap) {
        field()
        results()
        picture(Modifier.weight(1f))
        save()
    }
}

/**
 * A page in the middle of its room, with [overlay] on top of it. With [zoom] it can be enlarged, and [detail] draws the sharper
 * picture that this needs.
 */
@Composable
internal fun FittedPdfPage(bitmap: Bitmap, description: String, zoom: PageZoom? = null, draws: Boolean = false, detail: (() -> Bitmap)? = null,
                           overlay: @Composable () -> Unit) {
    val sharp = if (detail != null && zoom != null && zoom.scale > 1.2f) loadPreview(bitmap, render = detail).image else null
    val shown = sharp ?: bitmap
    val image = remember(shown) { shown.asImageBitmap() }
    BoxWithConstraints(Modifier.fillMaxSize().then(if (zoom == null) Modifier else Modifier.zoomGestures(zoom, bitmap.shape, draws)),
        contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * bitmap.shape)
        if (width > 0.dp) {
            Box((if (zoom == null) Modifier else Modifier.zoomed(zoom)).size(width, width / bitmap.shape)
                .clip(RoundedCornerShape(2.dp)).background(Color.White)) {
                Image(image, description, Modifier.fillMaxSize().then(if (zoom == null) Modifier else Modifier.zoomState(zoom)), contentScale = ContentScale.FillBounds)
                overlay()
            }
        }
    }
}

/** Marks what was looked for. This is only on the screen and not in the PDF. */
internal fun DrawScope.paintFound(boxes: List<PageRegion>) = boxes.forEach { paintRegion(it, Color(0xFFFFBA2C).copy(alpha = .52f)) }

internal fun DrawScope.paintRegion(region: PageRegion, color: Color) {
    drawRect(color, Offset(region.left * size.width, region.top * size.height),
        Size(region.width * size.width, region.height * size.height))
}
