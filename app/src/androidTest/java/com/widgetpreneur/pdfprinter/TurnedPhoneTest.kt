package com.widgetpreneur.pdfprinter

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What people chose, typed or opened is still there after the phone was turned. */
@RunWith(AndroidJUnit4::class)
class TurnedPhoneTest : WorkspaceTest() {
    private fun photo(name: String, color: Int): File = work.resolve("$name.png").also { file ->
        val picture = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
    }

    private fun pdf() = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)

    /** Buttons of a window come after the ones with the same name behind it. */
    private fun button(label: String) = compose.onAllNodesWithText(label).onLast()

    @Test fun selectedFilesStaySelected() {
        runBlocking { library.add(listOf(photo("$tag a", Color.RED), photo("$tag b", Color.BLUE))) }
        home {
            visible("My Files").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(tag)
            visible("Select").performClick()
            visible("$tag a").performClick()
            recreate()
            visible("1 selected").assertIsDisplayed()
            visible("$tag b").performClick()
            visible("2 selected").assertIsDisplayed()
            visible("Move").performClick()
            recreate()
            visible("My Files root").assertIsDisplayed()
            visible("Create folder and move").performClick()
            compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("$tag folder")
            recreate()
            visible("$tag folder").assertIsDisplayed()
            visible("Create and move").performClick()
            compose.waitUntil(20_000) { model.libraryState.folders.any { it.name == "$tag folder" } }
            val state = model.libraryState
            val folder = state.folders.single { it.name == "$tag folder" }
            assertEquals(2, state.files.count { state.placement(it.id).folderId == folder.id })
            onUi { model.removeFolder(folder) }
        }
    }

    @Test fun aHalfTypedNameStays() {
        val file = pdf()
        home {
            visible("My Files").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(tag)
            compose.waitForIdle()
            described("Actions for $tag").performClick()
            visible("Rename").performClick()
            visible("File name").assertIsDisplayed()
            compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("$tag lease")
            recreate()
            visible("$tag lease").assertIsDisplayed()
            visible("Save").performClick()
            compose.waitUntil(20_000) { model.libraryState.files.any { it.id == file.id && it.title == "$tag lease" } }
        }
    }

    @Test fun savedFilesKeepTheOrderInWhichTheyWereChosen() {
        val files = runBlocking { library.add(listOf(photo("$tag a", Color.RED), photo("$tag b", Color.BLUE))) }
        home {
            onUi { model.push(Route.SavedSource(SourceMode.PRINT_PHOTOS)) }
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("$tag b.png"))
            visible("$tag b.png").performClick()
            recreate()
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("$tag a.png"))
            visible("$tag a.png").performClick()
            visible("Prepare print").performClick()
            assertEquals(listOf("$tag b.png", "$tag a.png"), arrived<Route.PreparePrint>().setup.sources.map { it.name })
            assertEquals(2, files.size)
        }
    }

    @Test fun theChosenExportFormatStays() {
        val file = pdf()
        home {
            onUi { model.push(Route.EditableFormats(file)) }
            visible(ExportFormat.TEXT.label).performClick()
            recreate()
            visible("Export TXT").assertIsDisplayed()
        }
    }

    @Test fun printOptionsStayOpenWithWhatWasChosen() {
        val file = pdf()
        home {
            val setup = PrintSetup(listOf(file.file), 2, tag)
            onUi { model.push(Route.PreparePrint(setup)) }
            visible("Print options").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("2")
            visible("A4").performScrollTo().performClick()
            recreate()
            compose.onNode(hasSetTextAction()).assertTextContains("2")
            visible("A4").performScrollTo().assertIsSelected()
            assertNull("Nothing counts before Apply", setup.options.paper)
            visible("Apply").performClick()
            assertEquals(PdfPaper.A4, setup.options.paper)
            assertEquals("2", setup.range)
            compose.onNodeWithText("Apply").assertDoesNotExist()
            visible("Print options").performClick()
            visible("Letter", substring = true).performScrollTo().performClick()
            visible("Cancel").performClick()
            recreate()
            compose.onNodeWithText("Apply").assertDoesNotExist()
            assertEquals(PdfPaper.A4, setup.options.paper)
        }
    }

    @Test fun photoAdjustmentsStayOpenWithWhatWasChosen() {
        val photo = photo("$tag a", Color.RED)
        home {
            val setup = PrintSetup(listOf(photo), 1, tag)
            onUi { model.push(Route.PreparePrint(setup)) }
            visible("Adjust photo").performClick()
            visible("Rotate 90°").performScrollTo().performClick()
            visible(PhotoTone.entries.last().label).performScrollTo().performClick()
            recreate()
            visible(PhotoTone.entries.last().label).performScrollTo().assertIsSelected()
            visible("Apply").performClick()
            assertEquals(90f, setup.photoList.single().settings.angle)
            assertEquals(PhotoTone.entries.last(), setup.photoList.single().settings.tone)
        }
    }

    @Test fun halfTypedPasswordsStayInMemoryOnly() {
        val file = pdf()
        home {
            onUi { model.push(Route.ProtectPdf(file)) }
            compose.onNode(hasSetTextAction() and hasText("New password")).performTextInput("orange boat 7")
            compose.onNode(hasSetTextAction() and hasText("Confirm password")).performTextInput("orange boat 7")
            recreate()
            compose.onAllNodesWithContentDescription("Show password").onFirst().performClick()
            visible("orange boat 7").assertIsDisplayed()
            visible("Save protected copy").assertIsEnabled()
            onUi { model.pop() }

            onUi { model.push(Route.UnlockPdf(LibraryFile(checkNotNull(file.id), file.file, FileKind.PDF))) }
            compose.onNode(hasSetTextAction()).performTextInput("green lamp 4")
            recreate()
            described("Show password").performClick()
            visible("green lamp 4").assertIsDisplayed()

            // Turning the phone also stores the open screens. That may never include a password.
            val stored = app.filesDir.resolve("screens").walk().filter { it.isFile }.toList()
            assertTrue(stored.isNotEmpty())
            for (screens in stored) {
                val content = screens.readText()
                assertFalse("green lamp" in content || "orange boat" in content)
            }
        }
    }

    @Test fun markupKeepsItsToolColourAndList() {
        val file = pdf()
        home {
            open<Route.Markup> { markup(file) }
            visible("Draw").performClick()
            compose.onNode(hasContentDescription(MarkupColor.BLUE.label + " ink")).performClick()
            described("View comments").performClick()
            recreate()
            visible("Done").performClick()
            visible("Drag your finger to draw.").assertIsDisplayed()
            compose.onNode(hasContentDescription(MarkupColor.BLUE.label + " ink")).assertIsSelected()
        }
    }

    @Test fun aHalfTypedPrinterAddressStays() {
        home {
            onUi { model.push(Route.NetworkDevices) }
            visible("Add by address").performClick()
            visible(NetworkDeviceKind.SCANNER.label).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("http://192.168.1.20/eSCL")
            recreate()
            visible("http://192.168.1.20/eSCL").assertIsDisplayed()
            visible(NetworkDeviceKind.SCANNER.label).assertIsSelected()
        }
    }

    /** The camera is a page of Google Play services, which may answer after the window that asked is gone. */
    @Test fun theCameraOpensAlsoWhenThePhoneIsTurnedAtOnce() = home {
        fun inFront(): Boolean {
            var state = Lifecycle.State.RESUMED
            onActivity { state = (it as ComponentActivity).lifecycle.currentState }
            return state == Lifecycle.State.RESUMED
        }
        fun closeCamera() = compose.waitUntil("The camera is closed", 20_000) {
            if (!inFront()) InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            Thread.sleep(1_000)
            inFront()
        }
        visible("Scan document").performClick()
        compose.waitUntil(patience) { !inFront() || model.scannerMessage != null }
        assumeTrue("This phone has the scanner of Google Play services", model.scannerMessage == null)
        closeCamera()

        val open = checkNotNull(visible("Open camera").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        // The turn is under way when the tap arrives, so the answer always finds the window closed that asked for it.
        onActivity { it.recreate(); open() }
        try {
            compose.waitUntil("The camera is open", 15_000) { !inFront() || model.scannerMessage != null }
            assertNull(model.scannerMessage)
        } finally { closeCamera() }
    }
}
