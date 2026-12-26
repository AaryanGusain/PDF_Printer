package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDVariableText
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/** [image] is what the screen shows. Typed [text] is saved as text in the same place, and everything else as the picture. */
data class FillMark(val page: Int, val x: Float, val y: Float, val width: Float, val image: Bitmap, val label: String, val text: String? = null)

/** Text, a date, a checkmark or a signature that still needs its place on the page. */
internal data class PendingMark(val bitmap: Bitmap, val label: String, val width: Float, val text: String? = null)
internal enum class FillDialog { TEXT, FIELD, FIELDS, SIGNATURE }
internal enum class SignatureMode(val label: String) { DRAW("Draw"), TYPE("Type"), IMAGE("Image") }

/** A signature in progress. The screen that asked for it keeps it, because people turn the phone sideways to sign. */
internal class SignatureDraft {
    var mode by mutableStateOf(SignatureMode.DRAW)
    var typed by mutableStateOf("")
    var strokes by mutableStateOf<List<List<Offset>>>(emptyList())
    /** A photo or picture of a signature, the part of it that counts, and whether its paper stays. */
    var selected by mutableStateOf<Bitmap?>(null)
    var crop by mutableStateOf(PageRegion(0f, 0f, 1f, 1f))
    var keepPaper by mutableStateOf(false)
    var reuse by mutableStateOf(false)
}

class FillSession(val fields: List<FillField>, val canPlaceMarks: Boolean) {
    internal var pending by mutableStateOf<PendingMark?>(null)
    internal var dialog by mutableStateOf<FillDialog?>(null)
    internal var typed by mutableStateOf("")
    internal var entries by mutableStateOf<Map<String, String>>(emptyMap())
    /** The field whose box was tapped, while its dialog is open. */
    internal var editing by mutableStateOf<String?>(null)
    internal var signature by mutableStateOf(SignatureDraft())
    var values by mutableStateOf(fields.associate { it.name to it.value })
    var marks by mutableStateOf<List<FillMark>>(emptyList())
    /** The place in [marks] of the one that can be moved with the handles. */
    internal var chosen by mutableStateOf<Int?>(null)
    var page by mutableStateOf(0)
    /** Whether the copy gets the answers as part of its pages, where nobody can change them any more. */
    var lock by mutableStateOf(false)
    val changes get() = fields.filter { values[it.name] != it.value }.associate { it.name to values.getValue(it.name) }
    val dirty get() = marks.isNotEmpty() || changes.isNotEmpty()

    /** What the saved copy will show on a page that the original doesn’t. */
    internal fun changesOn(page: Int): Map<String, String> {
        val here = fields.filter { field -> field.boxes.any { it.page == page } }.map { it.name }.toSet()
        return changes.filterKeys { it in here }
    }

    internal fun add(mark: FillMark) {
        marks = marks + mark
        chosen = marks.lastIndex
    }

    internal fun change(index: Int, mark: FillMark) { marks = marks.mapIndexed { at, old -> if (at == index) mark else old } }

    internal fun remove(index: Int) {
        marks = marks.filterIndexed { at, _ -> at != index }
        chosen = null
    }

    internal fun edit(field: FillField? = null) {
        entries = values
        editing = field?.name
        dialog = if (field == null) FillDialog.FIELDS else FillDialog.FIELD
    }

    /** A tap ticks a check box or picks an option, and a second tap takes it back. Everything else needs the keyboard or a list. */
    internal fun tap(field: FillField, box: FieldBox) {
        val value = values[field.name]
        when {
            field.check -> values = values + (field.name to if (value == "yes") "no" else "yes")
            box.option != null -> values = values + (field.name to if (value == box.option) NO_OPTION else box.option)
            else -> edit(field)
        }
    }
}

internal const val NO_OPTION = "Off"

internal fun PdfEngine.readFill(file: File): FillSession = load(file).use { pdf ->
    val rights = pdf.rights
    FillSession(if (PdfRight.FILL in rights) pdf.fillableFields() else emptyList(), PdfRight.CHANGE in rights || PdfRight.ANNOTATE in rights)
}

internal suspend fun PdfEngine.saveFill(
    source: File, output: File, fields: Map<String, String>, marks: List<FillMark>, lock: Boolean = false,
): File = load(source).use { pdf ->
    pdf.fillIn(fields)
    if (lock) pdf.lockAnswers()
    pdf.appendFillMarks(marks)
    coroutineContext.ensureActive()
    saveCopy(pdf, source, output)
    output
}

/** Writes the values into the form and draws them. The fields stay, so that a mistake can be corrected later. */
internal suspend fun PDDocument.fillIn(fields: Map<String, String>) {
    if (fields.isEmpty()) return
    val form = documentCatalog.acroForm
    if (PdfRight.FILL !in rights || form == null) throw FileProblem("This PDF doesn’t allow form changes.")
    if (form.defaultResources == null) form.defaultResources = PDResources()
    val helvetica = COSName.getPDFName("Helv")
    if (form.defaultResources.getFont(helvetica) == null) form.defaultResources.put(helvetica, PDType1Font.HELVETICA)
    if (form.defaultAppearance.isNullOrBlank()) form.defaultAppearance = "/Helv 0 Tf 0 g"
    // PDFBox draws a value as it is set, unless the form asks the program that shows it to do that.
    val drawnByViewer = form.needAppearances
    form.setNeedAppearances(false)
    val unicode by lazy {
        // A copy that is corrected again already has it.
        if (form.defaultResources.getFont(unicodeFont) == null) {
            PDFBoxResourceLoader.getStream("com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf")
                .use { form.defaultResources.put(unicodeFont, PDType0Font.load(this, it, false)) }
        }
        unicodeFont
    }
    for ((name, value) in fields) {
        coroutineContext.ensureActive()
        val field = form.getField(name)
        if (field == null || field.isReadOnly) throw FileProblem("A form field is no longer available.")
        when (field) {
            is PDCheckBox -> when (value) { "yes" -> field.check(); "no" -> field.unCheck(); else -> field.value = value }
            is PDTextField -> field.show(this, value, { unicode }) { field.value = it }
            is PDComboBox -> {
                // PDFBox draws whatever a dropdown is set to. People see the label, and the form keeps the code.
                field.show(this, field.choices().firstOrNull { it.first == value }?.second ?: value, { unicode }) { field.setValue(it) }
                field.cosObject.setString(COSName.V, value)
            }
            is PDChoice -> field.show(this, value, { unicode }) { field.setValue(it) }
            is PDRadioButton -> field.value = value
            else -> throw FileProblem("This PDF contains an unsupported field.")
        }
        // Some forms leave out that a field is meant for paper. What people type is.
        for (widget in field.widgets) widget.isPrinted = true
    }
    form.setNeedAppearances(drawnByViewer)
    // Some forms hold everything a second time for Adobe’s programs, which would show the old answers.
    form.cosObject.removeItem(COSName.XFA)
    // The permission to fill in a form with Adobe Reader is a signature of the unchanged file. Reader locks the form when it no longer fits.
    documentCatalog.cosObject.getCOSDictionary(permissions)?.let { signed ->
        for (key in listOf("UR", "UR3")) signed.removeItem(COSName.getPDFName(key))
        if (signed.size() == 0) documentCatalog.cosObject.removeItem(permissions)
    }
}

/** Makes the answers part of the pages. Only a place for a digital signature and buttons are left of the form. */
private fun PDDocument.lockAnswers() {
    if (PdfRight.CHANGE !in rights) throw FileProblem("This PDF doesn’t allow locking the answers.")
    val form = documentCatalog.acroForm ?: return
    form.flatten(form.fieldTree.filter { it is PDVariableText || it is PDCheckBox || it is PDRadioButton }, false)
    if (form.fieldTree.none { it is PDTerminalField }) documentCatalog.acroForm = null
}

private val permissions = COSName.getPDFName("Perms")
private val unicodeFont = COSName.getPDFName("PrinterSans")
private val answerPicture = COSName.getPDFName("PrinterAnswer")

/**
 * Draws [text] in the field’s own font. Form fonts often cover English only, so other alphabets use an embedded font,
 * and scripts that need shaping, right-to-left text and emoji are drawn by Android.
 */
private fun PDVariableText.show(pdf: PDDocument, text: String, unicode: () -> COSName, write: (String) -> Unit) {
    // The picture of an earlier answer would stay in the file.
    for (widget in widgets) widget.normalAppearanceStream?.resources?.cosObject?.getCOSDictionary(COSName.XOBJECT)?.removeItem(answerPicture)
    val rightToLeft = text.any { Character.getDirectionality(it) in setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) }
    if (!rightToLeft && runCatching { write(text) }.isSuccess) return
    val font = Regex("""/\S+\s+(-?[\d.]+)\s+Tf""")
    val points = font.find(defaultAppearance.orEmpty())?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
    fun String.withUnicodeFont() = if (font in this) replace(font) { "/" + unicode().name + " " + it.groupValues[1] + " Tf" }
        else "/" + unicode().name + " 0 Tf 0 g"
    val parts = (listOf(cosObject) + widgets.map { it.cosObject }).distinct()
    val looks = parts.map { it.getString(COSName.DA) }
    defaultAppearance = defaultAppearance.orEmpty().withUnicodeFont()
    for (widget in widgets.map { it.cosObject }) widget.getString(COSName.DA)?.let { widget.setString(COSName.DA, it.withUnicodeFont()) }
    if (!rightToLeft && runCatching { write(text) }.isSuccess) return

    write("") // Keeps the field’s border and background.
    cosObject.setString(COSName.V, text)
    // The next answer may fit the field’s own font again.
    for ((part, look) in parts.zip(looks)) if (look == null) part.removeItem(COSName.DA) else part.setString(COSName.DA, look)
    val multiline = (this as? PDTextField)?.isMultiline == true
    val shown = if (multiline) text else text.lines().joinToString(" ") { it.trim() }.trim()
    for (widget in widgets) {
        val appearance = widget.normalAppearanceStream ?: throw FileProblem("Couldn’t fill in “" + partialName + "”.")
        val box = appearance.bBox
        val bitmap = fieldTextBitmap(shown, box.width, box.height, points, multiline, q)
        val picture = try { LosslessFactory.createFromImage(pdf, bitmap) } finally { bitmap.recycle() }
        // Several fields may share their resources.
        val resources = COSDictionary(appearance.resources?.cosObject ?: COSDictionary())
        resources.setItem(COSName.XOBJECT, COSDictionary(resources.getCOSDictionary(COSName.XOBJECT) ?: COSDictionary()).apply { setItem(answerPicture, picture) })
        appearance.resources = PDResources(resources)
        val stream = appearance.cosObject
        val drawing = stream.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1)
        // Whoever changes the answer later replaces the part between BMC and EMC.
        val end = drawing.lastIndexOf("EMC").takeIf { it >= 0 } ?: drawing.length
        stream.createOutputStream(COSName.FLATE_DECODE).use {
            it.write((drawing.substring(0, end) + "\nq ${box.width} 0 0 ${box.height} ${box.lowerLeftX} ${box.lowerLeftY} cm /${answerPicture.name} Do Q\n" +
                drawing.substring(end)).toByteArray(Charsets.ISO_8859_1))
        }
    }
}

private fun fieldTextBitmap(text: String, width: Float, height: Float, points: Float, multiline: Boolean, alignment: Int): Bitmap {
    val scale = (2400f / maxOf(width, height, 1f)).coerceIn(1f, 4f)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    // The field says left or right. Android counts from where the text starts, which is on the right in Hebrew.
    val rightToLeft = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)
    val start = Layout.Alignment.ALIGN_NORMAL
    val end = Layout.Alignment.ALIGN_OPPOSITE
    fun layout(size: Float): StaticLayout {
        paint.textSize = size * scale
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, ((width - 4f) * scale).toInt().coerceAtLeast(1))
            .setAlignment(when (alignment) {
                PDVariableText.QUADDING_CENTERED -> Layout.Alignment.ALIGN_CENTER
                PDVariableText.QUADDING_RIGHT -> if (rightToLeft) start else end
                else -> if (rightToLeft) end else start
            }).setTextDirection(if (rightToLeft) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR).setIncludePad(false).build()
    }
    var size = if (points > 0f) points else if (multiline) 12f else (height * .7f).coerceAtMost(14f)
    var lines = layout(size)
    while (size > 3f && (lines.height > height * scale || !multiline && lines.lineCount > 1)) {
        size *= .92f
        lines = layout(size)
    }
    return Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        canvas.translate(2f * scale, if (multiline) 2f * scale else (it.height - lines.height) / 2f)
        lines.draw(canvas)
    }
}

internal suspend fun PDDocument.appendFillMarks(marks: List<FillMark>) {
    val printed = PdfRight.CHANGE in rights
    if (marks.isNotEmpty() && !printed && PdfRight.ANNOTATE !in rights) throw FileProblem("This PDF doesn’t allow adding marks.")
    for ((index, pageMarks) in marks.groupBy { it.page }) {
        coroutineContext.ensureActive()
        val page = getPage(index)
        val layout = PdfPageLayout(page)
        val pageWidth = layout.width
        val pageHeight = layout.height
        val images = java.util.IdentityHashMap<Bitmap, com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject>()
        val (typed, pictures) = pageMarks.partition { it.text != null }
        val drawings = typed.map { FormText(it.text.orEmpty()).drawing() }
        val forms = typed.zip(drawings.zip(textForms(drawings))).toMap(java.util.IdentityHashMap())
        fun PDPageContentStream.draw(marks: List<FillMark>) {
            saveGraphicsState()
            transform(layout.displayToPdf)
            for (mark in marks) {
                val box = mark.bounds(pageWidth, pageHeight)
                val text = forms[mark]
                if (text == null) {
                    val ink = images.getOrPut(mark.image) { LosslessFactory.createFromImage(this@appendFillMarks, mark.image) }
                    drawImage(ink, box.left, pageHeight - box.bottom, box.width(), box.height())
                } else {
                    val (drawing, form) = text
                    saveGraphicsState()
                    transform(Matrix(box.width() / drawing.width, 0f, 0f, box.height() / drawing.height, box.left, pageHeight - box.bottom))
                    transform(Matrix.getTranslateInstance(0f, drawing.hang))
                    drawForm(form)
                    restoreGraphicsState()
                }
            }
            restoreGraphicsState()
        }
        fun print(marks: List<FillMark>) = PDPageContentStream(this, page, PDPageContentStream.AppendMode.APPEND, true, true).use { it.draw(marks) }
        if (printed) {
            if (pictures.isNotEmpty()) print(pictures)
            if (typed.isNotEmpty()) {
                print(typed)
                page.markLastPartAsAdded()
            }
        }
        // Some owners only allow additions on top of the page, such as stamps.
        else page.annotations = page.annotations + pageMarks.map { mark ->
            val box = mark.bounds(pageWidth, pageHeight)
            val corners = listOf(PagePoint(box.left / pageWidth, box.top / pageHeight), PagePoint(box.right / pageWidth, box.bottom / pageHeight)).map(layout::toPdf)
            val place = PDRectangle(corners.minOf { it.x }, corners.minOf { it.y }, abs(corners[0].x - corners[1].x), abs(corners[0].y - corners[1].y))
            PDAnnotationRubberStamp().apply {
                rectangle = place
                contents = mark.label
                isPrinted = true
                this.page = page
                appearance = PDAppearanceDictionary().apply {
                    // Drawn in the coordinates of the page, so the stamp ends up exactly where it was placed.
                    setNormalAppearance(PDAppearanceStream(this@appendFillMarks).apply { bBox = place; resources = PDResources() }
                        .also { drawing -> PDPageContentStream(this@appendFillMarks, drawing).use { it.draw(listOf(mark)) } })
                }
            }
        }
    }
}

/** The largest height of a mark as a part of the page. */
internal const val LARGEST_MARK = .42f

/** Half an inch high on a Letter page like a signature with a pen, or narrower if it is long. */
internal fun signatureWidth(ink: Bitmap): Float = min(.27f, 36f * ink.width / ink.height / PDRectangle.LETTER.width)

internal fun FillMark.bounds(pageWidth: Float, pageHeight: Float): android.graphics.RectF {
    val ratio = image.height.toFloat() / image.width
    val w = min(pageWidth * width, pageHeight * LARGEST_MARK / ratio)
    val h = w * ratio
    val left = (x * pageWidth - w / 2f).coerceIn(0f, (pageWidth - w).coerceAtLeast(0f))
    val top = (y * pageHeight - h / 2f).coerceIn(0f, (pageHeight - h).coerceAtLeast(0f))
    return android.graphics.RectF(left, top, left + w, top + h)
}

private const val FORM_TEXT_PIXELS = 76f

/** Part of the page width that shows typed text at 14 points on a Letter page, whatever its length. */
internal fun formTextWidth(text: Bitmap): Float = (text.width / FORM_TEXT_PIXELS * 14f / PDRectangle.LETTER.width).coerceAtMost(.94f)

/** One line of typed text, measured in the pixels of the picture that shows it on the screen. */
private class FormText(private val value: String, signature: Boolean = false) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).withSeparateLetters().apply {
        color = Color.rgb(23, 29, 54)
        textSize = FORM_TEXT_PIXELS
        typeface = if (signature) Typeface.create("cursive", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val space = 9f
    private val font = paint.fontMetrics
    val width = ceil(paint.measureText(value) + space * 2).toInt().coerceAtLeast(1)
    val height = ceil(font.descent - font.ascent + space * 2).toInt().coerceAtLeast(1)

    fun draw(canvas: Canvas) = canvas.drawLine(value, space, space - font.ascent, paint)

    fun drawing(): TextDrawing = (14f / FORM_TEXT_PIXELS).let { points ->
        TextDrawing(width * points, height * points) { canvas -> canvas.scale(points, points); draw(canvas) }
    }
}

internal fun formTextBitmap(value: String, signature: Boolean = false): Bitmap = FormText(value, signature).let { text ->
    Bitmap.createBitmap(text.width, text.height, Bitmap.Config.ARGB_8888).also { text.draw(Canvas(it)) }
}

internal fun saveReusableSignature(file: File, bitmap: Bitmap) {
    val storage = AtomicFile(file)
    val output = storage.startWrite()
    try {
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw FileProblem("Couldn’t save the signature.")
        storage.finishWrite(output)
    } catch (failure: Exception) {
        storage.failWrite(output)
        throw failure
    }
}
