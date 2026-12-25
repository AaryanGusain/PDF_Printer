package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** People find a tool by its name, so it needs one, and always the same. */
class ToolNamesTest : WorkspaceTest() {
    private fun openPdf(): OpenDocument {
        val document = stored(asset("irs_fw9.pdf"), 6)
        onUi { model.push(Route.Detail(document)) }
        described("PDF page 1")
        return document
    }

    @Test fun markingUpAndSigningAreWordsBelowThePage() = home {
        openPdf()
        visible("Mark up").assertIsDisplayed().performClick()
        arrived<Route.Markup>()
        onUi { model.pop() }
        visible("Fill & Sign").assertIsDisplayed().performClick()
        arrived<Route.Fill>()
    }

    /** Every entry leads to a screen that is called the same. */
    @Test fun aToolHasTheSameNameInTheMenuAndOnItsScreen() = home {
        val document = openPdf()
        for (tool in listOf("Protect with password", "Redact PDF", "Edit existing content", "PDF to Office", "Extract Pages", "Compress PDF")) {
            described("PDF actions").performClick()
            visible(tool).performScrollTo().performClick()
            compose.waitUntil("“$tool” opens", patience) { model.route !is Route.Detail }
            visible(tool).assertIsDisplayed()
            onUi { model.pop() }
            compose.waitForIdle()
        }
        assertEquals(document, (model.route as Route.Detail).document)
    }

    @Test fun aToolHasTheSameNameInTheToolsTab() = home {
        onUi { model.tab = Tab.TOOLS }
        for (tool in listOf("Web page", "PDF to Office", "PDF to Images", "Images to PDF")) {
            visible(tool).performScrollTo().performClick()
            compose.waitUntil("“$tool” opens", patience) { model.route != null }
            visible(tool).assertIsDisplayed()
            onUi { while (model.route != null) model.pop() }
            compose.waitForIdle()
        }
        onUi { model.push(Route.Sources(SourceMode.PRINT)) }
        visible("Web page").performScrollTo().performClick()
        arrived<Route.WebPrint>()
        visible("Web page").assertIsDisplayed()
    }

    @Test fun linksToHelpAreNotCalledSettings() = home {
        described("Help").performClick()
        visible("Support").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isEmpty())
    }
}
