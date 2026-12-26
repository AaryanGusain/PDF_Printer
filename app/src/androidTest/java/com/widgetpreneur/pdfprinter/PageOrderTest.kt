package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The list of pages in Edit PDF. */
@RunWith(AndroidJUnit4::class)
class PageOrderTest : WorkspaceTest() {
    private val colors = listOf("red" to Color.RED, "green" to Color.rgb(0, 160, 0), "blue" to Color.BLUE, "black" to Color.BLACK)

    /** One full colour on every page, in the order red, green, blue, black, red and so on. */
    private fun colorful(pages: Int): OpenDocument = work.resolve("$tag.pdf").let { file ->
        PDDocument().use { pdf ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use {
                    val color = colors[index % 4].second
                    it.setNonStrokingColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
                    it.addRect(0f, 0f, 612f, 792f)
                    it.fill()
                }
            }
            pdf.save(file)
        }
        stored(file, pages)
    }

    private fun organize(pages: Int, steps: (EditorState) -> Unit) {
        val source = colorful(pages)
        home {
            onUi { model.edit(source) }
            val session = arrived<Route.Edit>().session
            visible("Pages").performClick()
            visible("Page 1").assertIsDisplayed()
            steps(session)
        }
    }

    /** The colours of the page pictures from top to bottom, as the eye sees them. */
    private fun shown(): List<String> {
        val picture: Bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val rows = mutableListOf<String>()
        for (y in 0 until picture.height step 3) {
            val row = IntArray(picture.width).also { picture.getPixels(it, 0, picture.width, 0, y, picture.width, 1) }
            val color = colors.firstOrNull { (_, color) -> row.count { it == color } > 60 }?.first ?: continue
            if (rows.lastOrNull() != color) rows += color
        }
        return rows
    }

    private fun waitFor(vararg order: String) {
        var last = emptyList<String>()
        repeat(40) {
            compose.waitForIdle()
            last = shown()
            if (last.take(order.size) == order.toList()) return
            Thread.sleep(250)
        }
        assertEquals(order.toList(), last)
    }

    @Test fun aMovedPageLooksMoved() = organize(3) { session ->
        waitFor("red", "green", "blue")
        described("Move page 1 down").performClick()
        waitFor("green", "red", "blue")
        visible("was page 1").assertIsDisplayed()
        visible("was page 2").assertIsDisplayed()
        assertEquals(listOf(1, 0, 2), session.pages.map { it.source })
        described("Move page 2 up").performClick()
        waitFor("red", "green", "blue")
        compose.onAllNodesWithText("was page", substring = true).assertCountEquals(0)
    }

    @Test fun aPageCanBeDraggedToItsPlace() = organize(12) { session ->
        fun drag(page: String, until: (() -> Boolean)? = null, by: (rowHeight: Float) -> Float) {
            val height = visible("Page 2").fetchSemanticsNode().positionInRoot.y - visible("Page 1").fetchSemanticsNode().positionInRoot.y
            visible(page).performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
                repeat(10) { moveBy(Offset(0f, by(height) / 10)); advanceEventTime(16) }
            }
            until?.let { compose.waitUntil(30_000, it) }
            compose.onAllNodes(isRoot()).onLast().performTouchInput { up() }
            compose.waitForIdle()
        }
        waitFor("red", "green", "blue")
        drag("Page 1") { it * 2.1f }
        assertEquals(listOf(1, 2, 0, 3), session.pages.map { it.source }.take(4))
        waitFor("green", "blue", "red")
        drag("Page 2") { it * -1.2f }
        assertEquals(listOf(2, 1, 0, 3), session.pages.map { it.source }.take(4))
        // Held at the lower edge, the list scrolls on until the page has reached the end.
        drag("Page 1", until = { session.pages.last().source == 2 }) { it * 8f }
        assertEquals(2, session.pages.last().source)
        assertEquals((0..11).toSet(), session.pages.map { it.source }.toSet())
    }

    @Test fun aRemovedPageCanBeBroughtBack() = organize(3) { session ->
        described("Remove page 2").performClick()
        waitFor("red", "blue")
        visible("Page 2 removed").assertIsDisplayed()
        described("Remove page 1").performClick()
        waitFor("blue")
        visible("Undo").performClick()
        visible("Undo").performClick()
        waitFor("red", "green", "blue")
        assertFalse(session.dirty)
        compose.onAllNodesWithText("Undo").assertCountEquals(0)
    }
}
