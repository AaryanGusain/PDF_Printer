package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi

class PdfReaderState internal constructor(initialPage: Int = 0) {
    internal val pages = LazyListState(initialPage)
    internal var page by mutableIntStateOf(initialPage)
    internal var requestedPage by mutableStateOf<Int?>(null)
    /** What was looked for, marked on its page. The next search goes on with the same words. */
    internal var found by mutableStateOf<PdfSearchMatch?>(null)
    internal var search: PdfFindSession? = null
    internal val thumbnails = LruCache<Int, Bitmap>(32)
    /** The width of each page divided by its height, as far as the pages were loaded. */
    private val shapes = mutableStateMapOf<Int, Float>()
    /** Part of the page that is above the window. Unlike a number of pixels it is right for every size of the page. */
    private var depth = 0f
    private var shown: Shown? = null

    private data class Shown(val page: Int, val width: Dp, val height: Int)

    /** Pages that were not loaded yet are most likely like the others. */
    internal fun shape(page: Int): Float = shapes[page] ?: shapes.values.firstOrNull() ?: (PdfPaper.LETTER.width / PdfPaper.LETTER.height)
    internal fun learn(page: Int, picture: Bitmap) { shapes[page] = picture.shape }

    /** Goes to a page. If it is larger than the window and something was found there, that is in view. */
    internal suspend fun open(destination: Int) {
        pages.scrollToItem(destination)
        depth = 0f
        val item = pages.layoutInfo.visibleItemsInfo.firstOrNull { it.index == destination }
        val top = found?.takeIf { it.page == destination }?.boxes?.minOfOrNull { it.top }
        if (item != null && top != null && item.size > pages.room) {
            // With a few lines before it. The keyboard may still be closing, so the room that is left says little.
            val above = ((top - .06f) * item.size).coerceIn(0f, (item.size - pages.room).toFloat())
            pages.scrollToItem(destination, above.roundToInt())
            depth = above / item.size
        }
        page = destination
        requestedPage = null
    }

    /** The place that was reached with the finger. */
    internal fun settle(): Int? = pages.mostVisible()?.let { item ->
        depth = (pages.layoutInfo.viewportStartOffset - item.offset).toFloat() / item.size
        page = item.index
        item.index
    }

    /** Goes on at the same place after the page got another size, because the phone was turned or a message was closed. */
    internal fun keepPlace(width: Dp, height: Int, room: Int) {
        val last = shown
        shown = Shown(page, width, height)
        if (last == null || last.page != page || last.height == height || requestedPage != null) return
        // Turned upright, a page that fits is seen as a whole.
        val above = if (last.width != width && height <= room) 0f else depth * height
        pages.requestScrollToItem(page, above.roundToInt())
    }
}

private val LazyListState.room get() = layoutInfo.run { viewportEndOffset - viewportStartOffset }

@Composable
internal fun rememberPdfPage(reader: PdfReaderState, onPageChanged: (Int) -> Unit): Int {
    val savePage by rememberUpdatedState(onPageChanged)
    val pages = reader.pages
    val currentPage by remember(reader) {
        derivedStateOf {
            reader.requestedPage ?: if (pages.isScrollInProgress) pages.mostVisible()?.index ?: reader.page else reader.page
        }
    }
    val destination = reader.requestedPage
    LaunchedEffect(reader, destination) {
        if (destination != null) {
            reader.open(destination)
            savePage(destination)
        }
    }
    LaunchedEffect(reader) {
        var manuallyScrolling = false
        snapshotFlow { pages.isScrollInProgress to reader.requestedPage }.collect { (scrolling, request) ->
            when {
                request != null -> manuallyScrolling = false
                scrolling -> manuallyScrolling = true
                manuallyScrolling -> {
                    manuallyScrolling = false
                    reader.settle()?.let(savePage)
                }
            }
        }
    }
    return currentPage
}

private fun LazyListState.mostVisible(): LazyListItemInfo? {
    val layout = layoutInfo
    return layout.visibleItemsInfo.maxByOrNull {
        minOf(it.offset + it.size, layout.viewportEndOffset) - maxOf(it.offset, layout.viewportStartOffset)
    }
}

@Composable
internal fun PdfPageControls(document: OpenDocument, reader: PdfReaderState, page: Int, engine: PdfEngine, modifier: Modifier = Modifier) {
    var showThumbnails by rememberSaveable(document.file) { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        PageStepper(page, document.pages, Modifier.weight(1f, fill = false)) { reader.requestedPage = it }
        IconButton(onClick = { showThumbnails = true }) {
            Icon(Icons.Rounded.GridView, "Page thumbnails")
        }
    }
    if (showThumbnails) {
        PdfThumbnailSheet(document, reader, page, engine, onDismiss = { showThumbnails = false }) {
            showThumbnails = false
            reader.requestedPage = it
        }
    }
}

/** Says which page is shown. One page back or on, or straight to a number. A single page needs none of that. */
@Composable
internal fun PageStepper(page: Int, pages: Int, modifier: Modifier = Modifier, go: (Int) -> Unit) {
    var showJump by rememberSaveable { mutableStateOf(false) }
    if (pages == 1) {
        Text("Page 1 of 1", modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = page > 0, onClick = { go(page - 1) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous page")
        }
        OutlinedButton(onClick = { showJump = true }, modifier = Modifier.weight(1f, fill = false),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
            Text("Page ${page + 1} of $pages", textAlign = TextAlign.Center)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
        }
        IconButton(enabled = page < pages - 1, onClick = { go(page + 1) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next page")
        }
    }
    if (showJump) GoToPageDialog(pages, onDismiss = { showJump = false }) {
        showJump = false
        go(it)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PdfThumbnailSheet(
    document: OpenDocument, reader: PdfReaderState, currentPage: Int, engine: PdfEngine,
    onDismiss: () -> Unit, onSelect: (Int) -> Unit,
) {
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = currentPage)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(.84f)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pages", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close page thumbnails") }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(98.dp), state = grid, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(document.pages) { index ->
                    val preview = loadPreview(document.file, index, dispatcher = thumbnailDispatcher) {
                        reader.thumbnails.get(index) ?: engine.thumbnail(document.file, index, maximum = 240)
                            .also { reader.thumbnails.put(index, it) }
                    }
                    val selected = currentPage == index
                    val colors = MaterialTheme.colorScheme
                    val shape = RoundedCornerShape(12.dp)
                    Column(Modifier.clip(shape)
                        .background(if (selected) colors.primaryContainer else colors.surfaceVariant)
                        .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                        .selectable(selected, role = Role.Button, onClick = { onSelect(index) })
                        .semantics { contentDescription = "Go to page ${index + 1}" }
                        .padding(horizontal = 7.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.fillMaxWidth().height(108.dp), contentAlignment = Alignment.Center) {
                            val image = preview.image
                            when {
                                image != null -> Image(remember(image) { image.asImageBitmap() }, null,
                                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                preview.missing -> Text("No preview", style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center)
                                else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            }
                        }
                        Text("${index + 1}", color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun GoToPageDialog(pageCount: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var checked by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val page = input.map { Character.digit(it, 10) }.takeIf { it.all { digit -> digit >= 0 } }
        ?.joinToString("")?.toIntOrNull()?.takeIf { it in 1..pageCount }
    val go = {
        checked = true
        if (page != null) onSelect(page - 1)
    }
    AppDialog("Go to page", onDismiss, confirmButton = { TextButton(onClick = go) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        LaunchedEffect(focus) { focus.requestFocus() }
        OutlinedTextField(value = input, onValueChange = { input = it.take(12) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            label = { Text("Page number") }, supportingText = {
                Text(if (checked && page == null) "Page number must be between 1 and $pageCount."
                    else "Enter a number from 1 to $pageCount.")
            },
            isError = checked && page == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go() }))
    }
}
