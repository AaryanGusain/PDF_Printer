package com.widgetpreneur.pdfprinter

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** PDFs whose owner allows some things and not others. Most of them open without a password. */
@RunWith(AndroidJUnit4::class)
class RestrictedPdfTest : WorkspaceTest() {
    private fun protect(source: File, name: String, password: String = "", bits: Int = 256, aes: Boolean = true, allow: AccessPermission.() -> Unit): File =
        work.resolve("$tag $name.pdf").also { output ->
            engine.load(source).use { pdf ->
                val nothing = AccessPermission().apply {
                    setCanModify(false); setCanModifyAnnotations(false); setCanFillInForm(false); setCanAssembleDocument(false); setCanExtractContent(false)
                }
                pdf.protect(StandardProtectionPolicy("owner-secret", password, nothing.apply(allow)).apply { encryptionKeyLength = bits; isPreferAES = aes })
                pdf.save(output)
            }
        }

    private fun form(name: String = "Form", password: String = "") =
        protect(makeTextPdf(work.resolve("plain $name.pdf"), form = true), name, password) { setCanFillInForm(true) }

    /** What happens after a file was chosen in Android’s file picker. */
    private fun WorkspaceModel.importFiles(uris: List<Uri>, mode: SourceMode) { pendingMode = mode; consumeUris(uris) }

    private fun uri(file: File) = FileProvider.getUriForFile(app, app.packageName + ".files", file)

    @Test fun aFormThatMayBeFilledInOpensFromEveryPlace() {
        val file = form()
        val saved = stored(form("Saved"), 2)
        home {
            open<Route.Fill> { importFiles(listOf(uri(file)), SourceMode.FILL) }
            onUi { model.pop() }
            val item = runBlocking { library.files().filter { it.id == saved.id } }
            open<Route.Fill> { useSaved(item, SourceMode.FILL) }
            onUi { model.pop() }
            open<Route.Detail> { importFiles(listOf(uri(file)), SourceMode.OPEN) }
            compose.onNodeWithText("Fill & Sign").performClick()
            val session = arrived<Route.Fill>().session
            onUi { session.values = session.values + ("Name" to "Riley Parker") }
            visible("Save filled copy").performClick()
            val copy = arrived<Route.Detail>().document.file
            assertTrue("Riley Parker" in read(copy))
            onUi { while (model.route != null) model.pop() }
            open<Route.Detail> { receiveSharedFiles(listOf(uri(file))) }
            compose.onNodeWithText("Fill & Sign").performClick()
            arrived<Route.Fill>()
        }
    }

    @Test fun aRefusedToolSaysWhichRuleStopsItAndLeavesTheFileOpen() {
        val file = form()
        home {
            for ((mode, rule) in listOf(SourceMode.EDIT to "adding text or changing its pages", SourceMode.EXTRACT to "taking out pages",
                SourceMode.COMPRESS to "changing it", SourceMode.PDF_TO_IMAGES to "copying its content")) {
                onUi { model.importFiles(listOf(uri(file)), mode) }
                visible("The owner of this PDF doesn’t allow $rule", substring = true).assertIsDisplayed()
                onUi { model.dismissError() }
                val shown = arrived<Route.Detail>().document
                assertTrue("The file is in My Files", newFiles().any { it.id == shown.id })
                compose.onNodeWithContentDescription("PDF actions").performClick()
                visible("Unlock as owner").assertExists()
                onUi { model.pop() }
            }
            open<Route.Detail> { importFiles(listOf(uri(file)), SourceMode.OPEN) }
            compose.onNodeWithText("Mark up").performClick()
            visible("The owner of this PDF doesn’t allow adding marks", substring = true).assertIsDisplayed()
        }
    }

    @Test fun whatThisPdfDoesNotAllowIsGreyAndSaysWhy() {
        val locked = stored(protect(makeTextPdf(work.resolve("plain.pdf"), form = true), "Locked") { setCanPrint(false) }, 2)
        val free = stored(makeTextPdf(work.resolve("$tag free.pdf")), 2)
        fun openPdf(document: OpenDocument) = open<Route.Detail> { open(items.first { it.id == document.id }) }
        val refused = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not allowed by this PDF")
        home {
            onUi { model.reloadSavedState() }
            compose.waitUntil(patience) { model.items.any { it.id == locked.id } }
            openPdf(locked)
            val buttons = listOf("Find in PDF" to "searching", "Mark up" to "adding marks", "Fill & Sign" to "filling", "Print" to "printing", "Edit" to "adding text")
            fun button(name: String) = compose.onNode(hasClickAction() and (hasText(name) or hasContentDescription(name)))
            for ((name, reason) in buttons) {
                button(name).assertIsDisplayed().assert(refused).performClick()
                visible("The owner of this PDF doesn’t allow", substring = true).assertIsDisplayed()
                assertTrue("$name: ${model.error}", reason in model.error.orEmpty())
                visible("OK").performClick()
                assertTrue("$name leaves the PDF open", model.route is Route.Detail)
            }
            described("PDF actions").performClick()
            for (entry in listOf("Edit existing content", "PDF to Office", "Extract Pages", "Compress PDF", "PDF to Images")) {
                compose.onNode(hasClickAction() and hasText(entry)).performScrollTo().assert(refused)
            }
            onUi { model.pop() }
            openPdf(free)
            for ((name) in buttons) button(name).assertIsDisplayed().assert(!refused)
        }
    }

    @Test fun answersAreNotLockedWhereThePagesMustStayAsTheyAre() {
        val document = stored(form(), 2)
        home {
            onUi { model.reloadSavedState() }
            compose.waitUntil(patience) { model.items.any { it.id == document.id } }
            open<Route.Detail> { open(items.first { it.id == document.id }) }
            compose.onNodeWithText("Fill & Sign").performClick()
            val session = arrived<Route.Fill>().session
            visible("Lock the answers", substring = true)
            val lock = compose.onNode(isToggleable() and hasText("Lock the answers", substring = true))
            lock.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not allowed by this PDF")).performClick()
            visible("The owner of this PDF doesn’t allow changing its content", substring = true).assertIsDisplayed()
            visible("OK").performClick()
            lock.assertIsOff()
            onUi { session.values += ("Name" to "Riley Parker") }
            visible("Save filled copy").performClick()
            val copy = arrived<Route.Detail>().document.file
            assertEquals("Riley Parker", engine.readFill(copy).fields.single().value)
        }
    }

    @Test fun aToolAsksForThePasswordAndGoesOnFromThere() {
        val file = form("Locked", password = "reader-secret")
        home {
            val prompt = open<Route.UnlockPdf> { importFiles(listOf(uri(file)), SourceMode.FILL) }
            onUi { model.unlockPdf(prompt, "reader-secret") }
            val session = arrived<Route.Fill>().session
            onUi { session.values = session.values + ("Name" to "Riley Parker") }
            visible("Save filled copy").performClick()
            val copy = arrived<Route.Detail>().document
            described("PDF page 1").assertIsDisplayed()
            assertTrue("The copy still needs the password", runCatching { PdfEngine(app).pdfAccess(copy.file) }.exceptionOrNull() is PdfPasswordRequired)
            assertTrue("Riley Parker" in engine.load(copy.file, "reader-secret").use { it.visibleText() })
        }
    }

    @Test fun aMergeNamesTheProtectedFile() {
        val file = form()
        val other = makeTextPdf(work.resolve("$tag other.pdf"))
        home {
            onUi { model.importFiles(listOf(uri(other), uri(file)), SourceMode.MERGE) }
            visible("“${file.nameWithoutExtension}” is protected", substring = true).assertIsDisplayed()
        }
    }

    @Test fun copiesKeepThePasswordsAndLimitsOfTheOriginal() = runBlocking {
        val plain = makeTextPdf(work.resolve("plain.pdf"), form = true)
        for ((bits, aes) in listOf(40 to false, 128 to false, 128 to true, 256 to true)) for (password in listOf("", "reader-secret")) {
            val kind = "$bits bits, AES $aes, password “$password”"
            val source = protect(plain, "$bits $aes $password", password, bits, aes) { setCanFillInForm(true); setCanAssembleDocument(true); setCanExtractContent(true) }
            if (password.isNotEmpty()) engine.rememberPassword(source, password)
            val filled = engine.saveFill(source, work.resolve("Filled $bits $aes $password.pdf"), mapOf("Name" to "Riley Parker"), emptyList())
            val extracted = engine.extractPages(source, setOf(1), work.resolve("Extracted $bits $aes $password.pdf"))
            for ((copy, words) in listOf(filled to "Riley Parker", extracted to "Page two notes")) {
                assertFalse("$kind: readable in the file itself", String(copy.readBytes(), Charsets.ISO_8859_1).contains("(Riley Parker)"))
                engine.load(copy, password).use { pdf ->
                    val text = pdf.visibleText()
                    assertTrue("$kind: $text", words.replace(" ", "") in text.filterNot(Char::isWhitespace)) // The second page is turned.
                    val rights = pdf.currentAccessPermission
                    assertTrue(kind, rights.canFillInForm() && !rights.canModify() && !rights.canModifyAnnotations() && !rights.isOwnerPermission)
                }
                assertTrue("$kind: the owner password still works", engine.load(copy, "owner-secret").use { it.currentAccessPermission.isOwnerPermission })
                if (password.isNotEmpty()) assertTrue(kind, runCatching { engine.load(copy, "") }.exceptionOrNull() is PdfPasswordRequired)
            }
        }
    }

    @Test fun aSignatureGoesOnTopWhereTheContentMustStayAsItIs() = runBlocking {
        val source = protect(makeTextPdf(work.resolve("plain.pdf"), form = true), "Notes") { setCanModifyAnnotations(true) }
        assertTrue(engine.readFill(source).canPlaceMarks)
        val ink = android.graphics.Bitmap.createBitmap(120, 24, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLACK) }
        val signed = engine.saveFill(source, work.resolve("Signed.pdf"), emptyMap(), listOf(FillMark(0, .22f, .72f, .31f, ink, "Signature"), FillMark(1, .22f, .72f, .31f, ink, "Signature")))
        engine.load(signed).use { pdf ->
            assertEquals(listOf(1, 1), pdf.pages.map { page -> page.annotations.count { it.subtype == "Stamp" } })
            assertNotNull(pdf.document.trailer.getDictionaryObject(COSName.ENCRYPT))
        }
        for (page in 0..1) {
            val shown = engine.thumbnail(signed, page, 600)
            assertTrue("Page ${page + 1}", shown.ink(PageRegion(.18f, .715f, .26f, .725f)) > .95f)
        }
        val printed = work.resolve("Print.pdf")
        printed.outputStream().use { engine.writePrintPages(signed, listOf(1), it) }
        assertTrue("On paper", engine.thumbnail(printed, 0, 600).ink(PageRegion(.18f, .715f, .26f, .725f)) > .95f)
    }

    /** The app can be ended while Android’s print window is open. Then nothing of the PDF may lie around without its password. */
    @Test fun aPrintJobOfAProtectedPdfKeepsItsPassword() {
        val document = stored(protect(makeTextPdf(work.resolve("plain.pdf")), "Secret", "open me") { setCanPrint(true); setCanPrintFaithful(true) }, 2)
        val folders = File(app.cacheDir, "transfers")
        val before = folders.list().orEmpty().toSet()
        home {
            onUi { model.engine.rememberPassword(document.file, "open me") }
            onUi { model.sendPrint(PrintSetup(listOf(document.file), 2, tag, protectedInput = true), listOf(0, 1)) }
            fun copies() = folders.listFiles().orEmpty().filter { it.name !in before }.flatMap { it.walkTopDown() }.filter { it.name == "$tag.pdf" }
            compose.waitUntil("The print window is open", patience) { model.error != null || model.printHistory.any { it.title == tag } }
            val copy = copies().single()
            assertThrows(PdfPasswordRequired::class.java) { engine.pdfAccess(copy, "") }
            // Android still gets a job that every printer can read.
            val printed = work.resolve("printed.pdf")
            runBlocking { printed.outputStream().use { model.engine.writePrintPages(copy, listOf(0, 1), it) } }
            engine.load(printed).use { assertFalse(it.isEncrypted); assertEquals(2, it.numberOfPages) }
            assertTrue(read(printed).isNotBlank())
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            compose.waitUntil("The copy is gone when the print window is closed", 20_000) { !copy.exists() }
        }
    }
}
