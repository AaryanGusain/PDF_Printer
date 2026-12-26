package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/** What is left of a PDF in the Word, PowerPoint and text files made from it. */
@RunWith(AndroidJUnit4::class)
class EditableCopyTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(app)
    private val scratch = Files.createTempDirectory(app.cacheDir.toPath(), "editable-test-").toFile()

    @After fun cleanup() { scratch.deleteRecursively() }

    private val left = listOf("The harbour was quiet that morning and", "only two boats had left before the fog", "came in from the open sea and covered", "the houses along the quay until late in", "the evening of that long day.")
    private val right = listOf("Nobody in the village remembered such a", "winter because the ice had reached the", "old lighthouse and the only road to the", "north was closed for several weeks on", "end during that whole season.")

    private fun PDPageContentStream.print(text: String, x: Float, y: Float, font: PDFont = PDType1Font.HELVETICA, size: Float = 11f) {
        beginText(); setFont(font, size); newLineAtOffset(x, y); showText(text); endText()
    }

    private fun pdf(name: String, draw: (PDDocument) -> Unit): File = scratch.resolve(name).also { file -> PDDocument().use { draw(it); it.save(file) } }

    private fun PDDocument.page(size: PDRectangle = PDRectangle.A4, draw: PDPageContentStream.() -> Unit): PDPage =
        PDPage(size).also { page -> addPage(page); PDPageContentStream(this, page).use(draw) }

    /** Red above blue, so that a picture that is upside down shows. */
    private fun flag(width: Int = 300, height: Int = 200) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) setPixel(x, y, if (y < height / 2) Color.RED else Color.BLUE)
    }

    private fun article(jpeg: Boolean = true) = pdf("Article.pdf") { pdf ->
        val picture = flag().let { if (jpeg) JPEGFactory.createFromImage(pdf, it, .95f) else LosslessFactory.createFromImage(pdf, it) }
        repeat(2) {
            pdf.page {
                setNonStrokingColor(31, 58, 95)
                print("A winter at the harbour", 60f, 760f, PDType1Font.TIMES_BOLD, 24f)
                setNonStrokingColor(0, 0, 0)
                left.forEachIndexed { i, line -> print(line, 60f, 700f - i * 14f) }
                right.forEachIndexed { i, line -> print(line, 320f, 700f - i * 14f) }
                drawImage(picture, 150f, 420f, 300f, 200f)
                listOf(listOf("Month", "Boats"), listOf("January", "12"), listOf("February", "9")).forEachIndexed { i, (month, boats) ->
                    print(month, 60f, 380f - i * 18f); print(boats, 250f, 380f - i * 18f)
                }
            }
        }
    }

    private fun export(source: File, format: ExportFormat): File = scratch.resolve("Copy.${format.extension}").also { runBlocking { engine.exportEditable(source, it, format) } }

    private fun File.xml(path: String): Element = ZipFile(this).use { zip ->
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(zip.getEntry(path))).documentElement
    }
    private fun File.parts(folder: String) = ZipFile(this).use { zip -> zip.entries().asSequence().map { it.name }.filter { it.startsWith(folder) }.toList() }
    private fun File.picture(path: String): Bitmap = ZipFile(this).use { zip -> BitmapFactory.decodeStream(zip.getInputStream(zip.getEntry(path))) }
    private fun Element.all(tag: String) = getElementsByTagName(tag).let { list -> (0 until list.length).map { list.item(it) as Element } }
    private fun Element.paragraphs() = all("w:p").map { p -> p.all("w:t").joinToString("") { it.textContent }.trim() }.filter { it.isNotEmpty() }

    private fun assertUpright(picture: Bitmap) {
        val top = picture.getPixel(picture.width / 2, picture.height / 4)
        val bottom = picture.getPixel(picture.width / 2, picture.height * 3 / 4)
        assertTrue("red above blue", Color.red(top) > 200 && Color.blue(top) < 60 && Color.blue(bottom) > 200 && Color.red(bottom) < 60)
    }

    @Test fun wordKeepsParagraphsHeadingsTablesAndPictures() {
        val word = export(article(), ExportFormat.WORD)
        val document = word.xml("word/document.xml")
        val once = listOf("A winter at the harbour", left.joinToString(" "), right.joinToString(" "), "Month", "Boats", "January", "12", "February", "9")
        assertEquals(once + once, document.paragraphs())
        val title = document.all("w:p").first { it.textContent == "A winter at the harbour" }
        assertEquals("Heading1", title.all("w:pStyle").single().getAttribute("w:val"))
        assertEquals("48", title.all("w:sz").single().getAttribute("w:val"))
        assertEquals("1F3A5F", title.all("w:color").single().getAttribute("w:val"))
        assertEquals("Times New Roman", title.all("w:rFonts").single().getAttribute("w:ascii"))
        assertEquals(1, title.all("w:b").size)
        assertEquals("a table with real rows on each page", listOf(3, 3), document.all("w:tbl").map { it.all("w:tr").size })
        assertEquals("the paper of the PDF", "11906", document.all("w:pgSz").single().getAttribute("w:w"))
        assertEquals("the picture is on both pages", 2, document.all("a:blip").size)
        assertEquals("and is stored once", 1, word.parts("word/media/").size)
        assertUpright(word.picture(word.parts("word/media/").single()))
    }

    @Test fun powerPointHasOneSlideForEachPageWithEverythingInItsPlace() {
        val slides = export(article(jpeg = false), ExportFormat.POWERPOINT)
        assertEquals(2, slides.parts("ppt/slides/slide").size)
        val size = slides.xml("ppt/presentation.xml").all("p:sldSz").single()
        assertEquals(595.28f, size.getAttribute("cx").toLong() / 12700f, .1f)
        assertEquals(841.89f, size.getAttribute("cy").toLong() / 12700f, .1f)
        val slide = slides.xml("ppt/slides/slide1.xml")
        fun Element.start() = all("a:off").first().let { it.getAttribute("x").toLong() / 12700f to it.getAttribute("y").toLong() / 12700f }
        val texts = slide.all("p:sp").associateBy { it.textContent.trim() }
        assertEquals(setOf("A winter at the harbour", left.joinToString(" "), right.joinToString(" ")), texts.keys)
        val second = texts.getValue(right.joinToString(" ")).start()
        assertEquals("the second column stays on the right", 320f, second.first, 2f)
        assertEquals(842f - 700f - 11f, second.second, 5f)
        val picture = slide.all("p:pic").single().start()
        assertEquals(150f, picture.first, 1f); assertEquals(842f - 620f, picture.second, 1f)
        assertEquals(listOf("Month", "Boats", "January", "12", "February", "9"), slide.all("a:tc").map { it.textContent })
        assertUpright(slides.picture(slides.parts("ppt/media/").single()))
    }

    @Test fun plainTextReadsOneColumnAfterTheOther() {
        val text = export(article(), ExportFormat.TEXT).readText()
        val lines = text.lines()
        assertEquals(left + right, lines.subList(1, 11))
    }

    @Test fun picturesKeepTheirFrameAndDirection() {
        val source = pdf("Pictures.pdf") { pdf ->
            val picture = LosslessFactory.createFromImage(pdf, flag())
            pdf.page {
                print("Only the red half is shown here", 60f, 780f)
                saveGraphicsState()
                addRect(100f, 600f, 300f, 100f); clip()
                drawImage(picture, 100f, 500f, 300f, 200f)
                restoreGraphicsState()
                // A quarter turn to the right: what was on the left is on top.
                drawImage(picture, Matrix(0f, -300f, 200f, 0f, 100f, 400f))
            }
            pdf.page { print("The picture stands on its side in the file and upright on the page", 60f, 780f); drawImage(picture, 100f, 100f, 300f, 200f) }
        }
        val slides = export(source, ExportFormat.POWERPOINT)
        val (cut, turned) = slides.xml("ppt/slides/slide1.xml").all("p:pic")
        val share = cut.all("a:srcRect").single()
        assertEquals(50_000f, share.getAttribute("b").toFloat(), 1_000f)
        assertEquals(0f, share.getAttribute("t").toFloat(), 1_000f)
        assertEquals(100f, cut.all("a:ext").first().getAttribute("cy").toLong() / 12700f, 1f)
        assertEquals("200 wide and 300 tall", 200f, turned.all("a:ext").first().getAttribute("cx").toLong() / 12700f, 1f)
        val pictures = slides.parts("ppt/media/").map { slides.picture(it) }
        assertEquals("the upright picture is stored once", 2, pictures.size)
        val side = pictures.single { it.height > it.width }
        assertTrue("red on the right", Color.red(side.getPixel(side.width * 3 / 4, side.height / 2)) > 200)
        assertTrue("blue on the left", Color.blue(side.getPixel(side.width / 4, side.height / 2)) > 200)
    }

    @Test fun picturesWithAPaletteOrASpotColourKeepTheirColours() {
        // Picture programs save drawings and screenshots with a palette. Here, 1 is red and 2 is blue.
        val palette = COSArray().apply {
            add(COSName.INDEXED); add(COSName.DEVICERGB); add(COSInteger.get(2))
            add(COSString(byteArrayOf(-1, -1, -1, -26, 20, 20, 20, 20, -26)))
        }
        // Print shops mix their own inks. This one is red, and blue where there is no ink.
        val ink = COSArray().apply {
            fun numbers(vararg values: Float) = COSArray().apply { values.forEach { add(COSFloat(it)) } }
            add(COSName.SEPARATION); add(COSName.getPDFName("House colour")); add(COSName.DEVICERGB)
            add(COSDictionary().apply {
                setInt(COSName.FUNCTION_TYPE, 2); setInt(COSName.N, 1); setItem(COSName.DOMAIN, numbers(0f, 1f))
                setItem(COSName.C0, numbers(.08f, .08f, .9f)); setItem(COSName.C1, numbers(.9f, .08f, .08f))
            })
        }
        for ((name, space, bits) in listOf(Triple("Palette 2", palette, 2), Triple("Palette 4", palette, 4), Triple("Palette 8", palette, 8), Triple("Ink", ink, 8))) {
            val source = pdf("$name.pdf") { pdf ->
                val line = 160 * bits / 8
                val (top, bottom) = if (space === ink) 255 to 0 else (0 until 8 / bits).fold(0 to 0) { (one, two), _ -> (one shl bits or 1) to (two shl bits or 2) }
                val stream = pdf.document.createCOSStream()
                stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(ByteArray(line * 120) { i -> (if (i / line < 60) top else bottom).toByte() }) }
                stream.setItem(COSName.SUBTYPE, COSName.IMAGE); stream.setItem(COSName.COLORSPACE, space)
                stream.setInt(COSName.WIDTH, 160); stream.setInt(COSName.HEIGHT, 120); stream.setInt(COSName.BITS_PER_COMPONENT, bits)
                pdf.page {
                    print("The picture below shows the colours of the house.", 72f, 700f)
                    drawImage(PDImageXObject(PDStream(stream), null), 100f, 300f, 320f, 240f)
                }
            }
            val word = export(source, ExportFormat.WORD)
            val picture = word.picture(word.parts("word/media/").single())
            fun shown(y: Int) = picture.getPixel(picture.width / 2, picture.height * y / 4).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
            for ((y, color) in listOf(1 to listOf(230, 20, 20), 3 to listOf(20, 20, 230))) {
                assertTrue("$name at $y/4: ${shown(y)}", shown(y).zip(color).all { (a, b) -> abs(a - b) < 12 })
            }
        }
    }

    @Test fun aPagePrintedSidewaysBecomesAPageToRead() {
        val source = pdf("Sideways.pdf") { pdf ->
            pdf.page {
                left.forEachIndexed { i, line -> beginText(); setFont(PDType1Font.HELVETICA, 11f); setTextMatrix(Matrix(0f, 1f, -1f, 0f, 100f + i * 14f, 60f)); showText(line); endText() }
                drawImage(LosslessFactory.createFromImage(pdf, flag()), Matrix(0f, 300f, -200f, 0f, 420f, 60f))
                print("Page 7", 280f, 30f)
            }
        }
        val slides = export(source, ExportFormat.POWERPOINT)
        val size = slides.xml("ppt/presentation.xml").all("p:sldSz").single()
        assertTrue("a wide slide", size.getAttribute("cx").toLong() > size.getAttribute("cy").toLong())
        val slide = slides.xml("ppt/slides/slide1.xml")
        val text = slide.all("p:sp").first { it.textContent == left.joinToString(" ") }
        assertEquals("", text.all("a:xfrm").single().getAttribute("rot"))
        assertEquals("the page number still stands across", "5400000", slide.all("p:sp").first { it.textContent == "Page 7" }.all("a:xfrm").single().getAttribute("rot"))
        assertUpright(slides.picture(slides.parts("ppt/media/").single()))
    }

    @Test fun whiteTextStaysReadable() {
        val source = pdf("White.pdf") { pdf ->
            val picture = LosslessFactory.createFromImage(pdf, flag())
            pdf.page {
                setNonStrokingColor(0, 0, 0); addRect(50f, 690f, 400f, 40f); fill()
                setNonStrokingColor(255, 255, 255); print("White on a black bar", 60f, 705f)
                drawImage(picture, 50f, 300f, 300f, 200f); print("White on a picture", 60f, 400f)
            }
        }
        fun colors(slide: Element) = slide.all("a:r").associate { it.textContent.trim() to it.all("a:srgbClr").first().getAttribute("val") }
        assertEquals(mapOf("White on a black bar" to "000000", "White on a picture" to "FFFFFF"), colors(export(source, ExportFormat.POWERPOINT).xml("ppt/slides/slide1.xml")))
        val word = export(source, ExportFormat.WORD).xml("word/document.xml")
        assertEquals(listOf("White on a black bar", "White on a picture"), word.paragraphs())
        assertTrue("no white text on white paper", word.all("w:color").isEmpty())
    }

    @Test fun theTextOfAScanReplacesItsPicture() {
        val picture = Bitmap.createBitmap(1240, 1754, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        android.graphics.Canvas(picture).run {
            val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 34f }
            left.forEachIndexed { i, line -> drawText(line, 150f, 300f + i * 46f, ink) }
        }
        val source = pdf("Scan.pdf") { pdf ->
            val scan = JPEGFactory.createFromImage(pdf, picture, .9f)
            pdf.page { drawImage(scan, 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height) }
        }
        val word = export(source, ExportFormat.WORD)
        assertEquals(listOf(left.joinToString(" ")), word.xml("word/document.xml").paragraphs())
        assertTrue(word.parts("word/media/").isEmpty())
        val sizes = word.xml("word/document.xml").all("w:sz").map { it.getAttribute("w:val").toInt() }.distinct()
        assertEquals("one size for all words", 1, sizes.size)
        assertTrue("about 16 points: $sizes", abs(sizes.single() / 2f - 16.3f) < 3f)
    }

    @Test fun aPhotoWithAFewWordsInItStaysAPhoto() {
        val photo = flag(1200, 800)
        android.graphics.Canvas(photo).drawText("HARBOUR", 300f, 250f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 130f; isFakeBoldText = true })
        val source = pdf("Photo.pdf") { pdf ->
            val image = JPEGFactory.createFromImage(pdf, photo, .9f)
            pdf.page { drawImage(image, 50f, 300f, 480f, 320f) }
        }
        val slides = export(source, ExportFormat.POWERPOINT)
        val slide = slides.xml("ppt/slides/slide1.xml")
        assertEquals(1, slide.all("p:pic").size)
        assertTrue("the word is not printed a second time on top of the photo", slide.all("p:sp").isEmpty())
        val word = export(source, ExportFormat.WORD)
        assertEquals(1, word.xml("word/document.xml").all("a:blip").size)
        assertEquals(listOf("HARBOUR"), word.xml("word/document.xml").paragraphs())
    }
}
