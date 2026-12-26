package com.widgetpreneur.pdfprinter

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Scripts whose letters join, stack or change places. Their words have to be found and copied like any others. */
@RunWith(AndroidJUnit4::class)
class ShapedTextTest : WorkspaceTest() {
    private val lines = listOf("हिन्दी पाठ उदाहरण क्षत्रिय", "বাংলা লেখা স্ত্রী", "தமிழ் மொழி", "ภาษาไทย น้ำ", "Rechnung क्रमांक 42 for Priya")

    private fun text(pdf: File, inOrder: Boolean): List<String> = engine.load(pdf).use { document ->
        PDFTextStripper().apply { sortByPosition = inOrder }.getText(document).lines().map(String::trim).filter(String::isNotEmpty)
    }

    private fun assertReadable(pdf: File) {
        for (inOrder in listOf(true, false)) assertEquals(lines, text(pdf, inOrder))
        val found = runBlocking { engine.indexPdf(pdf) }.pages.flatMap { it.lines }.map { line -> line.joinToString(" ") { it.text } }
        assertEquals("What Find knows", lines, found)
    }

    @Test fun textIsStillTheSameTextInThePdf() = runBlocking {
        val pdf = work.resolve("Text.pdf")
        engine.createTextPdf(pdf, lines.joinToString("\n"), PdfPaper.A4, labels = false)
        assertReadable(pdf)
        val page = engine.thumbnail(pdf, 0, 1200)
        // Every line is there to see, once, where the text says it is.
        val rows = (0 until page.height).map { y -> (0 until page.width).any { x -> Color.red(page.getPixel(x, y)) < 128 } }
        assertTrue("Lines on the page: " + rows.count { it }, rows.count { it } > lines.size * 12)
    }

    @Test fun convertedTextFilesAndTablesToo() = runBlocking {
        val note = work.resolve("Note.txt").apply { writeText(lines.joinToString("\n")) }
        val pdf = work.resolve("Note.pdf")
        engine.officeToPdf(note, pdf, PdfPaper.A4)
        assertReadable(pdf)
        val table = work.resolve("Table.csv").apply { writeText("नाम,शहर\nप्रिया,दिल्ली\n") }
        val printed = work.resolve("Table.pdf")
        engine.officeToPdf(table, printed, PdfPaper.A4)
        assertEquals(listOf("नाम शहर", "प्रिया दिल्ली"), text(printed, true))
    }

    @Test fun typedOnAForm() = runBlocking {
        val source = work.resolve("Paper.pdf")
        engine.createTextPdf(source, "Offer", PdfPaper.A4, labels = false)
        engine.load(source).use { pdf ->
            val drawing = TextDrawing(300f, 40f) { it.drawLine("प्रिया शर्मा", 5f, 20f, android.graphics.Paint().apply { textSize = 14f }) }
            val form = pdf.textForms(listOf(drawing)).single()
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(pdf, pdf.getPage(0), com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode.APPEND, true, true).use { it.drawForm(form) }
            pdf.save(work.resolve("Typed.pdf"))
        }
        assertTrue(text(work.resolve("Typed.pdf"), true).any { it == "प्रिया शर्मा" })
    }

    @Test fun aTextBoxToo() = runBlocking {
        val source = work.resolve("Blank.pdf")
        engine.createTextPdf(source, "Offer", PdfPaper.A4, labels = false)
        engine.load(source).use { pdf ->
            pdf.putNotes(pdf.getPage(0), listOf(PdfNote("a", "हिन्दी पाठ", 60f, 300f, 200f, 40f)))
            pdf.save(work.resolve("Added.pdf"))
        }
        assertEquals(listOf("Offer", "हिन्दी पाठ"), text(work.resolve("Added.pdf"), true))
    }
}
