package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.min

data class FillField(
    val name: String, val label: String, val value: String,
    val check: Boolean = false, val options: List<Pair<String, String>> = emptyList(),
    val maxLength: Int = 0,
)

data class FillMark(val page: Int, val x: Float, val y: Float, val width: Float, val image: Bitmap, val label: String)

/** Text, a date, a checkmark or a signature that still needs its place on the page. */
internal data class PendingMark(val bitmap: Bitmap, val label: String, val width: Float)
internal enum class FillDialog { TEXT, FIELDS, SIGNATURE }
internal enum class SignatureMode(val label: String) { DRAW("Draw"), TYPE("Type"), IMAGE("Image") }

/** A signature in progress. The screen that asked for it keeps it, because people turn the phone sideways to sign. */
internal class SignatureDraft {
    var mode by mutableStateOf(SignatureMode.DRAW)
    var typed by mutableStateOf("")
    var strokes by mutableStateOf<List<List<Offset>>>(emptyList())
    var selected by mutableStateOf<Bitmap?>(null)
    var reuse by mutableStateOf(false)
}

class FillSession(val fields: List<FillField>, val canPlaceMarks: Boolean) {
    internal var pending by mutableStateOf<PendingMark?>(null)
    internal var dialog by mutableStateOf<FillDialog?>(null)
    internal var typed by mutableStateOf("")
    internal var entries by mutableStateOf<Map<String, String>>(emptyMap())
    internal var signature by mutableStateOf(SignatureDraft())
    var values by mutableStateOf(fields.associate { it.name to it.value })
    var marks by mutableStateOf<List<FillMark>>(emptyList())
    var page by mutableStateOf(0)
    val dirty get() = marks.isNotEmpty() || fields.any { values[it.name] != it.value }
}

internal fun PdfEngine.readFill(file: File): FillSession = load(file).use { pdf ->
    val permission = pdf.currentAccessPermission
    val form = pdf.documentCatalog.acroForm
    val fields = if (!permission.canFillInForm() || form == null) emptyList() else form.fieldTree.mapNotNull { field ->
        if (field.isReadOnly) return@mapNotNull null
        val name = field.fullyQualifiedName ?: return@mapNotNull null
        val label = field.alternateFieldName?.takeIf(String::isNotBlank) ?: field.partialName ?: name
        val value = field.valueAsString.orEmpty()
        when (field) {
            is PDTextField -> FillField(name, label, value, maxLength = field.maxLen.coerceAtLeast(0))
            is PDCheckBox -> FillField(name, label, if (field.isChecked) "yes" else "no", check = true)
            is PDChoice -> if (field.isMultiSelect) null else FillField(name, label, field.value.firstOrNull().orEmpty(),
                options = field.optionsExportValues.ifEmpty { field.options }.zip(field.optionsDisplayValues.ifEmpty { field.options }))
            is PDRadioButton -> FillField(name, label, value,
                options = field.onValues.sorted().map { it to it })
            else -> null
        }
    }
    FillSession(fields, permission.canModify())
}

internal suspend fun PdfEngine.saveFill(
    source: File, output: File, fields: Map<String, String>, marks: List<FillMark>,
): File = load(source).use { pdf ->
    val permissions = pdf.currentAccessPermission
    if (fields.isNotEmpty()) {
        val form = pdf.documentCatalog.acroForm
        if (!permissions.canFillInForm() || form == null) throw FileProblem("This PDF doesn’t allow form changes.")
        if (form.defaultResources == null) form.defaultResources = PDResources()
        val helvetica = COSName.getPDFName("Helv")
        if (form.defaultResources.getFont(helvetica) == null) form.defaultResources.put(helvetica, PDType1Font.HELVETICA)
        if (form.defaultAppearance.isNullOrBlank()) form.defaultAppearance = "/Helv 0 Tf 0 g"
        val filled = fields.map { (name, value) ->
            coroutineContext.ensureActive()
            val field = form.getField(name)
            if (field == null || field.isReadOnly) throw FileProblem("A form field is no longer available.")
            when (field) {
                is PDCheckBox -> if (value == "yes") field.check() else field.unCheck()
                is PDTextField -> field.value = value
                is PDChoice -> field.setValue(value)
                is PDRadioButton -> field.value = value
                else -> throw FileProblem("This PDF contains an unsupported field.")
            }
            field
        }
        form.setNeedAppearances(false)
        form.flatten(filled, true)
    }
    pdf.appendFillMarks(marks)
    coroutineContext.ensureActive()
    pdf.save(output)
    check(output, FileKind.PDF)
    output
}

internal suspend fun PDDocument.appendFillMarks(marks: List<FillMark>) {
    if (marks.isNotEmpty() && !currentAccessPermission.canModify()) throw FileProblem("This PDF doesn’t allow adding marks.")
    for ((index, pageMarks) in marks.groupBy { it.page }) {
        coroutineContext.ensureActive()
        val page = getPage(index)
        val layout = PdfPageLayout(page)
        val pageWidth = layout.width
        val pageHeight = layout.height
        PDPageContentStream(this, page, PDPageContentStream.AppendMode.APPEND, true, true).use { content ->
            content.saveGraphicsState()
            content.transform(layout.displayToPdf)
            val images = java.util.IdentityHashMap<Bitmap, com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject>()
            for (mark in pageMarks) {
                coroutineContext.ensureActive()
                val box = mark.bounds(pageWidth, pageHeight)
                val ink = images.getOrPut(mark.image) { LosslessFactory.createFromImage(this, mark.image) }
                content.drawImage(ink, box.left, pageHeight - box.bottom, box.width(), box.height())
            }
            content.restoreGraphicsState()
        }
    }
}

internal fun FillMark.bounds(pageWidth: Float, pageHeight: Float): android.graphics.RectF {
    val ratio = image.height.toFloat() / image.width
    val w = min(pageWidth * width, pageHeight * .42f / ratio)
    val h = w * ratio
    val left = (x * pageWidth - w / 2f).coerceIn(0f, (pageWidth - w).coerceAtLeast(0f))
    val top = (y * pageHeight - h / 2f).coerceIn(0f, (pageHeight - h).coerceAtLeast(0f))
    return android.graphics.RectF(left, top, left + w, top + h)
}

private const val FORM_TEXT_PIXELS = 76f

/** Part of the page width that shows typed text at 14 points on a Letter page, whatever its length. */
internal fun formTextWidth(text: Bitmap): Float = (text.width / FORM_TEXT_PIXELS * 14f / PDRectangle.LETTER.width).coerceAtMost(.94f)

internal fun formTextBitmap(value: String, signature: Boolean = false): Bitmap {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(23, 29, 54)
        textSize = FORM_TEXT_PIXELS
        typeface = if (signature) Typeface.create("cursive", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
    }
    val space = 9f
    val font = paint.fontMetrics
    val width = ceil(paint.measureText(value) + space * 2).toInt().coerceAtLeast(1)
    val height = ceil(font.descent - font.ascent + space * 2).toInt().coerceAtLeast(1)
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).drawText(value, space, space - font.ascent, paint)
    }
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
