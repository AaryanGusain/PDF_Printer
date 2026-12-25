package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private const val MM = 72 / 25.4f

/** A page that shows on paper how well a printer works. */
internal fun writeTestPage(output: File, paper: PdfPaper, now: Date = Date()) {
    val pdf = PdfDocument()
    try {
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(paper.width.roundToInt(), paper.height.roundToInt(), 1).create())
        TestPage(page.canvas, page.info.pageWidth.toFloat(), page.info.pageHeight.toFloat()).draw(paper, now)
        pdf.finishPage(page)
        output.writeBy(pdf::writeTo)
    } finally { pdf.close() }
}

private class TestPage(private val canvas: Canvas, private val width: Float, private val height: Float) {
    private val left = 22 * MM
    private val right = width - left
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = .5f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var y = 30 * MM

    fun draw(paper: PdfPaper, now: Date) {
        canvas.drawColor(Color.WHITE)
        margins()
        text("Your printer works", 26f, bold = true)
        text("PDF Printer test page · ${paper.label} · " + DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(now), 10f)

        section("Colors", "If a color is missing, pale or striped, check the ink and clean the print head.")
        patches(16 * MM, listOf("Cyan" to Color.CYAN, "Magenta" to Color.MAGENTA, "Yellow" to Color.YELLOW, "Black" to Color.BLACK,
            "Red" to Color.RED, "Green" to Color.GREEN, "Blue" to Color.BLUE))

        section("Gray steps", "Each step should be a little darker than the one before.")
        patches(12 * MM, (0..10).map { step -> (255 - 255 * step / 10).let { "${step * 10} %" to Color.rgb(it, it, it) } }, framed = true)

        section("Lines", "All of them should be straight and unbroken.")
        for ((name, thickness) in listOf("¼ pt" to .25f, "½ pt" to .5f, "1 pt" to 1f, "2 pt" to 2f)) {
            y += 4 * MM
            canvas.drawText(name, left, y + 3, paint(9f))
            canvas.drawLine(left + 16 * MM, y, right, y, Paint(line).apply { strokeWidth = thickness })
        }
        y += 3 * MM

        section("Text", "The smallest line should still be readable.")
        for (size in listOf(6f, 8f, 10f, 12f, 16f)) text("${size.toInt()} pt  The quick brown fox jumps over the lazy dog", size)

        section("Size", "This ruler is 10 cm long. If it is shorter on paper, the page was made smaller to fit.")
        ruler()

        section("Edges", "The three frames are 5, 10 and 15 mm from the edge. A frame that is cut off lies outside the area your printer can reach.")
    }

    private fun margins() {
        for (distance in listOf(5, 10, 15)) {
            val inset = distance * MM
            canvas.drawRect(inset, inset, width - inset, height - inset, line)
            val label = "$distance mm"
            val words = paint(8f)
            val middle = (width - words.measureText(label)) / 2
            fill.color = Color.WHITE
            canvas.drawRect(middle - 4, inset - 5, middle + words.measureText(label) + 4, inset + 5, fill)
            canvas.drawText(label, middle, inset + 3, words)
        }
    }

    private fun section(title: String, hint: String) {
        y += 5 * MM
        text(title, 13f, bold = true)
        text(hint, 9f)
        y += 1.5f * MM
    }

    private fun patches(tall: Float, colors: List<Pair<String, Int>>, framed: Boolean = false) {
        val wide = (right - left) / colors.size
        colors.forEachIndexed { index, (name, color) ->
            val x = left + index * wide
            fill.color = color
            canvas.drawRect(x, y, x + wide, y + tall, fill)
            if (framed) canvas.drawRect(x, y, x + wide, y + tall, line)
            canvas.drawText(name, x + 1, y + tall + 10, paint(8f))
        }
        y += tall + 12
    }

    private fun ruler() {
        y += 5 * MM
        canvas.drawLine(left, y, left + 100 * MM, y, line)
        for (millimeters in 0..100) {
            val x = left + millimeters * MM
            val tick = when { millimeters % 10 == 0 -> 4f; millimeters % 5 == 0 -> 2.8f; else -> 1.6f }
            canvas.drawLine(x, y, x, y - tick * MM, line)
            if (millimeters % 10 == 0) canvas.drawText("${millimeters / 10}", x - 2, y + 10, paint(8f))
        }
        y += 12
    }

    private fun text(words: String, size: Float, bold: Boolean = false) {
        val paint = paint(size, bold)
        val lines = mutableListOf("")
        for (word in words.split(' ')) {
            val longer = if (lines.last().isEmpty()) word else lines.last() + " " + word
            if (lines.last().isNotEmpty() && paint.measureText(longer) > right - left) lines += word else lines[lines.lastIndex] = longer
        }
        for (part in lines) {
            y += size * 1.3f
            canvas.drawText(part, left, y, paint)
        }
    }

    private fun paint(size: Float, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
}
