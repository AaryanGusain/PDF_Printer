package com.widgetpreneur.pdfprinter

import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Test fun peopleReadThatTheirFilesAreOnlyOnThisPhone() = home {
        files(2)
        openFiles()
        visible("These files are only on this phone, not in the cloud. If the app is removed or the phone is lost, they are gone.").assertIsDisplayed()
        visible("Save all to a folder").assertIsDisplayed()
        planEnds()
        visible("See plans")
        visible("Save all to a folder").assertIsDisplayed()
    }

    private val shell get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    /** Runs without a shell in between, so a space always starts the next word. */
    private fun run(command: String) = ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    /** Taps a button of Android itself, which stands outside of the app. */
    private fun tapInAndroid(label: String) {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            node == null -> null
            node.isEnabled && node.isClickable && node.text?.toString().equals(label, ignoreCase = true) -> node
            else -> (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
        }
        compose.waitUntil(patience) { find(shell.rootInActiveWindow)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
    }

    @Test fun everythingInMyFilesCanBeSavedToAFolder() = home {
        val first = files(3).first()
        val folder = runBlocking { library.createFolder("$tag Taxes", setOf(first.id)) }
        run("mkdir -p /sdcard/Documents")
        val before = run("ls /sdcard/Documents").lines().toSet()
        fun copies() = run("ls /sdcard/Documents").lines().filter { it !in before && it.startsWith("PDF Printer") }
        try {
            openFiles()
            val all = model.libraryState.files
            visible("Save all to a folder").performClick()
            tapInAndroid("Use this folder")
            tapInAndroid("Allow")
            visible("${all.size} files saved to “PDF Printer", substring = true)
            val place = "/sdcard/Documents/" + copies().single().replace(" ", "?")
            val saved = run("find /sdcard/Documents -type f -path $place/*").lines().filter(String::isNotBlank)
            assertEquals(saved.toString(), all.size, saved.size)
            assertTrue(saved.toString(), saved.any { "/$tag Taxes/${first.file.name}" in it })
            assertEquals("The copies are complete", all.sumOf { it.file.length() },
                run("find /sdcard/Documents -type f -path $place/* -printf %s\\n").lines().filter(String::isNotBlank).sumOf(String::toLong))

            onUi { model.saveAllFiles(DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Documents/Nowhere")) }
            visible("Couldn’t save your files there. Choose another folder and try again.").assertIsDisplayed()
            visible("OK").performClick()
        } finally {
            copies().forEach { run("find /sdcard/Documents -path /sdcard/Documents/${it.replace(" ", "?")}* -delete") }
            runBlocking { library.deleteFolder(folder.id) }
        }
        assertEquals("The test leaves nothing behind", emptyList<String>(), copies())
    }
}
