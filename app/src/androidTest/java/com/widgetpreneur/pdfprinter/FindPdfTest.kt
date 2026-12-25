package com.widgetpreneur.pdfprinter

import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** Looking for a word in a PDF and going to the place where it stands. */
@RunWith(AndroidJUnit4::class)
class FindPdfTest : WorkspaceTest() {
    /** Each page has one line with the word, further down on each page. */
    private fun report() = work.resolve("$tag.pdf").also { file ->
        PDDocument().use { pdf ->
            for (number in 1..4) {
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 24f); it.newLineAtOffset(72f, 700f - 100f * number); it.showText("Harbour fee $number"); it.endText() }
            }
            pdf.save(file)
        }
    }

    /** How much of the line with the word on page [number] has the colour of a marker. */
    private fun marked(number: Int): Float {
        val shot = described("PDF page $number").captureToImage().asAndroidBitmap()
        val width = minOf(shot.width.toFloat(), shot.height * 612f / 792f)
        val left = (shot.width - width) / 2
        val scale = width / 612f
        val top = (shot.height - 792f * scale) / 2
        val points = (74..150 step 2).flatMap { x -> (0..16 step 2).map { y -> shot.getPixel((left + x * scale).toInt(), (top + (792 - (700 - 100 * number) - y) * scale).toInt()) } }
        return points.count { Color.red(it) > 200 && Color.blue(it) < Color.red(it) - 60 } / points.size.toFloat()
    }

    @Test fun theWordIsMarkedOnThePageThatOpens() {
        home {
            val document = stored(report(), 4)
            onUi { model.reloadSavedState() }
            compose.waitUntil(patience) { model.items.any { it.id == document.id } }
            open<Route.Detail> { open(items.first { it.id == document.id }) }
            described("Find in PDF").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("harbour")
            visible("1 of 4 matches")
            described("Next match").performClick()
            visible("2 of 4 matches")
            visible("Open page").performClick()
            arrived<Route.Detail>()
            visible("Page 2 of 4").assertIsDisplayed()
            compose.waitUntil(patience) { marked(2) > .3f }
            // The next look goes on where this one stopped.
            described("Find in PDF").performClick()
            visible("2 of 4 matches").assertIsDisplayed()
            described("Next match").performClick()
            visible("Open page").performClick()
            arrived<Route.Detail>()
            compose.waitUntil(patience) { marked(3) > .3f }
            described("PDF page 3").performTouchInput { click(Offset(width * .5f, height * .8f)) }
            compose.waitUntil(patience) { marked(3) == 0f }
        }
    }

    @Test fun typingDoesNotWaitForTheSearch() {
        val onScreenThread = AtomicInteger()
        val page = PdfTextPage(0, listOf(listOf(PdfWord("Harbour", PageRegion(.1f, .1f, .3f, .12f)))), 612f, 792f)
        val pages = object : AbstractList<PdfTextPage>() {
            override val size = 240
            override fun get(index: Int): PdfTextPage {
                if (Looper.myLooper() == Looper.getMainLooper()) onScreenThread.incrementAndGet()
                return page.copy(index = index % 4)
            }
        }
        home {
            val document = stored(report(), 4)
            val session = PdfFindSession().apply { index = PdfTextIndex(pages, true) }
            open<Route.Find> { push(Route.Find(document, session)) }
            onScreenThread.set(0)
            compose.onNode(hasSetTextAction()).performTextInput("harbour")
            visible("1 of 240 matches").assertIsDisplayed()
            assertEquals("Pages searched while the screen had to wait", 0, onScreenThread.get())
            compose.onNode(hasSetTextAction()).performTextReplacement("lighthouse")
            visible("No matches for “lighthouse”.").assertIsDisplayed()
        }
    }
}
