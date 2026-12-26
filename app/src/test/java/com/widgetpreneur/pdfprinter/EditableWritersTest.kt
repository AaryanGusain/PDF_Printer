package com.widgetpreneur.pdfprinter

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** The Word and PowerPoint files made of a page with a title, two columns, a table and a picture. */
class EditableWritersTest {
    private val words = mutableListOf<PageWord>()

    private fun print(text: String, x: Float, y: Float, look: WordLook = WordLook(10f)) {
        var left = x
        for (word in text.split(' ')) {
            val width = word.length * look.size * .5f
            words += PageWord(word, PageRegion(left, y, left + width, y + look.size), look)
            left += width + look.size * .25f
        }
    }

    private val left = listOf("The harbour was quiet that morning and only", "two boats had left before the fog came in", "from the open sea and covered the houses", "along the quay until late in the evening.")
    private val right = listOf("Nobody in the village remembered a winter", "like this one because the ice had reached", "the old lighthouse and the road was closed", "for weeks and weeks on end that year.")

    private fun page(): ExportPage {
        words.clear()
        print("Harbour report", 60f, 60f, WordLook(24f, bold = true, font = WordFont.SERIF, color = 0x1F3A5F))
        left.forEachIndexed { i, line -> print(line, 60f, 110f + i * 13f) }
        right.forEachIndexed { i, line -> print(line, 320f, 110f + i * 13f) }
        listOf(listOf("Month", "Boats", "Catch"), listOf("January", "12", "1,250"), listOf("February", "9", "980")).forEachIndexed { i, row ->
            print(row[0], 60f, 400f + i * 18f)
            print(row[1], 250f - row[1].length * 5f, 400f + i * 18f)
            print(row[2], 400f - row[2].length * 5f, 400f + i * 18f)
        }
        return ExportPage(595f, 842f, words.toList(), listOf(ExportPicture(PageRegion(150f, 200f, 445f, 370f), "image1.png")),
            listOf(TurnedText("Archive copy", PageRegion(20f, 300f, 32f, 380f), WordLook(9f), 270)))
    }

    private fun parts(write: ZipOutputStream.() -> Unit): Map<String, ByteArray> {
        val bytes = ByteArrayOutputStream().also { ZipOutputStream(it).use(write) }.toByteArray()
        val parts = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip -> while (true) { val entry = zip.nextEntry ?: break; assertNull(entry.name, parts.put(entry.name, zip.readBytes())) } }
        return parts
    }

    private fun Map<String, ByteArray>.xml(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(getValue(path).inputStream()).documentElement

    private fun Element.all(tag: String) = getElementsByTagName(tag).let { list -> (0 until list.length).map { list.item(it) as Element } }

    @Test fun aWordFileReadsLikeThePage() {
        val document = parts { wordTypes(); writeWord(listOf(page(), page())) }.xml("word/document.xml")
        val body = document.all("w:body").single()
        val texts = document.all("w:p").map { p -> p.all("w:t").joinToString("") { it.textContent } }.filter { it.isNotEmpty() }
        val once = listOf("Harbour report", left.joinToString(" "), right.joinToString(" "), "Month", "Boats", "Catch", "January", "12", "1,250", "February", "9", "980", "Archive copy")
        assertEquals(once + once, texts)
        assertEquals("one table a page", 2, body.all("w:tbl").size)
        assertEquals("one picture a page", 2, body.all("a:blip").size)
        assertEquals(1, body.all("w:pageBreakBefore").size)
        val paper = body.all("w:pgSz").single()
        assertEquals("11900" to "16840", paper.getAttribute("w:w") to paper.getAttribute("w:h"))
        val title = body.all("w:p").first { it.textContent == "Harbour report" }
        assertEquals("Heading1", title.all("w:pStyle").single().getAttribute("w:val"))
        assertEquals("48", title.all("w:sz").single().getAttribute("w:val"))
        assertEquals("1F3A5F", title.all("w:color").single().getAttribute("w:val"))
        assertEquals("Times New Roman", title.all("w:rFonts").single().getAttribute("w:ascii"))
        assertEquals(1, title.all("w:b").size)
        // The picture comes after both columns and before the table, as on the page.
        val order = (0 until body.childNodes.length).map { body.childNodes.item(it) as Element }
        val picture = order.indexOfFirst { it.all("a:blip").isNotEmpty() }
        assertTrue(order.indexOfFirst { it.textContent.startsWith("Nobody") } < picture && picture < order.indexOfFirst { it.tagName == "w:tbl" })
    }

    @Test fun everyPageIsOneSlideWithEverythingInItsPlace() {
        val file = parts { slideTypes(2); writeSlides(listOf(page(), page())) }
        assertEquals(2, file.keys.count { it.startsWith("ppt/slides/slide") })
        val size = file.xml("ppt/presentation.xml").all("p:sldSz").single()
        assertEquals("7556500" to "10693400", size.getAttribute("cx") to size.getAttribute("cy"))
        val slide = file.xml("ppt/slides/slide2.xml")
        fun Element.start() = all("a:off").first().let { it.getAttribute("x").toLong() / 12700f to it.getAttribute("y").toLong() / 12700f }
        val boxes = slide.all("p:sp")
        assertEquals(listOf("Harbour report", left.joinToString(" "), right.joinToString(" "), "Archive copy"), boxes.map { it.textContent.trim() })
        assertEquals(60f, boxes[1].start().first, .5f); assertEquals(110f, boxes[1].start().second, 5f)
        assertEquals(320f, boxes[2].start().first, .5f); assertEquals(110f, boxes[2].start().second, 5f)
        assertEquals("runs up the page", "16200000", boxes[3].all("a:xfrm").single().getAttribute("rot"))
        assertEquals(150f to 200f, slide.all("p:pic").single().start())
        assertEquals(400f, slide.all("p:graphicFrame").single().start().second, 5f)
        assertEquals(listOf("Month", "Boats", "Catch", "January", "12", "1,250", "February", "9", "980"), slide.all("a:tc").map { it.textContent })
        assertEquals("numbers end at the same place", listOf("l", "r", "r"), slide.all("a:tc").take(3).map { it.all("a:pPr").single().getAttribute("algn") })
    }

    @Test fun textThatCannotBeInXmlIsLeftOutAndTheRestIsKept() {
        words.clear()
        print("a<b & \"c\"\u0001 😀", 50f, 50f)
        val page = ExportPage(300f, 300f, words.toList())
        val expected = "a<b & \"c\" 😀"
        assertEquals(expected, parts { wordTypes(); writeWord(listOf(page)) }.xml("word/document.xml").all("w:t").joinToString("") { it.textContent })
        assertEquals(expected, parts { slideTypes(1); writeSlides(listOf(page)) }.xml("ppt/slides/slide1.xml").all("a:t").joinToString("") { it.textContent })
    }

    @Test fun anEmptyPageStaysInTheFile() {
        words.clear()
        val pages = listOf(page(), ExportPage(595f, 842f, emptyList()), ExportPage(842f, 595f, emptyList()))
        val document = parts { wordTypes(); writeWord(pages) }.xml("word/document.xml")
        assertEquals(1, document.all("w:pageBreakBefore").size)
        assertEquals(listOf("", "landscape"), document.all("w:pgSz").map { it.getAttribute("w:orient") })
        assertEquals(3, parts { slideTypes(3); writeSlides(pages) }.keys.count { it.startsWith("ppt/slides/slide") })
    }

    @Test fun aSpreadsheetKeepsTheColumnsOfEveryTable() {
        assertEquals(listOf("Month", "Boats", "Catch"), page().sheetRows().first { it.size == 3 })
        assertEquals("\"'=1+1\",\"-4.5\",\"say \"\"yes\"\"\"\r\n", csvRow(listOf("=1+1", "-4.5", "say \"yes\"")))
    }

    @Test fun phoneNumbersAndAmountsStayAsTheyAreInACsv() {
        for (text in listOf("+49 30 1234567", "+1 (555) 123-4567", "+49 (0)30 / 123-45", "+4930123456", "-", "- 12.00", "-1,234.50", "-5 %", "-3.99 €"))
            assertEquals("\"$text\"\r\n", csvRow(listOf(text)))
    }

    @Test fun aCsvNeverHoldsAFormula() {
        for (text in listOf("=1+1", "@SUM(A1)", "+cmd|' /C calc'!A0", "-HYPERLINK(1)", " =A1", "-A1", "+49-30-1234", "- 1 + 2"))
            assertEquals("\"'$text\"\r\n", csvRow(listOf(text)))
    }
}
