package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Android removes apps from memory while they are in the background. Whatever was open has to be there on return. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class RestoredWorkTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val access = app.getSharedPreferences("access", 0)
    private val library = DocumentLibrary(app)
    private val engine = PdfEngine(app)
    private val work = library.scratch()
    private val tag = "Restored " + UUID.randomUUID().toString().take(8)
    private var previousAccess: Boolean? = null
    private var previousIds = setOf<String>()
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before fun openWorkspace() = runBlocking {
        previousAccess = access.all["preview_unlocked"] as? Boolean
        previousIds = library.files().map { it.id }.toSet()
        access.edit().putBoolean("preview_unlocked", true).commit()
        Unit
    }

    @After fun restore() = runBlocking {
        access.edit().apply { previousAccess?.let { putBoolean("preview_unlocked", it) } ?: remove("preview_unlocked") }.commit()
        library.files().filter { it.id !in previousIds }.forEach { library.delete(it.id) }
        work.deleteRecursively()
        Unit
    }

    @Test fun aMergeListAndArrangedPhotosComeBack() {
        val files = listOf("A", "B", "C").map { uri(makeTextPdf(work.resolve("$tag $it.pdf"))) }
        val photos = runBlocking { makeFixture(engine, work, "unused.pdf") }.let { listOf("Landscape.png", "Portrait.png") }.map { uri(File(work, it)) }
        home {
            pick(SourceMode.MERGE, files)
            compose.waitUntil(20_000) { (model.route as? Route.Merge)?.draft?.files?.size == 3 }
            onUi { (model.route as Route.Merge).draft.move(0, 1) }
            removeFromMemory()
            val merge = model.route as Route.Merge
            assertEquals(listOf("B", "A", "C"), merge.draft.files.map { it.nameWithoutExtension.takeLast(1) })
            assertTrue("The files are still there", merge.draft.files.all { it.length() > 0 })
            assertTrue("Back still asks", merge.unsaved)
            onUi { model.pop() }
            pick(SourceMode.IMAGES_TO_PDF, photos)
            compose.waitUntil(20_000) { (model.route as? Route.ImageOrder)?.draft?.images?.size == 2 }
            onUi { (model.route as Route.ImageOrder).draft.apply { move(0, 1); name = tag; options = options.copy(paper = PdfPaper.A4) } }
            removeFromMemory()
            val draft = (model.route as Route.ImageOrder).draft
            assertEquals(listOf("Portrait", "Landscape"), draft.images.map { it.file.nameWithoutExtension })
            assertEquals(tag, draft.name)
            assertEquals(PdfPaper.A4, draft.options.paper)
        }
    }

    @Test fun marksAndAHalfTypedCommentComeBack() {
        val document = stored()
        home {
            onUi { model.markup(document) }
            compose.waitUntil(20_000) { model.route is Route.Markup }
            val highlight = PdfMarkup.Highlight(0, listOf(PageRegion(.1f, .2f, .55f, .25f)), MarkupColor.MINT)
            val line = PdfMarkup.Ink(1, listOf(PagePoint(.123456f, .2f), PagePoint(.3f, .4f)), MarkupColor.PINK)
            onUi {
                (model.route as Route.Markup).session.apply {
                    change(listOf(highlight)); change(listOf(highlight, line)); page = 1
                    editing = Draft(PdfMarkup.Comment(1, PagePoint(.5f, .5f), ""), "Ask Sam about this")
                }
            }
            removeFromMemory()
            visible("Ask Sam about this").assertIsDisplayed()
            visible("Save comment").performClick()
            compose.waitForIdle()
            val session = (model.route as Route.Markup).session
            assertEquals(listOf(highlight, line), session.marks.take(2))
            assertEquals("Ask Sam about this", (session.marks[2] as PdfMarkup.Comment).text)
            onUi { session.undo(); session.undo() }
            assertEquals("Undo reaches back to before", listOf(highlight), session.marks)
            onUi { model.saveMarkup(document, session) }
            compose.waitUntil(20_000) { model.route is Route.Detail }
        }
    }

    @Test fun formEntriesAndASignatureComeBack() {
        val document = stored(form = true)
        home {
            onUi { model.fill(document) }
            compose.waitUntil(20_000) { model.route is Route.Fill }
            val ink = formTextBitmap("Riley Parker", signature = true)
            onUi {
                (model.route as Route.Fill).session.apply {
                    values = values + ("Name" to "Riley Parker")
                    marks = listOf(FillMark(0, .5f, .8f, .27f, ink, "Signature"), FillMark(1, .5f, .8f, .27f, ink, "Signature"))
                    signature = SignatureDraft().apply { strokes = listOf(listOf(Offset(.1f, .1f), Offset(.9f, .5f))) }
                    dialog = FillDialog.SIGNATURE
                }
            }
            removeFromMemory()
            visible("Add a signature").assertIsDisplayed()
            val session = (model.route as Route.Fill).session
            assertEquals("Riley Parker", session.values["Name"])
            assertEquals(1, session.signature.strokes.size)
            assertEquals(2, session.marks.size)
            assertTrue("Same picture", session.marks.all { it.image.sameAs(ink) })
            assertSame("Stored once", session.marks[0].image, session.marks[1].image)
            onUi { session.dialog = null; model.saveFill(document, session) }
            compose.waitUntil(20_000) { model.route is Route.Detail }
            assertTrue("Riley Parker" in text((model.route as Route.Detail).document.file))
        }
    }

    @Test fun pageEditsAndTypedTextComeBack() {
        val document = stored()
        home {
            onUi { model.edit(document) }
            compose.waitUntil(20_000) { model.route is Route.Edit }
            onUi {
                (model.route as Route.Edit).session.apply {
                    putNote(current.noteAt("Received", .5f, .5f)); update(current.copy(rotation = 90)); move(0, 1)
                    dialog = Draft(null, "Half a sentence")
                }
            }
            val before = (model.route as Route.Edit).session.pages
            removeFromMemory()
            visible("Half a sentence").assertIsDisplayed()
            val session = (model.route as Route.Edit).session
            assertEquals(before, session.pages)
            assertTrue(session.dirty)
            onUi { model.pop() }
            onUi { model.push(Route.CreateTextPdf(TextPdfDraft(initialName = tag))); (model.route as Route.CreateTextPdf).draft.text = "Minutes of the meeting" }
            removeFromMemory()
            visible("Minutes of the meeting").assertIsDisplayed()
            visible(tag).assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Discard unsaved changes?").assertIsDisplayed()
        }
    }

    @Test fun aRemovedPageAndTheLookOfNewTextComeBack() {
        val document = stored()
        home {
            onUi { model.edit(document) }
            compose.waitUntil(20_000) { model.route is Route.Edit }
            val style = TextBoxStyle(24f, TextInk.RED, TextFill.YELLOW)
            onUi { (model.route as Route.Edit).session.apply { delete(0); this.style = style; dialog = Draft(null, "Paid") } }
            removeFromMemory()
            visible("Paid").assertIsDisplayed()
            val session = (model.route as Route.Edit).session
            assertEquals(style, session.style)
            onUi { session.undoDelete() }
            assertFalse(session.dirty)
        }
    }

    @Test fun redactionBoxesAndContentChangesComeBack() {
        val document = stored()
        home {
            val redaction = RedactionSession().apply { add(1, PageRegion(.1f, .1f, .4f, .2f)); add(0, PageRegion(.2f, .1f, .4f, .2f)); page = 1 }
            onUi { model.push(Route.Detail(document)); model.push(Route.RedactPdf(document, redaction)) }
            removeFromMemory()
            val restored = (model.route as Route.RedactPdf).session
            assertEquals(redaction.marks, restored.marks)
            assertEquals(1, restored.page)
            onUi { restored.undo() }
            assertEquals("Undo removes the last box", setOf(1), restored.marks.keys)
            onUi { model.pop(); model.editContent(document) }
            compose.waitUntil(20_000) { model.route is Route.ContentEdit }
            val item = runBlocking { engine.contentItems(document.file, 0) }.filterIsInstance<PdfContentItem.Text>().first { "Revenue" in it.text }
            onUi { (model.route as Route.ContentEdit).session.set(item.location, ContentChange.Text("Income")) }
            removeFromMemory()
            val content = (model.route as Route.ContentEdit).session
            assertEquals(mapOf(item.location to ContentChange.Text("Income")), content.changes)
            onUi { model.saveContent(document, content) }
            compose.waitUntil(20_000) { model.route is Route.Detail && (model.route as Route.Detail).document.id != document.id }
            assertTrue("Income" in text((model.route as Route.Detail).document.file))
        }
    }

    @Test fun theSizeOfASmallerCopyAndWhyThereIsNoneComeBack() {
        val document = stored()
        home {
            onUi { model.compress(document) }
            visible("Smallest").performClick()
            removeFromMemory()
            visible("Smallest").assertIsSelected()
            visible("Save smaller copy").performClick()
            visible("This PDF has no pictures. Compress PDF only makes pictures smaller.").assertIsDisplayed()
            removeFromMemory()
            visible("This PDF has no pictures. Compress PDF only makes pictures smaller.").assertIsDisplayed()
            visible("Save smaller copy").assertIsNotEnabled()
        }
    }

    @Test fun aPrintJobKeepsItsPagesAndTheResultOfAnOpenPickerIsAddedToIt() {
        val files = listOf("A", "B").map { uri(makeTextPdf(work.resolve("$tag $it.pdf"))) }
        home {
            pick(SourceMode.PRINT_JOB_FILES, files)
            compose.waitUntil(20_000) { model.currentPrintPacket?.pages?.size == 4 }
            val ink = formTextBitmap("Riley", signature = true)
            onUi {
                val packet = checkNotNull(model.currentPrintPacket)
                packet.move(0, 3); packet.sign(packet.pages[0], FillMark(1, .5f, .5f, .27f, ink, "Signature"))
                (model.route as Route.PreparePrint).setup.apply { range = "1-3"; options = options.copy(perSheet = 2) }
                // The camera or a file picker is open when Android removes the app.
                model.pendingMode = SourceMode.PRINT_JOB_FILES
            }
            val before = checkNotNull(model.currentPrintPacket).pages
            removeFromMemory()
            val setup = (model.route as Route.PreparePrint).setup
            val after = checkNotNull(setup.packet).pages
            assertEquals(before.map { Triple(it.id, it.file, it.sourcePage) }, after.map { Triple(it.id, it.file, it.sourcePage) })
            assertTrue(checkNotNull(after[0].signature).image.sameAs(ink))
            assertEquals("1-3", setup.range)
            assertEquals(2, setup.options.perSheet)
            onUi { model.acceptScan(files[0], forPrintJob = true) }
            compose.waitUntil(20_000) { model.currentPrintPacket?.pages?.size == 6 }
            assertTrue(checkNotNull(model.currentPrintPacket).pages.all { it.file.isFile })
        }
    }

    @Test fun aProtectedPdfAsksForItsPasswordAndThenShowsTheWorkOnIt() {
        val secret = "Tr0ub4dor " + UUID.randomUUID()
        val locked = runBlocking {
            library.add(listOf(engine.saveProtectedCopy(makeTextPdf(work.resolve("plain.pdf")), work.resolve("$tag.pdf"), secret))).single()
        }
        val earlier = appFiles()
        home {
            onUi { model.open(locked) }
            compose.waitUntil(20_000) { model.route is Route.UnlockPdf }
            onUi { model.unlockPdf(model.route as Route.UnlockPdf, secret) }
            compose.waitUntil(20_000) { model.route is Route.Detail }
            val box = PageRegion(.1f, .1f, .4f, .2f)
            onUi { model.push(Route.RedactPdf((model.route as Route.Detail).document, RedactionSession().apply { add(1, box) })) }
            compose.waitForIdle()
            removeFromMemory()
            assertTrue("Asks again", model.route is Route.UnlockPdf)
            for (file in appFiles() - earlier) {
                assertFalse("Password in $file", secret in file.readText(Charsets.ISO_8859_1))
                if (file.extension == "pdf") assertThrows("Readable copy $file", PdfPasswordRequired::class.java) { engine.load(file, "") }
            }
            assertTrue("Back asks before the boxes are given up", model.route!!.unsaved)
            onUi { model.unlockPdf(model.route as Route.UnlockPdf, secret) }
            compose.waitUntil(20_000) { model.route is Route.RedactPdf }
            assertEquals(mapOf(1 to listOf(box)), (model.route as Route.RedactPdf).session.marks)
            onUi { model.redactPdf((model.route as Route.RedactPdf).document, (model.route as Route.RedactPdf).session) }
            compose.waitUntil(20_000) { model.route is Route.Detail }
            val redacted = (model.route as Route.Detail).document.file
            assertThrows("The redacted copy has the password too", PdfPasswordRequired::class.java) { engine.load(redacted, "") }
            assertEquals(2, engine.pdfAccess(redacted, secret).pages)
        }
    }

    @Test fun leavingTheAppForGoodForgetsTheOpenScreens() {
        val files = listOf("A", "B").map { uri(makeTextPdf(work.resolve("$tag $it.pdf"))) }
        home {
            pick(SourceMode.MERGE, files)
            compose.waitUntil(20_000) { (model.route as? Route.Merge)?.draft?.files?.size == 2 }
        }
        home { assertNull("A new start is the Home screen", model.route) }
    }

    private lateinit var model: WorkspaceModel

    private fun home(steps: () -> Unit) = ActivityScenario.launch(MainActivity::class.java).use {
        scenario = it
        findModel()
        visible("Scan document").assertIsDisplayed()
        steps()
    }

    private fun findModel() { scenario.onActivity { model = ViewModelProvider(it as ComponentActivity)[WorkspaceModel::class.java] } }

    private fun pick(mode: SourceMode, uris: List<Uri>) = onUi { model.pendingMode = mode; model.consumeUris(uris) }

    /** Android keeps the saved state of the screen and drops everything the app had in memory, without telling it. */
    @Suppress("UNCHECKED_CAST")
    private fun removeFromMemory() {
        val before = model
        val forget = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
                val models = ViewModelStore::class.java.getDeclaredField("map").apply { isAccessible = true }
                (models.get((activity as ComponentActivity).viewModelStore) as MutableMap<String, Any>).clear()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(forget)
        try { scenario.recreate() } finally { app.unregisterActivityLifecycleCallbacks(forget) }
        before.viewModelScope.cancel()
        findModel()
        assertNotSame("The app was really removed", before, model)
        compose.waitForIdle()
    }

    private fun stored(form: Boolean = false): OpenDocument {
        val file = runBlocking { library.add(listOf(makeTextPdf(work.resolve("$tag.pdf"), form))).single() }
        return OpenDocument(file.file, FileKind.PDF, 2, file.id)
    }

    private fun appFiles() = app.dataDir.walkTopDown().filter { it.isFile && !it.startsWith(work) }.toSet()

    private fun text(file: File) = engine.load(file, "").use { com.tom_roush.pdfbox.text.PDFTextStripper().getText(it) }

    private fun onUi(action: () -> Unit) { scenario.onActivity { action() }; compose.waitForIdle() }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)

    private fun visible(text: String): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodesWithText(text).onFirst()
    }
}
