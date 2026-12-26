package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ContentAndPrintTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(context)
    private val work = DocumentLibrary(context).scratch()
    @After fun clean() { work.deleteRecursively() }

    @Test fun autoTurnsThePaperTheWayThatPrintsPagesLarger() = runBlocking {
        val upright = makeTextPdf(work.resolve("Upright.pdf"))
        val wide = work.resolve("Wide.pdf").also { file -> PDDocument().use { pdf -> repeat(2) { pdf.addPage(PDPage(PDRectangle(792f, 612f))) }; pdf.save(file) } }
        fun lies(source: File, perSheet: Int, orientation: PrintRotation = PrintRotation.AUTO): String {
            val output = work.resolve("sheet.pdf")
            runBlocking { engine.composePrintPdf(listOf(source), output, PrintLayout(PdfPaper.LETTER, orientation, perSheet = perSheet), listOf(0, 1)) }
            return engine.load(output).use { it.getPage(0).mediaBox.run { if (width > height) "sideways" else "upright" } }
        }
        assertEquals("Two pages next to each other", "sideways", lies(upright, 2))
        assertEquals("Two wide pages above each other", "upright", lies(wide, 2))
        assertEquals(listOf("upright", "upright", "sideways", "sideways"), listOf(lies(upright, 1), lies(upright, 4), lies(wide, 1), lies(wide, 4)))
        assertEquals("A choice counts", "upright", lies(upright, 2, PrintRotation.PORTRAIT))
        assertTrue(read(work.resolve("sheet.pdf"), 1).let { "Quarterly report" in it && "Page two notes" in it })
    }

    @Test fun rewritesExistingContentWithoutChangingTheOriginalOrOtherOccurrences() = runBlocking {
        val source = work.resolve("Before.pdf")
        val blue = png("Replacement.png", Color.BLUE)
        val bitmap = Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            PDDocument().use { document ->
                val image = LosslessFactory.createFromImage(document, bitmap)
                repeat(2) {
                    val page = PDPage(PDRectangle.LETTER)
                    document.addPage(page)
                    PDPageContentStream(document, page).use { stream ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 22f)
                        stream.newLineAtOffset(76f, 670f)
                        stream.showText("Draft price")
                        stream.newLineAtOffset(220f, 0f)
                        stream.showText("$120")
                        stream.endText()
                        stream.drawImage(image, 100f, 495f, 200f, 140f)
                    }
                }
                document.save(source)
            }
        } finally { bitmap.recycle() }

        val before = source.readBytes()
        val items = engine.contentItems(source, 0)
        val price = items.filterIsInstance<PdfContentItem.Text>().first { it.text == "Draft price" }
        val fee = items.filterIsInstance<PdfContentItem.Text>().first { "120" in it.text }
        val picture = items.filterIsInstance<PdfContentItem.Image>().single()
        val result = engine.saveContentChanges(source, work.resolve("Edited.pdf"), mapOf(
            price.location to ContentChange.Text("Final price"),
            picture.location to ContentChange.ReplaceImage(blue),
        ))
        val after = read(result, 1)
        assertTrue(after, "Final price" in after && "Draft price" !in after && "120" in after)
        assertTrue("Draft price" in read(result, 2))
        val resultFee = engine.contentItems(result, 0).filterIsInstance<PdfContentItem.Text>().first { "120" in it.text }
        assertEquals(fee.bounds.left, resultFee.bounds.left, .002f)
        assertPixel(result, 0, picture.bounds.center, Color.BLUE)
        assertPixel(result, 1, picture.bounds.center, Color.RED)
        val removable = engine.contentItems(result, 0)
        val removed = engine.saveContentChanges(result, work.resolve("Removed.pdf"), mapOf(
            removable.filterIsInstance<PdfContentItem.Text>().first { "Final price" in it.text }.location to ContentChange.Text(""),
            removable.filterIsInstance<PdfContentItem.Image>().single().location to ContentChange.RemoveImage,
        ))
        assertFalse("Final price" in read(removed, 1))
        assertPixel(removed, 0, picture.bounds.center, Color.WHITE)
        assertArrayEquals(before, source.readBytes())
    }

    @Test fun printsLayoutAndPhotoAdjustmentsIntoTheActualSpoolerPdf() = runBlocking {
        val source = makeTextPdf(work.resolve("Mixed Orientation.pdf"), form = true)
        val result = work.resolve("Two Up.pdf")
        val options = PrintLayout(PdfPaper.A4, PrintRotation.LANDSCAPE, perSheet = 2, margin = PdfMargin.WIDE)
        val selected = parsePrintRange("2, 1", 2)
        assertEquals(listOf(0, 1), selected)
        assertTrue(runCatching { parsePrintRange("2-3", 2) }.isFailure)
        engine.composePrintPdf(listOf(source), result, options, selected)
        engine.load(result).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals(PdfPaper.A4.height, pdf.getPage(0).mediaBox.width, .1f)
        }
        val text = read(result, 1)
        assertTrue(text, "Quarterly report" in text)
        assertTrue(text, "Pagetwonotes" in text.filterNot(Char::isWhitespace))
        val print = work.resolve("Collage.pdf")
        val red = png("Red.png", Color.RED)
        val green = png("Green.png", Color.GREEN)
        val adjustment = PrintLayout(paper = PdfPaper.LETTER, perSheet = 2)
        val photo = PhotoPrintSettings(crop = PageRegion(.15f, .15f, .8f, .8f), angle = 8f, tone = PhotoTone.GRAYSCALE)
        engine.composePrintPdf(listOf(red, green), print, adjustment, listOf(0, 1), photos = listOf(photo, photo))
        val preview = engine.thumbnail(print, 0, 600)
        try {
            val first = preview.getPixel(preview.width / 2, preview.height / 4)
            val second = preview.getPixel(preview.width / 2, preview.height * 3 / 4)
            assertTrue(Color.red(first) < 230 && Color.red(second) < 245)
            assertEquals(Color.red(first).toFloat(), Color.blue(first).toFloat(), 3f)
            assertEquals(Color.red(second).toFloat(), Color.green(second).toFloat(), 3f)
        } finally { preview.recycle() }
    }

    @Test fun printPacketKeepsSignatureWithItsPageAcrossDocumentsAndReordering() = runBlocking {
        val original = makeTextPdf(work.resolve("Original.pdf"), form = true)
        val originalBytes = original.readBytes()
        val photo = png("Scanned page.png", Color.YELLOW)
        val scan = work.resolve("Scanned page.pdf")
        engine.imagesToPdf(listOf(photo), scan)
        val first = PrintPacketPage(original, 0)
        val second = PrintPacketPage(original, 1)
        val last = PrintPacketPage(scan, 0)
        val stamp = Bitmap.createBitmap(120, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val packet = PrintPacket(listOf(first, second, last))
            packet.sign(first, FillMark(0, .5f, .5f, .27f, stamp, "Signature"))
            packet.move(2, -1)
            packet.move(1, -1)
            val output = work.resolve("Packet.pdf")
            val options = PrintLayout(margin = PdfMargin.NONE)
            engine.composePrintPacket(packet.pages, output, options, work)
            assertEquals(3, engine.printPageCount(output))
            assertTrue(read(output, 1).isBlank())
            assertTrue("Quarterly report" in read(output, 2))
            assertTrue(read(output, 3).filterNot(Char::isWhitespace).contains("Pagetwonotes"))
            assertPixel(output, 1, PagePoint(.5f, .5f), Color.BLUE)

            val preview = work.resolve("Preview.pdf")
            engine.composePrintPacket(listOf(packet.pages[1]), preview, options, work)
            assertEquals(1, engine.printPageCount(preview))
            assertPixel(preview, 0, PagePoint(.5f, .5f), Color.BLUE)
            assertArrayEquals(originalBytes, original.readBytes())
        } finally { stamp.recycle() }
    }

    @Test fun createsBlankTextAndLabelPdfs() = runBlocking {
        val blank = work.resolve("Blank.pdf")
        assertEquals(1, engine.createTextPdf(blank, "", PdfPaper.A4, labels = false))
        assertTrue(read(blank, 1).isBlank())
        val note = work.resolve("Email.pdf")
        assertEquals(1, engine.createTextPdf(note, "Delivery confirmation\n\nPayment received.", PdfPaper.LETTER, labels = false))
        assertTrue("Payment received." in read(note, 1))

        val labels = work.resolve("Labels.pdf")
        val recipients = (1..31).joinToString("\n\n") { "Recipient #$it" }
        assertEquals(2, engine.createTextPdf(labels, recipients, PdfPaper.LETTER, labels = true))
        assertTrue("Recipient #30" in read(labels, 1))
        assertTrue("Recipient #31" in read(labels, 2))
    }

    private fun png(name: String, color: Int): File = work.resolve(name).apply {
        val image = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try { outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { image.recycle() }
    }

    private fun read(pdf: File, page: Int): String = engine.load(pdf).use {
        PDFTextStripper().apply { startPage = page; endPage = page }.getText(it)
    }

    private fun assertPixel(pdf: File, page: Int, where: PagePoint, expected: Int) {
        val bitmap = engine.thumbnail(pdf, page, 600)
        try { assertEquals(expected, bitmap.getPixel((bitmap.width * where.x).toInt(), (bitmap.height * where.y).toInt())) }
        finally { bitmap.recycle() }
    }
}
