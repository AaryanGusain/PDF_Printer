package com.widgetpreneur.pdfprinter

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Test

class HighlightTest : WorkspaceTest() {
    private val lines = listOf(
        "The harbour was quiet that morning and only two boats",
        "had left before the fog came in from the open sea and",
        "covered the houses along the quay until late at night",
    )

    @Test fun aHighlightRunsFromTheFirstWordToTheLast() {
        val file = work.resolve("Harbour.pdf")
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.A4).also(pdf::addPage)
            PDPageContentStream(pdf, page).use { content ->
                lines.forEachIndexed { index, line ->
                    content.beginText(); content.setFont(PDType1Font.HELVETICA, 18f); content.newLineAtOffset(60f, 600f - index * 40)
                    content.showText(line); content.endText()
                }
            }
            pdf.save(file)
        }
        val words = kotlinx.coroutines.runBlocking { engine.indexPdf(file, recognizeScans = false) }.pages.single().lines
        fun place(line: Int, word: Int) = words[line][word].bounds.center
        // From the middle of the first line to the start of the third.
        val start = place(0, 5)
        val end = place(2, 1)

        val document = stored(file, 1)
        home {
            val session = open<Route.Markup> { markup(document) }.session
            compose.waitUntil("The text of the page is known", patience) {
                onUi { while (session.canUndo) session.undo() }
                described("Markup page 1").performTouchInput {
                    fun at(share: Float) = Offset((start.x + (end.x - start.x) * share) * width, (start.y + (end.y - start.y) * share) * height)
                    down(at(0f))
                    for (step in 1..20) moveTo(at(step / 20f))
                    up()
                }
                compose.waitForIdle()
                (session.marks.singleOrNull() as? PdfMarkup.Highlight)?.regions?.size == 3
            }
            val marked = (session.marks.single() as PdfMarkup.Highlight).regions.map { region ->
                words.flatten().filter { it.bounds.center.let { at -> at.x in region.left..region.right && at.y in region.top..region.bottom } }.joinToString(" ") { it.text }
            }
            assertEquals(listOf("morning and only two boats", lines[1], "covered the"), marked)
        }
    }
}
