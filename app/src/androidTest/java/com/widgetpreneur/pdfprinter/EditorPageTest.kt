package com.widgetpreneur.pdfprinter

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The page an editor shows: the one that was being read, any other, and as large as needed. */
@RunWith(AndroidJUnit4::class)
class EditorPageTest : WorkspaceTest() {
    private fun goTo(page: Int, pages: Int = 6, from: Int = 1) {
        visible("Page $from of $pages").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(page.toString())
        visible("Go").performClick()
        visible("Page $page of $pages").assertIsDisplayed()
    }

    private fun menu(entry: String) {
        described("PDF actions").performClick()
        visible(entry).performClick()
    }

    /** Opens each editor from a PDF that is open on its fifth page. */
    private fun fromPageFive(steps: (name: String, start: () -> Unit) -> Unit) {
        val source = stored(asset("irs_fw9.pdf"), 6)
        home {
            onUi { model.push(Route.Detail(source)) }
            goTo(5)
            val editors = listOf<Pair<String, () -> Unit>>(
                "Mark up" to { visible("Mark up").performClick() },
                "Fill & Sign" to { visible("Fill & Sign").performClick() },
                "Edit PDF" to { visible("Edit").performClick() },
                "Edit existing content" to { menu("Edit existing content") },
                "Redact PDF" to { menu("Redact PDF") },
            )
            for ((title, start) in editors) {
                steps(title) {
                    start()
                    // The editor opens in the background, and the PDF has buttons with the same names.
                    compose.waitUntil(patience) { model.route !is Route.Detail }
                    visible(title).assertIsDisplayed()
                }
                onUi { model.pop() }
                visible("Page 5 of 6").assertIsDisplayed()
            }
        }
    }

    @Test fun everyEditorStartsOnThePageThatIsBeingRead() {
        val wrong = mutableListOf<String>()
        fromPageFive { name, start ->
            start()
            if (compose.onAllNodesWithText("Page 5 of 6").fetchSemanticsNodes().isEmpty()) wrong += name
        }
        assertTrue("These start on another page: $wrong", wrong.isEmpty())
    }

    @Test fun everyEditorCanGoStraightToAPage() {
        val wrong = mutableListOf<String>()
        fromPageFive { name, start ->
            start()
            compose.onNode(hasText("Page ", substring = true) and hasText(" of 6", substring = true)).performClick()
            compose.waitForIdle()
            if (compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isEmpty()) wrong += name
            else {
                compose.onNode(hasSetTextAction()).performTextInput("2")
                visible("Go").performClick()
                visible("Page 2 of 6").assertIsDisplayed()
            }
        }
        assertTrue("No way to a page number: $wrong", wrong.isEmpty())
    }

    @Test fun aSavedCopyOpensOnThePageThatWasChanged() {
        val source = stored(asset("irs_fw9.pdf"), 6)
        home {
            val session = open<Route.Markup> { markup(source) }.session
            onUi {
                session.page = 4
                session.change(listOf(PdfMarkup.Ink(4, listOf(PagePoint(.2f, .2f), PagePoint(.6f, .2f)), MarkupColor.BLUE)))
            }
            visible("Save marked-up copy").performClick()
            arrived<Route.Detail>()
            visible("Page 5 of 6").assertIsDisplayed()
        }
    }

    private fun SemanticsNodeInteraction.zoom() = fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        ?.substringBefore('%')?.toIntOrNull() ?: 100

    private fun SemanticsNodeInteraction.spread() = performTouchInput {
        pinch(Offset(width * .45f, height * .5f), Offset(width * .15f, height * .5f), Offset(width * .55f, height * .5f), Offset(width * .85f, height * .5f), 400)
    }

    @Test fun pinchingEnlargesThePageWithoutDrawing() {
        val source = stored(asset("irs_fw9.pdf"), 6)
        home {
            val markup = open<Route.Markup> { markup(source) }.session
            for (tool in listOf("Draw", "Highlight")) {
                visible(tool).performClick()
                described("Markup page 1").spread()
                compose.waitForIdle()
                assertTrue("$tool: ${described("Markup page 1").zoom()} %", described("Markup page 1").zoom() > 150)
                assertEquals("Two fingers leave a mark with $tool", 0, markup.marks.size)
            }
            // One finger still draws, and the line lands on the page where the finger was. The window shows the middle of the page.
            visible("Draw").performClick()
            val page = described("Markup page 1")
            val enlarged = page.zoom() / 100f
            page.performTouchInput { swipe(Offset(width * .4f, height * .5f), Offset(width * .6f, height * .5f), 300) }
            compose.waitForIdle()
            val ink = markup.marks.single() as PdfMarkup.Ink
            assertEquals(.5f - .1f / enlarged, ink.points.first().x, .01f)
            assertEquals(.5f + .1f / enlarged, ink.points.last().x, .01f)
            onUi { model.pop(); model.push(Route.RedactPdf(source)) }
            described("Redaction page 1").spread()
            compose.waitForIdle()
            assertTrue(described("Redaction page 1").zoom() > 150)
            assertEquals(0, (model.route as Route.RedactPdf).session.count)
        }
    }

    @Test fun textCanBeChangedOnAnEnlargedPage() {
        val source = stored(asset("irs_fw9.pdf"), 6)
        home {
            val content = open<Route.ContentEdit> { editContent(source) }.session
            visible("Tap an outlined line to change it.")
            described("Edit content page 1").spread()
            compose.waitForIdle()
            assertTrue(described("Edit content page 1").zoom() > 150)
            assertNull("Two fingers open a line", content.editing)
            onUi { model.pop() }
            open<Route.Edit> { edit(source) }
            described("Page 1 preview").spread()
            compose.waitForIdle()
            assertTrue(described("Page 1 preview").zoom() > 150)
        }
    }
}
