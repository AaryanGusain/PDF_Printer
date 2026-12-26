package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The subscription ends in the middle of something. The work waits until there is a plan again. */
@RunWith(AndroidJUnit4::class)
class EndedPlanTest : WorkspaceTest() {
    /** A form with one answer in it that was not saved. */
    private fun halfFilledForm(): OpenDocument {
        val document = stored(makeTextPdf(work.resolve("$tag.pdf"), form = true), 2)
        onUi { model.push(Route.Fill(document, runBlocking { engine.readFill(document.file) })) }
        visible("Form fields").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Riley Parker")
        visible("Apply fields").performClick()
        visible("1 updated").assertIsDisplayed()
        onUi { model.reloadSavedState() }
        compose.waitUntil(patience) { model.items.any { it.id == document.id } }
        return document
    }

    private val notice get() = "Your unfinished work on “$tag” is kept"

    private fun answers() = (model.route as? Route.Fill)?.session?.values?.values.orEmpty()

    @Test fun aHalfFilledFormWaitsWhileMyFilesIsOpen() = home {
        halfFilledForm()
        planEnds()
        visible("Open My Files").performClick()
        // Reading the same file, and closing it again, has nothing to do with the form.
        visible(tag).performClick()
        visible("Page 1 of 2").assertIsDisplayed()
        described("Back").performClick()
        visible("See plans").performClick()
        visible("Restore purchases").performClick()
        visible("1 updated").assertIsDisplayed()
        assertTrue("Riley Parker" in answers())
    }

    @Test fun bothPagesSayThatTheWorkIsKept() = home {
        halfFilledForm()
        planEnds()
        visible(notice, substring = true).performScrollTo().assertIsDisplayed()
        visible("Open My Files").performClick()
        visible(notice, substring = true).assertIsDisplayed()
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun itAlsoWaitsWhenAndroidRemovesTheAppFromMemory() = home {
        halfFilledForm()
        planEnds()
        visible("Open My Files").performClick()
        visible("See plans").assertIsDisplayed()
        removeFromMemory()
        visible("See plans").performClick()
        visible("Restore purchases").performClick()
        visible("1 updated").assertIsDisplayed()
        assertTrue("Riley Parker" in answers())
    }

    @Test fun aScanThatArrivesLateDoesNotReplaceIt() {
        val pages = makeTextPdf(work.resolve("$tag scan.pdf"))
        home {
            halfFilledForm()
            planEnds()
            val before = newFiles().size
            onUi { model.acceptScan(FileProvider.getUriForFile(app, app.packageName + ".files", pages)) }
            compose.waitUntil(patience) { newFiles().size == before + 1 && model.route is Route.Detail }
            described("Back").performClick()
            visible("See plans").performClick()
            visible("Restore purchases").performClick()
            visible("1 updated").assertIsDisplayed()
            assertTrue("Riley Parker" in answers())
        }
    }

    @Test fun aFileWithUnfinishedWorkKeepsItsPlace() = home {
        val document = halfFilledForm()
        planEnds()
        visible("Open My Files").performClick()
        described("Actions for $tag").performClick()
        visible("Rename").performClick()
        visible("File name").assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("$tag new")
        visible("Save").performClick()
        visible("is part of your unfinished work", substring = true).assertIsDisplayed()
        visible("OK").performClick()
        assertTrue(document.file.isFile)
        visible("See plans").performClick()
        visible("Restore purchases").performClick()
        visible("1 updated").assertIsDisplayed()
        // With a plan and the form closed, the name can be changed again.
        onUi { model.pop() }
        onUi { model.rename(model.items.first { it.id == document.id }, "$tag new") }
        compose.waitUntil(patience) { model.items.first { it.id == document.id }.title == "$tag new" }
    }

    @Test fun whoeverDoesNotReturnCanDiscardIt() = home {
        val document = halfFilledForm()
        planEnds()
        visible("Open My Files").performClick()
        visible("Discard unfinished work").performClick()
        visible("Keep it").performClick()
        visible(notice, substring = true).assertIsDisplayed()
        visible("Discard unfinished work").performClick()
        visible("Discard changes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(notice, substring = true).assertDoesNotExist()
        assertTrue("Only the changes are gone", document.file.isFile)
        onUi { model.rename(model.items.first { it.id == document.id }, "$tag new") }
        compose.waitUntil(patience) { model.items.first { it.id == document.id }.title == "$tag new" }
    }

    @Test fun leavingThePricePageDoesNotEndTheWork() {
        // Opened from another app. There, Android would close the window for good on Back.
        val opened = makeTextPdf(work.resolve("$tag.pdf"), form = true)
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(app, app.packageName + ".files", opened), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launched(intent) { activity ->
            visible("Page 1 of 2").assertIsDisplayed()
            val document = (model.route as Route.Detail).document
            onUi { model.push(Route.Fill(document, runBlocking { engine.readFill(document.file) })) }
            onUi { (model.route as Route.Fill).session.values = (model.route as Route.Fill).session.values.mapValues { "Riley Parker" } }
            planEnds()
            visible("Open My Files").assertIsDisplayed()
            back(activity)
            assertFalse("The window stays in the background", activity().isFinishing)
        }
    }

    private fun back(activity: () -> Activity) = onUi { (activity() as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
}
