package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.pow

enum class ExportFormat(val extension: String, val label: String, val description: String, val mime: String) {
    WORD("docx", "Word", "Paragraphs, tables and pictures · DOCX", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    EXCEL("xlsx", "Excel", "Rows and columns · XLSX", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    POWERPOINT("pptx", "PowerPoint", "One slide for each page · PPTX", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    TEXT("txt", "Plain text", "Text in reading order · TXT", "text/plain"),
    CSV("csv", "CSV", "Rows and columns · CSV", "text/csv");

    companion object {
        fun forFile(file: File): ExportFormat? = entries.find { it.extension.equals(file.extension, ignoreCase = true) }
    }
}

/** [progress] hears what is being done, on which page, and of how many. */
internal suspend fun PdfEngine.exportEditable(source: File, output: File, format: ExportFormat, progress: (Progress) -> Unit = {}): Int {
    val index = indexPdf(source, looks = true) { page, all -> progress(Progress("Reading page", page, all)) }
    if (!index.hasText) throw FileProblem("No readable text was found. Try a clearer document.")
    when (format) {
        ExportFormat.WORD, ExportFormat.POWERPOINT -> load(source).use { pdf ->
            // An answer in a form can be a picture.
            pdf.pages.forEach { page -> flattenAnnotations(pdf, page, printing = false) { it is PDAnnotationWidget } }
            ZipOutputStream(output.outputStream().buffered()).use { zip ->
                val word = format == ExportFormat.WORD
                if (word) zip.wordTypes() else zip.slideTypes(index.pages.size)
                val media = ExportMedia(zip, if (word) "word/media" else "ppt/media")
                val fonts = CopyFonts()
                val pages = index.pages.map { page ->
                    coroutineContext.ensureActive()
                    progress(Progress("Page", page.index + 1, index.pages.size))
                    page.withDrawings(this, source, pdf, media, fonts, slide = !word)
                }
                if (word) zip.writeWord(pages) else zip.writeSlides(pages)
            }
        }
        ExportFormat.EXCEL -> ZipOutputStream(output.outputStream().buffered()).use { it.writeExcel(index.pages.map { page -> page.exportPage() }) }
        ExportFormat.TEXT -> output.writeText(index.pages.joinToString("\n\n\u000c\n\n") { it.exportPage().textLines().joinToString("\n") })
        ExportFormat.CSV -> output.bufferedWriter().use { writer ->
            writer.write("\uFEFF")
            index.pages.forEach { page ->
                coroutineContext.ensureActive()
                page.exportPage().sheetRows().forEach { writer.write(csvRow(it)) }
            }
        }
    }
    return index.scannedPages
}

/** The direction of most of the text. A wide table is often printed sideways on an upright page. */
private val PdfTextPage.mainTurn get() = lines.flatten().groupBy { it.turn }.maxByOrNull { (_, words) -> words.sumOf { it.text.length } }?.key ?: 0

/** How wide words are in Arial, Times New Roman and Courier New, which have the measures of the standard PDF fonts. */
private class CopyFonts {
    private val widths = HashMap<Pair<PDType1Font, Char>, Float?>()

    fun width(text: String, look: WordLook): Float? {
        val font = when (look.font) {
            WordFont.SANS -> listOf(PDType1Font.HELVETICA, PDType1Font.HELVETICA_BOLD, PDType1Font.HELVETICA_OBLIQUE, PDType1Font.HELVETICA_BOLD_OBLIQUE)
            WordFont.SERIF -> listOf(PDType1Font.TIMES_ROMAN, PDType1Font.TIMES_BOLD, PDType1Font.TIMES_ITALIC, PDType1Font.TIMES_BOLD_ITALIC)
            WordFont.MONO -> listOf(PDType1Font.COURIER, PDType1Font.COURIER_BOLD, PDType1Font.COURIER_OBLIQUE, PDType1Font.COURIER_BOLD_OBLIQUE)
        }[(if (look.bold) 1 else 0) + (if (look.italic) 2 else 0)]
        var width = 0f
        for (letter in text) width += widths.getOrPut(font to letter) {
            try { font.getStringWidth(letter.toString()) } catch (_: IllegalArgumentException) { null } // A letter of another script.
        } ?: return null
        return width * look.size / 1000f
    }
}

private fun PdfTextPage.exportPage(
    pictures: List<ExportPicture> = emptyList(), rules: List<PageRegion> = emptyList(), behindText: Boolean = false, fonts: CopyFonts? = null,
    leaveOut: (PageRegion) -> Boolean = { false },
): ExportPage {
    val main = mainTurn
    val wide = if (main % 180 == 0) width else height
    val tall = if (main % 180 == 0) height else width
    // What lies outside the page can’t be seen in the PDF either.
    val words = lines.flatten().filter { it.bounds.width > 0f && it.bounds.height > 0f }
    val common = words.mapNotNull { it.look?.size }.sorted().let { it.getOrElse(it.size / 2) { 11f } }
    fun PdfWord.on(degrees: Int, wide: Float, tall: Float): PageWord {
        val place = bounds.turned((360 - degrees) % 360).scaled(wide, tall)
        var look = look ?: WordLook(common)
        // The height of recognized words depends on their letters. Small differences are not another size.
        if (fromScan && look.size in common * .75f..common * 1.35f) look = look.copy(size = common)
        // White text needs its dark background. Without it, it has to be black to be read.
        val center = place.center
        if (look.isLight() && !(behindText && pictures.any { center.x in it.place.left..it.place.right && center.y in it.place.top..it.place.bottom })) look = look.copy(color = 0)
        return PageWord(text, place, look, fonts?.width(text, look) ?: place.width)
    }
    val turned = (0..270 step 90).filter { it != main }.flatMap { degrees ->
        val across = degrees % 180 != 0
        val lineWidth = if (across) height else width
        val lineHeight = if (across) width else height
        pageLines(words.filter { it.turn == degrees }.map { it.on(degrees, lineWidth, lineHeight) }).map { line ->
            val place = line.place.scaled(1f / lineWidth, 1f / lineHeight).turned((degrees - main + 360) % 360).scaled(wide, tall)
            TurnedText(line.text, place, line.words.first().look, (degrees - main + 360) % 360)
        }
    }
    return ExportPage(wide, tall, words.filter { it.turn == main }.map { it.on(main, wide, tall) }.filterNot { leaveOut(it.place) }, pictures, turned, rules)
}

private fun WordLook.isLight(): Boolean {
    fun part(shift: Int): Double {
        val value = (color shr shift and 0xFF) / 255.0
        return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
    }
    val light = .2126 * part(16) + .7152 * part(8) + .0722 * part(0)
    return 1.05 / (light + .05) < 1.3
}

/** Reads the pictures of a page. On a slide they lie behind the text, in a Word file they stand between the paragraphs. */
private fun PdfTextPage.withDrawings(engine: PdfEngine, file: File, pdf: PDDocument, media: ExportMedia, fonts: CopyFonts, slide: Boolean): ExportPage {
    val main = mainTurn
    val page = exportPage()
    fun PageRegion.holds(word: PageRegion) = word.center.let { it.x in left..right && it.y in top..bottom }
    // Words that were read from a picture: by this app, or earlier by the scanner that made the PDF.
    val scanned = lines.flatten().filter { fromScan || !it.painted }.map { it.bounds.turned((360 - main) % 360).scaled(page.width, page.height) }
    val photos = mutableListOf<PageRegion>()
    val drawings = PageDrawings(pdf.getPage(index), main, media, wanted = { place ->
        val inside = scanned.count { place.holds(it) }
        if (inside > 0) {
            // The text of a scanned page replaces its picture. A photo with a few words in it stays a photo.
            val shown = PageRegion(place.left / page.width, place.top / page.height, place.right / page.width, place.bottom / page.height).turned(main)
            val photo = inside < 15 && !engine.thumbnail(file, index, maximum = 300, forOutput = true).let { shot -> shot.isPaper(shown).also { shot.recycle() } }
            if (photo) photos += place
            photo
        } else page.words.isEmpty() || slide || place.width * place.height < page.width * page.height * .85f // Running text can’t lie on top of a picture that fills the page.
    }, rendered = { engine.thumbnail(file, index, maximum = 2300, forOutput = true) })
    drawings.read()
    return exportPage(drawings.pictures, drawings.rules, slide, fonts, leaveOut = { word -> slide && photos.any { it.holds(word) } })
}

/** Paper has the same light, colourless tone nearly everywhere. */
private fun Bitmap.isPaper(place: PageRegion): Boolean {
    val tones = IntArray(32)
    var all = 0
    for (y in (place.top * height).toInt() until (place.bottom * height).toInt().coerceAtMost(height)) {
        for (x in (place.left * width).toInt() until (place.right * width).toInt().coerceAtMost(width)) {
            val color = getPixel(x, y)
            val parts = listOf(Color.red(color), Color.green(color), Color.blue(color))
            all++
            if (parts.max() - parts.min() < 48) tones[parts.sum() / 3 / 8]++
        }
    }
    // The tone may change a little from the lit side to the other one.
    return (12..27).any { from -> tones.slice(from..minOf(from + 6, 31)).sum() > all / 2 }
}
