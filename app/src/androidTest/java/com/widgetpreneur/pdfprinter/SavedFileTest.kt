package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Every tool ends with the same words about the file it made. */
@RunWith(AndroidJUnit4::class)
class SavedFileTest : WorkspaceTest() {
    private fun source(name: String = tag) = stored(makeTextPdf(work.resolve("$name.pdf")), 2)

    /** Waits for the file a tool makes and checks what the screen says about it. */
    private fun saysSaved(detail: String?, start: WorkspaceModel.() -> Unit): OpenDocument {
        val before = newFiles().map { it.id }.toSet()
        val model = model
        onUi { model.start() }
        compose.waitUntil(60_000) { model.error != null || (model.route as? Route.Detail)?.document?.id?.let { it !in before } == true }
        assertNull(model.error)
        val made = (model.route as Route.Detail).document
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Saved to My Files as “${made.file.name}”").fetchSemanticsNodes().isNotEmpty() }
        if (detail != null) compose.onNodeWithText(detail).assertIsDisplayed()
        compose.onNodeWithText("Rename").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed()
        return made
    }

    @Test fun printingATextAgainDoesNotMakeMoreFiles() = home {
        val draft = open<Route.CreateTextPdf> { push(Route.CreateTextPdf(TextPdfDraft(initialName = "$tag Note", print = true).also { it.text = "Minutes" })) }.draft
        fun print(text: String) {
            onUi { (model.route as Route.CreateTextPdf).draft.let { it.text = text; model.createTextPdf(it, replace = true) } }
            arrived<Route.PreparePrint>()
            onUi { model.pop() }
        }
        print("Minutes"); print("Minutes"); print("Corrected minutes")
        assertEquals("$tag Note.pdf", newFiles().single().file.name)
        assertTrue("Corrected minutes" in read(newFiles().single().file))
        removeFromMemory()
        print("Minutes again")
        assertEquals("Also after the app was closed", 1, newFiles().size)
        // Somebody who gives it another name wants to keep it.
        runBlocking { library.rename(newFiles().single().id, "$tag Final") }
        print("Other minutes")
        assertEquals(setOf("$tag Note.pdf", "$tag Final.pdf"), newFiles().map { it.file.name }.toSet())
        assertTrue("Minutes again" in read(newFiles().first { it.file.name.endsWith("Final.pdf") }.file))
        assertEquals("$tag Note", draft.name)
    }

    @Test fun everyChangedCopySaysWhereItIsAndThatTheOriginalIsUnchanged() {
        val source = source()
        val original = source.file.readBytes()
        val mark = PdfMarkup.Highlight(0, listOf(PageRegion(.1f, .2f, .5f, .25f)), MarkupColor.PINK)
        val copy = "The original is unchanged."
        val photo = work.resolve("Page.png").also { file -> file.outputStream().use { engine.thumbnail(source.file, 0, 1600).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val scan = stored(runBlocking { work.resolve("$tag Scan.pdf").also { engine.imagesToPdf(listOf(photo), it) } }, 1)
        home {
            saysSaved(copy) { push(Route.Extract(source)); extract(source, setOf(1)) }
            val edit = open<Route.Edit> { edit(source) }.session
            saysSaved(copy) { edit.move(0, 1); saveEdit(source, edit) }
            onUi { model.pop() }
            val markup = open<Route.Markup> { markup(source) }.session
            saysSaved(copy) { markup.change(listOf(mark)); saveMarkup(source, markup) }
            val fill = open<Route.Fill> { fill(source) }.session
            saysSaved(copy) { fill.marks = listOf(FillMark(0, .2f, .7f, .3f, ink(), "Signature")); saveFill(source, fill) }
            val content = open<Route.ContentEdit> { editContent(source) }.session
            val item = runBlocking { engine.contentItems(source.file, 0) }.filterIsInstance<PdfContentItem.Text>().first()
            saysSaved(copy) { content.set(item.location, ContentChange.Text("Changed")); saveContent(source, content) }
            val index = runBlocking { engine.indexPdf(scan.file) }
            saysSaved(copy) { saveSearchable(scan, index) }
            saysSaved(copy) { push(Route.RedactPdf(source)); redactPdf(source, RedactionSession().apply { add(0, PageRegion(.1f, .1f, .5f, .2f)) }) }
        }
        assertArrayEquals("Which is true", original, source.file.readBytes())
    }

    @Test fun everyNewPdfSaysWhereItIs() {
        val files = listOf("A", "B").map { makeTextPdf(work.resolve("$tag $it.pdf")) }
        val photo = runBlocking { makeFixture(engine, work, "unused.pdf") }.let { work.resolve("Landscape.png") }
        val sheet = stored(work.resolve("$tag.csv").also { it.writeText("Name,Total\nRiley,20\n") }, 1)
        home {
            saysSaved("The original files are unchanged.") { push(Route.Merge(PdfMergeDraft(initial = files))); merge((route as Route.Merge).draft) }
            saysSaved(null) {
                val draft = ImagePdfDraft(listOf(ImageInput(photo, tag)), SourceMode.IMAGES_TO_PDF, null, null)
                push(Route.ImageOrder(draft)); convertImages(draft)
            }
            saysSaved(null) { TextPdfDraft(initialName = tag).let { it.text = "Minutes"; push(Route.CreateTextPdf(it)); createTextPdf(it) } }
            saysSaved("The original is unchanged.") { officeToPdf(items.single { it.id == sheet.id }, "$tag Sheet") }
        }
    }

    @Test fun textThatGoesStraightToThePrinterAndEditableFilesSaySoToo() {
        val source = source()
        home {
            onUi { model.push(Route.CreateTextPdf(TextPdfDraft(initialName = "$tag Note", print = true).also { it.text = "Minutes" })) }
            onUi { model.createTextPdf((model.route as Route.CreateTextPdf).draft) }
            arrived<Route.PreparePrint>()
            visible("Saved to My Files as “$tag Note.pdf”").assertIsDisplayed()
            open<Route.EditableResult> { exportEditable(source, ExportFormat.WORD) }
            visible("Saved to My Files as “$tag.docx”").assertIsDisplayed()
            visible("Rename").performClick()
            compose.onNode(hasSetTextAction() and hasText("File name")).performTextReplacement("$tag Final")
            visible("Save").performClick()
            visible("Saved to My Files as “$tag Final.docx”").assertIsDisplayed()
            assertTrue((model.route as Route.EditableResult).item.file.isFile)
        }
    }

    @Test fun anExportedFileIsOpenedAndNotConvertedBack() {
        val source = source()
        var asked: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                @Suppress("DEPRECATION")
                val view = if (intent.action == Intent.ACTION_CHOOSER) intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) else intent
                if (view?.action != Intent.ACTION_VIEW) return null
                asked = view
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        home {
            val made = open<Route.EditableResult> { exportEditable(source, ExportFormat.TEXT) }.item
            visible("Open text file").assertIsDisplayed()
            compose.onNodeWithText("Convert to PDF").assertDoesNotExist()
            // Also without the message on top, and after the phone was turned.
            described("Hide message").performClick()
            recreate()
            compose.onNodeWithText("Convert to PDF").assertDoesNotExist()
            InstrumentationRegistry.getInstrumentation().addMonitor(monitor)
            try {
                visible("Open text file").performClick()
                compose.waitForIdle()
            } finally { InstrumentationRegistry.getInstrumentation().removeMonitor(monitor) }
            assertEquals(ExportFormat.TEXT.mime, asked?.type)
            assertTrue(asked?.data.toString(), "txt" in asked?.data.toString())
            // Opened later from My Files, it is a text like any other.
            onUi { while (model.route != null) model.pop(); model.open(made) }
            visible("Convert to PDF").assertIsDisplayed()
            visible("Open in another app").assertExists()
        }
    }

    /** Android offered this app itself as the other app, and as the only one on a phone without Word. */
    @Test fun aPhoneWithoutWordSaysSoInsteadOfOpeningThisAppAgain() {
        val source = source()
        val word = Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse("content://any/file"), ExportFormat.WORD.mime)
        assumeTrue("Another app opens Word files", app.packageManager.queryIntentActivities(word, 0).all { it.activityInfo.packageName == app.packageName })
        home {
            open<Route.EditableResult> { exportEditable(source, ExportFormat.WORD) }
            visible("Open Word file").performClick()
            visible("No app on this phone opens this kind of file.", substring = true).assertIsDisplayed()
            assertTrue(model.route is Route.EditableResult)
        }
    }

    @Test fun aProtectedCopyOpensWithoutAskingForThePasswordAgain() {
        val source = source()
        home {
            onUi { model.push(Route.ProtectPdf(source)) }
            val secret = "sample-password-88"
            val made = saysSaved("The original is still without a password.") { protectPdf(source, secret) }
            visible("Password protected").assertIsDisplayed()
            assertTrue("It really has a password", runCatching { PdfEngine(app).pdfAccess(made.file) }.exceptionOrNull() is PdfPasswordRequired)
            // A new name does not lock it again.
            visible("Rename").performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("$tag Contract")
            visible("Save").performClick()
            visible("Saved to My Files as “$tag Contract.pdf”").assertIsDisplayed()
            described("PDF page 1").assertIsDisplayed()
            val renamed = (model.route as Route.Detail).document
            assertEquals("$tag Contract", renamed.title)
            val second = saysSaved("The original still has its old password.") { push(Route.ProtectPdf(renamed)); protectPdf(renamed, "another-password-9") }
            assertTrue(engine.pdfAccess(second.file, "another-password-9").owner)
            saysSaved("The original is unchanged.") {
                push(Route.RedactPdf(second)); redactPdf(second, RedactionSession().apply { add(0, PageRegion(.1f, .1f, .5f, .2f)) })
            }
            visible("Password protected").assertIsDisplayed()
        }
    }

    @Test fun theMessageCanBeClosedAndIsNotShownForOlderFiles() {
        val source = source()
        home {
            val made = saysSaved(null) { push(Route.Extract(source)); extract(source, setOf(0)) }
            described("Hide message").performClick()
            compose.onNodeWithText("Saved to My Files", substring = true).assertDoesNotExist()
            onUi { model.pop(); model.open(model.items.single { it.id == made.id }) }
            arrived<Route.Detail>()
            compose.onNodeWithText("Saved to My Files", substring = true).assertDoesNotExist()
        }
    }

    private fun ink() = Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888).apply {
        Canvas(this).drawLine(10f, 80f, 290f, 20f, Paint().apply { strokeWidth = 8f })
    }
}
