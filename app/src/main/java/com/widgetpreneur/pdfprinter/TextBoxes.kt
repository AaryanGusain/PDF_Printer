package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.OperatorName
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

enum class TextInk(val label: String, val rgb: Int) {
    BLACK("Black", Color.BLACK), BLUE("Blue", Color.rgb(29, 53, 126)), RED("Red", Color.rgb(186, 26, 26)), GREEN("Green", Color.rgb(17, 99, 48))
}

enum class TextFill(val label: String, val rgb: Int?) {
    NONE("None", null), WHITE("White", Color.WHITE), YELLOW("Yellow", Color.rgb(255, 242, 153)), BLUE("Pale blue", Color.rgb(233, 240, 255))
}

data class TextBoxStyle(val size: Float = 12f, val ink: TextInk = TextInk.BLACK, val fill: TextFill = TextFill.NONE) {
    internal companion object {
        val SIZES = listOf(9f, 12f, 16f, 24f, 36f)
        /** Every text box that earlier versions of the app saved. */
        val EARLIER = TextBoxStyle(13f, TextInk.BLUE, TextFill.BLUE)
    }
}

/** A text box in unrotated page coordinates. [angle] is the page rotation at which its text reads upright. */
data class PdfNote(
    val id: String, val text: String,
    val left: Float, val bottom: Float, val width: Float, val height: Float, val angle: Int = 0,
    val style: TextBoxStyle = TextBoxStyle(),
) {
    val uprightWidth: Float get() = if (angle % 180 != 0) height else width
    val uprightHeight: Float get() = if (angle % 180 != 0) width else height

    /** Draws the box upright and in points, with its top left corner at the origin. */
    internal fun draw(canvas: Canvas) {
        style.fill.rgb?.let { fill -> canvas.drawRect(0f, 0f, uprightWidth, uprightHeight, Paint().apply { color = fill }) }
        canvas.save()
        canvas.translate(BESIDE_TEXT, ABOVE_TEXT)
        canvas.scale(1 / FINE, 1 / FINE)
        textLayout(text, uprightWidth, style).draw(canvas)
        canvas.restore()
    }
}

private const val BESIDE_TEXT = 6f
private const val ABOVE_TEXT = 7f
/** Text is measured in quarter points, so that lines break in the same places on the screen and in the PDF. */
private const val FINE = 4f

private fun textLayout(text: String, boxWidth: Float, style: TextBoxStyle): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).withSeparateLetters().apply {
        color = style.ink.rgb
        textSize = style.size * FINE
    }
    val width = max(1, ((boxWidth - 2 * BESIDE_TEXT) * FINE).roundToInt())
    return StaticLayout.Builder.obtain(text.withShapedWords(paint, width.toFloat()), 0, text.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .build()
}

internal class TextBoxSize(val width: Float, val height: Float, val style: TextBoxStyle)

/** A box just large enough for its text. Text that would not fit on the page gets smaller, because nothing may be cut off. */
internal fun textBoxSize(text: String, wanted: TextBoxStyle, pageWidth: Float, pageHeight: Float): TextBoxSize {
    var style = wanted
    while (true) {
        val widest = minOf(max(220f, 220f * style.size / 12f), pageWidth * .86f)
        val layout = textLayout(text, widest, style)
        val height = layout.height / FINE + 2 * ABOVE_TEXT
        if (height <= pageHeight * .9f || style.size <= 2f) {
            val longest = (0 until layout.lineCount).maxOfOrNull(layout::getLineWidth) ?: 0f
            return TextBoxSize(minOf(ceil(longest / FINE) + 2 * BESIDE_TEXT + 1f, widest), minOf(height, pageHeight), style)
        }
        style = style.copy(size = style.size * .92f)
    }
}

/** A drawing in points that consists of text. */
internal class TextDrawing(val width: Float, val height: Float, val draw: (Canvas) -> Unit)

/**
 * Makes drawings of text ready for a PDF. Android draws them, so every script it knows is shown correctly, and its PDF writer
 * keeps the letters as text that other apps can find, copy and read aloud.
 */
internal fun PDDocument.textForms(drawings: List<TextDrawing>): List<PDFormXObject> {
    if (drawings.isEmpty()) return emptyList()
    val pages = PdfDocument()
    val bytes = ByteArrayOutputStream()
    val shaped = ShapedText()
    try {
        drawings.forEachIndexed { index, drawing ->
            val size = PdfDocument.PageInfo.Builder(ceil(drawing.width).toInt().coerceAtLeast(1), ceil(drawing.height).toInt().coerceAtLeast(1), index + 1)
            val page = pages.startPage(size.create())
            shaped.startPage(page.canvas)
            drawing.draw(page.canvas)
            pages.finishPage(page)
        }
        pages.writeTo(bytes)
    } finally { pages.close() }
    return PDDocument.load(bytes.toByteArray()).use { source ->
        shaped.addTo(source)
        val importer = LayerUtility(this)
        drawings.indices.map { importer.importPageAsForm(source, it) }
    }
}

/** Android’s pages have whole points and grow downwards, so the drawing hangs from the top of its form. */
internal val TextDrawing.hang: Float get() = height - ceil(height).coerceAtLeast(1f)

private const val NOTE_PREFIX = "PDFPrinter-"
private fun key(name: String) = COSName.getPDFName(name)
// What the editor needs to know about a text box in order to change it later.
private val boxKey = key("PDFPrinterTextBox")
/** Text from Fill & Sign, which is part of the page but was not printed on it. */
internal val addedTextKey: COSName = key("PDFPrinterAddedText")
private val guardKey = key("PDFPrinterGuard")
// The only thing that earlier versions wrote down besides the text and its place.
private val earlierAngle = key("PDFPrinterAngle")

/** A text box that lies on top of the page: from earlier versions of the app, or because the owner of the PDF only allows additions like this. */
internal fun PDAnnotation.isTextBox() = annotationName?.startsWith(NOTE_PREFIX) == true

private fun PDPage.parts(): List<COSStream> = when (val contents = cosObject.getDictionaryObject(COSName.CONTENTS)) {
    is COSStream -> listOf(contents)
    is COSArray -> (0 until contents.size()).mapNotNull { contents.getObject(it) as? COSStream }
    else -> emptyList()
}

private fun PDPage.keep(parts: List<COSStream>) = setContents(parts.map(::PDStream))

internal val PDPage.hasNotes: Boolean get() = parts().any { it.containsKey(boxKey) } || annotations.any { it.isTextBox() }
internal val PDPage.hasAddedText: Boolean get() = hasNotes || parts().any { it.containsKey(addedTextKey) }

/** The text boxes that may be changed. Those that are part of the page belong to it when only additions are allowed. */
internal fun PDPage.notes(rights: Set<PdfRight>): List<PdfNote> =
    (if (PdfRight.CHANGE in rights) parts().mapNotNull { it.getCOSDictionary(boxKey)?.note() } else emptyList()) +
        annotations.filter { it.isTextBox() }.mapNotNull { it.note() }

private fun COSDictionary.style() = TextBoxStyle(
    getFloat(key("Size"), 12f).takeIf { it.isFinite() && it > 0f } ?: 12f,
    TextInk.entries.firstOrNull { it.name == getNameAsString(key("Ink")) } ?: TextInk.BLACK,
    TextFill.entries.firstOrNull { it.name == getNameAsString(key("Fill")) } ?: TextFill.NONE,
)

private fun COSDictionary.note(): PdfNote? {
    val place = (getDictionaryObject(key("Box")) as? COSArray)?.toFloatArray()?.takeIf { it.size == 4 && it.all(Float::isFinite) } ?: return null
    return PdfNote(getString(key("Id")) ?: return null, getString(key("Text")).orEmpty(), place[0], place[1], place[2], place[3],
        quarterTurn(getInt(key("Angle"), 0)), style())
}

/** Other apps may move an annotation or change its text, so its own entries count. */
private fun PDAnnotation.note(): PdfNote? {
    val place = rectangle ?: return null
    val saved = cosObject.getCOSDictionary(boxKey)
    return PdfNote(annotationName.removePrefix(NOTE_PREFIX), contents.orEmpty(), place.lowerLeftX, place.lowerLeftY, place.width, place.height,
        quarterTurn(saved?.getInt(key("Angle"), 0) ?: cosObject.getInt(earlierAngle, 0)), saved?.style() ?: TextBoxStyle.EARLIER)
}

private fun PdfNote.entry() = COSDictionary().also { entry ->
    entry.setString(key("Id"), id)
    entry.setString(key("Text"), text)
    entry.setItem(key("Box"), COSArray().apply { setFloatArray(floatArrayOf(left, bottom, width, height)) })
    entry.setInt(key("Angle"), angle)
    entry.setFloat(key("Size"), style.size)
    entry.setName(key("Ink"), style.ink.name)
    entry.setName(key("Fill"), style.fill.name)
}

private val PdfNote.formName get() = key(NOTE_PREFIX + id)

/** Takes the text boxes that may be changed off a page, with everything the file knew about them. */
internal fun PDPage.removeNotes(rights: Set<PdfRight>) {
    val (boxes, rest) = parts().partition { it.containsKey(boxKey) && PdfRight.CHANGE in rights }
    if (boxes.isNotEmpty()) {
        val forms = resources?.cosObject?.getCOSDictionary(COSName.XOBJECT)
        boxes.mapNotNull { it.getCOSDictionary(boxKey)?.note() }.forEach { forms?.removeItem(it.formName) }
        keep(rest)
    }
    if (annotations.any { it.isTextBox() }) annotations = annotations.filterNot { it.isTextBox() }
}

/** Tells what was just added at the end of the page from the text that was there before. */
internal fun PDPage.markLastPartAsAdded() = parts().last().setBoolean(addedTextKey, true)

/** Leaves only what was on the page before text was added in this app. */
internal fun PDPage.removeAddedText() {
    removeNotes(setOf(PdfRight.CHANGE))
    val parts = parts()
    if (parts.any { it.containsKey(addedTextKey) }) keep(parts.filterNot { it.containsKey(addedTextKey) })
}

/** On paper there is nothing left to edit. */
internal fun PDPage.forgetNotes() = parts().forEach { it.removeItem(boxKey) }

/** Replaces the text boxes of a page. They become part of the page, unless its owner only allows additions on top of it. */
internal fun PDDocument.putNotes(page: PDPage, notes: List<PdfNote>) {
    page.removeNotes(rights)
    if (notes.isEmpty()) return
    val drawings = notes.map { TextDrawing(it.uprightWidth, it.uprightHeight, it::draw) }
    val forms = textForms(drawings)
    if (PdfRight.CHANGE in rights) {
        val resources = page.resources ?: PDResources().also { page.resources = it }
        val boxes = notes.indices.map { index ->
            val note = notes[index]
            resources.put(note.formName, forms[index])
            drawing(note.upright(note.left, note.bottom), drawings[index].hang, note.formName).apply { setItem(boxKey, note.entry()) }
        }
        page.keep(guarded(page.parts()) + boxes)
    } else page.annotations = page.annotations + notes.indices.map { index ->
        val note = notes[index]
        PDAnnotationMarkup().apply {
            cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_FREETEXT)
            annotationName = NOTE_PREFIX + note.id
            contents = note.text
            defaultAppearance = "/Helv ${note.style.size.roundToInt()} Tf 0 g"
            rectangle = PDRectangle(note.left, note.bottom, note.width, note.height)
            isPrinted = true
            this.page = page
            cosObject.setItem(boxKey, note.entry())
            appearance = PDAppearanceDictionary().apply {
                setNormalAppearance(PDAppearanceStream(this@putNotes).also { shown ->
                    shown.resources = PDResources()
                    shown.bBox = PDRectangle(note.width, note.height)
                    PDPageContentStream(this@putNotes, shown).use {
                        it.transform(note.upright(0f, 0f))
                        it.transform(Matrix.getTranslateInstance(0f, drawings[index].hang))
                        it.drawForm(forms[index])
                    }
                })
            }
        }
    }
}

/** Whatever the page itself does to its coordinates must not move what is added after it. */
private fun PDDocument.guarded(parts: List<COSStream>): List<COSStream> {
    if (parts.isEmpty() || parts.size > 1 && parts.first().containsKey(guardKey) && parts.last().containsKey(guardKey)) return parts
    fun guard(operator: String) = content(Operator.getOperator(operator)).apply { setBoolean(guardKey, true) }
    return listOf(guard(OperatorName.SAVE)) + parts + guard(OperatorName.RESTORE)
}

private fun PDDocument.content(vararg tokens: Any): COSStream = document.createCOSStream().also { stream ->
    stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(*tokens) }
}

private fun PDDocument.drawing(place: Matrix, hang: Float, form: COSName): COSStream {
    fun Matrix.tokens() = toCOSArray().toList().toTypedArray<Any>() + Operator.getOperator(OperatorName.CONCAT)
    return content(Operator.getOperator(OperatorName.SAVE), *place.tokens(), *Matrix.getTranslateInstance(0f, hang).tokens(),
        form, Operator.getOperator(OperatorName.DRAW_OBJECT), Operator.getOperator(OperatorName.RESTORE))
}

/** From upright coordinates in the box to the page. Turned against the page rotation, so that the text reads upright on the turned page. */
private fun PdfNote.upright(x: Float, y: Float): Matrix = when (angle) {
    90 -> Matrix(0f, 1f, -1f, 0f, x + width, y)
    180 -> Matrix(-1f, 0f, 0f, -1f, x + width, y + height)
    270 -> Matrix(0f, -1f, 1f, 0f, x, y + height)
    else -> Matrix(1f, 0f, 0f, 1f, x, y)
}

internal fun quarterTurn(angle: Int): Int = ((angle % 360 + 360) % 360 / 90) * 90
