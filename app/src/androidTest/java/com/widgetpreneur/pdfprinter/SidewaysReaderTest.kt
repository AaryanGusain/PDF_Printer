package com.widgetpreneur.pdfprinter

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** People turn the phone to make a page larger. */
@RunWith(AndroidJUnit4::class)
class SidewaysReaderTest : WorkspaceTest() {
    private val lineTop = 520f

    private fun report(): OpenDocument = stored(work.resolve("$tag.pdf").also { file ->
        PDDocument().use { pdf ->
            for (number in 1..4) {
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 24f); it.newLineAtOffset(72f, 792f - lineTop); it.showText("Harbour fee $number"); it.endText() }
            }
            pdf.save(file)
        }
    }, 4)

    private fun paper(number: Int) = described("PDF page $number").fetchSemanticsNode()

    /** Where the paper of a page is in the window, also the part that is scrolled out of it. */
    private fun place(number: Int): Rect = paper(number).let { node ->
        val width = minOf(node.size.width.toFloat(), node.size.height * 612f / 792f)
        Rect(Offset(node.positionInRoot.x + (node.size.width - width) / 2, node.positionInRoot.y), Size(width, width * 792f / 612f))
    }

    /** The part of the page's own height that stands at the top of the reading area. */
    private fun depth(number: Int): Float = (paper(number).boundsInRoot.top - place(number).top) / place(number).height

    private val window get() = compose.onRoot().fetchSemanticsNode().size

    @Test fun thePageFillsTheWidth() = home {
        val document = report()
        onUi { model.push(Route.Detail(document)) }
        visible("Page 1 of 4")
        val upright = place(1).width
        turned {
            val page = place(1)
            assertTrue("The page is ${page.width} of ${window.width} wide", page.width > window.width * .85f)
            assertTrue("It was $upright wide before", page.width > upright * 1.5f)
            val seen = paper(1).boundsInRoot.height
            assertTrue("$seen of ${window.height} are left for the page", seen > window.height * .5f)
            visible("Page 1 of 4").assertIsDisplayed()
            visible("Print").assertIsDisplayed()
            visible("Share").assertIsDisplayed()
            visible("Edit").assertIsDisplayed()
        }
    }

    @Test fun theMessageAfterSavingLeavesRoomForThePage() = home {
        val document = report()
        onUi { model.push(Route.Detail(document, saved = SavedFile.COPY)) }
        turned {
            visible("Rename").assertIsDisplayed()
            val button = visible("Rename").fetchSemanticsNode()
            assertEquals("The button can be seen as a whole", button.size.height.toFloat(), button.boundsInRoot.height, 1f)
            visible("The original is unchanged.", substring = true).assertIsDisplayed()
            val seen = paper(1).boundsInRoot.height
            assertTrue("$seen of ${window.height} are left for the page", seen > window.height * .4f)
        }
    }

    @Test fun turningKeepsThePlace() = home {
        val document = report()
        onUi { model.push(Route.Detail(document)) }
        visible("Page 1 of 4")
        described("Next page").performClick()
        described("Next page").performClick()
        visible("Page 3 of 4")
        var read = 0f
        turned {
            visible("Page 3 of 4").assertIsDisplayed()
            assertEquals("The page starts at the top", 0f, depth(3), .02f)
            described("PDF page 3").performTouchInput {
                down(Offset(center.x, height * .9f))
                repeat(10) { moveBy(Offset(0f, -height * .08f), delayMillis = 40) }
                advanceEventTime(400)
                up()
            }
            compose.waitForIdle()
            read = depth(3)
            assertTrue("$read of the page is read", read > .1f)
        }
        visible("Page 3 of 4").assertIsDisplayed()
        val page = paper(3)
        assertEquals("The whole page can be seen again", page.size.height.toFloat(), page.boundsInRoot.height, 2f)
        turned {
            visible("Page 3 of 4").assertIsDisplayed()
            assertEquals("Reading goes on where it stopped", read, depth(3), .02f)
        }
    }

    @Test fun aFoundWordIsInView() = home {
        val document = report()
        onUi { model.push(Route.Detail(document)) }
        visible("Page 1 of 4")
        turned {
            described("Find in PDF").performClick()
            type("harbour fee 3")
            visible("1 of 1 matches")
            visible("Open page").performClick()
            arrived<Route.Detail>()
            visible("Page 3 of 4").assertIsDisplayed()
            compose.waitUntil(patience) {
                val page = place(3)
                val line = page.top + page.height * lineTop / 792f
                val seen = paper(3).boundsInRoot
                line - page.height * .04f > seen.top && line < seen.bottom
            }
        }
    }

    @Test fun whatIsSearchedCanBeReadAboveTheKeyboard() = home {
        val document = report()
        onUi { model.push(Route.Detail(document)) }
        visible("Page 1 of 4")
        turned {
            described("Find in PDF").performClick()
            type("harbour")
            val field = compose.onNode(hasSetTextAction())
            visible("1 of 4 matches").assertIsDisplayed()
            for (node in listOf(field, visible("Open page"))) node.fetchSemanticsNode().let {
                assertEquals("It can be seen as a whole", it.size.height.toFloat(), it.boundsInRoot.height, 1f)
            }
            val high = field.fetchSemanticsNode().size.height / app.resources.displayMetrics.density
            assertTrue("The field is $high dp high", high >= 48)
        }
    }
}
