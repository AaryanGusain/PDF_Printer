package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Random

/** Compress PDF with the kinds of pictures that everyday programs put into a PDF. */
@RunWith(AndroidJUnit4::class)
class CompressPdfTest : WorkspaceTest() {
    /** Something like a photo: soft colours, a few sharp edges and the noise of a camera. */
    private fun scene(width: Int, height: Int): IntArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(bitmap).run {
            paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), Color.rgb(70, 130, 210), Color.rgb(230, 190, 140), Shader.TileMode.CLAMP)
            drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            for (i in 0 until 9) {
                paint.color = Color.rgb(40 + i * 23, 160 - i * 12, 60 + i * 9)
                drawCircle(width * (.1f + i * .1f), height * (.55f + .05f * (i % 4)), height * .09f, paint)
            }
            paint.color = Color.rgb(200, 30, 30); drawRect(width * .05f, height * .75f, width * .45f, height * .95f, paint)
        }
        val random = Random(7)
        return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height); bitmap.recycle() }.also { pixels ->
            for (i in pixels.indices) {
                val noise = random.nextInt(13) - 6
                pixels[i] = Color.rgb((Color.red(pixels[i]) + noise).coerceIn(0, 255), (Color.green(pixels[i]) + noise).coerceIn(0, 255), (Color.blue(pixels[i]) + noise).coerceIn(0, 255))
            }
        }
    }

    private fun IntArray.rgb() = ByteArray(size * 3) { i -> (this[i / 3] shr (16 - i % 3 * 8)).toByte() }

    private fun PDDocument.picture(width: Int, height: Int, space: COSBase, bits: Int, samples: ByteArray, more: COSStream.() -> Unit = {}): PDImageXObject {
        val stream = document.createCOSStream()
        stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(samples) }
        stream.setItem(COSName.TYPE, COSName.XOBJECT); stream.setItem(COSName.SUBTYPE, COSName.IMAGE)
        stream.setInt(COSName.WIDTH, width); stream.setInt(COSName.HEIGHT, height); stream.setInt(COSName.BITS_PER_COMPONENT, bits)
        stream.setItem(COSName.COLORSPACE, space)
        stream.more()
        return PDImageXObject(PDStream(stream), null)
    }

    private fun pdf(name: String, width: Float = 540f, height: Float = 405f, draw: PDDocument.() -> PDImageXObject): File = work.resolve("$tag $name.pdf").also { file ->
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val picture = pdf.draw()
            PDPageContentStream(pdf, page).use {
                it.setNonStrokingColor(0f, .6f, .2f); it.addRect(0f, 0f, 612f, 792f); it.fill()
                it.drawImage(picture, 36f, 300f, width, height)
            }
            pdf.save(file)
        }
    }

    /** The colour profile that Android writes into photos with the colours of new phones. */
    private fun PDDocument.wideColors(): COSArray {
        val photo = ByteArrayOutputStream().also {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3)).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        val name = "ICC_PROFILE".toByteArray()
        val start = (0 until photo.size - name.size).first { i -> name.indices.all { photo[i + it] == name[it] } }
        val length = (photo[start - 2].toInt() and 255 shl 8) + (photo[start - 1].toInt() and 255)
        val profile = document.createCOSStream()
        profile.createOutputStream(COSName.FLATE_DECODE).use { it.write(photo, start + 14, length - 16) }
        profile.setInt(COSName.N, 3)
        return COSArray().apply { add(COSName.ICCBASED); add(profile) }
    }

    /** How alike two pages look, from 0 to 1 (SSIM of the brightness). */
    private fun alike(first: File, second: File): Double {
        val (a, b) = listOf(first, second).map { file ->
            val shown = engine.thumbnail(file, 0, 1100)
            IntArray(shown.width * shown.height).also { shown.getPixels(it, 0, shown.width, 0, 0, shown.width, shown.height) } to shown.width
        }
        assertEquals(a.first.size, b.first.size)
        fun gray(color: Int) = .299 * Color.red(color) + .587 * Color.green(color) + .114 * Color.blue(color)
        val width = a.second
        val height = a.first.size / width
        val scores = mutableListOf<Double>()
        for (top in 0..height - 8 step 8) for (left in 0..width - 8 step 8) {
            val places = (0 until 64).map { (top + it / 8) * width + left + it % 8 }
            val x = places.map { gray(a.first[it]) }; val y = places.map { gray(b.first[it]) }
            val mx = x.average(); val my = y.average()
            val vx = x.sumOf { (it - mx) * (it - mx) } / 63; val vy = y.sumOf { (it - my) * (it - my) } / 63
            val both = x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / 63
            scores += (2 * mx * my + 6.5) * (2 * both + 58.5) / ((mx * mx + my * my + 6.5) * (vx + vy + 58.5))
        }
        return scores.average()
    }

    private fun compress(source: File): File = runBlocking {
        val output = work.resolve(source.nameWithoutExtension + " Compressed.pdf")
        val sizes = engine.compressPdf(source, output)
        assertNotNull("${source.nameWithoutExtension.removePrefix("$tag ")}: no smaller copy of ${source.length()} bytes", sizes)
        output
    }

    private fun assertSmallerAndAlike(source: File, part: Double): File {
        val output = compress(source)
        val name = source.nameWithoutExtension.removePrefix("$tag ")
        assertTrue("$name: ${source.length()} → ${output.length()}", output.length() < source.length() * part)
        val likeness = alike(source, output)
        assertTrue("$name: likeness $likeness", likeness >= .95)
        assertSameColors(source, output)
        return output
    }

    private fun assertSameColors(first: File, second: File) {
        val (before, after) = listOf(first, second).map { engine.thumbnail(it, 0, 1100) }
        for ((x, y) in listOf(100 to 110, 300 to 140, 130 to 450, 500 to 460)) {
            fun average(page: Bitmap) = (0 until 100).map { page.getPixel(page.width * x / 612 + it % 10, page.height * y / 792 + it / 10) }
                .let { colors -> listOf(Color::red, Color::green, Color::blue).map { part -> colors.map { part(it) }.average() } }
            average(before).zip(average(after)).forEach { (a, b) -> assertEquals("Colour at $x, $y", a, b, 6.0) }
        }
    }

    private fun File.picture() = engine.load(this).use { pdf -> pdf.getPage(0).resources.let { it.getXObject(it.xObjectNames.single()) as PDImageXObject }.let { it.cosObject.toString() + it.cosObject.getDictionaryObject(COSName.COLORSPACE) } }

    @Test fun aCopyThatIsHardlySmallerIsOnlySavedAfterAYes() {
        val source = stored(pdf("Paper", 72f, 54f) {
            // Like a paper that is mostly fonts.
            documentCatalog.cosObject.setItem(COSName.getPDFName("Extra"), document.createCOSStream().apply { createOutputStream().use { it.write(ByteArray(3_000_000).also(Random(3)::nextBytes)) } })
            picture(300, 225, COSName.DEVICERGB, 8, scene(300, 225).rgb())
        }, 1)
        home {
            open<Route> { compress(source) }
            visible("Save smaller copy").performClick()
            visible("Little to gain").assertIsDisplayed()
            visible("smaller:", substring = true).assertIsDisplayed()
            assertEquals("No copy was made", 1, newFiles().size)
            visible("Cancel").performClick()
            visible("Save smaller copy").performClick()
            visible("Save it anyway").performClick()
            assertTrue(arrived<Route.Detail>().document.file.length() < source.file.length())
            assertEquals(2, newFiles().size)
        }
    }

    @Test fun aPhotoWithAColourProfileBecomesSmallerAndKeepsTheProfile() {
        val source = pdf("Mac photo") { picture(2400, 1800, wideColors(), 8, scene(2400, 1800).rgb()) }
        val output = assertSmallerAndAlike(source, .5)
        assertTrue(output.picture(), "ICCBased" in output.picture())
    }

    @Test fun aPhotoFromANewPhoneKeepsItsColours() {
        val source = pdf("Phone photo") {
            val photo = Bitmap.createBitmap(scene(2400, 1800), 2400, 1800, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
            photo.setColorSpace(ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
            val jpeg = ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
            JPEGFactory.createFromByteArray(this, jpeg).apply { cosObject.setItem(COSName.COLORSPACE, wideColors()) }
        }
        val output = assertSmallerAndAlike(source, .6)
        assertTrue(output.picture(), "ICCBased" in output.picture())
    }

    @Test fun aSeeThroughPictureStaysSeeThrough() {
        val source = pdf("Logo") {
            val mask = picture(2400, 1800, COSName.DEVICEGRAY, 8, ByteArray(2400 * 1800) { if (it % 2400 < 1200) 0 else 255.toByte() })
            picture(2400, 1800, COSName.DEVICERGB, 8, scene(2400, 1800).rgb()) { setItem(COSName.SMASK, mask.cosObject) }
        }
        val output = assertSmallerAndAlike(source, .5)
        val page = engine.thumbnail(output, 0, 1100)
        val paper = page.getPixel((page.width * 100 / 612f).toInt(), page.height * 300 / 792)
        assertTrue("The page shines through: " + Integer.toHexString(paper), Color.green(paper) in 140..165 && Color.red(paper) < 12)
        val picture = page.getPixel(page.width * 500 / 612, page.height * 110 / 792)
        assertTrue("The other half is there: " + Integer.toHexString(picture), Color.blue(picture) > 170)
    }

    @Test fun aPictureWithAPaletteBecomesSmallerInItsRealColours() {
        val source = pdf("Palette") {
            // 216 colours: 6 steps of red, green and blue.
            val table = ByteArray(216 * 3) { i -> (listOf(i / 3 / 36, i / 3 / 6 % 6, i / 3 % 6)[i % 3] * 51).toByte() }
            val space = COSArray().apply { add(COSName.INDEXED); add(COSName.DEVICERGB); add(COSInteger.get(215)); add(COSString(table)) }
            val pixels = scene(2400, 1800)
            fun step(value: Int) = (value + 25) / 51
            picture(2400, 1800, space, 8, ByteArray(pixels.size) { i -> pixels[i].let { step(Color.red(it)) * 36 + step(Color.green(it)) * 6 + step(Color.blue(it)) }.toByte() })
        }
        val output = compress(source)
        assertTrue("${source.length()} → ${output.length()}", output.length() < source.length() * .8)
        assertSameColors(source, output)
    }

    @Test fun anInvertedGreyScanStaysTheRightWayRound() {
        val source = pdf("Negative") {
            val pixels = scene(2400, 1800)
            picture(2400, 1800, COSName.DEVICEGRAY, 8, ByteArray(pixels.size) { (255 - Color.green(pixels[it])).toByte() }) {
                setItem(COSName.DECODE, COSArray().apply { add(COSFloat(1f)); add(COSFloat(0f)) })
            }
        }
        assertSmallerAndAlike(source, .6)
    }

    /** A profile for grey pictures that shows them lighter than a screen would without it (gamma 1.8, like older Macs). */
    private fun PDDocument.lightGray(): COSArray {
        fun text(value: String) = value.toByteArray(Charsets.US_ASCII)
        val tags = listOf(
            "wtpt" to ByteBuffer.allocate(20).put(text("XYZ ")).putInt(0).putInt(0xF6D6).putInt(0x10000).putInt(0xD32D),
            "kTRC" to ByteBuffer.allocate(16).put(text("curv")).putInt(0).putInt(1).putShort(0x1CD),
            "cprt" to ByteBuffer.allocate(16).put(text("text")).putInt(0).put(text("none")),
            "desc" to ByteBuffer.allocate(96).put(text("desc")).putInt(0).putInt(5).put(text("Grey")),
        )
        val profile = ByteBuffer.allocate(132 + tags.size * 12 + tags.sumOf { it.second.capacity() })
        profile.putInt(0, profile.capacity()).putInt(8, 0x02100000)
        for ((at, name) in listOf(12 to "mntr", 16 to "GRAY", 20 to "XYZ ", 36 to "acsp")) text(name).forEachIndexed { i, byte -> profile.put(at + i, byte) }
        profile.putInt(68, 0xF6D6).putInt(72, 0x10000).putInt(76, 0xD32D).putInt(128, tags.size)
        var place = 132 + tags.size * 12
        tags.forEachIndexed { i, (name, value) ->
            profile.position(132 + i * 12)
            profile.put(text(name)).putInt(place).putInt(value.capacity())
            profile.position(place)
            profile.put(value.array())
            place += value.capacity()
        }
        val stream = document.createCOSStream()
        stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(profile.array()) }
        stream.setInt(COSName.N, 1)
        return COSArray().apply { add(COSName.ICCBASED); add(stream) }
    }

    @Test fun aGreyScanWithAColourProfileKeepsItsBrightness() {
        val source = pdf("Grey scan") {
            val pixels = scene(2400, 1800)
            picture(2400, 1800, lightGray(), 8, ByteArray(pixels.size) { Color.green(pixels[it]).toByte() })
        }
        // Without the profile, this page looks much darker. That is what makes this a test.
        val plain = pdf("Grey plain") {
            val pixels = scene(2400, 1800)
            picture(2400, 1800, COSName.DEVICEGRAY, 8, ByteArray(pixels.size) { Color.green(pixels[it]).toByte() })
        }
        val (shown, darker) = listOf(source, plain).map { engine.thumbnail(it, 0, 1100).let { page -> Color.green(page.getPixel(page.width * 100 / 612, page.height * 150 / 792)) } }
        assertTrue("$shown is lighter than $darker", shown > darker + 10)
        assertSmallerAndAlike(source, .6)
    }

    @Test fun aSmallPictureOnThePageNeedsNoMoreDotsThanPaperShows() {
        val source = pdf("Thumbnail", 144f, 108f) { picture(1600, 1200, COSName.DEVICERGB, 8, scene(1600, 1200).rgb()) }
        val output = assertSmallerAndAlike(source, .05)
        assertTrue("Two inches still have 400 dots: " + output.picture(), Regex("COSName\\{Width\\}:COSInt\\{(\\d+)\\}").find(output.picture())!!.groupValues[1].toInt() in 400..800)
    }

    @Test fun smallestIsSmallerThanSmaller() {
        val source = stored(pdf("Holiday") { picture(2400, 1800, COSName.DEVICERGB, 8, scene(2400, 1800).rgb()) }, 1)
        fun saved(level: String): Long {
            open<Route> { compress(source) }
            visible(level).performClick()
            visible("Save smaller copy").performClick()
            val made = arrived<Route.Detail>().document
            visible("Saved to My Files as “${made.file.name}”").assertIsDisplayed()
            compose.onNodeWithText("The original is unchanged.").assertIsDisplayed()
            compose.onNodeWithText(" → ", substring = true).assertIsDisplayed()
            onUi { while (model.route != null) model.pop() }
            assertTrue("$level: likeness " + alike(source.file, made.file), alike(source.file, made.file) >= .9)
            return made.file.length()
        }
        home {
            val smaller = saved("Smaller")
            val smallest = saved("Smallest")
            assertTrue("$smallest is much less than $smaller", smallest < smaller * .7)
        }
    }

    @Test fun whenNothingHelpsTheAppSaysWhy() {
        val text = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        val ink = stored(pdf("Print colours") {
            val pixels = scene(1200, 900)
            picture(1200, 900, COSName.DEVICECMYK, 8, ByteArray(pixels.size * 4) { i -> (255 - Color.red(pixels[i / 4]) shr i % 4 / 3).toByte() })
        }, 1)
        val tiny = stored(pdf("Small photo", 72f, 54f) {
            JPEGFactory.createFromImage(this, Bitmap.createBitmap(scene(150, 112), 150, 112, Bitmap.Config.ARGB_8888), .5f)
        }, 1)
        home {
            for ((document, reason) in listOf(
                text to "This PDF has no pictures. Compress PDF only makes pictures smaller.",
                ink to "The pictures in this PDF are in black and white or in printing colours. Compress PDF leaves them as they are.",
                tiny to "The pictures in this PDF are already small. A new copy would not be smaller.",
            )) {
                open<Route> { compress(document) }
                visible("Smallest").performClick()
                visible("Save smaller copy").performClick()
                visible(reason).assertIsDisplayed()
                assertEquals("No copy was made", 3, newFiles().size)
                onUi { while (model.route != null) model.pop() }
            }
        }
    }

    @Test fun aFileFromAnotherAppIsCompressedAfterChoosingHow() {
        val source = pdf("Download") { picture(2400, 1800, wideColors(), 8, scene(2400, 1800).rgb()) }
        home {
            onUi { model.pendingMode = SourceMode.COMPRESS; model.consumeUris(listOf(FileProvider.getUriForFile(app, app.packageName + ".files", source))) }
            visible("Save smaller copy").performClick()
            assertTrue(arrived<Route.Detail>().document.file.length() < source.length() / 2)
        }
    }
}
