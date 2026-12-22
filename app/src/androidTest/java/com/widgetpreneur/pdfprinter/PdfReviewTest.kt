package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class PdfReviewTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(app)
    private val scratch = Files.createTempDirectory(app.cacheDir.toPath(), "review-test-").toFile()

    @After fun cleanup() { scratch.deleteRecursively() }

    @Test fun findsNativeAndScannedTextAndExportsASearchableCopy() = runBlocking {
        val native = makeTextPdf(scratch.resolve("Native.pdf"), form = true)
        val text = engine.indexPdf(native)
        val result = text.find("   QUARTERLY   report ").single()
        assertEquals(0, result.page)
        assertEquals(2, result.boxes.size)
        assertEquals(50f / 612f, result.boxes.first().left, .02f)
        assertEquals((792f - 710f) / 792f, result.boxes.first().bottom, .018f)
        assertEquals(1, text.find("PAGE TWO NOTES").single().page)
        assertTrue(text.find("no match expected").isEmpty())

        val scan = makeReviewScan(engine, scratch, "Scan")
        val original = scan.readBytes()
        val index = engine.indexPdf(scan)
        assertEquals(1, index.scannedPages)
        val match = index.find("invoice number 8492").single()
        assertEquals(0, match.page)
        assertEquals(3, match.boxes.size)
        assertTrue(match.boxes.all { it.width > 0 && it.height > 0 })
        val searchable = engine.makeSearchable(scan, scratch.resolve("Searchable.pdf"), index)
        engine.load(searchable).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertTrue(PDFTextStripper().getText(pdf).contains("INVOICE NUMBER 8492"))
        }
        val reopened = engine.indexPdf(searchable)
        assertEquals(0, reopened.scannedPages)
        assertEquals(1, reopened.find("invoice number 8492").size)
        val before = engine.thumbnail(scan, 0, 500)
        val after = engine.thumbnail(searchable, 0, 500)
        try { assertTrue("The hidden text must preserve the scan pixels", before.sameAs(after)) }
        finally { before.recycle(); after.recycle() }
        assertArrayEquals(original, scan.readBytes())
    }

    @Test fun portableMarkupReopensAndAppearsOnRotatedPageAndPrintCopy() = runBlocking {
        val source = makeTextPdf(scratch.resolve("Source.pdf"), form = true)
        val original = source.readBytes()
        val markRegion = PageRegion(.21f, .33f, .48f, .39f)
        val marks = listOf(
            PdfMarkup.Highlight(1, listOf(markRegion), MarkupColor.YELLOW),
            PdfMarkup.Ink(1, listOf(PagePoint(.21f, .50f), PagePoint(.45f, .50f)), MarkupColor.BLUE),
            PdfMarkup.Comment(1, PagePoint(.75f, .56f), "Please confirm the total."),
        )
        val output = engine.saveMarkup(source, scratch.resolve("Marked Up.pdf"), marks)
        engine.load(output).use { pdf ->
            val annotations = pdf.getPage(1).annotations
            assertEquals(listOf("Highlight", "Ink", "Text"), annotations.map { it.subtype })
            assertEquals(8, (annotations[0] as PDAnnotationTextMarkup).quadPoints.size)
            assertEquals(4, (annotations[1] as PDAnnotationMarkup).inkList.single().size)
            assertEquals("Please confirm the total.", (annotations[2] as PDAnnotationText).contents)
            assertTrue(annotations.all { it.normalAppearanceStream != null })
        }
        val reopen = scratch.resolve("Reopen").apply { mkdir() }
        val session = engine.openMarkup(output, reopen)
        assertEquals(marks, session.marks)
        session.change(session.marks.dropLast(1))
        assertTrue(session.dirty)
        session.undo()
        assertFalse(session.dirty)
        session.redo()
        assertEquals(marks.dropLast(1), session.marks)
        engine.load(session.base).use { pdf -> assertTrue(pdf.getPage(1).annotations.isEmpty()) }

        val print = scratch.resolve("Print.pdf")
        print.outputStream().use { engine.writePrintPages(output, listOf(1), it) }
        for ((file, page) in listOf(output to 1, print to 0)) {
            val image = engine.thumbnail(file, page, 900)
            try {
                fun pixel(x: Float, y: Float) =
                    image.getPixel((image.width * x).toInt(), (image.height * y).toInt())
                val yellow = pixel(.3f, .36f)
                val blue = pixel(.32f, .50f)
                val indigo = pixel(.75f, .56f)
                assertTrue("Highlight color in " + file.name, Color.red(yellow) > Color.blue(yellow) + 35)
                assertTrue("Ink color in " + file.name, Color.blue(blue) > Color.red(blue) + 75)
                assertTrue("Comment pin in " + file.name, Color.blue(indigo) > Color.red(indigo) + 65)
            } finally { image.recycle() }
        }
        assertArrayEquals(original, source.readBytes())
    }
}

internal suspend fun makeReviewScan(engine: PdfEngine, scratch: File, name: String): File {
    val png = scratch.resolve("$name.png")
    val bitmap = Bitmap.createBitmap(1100, 1400, Bitmap.Config.ARGB_8888)
    try {
        bitmap.eraseColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 65f }
        Canvas(bitmap).apply {
            drawText("INVOICE NUMBER 8492", 90f, 205f, pen)
            pen.textSize = 45f
            drawText("Invoice due on December 12", 90f, 430f, pen)
        }
        png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } finally { bitmap.recycle() }
    return engine.imagesToPdf(listOf(png), scratch.resolve("$name.pdf"))
}
