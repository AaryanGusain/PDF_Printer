package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What someone sees who has just installed the app or has no plan. */
@RunWith(AndroidJUnit4::class)
class EntryTest : WorkspaceTest() {
    private val prices = "START 3-DAY FREE TRIAL"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { String(it.readBytes()).trim() }

    private fun shown(text: String, substring: Boolean = false) = compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty()

    /** All texts on the screen, one after the other. */
    private fun texts() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    /** Counts how often the app opens Android’s page for printers. It really opens, because that takes a moment, in which more taps can follow. */
    private fun printerPages(steps: () -> Unit): Int {
        val opened = java.util.concurrent.atomic.AtomicInteger()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Settings.ACTION_PRINT_SETTINGS) opened.incrementAndGet()
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        try { steps() } finally { instrumentation.removeMonitor(monitor) }
        return opened.get()
    }

    /** Two taps on one place, so close together that the second one was not meant for what the first one opened. */
    private fun doubleTap(place: Offset) {
        compose.mainClock.autoAdvance = false
        try {
            compose.onRoot().performTouchInput { click(place) }
            compose.mainClock.advanceTimeBy(80)
            compose.onRoot().performTouchInput { click(place) }
            compose.mainClock.advanceTimeBy(1_500)
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.middle() = fetchSemanticsNode().boundsInRoot.center

    // The introduction

    @Test fun theIntroductionIsReadInHalfAMinute() = withoutPlan(introduced = false) {
        var pages = 0
        var words = 0
        visible("CONTINUE")
        while (!shown(prices)) {
            pages++
            words += texts().sumOf { text -> text.split(Regex("\\s+")).count { word -> word.any(Char::isLetterOrDigit) } }
            visible("CONTINUE").performClick()
            compose.waitForIdle()
            assertTrue("The introduction ends", pages < 10)
        }
        // 200 words a minute, and a second for every tap
        val seconds = words * 60 / 200 + pages
        assertTrue("$pages pages with $words words take $seconds seconds", pages <= 3 && seconds <= 30)
    }

    @Test fun everyPageOfTheIntroductionCanBeSkipped() {
        var page = 0
        var last = false
        while (!last) {
            withoutPlan(introduced = false) {
                repeat(page) { visible("CONTINUE").performClick(); compose.waitForIdle() }
                compose.onNodeWithText("Skip").assertIsDisplayed().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
                visible(prices).assertIsEnabled()
            }
            page++
            withoutPlan(introduced = false) {
                repeat(page) { visible("CONTINUE").performClick(); compose.waitForIdle() }
                last = shown(prices)
            }
        }
        assertTrue("Skipped from $page pages", page >= 2)
    }

    @Test fun aDoubleTapMovesOnePageOnly() {
        fun page() = texts().filter { '\n' in it }.joinToString()
        val single = mutableListOf<String>()
        withoutPlan(introduced = false) {
            visible("CONTINUE")
            while (!shown(prices)) { single += page(); visible("CONTINUE").performClick(); compose.waitForIdle() }
            single += page()
        }
        val opened = printerPages {
            withoutPlan(introduced = false) {
                visible("CONTINUE")
                for (next in single.drop(1)) {
                    doubleTap(visible("CONTINUE").middle())
                    // The page of the printers may already know more than that it is searching.
                    if (next != single[single.lastIndex - 1]) assertEquals("After a double tap", next, page()) else visible("PRINTERS ON YOUR NETWORK").assertIsDisplayed()
                }
                assertTrue(shown(prices))
            }
        }
        assertEquals("The second tap opens Android’s settings", 0, opened)
    }

    // The page with the prices

    @Test fun aDoubleTapOpensThePrinterSettingsOnce() = withoutPlan {
        tapTwice(visible("Check printer setup").middle())
        val opened = printerPages {
            visible("Android printing settings").performTouchInput { doubleClick() }
            Thread.sleep(1_500)
        }
        assertEquals(1, opened)
        shell("input keyevent KEYCODE_BACK")
        visible("Close").performClick()
        compose.waitUntil(10_000) { runCatching { shown(prices) }.getOrDefault(false) }
    }

    @Test fun purchasesCanBeRestoredWithoutScrolling() {
        shell("wm size 1080x2340")
        shell("wm density 450")
        Thread.sleep(1_500)
        try {
            withoutPlan {
                visible(prices).assertIsDisplayed()
                val restore = compose.onNodeWithText("Restore purchases").assertIsEnabled().fetchSemanticsNode()
                assertEquals("Restore purchases is in sight in full", restore.size.height.toFloat(), restore.boundsInRoot.height, 1f)
                visible("Restore purchases").performClick()
                visible("Scan document").assertIsDisplayed()
            }
        } finally {
            shell("wm size reset")
            shell("wm density reset")
            Thread.sleep(1_500)
        }
    }

    @Test fun reviewAccessIsOpenedByHoldingTheTitle() = withoutPlan {
        visible(prices)
        assertFalse("Customers see Review access", shown("Review access"))
        val title = compose.onNodeWithText("PRINT. SCAN.\nGET IT DONE.")
        title.performClick()
        compose.waitForIdle()
        assertFalse("A short tap opens it", shown("Reviewer code"))
        title.performTouchInput { longClick() }
        visible("Reviewer code").assertIsDisplayed()
        visible("Review access").assertIsDisplayed()
    }

    // A file that was opened with the app

    private fun shared(file: File, action: String = Intent.ACTION_VIEW): Intent {
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
        return Intent(app, MainActivity::class.java).setAction(action).setDataAndType(uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("Test share", uri) }
    }

    @Test fun thePricePageNamesTheFileThatWaits() {
        val file = makeTextPdf(work.resolve("$tag.pdf"))
        withoutPlan(intent = shared(file)) {
            visible(prices)
            visible("$tag.pdf is ready to open", substring = true).assertIsDisplayed()
            visible(prices).performClick()
            visible(tag).assertIsDisplayed()
            visible("Page 1 of 2").assertIsDisplayed()
        }
    }

    @Test fun aRestoredPlanOpensTheFileThatWaits() {
        val file = makeTextPdf(work.resolve("$tag.pdf"))
        withoutPlan(intent = shared(file)) {
            visible("$tag.pdf is ready to open", substring = true).assertIsDisplayed()
            visible("Restore purchases").performClick()
            visible(tag).assertIsDisplayed()
            visible("Page 1 of 2").assertIsDisplayed()
        }
    }

    @Test fun myFilesNamesTheFileThatWaits() {
        val file = makeTextPdf(work.resolve("$tag.pdf"))
        withoutPlan(intent = shared(file)) {
            visible("Open My Files").performClick()
            visible("$tag.pdf is ready to open", substring = true).assertIsDisplayed()
            visible("See plans").performClick()
            visible(prices).performClick()
            visible("Page 1 of 2").assertIsDisplayed()
        }
    }

    // My Files without a plan

    @Test fun myFilesSaysWhyThereIsNothingToDo() {
        val present = runBlocking { library.files().map { it.id }.toSet() }
        runBlocking { library.trash(present) }
        try {
            withoutPlan {
                visible("Open My Files").performClick()
                visible("tools need a plan", substring = true).assertIsDisplayed()
                visible("saved earlier stay here", substring = true).assertIsDisplayed()
                assertFalse("A folder has no use yet", shown("New folder"))
                assertEquals("One way to the plans", 1, compose.onAllNodesWithText("See plans").fetchSemanticsNodes().size)
                visible("See plans").assertHasClickAction().performClick()
                visible(prices).assertIsDisplayed()
            }
        } finally { runBlocking { library.restore(present) } }
    }

    @Test fun savedFilesCanStillBePutIntoFoldersWithoutAPlan() {
        stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        withoutPlan {
            visible("Open My Files").performClick()
            visible(tag).assertIsDisplayed()
            visible("New folder").assertIsDisplayed()
        }
    }

    // Names

    /** Types a name into the window that is open. The old name must not be left in front of it or behind it. */
    private fun typeName(name: String) {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).assertIsFocused().performTextInput(name)
        compose.onNodeWithText("Save").performClick()
        visible(name).assertIsDisplayed()
    }

    @Test fun aNewNameReplacesTheOldOne() {
        stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        val folder = runBlocking { library.createFolder("$tag folder") }
        try {
            home {
                visible("My Files").performClick()
                described("Actions for $tag").performClick()
                visible("Rename").performClick()
                typeName("Biology notes $tag")
                described("Actions for folder $tag folder").performClick()
                visible("Rename folder").performClick()
                typeName("School $tag")
                compose.onNodeWithText("$tag folder").assertDoesNotExist()
            }
        } finally { runBlocking { library.deleteFolder(folder.id) } }
    }
}
