package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A part of a page: the number of the operator that draws it, inside the grouped parts (forms) that lead to it. */
internal data class ContentLocation(val page: Int, val operator: Int, val group: List<Int> = emptyList())

internal sealed interface PdfContentItem {
    val location: ContentLocation
    val bounds: PageRegion

    /** A line of text in one look. Its place is that of its first piece. */
    data class Text(override val location: ContentLocation, override val bounds: PageRegion, val text: String) : PdfContentItem
    data class Image(override val location: ContentLocation, override val bounds: PageRegion) : PdfContentItem
}

internal sealed interface ContentChange {
    data class Text(val value: String) : ContentChange
    data class ReplaceImage(val image: File) : ContentChange
    data object RemoveImage : ContentChange
}

internal suspend fun PdfEngine.contentItems(source: File, page: Int): List<PdfContentItem> =
    load(source).use { pdf ->
        if (!pdf.currentAccessPermission.canModify()) throw FileProblem("This PDF doesn’t allow content editing.")
        val cancellation = coroutineContext
        // Text boxes are changed in the page editor. Here they would only shift the count of the parts below.
        PageContent(pdf.getPage(page).apply { removeNotes(pdf.rights) }, page) { cancellation.ensureActive() }.items
    }

/** [pressed] hears about each new text that found too little room, with the width its letters have left, from 0 to 1. */
internal suspend fun PdfEngine.saveContentChanges(source: File, destination: File, changes: Map<ContentLocation, ContentChange>,
                                                  pressed: (ContentLocation, Float) -> Unit = { _, _ -> }): File =
    load(source).use { pdf ->
        if (!pdf.currentAccessPermission.canModify()) throw FileProblem("This PDF doesn’t allow content editing.")
        val cancellation = coroutineContext
        val replacementFont by lazy {
            val path = "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf"
            // The whole font goes in: this text is written directly, so PDFBox can’t tell which letters a subset would need.
            PDFBoxResourceLoader.getStream(path)?.use { PDType0Font.load(pdf, it, false) }
                ?: throw FileProblem("Couldn’t load a replacement font.")
        }
        for ((index, pageChanges) in changes.entries.groupBy { it.key.page }) {
            cancellation.ensureActive()
            if (index !in 0 until pdf.numberOfPages) throw FileProblem("A selected page has changed.")
            val page = pdf.getPage(index)
            val boxes = page.notes(pdf.rights)
            page.removeNotes(pdf.rights)
            val content = PageContent(page, index) { cancellation.ensureActive() }
            val replaced = HashMap<ContentLocation, Rewrite>()
            for ((location, change) in pageChanges) when (change) {
                is ContentChange.Text -> {
                    val line = content.line(location) ?: throw FileProblem("A selected part of the PDF has changed.")
                    val text = line.changedTo(change.value, content.letters) { replacementFont }
                    val fit = text.fit(content.room(line))
                    if (fit < COMFORTABLE) pressed(location, fit)
                    replaced[location] = { writer, resources -> text.write(writer, resources, fit) }
                    // The pieces after the first are part of the new text. Only the way they move the pen stays.
                    for (piece in line.pieces.drop(1)) replaced[piece.location] = { writer, _ -> writer.movePen(piece.end) }
                }
                is ContentChange.ReplaceImage -> {
                    val aspect = content.aspects[location] ?: throw FileProblem("A selected part of the PDF has changed.")
                    replaced[location] = { writer, resources ->
                        val bitmap = thumbnail(change.image, maximum = 2400)
                        try {
                            val cropped = trimToAspect(bitmap, aspect)
                            try {
                                writer.writeTokens(resources.add(LosslessFactory.createFromImage(pdf, cropped)), Operator.getOperator("Do"))
                            } finally { if (cropped !== bitmap) cropped.recycle() }
                        } finally { bitmap.recycle() }
                    }
                }
                ContentChange.RemoveImage -> {
                    if (location !in content.aspects) throw FileProblem("A selected part of the PDF has changed.")
                    replaced[location] = { _, _ -> }
                }
            }
            val resources = localResources(page.resources)
            val stream = PDStream(pdf)
            stream.createOutputStream(COSName.FLATE_DECODE).use { output ->
                ContentRewriter(pdf, index, replaced) { cancellation.ensureActive() }.rewrite(PDFStreamParser(page), output, resources, emptyList())
            }
            page.resources = resources
            page.setContents(stream)
            pdf.putNotes(page, boxes)
        }
        cancellation.ensureActive()
        saveCopy(pdf, source, destination)
        destination
    }

/** Below this width, people see that letters are pressed together. */
private const val COMFORTABLE = .8f

private typealias Rewrite = (ContentStreamWriter, PDResources) -> Unit

/** Copies the instructions of a page and puts something else in the place of some of them. */
private class ContentRewriter(private val pdf: PDDocument, private val page: Int, private val replaced: Map<ContentLocation, Rewrite>,
                              private val ensureActive: () -> Unit) {
    fun rewrite(parser: PDFStreamParser, output: OutputStream, resources: PDResources, group: List<Int>) {
        val writer = ContentStreamWriter(output)
        val operands = mutableListOf<Any>()
        var sequence = 0
        while (true) {
            val token = parser.parseNextToken() ?: break
            if (token !is Operator) {
                operands.add(token)
                continue
            }
            if (sequence % 128 == 0) ensureActive()
            val change = replaced[ContentLocation(page, sequence, group)]
            val inside = group + sequence
            if (change != null) change(writer, resources)
            else if (token.name == "Do" && replaced.keys.any { it.group.size >= inside.size && it.group.subList(0, inside.size) == inside }) {
                val form = (operands.lastOrNull() as? COSName)?.let(resources::getXObject) as? PDFormXObject
                    ?: throw FileProblem("A selected part of the PDF has changed.")
                writer.writeTokens(resources.add(copy(form, resources, inside)), token)
            } else {
                writer.writeTokens(operands)
                writer.writeToken(token)
            }
            operands.clear()
            sequence++
        }
        writer.writeTokens(operands)
    }

    /** The same grouped part can stand on many pages, so the changed one is a new one. */
    private fun copy(form: PDFormXObject, around: PDResources, group: List<Int>): PDFormXObject {
        val stream = pdf.document.createCOSStream()
        for ((key, value) in form.cosObject.entrySet()) {
            if (key !in setOf(COSName.LENGTH, COSName.FILTER, COSName.DECODE_PARMS)) stream.setItem(key, value)
        }
        val resources = localResources(form.resources ?: around)
        val content = form.contents?.use { it.readBytes() } ?: ByteArray(0)
        stream.createOutputStream(COSName.FLATE_DECODE).use { rewrite(PDFStreamParser(content), it, resources, group) }
        stream.setItem(COSName.RESOURCES, resources)
        return PDFormXObject(stream)
    }
}

private fun localResources(shared: PDResources?): PDResources {
    val original = shared?.cosObject ?: return PDResources()
    val local = COSDictionary(original)
    for (key in listOf(COSName.FONT, COSName.XOBJECT)) {
        original.getCOSDictionary(key)?.let { local.setItem(key, COSDictionary(it)) }
    }
    return PDResources(local)
}

private fun trimToAspect(bitmap: Bitmap, targetAspect: Float): Bitmap {
    if (targetAspect <= 0f || abs(bitmap.width.toFloat() / bitmap.height - targetAspect) < .015f) return bitmap
    val width = minOf(bitmap.width, (bitmap.height * targetAspect).roundToInt().coerceAtLeast(1))
    val height = minOf(bitmap.height, (bitmap.width / targetAspect).roundToInt().coerceAtLeast(1))
    val x = (bitmap.width - width) / 2
    val y = (bitmap.height - height) / 2
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { result ->
        Canvas(result).drawBitmap(bitmap, Rect(x, y, x + width, y + height), Rect(0, 0, width, height),
            Paint(Paint.FILTER_BITMAP_FLAG))
    }
}

/** The text lines and pictures of a page that can be changed, and whatever else takes up room on it. */
private class PageContent(page: PDPage, index: Int, ensureActive: () -> Unit) {
    private val reader = PageContentReader(page, index, ensureActive).apply { processPage(page) }
    private val lines = mutableListOf<TextLine>()
    private val byLocation = HashMap<ContentLocation, TextLine>()
    val aspects: Map<ContentLocation, Float> = reader.pictures.associate { (item, aspect) -> item.location to aspect }
    val items: List<PdfContentItem>
    /** Every letter the page shows, for each kind of letters. */
    val letters: Map<Any, Map<String, Glyph>>
    private val edges = page.cropBox.let { listOf(PointF(it.lowerLeftX, it.lowerLeftY), PointF(it.upperRightX, it.lowerLeftY),
        PointF(it.lowerLeftX, it.upperRightY), PointF(it.upperRightX, it.upperRightY)) }

    init {
        val open = mutableListOf<TextPiece>()
        fun close() { if (open.isNotEmpty()) lines.add(TextLine(open.toList())); open.clear() }
        for (piece in reader.pieces) {
            if (open.isNotEmpty() && !continues(open.last(), piece)) close()
            open.add(piece)
        }
        close()
        val shown = lines.filter { it.text.isNotBlank() && it.text.length <= 2000 }.mapNotNull { line ->
            val box = PageRegion.around(line.pieces.flatMap { it.corners }.map(reader.layout::toDisplay)).bounded()
            if (box.width <= 0f || box.height <= 0f) null
            else PdfContentItem.Text(line.pieces.first().location, box, line.text).also { byLocation[it.location] = line }
        }
        items = shown + reader.pictures.map { it.first }
        letters = reader.pieces.groupBy { it.family }.mapValues { (_, pieces) ->
            HashMap<String, Glyph>().apply { for (piece in pieces) for (glyph in piece.glyphs) putIfAbsent(glyph.text, glyph) }
        }
    }

    fun line(location: ContentLocation) = byLocation[location]

    /** Many programs write a line in pieces, sometimes letter by letter. They belong together while the look and the line stay the same. */
    private fun continues(before: TextPiece, next: TextPiece): Boolean {
        if (before.look != next.look || before.location.group != next.location.group || before.rightToLeft || next.rightToLeft) return false
        val frame = before.frame
        if (hypot(next.frame.axis.x - frame.axis.x, next.frame.axis.y - frame.axis.y) > .01f * frame.length ||
            hypot(next.frame.up.x - frame.up.x, next.frame.up.y - frame.up.y) > .01f * hypot(frame.up.x, frame.up.y)) return false
        val start = next.glyphs.first().at
        if (abs(frame.v(start) - frame.v(before.glyphs.last().at)) > .05f) return false
        val end = before.textEnd
        val from = frame.u(start)
        if (from - end - before.tracking !in -.3f..1f) return false
        // Two cells of a table can stand as close as two words, but each has an area or a border of its own.
        fun fits(piece: TextPiece, area: Rect) = piece.corners.all { it.x > area.left - 2f && it.x < area.right + 2f }
        if (!fits(before, next.area) || !fits(next, before.area)) return false
        return reader.borders.none { border ->
            val (u, v) = frame.extent(border)
            u.start > end - .1f && u.endInclusive < from + .1f && v.start < .3f && v.endInclusive > .3f && v.endInclusive - v.start > .5f
        }
    }

    /** How far the text can reach before it meets something else, measured from its start in widths of its size. */
    fun room(line: TextLine): Float {
        val frame = line.frame
        val end = line.end
        val page = frame.extent(edges).first
        val extents = reader.pieces.map { frame.extent(it.corners).first }
        val margin = minOf(extents.minOf { it.start } - page.start, page.endInclusive - extents.maxOf { it.endInclusive }).coerceAtLeast(0f)
        var limit = page.endInclusive - margin
        fun meet(corners: List<PointF>, distance: Float) {
            val (u, v) = frame.extent(corners)
            if (minOf(v.endInclusive, .75f) - maxOf(v.start, -.2f) < .15f) return
            if (u.start >= end - .05f) limit = minOf(limit, u.start - distance)
            else if (u.endInclusive > end) limit = minOf(limit, u.endInclusive - distance)
        }
        for (piece in reader.pieces) if (piece !in line.pieces) meet(piece.corners, .25f)
        for (border in reader.borders) meet(border, .25f)
        for (piece in line.pieces) piece.area.let { area ->
            meet(listOf(PointF(area.left.toFloat(), area.top.toFloat()), PointF(area.right.toFloat(), area.top.toFloat()),
                PointF(area.left.toFloat(), area.bottom.toFloat()), PointF(area.right.toFloat(), area.bottom.toFloat())), 0f)
        }
        return maxOf(limit, end)
    }
}

/** Measures along a line of text, in widths of its size, from the place where the line starts. */
private class TextFrame(val origin: PointF, val axis: PointF, val up: PointF) {
    val length = hypot(axis.x, axis.y)
    private val height = up.x * up.x + up.y * up.y
    fun u(point: PointF) = ((point.x - origin.x) * axis.x + (point.y - origin.y) * axis.y) / (length * length)
    fun v(point: PointF) = ((point.x - origin.x) * up.x + (point.y - origin.y) * up.y) / height
    fun extent(corners: List<PointF>): Pair<ClosedFloatingPointRange<Float>, ClosedFloatingPointRange<Float>> {
        val along = corners.map(::u)
        val across = corners.map(::v)
        return along.min()..along.max() to across.min()..across.max()
    }
}

private class Glyph(val font: PDFont, val code: Int, val text: String, val at: PointF, val width: Float) {
    /** The way this letter is written in the file. */
    val bytes: ByteArray by lazy {
        (1..4).firstNotNullOfOrNull { size ->
            val bytes = ByteArray(size) { (code ushr 8 * (size - 1 - it)).toByte() }
            val input = ByteArrayInputStream(bytes)
            bytes.takeIf { runCatching { font.readCode(input) == code && input.available() == 0 }.getOrDefault(false) }
        } ?: throw FileProblem("Couldn’t encode the replacement text.")
    }
}

/** What one instruction of the file writes. Distances are in widths of the text size. */
private class TextPiece(
    val location: ContentLocation, val family: Any, val look: Any, val font: PDFont, val size: Float, val scale: Float,
    val tracking: Float, val wordSpacing: Float, val frame: TextFrame, val end: Float, val area: Rect,
    val glyphs: List<Glyph>, val corners: List<PointF>,
) {
    val textEnd = glyphs.last().let { frame.u(it.at) + it.width }
    val rightToLeft = glyphs.any { glyph -> glyph.text.any { Character.getDirectionality(it) in RIGHT_TO_LEFT } }
    fun after(glyph: Glyph) = tracking + if (glyph.code == 32 && glyph.font !is PDType0Font) wordSpacing else 0f

    private companion object {
        val RIGHT_TO_LEFT = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)
    }
}

/** A letter, or a gap between two words that the file has no letter for. [lead] is the distance to the letter before it. */
private class Cell(val text: String, val font: PDFont?, val bytes: () -> ByteArray, val lead: Float, val width: Float, val after: Float, val at: Float = 0f)

private val NOTHING = { ByteArray(0) }
/** Distances from here on divide words. Letters that are moved a little for looks stay below it. */
private const val WORD_GAP = .125f
/** Distances from here on divide columns, which keep their place. */
private const val COLUMN_GAP = 1f

private class TextLine(val pieces: List<TextPiece>) {
    val frame = pieces.first().frame
    val cells: List<Cell> = buildList {
        var pen = 0f
        for (piece in pieces) for (glyph in piece.glyphs) {
            val at = frame.u(glyph.at)
            val gap = at - pen
            val divided = isNotEmpty() && gap > WORD_GAP && last().text.isNotBlank() && glyph.text.isNotBlank()
            if (divided) add(Cell(" ", null, NOTHING, 0f, gap, 0f, pen))
            add(Cell(glyph.text, glyph.font, glyph::bytes, if (divided) 0f else gap, glyph.width, piece.after(glyph), at))
            pen = at + glyph.width + piece.after(glyph)
        }
    }
    val text = cells.joinToString("") { it.text }
    val end = pieces.maxOf { frame.u(it.glyphs.last().at) + it.glyphs.last().width }

    /** Letters that stay keep their looks and distances. New ones are taken from the page, then from its fonts, then from another font. */
    fun changedTo(value: String, letters: Map<Any, Map<String, Glyph>>, fallback: () -> PDFont): NewText {
        if (value.any { it.isISOControl() }) throw FileProblem("Replace this text with a single line.")
        val first = pieces.first()
        var head = 0
        var start = 0
        while (head < cells.size && value.startsWith(cells[head].text, start)) start += cells[head++].text.length
        var tail = cells.size
        var stop = value.length
        while (tail > head && stop - cells[tail - 1].text.length >= start && value.startsWith(cells[tail - 1].text, stop - cells[tail - 1].text.length))
            stop -= cells[--tail].text.length
        val known = letters[first.family].orEmpty()
        val fonts = (pieces.map { it.font } + known.values.map { it.font }).distinctBy { it.cosObject }
        val gaps = cells.indices.filter { cells[it].text.isBlank() && it > 0 && it < cells.lastIndex }
            .map { cells[it].lead + cells[it].width + cells[it].after + cells[it + 1].lead }.filter { it > 0f && it < COLUMN_GAP }.sorted()
        val space = known[" "]
        val gap = gaps.getOrNull(gaps.size / 2) ?: space?.let { it.width + first.after(it) } ?: .25f

        fun written(text: String, font: PDFont): Cell? = runCatching {
            val bytes = font.encode(text)
            val input = ByteArrayInputStream(bytes)
            var width = 0f
            val back = buildString {
                while (input.available() > 0) {
                    val before = input.available()
                    val code = font.readCode(input)
                    check(input.available() < before && (font as? PDVectorFont)?.hasGlyph(code) != false)
                    append(font.toUnicode(code).orEmpty())
                    width += font.getDisplacement(code).x
                }
            }
            Cell(text, font, { bytes }, 0f, width, first.tracking).takeIf { back == text }
        }.getOrNull()

        fun compose(text: String, letter: (String) -> Pair<Int, Cell>?): List<Cell>? {
            val made = mutableListOf<Cell>()
            var index = 0
            while (index < text.length) {
                if (text[index].isWhitespace()) {
                    made.add(if (space == null) Cell(" ", null, NOTHING, 0f, gap, 0f)
                        else Cell(" ", space.font, space::bytes, 0f, gap - first.after(space), first.after(space)))
                    index++
                } else {
                    val (length, cell) = letter(text.substring(index)) ?: return null
                    made.add(cell)
                    index += length
                }
            }
            return made
        }

        val new = compose(value.substring(start, stop)) { rest ->
            (minOf(3, rest.length) downTo 1).firstNotNullOfOrNull { length ->
                known[rest.take(length)]?.let { length to Cell(it.text, it.font, it::bytes, 0f, it.width, first.tracking) }
            } ?: rest.take(Character.charCount(rest.codePointAt(0))).let { one -> fonts.firstNotNullOfOrNull { written(one, it) }?.let { one.length to it } }
        } ?: run {
            // Letters of another font stand out inside a word, so the whole word gets them.
            while (head > 0 && cells[head - 1].text.isNotBlank()) start -= cells[--head].text.length
            while (tail < cells.size && cells[tail].text.isNotBlank()) stop += cells[tail++].text.length
            val font = fallback()
            compose(value.substring(start, stop)) { rest ->
                rest.take(Character.charCount(rest.codePointAt(0))).let { one -> written(one, font)?.let { one.length to it } }
            } ?: throw FileProblem("The replacement contains characters this PDF’s fonts can’t show.")
        }

        var pen = 0f
        val placed = mutableListOf<PlacedCell>()
        fun place(cell: Cell, at: Float) {
            if (cell.font != null) placed.add(PlacedCell(cell, cell.font, at))
            pen = at + cell.width + cell.after
        }
        for (cell in cells.subList(0, head) + new) place(cell, pen + cell.lead)
        for (index in tail until cells.size) {
            val cell = cells[index]
            val column = index > 0 && cells[index - 1].let { it.font == null && it.width >= COLUMN_GAP }
            place(cell, if (column) maxOf(cell.at, pen - cells[index - 1].width + .3f) else pen + cell.lead)
        }
        return NewText(first, placed)
    }
}

private class PlacedCell(val cell: Cell, val font: PDFont, val at: Float)

private class NewText(private val first: TextPiece, private val cells: List<PlacedCell>) {
    /** How much narrower the letters have to be, from 1 (not at all) down. */
    fun fit(room: Float): Float {
        val end = cells.maxOfOrNull { it.at + it.cell.width } ?: return 1f
        return if (end > room + .01f && room > 0f) (room / end).coerceAtLeast(.3f) else 1f
    }

    fun write(writer: ContentStreamWriter, resources: PDResources, fit: Float) {
        val tf = Operator.getOperator("Tf")
        val tz = Operator.getOperator("Tz")
        val show = Operator.getOperator("TJ")
        if (fit != 1f) writer.writeTokens(COSFloat(first.scale * fit), tz)
        var font = first.font
        var pen = 0f
        var parts = COSArray()
        val letters = ByteArrayOutputStream()
        fun endLetters() { if (letters.size() > 0) parts.add(COSString(letters.toByteArray())); letters.reset() }
        fun moveTo(place: Float) {
            if (abs(place - pen) > .0005f) { endLetters(); parts.add(COSFloat((pen - place) * 1000f)); pen = place }
        }
        fun finish() { endLetters(); if (parts.size() > 0) writer.writeTokens(parts, show); parts = COSArray() }
        for (placed in cells) {
            if (placed.font.cosObject !== font.cosObject) {
                finish()
                font = placed.font
                writer.writeTokens(resources.add(font), COSFloat(first.size), tf)
            }
            moveTo(placed.at)
            val bytes = placed.cell.bytes()
            letters.write(bytes)
            pen += placed.cell.width + first.tracking + if (bytes.size == 1 && bytes[0].toInt() == 32) first.wordSpacing else 0f
        }
        // What follows in the file expects the pen where the old text left it.
        moveTo(first.end / fit)
        finish()
        if (fit != 1f) writer.writeTokens(COSFloat(first.scale), tz)
        if (font !== first.font) writer.writeTokens(resources.add(first.font), COSFloat(first.size), tf)
    }
}

private fun ContentStreamWriter.movePen(distance: Float) =
    writeTokens(COSArray().apply { add(COSFloat(-distance * 1000f)) }, Operator.getOperator("TJ"))

private class PageContentReader(page: PDPage, private val index: Int, private val ensureActive: () -> Unit) : PDFGraphicsStreamEngine(page) {
    val pieces = mutableListOf<TextPiece>()
    val pictures = mutableListOf<Pair<PdfContentItem.Image, Float>>()
    /** Lines, the sides of filled areas, and pictures. */
    val borders = mutableListOf<List<PointF>>()
    val layout = PdfPageLayout(page)
    private var operatorIndex = -1
    private var group = emptyList<Int>()
    private var nestedOperator = false
    private var activeImage = false
    private var glyphs: MutableList<Glyph>? = null
    private val corners = mutableListOf<PointF>()
    private val path = Path()
    private val sides = mutableListOf<List<PointF>>()
    private var pathStart = PointF()
    private var pathEnd = PointF()
    private var clipping: Path.FillType? = null

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        if (nestedOperator) {
            super.processOperator(operator, operands)
            return
        }
        operatorIndex++
        if (operatorIndex % 128 == 0) ensureActive()
        val state = graphicsState.textState
        val font = state.font
        val size = state.fontSize
        val scale = state.horizontalScaling
        val captureText = (operator.name == "Tj" || operator.name == "TJ") && textMatrix != null &&
            font != null && !font.isVertical && abs(size) >= .01f && abs(scale) >= .01f &&
            state.renderingMode.let { it.isFill || it.isStroke }
        val start = if (captureText) textMatrix.clone() else null
        val found = mutableListOf<Glyph>()
        if (start != null) glyphs = found
        activeImage = operator.name == "Do"
        corners.clear()
        nestedOperator = true
        try {
            super.processOperator(operator, operands)
            if (start != null && font != null && found.isNotEmpty()) {
                val pen = start.multiply(graphicsState.currentTransformationMatrix)
                val origin = pen.transformPoint(0f, 0f)
                val frame = TextFrame(origin, pen.transformPoint(size * scale / 100f, 0f).minus(origin), pen.transformPoint(0f, size).minus(origin))
                val end = frame.u(textMatrix.multiply(graphicsState.currentTransformationMatrix).transformPoint(0f, 0f))
                if (frame.length > 1e-3f && end.isFinite() && found.all { frame.u(it.at).isFinite() }) {
                    val family = (font.fontDescriptor?.fontName ?: font.name)?.substringAfter('+') ?: font.cosObject
                    val paint = listOf(state.renderingMode, graphicsState.nonStrokeAlphaConstant, graphicsState.nonStrokingColor.key(),
                        if (state.renderingMode.isStroke) graphicsState.strokingColor.key() else null)
                    pieces.add(TextPiece(ContentLocation(index, operatorIndex, group), family, listOf(family, paint), font, size, scale,
                        state.characterSpacing / size, state.wordSpacing / size, frame, end, graphicsState.currentClippingPath.bounds, found, corners.toList()))
                }
            }
        } finally {
            activeImage = false
            glyphs = null
            nestedOperator = false
        }
    }

    private fun PointF.minus(other: PointF) = PointF(x - other.x, y - other.y)

    private fun PDColor?.key(): Any? = this?.let { listOf(it.colorSpace?.name, it.components?.toList(), it.patternName) }

    override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
        val found = glyphs ?: return
        val text = unicode.orEmpty().ifEmpty { "�" }.map { LIGATURES[it] ?: it.toString() }.joinToString("")
        found.add(Glyph(font, code, text, textRenderingMatrix.transformPoint(0f, 0f), displacement.x))
        val advance = displacement.x.coerceAtLeast(.05f)
        for ((x, y) in listOf(0f to -.22f, advance to -.22f, 0f to .82f, advance to .82f)) corners.add(textRenderingMatrix.transformPoint(x, y))
    }

    override fun drawImage(image: PDImage) {
        val matrix = graphicsState.currentTransformationMatrix
        val topLeft = matrix.transformPoint(0f, 1f)
        val topRight = matrix.transformPoint(1f, 1f)
        val bottomLeft = matrix.transformPoint(0f, 0f)
        val bottomRight = matrix.transformPoint(1f, 0f)
        val corners = listOf(topLeft, topRight, bottomLeft, bottomRight)
        border(corners)
        if (!activeImage || image !is PDImageXObject) return
        val box = PageRegion.around(corners.map(layout::toDisplay)).bounded()
        if (box.width < .004f || box.height < .004f) return
        val width = hypot(topRight.x - topLeft.x, topRight.y - topLeft.y)
        val height = hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y)
        val aspect = (width / height).takeIf { it.isFinite() && it > .01f } ?: image.width.toFloat() / image.height
        pictures.add(PdfContentItem.Image(ContentLocation(index, operatorIndex, group), box) to aspect)
    }

    override fun showForm(form: PDFormXObject) = inside { super.showForm(form) }
    override fun showTransparencyGroup(form: PDTransparencyGroup) = inside { super.showTransparencyGroup(form) }

    /** Reads a grouped part in the way of a page of its own. */
    private fun inside(read: () -> Unit) {
        val outerIndex = operatorIndex
        val outerGroup = group
        group = group + operatorIndex
        operatorIndex = -1
        nestedOperator = false
        try { read() } finally {
            group = outerGroup
            operatorIndex = outerIndex
            nestedOperator = true
        }
    }

    // A chart can have very many lines. Text beside them is found soon enough.
    private fun border(corners: List<PointF>) { if (borders.size < 20_000) borders.add(corners) }

    private fun side(from: PointF, to: PointF) { sides.add(listOf(from, to)) }

    override fun appendRectangle(a: PointF, b: PointF, c: PointF, d: PointF) {
        path.moveTo(a.x, a.y); path.lineTo(b.x, b.y); path.lineTo(c.x, c.y); path.lineTo(d.x, d.y); path.close()
        side(a, b); side(b, c); side(c, d); side(d, a)
        pathStart = a
        pathEnd = a
    }

    override fun moveTo(x: Float, y: Float) {
        path.moveTo(x, y)
        pathStart = PointF(x, y)
        pathEnd = pathStart
    }

    override fun lineTo(x: Float, y: Float) {
        path.lineTo(x, y)
        PointF(x, y).let { side(pathEnd, it); pathEnd = it }
    }

    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        path.cubicTo(x1, y1, x2, y2, x3, y3)
        PointF(x3, y3).let { side(pathEnd, it); pathEnd = it }
    }

    override fun getCurrentPoint() = pathEnd
    override fun closePath() {
        path.close()
        side(pathEnd, pathStart)
        pathEnd = pathStart
    }

    override fun clip(rule: Path.FillType) { clipping = rule }

    override fun endPath() {
        clipping?.let { rule ->
            path.fillType = rule
            graphicsState.intersectClippingPath(Path(path))
        }
        clipping = null
        path.reset()
        sides.clear()
    }

    private fun paint() {
        sides.forEach(::border)
        endPath()
    }

    override fun strokePath() = paint()
    override fun fillPath(rule: Path.FillType) = paint()
    override fun fillAndStrokePath(rule: Path.FillType) = paint()
    override fun shadingFill(name: COSName) = Unit

    private companion object {
        /** Letters that are drawn as one. People type them one by one. */
        val LIGATURES = mapOf('ﬀ' to "ff", 'ﬁ' to "fi", 'ﬂ' to "fl", 'ﬃ' to "ffi", 'ﬄ' to "ffl", 'ﬅ' to "st", 'ﬆ' to "st")
    }
}
