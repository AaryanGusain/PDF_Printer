package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The same mark somewhere else. [byX] and [byY] are in the units of the page, and the mark stays on the page. */
internal fun FillMark.moved(byX: Float, byY: Float, pageWidth: Float, pageHeight: Float): FillMark = bounds(pageWidth, pageHeight).let { box ->
    copy(x = ((box.left + byX).coerceIn(0f, (pageWidth - box.width()).coerceAtLeast(0f)) + box.width() / 2) / pageWidth,
        y = ((box.top + byY).coerceIn(0f, (pageHeight - box.height()).coerceAtLeast(0f)) + box.height() / 2) / pageHeight)
}

/** The same mark, [factor] times as large. Its upper left corner stays where it is, and the mark stays on the page. */
internal fun FillMark.scaled(factor: Float, pageWidth: Float, pageHeight: Float): FillMark = bounds(pageWidth, pageHeight).let { box ->
    val shape = box.height() / box.width()
    val largest = minOf(pageWidth - box.left, (pageHeight - box.top) / shape, pageHeight * LARGEST_MARK / shape)
    val width = (box.width() * factor).coerceIn(minOf(pageWidth * SMALLEST_MARK, largest), largest)
    copy(x = (box.left + width / 2) / pageWidth, y = (box.top + width * shape / 2) / pageHeight, width = width / pageWidth)
}

private const val SMALLEST_MARK = .02f

// The page is white in dark mode too.
private val accent = Color(0xFF4B3BD6)

/**
 * Something that people put on a page of [width] by [height]. It follows a finger, and the dot at its corner changes its size.
 * Without [change] it only shows, for example while the next mark gets its place.
 */
@Composable
internal fun PlacedMark(mark: FillMark, width: Dp, height: Dp, description: String, chosen: Boolean, zoom: Float = 1f,
                        choose: () -> Unit = {}, change: ((FillMark) -> Unit)?) {
    val box = mark.bounds(width.value, height.value)
    val image = remember(mark.image) { mark.image.asImageBitmap() }
    Image(image, description.takeIf { change == null }, Modifier.offset(box.left.dp, box.top.dp).size(box.width().dp, box.height().dp)
        .then(if (chosen && change != null) Modifier.border(1.dp / zoom, accent) else Modifier), contentScale = ContentScale.FillBounds)
    if (change == null) return

    val latest by rememberUpdatedState(mark)
    val onChange by rememberUpdatedState(change)
    val onChoose by rememberUpdatedState(choose)
    suspend fun PointerInputScope.follow(result: (start: FillMark, byX: Float, byY: Float) -> FillMark) {
        var start = latest
        var way = Offset.Zero
        detectDragGestures(onDragStart = { start = latest; way = Offset.Zero; onChoose() }) { touch, by ->
            touch.consume()
            way += by
            onChange(result(start, way.x.toDp().value, way.y.toDp().value))
        }
    }

    // Even a small checkmark can be caught with a finger.
    val room = 48f / zoom
    val across = maxOf(box.width(), room)
    val down = maxOf(box.height(), room)
    Box(Modifier.offset((box.centerX() - across / 2).dp, (box.centerY() - down / 2).dp).size(across.dp, down.dp)
        .semantics {
            contentDescription = description
            selected = chosen
            fun step(label: String, x: Float, y: Float) = CustomAccessibilityAction(label) {
                onChange(latest.moved(x * width.value, y * height.value, width.value, height.value))
                true
            }
            customActions = listOf(step("Move up", 0f, -.02f), step("Move down", 0f, .02f), step("Move left", -.02f, 0f), step("Move right", .02f, 0f))
        }
        .clickable(onClickLabel = "Select", role = Role.Button, onClick = choose)
        .pointerInput(width, height) { follow { start, byX, byY -> start.moved(byX, byY, width.value, height.value) } })

    if (chosen) {
        val dot = 16f / zoom
        // The dot sits on the corner and is caught from the outside, so that it never covers a small mark.
        val left = (box.right - dot / 2).coerceAtMost(width.value - room)
        val top = (box.bottom - dot / 2).coerceAtMost(height.value - room)
        Box(Modifier.offset(left.dp, top.dp).size(room.dp).semantics { contentDescription = "Change size" }
            .pointerInput(width, height) {
                follow { start, byX, byY ->
                    val from = start.bounds(width.value, height.value)
                    val (w, h) = from.width() to from.height()
                    start.scaled(((w + byX) * w + (h + byY) * h) / (w * w + h * h), width.value, height.value)
                }
            }) {
            Box(Modifier.offset((box.right - dot / 2 - left).dp, (box.bottom - dot / 2 - top).dp).size(dot.dp)
                .background(accent, CircleShape).border(2.dp / zoom, Color.White, CircleShape))
        }
    }
}

/** What can be done with the chosen mark without a steady hand. [shape] is the width of the page divided by its height. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MarkTools(mark: FillMark, shape: Float, change: (FillMark) -> Unit, delete: String, onDelete: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { change(mark.scaled(1 / SIZE_STEP, shape, 1f)) }) { Text("Smaller") }
        TextButton(onClick = { change(mark.scaled(SIZE_STEP, shape, 1f)) }) { Text("Larger") }
        TextButton(onClick = onDelete) { Text(delete) }
    }
}

private const val SIZE_STEP = 1.15f
