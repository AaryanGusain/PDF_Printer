package com.widgetpreneur.pdfprinter

import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.IdentityHashMap
import kotlin.coroutines.coroutineContext
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** [look] is only known when it was asked for. [turn] is the direction of the text, clockwise. Scanners add text that is not [painted]. */
data class PdfWord(
    val text: String, val bounds: PageRegion, val look: WordLook? = null, val turn: Int = 0, val painted: Boolean = true,
)

/** [width] and [height] are in points, as the page is shown. The last [added] lines of a scan are text that was added to it in this app. */
data class PdfTextPage(
    val index: Int, val lines: List<List<PdfWord>>, val width: Float, val height: Float, val fromScan: Boolean = false, val added: Int = 0,
) {
    val needsRecognition get() = lines.size == added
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
    val scannedPages = pages.count { it.fromScan }
    val hasText = pages.any { it.lines.isNotEmpty() }

    /** [checkActive] can stop the search before each page. */
    fun find(query: String, checkActive: () -> Unit = {}): List<PdfSearchMatch> {
        val term = query.trim().replace(searchSpacing, " ")
        if (term.isEmpty()) return emptyList()
        return pages.flatMap { checkActive(); it.find(term) }
    }
}

private val searchSpacing = Regex("[\\s\\p{Z}]+")

internal suspend fun PdfEngine.indexPdf(
    file: File, recognizeScans: Boolean = true, looks: Boolean = false, progress: suspend (page: Int, total: Int) -> Unit = { _, _ -> },
): PdfTextIndex {
    val (native, allowed) = load(file).use { pdf ->
        if (!pdf.currentAccessPermission.canExtractContent()) {
            throw FileProblem("This PDF doesn’t allow searching its text.")
        }
        val job = coroutineContext
        // Text boxes and the answers in a form lie on top of a page, and are text of that page too.
        pdf.pages.forEach { page -> if (flattenAnnotations(pdf, page, printing = false) { it.isTextBox() || it is PDAnnotationWidget }) page.markLastPartAsAdded() }
        val reader = SearchTextReader(pdf.numberOfPages, looks) { job.ensureActive() }
        pdf.writeTextTo(reader)
        reader.pages.mapIndexed { i, lines ->
            val page = pdf.getPage(i)
            // A scan with a typed date or an answer on it is still a scan that has to be read.
            val scan = lines.isNotEmpty() && page.hasAddedText && page.run { removeAddedText(); pdf.printedWords(i).isEmpty() }
            PdfPageLayout(page).let { PdfTextPage(i, lines, it.width, it.height, added = if (scan) lines.size else 0) }
        }.toMutableList() to (PdfRight.CHANGE in pdf.rights)
    }
    if (recognizeScans && native.any { it.needsRecognition }) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            for (page in native.indices) {
                coroutineContext.ensureActive()
                if (!native[page].needsRecognition) continue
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
                                WordLook(((line.boundingBox ?: box).height() / height * native[page].height / .95f).roundToInt().coerceAtLeast(4).toFloat()),
                            )
                        }.takeIf { it.isNotEmpty() }
                    }.sortedWith(compareBy({ it.first().bounds.top }, { it.first().bounds.left }))
                    native[page] = native[page].let { it.copy(lines = lines + it.lines, fromScan = lines.isNotEmpty()) }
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

private class SearchTextReader(pageCount: Int, private val looks: Boolean = false, private val checkActive: () -> Unit) : PDFTextStripper() {
    val pages = List(pageCount) { mutableListOf<List<PdfWord>>() }
    private lateinit var layout: PdfPageLayout
    private val row = mutableListOf<PdfWord>()

    private val inks = IdentityHashMap<TextPosition, Int>()
    private var ink: PDColor? = null
    private var rgb = 0

    init {
        sortByPosition = true
        if (looks) listOf(SetNonStrokingColorSpace(), SetNonStrokingColor(), SetNonStrokingColorN(), SetNonStrokingDeviceGrayColor(),
            SetNonStrokingDeviceRGBColor(), SetNonStrokingDeviceCMYKColor()).forEach(::addOperator)
    }

    override fun processTextPosition(text: TextPosition) {
        if (looks) {
            val state = graphicsState
            if (state.nonStrokingColor !== ink) {
                ink = state.nonStrokingColor
                rgb = ink?.takeUnless { it.isPattern }?.let { color ->
                    // Text in a colour that can’t be read is still text.
                    try { color.toRGB() } catch (_: java.io.IOException) { 0 }
                } ?: 0
            }
            inks[text] = if (state.textState.renderingMode == RenderingMode.NEITHER) NOT_PAINTED else rgb
        }
        super.processTextPosition(text)
    }

    override fun startPage(page: PDPage) {
        checkActive()
        layout = PdfPageLayout(page)
    }

    override fun writeLineSeparator() { flush() }
    override fun endPage(page: PDPage) { flush(); inks.clear() }

    override fun writeString(text: String, positions: List<TextPosition>) {
        val starts = positions.wordsBesideWideLetters()
        if (starts.isEmpty() || positions.sumOf { it.unicode.length } != text.length) {
            addWords(text, positions)
            return
        }
        var from = 0
        var read = 0
        for (to in starts + positions.size) {
            val part = positions.subList(from, to)
            val length = part.sumOf { it.unicode.length }
            addWords(text.substring(read, read + length), part)
            from = to
            read += length
        }
    }

    private fun addWords(text: String, positions: List<TextPosition>) {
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
        val glyph = positions.first()
        val color = inks[glyph] ?: 0
        row.add(PdfWord(text, bounds, if (looks) glyph.look(if (color == NOT_PAINTED) 0 else color) else null,
            ((layout.rotation - glyph.dir.roundToInt()) % 360 + 360) % 360, color != NOT_PAINTED))
    }

    private fun flush() {
        if (row.isEmpty()) return
        pages[currentPageNo - 1].add(row.toList())
        row.clear()
    }
}

private const val NOT_PAINTED = -1

/**
 * PDFBox measures the gap between two words against the average letter. A Chinese, Japanese or Korean letter is about four times as wide
 * as a space, so words of them ran together. Tells which letters begin a new word. Letters that are spread out evenly are no words.
 */
private fun List<TextPosition>.wordsBesideWideLetters(): List<Int> {
    if (none { it.isWideLetter() }) return emptyList()
    val gaps = zipWithNext { letter, next -> next.xDirAdj - letter.xDirAdj - letter.widthDirAdj }
    val usual = if (gaps.size < 3) 0f else gaps.sorted()[gaps.size / 2].coerceAtLeast(0f)
    return gaps.indices.filter { i ->
        val wide = listOf(this[i], this[i + 1]).filter { it.isWideLetter() }
        wide.isNotEmpty() && gaps[i] - usual > wide.maxOf { it.widthDirAdj } * .15f
    }.map { it + 1 }
}

private fun TextPosition.isWideLetter() = unicode.any { it.code in 0x3040..0x30FF || it.code in 0x3400..0x9FFF || it.code in 0xAC00..0xD7A3 }

private fun TextPosition.look(color: Int): WordLook {
    val descriptor = font.fontDescriptor
    val name = font.name.orEmpty().substringAfter('+').lowercase()
    fun named(vararg parts: String) = parts.any { it in name }
    // The letters of a Type 3 font are drawings, in units of their own.
    val size = if (font is PDType3Font || !textMatrix.scalingFactorY.isFinite()) heightDir / .7f else textMatrix.scalingFactorY
    return WordLook(
        ((size * 2).roundToInt() / 2f).coerceIn(1f, 400f),
        bold = named("bold", "black", "heavy", "-medi", "cmbx") || descriptor != null && (descriptor.isForceBold || descriptor.fontWeight >= 600f),
        italic = named("italic", "oblique", "cmti") || descriptor != null && (descriptor.isItalic || descriptor.italicAngle != 0f),
        font = when {
            named("courier", "mono", "consol", "cmtt") || descriptor?.isFixedPitch == true -> WordFont.MONO
            !named("sans", "arial", "helvetica") && (named("times", "serif", "roman", "georgia", "garamond", "cambria", "nimbusrom") || descriptor?.isSerif == true) -> WordFont.SERIF
            else -> WordFont.SANS
        },
        color = color and 0xFFFFFF,
    )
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
            for (line in textPage.lines.dropLast(textPage.added)) {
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
    saveCopy(pdf, file, output)
    output
}
