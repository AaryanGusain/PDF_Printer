package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What is left of a file after it was deleted, and where it goes when it comes back. */
@RunWith(AndroidJUnit4::class)
class DeletedFilesTest : WorkspaceTest() {
    private fun files() = runBlocking { library.add(listOf("deleted", "kept").map { makeTextPdf(work.resolve("$tag $it.pdf")) }) }

    @Test fun deletingAFileForGoodAlsoDeletesTheCopyForReprinting() {
        val (deleted, kept) = files()
        val copies = File(app.filesDir, "print-history")
        val prefs = app.getSharedPreferences("print_history", 0)
        val before = prefs.getString("jobs", "[]")
        fun job(file: LibraryFile) = JSONObject().put("id", "$tag ${file.id}").put("systemId", tag).put("title", file.title).put("pages", 2).put("time", 1L)
            .put("status", 5).put("archived", true).put("sources", JSONArray(listOf(file.id)))
        fun copy(file: LibraryFile) = File(copies, "$tag ${file.id}/job.pdf")
        for (file in listOf(deleted, kept)) file.file.copyTo(copy(file))
        prefs.edit().putString("jobs", JSONArray(listOf(job(deleted), job(kept))).toString()).commit()
        try {
            home {
                runBlocking { library.trash(setOf(deleted.id)) }
                onUi { model.permanentlyDeleteFiles(setOf(deleted.id)) }
                compose.waitUntil("No copy of the deleted file is left", 10_000) { !copy(deleted).exists() }
                assertTrue("The other copy stays", copy(kept).isFile)
                val jobs = model.printHistory.associateBy { it.title }
                assertFalse("The job stays in the list, but cannot be printed again", jobs.getValue(deleted.title).archived)
                assertTrue(jobs.getValue(kept.title).archived)
                recreate()
                assertEquals(2, model.printHistory.count { it.title.startsWith(tag) })
            }
        } finally {
            prefs.edit().putString("jobs", before).commit()
            copies.listFiles().orEmpty().filter { it.name.startsWith(tag) }.forEach { it.deleteRecursively() }
        }
    }

    /** Pages with annotations are shown from a copy in the cache. It holds everything somebody wrote into a form. */
    @Test fun deletingAFileForGoodAlsoDeletesTheCopyItWasShownFrom() {
        fun copies() = File(app.cacheDir, "transfers").walkTopDown().filter { it.name == "render-preview.pdf" }.toList()
        val file = runBlocking { library.add(listOf(makeTextPdf(work.resolve("$tag form.pdf"), form = true))).single() }
        val marked = runBlocking { engine.saveMarkup(file.file, work.resolve("$tag marked.pdf"), listOf(PdfMarkup.Comment(0, PagePoint(.5f, .5f), "Private"))) }
        val stored = runBlocking { library.add(listOf(marked)).single() }
        engine.thumbnail(stored.file, 0, 600)
        assertTrue("The page was shown from a copy", copies().isNotEmpty())
        runBlocking { library.trash(setOf(stored.id)); library.emptyTrash(setOf(stored.id)) }
        assertEquals(emptyList<File>(), copies())
        // A page of another file is simply drawn again.
        assertTrue(engine.thumbnail(marked, 0, 600).width > 0)
    }

    @Test fun theAppSaysWhereARestoredFileWent() {
        val (first, second) = files()
        val folder = runBlocking { library.createFolder("$tag folder", setOf(first.id, second.id)) }
        try {
            home {
                fun restored(file: LibraryFile) { runBlocking { library.trash(setOf(file.id)) }; onUi { model.restoreFiles(setOf(file.id)) } }
                restored(first)
                visible("Restored to “${folder.name}”").assertIsDisplayed()
                runBlocking { library.trash(setOf(second.id)); library.deleteFolder(folder.id) }
                onUi { model.restoreFiles(setOf(second.id)) }
                visible("Restored to My Files").assertIsDisplayed()
            }
        } finally { runBlocking { library.deleteFolder(folder.id) } }
    }
}
