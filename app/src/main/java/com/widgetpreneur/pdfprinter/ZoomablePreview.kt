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

@Composable
internal fun ZoomablePreview(
    preview: Bitmap,
    description: String,
    modifier: Modifier,
    renderDetail: () -> Bitmap,
) {
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val detail = if (scale > 1.2f) loadPreview(preview, render = renderDetail).image else null

    Box(modifier.clipToBounds().pointerInput(preview) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) break
                val moving = event.changes.count { it.pressed && it.previousPressed }
                if (moving >= 2 || (moving == 1 && scale > 1f)) {
                    val previousScale = scale
                    val nextScale = (previousScale * event.calculateZoom()).coerceIn(1f, 4f)
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val pivot = event.calculateCentroid(useCurrent = false) - center
                    val pan = event.calculatePan()
                    val nextOffset = offset + pan + (pivot - offset) * (1f - nextScale / previousScale)
                    offset = nextOffset.clampToPage(size, preview, nextScale)
                    scale = nextScale
                    event.changes.filter { it.positionChanged() }.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }) {
        Image((detail ?: preview).asImageBitmap(), description, Modifier.fillMaxSize()
            .semantics {
                stateDescription = "${(scale * 100).roundToInt()}% zoom"
                customActions = listOf(
                    CustomAccessibilityAction("Zoom in") { scale = (scale * 1.5f).coerceAtMost(4f); offset = Offset.Zero; true },
                    CustomAccessibilityAction("Zoom out") { scale = (scale / 1.5f).coerceAtLeast(1f); offset = Offset.Zero; true },
                    CustomAccessibilityAction("Reset zoom") { scale = 1f; offset = Offset.Zero; true },
                )
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }, contentScale = ContentScale.Fit)
    }
}

private fun Offset.clampToPage(viewport: IntSize, image: Bitmap, zoom: Float): Offset {
    val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    val maxX = ((image.width * fit * zoom - viewport.width) / 2).coerceAtLeast(0f)
    val maxY = ((image.height * fit * zoom - viewport.height) / 2).coerceAtLeast(0f)
    return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
}
