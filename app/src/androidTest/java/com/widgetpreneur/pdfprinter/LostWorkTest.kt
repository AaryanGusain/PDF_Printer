package com.widgetpreneur.pdfprinter

import android.app.Application
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.print.PrintJobInfo
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Work that used to disappear, files that were refused, and state that did not survive a rotation. */
@RunWith(AndroidJUnit4::class)
class LostWorkTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val access = app.getSharedPreferences("access", 0)
    private val workspace = app.getSharedPreferences("workspace", 0)
    private val library = DocumentLibrary(app)
    private val engine = PdfEngine(app)
    private val work = library.scratch()
    private val tag = "Lost work " + UUID.randomUUID().toString().take(8)
    private var previousAccess: Boolean? = null
    private var previousState = mapOf<String, String?>()
    private var previousIds = setOf<String>()

    @Before fun openWorkspace() = runBlocking {
        previousAccess = access.all["preview_unlocked"] as? Boolean
        previousState = listOf("recents", "conversions", "pdf_reading_positions").associateWith { workspace.getString(it, null) }
        previousIds = library.files().map { it.id }.toSet()
        access.edit().putBoolean("preview_unlocked", true).commit()
        Unit
    }

    @After fun restore() = runBlocking {
        access.edit().apply { previousAccess?.let { putBoolean("preview_unlocked", it) } ?: remove("preview_unlocked") }.commit()
        workspace.edit().apply { previousState.forEach { (key, value) -> putString(key, value) } }.commit()
        library.files().filter { it.id !in previousIds }.forEach { library.delete(it.id) }
        File(app.filesDir, "incoming-shares").listFiles().orEmpty()
            .filter { batch -> batch.walkTopDown().any { it.name.startsWith(tag) } }.forEach { it.deleteRecursively() }
        work.deleteRecursively()
        Unit
    }

    // Back

    @Test fun backAsksBeforeDiscardingAnUnsavedScan() {
        val scan = makeTextPdf(work.resolve("$tag.pdf"))
        home { model ->
            onUi { model().push(Route.Detail(OpenDocument(scan, FileKind.PDF, 2))) }
            visible("Review scan").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Discard unsaved changes?").assertIsDisplayed()
            visible("Keep editing").performClick()
            visible("Review scan").assertIsDisplayed()
            visible("Save PDF").performClick()
            compose.waitUntil(15_000) { (model().route as? Route.Detail)?.document?.id != null }
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan document").assertIsDisplayed()
        }
    }

    @Test fun backAsksBeforeDiscardingTypedTextOnly() {
        home { model ->
            onUi { model().push(Route.CreateTextPdf(TextPdfDraft())) }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan document").assertIsDisplayed()
            val draft = TextPdfDraft(initialName = tag)
            onUi { model().push(Route.CreateTextPdf(draft)); draft.text = "Minutes of the meeting" }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Discard unsaved changes?").assertIsDisplayed()
            visible("Keep editing").performClick()
            onUi { model().createTextPdf(draft) }
            compose.waitUntil(15_000) { model().route is Route.Detail }
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntil(15_000) { model().route is Route.CreateTextPdf }
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan document").assertIsDisplayed()
        }
    }

    @Test fun backAsksBeforeDiscardingRearrangedPhotosAndMergeLists() {
        val files = listOf("A", "B").map { makeTextPdf(work.resolve("$tag $it.pdf")) }
        home { model ->
            val draft = PdfMergeDraft()
            onUi { model().push(Route.Merge(draft)) }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan document").assertIsDisplayed()
            onUi { model().push(Route.Merge(draft)); draft.add(files) }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Discard unsaved changes?").assertIsDisplayed()
            visible("Discard changes").performClick()
            visible("Scan document").assertIsDisplayed()
        }
    }

    // Scans

    @Test fun scansAreInMyFilesAsSoonAsTheyArrive() {
        val pages = uri(makeTextPdf(work.resolve("$tag.pdf")))
        home { model ->
            onUi { model().push(Route.Scan); model().acceptScan(pages) }
            compose.waitUntil(20_000) { newFiles().size == 1 && model().route is Route.Detail }
            assertEquals("The open scan is the saved file", newFiles().single().id, (model().route as Route.Detail).document.id)
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan a document").assertIsDisplayed()
            assertEquals(1, newFiles().size)
        }
    }

    @Test fun scansFromPhotosAndForAPrintJobAreKeptToo() {
        val photo = runBlocking { makeFixture(engine, work, "unused.pdf") }.let { File(work, "Portrait.png") }
        val pages = uri(makeTextPdf(work.resolve("$tag.pdf")))
        home { model ->
            onUi { model().push(Route.ImageOrder(ImagePdfDraft(listOf(ImageInput(photo, "Portrait")), SourceMode.SCAN_PHOTOS, null, null).apply { name = tag })) }
            onUi { model().convertImages((model().route as Route.ImageOrder).draft) }
            compose.waitUntil(20_000) { newFiles().any { it.title == tag } }
            onUi { while (model().route != null) model().pop(); model().acceptScan(pages, forPrintJob = true) }
            compose.waitUntil(20_000) { model().currentPrintPacket?.pages?.size == 2 }
            assertEquals("Photos and paper", 2, newFiles().size)
        }
    }

    @Test fun aScanIsKeptWhileTheAppIsBusy() {
        val pages = uri(makeTextPdf(work.resolve("$tag.pdf")))
        home { model ->
            onUi { model().createFolder(tag); model().acceptScan(pages) }
            compose.waitUntil(20_000) { newFiles().size == 1 }
            runBlocking { library.snapshot().folders.first { it.name == tag }.let { library.deleteFolder(it.id) } }
        }
    }

    @Test fun aScanIsKeptWhenTheSubscriptionEndsWhileTheCameraIsOpen() {
        val pages = uri(makeTextPdf(work.resolve("$tag.pdf")))
        access.edit().putBoolean("preview_unlocked", false).commit()
        val seenIntroduction = workspace.getBoolean("onboarding_finished", false)
        workspace.edit().putBoolean("onboarding_finished", true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { launched ->
                scenario = launched
                visible("Open My Files").assertIsDisplayed()
                val model = model(launched)
                onUi { model.acceptScan(pages) }
                compose.waitUntil(20_000) { newFiles().size == 1 && model.route is Route.Detail }
                visible("Page 1 of 2").assertIsDisplayed()
            }
        } finally { workspace.edit().putBoolean("onboarding_finished", seenIntroduction).commit() }
    }

    @Test fun anUnwantedScanCanBeDeletedWhereItOpens() {
        val pages = uri(makeTextPdf(work.resolve("$tag.pdf")))
        home { model ->
            onUi { model().push(Route.Scan); model().acceptScan(pages) }
            visible("Delete scan").performClick()
            visible("Scan a document").assertIsDisplayed()
            compose.waitUntil(20_000) { newFiles().isEmpty() }
            assertTrue("Still in Recently Deleted", runBlocking { library.snapshot().recentlyDeleted.any { it.id !in previousIds } })
            runBlocking { library.snapshot().recentlyDeleted.filter { it.id !in previousIds }.forEach { library.delete(it.id) } }
        }
    }

    private fun newFiles() = runBlocking { library.files().filter { it.id !in previousIds } }

    // Results that arrive after Android removed the app from memory

    @Test fun pickedFilesReopenTheirToolWhenTheAppWasRestarted() {
        val files = listOf("A", "B").map { uri(makeTextPdf(work.resolve("$tag $it.pdf"))) }
        home { model ->
            onUi { model().pendingMode = SourceMode.MERGE; model().consumeUris(files) }
            compose.waitUntil(20_000) { (model().route as? Route.Merge)?.draft?.files?.size == 2 }
            onUi { model().pop() }
            onUi { model().pendingMode = SourceMode.PRINT_JOB_FILES; model().consumeUris(files) }
            compose.waitUntil(20_000) { (model().route as? Route.PreparePrint)?.setup?.packet?.pages?.size == 4 }
        }
    }

    // Files and shares

    @SdkSuppress(minSdkVersion = 29)
    @Test fun aDotInTheNameIsNotAFileType() = runBlocking {
        val source = makeTextPdf(work.resolve("source.pdf"))
        for ((shown, mime, expected) in listOf(
            Triple("Contract v2.1", "application/pdf", "Contract v2.1.pdf"),
            Triple("Mr. Smith lease", "application/pdf", "Mr. Smith lease.pdf"),
            Triple("Invoice 12.03.2024", "application/pdf", "Invoice 12.03.2024.pdf"),
            Triple("Report.PDF", "application/octet-stream", "Report.pdf"),
            Triple("notes.txt", "application/octet-stream", "notes.txt"),
            Triple("Plain", "application/pdf", "Plain.pdf"),
        )) {
            val provider = NamedFile(source, shown, mime).apply { attachInfo(app, ProviderInfo().apply { authority = "named" }) }
            val context = object : ContextWrapper(app) {
                override fun getContentResolver(): ContentResolver = ContentResolver.wrap(provider)
            }
            val file = DocumentLibrary(context).importUris(listOf(Uri.parse("content://named/file")), work.resolve(UUID.randomUUID().toString())).single()
            assertEquals(shown, expected.lowercase(), file.name.lowercase())
            assertNotNull(shown, fileKind(file))
        }
    }

    @Test fun csvFilesAreOfferedUnderAndroidsOwnType() {
        val android = "text/comma-separated-values"
        for (mode in listOf(SourceMode.OPEN, SourceMode.PRINT, SourceMode.OFFICE_TO_PDF)) assertTrue(mode.name, android in mode.mimeTypes())
        assertFalse(android in SourceMode.MERGE.mimeTypes())
        val file = Uri.parse("content://files/sales.csv")
        for (intent in listOf(Intent(Intent.ACTION_VIEW).setDataAndType(file, android), Intent(Intent.ACTION_SEND).setType(android))) {
            assertNotNull(intent.action, intent.setPackage(app.packageName).resolveActivity(app.packageManager))
        }
    }

    @Test fun sharedTextWinsOverItsPreviewThumbnail() {
        val thumbnail = Uri.parse("content://browser/preview.png")
        val link = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/story")
        link.clipData = ClipData.newRawUri("", thumbnail)
        assertEquals(emptyList<Uri>(), link.sharedStreams())
        val document = Uri.parse("content://files/notes.txt")
        val file = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, document)
        file.clipData = ClipData.newRawUri("", document)
        assertEquals(listOf(document), file.sharedStreams())
        val clipOnly = Intent(Intent.ACTION_SEND).setType("application/pdf")
        clipOnly.clipData = ClipData.newRawUri("", document)
        assertEquals(listOf(document), clipOnly.sharedStreams())
    }

    @Test fun aSecondWindowLeavesTheFirstWindowsShareAlone() {
        val photos = runBlocking { makeFixture(engine, work, "unused.pdf") }.let { listOf("Landscape.png", "Portrait.png") }
            .mapIndexed { index, name -> File(work, "$tag $index.png").also { check(File(work, name).renameTo(it)) } }
        val document = makeTextPdf(work.resolve("$tag.pdf"))
        ActivityScenario.launch<MainActivity>(share(photos.map(::uri), "image/*")).use { first ->
            scenario = first
            visible("Arrange the images in PDF page order.").assertIsDisplayed()
            // Android's share sheet starts another copy of the activity, with its own model, for every share.
            val window = ViewModelStore()
            val second = InstrumentationRegistry.getInstrumentation().run {
                var created: WorkspaceModel? = null
                runOnMainSync {
                    created = ViewModelProvider(window, ViewModelProvider.AndroidViewModelFactory(app))[WorkspaceModel::class.java]
                    created!!.receiveSharedFiles(listOf(uri(document)))
                }
                checkNotNull(created)
            }
            try {
                compose.waitUntil(20_000) { second.route is Route.Detail && second.busy == null }
                onUi { second.pop() }
                Thread.sleep(1_500)
                assertNull("Leaving the new share must not open the other window's draft", second.route)
                val images = (model(first).route as Route.ImageOrder).draft.images
                assertTrue(images.size == 2 && images.all { it.file.isFile })
            } finally { InstrumentationRegistry.getInstrumentation().runOnMainSync { window.clear() } }
            assertTrue((model(first).route as Route.ImageOrder).draft.images.all { it.file.isFile })
        }
    }

    @Test fun reopeningFromRecentsDoesNotImportTheFileAgain() {
        val document = makeTextPdf(work.resolve("$tag.pdf"))
        val open = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(uri(document), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(open).use {
            visible("Scan document").assertIsDisplayed()
            Thread.sleep(1_500)
            assertEquals(previousIds, runBlocking { library.files().map { it.id }.toSet() })
        }
    }

    // Rotation

    @Test fun rotationKeepsFormEntriesTheWebAddressAndAPendingMark() {
        val source = makeTextPdf(work.resolve("$tag.pdf"), form = true)
        val stored = runBlocking { library.add(listOf(source)).single() }
        home { model ->
            onUi { model().push(Route.Fill(OpenDocument(stored.file, FileKind.PDF, 2, stored.id), runBlocking { engine.readFill(stored.file) })) }
            visible("Form fields").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Riley Parker")
            recreate()
            visible("Riley Parker").assertIsDisplayed()
            visible("Apply fields").performClick()
            visible("1 updated").assertIsDisplayed()
            visible("Date").performClick()
            visible("Tap the page to place date.").assertIsDisplayed()
            recreate()
            visible("Tap the page to place date.").assertIsDisplayed()
            visible("Cancel placement").performClick()
            visible("Sign").performClick()
            compose.onNode(hasText("Draw your signature")).assertIsDisplayed()
            visible("Type").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Riley P")
            recreate()
            visible("Riley P").assertIsDisplayed()
            visible("Place signature").performClick()
            recreate()
            visible("Tap the page to place signature.").assertIsDisplayed()
            visible("Cancel placement").performClick()
            onUi { model().pop() }
            onUi { model().push(Route.WebPrint()) }
            compose.onNode(hasSetTextAction()).performTextInput("printer.invalid/$tag".replace(" ", "-"))
            recreate()
            visible("printer.invalid/" + tag.replace(" ", "-")).assertIsDisplayed()
        }
    }

    @Test fun rotationKeepsHalfTypedCommentsAndTextBoxes() {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        home { model ->
            val editor = EditorState(engine.readEdits(source))
            onUi { model().push(Route.Edit(OpenDocument(source, FileKind.PDF, 2), editor)) }
            visible("Add Text").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Received in good order")
            recreate()
            visible("Received in good order").assertIsDisplayed()
            visible("Place").performClick()
            recreate()
            visible("Tap the page to place your text.").assertIsDisplayed()
            visible("Place in center").performClick()
            compose.waitForIdle()
            assertEquals("Received in good order", editor.current.notes.single().text)
            onUi { model().pop() }
            val markup = MarkupSession(emptyList(), source, null)
            onUi { model().push(Route.Markup(OpenDocument(source, FileKind.PDF, 2), markup)) }
            onUi { markup.editing = Draft(PdfMarkup.Comment(0, PagePoint(.5f, .5f), "")) }
            compose.onNode(hasSetTextAction()).performTextInput("Ask Sam about this")
            recreate()
            visible("Ask Sam about this").assertIsDisplayed()
            visible("Save comment").performClick()
            compose.waitForIdle()
            assertEquals("Ask Sam about this", (markup.marks.single() as PdfMarkup.Comment).text)
        }
    }

    @Test fun aPickerStaysConnectedWhenThePhoneIsTurned() {
        home { model ->
            // Android recreates the app behind the open photo picker.
            onUi { model().pendingMode = SourceMode.IMAGES_TO_PDF }
            recreate()
            assertEquals(SourceMode.IMAGES_TO_PDF, model().pendingMode)
            scenario?.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            scenario?.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertNull("A picker that never answered no longer blocks the next one", model().pendingMode)
        }
    }

    @Test fun thePageStaysLargeEnoughToWorkOnWhenThePhoneIsSideways() {
        val source = makeTextPdf(work.resolve("$tag.pdf"), form = true)
        val document = OpenDocument(source, FileKind.PDF, 2)
        home { model ->
            scenario?.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            // Compose waits forever for the next frame of a screen that the rotation has just replaced.
            compose.waitUntil(10_000) {
                var turned = false
                scenario?.onActivity { turned = it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
                turned
            }
            compose.waitUntil(10_000) { compose.onRoot().fetchSemanticsNode().size.let { it.width > it.height } }
            val density = app.resources.displayMetrics.density
            for ((page, route) in listOf(
                "Markup page 1" to Route.Markup(document, MarkupSession(emptyList(), source, null)),
                "Redaction page 1" to Route.RedactPdf(document, RedactionSession()),
                "Form page 1" to Route.Fill(document, runBlocking { engine.readFill(source) }),
                "Page 1 preview" to Route.Edit(document, EditorState(engine.readEdits(source))),
                "Edit content page 1" to Route.ContentEdit(document, PdfContentSession(work)),
            )) {
                onUi { model().push(route) }
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(page).fetchSemanticsNodes().isNotEmpty() }
                val height = compose.onNodeWithContentDescription(page).fetchSemanticsNode().size.height / density
                assertTrue("$page is only $height dp high", height > 180)
                onUi { while (model().route != null) model().pop() }
            }
            scenario?.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
    }

    @Test fun formTextKeepsOneSizeWhateverItsLength() {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        home { model ->
            val session = runBlocking { engine.readFill(source) }
            onUi { model().push(Route.Fill(OpenDocument(source, FileKind.PDF, 2), session)) }
            for (value in listOf("X", "John Smith", "A note that needs a good deal more room on the page")) {
                visible("Text").performClick()
                compose.onNode(hasSetTextAction()).performTextInput(value)
                visible("Place text").performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("Place in center") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                visible("Place in center").performClick()
                compose.waitForIdle()
            }
            val heights = session.marks.map { it.bounds(612f, 792f).height() }
            assertEquals(3, heights.size)
            assertTrue("Heights in points: $heights", heights.all { it in 14f..24f })
            assertTrue("Heights in points: $heights", heights.max() - heights.min() < 2f)
        }
    }

    @Test fun filesSavedByAnotherWindowAppearOnReturn() {
        home { model ->
            scenario?.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            val added = runBlocking { library.add(listOf(makeTextPdf(work.resolve("$tag.pdf")))).single() }
            scenario?.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            compose.waitUntil(10_000) { model().libraryState.files.any { it.id == added.id } }
        }
    }

    @Test fun searchTextSurvivesOpeningAResult() {
        val stored = runBlocking { library.add(listOf(makeTextPdf(work.resolve("$tag.pdf")))).single() }
        home { model ->
            onUi { model().tab = Tab.FILES }
            compose.onNode(hasSetTextAction()).performTextInput(tag)
            compose.onNode(hasText(tag) and hasSetTextAction().not()).performClick()
            compose.waitUntil(15_000) { (model().route as? Route.Detail)?.document?.id == stored.id }
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).assertTextContains(tag)
            onUi { model().tab = Tab.HOME }
            visible("See all").performScrollTo().performClick()
            compose.onAllNodesWithText(tag).filter(hasSetTextAction()).assertCountEquals(0)
        }
    }

    // Drawing

    @Test fun drawingStartsWhereTheFingerLandsAndATapLeavesADot() {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        home { model ->
            val markup = MarkupSession(emptyList(), source, null)
            onUi { model().push(Route.Markup(OpenDocument(source, FileKind.PDF, 2), markup)) }
            touchPage("Markup page 1") { tapAt(.5f, .5f) }
            assertEquals("A tap is not a highlight", 0, markup.marks.size)
            visible("Draw").performClick()
            touchPage("Markup page 1") { dragAcross(.3f, .6f, .8f) }
            touchPage("Markup page 1") { tapAt(.5f, .5f) }
            val (line, dot) = markup.marks.map { it as PdfMarkup.Ink }
            assertEquals("The line starts under the finger", .3f, line.points.first().x, .01f)
            assertEquals(.5f, dot.points.first().x, .01f)
            val saved = runBlocking { engine.saveMarkup(source, work.resolve("$tag dot.pdf"), listOf(dot)) }
            val page = engine.thumbnail(saved, 0, 1200)
            try { assertTrue("The dot is on the saved page", android.graphics.Color.red(page.getPixel(page.width / 2, page.height / 2)) < 150) }
            finally { page.recycle() }
            onUi { model().pop() }

            val redaction = RedactionSession()
            onUi { model().push(Route.RedactPdf(OpenDocument(source, FileKind.PDF, 2), redaction)) }
            touchPage("Redaction page 1") { dragAcross(.3f, .6f, .4f, bottom = .5f) }
            val box = redaction.marks.getValue(0).single()
            assertEquals("The box starts under the finger", .3f, box.left, .01f)
            assertEquals(.4f, box.top, .01f)
        }
    }

    @Test fun clearingTheSignatureWithAFingerOnThePadIsSafe() {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        home { model ->
            val form = FillSession(emptyList(), canPlaceMarks = true)
            onUi { model().push(Route.Fill(OpenDocument(source, FileKind.PDF, 2), form)) }
            visible("Sign").performClick()
            val label = visible("Draw your signature").fetchSemanticsNode().boundsInRoot
            val pad = compose.onNode(isRoot() and hasAnyDescendant(hasText("Draw your signature")))
            pad.performTouchInput { down(0, Offset(label.center.x, label.top - label.height * 3)); advanceEventTime(60) }
            visible("Clear").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            pad.performTouchInput { moveTo(0, Offset(label.center.x + 40f, label.top - label.height * 3)); up(0) }
            compose.waitForIdle()
            assertEquals("A finger resting on the pad while Clear is tapped", 0, form.signature.strokes.size)
            visible("Cancel").performClick()
            onUi { model().pop() }
        }
    }

    private fun touchPage(description: String, gesture: TouchInjectionScope.() -> Unit) {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(description).performTouchInput(gesture)
        compose.waitForIdle()
    }

    private fun TouchInjectionScope.tapAt(x: Float, y: Float) { down(percentOffset(x, y)); advanceEventTime(60); up() }

    private fun TouchInjectionScope.dragAcross(left: Float, right: Float, top: Float, bottom: Float = top) {
        down(percentOffset(left, top))
        for (step in 1..20) moveTo(percentOffset(left + (right - left) * step / 20, top + (bottom - top) * step / 20))
        up()
    }

    // Messages and status

    @Test fun anUnreachablePrinterIsNotReportedAsAFileProblem() {
        home { model ->
            onUi { model().connectNetworkDevice(NetworkDeviceKind.PRINTER, "printer.invalid") }
            compose.waitUntil(40_000) { model().error != null }
            assertTrue(model().error.orEmpty(), "reach this device" in model().error.orEmpty())
        }
    }

    @Test fun runningOutOfMemoryIsReportedAndKeepsTheOpenWork() {
        val heavy = object : AbstractList<File>() {
            override val size get() = 2
            override fun get(index: Int): File = throw OutOfMemoryError("Too large for this test")
        }
        home { model ->
            onUi { model().push(Route.CreateTextPdf(TextPdfDraft(initialName = tag))); model().merge(PdfMergeDraft(initial = heavy)) }
            compose.waitUntil(20_000) { model().error != null }
            assertTrue(model().error.orEmpty(), "memory" in model().error.orEmpty())
            assertTrue(model().route is Route.CreateTextPdf)
        }
    }

    @Test fun aRestartedPrintJobLeavesFailed() {
        val failed = PrintHistoryEntry("local", "system", "Test", 1, 100L, PrintJobInfo.STATE_FAILED)
        assertEquals("Printing", refreshPrintHistory(listOf(failed), mapOf("system" to PrintJobInfo.STATE_STARTED), 60_000L).single().statusLabel)
        assertEquals("Failed", refreshPrintHistory(listOf(failed), emptyMap(), 60_000L).single().statusLabel)
    }

    @Test fun renamingWithAnExtensionDoesNotDoubleIt() = runBlocking {
        val stored = library.add(listOf(makeTextPdf(work.resolve("$tag.pdf")))).single()
        library.rename(stored.id, "$tag new.PDF")
        assertEquals("$tag new.pdf", library.files().single { it.id == stored.id }.file.name)
        library.rename(stored.id, "$tag v1.2")
        assertEquals("$tag v1.2.pdf", library.files().single { it.id == stored.id }.file.name)
    }

    private var scenario: ActivityScenario<MainActivity>? = null

    private fun home(steps: (() -> WorkspaceModel) -> Unit) = ActivityScenario.launch(MainActivity::class.java).use { launched ->
        scenario = launched
        visible("Scan document").assertIsDisplayed()
        model(launched)
        steps { model(launched) }
    }

    private fun recreate() { scenario?.recreate(); compose.waitForIdle() }
    private fun onUi(action: () -> Unit) { scenario?.onActivity { action() }; compose.waitForIdle() }

    private fun model(scenario: ActivityScenario<MainActivity>): WorkspaceModel {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return checkNotNull(current)
        scenario.onActivity { current = ViewModelProvider(it as ComponentActivity)[WorkspaceModel::class.java] }
        return checkNotNull(current)
    }
    private var current: WorkspaceModel? = null

    private fun uri(file: File): Uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)

    private fun share(uris: List<Uri>, mime: String): Intent = Intent(app, MainActivity::class.java).apply {
        action = if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
        type = mime
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri("Test share", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }

    private fun visible(text: String): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodesWithText(text).onFirst()
    }

    private class NamedFile(private val file: File, private val shown: String, private val mime: String) : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = mime
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(shown)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
}
