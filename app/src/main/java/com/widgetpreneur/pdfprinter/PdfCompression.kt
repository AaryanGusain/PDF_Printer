package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.OperatorProcessor
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/** How small the pictures become: the dots on each inch of the page and the quality of the JPEG files. */
enum class PdfCompression(val label: String, val description: String, val dots: Int, val quality: Int) {
    SMALLER("Smaller", "Pictures stay sharp on paper.", 200, 80),
    SMALLEST("Smallest", "For email and for reading on a screen. Pictures lose fine details.", 150, 60),
}

/** Why there is no smaller copy. */
enum class CompressionLimit(val reason: String) {
    NO_PICTURES("This PDF has no pictures. Compress PDF only makes pictures smaller."),
    KEPT_COLORS("The pictures in this PDF are in black and white or in printing colours. Compress PDF leaves them as they are."),
    ALREADY_SMALL("The pictures in this PDF are already small. A new copy would not be smaller."),
}

data class PdfSizeReduction(val before: Long, val after: Long) {
    /** Hardly worth a second file. */
    val little get() = after > before * .9
    val percent get() = ((before - after) * 100 / before).toInt()
}

/** Null when there is nothing to gain. Then [limited] gets the reason, and there is no [output]. */
internal suspend fun PdfEngine.compressPdf(file: File, output: File, level: PdfCompression = PdfCompression.SMALLER,
                                           limited: (CompressionLimit) -> Unit = {}): PdfSizeReduction? {
    val before = file.length()
    var accepted = false
    try {
        val limit = load(file).use { document ->
            if (!PdfUse.COMPRESS.allowedBy(document.rights)) throw FileProblem("This PDF doesn’t allow compression.")
            val pictures = PictureShrinker(document, level)
            val limit = pictures.shrink()
            coroutineContext.ensureActive()
            if (limit == null) saveCopy(document, file, output)
            limit
        }
        accepted = limit == null && output.length() < before
        if (!accepted) {
            limited(limit ?: CompressionLimit.ALREADY_SMALL)
            return null
        }
        return PdfSizeReduction(before, output.length())
    } finally {
        if (!accepted) output.delete()
    }
}

/** Replaces the data of each picture and leaves everything that belongs to it in the PDF, such as its place and its see-through parts. */
private class PictureShrinker(private val document: PDDocument, private val level: PdfCompression) {
    private val shapes = identitySet()

    /** Null when at least one picture became smaller. */
    suspend fun shrink(): CompressionLimit? {
        val images = document.document.objects.mapNotNull { it.`object` as? COSStream }.filter { it.getDictionaryObject(COSName.SUBTYPE) == COSName.IMAGE }
        for (image in images) for (key in listOf(COSName.SMASK, COSName.MASK)) (image.getDictionaryObject(key) as? COSStream)?.let(shapes::add)
        val pictures = images.filter { it !in shapes }
        if (pictures.isEmpty()) return CompressionLimit.NO_PICTURES
        val large = pictures.filter { it.length >= WORTHWHILE }
        val readable = large.mapNotNull { stream ->
            coroutineContext.ensureActive()
            // One bit for each dot is the smallest way to keep drawings and scanned letters sharp.
            PdfPicture.of(stream)?.takeIf { it.bits > 1 }?.let { stream to it }
        }
        if (readable.isEmpty()) return if (large.isEmpty()) CompressionLimit.ALREADY_SMALL else CompressionLimit.KEPT_COLORS
        val sizes = PictureSizes.of(document)
        var changed = false
        for ((stream, picture) in readable) {
            coroutineContext.ensureActive()
            if (shrink(stream, picture, sizes[stream])) changed = true
        }
        return if (changed) null else CompressionLimit.ALREADY_SMALL
    }

    private fun shrink(stream: COSStream, picture: PdfPicture, shown: PictureSize?): Boolean {
        val (across, down) = target(picture, shown)
        val shape = stream.getDictionaryObject(COSName.SMASK) as? COSStream
        val smallerShape = shape?.takeIf(shapes::remove)?.let { smallerShape(it, shown) }
        if (shape != null && shape.containsKey(COSName.MATTE)) {
            // The colours of such a picture are already mixed with its opacity, dot by dot.
            val size = smallerShape?.let { it.across to it.down } ?: (shape.getInt(COSName.WIDTH) to shape.getInt(COSName.HEIGHT))
            if (size != across to down) return false
        }
        val bitmap = picture.read(across, down) ?: return false
        val jpeg = ByteArrayOutputStream()
        try { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, level.quality, jpeg)) return false } finally { bitmap.recycle() }
        val before = stream.length + if (smallerShape == null) 0 else shape.length
        val after = jpeg.size() + (smallerShape?.bytes?.size ?: 0)
        if (after > before * WORTH_IT) return false
        stream.replace(jpeg.toByteArray(), COSName.DCT_DECODE, across, down)
        stream.setItem(COSName.COLORSPACE, picture.space)
        if (smallerShape != null) shape.replace(smallerShape.bytes, COSName.FLATE_DECODE, smallerShape.across, smallerShape.down)
        return true
    }

    private class Shape(val bytes: ByteArray, val across: Int, val down: Int)

    /** How opaque a picture is, without the traces that a JPEG leaves at edges. */
    private fun smallerShape(shape: COSStream, shown: PictureSize?): Shape? {
        val picture = PdfPicture.of(shape) ?: return null
        val (across, down) = target(picture, shown)
        if (across == picture.width && down == picture.height) return null
        val bitmap = picture.read(across, down) ?: return null
        val bytes = ByteArrayOutputStream()
        val row = IntArray(across)
        DeflaterOutputStream(bytes, Deflater(Deflater.BEST_COMPRESSION)).use { out ->
            for (y in 0 until down) {
                bitmap.getPixels(row, 0, across, 0, y, across, 1)
                out.write(ByteArray(across) { row[it].toByte() })
            }
        }
        bitmap.recycle()
        return Shape(bytes.toByteArray(), across, down)
    }

    private fun target(picture: PdfPicture, shown: PictureSize?): Pair<Int, Int> {
        val scale = if (shown == null) PAGE * level.dots / max(picture.width, picture.height)
            else max(shown.across.coerceAtMost(SHEET) * level.dots / picture.width, shown.down.coerceAtMost(SHEET) * level.dots / picture.height)
        // Making a picture a little smaller blurs it and saves nothing.
        return if (scale > .9f) picture.width to picture.height
            else ceil(picture.width * scale).toInt().coerceAtLeast(1) to ceil(picture.height * scale).toInt().coerceAtLeast(1)
    }

    private fun COSStream.replace(bytes: ByteArray, filter: COSName, across: Int, down: Int) {
        createRawOutputStream().use { it.write(bytes) }
        setItem(COSName.FILTER, filter)
        listOf(COSName.DECODE_PARMS, COSName.DECODE).forEach(::removeItem)
        setInt(COSName.WIDTH, across); setInt(COSName.HEIGHT, down); setInt(COSName.BITS_PER_COMPONENT, 8)
    }

    private companion object {
        const val WORTHWHILE = 8_192L
        const val WORTH_IT = .9
        /** In inches: the long side of a page, and of the largest sheet that people hold in their hands. */
        const val PAGE = 11f
        const val SHEET = 24f
    }
}

private fun identitySet() = Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())

/** In inches. */
private class PictureSize(val across: Float, val down: Float)

/** Finds out how large the pages show each picture. */
private class PictureSizes : PDFStreamEngine() {
    private val sizes = IdentityHashMap<COSStream, PictureSize>()
    private var unit = 1f

    init {
        listOf(Concatenate(), Save(), Restore(), object : OperatorProcessor() {
            override fun getName() = "Do"
            override fun process(operator: Operator, operands: List<COSBase>) {
                when (val shown = resources.getXObject(operands.firstOrNull() as? COSName ?: return)) {
                    is PDImageXObject -> note(shown.cosObject)
                    is PDTransparencyGroup -> showTransparencyGroup(shown)
                    is PDFormXObject -> showForm(shown)
                }
            }
        }).forEach(::addOperator)
    }

    private fun note(stream: COSStream) {
        val matrix = graphicsState.currentTransformationMatrix
        val across = hypot(matrix.scaleX, matrix.shearY) * unit / 72f
        val down = hypot(matrix.shearX, matrix.scaleY) * unit / 72f
        sizes[stream] = sizes[stream].let { PictureSize(max(across, it?.across ?: 0f), max(down, it?.down ?: 0f)) }
    }

    private fun read(page: PDPage) {
        unit = page.userUnit
        processPage(page)
        page.annotations.forEach(::showAnnotation)
    }

    companion object {
        /** Without the sizes of pictures that no page shows directly, for example those in a pattern. */
        suspend fun of(document: PDDocument): Map<COSStream, PictureSize> {
            val reader = PictureSizes()
            try {
                for (page in document.pages) {
                    coroutineContext.ensureActive()
                    reader.read(page)
                }
            } catch (_: IOException) {
                // A damaged page may show any picture in any size.
                return emptyMap()
            }
            return reader.sizes
        }
    }
}
