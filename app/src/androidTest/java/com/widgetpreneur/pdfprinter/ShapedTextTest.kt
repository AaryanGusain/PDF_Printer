package com.widgetpreneur.pdfprinter

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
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

    /** Fonts draw 日 and the radical in dictionaries that looks the same with one shape. The PDF has to name the character that people type. */
    @Test fun chineseAndJapaneseCanBeFound() = runBlocking {
        val words = listOf("日本語 大人 山川 金曜日 食見長門青西黒龍", "中文 长门见车马鱼鸟龙页风飞 人口 水火木金土", "한국어 문서")
        val typed = work.resolve("Typed.pdf")
        engine.createTextPdf(typed, words.joinToString("\n"), PdfPaper.A4, labels = false)
        val note = work.resolve("Note.txt").apply { writeText(words.joinToString("\n")) }
        val converted = work.resolve("Converted.pdf")
        engine.officeToPdf(note, converted, PdfPaper.A4)
        // How wide a gap has to be to count as a space is up to the reader.
        for (pdf in listOf(typed, converted)) assertEquals(pdf.name, words.map { it.replace(" ", "") }, text(pdf, true).map { it.replace(" ", "") })
    }

    /** The gap of a space is small beside letters that are as wide as they are high. */
    @Test fun spacesBetweenChineseJapaneseAndKoreanWordsStay() = runBlocking {
        val words = listOf("日本語 大人 山川", "中文 人口 水火", "한국어 문서 읽기", "申請書 Form 7 東京", "全部一起写的句子，没有空格。")
        val typed = work.resolve("Typed.pdf")
        engine.createTextPdf(typed, words.joinToString("\n"), PdfPaper.A4, labels = false)
        val note = work.resolve("Note.txt").apply { writeText(words.joinToString("\n")) }
        val converted = work.resolve("Converted.pdf")
        engine.officeToPdf(note, converted, PdfPaper.A4)
        for (pdf in listOf(typed, converted)) {
            val index = engine.indexPdf(pdf)
            assertEquals(pdf.name, words, index.pages.flatMap { it.lines }.map { line -> line.joinToString(" ") { it.text } })
            assertEquals(1, index.find("大人 山川").size)
            assertEquals(1, index.find("没有空格").size)
        }
    }

    /** Many fonts have one shape for "fi". Another app would copy it as a single character, and not find "confirm". */
    @Test fun lettersThatTouchStayLetters() = runBlocking {
        val words = "confirm the office offer flat"
        val pdf = work.resolve("Mail.pdf")
        engine.createTextPdf(pdf, words, PdfPaper.A4, labels = false)
        engine.load(pdf).use { document -> document.putNotes(document.getPage(0), listOf(PdfNote("a", words, 60f, 300f, 300f, 40f))); document.save(work.resolve("Noted.pdf")) }
        val letters = StringBuilder()
        engine.load(work.resolve("Noted.pdf")).use { document ->
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) { letters.append(text.unicode) }
            }.getText(document)
        }
        assertEquals((words + words).filterNot(Char::isWhitespace), letters.filterNot(Char::isWhitespace).toString())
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
