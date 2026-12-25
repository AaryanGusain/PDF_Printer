package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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

/** Enlarges the page inside with two fingers and moves it with one. Goes around the page, which gets [zoomed]. */
internal fun Modifier.zoomGestures(zoom: PageZoom, page: Bitmap): Modifier = clipToBounds().pointerInput(zoom, page.width, page.height) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var moved = Offset.Zero
        var moves = false
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val moving = event.changes.count { it.pressed && it.previousPressed }
            if (moving >= 2 || (moving == 1 && zoom.scale > 1f)) {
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
                zoom.set(nextScale, nextOffset.clampToPage(size, page, nextScale))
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

@Composable
internal fun ZoomablePreview(
    preview: Bitmap,
    description: String,
    modifier: Modifier,
    renderDetail: () -> Bitmap,
) {
    val zoom = rememberSaveable(saver = PageZoom.Saver) { PageZoom() }
    val detail = if (zoom.scale > 1.2f) loadPreview(preview, render = renderDetail).image else null

    Box(modifier.zoomGestures(zoom, preview)) {
        Image((detail ?: preview).asImageBitmap(), description, Modifier.fillMaxSize()
            .semantics {
                stateDescription = "${(zoom.scale * 100).roundToInt()}% zoom"
                customActions = zoom.actions
            }
            .zoomed(zoom), contentScale = ContentScale.Fit)
    }
}

private fun Offset.clampToPage(viewport: IntSize, image: Bitmap, zoom: Float): Offset {
    val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    val maxX = ((image.width * fit * zoom - viewport.width) / 2).coerceAtLeast(0f)
    val maxY = ((image.height * fit * zoom - viewport.height) / 2).coerceAtLeast(0f)
    return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
}
