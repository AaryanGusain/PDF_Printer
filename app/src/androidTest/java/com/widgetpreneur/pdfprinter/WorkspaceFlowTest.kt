package com.widgetpreneur.pdfprinter

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WorkspaceFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val access = app.getSharedPreferences("access", 0)
    private val workspace = app.getSharedPreferences("workspace", 0)
    private var oldAccess: Boolean? = null
    private var oldOnboarding: Boolean? = null
    private var oldRecents: String? = null
    private var oldConversions: String? = null
    private var oldReadingPositions: String? = null
    private val savedIds = mutableListOf<String>()

    @Before fun rememberPreferences() {
        PDFBoxResourceLoader.init(app)
        oldAccess = access.all["preview_unlocked"] as? Boolean
        oldOnboarding = workspace.all["onboarding_finished"] as? Boolean
        oldRecents = workspace.getString("recents", null)
        oldConversions = workspace.getString("conversions", null)
        oldReadingPositions = workspace.getString("pdf_reading_positions", null)
    }

    @After fun restorePreferences() = runBlocking {
        access.edit().apply {
            if (oldAccess == null) remove("preview_unlocked") else putBoolean("preview_unlocked", oldAccess!!)
        }.commit()
        workspace.edit().apply {
            if (oldOnboarding == null) remove("onboarding_finished") else putBoolean("onboarding_finished", oldOnboarding!!)
            putString("recents", oldRecents)
            putString("conversions", oldConversions)
            putString("pdf_reading_positions", oldReadingPositions)
        }.commit()
        val library = DocumentLibrary(app)
        savedIds.forEach { library.delete(it) }
    }

    @Test fun onboardingAndTestAccessPersist() {
        access.edit().remove("preview_unlocked").commit()
        workspace.edit().remove("onboarding_finished").commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            visible("ALL YOUR\nDOCUMENT TOOLS").assertIsDisplayed()
            visible("CONTINUE").performClick()
            visible("CREATE & EDIT\nPDFs").assertIsDisplayed()
            visible("Create PDFs").assertIsDisplayed()
            visible("Edit & sign").assertIsDisplayed()
            visible("Scan paper").assertIsDisplayed()
            visible("Organize & convert").assertIsDisplayed()
            val continueButton = visible("CONTINUE")
            compose.mainClock.autoAdvance = false
            try {
                continueButton.performClick()
                compose.mainClock.advanceTimeBy(350)
                compose.onNodeWithText("PRINTERS ON YOUR NETWORK").assertIsDisplayed()
                compose.onNodeWithText("SEARCHING\nFOR PRINTER").assertIsDisplayed()
                // No time that passes may turn into a printer or into the page with the prices.
                compose.mainClock.advanceTimeBy(30_000)
                compose.onNodeWithText("PRINTERS ON YOUR NETWORK").assertIsDisplayed()
                compose.onNodeWithText("PRINTER\nFOUND").assertDoesNotExist()
            } finally {
                compose.mainClock.autoAdvance = true
            }
            visible("CONTINUE").performClick()
            visible("SUBSCRIPTION PREVIEW · EXAMPLE U.S. PRICES").assertIsDisplayed()
            visible("START 3-DAY FREE TRIAL").assertIsEnabled()
            visible("3 days free, then \$6.99 per week. Auto-renews. Cancel in Google Play.").assertIsDisplayed()
            visible("Yearly").performClick()
            scenario.recreate()
            visible("\$49.99 per year starting today. Auto-renews. Cancel in Google Play.").assertIsDisplayed()
            compose.onNodeWithText("START 3-DAY FREE TRIAL").assertDoesNotExist()
            visible("SUBSCRIBE YEARLY").performClick()
            visible("Scan document").assertIsDisplayed()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            visible("Scan document").assertIsDisplayed()
        }
    }

    @Test fun savedFilesRemainReadableAndExportableWithoutPremium() {
        access.edit().remove("preview_unlocked").commit()
        workspace.edit().putBoolean("onboarding_finished", true).commit()
        val title = "Saved before expiry " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val work = library.scratch()
        try {
            runBlocking {
                savedIds += library.add(listOf(makeTextPdf(work.resolve("$title.pdf")))).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                visible("Open My Files").performClick()
                visible(title).performClick()
                visible("Page 1 of 2").assertIsDisplayed()
                visible("Share").assertIsDisplayed()
                compose.onNodeWithText("Print").assertDoesNotExist()
                compose.onNodeWithText("Edit").assertDoesNotExist()
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Save to Files").assertIsEnabled()
                compose.onNodeWithText("Export editable file").assertDoesNotExist()
                scenario.recreate()
                visible("Share").assertIsDisplayed()
            }
        } finally { work.deleteRecursively() }
    }

    @Test fun addsSignsReordersAndSavesFromThePrintJob() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Print job fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val work = library.scratch()
        try {
            runBlocking {
                savedIds += library.add(listOf(makeTextPdf(work.resolve("$title.pdf")))).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("More print options").performClick()
                visible("Build a print job").performClick()
                visible("Scan").assertIsEnabled()
                visible("Add files").performClick()
                visible("My Files").performClick()
                visible("$title.pdf").performClick()
                visible("Add selected files").performClick()
                visible("2 pages · 2 sheets").assertIsDisplayed()
                visible("Reorder").performClick()
                visible("Move later").performClick()
                visible("Page 2 of 2").assertIsDisplayed()
                visible("Sign").performClick()
                visible("Type").performClick()
                compose.onNode(hasSetTextAction()).performTextInput("Sample Person")
                visible("Place signature").performClick()
                compose.waitUntil(timeoutMillis = 15_000) {
                    compose.onAllNodesWithContentDescription("Page to edit").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("Page to edit").performTouchInput { click(center) }
                compose.onNodeWithContentDescription("Placed signature").assertIsDisplayed()
                visible("Done").performClick()
                compose.waitUntil(timeoutMillis = 15_000) {
                    compose.onAllNodesWithContentDescription("Print sheet 2").fetchSemanticsNodes().isNotEmpty()
                }
                visible("Save PDF").performClick()
                visible("Print PDF saved to My Files").assertIsDisplayed()
                val saved = runBlocking { library.files().first { it.title.startsWith("Print job") && it.id !in savedIds } }
                savedIds += saved.id
                PdfEngine(app).load(saved.file).use { pdf ->
                    check(pdf.numberOfPages == 2)
                    val text = com.tom_roush.pdfbox.text.PDFTextStripper()
                    text.startPage = 2
                    text.endPage = 2
                    check("Quarterly report" in text.getText(pdf))
                }
            }
        } finally { work.deleteRecursively() }
    }

    @Test fun editAndExportFromTheWorkspace() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "UI Fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val fixture = Files.createTempDirectory(app.cacheDir.toPath(), "flow-test-").toFile()
        try {
            runBlocking {
                val pdf = makeFixture(PdfEngine(app), fixture, "$title.pdf")
                savedIds += library.add(listOf(pdf)).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                visible("Edit").performClick()
                visible("Add Text").performClick()
                compose.onNode(hasSetTextAction()).performTextInput("Reviewed")
                visible("Place").performClick()
                visible("Place in center").performClick()
                visible("Save a Copy").performClick()
                visible("$title Edited").assertIsDisplayed()
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Export to Images").performClick()
                visible("2 JPEGs saved to My Files, in the folder “$title Edited”.").assertIsDisplayed()
                visible("Share images").assertIsDisplayed()
            }
        } finally {
            runBlocking {
                savedIds += library.files().filter { it.title.startsWith(title) }.map { it.id }
                library.snapshot().folders.filter { it.name.startsWith(title) }.forEach { library.deleteFolder(it.id) }
            }
            fixture.deleteRecursively()
        }
    }

    @Test fun pinchZoomsPdfAndPhotoPreviewsAndReturnsToFit() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Zoom Fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val fixture = Files.createTempDirectory(app.cacheDir.toPath(), "zoom-test-").toFile()
        try {
            runBlocking {
                val pdf = makeFixture(PdfEngine(app), fixture, "$title.pdf")
                val image = fixture.resolve("$title Photo.png")
                fixture.resolve("Landscape.png").copyTo(image)
                savedIds += library.add(listOf(pdf, image)).map { it.id }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                checkPinch("PDF page 1")
                compose.onNodeWithContentDescription("Back").performClick()
                visible("$title Photo").performClick()
                checkPinch("Image preview")
            }
        } finally {
            fixture.deleteRecursively()
        }
    }

    @Test fun browsesJumpsSearchesAndResumesPdfPages() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Reader QA " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val scratch = library.scratch()
        try {
            val file = scratch.resolve("$title.pdf")
            PDDocument().use { pdf ->
                for (number in 1..12) {
                    val page = PDPage(if (number == 12) PDRectangle(792f, 250f) else PDRectangle.LETTER)
                    pdf.addPage(page)
                    PDPageContentStream(pdf, page).use { stream ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 24f)
                        stream.newLineAtOffset(48f, page.mediaBox.height - 75f)
                        stream.showText(if (number == 8) "Unique navigation keyword" else "Reader fixture page $number")
                        stream.endText()
                    }
                }
                pdf.save(file)
            }
            savedIds += runBlocking { library.add(listOf(file)).single().id }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                visible("My Files").performClick()
                visible(title).performClick()
                readerPage(1)
                compose.onNodeWithContentDescription("Previous page").assertIsNotEnabled()
                compose.onNodeWithContentDescription("Next page").performClick()
                readerPage(2)
                compose.onNodeWithContentDescription("Previous page").performClick()
                readerPage(1).performTouchInput {
                    down(Offset(center.x, height * .9f))
                    repeat(8) { step -> moveTo(Offset(center.x, height * (.8f - step * .1f)), delayMillis = 70) }
                    advanceEventTime(180)
                    up()
                }
                readerPage(2)

                compose.onNodeWithContentDescription("Page thumbnails").performClick()
                compose.onNodeWithContentDescription("Go to page 2").assertIsSelected()
                val grid = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasContentDescription("Go to page 2")))
                grid.performScrollToIndex(10)
                compose.onNodeWithContentDescription("Go to page 11").performClick()
                readerPage(11)

                visible("Page 11 of 12").performClick()
                val pageNumber = compose.onNode(hasSetTextAction() and hasText("Page number"))
                pageNumber.performTextReplacement("13")
                visible("Go").performClick()
                visible("Page number must be between 1 and 12.").assertIsDisplayed()
                pageNumber.performTextReplacement("12")
                pageNumber.performImeAction()
                readerPage(12)
                compose.onNodeWithContentDescription("Next page").assertIsNotEnabled()
                scenario.recreate()
                readerPage(12)

                compose.onNodeWithContentDescription("Find in PDF").performClick()
                val search = compose.onNode(hasSetTextAction())
                search.performTextReplacement("Unique navigation keyword")
                search.performImeAction()
                visible("1 of 1 matches").assertIsDisplayed()
                visible("Open page").performSemanticsAction(SemanticsActions.OnClick)
                visible(title).assertIsDisplayed()
                readerPage(8)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                readerPage(8)
            }
        } finally {
            scratch.deleteRecursively()
        }
    }

    private fun readerPage(page: Int): SemanticsNodeInteraction {
        visible("Page $page of 12").assertIsDisplayed()
        val image = hasContentDescription("PDF page $page")
        try { compose.waitUntil(timeoutMillis = 12_000) { compose.onAllNodes(image).fetchSemanticsNodes().isNotEmpty() } }
        catch (failure: ComposeTimeoutException) {
            // Seen once in more than a hundred runs, and not explained yet.
            val shown = compose.onAllNodes(hasText("Page", substring = true) or hasContentDescription("page", substring = true, ignoreCase = true))
                .fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text) }
            throw AssertionError("Page $page is not on the screen, but $shown", failure)
        }
        return compose.onNode(image).assertIsDisplayed()
    }

    private fun checkPinch(description: String) {
        val page = compose.onNodeWithContentDescription(description)
        val fit = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100% zoom")
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodes(hasContentDescription(description) and fit).fetchSemanticsNodes().isNotEmpty()
        }
        page.performTouchInput {
            pinch(center - Offset(70f, 0f), center - Offset(180f, 0f),
                center + Offset(70f, 0f), center + Offset(180f, 0f), durationMillis = 450L)
        }
        val zoom = page.fetchSemanticsNode().config[SemanticsProperties.StateDescription].substringBefore('%').toInt()
        check(zoom in 240..270) { "$description zoomed to $zoom%" }
        page.performTouchInput {
            pinch(center - Offset(180f, 0f), center - Offset(65f, 0f),
                center + Offset(180f, 0f), center + Offset(65f, 0f), durationMillis = 450L)
        }
        page.assert(fit)
    }

    @Test fun conversionUsesChosenNameAndListsResultInHistory() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val name = "Conversion Fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val fixture = Files.createTempDirectory(app.cacheDir.toPath(), "conversion-test-").toFile()
        try {
            runBlocking {
                makeFixture(PdfEngine(app), fixture, "Input.pdf")
                val image = fixture.resolve("$name Image.png")
                fixture.resolve("Landscape.png").copyTo(image)
                savedIds += library.add(listOf(image)).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("Tools").performClick()
                visible("Images to PDF").performClick()
                visible("My Files").performClick()
                visible("$name Image.png").performClick()
                visible("Review page order").performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement("$name.PDF")
                visible("Create PDF").performClick()
                visible(name).assertIsDisplayed()
                check(runBlocking { library.files().any { it.file.name == "$name.pdf" } })
                repeat(2) { compose.onNodeWithContentDescription("Back").performClick() }
                visible("Conversion History").performScrollTo().performClick()
                visible(name).assertIsDisplayed()
            }
        } finally {
            runBlocking { savedIds += library.files().filter { it.title.startsWith(name) }.map { it.id } }
            fixture.deleteRecursively()
        }
    }

    @Test fun marksUpAndFindsTextInAScanThroughTheViewer() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Review Fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val fixture = Files.createTempDirectory(app.cacheDir.toPath(), "review-flow-").toFile()
        try {
            runBlocking {
                val scan = makeReviewScan(PdfEngine(app), fixture, title)
                savedIds += library.add(listOf(scan)).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                compose.onNodeWithContentDescription("Markup").performClick()
                val page = compose.onNodeWithContentDescription("Markup page 1")
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithContentDescription("Markup page 1").fetchSemanticsNodes().isNotEmpty()
                }
                page.performTouchInput { swipe(Offset(width * .12f, height * .16f), Offset(width * .70f, height * .16f)) }
                visible("Draw").performClick()
                page.performTouchInput { swipe(Offset(width * .10f, height * .30f), Offset(width * .74f, height * .32f)) }
                visible("Comment").performClick()
                page.performTouchInput { click(Offset(width * .77f, height * .34f)) }
                compose.onNode(hasSetTextAction()).performTextInput("Confirm the invoice date")
                visible("Save comment").performClick()
                compose.onNodeWithContentDescription("Undo").performClick()
                compose.onNodeWithContentDescription("Redo").performClick()
                compose.onNodeWithContentDescription("View comments (1)").performClick()
                visible("Confirm the invoice date").assertIsDisplayed()
                visible("Done").performClick()
                visible("Save marked-up copy").performClick()
                visible("$title Marked Up").assertIsDisplayed()

                compose.onNodeWithContentDescription("Find in PDF").performClick()
                visible("Save searchable PDF").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextReplacement("INVOICE")
                visible("1 of 2 matches").assertIsDisplayed()
                compose.onNodeWithContentDescription("Next match").performClick()
                visible("2 of 2 matches").assertIsDisplayed()
                compose.onNodeWithContentDescription("Previous match").performClick()
                visible("1 of 2 matches").assertIsDisplayed()
                visible("Save searchable PDF").performClick()
                visible("$title Searchable").assertIsDisplayed()
                runBlocking {
                    val output = library.files().single { it.title == "$title Searchable" }
                    val engine = PdfEngine(app)
                    engine.load(output.file).use { pdf ->
                        check(pdf.getPage(0).annotations.map { it.subtype } == listOf("Highlight", "Ink", "Text"))
                    }
                    check(engine.indexPdf(output.file).scannedPages == 0)
                }
            }
        } finally {
            runBlocking { savedIds.addAll(library.files().filter { it.title.startsWith(title) }.map { it.id }.filterNot { it in savedIds }) }
            fixture.deleteRecursively()
        }
    }

    @Test fun editsExistingPdfTextAndPreviewsTheCombinedPrintSheet() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Content Fixture " + UUID.randomUUID().toString().take(8)
        val library = DocumentLibrary(app)
        val folder = library.scratch()
        try {
            runBlocking {
                val source = makeTextPdf(folder.resolve("$title.pdf"))
                savedIds += library.add(listOf(source)).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Edit existing content").performClick()
                compose.waitUntil(timeoutMillis = 20_000) {
                    compose.onAllNodesWithContentDescription("List editable objects").fetchSemanticsNodes()
                        .any { androidx.compose.ui.semantics.SemanticsProperties.Disabled !in it.config }
                }
                compose.onNodeWithContentDescription("List editable objects").performClick()
                visible("Quarterly report").performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement("Quarterly invoice")
                visible("Apply").performClick()
                compose.waitUntil(timeoutMillis = 20_000) {
                    compose.onAllNodesWithContentDescription("Edit content page 1").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText("Save edited copy").fetchSemanticsNodes()
                            .any { androidx.compose.ui.semantics.SemanticsProperties.Disabled !in it.config }
                }
                visible("Save edited copy").performClick()
                visible("$title Edited").assertIsDisplayed()
                val revised = runBlocking { library.files().single { it.title == "$title Edited" } }
                PdfEngine(app).load(revised.file).use {
                    check("Quarterly invoice" in com.tom_roush.pdfbox.text.PDFTextStripper().getText(it))
                }
                visible("Print").performClick()
                visible("Print options").performClick()
                visible("A4").performClick()
                visible("Landscape").performClick()
                visible("2").performClick()
                visible("Apply").performClick()
                visible("2 pages · 1 sheet").assertIsDisplayed()
                compose.waitUntil(timeoutMillis = 20_000) {
                    compose.onAllNodesWithContentDescription("First print sheet").fetchSemanticsNodes().isNotEmpty()
                }
                visible("Choose printer").assertIsEnabled()
            }
        } finally {
            runBlocking {
                savedIds.addAll(library.files().filter { it.title.startsWith(title) }.map { it.id }.filterNot { it in savedIds })
            }
            folder.deleteRecursively()
        }
    }

    @Test fun organizesMultipleFilesAndRestoresFromRecentlyDeleted() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val name = "Folder QA " + UUID.randomUUID().toString().take(6)
        val library = DocumentLibrary(app)
        val folder = library.scratch()
        try {
            runBlocking {
                val originals = listOf("First", "Second").map { makeTextPdf(folder.resolve("$name $it.pdf")) }
                savedIds += library.add(originals).map { it.id }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible("Select").performClick()
                visible("$name First").performClick()
                visible("$name Second").performClick()
                visible("2 selected").assertIsDisplayed()
                visible("Move").performClick()
                visible("Create folder and move").performClick()
                compose.onNode(hasSetTextAction() and hasText("Folder name")).performTextInput(name)
                visible("Create and move").performClick()
                visible(name).performClick()
                visible("$name First").assertIsDisplayed()
                visible("Select").performClick()
                visible("Select all").performClick()
                visible("Favorite").performClick()
                visible("Favorites").performClick()
                visible("$name Second").assertIsDisplayed()
                visible("Select").performClick()
                visible("$name First").performClick()
                visible("$name Second").performClick()
                visible("Trash").performClick()
                visible("Recently Deleted").performClick()
                visible("$name First").assertIsDisplayed()
                compose.onNodeWithContentDescription("Actions for $name First").performClick()
                visible("Restore").performClick()
                compose.onNodeWithContentDescription("Actions for $name Second").performClick()
                visible("Delete permanently").performClick()
                visible("Permanently delete 1 file?").assertIsDisplayed()
                visible("Delete permanently").performClick()
                visible("Recently Deleted is empty").assertIsDisplayed()
                visible("All files").performClick()
                visible(name).performClick()
                visible("$name First").assertIsDisplayed()
                compose.onNodeWithText("$name Second").assertDoesNotExist()
            }
            runBlocking {
                val snapshot = library.snapshot()
                val restored = snapshot.files.single { it.title == "$name First" }
                check(snapshot.placement(restored.id).favorite)
                check(snapshot.folders.single { it.name == name }.id == snapshot.placement(restored.id).folderId)
            }
        } finally {
            runBlocking { library.snapshot().folders.filter { it.name == name }.forEach { library.deleteFolder(it.id) } }
            folder.deleteRecursively()
        }
    }

    @Test fun protectsUnlocksAndRedactsCopiesThroughTheDocumentViewer() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val title = "Protection QA " + UUID.randomUUID().toString().take(7)
        val library = DocumentLibrary(app)
        val work = library.scratch()
        val password = "sample-password-651"
        try {
            runBlocking {
                val source = makeTextPdf(work.resolve("$title.pdf"))
                savedIds += library.add(listOf(source)).single().id
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("My Files").performClick()
                visible(title).performClick()
                visible("Page 1 of 2").assertIsDisplayed()
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Protect with password").performClick()
                compose.onNode(hasSetTextAction() and hasText("New password")).performTextReplacement(password)
                compose.onNode(hasSetTextAction() and hasText("Confirm password")).performTextReplacement(password)
                visible("Save protected copy").performScrollTo().performClick()
                visible("Saved to My Files as “$title Protected.pdf”").assertIsDisplayed()
                visible("Password protected").assertIsDisplayed()
                // Closed and opened again, it asks for the password.
                compose.onNodeWithContentDescription("Back").performClick()
                visible("$title Protected").performClick()
                visible("Unlock protected PDF").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextReplacement("wrong-value")
                visible("Unlock PDF").performClick()
                visible("That password didn’t match. Try again.").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextReplacement(password)
                visible("Unlock PDF").performClick()
                visible("Password protected").assertIsDisplayed()
                compose.onNodeWithContentDescription("Page thumbnails").performClick()
                compose.onNodeWithContentDescription("Go to page 2").performClick()
                visible("Page 2 of 2").assertIsDisplayed()
                compose.onNodeWithContentDescription("Previous page").performClick()
                visible("Page 1 of 2").assertIsDisplayed()
                visible("Print").assertIsDisplayed()
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Redact permanently").performClick()
                val page = compose.onNodeWithContentDescription("Redaction page 1")
                compose.waitUntil(timeoutMillis = 15_000) {
                    compose.onAllNodesWithContentDescription("Redaction page 1").fetchSemanticsNodes().isNotEmpty()
                }
                page.performTouchInput { swipe(Offset(width * .09f, height * .085f), Offset(width * .55f, height * .24f)) }
                visible("1 area marked").assertIsDisplayed()
                visible("Save redacted copy").performClick()
                visible("Apply and save").performClick()
                visible("Saved to My Files as “$title Redacted.pdf”").assertIsDisplayed()
                compose.onNodeWithContentDescription("Back").performClick()
                visible("$title Redacted").performClick()
                visible("Unlock protected PDF").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextReplacement(password)
                visible("Unlock PDF").performClick()
                visible("Password protected").assertIsDisplayed()
                visible("Page 1 of 2").assertIsDisplayed()
            }
            runBlocking {
                val protected = library.files().single { it.title == "$title Redacted" }
                val engine = PdfEngine(app)
                check(runCatching { engine.pdfAccess(protected.file) }.exceptionOrNull() is PdfPasswordRequired)
                engine.load(protected.file, password).use {
                    check(it.isEncrypted && com.tom_roush.pdfbox.text.PDFTextStripper().getText(it).isBlank())
                }
            }
        } finally {
            runBlocking {
                val snapshot = library.snapshot()
                savedIds.addAll((snapshot.files + snapshot.recentlyDeleted).filter { it.title.startsWith(title) }
                    .map { it.id }.filterNot { it in savedIds })
            }
            work.deleteRecursively()
        }
    }

    private fun visible(text: String): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text)
    }
}
