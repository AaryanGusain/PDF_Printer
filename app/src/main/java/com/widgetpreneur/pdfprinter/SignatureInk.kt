package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The ink of a photographed signature without its paper, cut close to the ink. Null when nothing stands out from the paper. */
internal fun signatureInk(photo: Bitmap): Bitmap? {
    val width = photo.width
    val height = photo.height
    // A picture that is transparent already is seen the way it looks on paper.
    val flat = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    Canvas(flat).drawBitmap(photo, 0f, 0f, null)
    val pixels = IntArray(width * height).also { flat.getPixels(it, 0, width, 0, 0, width, height) }
    flat.recycle()
    if (!keepInk(pixels, width, height)) return null

    var left = width; var top = height; var right = -1; var bottom = -1
    for (y in 0 until height) for (x in 0 until width) if (pixels[y * width + x] ushr 24 >= 128) {
        left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
    }
    if (right < 0) return null
    val margin = max(right - left, bottom - top) / 40 + 2
    left = max(0, left - margin); top = max(0, top - margin)
    right = min(width - 1, right + margin); bottom = min(height - 1, bottom + margin)
    return Bitmap.createBitmap(pixels, top * width + left, width, right - left + 1, bottom - top + 1, Bitmap.Config.ARGB_8888)
}

/**
 * Makes the paper transparent and leaves the ink in its own colour. The paper is measured in every part of the picture, so
 * that shade does not count as ink. How dark ink is comes from the picture too: from the two groups that its pixels fall into.
 */
internal fun keepInk(pixels: IntArray, width: Int, height: Int): Boolean {
    val paper = PaperColour(pixels, width, height)
    val darkness = FloatArray(pixels.size)
    val counts = IntArray(256)
    for (y in 0 until height) for (x in 0 until width) {
        val at = y * width + x
        darkness[at] = (1f - brightness(pixels[at]) / paper.brightnessAt(x, y).coerceAtLeast(1f)).coerceIn(0f, 1f)
        counts[(darkness[at] * 255).roundToInt()]++
    }
    val split = splitInTwo(counts)
    val (light, noise) = meanAndSpread(counts, 0..split)
    val (dark, _) = meanAndSpread(counts, split + 1..255)
    // Below this there is only the grain of the paper, or a line that nobody could read on a print.
    if (dark - light < .15f) return false
    val clear = min(light + 3 * noise, (light + dark) / 2)
    for (y in 0 until height) for (x in 0 until width) {
        val at = y * width + x
        val ink = ((darkness[at] - clear) / (dark - clear)).coerceIn(0f, 1f)
        // At the edge of a line, a pixel is a mixture. The colour of the paper is taken out of it.
        fun part(shift: Int): Int {
            val seen = pixels[at] ushr shift and 255
            return ((seen - (1 - ink) * paper.at(x, y, shift)) / ink).roundToInt().coerceIn(0, 255)
        }
        pixels[at] = if (ink <= 0f) 0 else ((ink * 255).roundToInt() shl 24) or (part(16) shl 16) or (part(8) shl 8) or part(0)
    }
    return true
}

private fun brightness(color: Int) = .299f * (color ushr 16 and 255) + .587f * (color ushr 8 and 255) + .114f * (color and 255)

/** The colour of the empty paper in every part of a photo, also below the ink. */
private class PaperColour(pixels: IntArray, private val width: Int, height: Int) {
    private val side = max(8, max(width, height) / 32)
    private val columns = (width + side - 1) / side
    private val rows = (height + side - 1) / side
    /** Red, green and blue of each part. */
    private val parts: List<FloatArray>

    init {
        val measured = List(3) { FloatArray(columns * rows) }
        for (row in 0 until rows) for (column in 0 until columns) {
            val xs = column * side until min(width, (column + 1) * side)
            val ys = row * side until min(height, (row + 1) * side)
            val counts = IntArray(256)
            for (y in ys) for (x in xs) counts[brightness(pixels[y * width + x]).toInt()]++
            // The lightest tenth is paper wherever there is any paper in this part.
            var rest = xs.count() * ys.count() / 10
            var limit = 255
            while (limit > 0 && rest >= counts[limit]) rest -= counts[limit--]
            val sums = FloatArray(3)
            var count = 0
            for (y in ys) for (x in xs) pixels[y * width + x].let { color ->
                if (brightness(color).toInt() >= limit) {
                    count++
                    for (part in 0..2) sums[part] += (color ushr (16 - 8 * part) and 255).toFloat()
                }
            }
            for (part in 0..2) measured[part][row * columns + column] = sums[part] / count.coerceAtLeast(1)
        }
        // Lines that fill a whole part are bridged from the paper around them, and an edge of shade stays where it is.
        parts = measured.map { it.around(::max).around(::min) }
    }

    private fun FloatArray.around(choose: (Float, Float) -> Float) = FloatArray(size) { at ->
        var value = this[at]
        for (row in at / columns - 1..at / columns + 1) for (column in at % columns - 1..at % columns + 1)
            if (row in 0 until rows && column in 0 until columns) value = choose(value, this[row * columns + column])
        value
    }

    /** [shift] is the place of the colour in a pixel: 16 for red, 8 for green, 0 for blue. */
    fun at(x: Int, y: Int, shift: Int): Float {
        val values = parts[2 - shift / 8]
        val column = ((x + .5f) / side - .5f).coerceIn(0f, columns - 1f)
        val row = ((y + .5f) / side - .5f).coerceIn(0f, rows - 1f)
        val left = column.toInt(); val top = row.toInt()
        val right = min(left + 1, columns - 1); val bottom = min(top + 1, rows - 1)
        fun across(line: Int) = values[line * columns + left] * (1 - column + left) + values[line * columns + right] * (column - left)
        return across(top) * (1 - row + top) + across(bottom) * (row - top)
    }

    fun brightnessAt(x: Int, y: Int) = .299f * at(x, y, 16) + .587f * at(x, y, 8) + .114f * at(x, y, 0)
}

/** The last value of the lighter group, where the two groups are the furthest apart (Otsu's method). */
private fun splitInTwo(counts: IntArray): Int {
    val all = counts.sumOf { it.toDouble() }
    val total = counts.indices.sumOf { it.toDouble() * counts[it] }
    var below = 0.0; var sum = 0.0; var best = -1.0; var split = 0
    for (value in 0 until counts.lastIndex) {
        below += counts[value]
        sum += value.toDouble() * counts[value]
        if (below == 0.0 || below == all) continue
        val apart = sum / below - (total - sum) / (all - below)
        val between = below * (all - below) * apart * apart
        if (between > best) { best = between; split = value }
    }
    return split
}

private fun meanAndSpread(counts: IntArray, range: IntRange): Pair<Float, Float> {
    val count = range.sumOf { counts[it].toDouble() }
    if (count == 0.0) return 0f to 0f
    val mean = range.sumOf { it.toDouble() * counts[it] } / count
    val spread = sqrt(range.sumOf { (it - mean) * (it - mean) * counts[it] } / count)
    return (mean / 255).toFloat() to (spread / 255).toFloat()
}
