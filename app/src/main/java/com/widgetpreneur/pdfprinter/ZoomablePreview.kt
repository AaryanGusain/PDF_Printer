package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** How far a page is enlarged, and which part of it is in view. */
internal class PageZoom(scale: Float = 1f) {
    var scale by mutableFloatStateOf(scale)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    fun set(scale: Float, offset: Offset = Offset.Zero) { this.scale = scale.coerceIn(1f, 4f); this.offset = offset }

    val actions get() = listOf(
        CustomAccessibilityAction("Zoom in") { set(scale * 1.5f); true },
        CustomAccessibilityAction("Zoom out") { set(scale / 1.5f); true },
        CustomAccessibilityAction("Reset zoom") { set(1f); true },
    )

    companion object {
        val Saver = Saver<PageZoom, Float>({ it.scale }, { PageZoom(it) })
    }
}

/**
 * Enlarges the page inside with two fingers and moves it with one. Goes around the page, which gets [zoomed]. [shape] is its width
 * divided by its height. Where one finger [draws], it takes two to move the page, and the second one ends what the first one began.
 */
internal fun Modifier.zoomGestures(zoom: PageZoom, shape: Float, draws: Boolean = false): Modifier = clipToBounds().pointerInput(zoom, shape, draws) {
    val pass = if (draws) PointerEventPass.Initial else PointerEventPass.Main
    val needed = if (draws) 2 else 1
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = pass)
        var moved = Offset.Zero
        var moves = false
        do {
            val event = awaitPointerEvent(pass)
            if (event.changes.any { it.isConsumed }) break
            val moving = event.changes.count { it.pressed && it.previousPressed }
            if (draws && event.changes.count { it.pressed } >= 2) event.changes.forEach { it.consume() }
            if (moving >= 2 || (moving >= needed && zoom.scale > 1f)) {
                val pan = event.calculatePan()
                moved += pan
                // A finger is never perfectly still. Within the usual slop it is still a tap.
                if (!moves) moves = moving >= 2 || moved.getDistance() > viewConfiguration.touchSlop
                if (!moves) continue
                val previousScale = zoom.scale
                val nextScale = (previousScale * event.calculateZoom()).coerceIn(1f, 4f)
                val center = Offset(size.width / 2f, size.height / 2f)
                val pivot = event.calculateCentroid(useCurrent = false) - center
                val nextOffset = zoom.offset + pan + (pivot - zoom.offset) * (1f - nextScale / previousScale)
                zoom.set(nextScale, nextOffset.clampToPage(size, shape, nextScale))
                event.changes.filter { it.positionChanged() }.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

internal fun Modifier.zoomed(zoom: PageZoom): Modifier = graphicsLayer {
    scaleX = zoom.scale
    scaleY = zoom.scale
    translationX = zoom.offset.x
    translationY = zoom.offset.y
}

/** Tells a screen reader how large the page is, and lets it zoom without two fingers. */
internal fun Modifier.zoomState(zoom: PageZoom): Modifier = semantics {
    stateDescription = "${(zoom.scale * 100).roundToInt()}% zoom"
    customActions = zoom.actions
}

/** Every page starts at its full size. */
@Composable
internal fun rememberPageZoom(page: Int): PageZoom = rememberSaveable(page, saver = PageZoom.Saver) { PageZoom() }

internal val Bitmap.shape: Float get() = width.toFloat() / height

@Composable
internal fun ZoomablePreview(
    preview: Bitmap,
    description: String,
    modifier: Modifier,
    marks: List<PageRegion> = emptyList(),
    onTap: () -> Unit = {},
    targets: List<PageTarget> = emptyList(),
    onTarget: (PageTarget) -> Unit = {},
    renderDetail: () -> Bitmap,
) {
    val zoom = rememberSaveable(saver = PageZoom.Saver) { PageZoom() }
    val detail = if (zoom.scale > 1.2f) loadPreview(preview, render = renderDetail).image else null

    Box(modifier.zoomGestures(zoom, preview.shape)) {
        Image((detail ?: preview).asImageBitmap(), description, Modifier.fillMaxSize()
            .zoomState(zoom)
            .zoomed(zoom)
            .then(if (marks.isEmpty()) Modifier else Modifier.pointerInput(marks) { detectTapGestures { onTap() } }.drawWithContent {
                drawContent()
                val page = Size(minOf(size.width, size.height * preview.shape), minOf(size.height, size.width / preview.shape))
                inset((size.width - page.width) / 2, (size.height - page.height) / 2) { paintFound(marks) }
            }), contentScale = ContentScale.Fit)
        if (targets.isNotEmpty()) TouchTargets(targets, preview.shape, Modifier.fillMaxSize().zoomed(zoom), onTarget)
    }
}

/** An invisible button on each link and comment. Compose also takes a touch next to a small one. */
@Composable
private fun TouchTargets(targets: List<PageTarget>, shape: Float, modifier: Modifier, open: (PageTarget) -> Unit) {
    // A small one can lie on a large one, so the small ones come on top.
    val ordered = remember(targets) { targets.sortedByDescending { it.area.width * it.area.height } }
    Layout({
        ordered.forEach { target ->
            Box(Modifier.semantics { contentDescription = target.name }.clickable(role = Role.Button) { open(target) })
        }
    }, modifier) { buttons, room ->
        val width = minOf(room.maxWidth.toFloat(), room.maxHeight * shape)
        val height = width / shape
        val placed = buttons.zip(ordered) { button, target ->
            val area = target.area.scaled(width, height)
            button.measure(Constraints.fixed(area.width.roundToInt().coerceAtLeast(1), area.height.roundToInt().coerceAtLeast(1))) to area
        }
        layout(room.maxWidth, room.maxHeight) {
            placed.forEach { (button, area) ->
                button.place(((room.maxWidth - width) / 2 + area.left).roundToInt(), ((room.maxHeight - height) / 2 + area.top).roundToInt())
            }
        }
    }
}

private fun Offset.clampToPage(viewport: IntSize, shape: Float, zoom: Float): Offset {
    val width = minOf(viewport.width.toFloat(), viewport.height * shape)
    val maxX = ((width * zoom - viewport.width) / 2).coerceAtLeast(0f)
    val maxY = ((width / shape * zoom - viewport.height) / 2).coerceAtLeast(0f)
    return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
}
