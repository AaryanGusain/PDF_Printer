package com.widgetpreneur.pdfprinter

import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.util.Matrix
import kotlin.math.roundToInt

data class PagePoint(val x: Float, val y: Float) {
    fun turned(degrees: Int): PagePoint = when (degrees) {
        90 -> PagePoint(1f - y, x)
        180 -> PagePoint(1f - x, 1f - y)
        270 -> PagePoint(y, 1f - x)
        else -> this
    }
}

data class PageRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val center get() = PagePoint((left + right) / 2f, (top + bottom) / 2f)
    val corners get() = listOf(PagePoint(left, top), PagePoint(right, top),
        PagePoint(left, bottom), PagePoint(right, bottom))

    fun turned(degrees: Int) = around(corners.map { it.turned(degrees) })
    fun scaled(x: Float, y: Float) = PageRegion(left * x, top * y, right * x, bottom * y)
    /** Seen in a mirror that is [width] wide. */
    fun mirrored(width: Float) = PageRegion(width - right, top, width - left, bottom)
    fun overlaps(other: PageRegion): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun bounded() = PageRegion(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f),
        right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))

    companion object {
        fun around(points: List<PagePoint>) = PageRegion(
            points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y },
        )
    }
}

internal class PdfPageLayout(page: PDPage) {
    private val crop = page.cropBox
    val rotation = ((((page.rotation % 360) + 360) % 360) / 90f).roundToInt() * 90 % 360
    private val turned = rotation % 180 != 0
    val width = if (turned) crop.height else crop.width
    val height = if (turned) crop.width else crop.height

    init {
        if (!width.isFinite() || !height.isFinite() || width < 1 || height < 1) {
            throw FileProblem("This PDF has invalid page dimensions.")
        }
    }

    val displayToPdf: Matrix
        get() = when (rotation) {
            90 -> Matrix(0f, 1f, -1f, 0f, crop.upperRightX, crop.lowerLeftY)
            180 -> Matrix(-1f, 0f, 0f, -1f, crop.upperRightX, crop.upperRightY)
            270 -> Matrix(0f, -1f, 1f, 0f, crop.lowerLeftX, crop.upperRightY)
            else -> Matrix(1f, 0f, 0f, 1f, crop.lowerLeftX, crop.lowerLeftY)
        }

    fun toDisplay(point: android.graphics.PointF): PagePoint {
        val x = (point.x - crop.lowerLeftX) / crop.width
        val y = 1f - (point.y - crop.lowerLeftY) / crop.height
        return PagePoint(x, y).turned(rotation)
    }

    fun toPdf(point: PagePoint): PagePoint {
        val mapped = displayToPdf.transformPoint(point.x * width, (1f - point.y) * height)
        return PagePoint(mapped.x, mapped.y)
    }
}
