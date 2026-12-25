package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

enum class MarkupColor(val label: String, val rgb: Int) {
    YELLOW("Yellow", 0xFFCF35), MINT("Mint", 0x41C9A1), PINK("Pink", 0xF879A7),
    INDIGO("Indigo", 0x4838C9), BLACK("Black", 0x222238), BLUE("Blue", 0x206FCE),
}

sealed interface PdfMarkup {
    val page: Int
    val id: String
    data class Highlight(override val page: Int, val regions: List<PageRegion>, val color: MarkupColor,
                         override val id: String = UUID.randomUUID().toString()) : PdfMarkup
    data class Ink(override val page: Int, val points: List<PagePoint>, val color: MarkupColor,
                   override val id: String = UUID.randomUUID().toString()) : PdfMarkup
    data class Comment(override val page: Int, val anchor: PagePoint, val text: String,
                       override val id: String = UUID.randomUUID().toString()) : PdfMarkup
}

/** Text that is being typed about [subject]. It belongs to the open document, so turning the phone keeps it. */
internal class Draft<T>(val subject: T, text: String = "") {
    var text by mutableStateOf(text)
}

internal class MarkupHistory(val initial: List<PdfMarkup>, val undo: List<List<PdfMarkup>>, val marks: List<PdfMarkup>,
                             val redo: List<List<PdfMarkup>>)

class MarkupSession internal constructor(start: MarkupHistory, val base: File, val scratch: File?) {
    constructor(initial: List<PdfMarkup>, base: File, scratch: File?) :
        this(MarkupHistory(initial.toList(), emptyList(), initial.toList(), emptyList()), base, scratch)

    private val initial = start.initial
    private var undo by mutableStateOf(start.undo)
    private var redo by mutableStateOf(start.redo)
    var marks by mutableStateOf(start.marks)
        private set
    internal val history get() = MarkupHistory(initial, undo, marks, redo)
    var page by mutableIntStateOf(0)
    internal var editing by mutableStateOf<Draft<PdfMarkup.Comment>?>(null)
    val dirty get() = initial != marks
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun change(next: List<PdfMarkup>) {
        if (next == marks) return
        undo = (undo + listOf(marks)).takeLast(50)
        redo = emptyList()
        marks = next
    }

    fun undo() {
        val previous = undo.lastOrNull() ?: return
        redo = redo + listOf(marks)
        undo = undo.dropLast(1)
        marks = previous
    }

    fun redo() {
        val next = redo.lastOrNull() ?: return
        undo = undo + listOf(marks)
        redo = redo.dropLast(1)
        marks = next
    }
}

private val markupData = COSName.getPDFName("PDFPrinterMarkup")
internal fun PDAnnotation.appMarkup() = cosObject.getString(markupData) != null

internal suspend fun PdfEngine.openMarkup(source: File, scratch: File): MarkupSession = load(source).use { pdf ->
    if (!pdf.currentAccessPermission.canModifyAnnotations()) throw FileProblem("This PDF doesn’t allow markup changes.")
    val marks = mutableListOf<PdfMarkup>()
    for ((index, page) in pdf.pages.withIndex()) {
        coroutineContext.ensureActive()
        val current = PdfPageLayout(page).rotation
        val existing = page.annotations
        val editable = existing.mapNotNull { annotation ->
            annotation.readMarkup(index, current)?.let { annotation to it }
        }
        marks += editable.map { it.second }
        if (editable.isNotEmpty()) {
            val edited = editable.map { it.first.cosObject }.toSet()
            page.annotations = existing.filterNot { it.cosObject in edited }
        }
    }
    if (marks.isEmpty()) {
        scratch.deleteRecursively()
        MarkupSession(marks, source, null)
    } else {
        val base = File(scratch, "markup-preview.pdf")
        saveCopy(pdf, source, base)
        MarkupSession(marks, base, scratch)
    }
}

internal suspend fun PdfEngine.saveMarkup(source: File, output: File, marks: List<PdfMarkup>): File =
    load(source).use { pdf ->
        if (!pdf.currentAccessPermission.canModifyAnnotations()) throw FileProblem("This PDF doesn’t allow markup changes.")
        val byPage = marks.groupBy { it.page }
        for ((index, page) in pdf.pages.withIndex()) {
            coroutineContext.ensureActive()
            val layout = PdfPageLayout(page)
            val prior = page.annotations
            val retained = prior.filter { it.readMarkup(index, layout.rotation) == null }
            val edits = byPage[index].orEmpty().map { mark -> markupAnnotation(pdf, page, layout, mark) }
            if (retained.size != prior.size || edits.isNotEmpty()) page.annotations = retained + edits
        }
        coroutineContext.ensureActive()
        saveCopy(pdf, source, output)
        output
    }

private fun markupAnnotation(pdf: PDDocument, page: PDPage, layout: PdfPageLayout, mark: PdfMarkup): PDAnnotation {
    val rgb = when (mark) {
        is PdfMarkup.Highlight -> mark.color.rgb
        is PdfMarkup.Ink -> mark.color.rgb
        is PdfMarkup.Comment -> MarkupColor.INDIGO.rgb
    }
    val paint = pdfColor(rgb)
    val strokeWidth = minOf(layout.width, layout.height) * .0048f
    val radius = minOf(layout.width, layout.height) * .016f
    val pad = when (mark) {
        is PdfMarkup.Highlight -> .4f
        is PdfMarkup.Ink -> strokeWidth
        is PdfMarkup.Comment -> radius
    }
    val points = when (mark) {
        is PdfMarkup.Highlight -> mark.regions.flatMap { it.corners }
        is PdfMarkup.Ink -> mark.points
        is PdfMarkup.Comment -> listOf(mark.anchor)
    }.map(layout::toPdf)
    val bounds = PageRegion.around(points)
    val left = bounds.left - pad
    val bottom = bounds.top - pad
    val width = bounds.width + 2 * pad
    val height = bounds.height + 2 * pad
    val annotation = when (mark) {
        is PdfMarkup.Highlight -> PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).apply {
            quadPoints = points.flatMap { listOf(it.x, it.y) }.toFloatArray()
        }
        is PdfMarkup.Ink -> PDAnnotationMarkup().apply {
            cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
            inkList = arrayOf(points.flatMap { listOf(it.x, it.y) }.toFloatArray())
        }
        is PdfMarkup.Comment -> PDAnnotationText().apply {
            name = "Comment"
            contents = mark.text
            titlePopup = "PDF Printer"
        }
    }

    annotation.apply {
        rectangle = PDRectangle(left, bottom, width, height)
        isPrinted = true
        color = paint
        annotationName = "PDFPrinterMarkup-" + mark.id
        setPage(page)
        cosObject.setString(markupData, mark.serialize(layout.rotation))
    }

    val appearance = PDAppearanceStream(pdf).apply {
        resources = PDResources()
        bBox = PDRectangle(width, height)
    }
    PDPageContentStream(pdf, appearance).use { content ->
        when (mark) {
            is PdfMarkup.Highlight -> {
                content.setGraphicsStateParameters(PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = .46f
                    blendMode = BlendMode.MULTIPLY
                })
                content.setNonStrokingColor(paint)
                points.chunked(4).forEach { quad ->
                    val rect = PageRegion.around(quad)
                    content.addRect(rect.left - left, rect.top - bottom, rect.width, rect.height)
                    content.fill()
                }
            }
            is PdfMarkup.Ink -> {
                content.setStrokingColor(paint)
                content.setLineWidth(strokeWidth)
                content.setLineCapStyle(1)
                content.setLineJoinStyle(1)
                val start = points.first()
                content.moveTo(start.x - left, start.y - bottom)
                points.drop(1).forEach { content.lineTo(it.x - left, it.y - bottom) }
                content.stroke()
            }
            is PdfMarkup.Comment -> {
                content.setNonStrokingColor(paint)
                drawPin(content, radius)
            }
        }
    }
    annotation.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
    return annotation
}

private fun drawPin(content: PDPageContentStream, radius: Float) {
    val inner = radius * .552285f
    val diameter = radius * 2f
    content.moveTo(diameter, radius)
    content.curveTo(diameter, radius + inner, radius + inner, diameter, radius, diameter)
    content.curveTo(radius - inner, diameter, 0f, radius + inner, 0f, radius)
    content.curveTo(0f, radius - inner, radius - inner, 0f, radius, 0f)
    content.curveTo(radius + inner, 0f, diameter, radius - inner, diameter, radius)
    content.fill()
    content.setNonStrokingColor(1f, 1f, 1f)
    content.addRect(radius * .49f, radius * 1.09f, radius * 1.02f, radius * .17f)
    content.addRect(radius * .49f, radius * .72f, radius * .72f, radius * .17f)
    content.fill()
}

private fun pdfColor(rgb: Int) = PDColor(floatArrayOf(((rgb shr 16) and 255) / 255f,
    ((rgb shr 8) and 255) / 255f, (rgb and 255) / 255f), PDDeviceRGB.INSTANCE)

private fun PdfMarkup.serialize(rotation: Int): String = JSONObject().apply {
    put("id", id)
    put("rotation", rotation)
    when (val mark = this@serialize) {
        is PdfMarkup.Highlight -> {
            put("kind", "highlight")
            put("color", mark.color.name)
            put("regions", JSONArray().apply {
                mark.regions.forEach { box -> put(JSONArray(listOf(box.left, box.top, box.right, box.bottom))) }
            })
        }
        is PdfMarkup.Ink -> {
            put("kind", "ink")
            put("color", mark.color.name)
            put("points", JSONArray().apply { mark.points.forEach { put(JSONArray(listOf(it.x, it.y))) } })
        }
        is PdfMarkup.Comment -> {
            put("kind", "comment")
            put("anchor", JSONArray(listOf(mark.anchor.x, mark.anchor.y)))
        }
    }
}.toString()

private fun PDAnnotation.readMarkup(page: Int, rotation: Int): PdfMarkup? {
    val stored = cosObject.getString(markupData) ?: return null
    return runCatching {
        val data = JSONObject(stored)
        val id = data.getString("id")
        val turn = (rotation - data.getInt("rotation") + 360) % 360
        fun JSONArray.position() = PagePoint(getDouble(0).toFloat().coerceIn(0f, 1f),
            getDouble(1).toFloat().coerceIn(0f, 1f)).turned(turn)
        fun color() = MarkupColor.valueOf(data.getString("color"))
        when (data.getString("kind")) {
            "highlight" -> {
                val regions = data.getJSONArray("regions")
                val boxes = List(regions.length().coerceAtMost(2_000)) { index ->
                    val box = regions.getJSONArray(index)
                    PageRegion(box.getDouble(0).toFloat(), box.getDouble(1).toFloat(),
                        box.getDouble(2).toFloat(), box.getDouble(3).toFloat()).bounded().turned(turn)
                }.filter { it.width > 0f && it.height > 0f }
                boxes.takeIf { it.isNotEmpty() }?.let { PdfMarkup.Highlight(page, it, color(), id) }
            }
            "ink" -> {
                val points = data.getJSONArray("points")
                val path = List(points.length().coerceAtMost(4_000)) { points.getJSONArray(it).position() }
                path.takeIf { it.size >= 2 }?.let { PdfMarkup.Ink(page, it, color(), id) }
            }
            "comment" -> PdfMarkup.Comment(page, data.getJSONArray("anchor").position(), contents.orEmpty(), id)
            else -> null
        }
    }.getOrNull()
}

internal fun PDAnnotation.isHighlight() = subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT

/** A shape to paint on a page image, in page coordinates from 0 to 1. */
internal class PaintedMark(val mark: PdfMarkup, val rgb: Int)

/** The app’s markup, and highlights from other apps, for [paintMarkup]. */
internal fun PDPage.markupToPaint(index: Int, layout: PdfPageLayout): List<PaintedMark> = annotations.filter { it.isDrawn(printing = false) }.mapNotNull { annotation ->
    when (val mark = annotation.readMarkup(index, layout.rotation)) {
        is PdfMarkup.Highlight -> PaintedMark(mark, mark.color.rgb)
        is PdfMarkup.Ink -> PaintedMark(mark, mark.color.rgb)
        is PdfMarkup.Comment -> PaintedMark(mark, MarkupColor.INDIGO.rgb)
        null -> {
            val quads = (annotation as? PDAnnotationTextMarkup)?.takeIf { it.isHighlight() }?.quadPoints ?: return@mapNotNull null
            val regions = (0..quads.size - 8 step 8).map { start ->
                PageRegion.around((0 until 8 step 2).map { layout.toDisplay(PointF(quads[start + it], quads[start + it + 1])) })
            }
            PaintedMark(PdfMarkup.Highlight(index, regions, MarkupColor.YELLOW), runCatching { annotation.color?.toRGB() }.getOrNull() ?: MarkupColor.YELLOW.rgb)
        }
    }
}

internal fun paintMarkup(bitmap: Bitmap, marks: List<PaintedMark>) {
    val canvas = Canvas(bitmap)
    val width = bitmap.width.toFloat()
    val height = bitmap.height.toFloat()
    val side = minOf(width, height)
    for ((mark, rgb) in marks.map { it.mark to it.rgb }) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() or rgb }
        when (mark) {
            is PdfMarkup.Highlight -> {
                // Multiplying with 46% of the color over white gives the same result as the saved highlight.
                fun tint(channel: Int) = (255 * .54f + channel * .46f).roundToInt()
                paint.color = Color.rgb(tint(Color.red(rgb)), tint(Color.green(rgb)), tint(Color.blue(rgb)))
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
                mark.regions.forEach { canvas.drawRect(it.left * width, it.top * height, it.right * width, it.bottom * height, paint) }
            }
            is PdfMarkup.Ink -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = side * .0048f
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                canvas.drawPath(Path().apply {
                    mark.points.forEachIndexed { index, point ->
                        if (index == 0) moveTo(point.x * width, point.y * height) else lineTo(point.x * width, point.y * height)
                    }
                }, paint)
            }
            is PdfMarkup.Comment -> {
                val radius = side * .016f
                val x = mark.anchor.x * width
                val y = mark.anchor.y * height
                canvas.drawCircle(x, y, radius, paint)
                paint.color = Color.WHITE
                canvas.drawRect(x - radius * .51f, y - radius * .26f, x + radius * .51f, y - radius * .09f, paint)
                canvas.drawRect(x - radius * .51f, y + radius * .11f, x + radius * .21f, y + radius * .28f, paint)
            }
        }
    }
}

/** What every PDF app can draw by itself. The app that made it may have left that to the others. */
private val knownKinds = setOf("Text", "FreeText", "Line", "Square", "Circle", "Polygon", "PolyLine", "Highlight", "Underline", "Squiggly", "StrikeOut",
    "Caret", "Ink", "FileAttachment")

/**
 * Whether other PDF apps show this annotation: highlights, stamps, comments and filled-in form fields.
 * Android’s page renderer leaves all of them out, so they have to become part of the page first.
 */
internal fun PDAnnotation.isDrawn(printing: Boolean): Boolean =
    !isHidden && (if (printing) isPrinted else !isNoView) && subtype != "Popup" &&
        (runCatching { normalAppearanceStream }.getOrNull() != null || (subtype in knownKinds && !isReply))

/** A wavy line under the words. PDFBox fills it with a pattern, and Android shows that as a black bar. */
private fun PDAnnotation.drawWave(pdf: PDDocument) {
    val corners = (this as? PDAnnotationTextMarkup)?.quadPoints?.toList()?.chunked(2) { (x, y) -> PagePoint(x, y) } ?: return
    val lines = corners.chunked(4).filter { it.size == 4 }.ifEmpty { return }
    val drawing = PDAppearanceStream(pdf).apply { resources = PDResources() }
    PDPageContentStream(pdf, drawing).use { content ->
        color?.let(content::setStrokingColor)
        for ((topLeft, _, left, right) in lines) {
            val height = hypot(topLeft.x - left.x, topLeft.y - left.y)
            val length = hypot(right.x - left.x, right.y - left.y)
            if (height <= 0f || length <= 0f) continue
            val step = height / 8
            content.setLineWidth(height / 18)
            content.moveTo(left.x, left.y)
            for (wave in 1..(length / step).toInt().coerceAtMost(5_000)) {
                val along = wave * step / length
                val up = if (wave % 2 == 1) step / height else 0f
                content.lineTo(left.x + (right.x - left.x) * along + (topLeft.x - left.x) * up, left.y + (right.y - left.y) * along + (topLeft.y - left.y) * up)
            }
            content.stroke()
        }
    }
    val around = PageRegion.around(lines.flatten())
    rectangle = PDRectangle(around.left - 1, around.top - 1, around.width + 2, around.height + 2)
    drawing.bBox = rectangle
    appearance = PDAppearanceDictionary().apply { setNormalAppearance(drawing) }
}

/** What the annotation looks like: the way it was saved, or the usual way for its kind. */
internal fun PDAnnotation.look(pdf: PDDocument): PDAppearanceStream? {
    if (normalAppearanceStream == null) if (subtype == PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY) drawWave(pdf) else constructAppearances(pdf)
    if (normalAppearanceStream == null && this is PDAnnotationText) {
        // An icon that only the other app has.
        name = PDAnnotationText.NAME_NOTE
        constructAppearances(pdf)
    }
    return normalAppearanceStream
}

/** The appearance has its own origin, size and rotation. Its outer box is stretched onto the annotation’s rectangle. */
private fun PDAnnotation.placement(appearance: PDAppearanceStream): Matrix? {
    val target = rectangle ?: return null
    val box = appearance.bBox ?: return null
    val shape = PageRegion.around(listOf(box.lowerLeftX to box.lowerLeftY, box.upperRightX to box.lowerLeftY, box.lowerLeftX to box.upperRightY,
        box.upperRightX to box.upperRightY).map { (x, y) -> appearance.matrix.transformPoint(x, y).let { PagePoint(it.x, it.y) } })
    if (shape.width <= 0f || shape.height <= 0f) return null
    val scaleX = target.width / shape.width
    val scaleY = target.height / shape.height
    return Matrix(scaleX, 0f, 0f, scaleY, target.lowerLeftX - shape.left * scaleX, target.lowerLeftY - shape.top * scaleY)
}

/** Draws the page’s annotations into the page itself. False when there are none. */
internal fun flattenAnnotations(pdf: PDDocument, page: PDPage, printing: Boolean, only: (PDAnnotation) -> Boolean = { true }): Boolean {
    val visible = page.annotations.filter { it.isDrawn(printing) && only(it) }
    if (visible.isEmpty()) return false
    PDPageContentStream(pdf, page, PDPageContentStream.AppendMode.APPEND, true, true).use { content ->
        visible.forEach { annotation ->
            // One annotation with broken data must not cost the rest of the document.
            val appearance = runCatching { annotation.look(pdf) }.getOrNull() ?: return@forEach
            val placement = runCatching { annotation.placement(appearance) }.getOrNull() ?: return@forEach
            content.saveGraphicsState()
            content.transform(placement)
            content.drawForm(PDFormXObject(appearance.cosObject))
            content.restoreGraphicsState()
        }
    }
    val rendered = visible.map { it.cosObject }.toSet()
    page.annotations = page.annotations.filterNot { it.cosObject in rendered }
    return true
}
