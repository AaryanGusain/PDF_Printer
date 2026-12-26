package com.widgetpreneur.pdfprinter

import android.provider.MediaStore
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Pages of a PDF that are saved as pictures. */
class PageExportTest : WorkspaceTest() {
    private val title = "Report ${System.nanoTime()}"

    @After fun leaveNoFolder() = runBlocking {
        library.snapshot().folders.filter { it.name.startsWith(title) }.forEach { library.deleteFolder(it.id) }
        app.contentResolver.delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?", arrayOf("$title%"))
        Unit
    }

    private fun export(pages: Int): Route.Exported {
        val file = work.resolve("$title.pdf")
        PDDocument().use { pdf -> repeat(pages) { pdf.addPage(PDPage(PDRectangle.A6)) }; pdf.save(file) }
        val item = runBlocking { library.add(listOf(file)).single() }
        return open { useSaved(listOf(item), SourceMode.PDF_TO_IMAGES) }
    }

    @Test fun thePagesOfAFileLieInOneFolder() = home {
        val pictures = export(12).files
        assertEquals(12, pictures.size)
        val state = runBlocking { library.snapshot() }
        val folder = state.folders.singleOrNull { it.name == title }
        assertNotNull("A folder is named after the file", folder)
        assertEquals(setOf(folder!!.id), pictures.map { state.placement(it.id).folderId }.toSet())

        onUi { model.pop(); model.push(Route.ConversionHistory) }
        visible("12 pictures")
        compose.onAllNodesWithText("$title - page", substring = true).assertCountEquals(0)
        visible(title).performClick()
        assertEquals(pictures.map { it.id }, arrived<Route.Exported>().files.map { it.id })
    }

    @Test fun aFolderOfThatNameIsLeftAlone() = home {
        val before = runBlocking { library.createFolder(title) }
        val state = export(2).let { runBlocking { library.snapshot() } }
        assertEquals(listOf(title, "$title (2)"), state.folders.map { it.name }.filter { it.startsWith(title) })
        assertTrue(state.files.none { state.placement(it.id).folderId == before.id })
    }

    @Test fun onePageNeedsNoFolder() = home {
        val picture = export(1).files.single()
        val state = runBlocking { library.snapshot() }
        assertEquals(null, state.placement(picture.id).folderId)
        assertTrue(state.folders.none { it.name.startsWith(title) })
    }

    private fun seenProgress(work: () -> Unit): Set<Progress> {
        val seen = ConcurrentHashMap.newKeySet<Progress>()
        var watching = true
        val watcher = thread { while (watching) { model.progress?.let(seen::add); Thread.sleep(1) } }
        try { work() } finally { watching = false; watcher.join() }
        return seen
    }

    @Test fun theCountIsShownWhileThePagesAreSaved() = home {
        val seen = seenProgress { export(25) }
        assertTrue("Seen: $seen", seen.any { it.unit == "Page" && it.done in 1..25 && it.all == 25 })
    }

    @Test fun theCountIsShownWhileAWordFileIsMade() = home {
        val document = stored(asset("irs_fw9.pdf"), 6)
        val seen = seenProgress { open<Route.EditableResult> { exportEditable(document, ExportFormat.WORD) } }
        assertTrue("Seen: $seen", seen.any { it.unit == "Page" && it.all == 6 })
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun thePicturesCanBeSavedToTheGallery() = home {
        export(3)
        visible("Save to gallery").performClick()
        visible("3 pictures saved to your gallery, in “$title”")
        val columns = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.SIZE)
        app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, "${columns[0]} LIKE ?", arrayOf("$title%"), columns[0])!!.use { rows ->
            assertEquals(3, rows.count)
            while (rows.moveToNext()) {
                assertEquals("$title - page 0${rows.position + 1}.jpg", rows.getString(0))
                assertEquals("Pictures/$title/", rows.getString(1))
                assertEquals("It is not hidden", 0, rows.getInt(2))
                assertTrue("It is not empty", rows.getLong(3) > 1_000)
            }
        }
    }
}
