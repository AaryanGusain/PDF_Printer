package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.io.File
import kotlin.math.abs
import kotlin.math.sign

/** Follows a page while a finger drags it through the list. */
private class PageDrag(private val session: EditorState, private val list: LazyListState, private val gap: Float) {
    var source by mutableStateOf<Int?>(null)
        private set
    /** How far the page is away from its place in the list. */
    var offset by mutableFloatStateOf(0f)
        private set

    fun start(page: Int) { source = page; offset = 0f }
    /** Rows that scroll out of the list report the end of a drag too, although another page is being dragged. */
    fun end(page: Int) { if (page == source) { source = null; offset = 0f } }
    fun by(distance: Float) { offset += distance; settle() }

    /** Lets the page change places with its neighbours as soon as it covers more than half of them. */
    private fun settle() {
        val step = (row()?.size ?: return) + gap
        // The list has to scroll first to rows that are not completely in sight. A page that left the screen could not follow the finger.
        val view = list.layoutInfo
        val shown = view.visibleItemsInfo.filter { it.offset >= view.viewportStartOffset && it.offset + it.size <= view.viewportEndOffset }.map { it.index }
        while (abs(offset) > step / 2) {
            val index = session.pages.indexOfFirst { it.source == source }
            val by = offset.sign.toInt()
            if (index + by !in shown) return
            // The list would otherwise follow the page that was its first row.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            session.move(index, by)
            offset -= by * step
        }
    }

    private fun row() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == source }

    /** How far the page is held above the upper or below the lower edge of the list. */
    val beyond: Float by derivedStateOf {
        val row = row() ?: return@derivedStateOf 0f
        val top = row.offset + offset
        val view = list.layoutInfo
        minOf(top - view.viewportStartOffset, 0f) + maxOf(top + row.size - view.viewportEndOffset, 0f)
    }

    /** The page stays in sight at the edge when the finger goes further. */
    val shownOffset: Float get() = offset - beyond

    /** Scrolls on until the page is let go or the list ends. */
    suspend fun scrollOn() {
        while (beyond != 0f) {
            withFrameNanos {}
            val moved = list.scrollBy((beyond / 6).coerceIn(-40f, 40f))
            if (moved == 0f) return
            by(moved)
        }
    }
}

@Composable
internal fun PageOrganizer(file: File, session: EditorState, engine: PdfEngine, onClose: () -> Unit) {
    val list = rememberLazyListState(session.currentIndex)
    val gap = 6.dp
    val spacing = with(LocalDensity.current) { gap.toPx() }
    val drag = remember(session) { PageDrag(session, list, spacing) }
    if (drag.beyond != 0f) LaunchedEffect(Unit) { drag.scrollOn() }
    AlertDialog(onDismissRequest = onClose, title = { Text("Pages") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (session.canOrganize && session.pages.size > 1) {
                Text("Hold a page and drag it to its new place.", style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(Modifier.weight(1f, fill = false), list, verticalArrangement = Arrangement.spacedBy(gap)) {
                itemsIndexed(session.pages, key = { _, page -> page.source }) { index, page ->
                    val dragged = drag.source == page.source
                    val place = if (dragged) Modifier.zIndex(1f).graphicsLayer { translationY = drag.shownOffset; shadowElevation = 6.dp.toPx() }
                        else Modifier.animateItem()
                    PageRow(file, session, engine, index, page, place.then(if (!session.canOrganize) Modifier else
                        Modifier.pointerInput(page.source) {
                            val end = { drag.end(page.source) }
                            detectDragGesturesAfterLongPress(onDragStart = { drag.start(page.source) }, onDragEnd = end, onDragCancel = end) { change, by ->
                                change.consume()
                                drag.by(by.y)
                            }
                        }), onClose)
                }
            }
            session.removed.lastOrNull()?.let { last ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Page ${last.index + 1} removed", Modifier.weight(1f))
                    TextButton(onClick = session::undoDelete) { Text("Undo") }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Done") } })
}

@Composable
private fun PageRow(file: File, session: EditorState, engine: PdfEngine, index: Int, page: EditablePage, modifier: Modifier, onClose: () -> Unit) {
    val name = "page ${index + 1}"
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.fillMaxWidth().clip(shape).background(
        if (session.currentIndex == index) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
        .clickable(onClickLabel = "Show this page") { session.select(index); onClose() }.padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(58.dp, 78.dp), contentAlignment = Alignment.Center) {
            val initial = session.initial.first { it.source == page.source }
            val preview = loadPreview(file, page.source) { engine.editorThumbnail(file, initial, 320) }
            preview.image?.let { picture ->
                val image = remember(picture) { picture.asImageBitmap() }
                Canvas(Modifier.aspectRatio(page.shape, matchHeightConstraintsFirst = page.shape < 58f / 78f)
                    .background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant)) { drawEdited(page, image) }
            }
        }
        Column(Modifier.weight(1f)) {
            Text("Page ${index + 1}", fontWeight = FontWeight.SemiBold)
            if (page.source != index) Text("was page ${page.source + 1}", style = MaterialTheme.typography.bodySmall)
            Row {
                IconButton(enabled = session.canOrganize && index > 0, onClick = { session.move(index, -1) }) {
                    Icon(Icons.Rounded.ArrowUpward, "Move $name up")
                }
                IconButton(enabled = session.canOrganize && index < session.pages.lastIndex, onClick = { session.move(index, 1) }) {
                    Icon(Icons.Rounded.ArrowDownward, "Move $name down")
                }
                IconButton(enabled = session.canOrganize && session.pages.size > 1, onClick = { session.delete(index) }) {
                    Icon(Icons.Rounded.DeleteOutline, "Remove $name")
                }
            }
        }
    }
}
