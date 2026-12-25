package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PrintFit(val label: String) { FIT("Fit"), FILL("Fill") }
enum class PrintRotation(val label: String) { AUTO("Auto"), PORTRAIT("Portrait"), LANDSCAPE("Landscape") }
enum class PhotoTone(val label: String) { ORIGINAL("Color"), GRAYSCALE("Grayscale"), DOCUMENT("High contrast") }

data class PhotoPrintSettings(val crop: PageRegion = PageRegion(0f, 0f, 1f, 1f), val angle: Float = 0f,
                              val tone: PhotoTone = PhotoTone.ORIGINAL, val brightness: Float = 0f)

data class PrintLayout(
    val paper: PdfPaper? = null,
    val orientation: PrintRotation = PrintRotation.AUTO,
    val fit: PrintFit = PrintFit.FIT,
    val perSheet: Int = 1,
    val margin: PdfMargin = PdfMargin.NORMAL,
    val photo: PhotoPrintSettings = PhotoPrintSettings(),
)

internal fun parsePrintRange(value: String, count: Int): List<Int> {
    if (value.isBlank()) return (0 until count).toList()
    val pages = sortedSetOf<Int>()
    for (part in value.split(',')) {
        val section = part.trim()
        val first = section.substringBefore('-').trim().toIntOrNull()
        val last = section.substringAfter('-', section).trim().toIntOrNull()
        if (first == null || last == null || first !in 1..count || last !in first..count) {
            throw FileProblem("Enter pages from 1 to " + count + ", such as 1,3-5.")
        }
        for (page in first..last) pages.add(page - 1)
    }
    return pages.toList()
}

internal suspend fun PdfEngine.composePrintPdf(
    sources: List<File>, output: File, options: PrintLayout, selected: List<Int>, preview: Boolean = false,
) {
    if (sources.isEmpty() || selected.isEmpty()) throw FileProblem("Select at least one page to print.")
    if (options.perSheet !in setOf(1, 2, 4)) throw FileProblem("Choose one, two, or four items per sheet.")
    val first = sources.first()
    val jobPages = if (preview) selected.take(options.perSheet) else selected
    when (fileKind(first)) {
        FileKind.PDF -> {
            val preserve = options.paper == null && options.perSheet == 1 && options.orientation == PrintRotation.AUTO &&
                options.margin == PdfMargin.NONE && options.fit == PrintFit.FIT
            if (preserve) output.outputStream().use { writePrintPages(first, jobPages, it) }
            else layoutPdfForPrint(first, output, options, jobPages)
        }
        FileKind.IMAGE -> layoutPhotosForPrint(sources, output, options, jobPages)
        else -> throw FileProblem("Convert this document to PDF before printing.")
    }
    check(output, FileKind.PDF)
}

private suspend fun PdfEngine.layoutPdfForPrint(source: File, output: File, options: PrintLayout,
                                                selected: List<Int>) = load(source).use { document ->
    requireFullPrintAccess(document)
    val sourcePages = document.pages.toList()
    val original = selected.map { index ->
        val page = sourcePages.getOrNull(index) ?: throw FileProblem("A selected page is unavailable.")
        page to PdfPageLayout(page)
    }
    // The fields that are meant for paper are drawn into their pages below.
    document.documentCatalog.acroForm = null
    sourcePages.forEach(document::removePage)
    for (batch in original.chunked(options.perSheet)) {
        coroutineContext.ensureActive()
        val reference = batch.first().second
        val sheet = sheetSize(options, reference.width, reference.height)
        val composed = PDPage(PDRectangle(sheet.width, sheet.height)).also(document::addPage)
        PDPageContentStream(document, composed).use { draw ->
            val slots = printSlots(sheet, options)
            for ((slot, pair) in slots.zip(batch)) {
                coroutineContext.ensureActive()
                val (page, layout) = pair
                flattenAnnotations(document, page, printing = true)
                val crop = page.cropBox
                val form = PDFormXObject(document).apply {
                    bBox = crop
                    resources = page.resources
                    page.contents.use { input -> cosObject.createOutputStream(COSName.FLATE_DECODE).use(input::copyTo) }
                }
                val target = place(slot, layout.width, layout.height, options.fit)
                draw.saveGraphicsState()
                draw.addRect(slot.left, sheet.height - slot.bottom, slot.width(), slot.height())
                draw.clip()
                draw.transform(Matrix(target.width() / layout.width, 0f, 0f, target.height() / layout.height,
                    target.left, sheet.height - target.bottom))
                val toUpright = when (layout.rotation) {
                    90 -> Matrix(0f, -1f, 1f, 0f, -crop.lowerLeftY, crop.upperRightX)
                    180 -> Matrix(-1f, 0f, 0f, -1f, crop.upperRightX, crop.upperRightY)
                    270 -> Matrix(0f, 1f, -1f, 0f, crop.upperRightY, -crop.lowerLeftX)
                    else -> Matrix(1f, 0f, 0f, 1f, -crop.lowerLeftX, -crop.lowerLeftY)
                }
                draw.transform(toUpright)
                draw.drawForm(form)
                draw.restoreGraphicsState()
            }
        }
    }
    coroutineContext.ensureActive()
    if (document.isEncrypted) document.isAllSecurityToBeRemoved = true
    document.save(output)
}

private suspend fun PdfEngine.layoutPhotosForPrint(sources: List<File>, output: File, options: PrintLayout,
                                                   selected: List<Int>) {
    // One photo is in memory at a time. Android’s own PDF writer keeps every picture, uncompressed, until the last page.
    PDDocument(memoryUsage()).use { pdf ->
        val settings = options.copy(paper = options.paper ?: PdfPaper.LETTER,
            orientation = if (options.orientation == PrintRotation.AUTO) photoOrientation(sources, selected.first(), options) else options.orientation)
        val sheet = sheetSize(settings, 0f, 0f)
        val slots = printSlots(sheet, options)
        val max = if (output.name.startsWith("preview-")) 1200 else 2200
        for (group in selected.chunked(options.perSheet)) {
            val page = PDPage(PDRectangle(sheet.width.roundToInt().toFloat(), sheet.height.roundToInt().toFloat())).also(pdf::addPage)
            PDPageContentStream(pdf, page).use { content ->
                for ((slot, photo) in slots.zip(group)) {
                    coroutineContext.ensureActive()
                    val bitmap = thumbnail(sources.getOrNull(photo) ?: throw FileProblem("A selected image is unavailable."),
                        maximum = max)
                    val shown = try { preparedPhoto(bitmap, options.photo) } catch (failure: Throwable) { bitmap.recycle(); throw failure }
                    try {
                        content.saveGraphicsState()
                        content.addRect(slot.left, page.mediaBox.height - slot.bottom, slot.width(), slot.height())
                        content.clip()
                        content.drawImage(jpegPhoto(pdf, shown, .92f), photoPlace(slot, shown, options).onPaper(page.mediaBox.height))
                        content.restoreGraphicsState()
                    } finally {
                        shown.recycle()
                        bitmap.recycle()
                    }
                }
            }
        }
        coroutineContext.ensureActive()
        pdf.save(output)
    }
}

/** Auto turns the paper the way that prints the first photo larger. Every sheet of a job has the same size. */
private fun PdfEngine.photoOrientation(sources: List<File>, first: Int, options: PrintLayout): PrintRotation {
    val bitmap = thumbnail(sources.getOrNull(first) ?: throw FileProblem("A selected image is unavailable."), maximum = 400)
    val (width, height) = try {
        turnedSize(options.photo.crop.width * bitmap.width, options.photo.crop.height * bitmap.height, options.photo.angle)
    } finally { bitmap.recycle() }
    fun printed(orientation: PrintRotation): Float {
        val slot = printSlots(sheetSize(options.copy(paper = options.paper ?: PdfPaper.LETTER, orientation = orientation), 0f, 0f), options).first()
        return minOf(slot.width() / width, slot.height() / height)
    }
    return if (printed(PrintRotation.LANDSCAPE) > printed(PrintRotation.PORTRAIT)) PrintRotation.LANDSCAPE else PrintRotation.PORTRAIT
}

/** The upright box around a picture turned by [degrees]. */
private fun turnedSize(width: Float, height: Float, degrees: Float): Pair<Float, Float> {
    val radians = Math.toRadians(degrees.toDouble())
    return (abs(cos(radians)) * width + abs(sin(radians)) * height).toFloat() to
        (abs(cos(radians)) * height + abs(sin(radians)) * width).toFloat()
}

/** The picture as it will be printed: cropped, turned, brightened and filtered. */
internal fun adjustedPhoto(bitmap: Bitmap, settings: PhotoPrintSettings): Bitmap {
    val (width, height) = turnedSize(settings.crop.width * bitmap.width, settings.crop.height * bitmap.height, settings.angle)
    return Bitmap.createBitmap(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
        it.eraseColor(Color.WHITE)
        val shown = preparedPhoto(bitmap, settings)
        val place = photoPlace(RectF(0f, 0f, it.width.toFloat(), it.height.toFloat()), shown, PrintLayout(photo = settings))
        Canvas(it).apply {
            translate(place.centerX, place.centerY)
            rotate(place.degrees)
            drawBitmap(shown, null, RectF(-place.width / 2, -place.height / 2, place.width / 2, place.height / 2),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        if (shown !== bitmap) shown.recycle()
    }
}

/** Where a picture goes on a sheet, measured from the top left, and how far it is turned clockwise. */
private data class PhotoPlace(val centerX: Float, val centerY: Float, val width: Float, val height: Float, val degrees: Float) {
    /** The same place for PDF, which measures from the bottom left and turns the other way. */
    fun onPaper(paperHeight: Float): Matrix {
        val radians = Math.toRadians(-degrees.toDouble())
        val (acrossX, acrossY) = (width * cos(radians)).toFloat() to (width * sin(radians)).toFloat()
        val (upX, upY) = (-height * sin(radians)).toFloat() to (height * cos(radians)).toFloat()
        return Matrix(acrossX, acrossY, upX, upY, centerX - (acrossX + upX) / 2, paperHeight - centerY - (acrossY + upY) / 2)
    }
}

private fun photoPlace(slot: RectF, photo: Bitmap, options: PrintLayout): PhotoPlace {
    val degrees = options.photo.angle.coerceIn(-360f, 360f)
    val (turnedWidth, turnedHeight) = turnedSize(photo.width.toFloat(), photo.height.toFloat(), degrees)
    val target = place(slot, turnedWidth, turnedHeight, options.fit)
    val scale = target.width() / turnedWidth
    return PhotoPlace(target.centerX(), target.centerY(), photo.width * scale, photo.height * scale, degrees)
}

/** Cropped, brightened and filtered, but not turned yet. This is [bitmap] itself when there is nothing to change. */
private fun preparedPhoto(bitmap: Bitmap, settings: PhotoPrintSettings): Bitmap {
    val crop = settings.crop.bounded()
    val x1 = (crop.left * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
    val y1 = (crop.top * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
    val x2 = (crop.right * bitmap.width).roundToInt().coerceIn(x1 + 1, bitmap.width)
    val y2 = (crop.bottom * bitmap.height).roundToInt().coerceIn(y1 + 1, bitmap.height)
    val source = Rect(x1, y1, x2, y2)
    val brightness = settings.brightness.coerceIn(-80f, 80f)
    if (settings.tone == PhotoTone.ORIGINAL && brightness == 0f) return Bitmap.createBitmap(bitmap, x1, y1, source.width(), source.height())
    val color = ColorMatrix().apply {
        if (settings.tone != PhotoTone.ORIGINAL) setSaturation(0f)
        val contrast = if (settings.tone == PhotoTone.DOCUMENT) 1.5f else 1f
        val shift = 128f * (1f - contrast) + brightness
        postConcat(ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, shift,
            0f, contrast, 0f, 0f, shift,
            0f, 0f, contrast, 0f, shift,
            0f, 0f, 0f, 1f, 0f,
        )))
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(color) }
    val changed = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
    Canvas(changed).drawBitmap(bitmap, source, Rect(0, 0, changed.width, changed.height), paint)
    return changed
}

private data class PrintSheet(val width: Float, val height: Float)

private fun sheetSize(options: PrintLayout, width: Float, height: Float): PrintSheet {
    val paper = options.paper
    val w = paper?.width ?: width
    val h = paper?.height ?: height
    val landscape = when (options.orientation) {
        PrintRotation.LANDSCAPE -> true
        PrintRotation.PORTRAIT -> false
        PrintRotation.AUTO -> width >= height
    }
    return PrintSheet(if (landscape) maxOf(w, h) else minOf(w, h), if (landscape) minOf(w, h) else maxOf(w, h))
}

private fun printSlots(sheet: PrintSheet, options: PrintLayout): List<RectF> {
    val columns = if (options.perSheet == 4 || options.perSheet == 2 && sheet.width >= sheet.height) 2 else 1
    val rows = ceil(options.perSheet.toFloat() / columns).toInt()
    val margin = options.margin.points.coerceAtMost(minOf(sheet.width, sheet.height) * .17f)
    val gap = if (options.perSheet > 1) minOf(8f, minOf(sheet.width, sheet.height) / 18f) else 0f
    val width = (sheet.width - 2f * margin - (columns - 1) * gap) / columns
    val height = (sheet.height - 2f * margin - (rows - 1) * gap) / rows
    return List(options.perSheet) { index ->
        val x = margin + index % columns * (width + gap)
        val y = margin + index / columns * (height + gap)
        RectF(x, y, x + width, y + height)
    }
}

private fun place(slot: RectF, width: Float, height: Float, fit: PrintFit): RectF {
    val x = slot.width() / width
    val y = slot.height() / height
    val scale = if (fit == PrintFit.FIT) minOf(x, y) else maxOf(x, y)
    val w = width * scale / 2
    val h = height * scale / 2
    return RectF(slot.centerX() - w, slot.centerY() - h, slot.centerX() + w, slot.centerY() + h)
}
