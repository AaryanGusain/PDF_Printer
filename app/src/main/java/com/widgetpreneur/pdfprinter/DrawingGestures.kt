package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope

/**
 * Follows a finger from the moment it lands. Compose’s own drag detector only starts once the finger has moved a
 * few millimeters, which cuts off the start of every line and ignores dots. [onEnd] receives false for a tap.
 */
internal suspend fun PointerInputScope.detectStrokes(
    onStart: (Offset) -> Unit, onMove: (Offset) -> Unit, onEnd: (moved: Boolean) -> Unit, onCancel: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    down.consume()
    onStart(down.position)
    var moved = false
    val finished = drag(down.id) { change ->
        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
        onMove(change.position)
        change.consume()
    }
    if (finished) onEnd(moved) else onCancel()
}
