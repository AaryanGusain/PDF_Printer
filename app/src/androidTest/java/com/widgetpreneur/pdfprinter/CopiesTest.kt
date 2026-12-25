package com.widgetpreneur.pdfprinter

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Changing a PDF makes a copy each time. People still find their way back, and can tell the copies apart. */
@RunWith(AndroidJUnit4::class)
class CopiesTest : WorkspaceTest() {
    private val line = PdfMarkup.Highlight(0, listOf(PageRegion(.1f, .2f, .5f, .25f)), MarkupColor.PINK)

    /** Opens a file the way My Files does it. */
    private fun openFile(id: String): OpenDocument {
        onUi { model.reloadSavedState() }
        compose.waitUntil(patience) { model.items.any { it.id == id } }
        return open<Route.Detail> { open(items.first { it.id == id }) }.document
    }

    /** Runs a tool and waits for the copy that it makes. */
    private fun copy(start: WorkspaceModel.() -> Unit): OpenDocument {
        val before = newFiles().map { it.id }.toSet()
        onUi { model.start() }
        compose.waitUntil(patience) { model.error != null || (model.route as? Route.Detail)?.document?.id?.let { it !in before } == true }
        assertNull(model.error)
        return (model.route as Route.Detail).document
    }

    private fun edited(document: OpenDocument): OpenDocument {
        val editor = open<Route.Edit> { edit(document) }.session
        return copy { editor.move(0, 1); saveEdit(document, editor) }
    }

    private fun marked(document: OpenDocument): OpenDocument {
        val session = open<Route.Markup> { markup(document) }.session
        return copy { session.change(session.marks + line.copy(id = "$tag ${session.marks.size}")); saveMarkup(document, session) }
    }

    private fun redacted(document: OpenDocument): OpenDocument {
        val session = open<Route.RedactPdf> { redact(document) }.session
        return copy { session.add(1, PageRegion(.1f, .1f, .5f, .2f)); redactPdf(document, session) }
    }

    private fun source(name: String = tag) = checkNotNull(stored(makeTextPdf(work.resolve("$name.pdf")), 2).id)

    @Test fun oneStepBackLeadsOutOfTheNewestCopy() {
        val id = source()
        home {
            var document = openFile(id)
            for (change in listOf(::edited, ::marked, ::redacted)) {
                document = change(document)
                assertEquals("Only the newest version is open: ${model.routes}", 1, model.routes.size)
            }
            onUi { model.push(Route.ProtectPdf(document)) }
            copy { protectPdf(document, "sample-password-88") }
            described("Back").performClick()
            assertNull("Back leads to where the PDF was opened", model.route)
        }
    }

    @Test fun pagesTakenOutLeaveTheirSourceOpen() {
        val id = source()
        home {
            val document = openFile(id)
            onUi { model.selectPages(document) }
            copy { extract(document, setOf(1)) }
            described("Back").performClick()
            assertEquals(document.file, (model.route as Route.Detail).document.file)
        }
    }

    @Test fun aCopyOfACopyKeepsAShortNameAndSaysWhatWasDone() {
        val id = source()
        home {
            val first = edited(openFile(id))
            assertEquals("$tag Edited", first.title)
            val second = marked(first)
            assertEquals("$tag Marked Up", second.title)
            val third = redacted(second)
            assertEquals("$tag Redacted", third.title)
            val fourth = edited(third)
            assertEquals("Another file has this name already", "$tag Edited (2)", fourth.title)
            onUi { model.pop() }
            visible("Edited, marked up, redacted", substring = true).performScrollTo().assertIsDisplayed()
            visible("My Files").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("$tag Marked")
            visible("PDF · Edited, marked up", substring = true).assertIsDisplayed()
        }
    }

    @Test fun wordsThatPeopleChoseStayInTheName() {
        val id = source("$tag Edited")
        home {
            val first = marked(openFile(id))
            assertEquals("$tag Edited Marked Up", first.title)
            onUi { model.rename(model.items.first { it.id == first.id }, "$tag Final Marked Up") }
            compose.waitUntil(patience) { model.items.any { it.title == "$tag Final Marked Up" } }
            val second = redacted(openFile(checkNotNull(first.id)))
            assertEquals("$tag Final Marked Up Redacted", second.title)
        }
    }

    @Test fun aCopyIsKeptWhereItsOriginalIs() {
        val id = source()
        val folder = runBlocking { library.createFolder("$tag folder", setOf(id)) }
        home {
            val copy = marked(openFile(id))
            assertEquals(folder.id, model.libraryState.placement(checkNotNull(copy.id)).folderId)
            visible("Saved to the folder “$tag folder” as “$tag Marked Up.pdf”").assertIsDisplayed()
        }
        runBlocking { library.deleteFolder(folder.id) }
    }

    @Test fun theSameFileOpenedTwiceGetsANumber() {
        val file = makeTextPdf(work.resolve("$tag.pdf"))
        val uri: Uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
        home {
            for (name in listOf(tag, "$tag (2)", "$tag (3)")) {
                val opened = open<Route.Detail> { pendingMode = SourceMode.OPEN; consumeUris(listOf(uri)) }
                assertEquals(name, opened.document.title)
                onUi { model.pop() }
            }
            assertEquals(3, newFiles().size)
        }
    }
}
