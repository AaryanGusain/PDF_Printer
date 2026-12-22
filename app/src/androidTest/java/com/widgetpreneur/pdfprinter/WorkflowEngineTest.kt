package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.print.PrintJobInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class WorkflowEngineTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(app)
    private val scratch = Files.createTempDirectory(app.cacheDir.toPath(), "workflow-test-").toFile()

    @After fun cleanup() { scratch.deleteRecursively() }

    @Test fun exportsOfficeFilesAndTextWithEditableCells() = runBlocking {
        val source = makeTextPdf(scratch.resolve("Source.pdf"))
        ExportFormat.entries.forEach { format ->
            val output = scratch.resolve("Export." + format.extension)
            assertEquals(0, engine.exportEditable(source, output, format))
            when (format) {
                ExportFormat.TEXT -> assertTrue(output.readText().contains("Quarterly report"))
                ExportFormat.CSV -> assertTrue(output.readText().contains("\"Revenue\",\"120\""))
                else -> ZipFile(output).use { zip ->
                    assertNotNull(zip.getEntry("[Content_Types].xml"))
                    val entries = when (format) {
                        ExportFormat.WORD -> listOf("word/document.xml" to "Quarterly report")
                        ExportFormat.EXCEL -> listOf("xl/worksheets/sheet1.xml" to """r="B2"><v>120</v>""",
                            "xl/worksheets/sheet2.xml" to "Page two notes")
                        else -> listOf("ppt/slides/slide1.xml" to "Quarterly report",
                            "ppt/slides/slide2.xml" to "Page two notes")
                    }
                    entries.forEach { (path, text) ->
                        assertTrue(path, zip.getInputStream(zip.getEntry(path)).bufferedReader().readText().contains(text))
                    }
                }
            }
        }
        assertEquals(2, engine.check(source, FileKind.PDF))
    }

    @Test fun recognizesScannedTextAndHonorsImagePdfOptions() = runBlocking {
        val png = scratch.resolve("Scan.png")
        val bitmap = Bitmap.createBitmap(1100, 1400, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        Canvas(bitmap).drawText("INVOICE NUMBER 8492", 90f, 205f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 65f
        })
        png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val source = engine.imagesToPdf(listOf(png), scratch.resolve("Scan.pdf"),
            ImagePdfOptions(PdfPaper.A4, PdfMargin.WIDE, ImagePdfQuality.BALANCED))
        engine.load(source).use { pdf -> assertEquals(595.28f, pdf.getPage(0).mediaBox.width, .1f) }
        val output = scratch.resolve("Scan.txt")
        assertEquals(1, engine.exportEditable(source, output, ExportFormat.TEXT))
        assertTrue(output.readText(), "INVOICE NUMBER 8492" in output.readText())
    }

    @Test fun fillsRealFieldAndKeepsSignatureVisibleOnRotatedPageAndPrint() = runBlocking {
        val source = makeTextPdf(scratch.resolve("Form.pdf"), form = true)
        val original = source.readBytes()
        val session = engine.readFill(source)
        assertEquals("Name", session.fields.single().name)
        val ink = Bitmap.createBitmap(120, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val output = engine.saveFill(source, scratch.resolve("Filled.pdf"), mapOf("Name" to "Riley Parker"),
                listOf(FillMark(1, .22f, .72f, .31f, ink, "Signature")))
            engine.load(output).use { pdf ->
                assertTrue(PDFTextStripper().getText(pdf).contains("Riley Parker"))
                assertEquals(90, pdf.getPage(1).rotation)
            }
            val printed = scratch.resolve("Print.pdf")
            printed.outputStream().use { engine.writePrintPages(output, listOf(1), it) }
            for ((file, page) in listOf(output to 1, printed to 0)) {
                val preview = engine.thumbnail(file, page, 600)
                try {
                    val color = preview.getPixel((preview.width * .22).toInt(), (preview.height * .72).toInt())
                    assertTrue("Blue mark in ${file.name}", Color.blue(color) > 230 && Color.red(color) < 15)
                } finally { preview.recycle() }
            }
            assertArrayEquals(original, source.readBytes())
        } finally { ink.recycle() }
    }

    @Test fun printHistoryKeepsTerminalStatusAndNeverAssumesCompletion() {
        val created = PrintHistoryEntry("local", "system", "Test", 2, 100L, PrintJobInfo.STATE_CREATED)
        val queued = refreshPrintHistory(listOf(created), mapOf("system" to PrintJobInfo.STATE_QUEUED), 900L).single()
        assertEquals("Queued", queued.statusLabel)
        assertEquals("Status unavailable", refreshPrintHistory(listOf(queued), emptyMap(), 15_000L).single().statusLabel)
        val completed = refreshPrintHistory(listOf(queued), mapOf("system" to PrintJobInfo.STATE_COMPLETED), 980L).single()
        assertEquals("Completed", refreshPrintHistory(listOf(completed), emptyMap(), 15_000L).single().statusLabel)
    }
}

internal fun makeTextPdf(output: File, form: Boolean = false): File {
    PDDocument().use { pdf ->
        val first = PDPage(PDRectangle.LETTER)
        val second = PDPage(PDRectangle.LETTER).apply { rotation = if (form) 90 else 0 }
        pdf.addPage(first)
        pdf.addPage(second)
        fun put(page: PDPage, text: String, x: Float, y: Float) {
            PDPageContentStream(pdf, page, PDPageContentStream.AppendMode.APPEND, true, true).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(x, y)
                stream.showText(text)
                stream.endText()
            }
        }
        put(first, "Quarterly report", 50f, 710f)
        put(first, "Revenue", 50f, 650f)
        put(first, "120", 300f, 650f)
        put(second, "Page two notes", 60f, 690f)
        if (form) {
            val fields = PDAcroForm(pdf)
            pdf.documentCatalog.acroForm = fields
            fields.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            fields.defaultAppearance = "/Helv 12 Tf 0 g"
            val name = PDTextField(fields)
            name.partialName = "Name"
            fields.fields.add(name)
            val widget = name.widgets.first()
            widget.rectangle = PDRectangle(50f, 680f, 200f, 24f)
            widget.page = first
            widget.isPrinted = true
            first.annotations.add(widget)
        }
        pdf.save(output)
    }
    return output
}
