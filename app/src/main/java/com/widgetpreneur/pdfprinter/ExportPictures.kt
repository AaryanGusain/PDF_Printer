package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDICCBased
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The picture files inside a Word or PowerPoint document. A logo that is on every page is stored once. */
internal class ExportMedia(private val zip: ZipOutputStream, private val folder: String) {
    private val names = mutableMapOf<Any, String>()

    fun name(key: Any, ending: String, write: (OutputStream) -> Unit): String = names.getOrPut(key) {
        "image${names.size + 1}.$ending".also {
            zip.putNextEntry(ZipEntry("$folder/$it"))
            write(zip)
            zip.closeEntry()
        }
    }

    fun known(key: Any) = names[key]
}

/**
 * Reads the pictures of a page and the lines drawn on it. Places are in points on the page as people read it:
 * [degrees] is how far the text of the page is turned.
 */
internal class PageDrawings(
    page: PDPage, private val degrees: Int, private val media: ExportMedia, private val wanted: (PageRegion) -> Boolean,
    private val rendered: () -> Bitmap,
) : PDFGraphicsStreamEngine(page) {
    val pictures = mutableListOf<ExportPicture>()
    val rules = mutableListOf<PageRegion>()

    private val layout = PdfPageLayout(page)
    private val across = degrees % 180 != 0
    private val width = if (across) layout.height else layout.width
    private val height = if (across) layout.width else layout.height
    private val path = Path()
    private val sides = mutableListOf<PageRegion>()
    private var current = PointF()
    private var start = PointF()
    private var clip: Path.FillType? = null

    fun read() {
        processPage(page)
        page.annotations.filter { !it.isHidden && !it.isNoView }.forEach { showAnnotation(it) }
    }

    private fun onPage(point: PointF): PagePoint = layout.toDisplay(point).turned((360 - degrees) % 360).let { PagePoint(it.x * width, it.y * height) }

    override fun drawImage(image: PDImage) {
        // One-colour stencils are drawings and letters, not pictures.
        if (image.isStencil || image.isEmpty) return
        val matrix = graphicsState.currentTransformationMatrix
        val corners = listOf(0f to 1f, 1f to 1f, 1f to 0f, 0f to 0f).map { (x, y) -> onPage(matrix.transformPoint(x, y)) }
        val place = PageRegion.around(corners)
        if (place.width < 6f || place.height < 6f) return
        val seen = visible(place) ?: return
        if (!wanted(seen)) return
        val upright = abs(corners[0].x - place.left) + abs(corners[0].y - place.top) + abs(corners[2].x - place.right) + abs(corners[2].y - place.bottom) < 1f &&
            abs(corners[1].y - corners[0].y) + abs(corners[3].x - corners[0].x) < 1f
        // Every picture is stored once for each way it is turned.
        val key = image.cosObject to if (upright) emptyList() else corners.map { ((it.x - place.left) / place.width * 50).roundToInt() to ((it.y - place.top) / place.height * 50).roundToInt() }
        val name = media.known(key) ?: store(image, key, place, corners, upright)
        val cut = PageRegion((seen.left - place.left) / place.width, (seen.top - place.top) / place.height,
            (place.right - seen.right) / place.width, (place.bottom - seen.bottom) / place.height)
        if (maxOf(cut.left, cut.top, maxOf(cut.right, cut.bottom)) < .01f) pictures.add(ExportPicture(place, name))
        else pictures.add(ExportPicture(seen, name, cut))
    }

    /** Pictures are often larger than the frame through which the page shows them. */
    private fun visible(place: PageRegion): PageRegion? {
        var seen = place
        for (frame in graphicsState.currentClippingPaths) {
            val box = RectF().also { frame.computeBounds(it, true) }
            val bounds = PageRegion.around(listOf(onPage(PointF(box.left, box.top)), onPage(PointF(box.right, box.bottom))))
            if (!seen.overlaps(bounds)) return null
            seen = PageRegion(maxOf(seen.left, bounds.left), maxOf(seen.top, bounds.top), minOf(seen.right, bounds.right), minOf(seen.bottom, bounds.bottom))
        }
        return seen.takeIf { it.width >= 6f && it.height >= 6f }
    }

    private fun store(image: PDImage, key: Any, place: PageRegion, corners: List<PagePoint>, upright: Boolean): String {
        val lossy = image.suffix == "jpg" || image.suffix == "jpx"
        if (upright && image is PDImageXObject && image.isPlainJpeg()) {
            return media.name(key, "jpeg") { out -> image.createInputStream(listOf(COSName.DCT_DECODE.name, COSName.DCT_DECODE_ABBREVIATION.name)).use { it.copyTo(out) } }
        }
        val across = hypot(corners[1].x - corners[0].x, corners[1].y - corners[0].y)
        val down = hypot(corners[3].x - corners[0].x, corners[3].y - corners[0].y)
        // Paper shows no more than 300 dots per inch.
        val step = minOf(image.width / (across / 72f * 300f), image.height / (down / 72f * 300f)).toInt().coerceAtLeast(1)
        val source = try {
            if (!image.hasPlainColors()) (image as? PDImageXObject)?.readColors(step) else if (step > 1) image.getImage(null, step) else image.image
        } catch (_: IOException) { null }
        // Some kinds of pictures can only be read by the Android PDF viewer.
            ?: return fromPage(key, place, corners)
        val masked = image is PDImageXObject && (image.softMask != null || image.mask != null || image.colorKeyMask != null)
        val result = if (upright) source else source.placed(corners, place, across)
        val slanted = !upright && corners.any { point -> abs(point.x - place.left) > 1f && abs(point.x - place.right) > 1f }
        try {
            return if (lossy && !masked && !slanted) media.name(key, "jpeg") { result.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            else media.name(key, "png") { result.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            // PDFBox keeps the picture it has read and may hand it out again.
            if (result !== source) result.recycle()
        }
    }

    /** PDFBox for Android takes every other kind of colour for RGB. */
    private fun PDImage.hasPlainColors(): Boolean {
        val picture = cosObject as? COSDictionary ?: return false
        val space = picture.getDictionaryObject(COSName.COLORSPACE, COSName.CS)
        val known = when (if (space is COSArray && space.size() > 0) space.getObject(0) else space) {
            COSName.DEVICERGB, COSName.RGB, COSName.DEVICEGRAY, COSName.G, COSName.DEVICECMYK, COSName.CMYK -> true
            COSName.ICCBASED -> ((space as COSArray).getObject(1) as? COSDictionary)?.getDictionaryObject(COSName.ALTERNATE).let { it == null || it is COSName }
            else -> false
        }
        return known && (bitsPerComponent == 1 || bitsPerComponent == 8 && (decode == null || decode.toFloatArray().withIndex().all { (i, end) -> end == (i % 2).toFloat() }))
    }

    /** A picture with a palette, for example. The part of the page behind a see-through picture stays visible. */
    private fun PDImageXObject.readColors(step: Int): Bitmap? {
        val across = (width / step).coerceAtLeast(1)
        val down = (height / step).coerceAtLeast(1)
        val shape = cosObject.getDictionaryObject(COSName.SMASK) as? COSStream
        if (mask != null || shape?.getDictionaryObject(COSName.MATTE) != null) return null
        val opacity = if (shape == null) null else PdfPicture.of(shape) ?: return null
        val picture = PdfPicture.of(cosObject)?.read(across, down) ?: return null
        if (opacity == null) return picture
        val seen = opacity.read(minOf(across, opacity.width), minOf(down, opacity.height)) ?: return null
        val all = Bitmap.createScaledBitmap(seen, across, down, true)
        val row = IntArray(across)
        val shades = IntArray(across)
        val result = Bitmap.createBitmap(across, down, Bitmap.Config.ARGB_8888)
        for (y in 0 until down) {
            picture.getPixels(row, 0, across, 0, y, across, 1)
            all.getPixels(shades, 0, across, 0, y, across, 1)
            for (x in 0 until across) row[x] = (shades[x] and 255 shl 24) or (row[x] and 0xFFFFFF)
            result.setPixels(row, 0, across, 0, y, across, 1)
        }
        listOf(picture, seen, all).distinct().forEach(Bitmap::recycle)
        return result
    }

    private fun PDImageXObject.isPlainJpeg(): Boolean {
        val space = colorSpace
        return suffix == "jpg" && softMask == null && mask == null && colorKeyMask == null && decode == null && hasPlainColors() &&
            (space is PDDeviceRGB || space is PDDeviceGray || space is PDICCBased && space.numberOfComponents != 4)
    }

    private fun Bitmap.placed(corners: List<PagePoint>, place: PageRegion, across: Float): Bitmap {
        val scale = minOf(this.width / across, 300f / 72f)
        val turned = Bitmap.createBitmap((place.width * scale).roundToInt().coerceAtLeast(1), (place.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val from = floatArrayOf(0f, 0f, this.width.toFloat(), 0f, this.width.toFloat(), this.height.toFloat(), 0f, this.height.toFloat())
        val to = corners.flatMap { listOf((it.x - place.left) * scale, (it.y - place.top) * scale) }.toFloatArray()
        Canvas(turned).drawBitmap(this, Matrix().apply { setPolyToPoly(from, 0, to, 0, 4) }, Paint(Paint.FILTER_BITMAP_FLAG))
        return turned
    }

    private fun fromPage(key: Any, place: PageRegion, corners: List<PagePoint>): String {
        val page = rendered()
        val shown = PageRegion(place.left / width, place.top / height, place.right / width, place.bottom / height).bounded().turned(degrees)
        val left = (shown.left * page.width).toInt().coerceIn(0, page.width - 1)
        val top = (shown.top * page.height).toInt().coerceIn(0, page.height - 1)
        val picture = Bitmap.createBitmap(page, left, top, (shown.width * page.width).roundToInt().coerceIn(1, page.width - left),
            (shown.height * page.height).roundToInt().coerceIn(1, page.height - top), Matrix().apply { postRotate(-degrees.toFloat()) }, true)
        // The same picture may be hidden in part on another page.
        return media.name(Triple(key, page, corners), "jpeg") { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            .also { if (picture !== page) picture.recycle(); page.recycle() }
    }

    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
        moveTo(p0.x, p0.y); lineTo(p1.x, p1.y); lineTo(p2.x, p2.y); lineTo(p3.x, p3.y); closePath()
    }

    override fun moveTo(x: Float, y: Float) { path.moveTo(x, y); start = PointF(x, y); current = start }
    override fun lineTo(x: Float, y: Float) {
        path.lineTo(x, y)
        val next = PointF(x, y)
        sides.add(PageRegion.around(listOf(onPage(current), onPage(next))))
        current = next
    }
    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { path.cubicTo(x1, y1, x2, y2, x3, y3); current = PointF(x3, y3) }
    override fun getCurrentPoint() = current
    override fun closePath() {
        if (current != start) sides.add(PageRegion.around(listOf(onPage(current), onPage(start))))
        path.close()
        current = start
    }

    override fun clip(windingRule: Path.FillType) { clip = windingRule }
    override fun endPath() {
        clip?.let { rule -> path.fillType = rule; graphicsState.intersectClippingPath(Path(path)) }
        clip = null
        path.reset()
        sides.clear()
    }

    override fun strokePath() { rules += sides.filter { it.width > 20f && it.height < 1f }; endPath() }
    override fun fillPath(windingRule: Path.FillType) {
        // Many programs draw a line as a very flat box.
        if (sides.isNotEmpty()) PageRegion.around(sides.flatMap { it.corners }).let { if (it.width > 20f && it.height < 2.5f) rules += it }
        endPath()
    }
    override fun fillAndStrokePath(windingRule: Path.FillType) = strokePath()
    override fun shadingFill(shadingName: COSName) = Unit
}
