package com.widgetpreneur.pdfprinter

import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.cos
import kotlin.math.sin

data class PdfWord(val text: String, val bounds: PageRegion)

data class PdfTextPage(val index: Int, val lines: List<List<PdfWord>>, val fromScan: Boolean = false) {
    private val words = lines.flatten()
    private val starts = IntArray(words.size)
    private val text = buildString {
        words.forEachIndexed { index, word ->
            if (index > 0) append(' ')
            starts[index] = length
            append(word.text)
        }
    }

    fun find(query: String): List<PdfSearchMatch> {
        if (text.isBlank() || query.isBlank()) return emptyList()
        val matches = mutableListOf<PdfSearchMatch>()
        var start = text.indexOf(query, ignoreCase = true)
        while (start >= 0) {
            val end = start + query.length
            val first = starts.binarySearch(start).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
            val last = starts.binarySearch(end - 1).let { if (it >= 0) it else (-it - 2).coerceAtLeast(first) }
            val left = (start - 36).coerceAtLeast(0)
            val right = (end + 42).coerceAtMost(text.length)
            val excerpt = (if (left > 0) "…" else "") + text.substring(left, right) +
                if (right < text.length) "…" else ""
            matches.add(PdfSearchMatch(index, words.subList(first, last + 1).map { it.bounds }, excerpt))
            start = text.indexOf(query, end, ignoreCase = true)
        }
        return matches
    }
}

data class PdfSearchMatch(val page: Int, val boxes: List<PageRegion>, val excerpt: String)

data class PdfTextIndex(val pages: List<PdfTextPage>, val mayMakeCopy: Boolean) {
    val scannedPages get() = pages.count { it.fromScan }
    val hasText get() = pages.any { it.lines.isNotEmpty() }

    fun find(query: String): List<PdfSearchMatch> {
        val term = query.trim().replace(searchSpacing, " ")
        if (term.isEmpty()) return emptyList()
        return pages.flatMap { it.find(term) }
    }
}

private val searchSpacing = Regex("[\\s\\p{Z}]+")

internal suspend fun PdfEngine.indexPdf(
    file: File, recognizeScans: Boolean = true, progress: suspend (page: Int, total: Int) -> Unit = { _, _ -> },
): PdfTextIndex {
    val (native, allowed) = load(file).use { pdf ->
        if (!pdf.currentAccessPermission.canExtractContent()) {
            throw FileProblem("This PDF doesn’t allow searching its text.")
        }
        val job = coroutineContext
        val reader = SearchTextReader(pdf.numberOfPages) { job.ensureActive() }
        pdf.writeTextTo(reader)
        reader.pages.mapIndexed { i, lines -> PdfTextPage(i, lines) }.toMutableList() to (pdf.currentAccessPermission.canModify() && !pdf.isEncrypted)
    }
    if (recognizeScans && native.any { it.lines.isEmpty() }) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            for (page in native.indices) {
                coroutineContext.ensureActive()
                if (native[page].lines.isNotEmpty()) continue
                progress(page + 1, native.size)
                val image = ocrThumbnail(file, page)
                try {
                    val text = recognizer.readPage(image, page)
                    val width = image.width.toFloat()
                    val height = image.height.toFloat()
                    val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                        line.elements.mapNotNull elements@{ element ->
                            val box = element.boundingBox ?: return@elements null
                            if (box.isEmpty || element.text.isBlank()) null else PdfWord(
                                element.text, PageRegion(box.left / width, box.top / height, box.right / width, box.bottom / height).bounded(),
                            )
                        }.takeIf { it.isNotEmpty() }
                    }.sortedWith(compareBy({ it.first().bounds.top }, { it.first().bounds.left }))
                    native[page] = PdfTextPage(page, lines, fromScan = lines.isNotEmpty())
                } finally { image.recycle() }
            }
        }
    }
    coroutineContext.ensureActive()
    return PdfTextIndex(native, allowed)
}

/** The words printed on one page, line by line. */
internal fun com.tom_roush.pdfbox.pdmodel.PDDocument.printedWords(page: Int): List<List<PdfWord>> {
    val reader = SearchTextReader(numberOfPages) {}
    reader.startPage = page + 1
    reader.endPage = page + 1
    writeTextTo(reader)
    return reader.pages[page]
}

private fun com.tom_roush.pdfbox.pdmodel.PDDocument.writeTextTo(reader: PDFTextStripper) {
    reader.writeText(this, object : java.io.Writer() {
        override fun write(buffer: CharArray, offset: Int, length: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    })
}

private class SearchTextReader(pageCount: Int, private val checkActive: () -> Unit) : PDFTextStripper() {
    val pages = List(pageCount) { mutableListOf<List<PdfWord>>() }
    private lateinit var layout: PdfPageLayout
    private val row = mutableListOf<PdfWord>()

    init { sortByPosition = true }

    override fun startPage(page: PDPage) {
        checkActive()
        layout = PdfPageLayout(page)
    }

    override fun writeLineSeparator() { flush() }
    override fun endPage(page: PDPage) { flush() }

    override fun writeString(text: String, positions: List<TextPosition>) {
        if (text.isBlank() || positions.isEmpty()) return
        val words = text.trim().split(searchSpacing)
        val runs = mutableListOf<MutableList<TextPosition>>()
        var nextWord = true
        for (glyph in positions) {
            if (glyph.unicode.isBlank()) nextWord = true
            else {
                if (nextWord) runs.add(mutableListOf())
                runs.last().add(glyph)
                nextWord = false
            }
        }
        if (runs.size == words.size) {
            words.zip(runs).forEach { (word, glyphs) -> addWord(word, glyphs) }
        } else {
            addWord(words.joinToString(" "), positions)
        }
    }

    private fun addWord(text: String, positions: List<TextPosition>) {
        val corners = positions.flatMap { glyph ->
            val radians = Math.toRadians((layout.rotation - glyph.dir).toDouble())
            val dx = cos(radians).toFloat()
            val dy = sin(radians).toFloat()
            val height = glyph.heightDir.coerceAtLeast(1f)
            val advance = glyph.widthDirAdj.coerceAtLeast(.2f)
            fun point(forward: Float, up: Float) = PagePoint(
                (glyph.x + dx * forward + dy * up) / layout.width,
                (glyph.y + dy * forward - dx * up) / layout.height,
            )
            listOf(point(0f, height * 1.08f), point(advance, height * 1.08f),
                point(0f, -height * .22f), point(advance, -height * .22f))
        }
        val bounds = PageRegion.around(corners).bounded()
        row.add(PdfWord(text, bounds))
    }

    private fun flush() {
        if (row.isEmpty()) return
        pages[currentPageNo - 1].add(row.toList())
        row.clear()
    }
}

internal suspend fun PdfEngine.makeSearchable(
    file: File, output: File, index: PdfTextIndex,
): File = load(file).use { pdf ->
    if (!pdf.currentAccessPermission.canModify() || !pdf.currentAccessPermission.canExtractContent()) {
        throw FileProblem("This PDF doesn’t allow adding a searchable text layer.")
    }

    val scanned = index.pages.filter { it.fromScan }
    if (index.pages.size != pdf.numberOfPages || scanned.isEmpty()) throw FileProblem("There are no recognized pages to save.")
    val resource = "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf"
    val font = PDFBoxResourceLoader.getStream(resource)?.use { PDType0Font.load(pdf, it, true) }
        ?: throw FileProblem("Couldn’t read the font for the searchable copy.")
    for (textPage in scanned) {
        coroutineContext.ensureActive()
        val page = pdf.getPage(textPage.index)
        val layout = PdfPageLayout(page)
        PDPageContentStream(pdf, page, PDPageContentStream.AppendMode.APPEND, true, true).use { content ->
            content.saveGraphicsState()
            content.transform(layout.displayToPdf)
            for (line in textPage.lines) {
                coroutineContext.ensureActive()
                for (word in line) {
                    val bounds = word.bounds
                    if (bounds.width <= 0f || bounds.height <= 0f) continue
                    val size = (bounds.height * layout.height).coerceAtLeast(1f)
                    val text = buildString {
                        word.text.codePoints().forEachOrdered { code ->
                            val glyph = String(Character.toChars(code))
                            if (runCatching { font.encode(glyph) }.isSuccess) append(glyph)
                        }
                    }
                    if (text.isBlank()) continue
                    val naturalWidth = font.getStringWidth(text) * size / 1000f
                    if (naturalWidth <= 0f) continue
                    content.beginText()
                    content.setFont(font, size)
                    content.setRenderingMode(RenderingMode.NEITHER)
                    content.setHorizontalScaling(100f * bounds.width * layout.width / naturalWidth)
                    content.newLineAtOffset(bounds.left * layout.width, (1f - bounds.bottom) * layout.height + size * .16f)
                    content.showText(text)
                    content.endText()
                }
            }
            content.restoreGraphicsState()
        }
    }
    coroutineContext.ensureActive()
    pdf.save(output)
    check(output, FileKind.PDF)
    output
}
