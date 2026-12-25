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

    // The page with the prices

    // A file that was opened with the app

    private fun shared(file: File, action: String = Intent.ACTION_VIEW): Intent {
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
        return Intent(app, MainActivity::class.java).setAction(action).setDataAndType(uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("Test share", uri) }
    }

    // My Files without a plan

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
