package com.widgetpreneur.pdfprinter

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.print.PrintJobInfo
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Things that are small on their own. */
class SmallThingsTest : WorkspaceTest() {
    private fun startColor(night: Int): Int {
        val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { uiMode = night or Configuration.UI_MODE_TYPE_NORMAL })
        val color = TypedValue()
        ContextThemeWrapper(context, R.style.Theme_PDFPrinter).theme.resolveAttribute(android.R.attr.windowBackground, color, true)
        return color.data
    }

    @Test fun theFirstWindowIsDarkInTheDark() {
        assertTrue(Color.luminance(startColor(Configuration.UI_MODE_NIGHT_YES)) < .05f)
        assertTrue(Color.luminance(startColor(Configuration.UI_MODE_NIGHT_NO)) > .8f)
    }

    @Test fun aPhotoCanBeOpenedWithTheApp() {
        val photo = work.resolve("$tag.png").also { file -> file.outputStream().use { android.graphics.Bitmap.createBitmap(300, 200, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(app, app.packageName + ".files", photo), "image/png")
            .setPackage(app.packageName).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(MainActivity::class.java.name, open.resolveActivity(app.packageManager)?.className)
        launched(open) { described("Image preview").assertIsDisplayed() }
    }

    @Test fun deletedFilesAreKeptForThirtyDays() {
        val day = 24 * 60 * 60 * 1000L
        val file = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        try { keptForThirtyDays(file, day) } finally { runBlocking { library.delete(checkNotNull(file.id)) } }
    }

    private fun keptForThirtyDays(file: OpenDocument, day: Long) {
        fun there() = runBlocking { library.snapshot().recentlyDeleted.any { it.id == file.id } }
        runBlocking { library.trash(setOf(checkNotNull(file.id))) }
        val now = System.currentTimeMillis()
        // Only this test’s file may go, whatever else lies in Recently Deleted.
        val others = runBlocking { library.snapshot().recentlyDeleted.size }
        assertEquals("Nothing else is there that could be lost", 1, others)
        runBlocking { library.deleteExpired(since = 0, now = now + 29 * day) }
        assertTrue("After 29 days", there())
        runBlocking { library.deleteExpired(since = now + 10 * day, now = now + 31 * day) }
        assertTrue("The app has said it for 21 days only", there())
        home {
            visible("My Files").performClick()
            visible("Recently Deleted").performScrollTo().performClick()
            visible("Files are deleted for good after 30 days.").assertIsDisplayed()
        }
        runBlocking { library.deleteExpired(since = 0, now = now + 31 * day) }
        assertTrue("After 31 days", !there() && !file.file.exists())
    }

    @Test fun sizesDatesAndCountsAreWrittenOneWay() {
        val table = stored(work.resolve("$tag.csv").also { it.writeText("Name,Total\nRiley,20\n") }, 1)
        val paper = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        val store = PrintHistoryStore(app)
        val before = store.load()
        val now = System.currentTimeMillis()
        store.save(listOf(PrintHistoryEntry(tag, tag, "Invoice", 1, now, PrintJobInfo.STATE_COMPLETED)))
        try {
            home {
                open<Route.EditableResult> { open(runBlocking { library.files() }.first { it.id == table.id }) }
                visible("CSV · 20 B").assertIsDisplayed()
                onUi { model.pop(); model.push(Route.PrintHistory) }
                visible(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(now)), substring = true).assertIsDisplayed()
                onUi { model.pop() }
                open<Route.Detail> { open(runBlocking { library.files() }.first { it.id == paper.id }) }
                described("Find in PDF").performClick()
                type("Revenue")
                visible("1 of 1 match").assertIsDisplayed()
            }
        } finally { store.save(before) }
    }

    @Test fun theChosenOptionHasATick() {
        val photo = work.resolve("$tag.png").also { file -> file.outputStream().use { android.graphics.Bitmap.createBitmap(300, 200, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        home {
            onUi { model.push(Route.ImageOrder(ImagePdfDraft(listOf(ImageInput(photo, tag)), SourceMode.IMAGES_TO_PDF, null, null))) }
            visible("PDF settings").performScrollTo().performClick()
            // The tick makes the chip wider.
            fun width() = compose.onNodeWithText("Smaller file").fetchSemanticsNode().boundsInRoot.width
            val plain = width()
            compose.onNodeWithText("Smaller file").performScrollTo().performClick()
            compose.waitForIdle()
            assertTrue("${width()} after $plain", width() > plain + 10)
        }
    }
}
