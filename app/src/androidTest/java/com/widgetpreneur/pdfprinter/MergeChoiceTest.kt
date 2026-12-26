package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which files get into the list of Merge PDFs. */
class MergeChoiceTest : WorkspaceTest() {
    private fun choose(names: List<String>) {
        val uris = names.map { FileProvider.getUriForFile(app, app.packageName + ".files", work.resolve(it)) }
        onUi { model.pendingMode = SourceMode.MERGE; model.consumeUris(uris) }
    }

    @Test fun oneProtectedFileDoesNotKeepOutTheOthers() {
        for (name in listOf("One", "Two", "Plain")) makeTextPdf(work.resolve("$name.pdf"))
        for (name in listOf("Secret", "Hidden")) runBlocking { engine.saveProtectedCopy(work.resolve("Plain.pdf"), work.resolve("$name.pdf"), "sample-password") }
        home {
            val draft = open<Route.Merge> { chooseTool(SourceMode.MERGE) }.draft
            choose(listOf("One.pdf", "Secret.pdf", "Two.pdf"))
            visible("“Secret” is protected", substring = true).assertIsDisplayed()
            visible("The other 2 PDFs were added.", substring = true).assertIsDisplayed()
            visible("OK").performClick()
            assertEquals(listOf("One.pdf", "Two.pdf"), draft.files.map { it.name })
            choose(listOf("Secret.pdf", "Hidden.pdf"))
            visible("“Secret”, “Hidden” are protected", substring = true).assertIsDisplayed()
            compose.waitForIdle()
            assertEquals(0, compose.onAllNodesWithText("added", substring = true).fetchSemanticsNodes().size)
            visible("OK").performClick()
            assertEquals(2, draft.files.size)
        }
    }

    @Test fun theSameFileCanBeAddedTwice() {
        val form = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        home {
            val draft = open<Route.Merge> { chooseTool(SourceMode.MERGE) }.draft
            val item = runBlocking { library.files() }.first { it.id == form.id }
            repeat(2) { onUi { model.useSaved(listOf(item), SourceMode.MERGE) } }
            assertEquals(2, draft.files.size)
            onUi { model.merge(draft) }
            assertEquals(4, arrived<Route.Detail>().document.pages)
        }
    }
}
