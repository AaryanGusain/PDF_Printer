package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MyFilesTest : WorkspaceTest() {
    private fun files(count: Int) = runBlocking {
        library.add(List(count) { makeTextPdf(work.resolve("$tag ${it + 10}.pdf")) })
    }

    private fun openFiles() {
        val model = model
        onUi { model.reloadSavedState(); model.tab = Tab.FILES }
        compose.waitUntil(patience) { model.libraryState.files.any { it.title.startsWith(tag) } }
    }

    /** The rows whose name can be read in full. */
    private fun readable() = compose.onAllNodesWithText(tag, substring = true).fetchSemanticsNodes()
        .count { it.boundsInRoot.height >= it.size.height - 1f && it.size.height > 0 }

    @Test fun sidewaysThereIsRoomForTheFiles() = home {
        files(12)
        openFiles()
        visible("$tag 10")
        turned {
            visible("Search files").assertIsDisplayed()
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
            compose.waitForIdle()
            assertTrue("${readable()} files can be seen", readable() >= 3)
        }
    }

    @Test fun sidewaysTheChosenFilesAndWhatToDoWithThemStayInView() = home {
        files(12)
        openFiles()
        visible("Select").performClick()
        turned {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
            compose.waitForIdle()
            assertTrue("${readable()} files can be seen", readable() >= 2)
            compose.onAllNodesWithText(tag, substring = true)[1].performClick()
            visible("1 selected").assertIsDisplayed()
            visible("Share").assertIsDisplayed()
        }
    }

    @Test fun sidewaysThereIsRoomForTheFilesToMerge() = home {
        val parts = List(9) { makeTextPdf(work.resolve("$tag ${it + 10}.pdf")) }
        onUi { model.push(Route.Merge(PdfMergeDraft(initial = parts))) }
        visible("Merge files")
        turned {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
            compose.waitForIdle()
            assertTrue("${readable()} files can be seen", readable() >= 3)
            visible("Merge files").assertIsDisplayed()
        }
    }

    @Test fun aNewFolderIsShownAlsoAfterASearch() = home {
        files(2)
        openFiles()
        compose.onNode(hasSetTextAction()).performTextInput("$tag 11")
        visible("New folder").performClick()
        compose.onAllNodesWithText("Folder name").onLast().performTextInput("$tag folder")
        visible("Create").performClick()
        try {
            visible("0 files").assertIsDisplayed()
            visible("$tag 10")
            compose.onNode(hasSetTextAction()).performTextInput("$tag 11")
            compose.waitUntil(patience) { compose.onAllNodesWithText("$tag 10").fetchSemanticsNodes().isEmpty() }
            described("Clear search").performClick()
            visible("$tag 10").assertIsDisplayed()
        } finally { runBlocking { library.snapshot().folders.filter { it.name.startsWith(tag) }.forEach { library.deleteFolder(it.id) } } }
    }
}
