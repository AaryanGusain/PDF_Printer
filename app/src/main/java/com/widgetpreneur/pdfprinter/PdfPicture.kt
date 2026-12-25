package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A picture inside a PDF, read in its real colours. PDFBox for Android takes every kind of colour that it doesn’t know for RGB,
 * for example a palette, and it reads only 1 or 8 bits for each colour.
 */
internal class PdfPicture private constructor(
    private val stream: COSStream, val width: Int, val height: Int, private val bits: Int, private val colors: PictureColors, decode: List<Float>?,
) {
    /** The kind of colours that [read] returns, in the words of the PDF. */
    val space: COSBase get() = colors.space

    /** The colour for each number in the data: one table for grey pictures and palettes, or one each for red, green and blue. */
    private val tables = List(colors.channels) { channel ->
        val last = (1 shl min(bits, 8)) - 1
        val from = decode?.get(channel * 2) ?: 0f
        val to = decode?.get(channel * 2 + 1) ?: if (colors.palette) last.toFloat() else 1f
        IntArray(last + 1) { colors.color(from + it * (to - from) / last) }
    }

    private fun color(red: Int, green: Int, blue: Int) =
        if (colors.channels == 1) tables[0][red] else (tables[0][red] shl 16) or (tables[1][green] shl 8) or tables[2][blue]

    /** The picture with [across] by [down] dots, which are no more than it has. Null when its data can’t be read. */
    fun read(across: Int = width, down: Int = height): Bitmap? {
        val step = min(width / across, height / down).coerceAtLeast(1)
        val read = (if (stream.isJpeg) readJpeg(Integer.highestOneBit(step)) else readNumbers(step)) ?: return null
        if (read.width == across && read.height == down) return read
        return Bitmap.createScaledBitmap(read, across, down, true).also { read.recycle() }
    }

    private fun readJpeg(step: Int): Bitmap? {
        val jpeg = Jpeg(stream.createInputStream().use { it.readBytes() })
        if (jpeg.channels != colors.channels || jpeg.channels == 3 && !jpeg.saysHowColorsAreMixed && stream.storesPlainColors) return null
        val plain = colors.channels == 3 && tables.all { table -> table.withIndex().all { (number, color) -> number == color } }
        val bitmap = jpeg.withoutProfile().let {
            BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = step; inMutable = !plain })
        } ?: return null
        if (plain) return bitmap
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (x in row.indices) row[x] = row[x].let { OPAQUE or color(it shr 16 and 255, it shr 8 and 255, it and 255) }
            bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return bitmap
    }

    /** Each dot of the result is the average of [step] by [step] dots. */
    private fun readNumbers(step: Int): Bitmap? {
        val channels = colors.channels
        val columns = (width + step - 1) / step
        val rows = (height + step - 1) / step
        val line = ByteArray(((width.toLong() * channels * bits + 7) / 8).toInt())
        val sums = IntArray(columns * 3)
        val result = IntArray(columns)
        val bitmap = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888)
        stream.createInputStream().buffered().use { input ->
            for (row in 0 until rows) {
                sums.fill(0)
                val lines = min(step, height - row * step)
                repeat(lines) {
                    if (!input.fills(line)) { bitmap.recycle(); return null }
                    for (x in 0 until width) {
                        val color = if (channels == 1) color(line.number(x), 0, 0) else color(line.number(x * 3), line.number(x * 3 + 1), line.number(x * 3 + 2))
                        val at = x / step * 3
                        sums[at] += color shr 16 and 255; sums[at + 1] += color shr 8 and 255; sums[at + 2] += color and 255
                    }
                }
                for (column in 0 until columns) {
                    val dots = lines * min(step, width - column * step)
                    fun part(channel: Int) = (sums[column * 3 + channel] + dots / 2) / dots
                    result[column] = OPAQUE or (part(0) shl 16) or (part(1) shl 8) or part(2)
                }
                bitmap.setPixels(result, 0, columns, 0, row, columns, 1)
            }
        }
        return bitmap
    }

    private fun ByteArray.number(index: Int): Int = when (bits) {
        8 -> this[index].toInt() and 255
        16 -> this[index * 2].toInt() and 255
        else -> (index * bits).let { at -> this[at shr 3].toInt() shr (8 - bits - (at and 7)) and ((1 shl bits) - 1) }
    }

    private fun InputStream.fills(line: ByteArray): Boolean {
        var filled = 0
        while (filled < line.size) filled += read(line, filled, line.size - filled).also { if (it < 0) return false }
        return true
    }

    companion object {
        private const val OPAQUE = 255 shl 24

        /** Null for pictures in kinds of colours that need the whole page to be drawn, such as the inks of a print shop. */
        fun of(stream: COSStream): PdfPicture? {
            val width = stream.getInt(COSName.WIDTH)
            val height = stream.getInt(COSName.HEIGHT)
            if (width < 1 || height < 1 || stream.getBoolean(COSName.IMAGE_MASK, false) || stream.getDictionaryObject(COSName.MASK) is COSArray) return null
            val filters = stream.filterNames
            if (COSName.JPX_DECODE in filters || COSName.JBIG2_DECODE in filters) return null
            val bits = when {
                stream.isJpeg -> 8
                COSName.CCITTFAX_DECODE in filters -> 1
                else -> stream.getInt(COSName.BITS_PER_COMPONENT, 8)
            }
            val colors = PictureColors.of(stream.getDictionaryObject(COSName.COLORSPACE)) ?: return null
            // Dots of a JPEG are mixed while it is read, and the numbers of a palette can’t be mixed.
            if (bits !in setOf(1, 2, 4, 8, 16) || colors.palette && (bits > 8 || stream.isJpeg)) return null
            val decode = (stream.getDictionaryObject(COSName.DECODE) as? COSArray)?.toList()?.map { (it as? COSNumber)?.floatValue() ?: return null }
            if (decode != null && decode.size < colors.channels * 2) return null
            return PdfPicture(stream, width, height, bits, colors, decode)
        }
    }
}

internal val COSStream.filterNames: List<COSBase> get() = when (val filters = filters) {
    is COSArray -> List(filters.size()) { filters.getObject(it) }
    null -> emptyList()
    else -> listOf(filters)
}

/** Android expects the usual way, brightness and two colour differences, when the JPEG file doesn’t say it. */
private val COSStream.storesPlainColors: Boolean get() = when (val settings = getDictionaryObject(COSName.DECODE_PARMS)) {
    is COSArray -> List(settings.size()) { settings.getObject(it) }
    else -> listOf(settings)
}.any { it is COSDictionary && it.getInt("ColorTransform", 1) == 0 }

internal val COSStream.isJpeg get() = filterNames.lastOrNull() == COSName.DCT_DECODE

/**
 * What the numbers of a picture mean. [color] makes a whole colour from the number of a grey picture or a [palette], and one part
 * of a colour from each number of a picture with three. The colours are those of [space].
 */
private class PictureColors(val channels: Int, val space: COSBase, val palette: Boolean = false, val color: (Float) -> Int) {
    companion object {
        private fun part(value: Float) = (value * 255).roundToInt().coerceIn(0, 255)
        private fun gray(part: Int) = part * 0x10101

        fun of(space: COSBase?): PictureColors? {
            val array = space as? COSArray
            return when (if (array != null && array.size() > 0) array.getObject(0) else space) {
                COSName.DEVICERGB -> PictureColors(3, COSName.DEVICERGB, color = ::part)
                COSName.DEVICEGRAY -> PictureColors(1, COSName.DEVICERGB) { gray(part(it)) }
                COSName.CALRGB -> PictureColors(3, array ?: return null, color = ::part)
                COSName.ICCBASED -> profile(array ?: return null)
                COSName.INDEXED -> palette(array ?: return null)
                else -> null
            }
        }

        private fun profile(array: COSArray): PictureColors? {
            val stream = array.getObject(1) as? COSStream ?: return null
            val profile = ColorProfile(stream.createInputStream().use { it.readBytes() })
            return when {
                profile.colors == "RGB " && stream.getInt(COSName.N) == 3 -> PictureColors(3, array, color = ::part)
                profile.colors == "GRAY" && stream.getInt(COSName.N) == 1 -> profile.grayTone()?.let { tone -> PictureColors(1, COSName.DEVICERGB) { gray(part(tone(it))) } }
                else -> null
            }
        }

        private fun palette(array: COSArray): PictureColors? {
            if (array.size() < 4) return null
            val base = of(array.getObject(1))?.takeUnless { it.palette } ?: return null
            val last = (array.getObject(2) as? COSNumber)?.intValue() ?: return null
            val table = when (val table = array.getObject(3)) {
                is COSString -> table.bytes
                is COSStream -> table.createInputStream().use { it.readBytes() }
                else -> return null
            }
            fun number(at: Int) = base.color((table.getOrElse(at) { 0 }.toInt() and 255) / 255f)
            val colors = IntArray(last.coerceIn(0, 255) + 1) { if (base.channels == 1) number(it) else (number(it * 3) shl 16) or (number(it * 3 + 1) shl 8) or number(it * 3 + 2) }
            return PictureColors(1, base.space, palette = true) { colors[it.roundToInt().coerceIn(colors.indices)] }
        }
    }
}

/** An ICC colour profile, as far as grey pictures need it. */
private class ColorProfile(private val bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes)
    val colors get() = name(16)

    private fun name(at: Int) = if (at + 4 <= bytes.size) String(bytes, at, 4, Charsets.ISO_8859_1) else ""

    /** From the numbers of the picture to the numbers that screens use for the same grey. Null when the profile doesn’t say. */
    fun grayTone(): ((Float) -> Float)? {
        val light = try { curve() } catch (_: IndexOutOfBoundsException) { null } ?: return null
        return { value ->
            val y = light(value.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            if (y <= .0031308f) y * 12.92f else 1.055f * y.pow(1 / 2.4f) - .055f
        }
    }

    private fun curve(): ((Float) -> Float)? {
        val entry = (0 until data.getInt(128)).map { 132 + it * 12 }.firstOrNull { name(it) == "kTRC" } ?: return null
        val at = data.getInt(entry + 4)
        return when (name(at)) {
            "curv" -> when (val count = data.getInt(at + 8)) {
                0 -> { value -> value }
                1 -> { value -> value.pow((data.getShort(at + 12).toInt() and 0xFFFF) / 256f) }
                else -> {
                    val steps = FloatArray(count) { (data.getShort(at + 12 + it * 2).toInt() and 0xFFFF) / 65535f }
                    ({ value ->
                        val place = value * (count - 1)
                        val low = place.toInt().coerceAtMost(count - 2)
                        steps[low] + (steps[low + 1] - steps[low]) * (place - low)
                    })
                }
            }
            "para" -> {
                val kind = data.getShort(at + 8).toInt()
                val p = List(listOf(1, 3, 4, 5, 7).getOrElse(kind) { return null }) { data.getInt(at + 12 + it * 4) / 65536f }
                fun power(value: Float) = (p[1] * value + p[2]).coerceAtLeast(0f).pow(p[0])
                when (kind) {
                    0 -> { value -> value.pow(p[0]) }
                    1 -> { value -> if (value >= -p[2] / p[1]) power(value) else 0f }
                    2 -> { value -> if (value >= -p[2] / p[1]) power(value) + p[3] else p[3] }
                    3 -> { value -> if (value >= p[4]) power(value) else p[3] * value }
                    else -> { value -> if (value >= p[4]) power(value) + p[5] else p[3] * value + p[6] }
                }
            }
            else -> null
        }
    }
}

/** The parts of a JPEG file before its picture. */
private class Jpeg(private val bytes: ByteArray) {
    private class Part(val kind: Int, val start: Int, val end: Int)

    private val parts = buildList {
        var at = 2
        while (at + 4 <= bytes.size && bytes[at] == 255.toByte()) {
            val kind = bytes[at + 1].toInt() and 255
            if (kind == 255) { at++; continue }
            val end = at + 2 + ((bytes[at + 2].toInt() and 255) shl 8) + (bytes[at + 3].toInt() and 255)
            if (kind == PICTURE || end > bytes.size) break
            add(Part(kind, at, end))
            at = end
        }
    }

    val channels: Int get() = parts.firstOrNull { it.kind in 0xC0..0xCF && it.kind !in listOf(0xC4, 0xC8, 0xCC) }?.let { bytes.getOrNull(it.start + 9)?.toInt() } ?: 0

    val saysHowColorsAreMixed get() = parts.any { it.kind == ADOBE }

    /** A PDF says itself what the colours of its pictures are. With the profile in the file, Android would change them once more. */
    fun withoutProfile(): ByteArray {
        val profiles = parts.filter { it.kind == PROFILE }
        if (profiles.isEmpty()) return bytes
        val result = ByteArrayOutputStream(bytes.size)
        var at = 0
        for (profile in profiles) { result.write(bytes, at, profile.start - at); at = profile.end }
        result.write(bytes, at, bytes.size - at)
        return result.toByteArray()
    }

    private companion object { const val PICTURE = 0xDA; const val PROFILE = 0xE2; const val ADOBE = 0xEE }
}
