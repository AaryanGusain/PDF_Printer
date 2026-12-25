package com.widgetpreneur.pdfprinter

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Changing the text that is already printed in a PDF: whole lines, with their spaces, in the look they have. */
@RunWith(AndroidJUnit4::class)
class ChangeTextTest : WorkspaceTest() {
    private fun pdf(name: String, pages: Int = 1, draw: PDPageContentStream.(PDDocument) -> Unit): File = work.resolve("$name.pdf").also { file ->
        PDDocument().use { pdf ->
            repeat(pages) {
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use { it.draw(pdf) }
            }
            pdf.save(file)
        }
    }

    private fun PDPageContentStream.line(x: Float, y: Float, vararg parts: Any, size: Float = 12f, font: PDType1Font = PDType1Font.TIMES_ROMAN) {
        beginText()
        setFont(font, size)
        newLineAtOffset(x, y)
        showTextWithPositioning(arrayOf(*parts))
        endText()
    }

    private fun lines(file: File, page: Int = 0) = runBlocking { engine.contentItems(file, page) }.filterIsInstance<PdfContentItem.Text>()

    private fun change(file: File, item: PdfContentItem, value: String, name: String = "Changed"): File =
        runBlocking { engine.saveContentChanges(file, work.resolve("$name.pdf"), mapOf(item.location to ContentChange.Text(value))) }

    /** Where the letters of these words stand on the page, in points. */
    private fun letters(file: File, words: String, page: Int = 1): List<TextPosition> {
        val found = mutableListOf<TextPosition>()
        engine.load(file).use { pdf ->
            object : PDFTextStripper() {
                override fun writeString(text: String, positions: MutableList<TextPosition>) {
                    val start = text.indexOf(words)
                    if (start >= 0 && found.isEmpty()) found.addAll(positions.subList(start, start + words.length))
                }
            }.apply { startPage = page; endPage = page }.getText(pdf)
        }
        assertTrue("“$words” is not in: " + read(file), found.isNotEmpty())
        return found
    }

    private fun List<TextPosition>.left() = first().xDirAdj
    private fun List<TextPosition>.width() = last().xDirAdj + last().widthDirAdj - first().xDirAdj

    @Test fun aLineOfAPdfMadeByThisAppIsOnePart() {
        val source = work.resolve("Letter.pdf")
        // The dash and the quotes come from another part of the font than the letters.
        val line = "Meeting with Microsoft — “office” hours and don’t be late"
        runBlocking { engine.createTextPdf(source, "$line\nSecond line", PdfPaper.LETTER, labels = false) }
        val parts = lines(source)
        assertEquals(listOf(line, "Second line"), parts.map { it.text.trim() })
        val changed = change(source, parts.first(), line.replace("Microsoft", "Marcos"))
        val text = read(changed)
        assertTrue(text, line.replace("Microsoft", "Marcos") in text && "Second line" in text)
        assertEquals("The start of the line stays", letters(source, "Meeting").left(), letters(changed, "Meeting").left(), .2f)
        // The new word uses letters that the PDF already has, so it looks like the rest.
        assertEquals(letters(changed, "Meeting").first().font.name, letters(changed, "Marcos").last().font.name)
        val gap = letters(source, "Microsoft —").let { it.last().xDirAdj - it[8].xDirAdj - it[8].widthDirAdj }
        val newGap = letters(changed, "Marcos —").let { it.last().xDirAdj - it[5].xDirAdj - it[5].widthDirAdj }
        assertEquals("The rest of the line follows the shorter word", gap, newGap, .3f)
    }

    @Test fun everyWordOfAConvertedWordFileCanBeChangedAsAWhole() {
        val source = work.resolve("Agreement.pdf")
        runBlocking { engine.officeToPdf(asset("office/Studio Agreement.docx".also { work.resolve("office").mkdirs() }), source, PdfPaper.LETTER) }
        val parts = lines(source).flatMap { it.text.trim().split(Regex("\\s+")) }.filter(String::isNotEmpty)
        val words = engine.load(source).use { pdf -> PDFTextStripper().apply { endPage = 1 }.getText(pdf) }.trim().split(Regex("\\s+"))
        assertEquals(words.sorted(), parts.sorted())
    }

    @Test fun gapsBetweenWordsStaySpacesWhenALineIsChanged() {
        // Many PDFs move the pen between two words and have no space in the file.
        val source = pdf("Article") {
            line(100f, 600f, "best", -291f, "models", -290f, "from", -291f, "the", -290f, "literature.", -441f, "W", 79f, "e", -343f, "sho", 25f, "w", -290f, "it", -291f, "to")
            line(100f, 580f, "The", -290f, "next", -291f, "line")
        }
        val parts = lines(source)
        assertEquals(listOf("best models from the literature. We show it to", "The next line"), parts.map { it.text })
        val changed = change(source, parts.first(), "best models from the literature. We show it at")
        val text = read(changed)
        assertTrue(text, "best models from the literature. We show it at" in text && "The next line" in text)
        for (word in listOf("best", "models", "literature.", "show", "it"))
            assertEquals("“$word” stays where it is", letters(source, word).left(), letters(changed, word).left(), .1f)
        val longer = change(source, parts.first(), "best new models from the literature. We show it to", "Longer")
        assertTrue(read(longer), "best new models from the literature. We show it to" in read(longer))
        assertEquals("The next line stays", letters(source, "next").left(), letters(longer, "next").left(), .1f)
    }

    @Test fun aLongerWordGrowsIntoTheFreeSpace() {
        val source = pdf("Letter") { line(100f, 600f, "Tom"); line(100f, 560f, "Christopher") }
        val changed = change(source, lines(source).first { it.text == "Tom" }, "Christopher")
        val wide = letters(source, "Christopher").width()
        assertEquals("The letters are not pressed together", wide, letters(changed, "Christopher").width(), wide * .02f)
    }

    @Test fun textStopsBeforeWhatStandsNextToIt() {
        val source = pdf("Table") {
            line(100f, 600f, "Tom"); line(160f, 600f, "Paid"); line(100f, 560f, "Tim")
            moveTo(140f, 550f); lineTo(140f, 575f); stroke()
        }
        for ((name, edge) in listOf("Tom" to 160f, "Tim" to 140f)) {
            val changed = change(source, lines(source).first { it.text == name }, "Christopher Jones", "Changed $name")
            val end = letters(changed, "Jones").let { it.left() + it.width() }
            assertTrue("$name ends at $end, but $edge is taken", end <= edge)
            assertEquals(160f, letters(changed, "Paid").left(), .1f)
        }
    }

    @Test fun textInAGroupedPartIsChangedOnThatPageOnly() {
        val source = work.resolve("Letterhead.pdf")
        PDDocument().use { pdf ->
            val head = PDFormXObject(pdf).apply { resources = PDResources(); bBox = PDRectangle(0f, 0f, 400f, 60f) }
            val outer = PDFormXObject(pdf).apply { resources = PDResources(); bBox = PDRectangle(0f, 0f, 500f, 100f) }
            PDPageContentStream(pdf, head, head.contentStream.createOutputStream()).use { it.line(10f, 20f, "Old street 5", size = 14f) }
            PDPageContentStream(pdf, outer, outer.contentStream.createOutputStream()).use { it.line(10f, 80f, "Hill Studio", size = 14f); it.drawForm(head) }
            repeat(2) {
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use { it.line(72f, 300f, "Letter"); it.drawForm(outer) }
            }
            pdf.save(source)
        }
        val parts = lines(source)
        assertEquals(setOf("Letter", "Hill Studio", "Old street 5"), parts.map { it.text }.toSet())
        val changed = change(source, parts.first { it.text == "Old street 5" }, "New street 9")
        fun page(number: Int) = engine.load(changed).use { pdf -> PDFTextStripper().apply { startPage = number; endPage = number }.getText(pdf) }
        assertTrue(page(1), "New street 9" in page(1) && "Old street" !in page(1) && "Hill Studio" in page(1) && "Letter" in page(1))
        assertTrue(page(2), "Old street 5" in page(2) && "New street" !in page(2))
    }

    @Test fun differentLooksAndColumnsStayApart() {
        val source = pdf("Mixed") {
            line(100f, 600f, "Total "); line(130f, 600f, "due", font = PDType1Font.TIMES_BOLD)
            line(300f, 600f, "Page"); line(100f, 560f, "Name", -6000f, "Price")
        }
        assertEquals(listOf("Total", "due", "Page", "Name Price"), lines(source).map { it.text.trim() })
        val price = letters(source, "Price").left()
        val changed = change(source, lines(source).last(), "First name Price")
        assertEquals("The second column stays", price, letters(changed, "Price").left(), .1f)
    }

    private fun SemanticsNodeInteraction.tapAt(place: PagePoint) = performTouchInput { click(Offset(width * place.x, height * place.y)) }

    /** The button waits until the page is drawn with the change. */
    private fun saveCopy() {
        compose.waitUntil(patience) { compose.onAllNodes(hasText("Save edited copy") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        visible("Save edited copy").performClick()
    }

    @Test fun aTapOnALineInEditPdfOpensItForChanging() {
        val source = pdf("$tag Offer", pages = 2) { line(100f, 600f, "Price 100", size = 20f) }
        val document = stored(source, 2)
        home {
            val session = open<Route.Edit> { edit(document) }.session
            onUi { session.select(1) }
            visible("Tap a line on the page to change its words.").assertIsDisplayed()
            described("Page 2 preview").tapAt(lines(source, 1).single().bounds.center)
            visible("Edit existing text").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextReplacement("Price 250")
            visible("Apply").performClick()
            saveCopy()
            compose.waitUntil(60_000) { model.route is Route.Detail }
            val saved = arrived<Route.Detail>().document.file
            assertEquals(listOf("Price 100", "Price 250"), read(saved).trim().lines().map(String::trim).filter(String::isNotEmpty))
        }
    }

    @Test fun changeTextKeepsWhatWasAlreadyDoneInEditPdf() {
        val document = stored(pdf("$tag Offer") { line(100f, 600f, "Price 100", size = 20f) }, 1)
        home {
            open<Route.Edit> { edit(document) }
            visible("Add Text").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Approved")
            visible("Place").performClick()
            visible("Place in center").performClick()
            visible("Change Text").performClick()
            // The printed text is changed in a copy that has the new text box already.
            visible("Save and continue").performClick()
            val content = arrived<Route.ContentEdit>()
            onUi { content.session.edit(lines(content.document.file).single()) }
            compose.onNode(hasSetTextAction()).performTextReplacement("Price 250")
            visible("Apply").performClick()
            saveCopy()
            compose.waitUntil(60_000) { model.route is Route.Detail }
            val text = read(arrived<Route.Detail>().document.file)
            assertTrue(text, "Price 250" in text && "Approved" in text && "Price 100" !in text)
        }
    }

    @Test fun textThatIsPressedTogetherIsPointedOut() {
        val document = stored(pdf("$tag Table") { line(100f, 600f, "Tom"); line(140f, 600f, "Paid") }, 1)
        home {
            val session = open<Route.ContentEdit> { editContent(document) }.session
            val name = lines(document.file).first { it.text == "Tom" }
            onUi { session.set(name.location, ContentChange.Text("Tim")) }
            compose.waitForIdle()
            compose.onAllNodesWithText("pressed together", substring = true).assertCountEquals(0)
            onUi { session.set(name.location, ContentChange.Text("Christopher")) }
            visible("“Christopher” is longer than the space it has, so its letters are pressed together.", substring = true).assertIsDisplayed()
        }
    }

    @Test fun aTapOpensTheLineUnderTheFinger() {
        val source = pdf("$tag Close lines") { for (row in 0..5) line(100f, 600f - row * 11f, "Row $row " + "of a paragraph with small letters ".repeat(3 - row % 2), size = 9f) }
        val rows = lines(source)
        for ((row, item) in rows.withIndex()) {
            assertTrue(item.text, item.text.startsWith("Row $row"))
            for (part in listOf(.35f, .5f, .65f)) {
                val place = PagePoint(item.bounds.left + .01f, item.bounds.top + item.bounds.height * part)
                assertEquals("Tap at $part of row $row", item.text, (rows.at(place) as PdfContentItem.Text).text)
            }
        }
    }
}
