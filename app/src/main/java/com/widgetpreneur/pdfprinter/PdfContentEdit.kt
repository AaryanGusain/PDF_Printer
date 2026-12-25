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
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class ContentLocation(val page: Int, val operator: Int)

internal sealed interface PdfContentItem {
    val location: ContentLocation
    val bounds: PageRegion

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
        scanContent(pdf.getPage(page).apply { removeNotes(pdf.rights) }, page, includeFont = false) { cancellation.ensureActive() }.map { it.item }
    }

internal suspend fun PdfEngine.saveContentChanges(source: File, destination: File,
                                                 changes: Map<ContentLocation, ContentChange>): File =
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
            val editByOperator = pageChanges.associate { it.key.operator to it.value }
            val measured = scanContent(page, index, includeFont = true) { cancellation.ensureActive() }
                .associateBy { it.item.location.operator }
            if (editByOperator.keys.any { it !in measured }) throw FileProblem("A selected part of the PDF has changed.")
            val resources = localResources(page)
            val parser = PDFStreamParser(page)
            val stream = PDStream(pdf)
            stream.createOutputStream(COSName.FLATE_DECODE).use { output ->
                val writer = ContentStreamWriter(output)
                val operands = mutableListOf<Any>()
                var sequence = 0
                while (true) {
                    val token = parser.parseNextToken() ?: break
                    if (token !is Operator) {
                        operands.add(token)
                        continue
                    }
                    if (sequence % 128 == 0) cancellation.ensureActive()
                    val change = editByOperator[sequence]
                    val block = measured[sequence]
                    when (change) {
                        is ContentChange.Text -> {
                            val text = block as? MeasuredContent.Text ?: throw FileProblem("A text selection has changed.")
                            rewriteText(writer, text, change.value, resources) { replacementFont }
                        }
                        is ContentChange.ReplaceImage -> {
                            val image = block as? MeasuredContent.Image ?: throw FileProblem("An image selection has changed.")
                            val bitmap = thumbnail(change.image, maximum = 2400)
                            try {
                                val cropped = trimToAspect(bitmap, image.aspect)
                                try {
                                    val name = resources.add(LosslessFactory.createFromImage(pdf, cropped))
                                    writer.writeTokens(name, Operator.getOperator("Do"))
                                } finally { if (cropped !== bitmap) cropped.recycle() }
                            } finally { bitmap.recycle() }
                        }
                        ContentChange.RemoveImage -> if (block !is MeasuredContent.Image) throw FileProblem("An image selection has changed.")
                        null -> {
                            writer.writeTokens(operands)
                            writer.writeToken(token)
                        }
                    }
                    operands.clear()
                    sequence++
                }
                writer.writeTokens(operands)
                if (editByOperator.keys.any { it >= sequence }) throw FileProblem("A selected part of the PDF has changed.")
            }
            page.resources = resources
            page.setContents(stream)
            pdf.putNotes(page, boxes)
        }
        cancellation.ensureActive()
        saveCopy(pdf, source, destination)
        destination
    }

private fun localResources(page: PDPage): PDResources {
    val original = page.resources?.cosObject ?: return PDResources()
    val local = COSDictionary(original)
    for (key in listOf(COSName.FONT, COSName.XOBJECT)) {
        original.getCOSDictionary(key)?.let { local.setItem(key, COSDictionary(it)) }
    }
    return PDResources(local)
}

private sealed interface MeasuredContent {
    val item: PdfContentItem

    data class Text(override val item: PdfContentItem.Text, val font: PDFont, val name: COSName?, val size: Float,
                    val scale: Float, val tracking: Float, val wordSpacing: Float, val advance: Float) : MeasuredContent
    data class Image(override val item: PdfContentItem.Image, val aspect: Float) : MeasuredContent
}

private fun rewriteText(writer: ContentStreamWriter, text: MeasuredContent.Text, value: String, resources: PDResources,
                        fallback: () -> PDFont) {
    if (value.any { it == '\n' || it == '\r' || it.isISOControl() }) throw FileProblem("Replace this text with a single line.")
    val used = value.takeIf(String::isNotEmpty)?.let { requested ->
        val existing = runCatching { text.font.encode(requested) }.getOrNull()?.takeIf { encoded ->
            runCatching {
                val input = ByteArrayInputStream(encoded)
                buildString {
                    while (input.available() > 0) {
                        val previous = input.available()
                        append(text.font.toUnicode(text.font.readCode(input)).orEmpty())
                        check(input.available() < previous)
                    }
                } == requested
            }.getOrDefault(false)
        }
        if (existing != null) text.font to existing
        else {
            if (text.name == null) throw FileProblem("This PDF’s font can’t show the replacement text.")
            val font = fallback()
            val encoded = runCatching { font.encode(requested) }.getOrElse {
                throw FileProblem("The replacement contains characters this PDF’s fonts can’t show.")
            }
            font to encoded
        }
    }
    val rawAdvance = used?.let { (font, bytes) ->
        val codes = ByteArrayInputStream(bytes)
        var total = 0f
        while (codes.available() > 0) {
            val before = codes.available()
            val code = font.readCode(codes)
            if (codes.available() >= before) throw FileProblem("Couldn’t encode the replacement text.")
            total += font.getDisplacement(code).x * text.size + text.tracking
            if (code == 32 && before - codes.available() == 1) total += text.wordSpacing
        }
        total
    } ?: 0f

    val originalAdvance = abs(text.advance)
    val requestedAdvance = abs(rawAdvance * text.scale / 100f)
    val fit = if (requestedAdvance > originalAdvance * 1.08f && originalAdvance > .25f)
        (originalAdvance * 1.08f / requestedAdvance).coerceAtLeast(.30f) else 1f
    val scale = text.scale * fit
    val tf = Operator.getOperator("Tf")
    val tz = Operator.getOperator("Tz")
    val replacementFont = used?.first?.takeUnless { it === text.font }
    if (replacementFont != null) writer.writeTokens(resources.add(replacementFont), COSFloat(text.size), tf)
    if (fit != 1f) writer.writeTokens(COSFloat(scale), tz)
    val payload = COSArray()
    if (used != null) payload.add(COSString(used.second))
    val delta = rawAdvance - text.advance / (scale / 100f)
    payload.add(COSFloat(delta * 1000f / text.size))
    writer.writeTokens(payload, Operator.getOperator("TJ"))
    if (fit != 1f) writer.writeTokens(COSFloat(text.scale), tz)
    if (replacementFont != null) writer.writeTokens(requireNotNull(text.name), COSFloat(text.size), tf)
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

private fun scanContent(page: PDPage, index: Int, includeFont: Boolean, ensureActive: () -> Unit): List<MeasuredContent> =
    PageContentReader(page, index, includeFont, ensureActive).apply { processPage(page) }.items

private class PageContentReader(page: PDPage, private val index: Int, private val includeFont: Boolean,
                                private val ensureActive: () -> Unit) : PDFGraphicsStreamEngine(page) {
    val items = mutableListOf<MeasuredContent>()
    private val layout = PdfPageLayout(page)
    private var operatorIndex = -1
    private var nestedOperator = false
    private var activeImage = false
    private var glyphs: StringBuilder? = null
    private val corners = mutableListOf<PagePoint>()
    private var pathEnd = PointF()

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        if (nestedOperator) {
            super.processOperator(operator, operands)
            return
        }
        operatorIndex++
        if (operatorIndex % 128 == 0) ensureActive()
        val textState = graphicsState.textState
        val font = textState.font
        val size = textState.fontSize
        val scale = textState.horizontalScaling
        val captureText = (operator.name == "Tj" || operator.name == "TJ") && textMatrix != null &&
            font != null && !font.isVertical && abs(size) >= .01f && abs(scale) >= .01f &&
            textState.renderingMode.let { it.isFill || it.isStroke }
        val start = if (captureText) textMatrix.clone() else null
        if (start != null) glyphs = StringBuilder()
        activeImage = operator.name == "Do"
        corners.clear()
        nestedOperator = true
        try {
            super.processOperator(operator, operands)
            val value = glyphs?.toString()
            if (start != null && font != null && !value.isNullOrBlank() && corners.isNotEmpty()) {
                val box = PageRegion.around(corners).bounded()
                val axis = start.transformPoint(1f, 0f)
                val end = textMatrix.transformPoint(0f, 0f)
                val dx = axis.x - start.translateX
                val dy = axis.y - start.translateY
                val norm = dx * dx + dy * dy
                if (box.width > 0f && box.height > 0f && norm > 1e-7f && value.length <= 2000) {
                    val advance = ((end.x - start.translateX) * dx + (end.y - start.translateY) * dy) / norm
                    val name = if (includeFont) resources?.fontNames?.firstOrNull { resources.getFont(it)?.cosObject == font.cosObject }
                        else null
                    if (advance.isFinite()) items.add(MeasuredContent.Text(
                        PdfContentItem.Text(ContentLocation(index, operatorIndex), box, value), font, name,
                        size, scale, textState.characterSpacing, textState.wordSpacing, advance,
                    ))
                }
            }
        } finally {
            activeImage = false
            glyphs = null
            nestedOperator = false
        }
    }

    override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
        val text = glyphs ?: return
        text.append(unicode.orEmpty().ifEmpty { "�" })
        val advance = displacement.x.coerceAtLeast(.05f)
        for ((x, y) in listOf(0f to -.22f, advance to -.22f, 0f to .82f, advance to .82f)) {
            val point = textRenderingMatrix.transformPoint(x, y)
            corners.add(layout.toDisplay(point))
        }
    }

    override fun drawImage(image: PDImage) {
        if (!activeImage || image !is PDImageXObject) return
        val matrix = graphicsState.currentTransformationMatrix
        val topLeft = matrix.transformPoint(0f, 1f)
        val topRight = matrix.transformPoint(1f, 1f)
        val bottomLeft = matrix.transformPoint(0f, 0f)
        val bottomRight = matrix.transformPoint(1f, 0f)
        val box = PageRegion.around(listOf(topLeft, topRight, bottomLeft, bottomRight).map(layout::toDisplay)).bounded()
        if (box.width < .004f || box.height < .004f) return
        val width = hypot(topRight.x - topLeft.x, topRight.y - topLeft.y)
        val height = hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y)
        val aspect = (width / height).takeIf { it.isFinite() && it > .01f } ?: image.width.toFloat() / image.height
        items.add(MeasuredContent.Image(PdfContentItem.Image(ContentLocation(index, operatorIndex), box), aspect))
    }

    override fun showForm(form: PDFormXObject) = Unit
    override fun showTransparencyGroup(form: PDTransparencyGroup) = Unit
    override fun appendRectangle(a: PointF, b: PointF, c: PointF, d: PointF) { pathEnd = a }
    override fun moveTo(x: Float, y: Float) { pathEnd = PointF(x, y) }
    override fun lineTo(x: Float, y: Float) { pathEnd = PointF(x, y) }
    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { pathEnd = PointF(x3, y3) }
    override fun getCurrentPoint() = pathEnd
    override fun closePath() = Unit
    override fun clip(rule: Path.FillType) = Unit
    override fun endPath() = Unit
    override fun strokePath() = Unit
    override fun fillPath(rule: Path.FillType) = Unit
    override fun fillAndStrokePath(rule: Path.FillType) = Unit
    override fun shadingFill(name: COSName) = Unit
}
