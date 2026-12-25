package com.widgetpreneur.pdfprinter

import android.provider.ContactsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** When something fails, people have to know whether to free some space or to look for another file. */
@RunWith(AndroidJUnit4::class)
class FailureTextTest : WorkspaceTest() {
    private fun uri(file: File) = FileProvider.getUriForFile(app, app.packageName + ".files", file)

    @Test fun aFullPhoneIsNamedAsTheReasonAndTheWorkStaysOpen() {
        home {
            val document = stored(makeTextPdf(work.resolve("$tag.pdf"), form = true), 2)
            val session = open<Route.Fill> { fill(document) }.session
            onUi { session.values += ("Name" to "Riley Parker") }
            onFullPhone { assertEquals(FULL, says { saveFill(document, session) }) }
            assertSame(session, (model.route as Route.Fill).session)
            visible("OK").performClick()
            visible("Save filled copy").performClick()
            assertTrue("Riley Parker" in read(arrived<Route.Detail>().document.file))
        }
    }

    @Test fun aConversionThatDoesNotFitIsNotCalledADamagedFile() {
        val table = work.resolve("$tag.csv").apply { writeText((1..4000).joinToString("\n") { "Line $it,Harbour ${it * 7},${it * 31}" }) }
        home {
            val source = runBlocking { library.add(listOf(table)).single() }
            onFullPhone { assertEquals(FULL, says { officeToPdf(source, tag) }) }
        }
    }

    /** Android’s own PDF writer says nothing when it runs out of room, and leaves a cut-off file. */
    @Test fun aFileThatWasCutOffByAFullPhoneIsNotCalledDamaged() = runBlocking {
        val table = work.resolve("$tag.csv").apply { writeText((1..4000).joinToString("\n") { "Line $it,Harbour ${it * 7},${it * 31}" }) }
        onFullPhone {
            val failure = runCatching { runBlocking { engine.officeToPdf(table, work.resolve("Table.pdf"), PdfPaper.LETTER) } }.exceptionOrNull()
            assertEquals(FULL, failure?.let(::explain))
        }
    }

    @Test fun sharingAFileToAFullPhoneSaysWhyItDoesNotOpen() {
        val shared = makeTextPdf(work.resolve("$tag.pdf"))
        home {
            onFullPhone { assertEquals(FULL, says { receiveSharedFiles(listOf(uri(shared))) }) }
        }
    }

    @Test fun aCopyThatDoesNotFitNamesThePlace() {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        val target = work.resolve("$tag copy.pdf").apply { createNewFile() }
        home {
            onFullPhone { assertEquals("There isn’t enough free space in the place you chose. Free some space there or choose another place.", says { saveToFiles(source, uri(target)) }) }
        }
    }

    @Test fun damagedFilesAreNamedAsDamaged() {
        val files = mapOf(
            "pdf" to "%PDF-1.7 the rest is missing",
            "docx" to "this is not a Word file",
            "png" to "\u0089PNG cut off",
        ).map { (type, content) -> work.resolve("$tag.$type").apply { writeText(content) } }
        home {
            for (file in files) {
                val text = says { pendingMode = SourceMode.OPEN; consumeUris(listOf(uri(file))) }
                assertTrue("${file.name}: $text", "damaged" in text || "supported image" in text)
                visible(text).assertIsDisplayed()
                visible("OK").performClick()
            }
        }
    }

    @Test fun aFileThatCannotBeOpenedAnyMoreSaysSo() {
        val gone = makeTextPdf(work.resolve("$tag.pdf")).let { file -> uri(file).also { file.delete() } }
        val forbidden = ContactsContract.Contacts.CONTENT_URI
        home {
            for ((source, words) in listOf(gone to "can’t be found any more", forbidden to "not allowed to open")) {
                val text = says { pendingMode = SourceMode.OPEN; consumeUris(listOf(source)) }
                assertTrue(text, words in text)
                visible("OK").performClick()
            }
        }
    }

    /** The developers learn what kind of error it was. The name of a file, or anything else about its owner, stays on the phone. */
    @Test fun aReportHoldsNoNames() {
        val folder = work.resolve("Divorce Riley Parker")
        val failure = runCatching { folder.resolve("contract.pdf").inputStream() }.exceptionOrNull()!!
        assertTrue("The error itself names the file", "Riley" in failure.message.orEmpty())
        for (problem in listOf(failure, failure.asProblem("Couldn’t open this PDF."), IllegalStateException("Riley", failure))) {
            val report = failureReport("Creating PDF…", problem)
            assertEquals("Creating PDF", report["action"])
            assertTrue("$report", "ErrnoException" in report.getValue("error"))
            assertFalse("$report", listOf("Riley", "contract", "Divorce").any { it in report.toString() })
        }
        assertEquals("storage_full", failureReport("Saving", IOException("write failed", ErrnoException("write", OsConstants.ENOSPC)))["reason"])
        assertEquals("memory", failureReport("Saving", OutOfMemoryError())["reason"])
    }

    private fun says(action: WorkspaceModel.() -> Unit): String {
        val model = model
        onUi { model.action() }
        compose.waitUntil(patience) { model.error != null }
        return model.error.orEmpty()
    }

    /** Takes all the free space of the phone, really. */
    private fun onFullPhone(steps: () -> Unit) {
        val filler = File(app.filesDir, "filler")
        try {
            RandomAccessFile(filler, "rw").use { file ->
                var size = 1L shl 31
                var end = 0L
                while (size >= 4096) {
                    try { Os.posix_fallocate(file.fd, end, size); end += size } catch (_: ErrnoException) { size /= 2 }
                }
            }
            assertTrue("${app.filesDir.usableSpace} bytes are still free", app.filesDir.usableSpace < 64 * 1024)
            steps()
        } finally { filler.delete() }
    }

    private companion object {
        const val FULL = "Your phone’s storage is full. Free some space and try again."
    }
}
