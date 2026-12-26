package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.print.PrintJobInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The largest text and the largest display size of Android together, which leaves about 320 dp of width. */
@RunWith(AndroidJUnit4::class)
class LargeTextTest : WorkspaceTest() {
    private val problems = mutableListOf<String>()
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private var density = ""

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { String(it.readBytes()).trim() }

    @Before fun enlarge() {
        val metrics = app.resources.displayMetrics
        density = shell("wm density")
        shell("settings put system font_scale 2.0")
        shell("wm density " + minOf(metrics.widthPixels, metrics.heightPixels) * 160 / 320)
        Thread.sleep(1_500)
    }

    @After fun reduce() {
        shell("settings put system font_scale 1.0")
        shell(density.substringAfter("Override density: ", "").let { if (it.isEmpty()) "wm density reset" else "wm density $it" })
        Thread.sleep(1_500)
    }

    private val SemanticsNode.above get() = generateSequence(parent) { it.parent }
    private val SemanticsNode.control get() = SemanticsActions.OnClick in config
    private val SemanticsNode.scrolls get() = SemanticsActions.ScrollBy in config

    /** Notes every control that is cut off or outside the screen, and every text that is broken inside a word. File names may be shortened. */
    private fun look(screen: String) {
        compose.waitForIdle()
        // A dialog or a menu is a window of its own, and what lies behind it does not matter.
        val window = compose.onAllNodes(isRoot(), useUnmergedTree = true).onLast().fetchSemanticsNode().id
        fun SemanticsNode.onTop() = (above.lastOrNull() ?: this).id == window
        val words = SemanticsMatcher("words") { it.onTop() && SemanticsActions.GetTextLayoutResult in it.config && SemanticsActions.SetText !in it.config }
        for (node in compose.onAllNodes(words, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.firstOrNull() ?: continue
            val text = layout.layoutInput.text.text
            if (tag in text) continue
            val broken = (0 until layout.lineCount - 1).map(layout::getLineEnd)
                .any { it in 1 until text.length && text[it - 1].isLetterOrDigit() && text[it].isLetterOrDigit() }
            // Compose also reports an overflow when a short text has more room than it needs, so the lines are measured.
            val cut = layout.didOverflowHeight || layout.size.height > node.size.height || (0 until layout.lineCount)
                .any { layout.isLineEllipsized(it) || layout.wordsWidth(it) > layout.size.width + 1 }
            if (cut && (node.control || node.above.any { it.control })) problems += "$screen: “$text” is cut off"
            if (broken) problems += "$screen: “$text” is broken inside a word"
        }
        val controls = SemanticsMatcher("control") { it.onTop() && it.control && it.above.none { node -> node.scrolls } }
        for (node in compose.onAllNodes(controls, useUnmergedTree = true).fetchSemanticsNodes()) {
            val seen = node.boundsInRoot
            if (seen.width < node.size.width - 1 || seen.height < node.size.height - 1) problems += "$screen: “${node.name}” is partly outside the screen"
        }
    }

    /** From the first to the last letter of a line, without the space at its end and the room beside centred text. */
    private fun TextLayoutResult.wordsWidth(line: Int): Float {
        val start = getLineStart(line)
        val end = getLineEnd(line, visibleEnd = true)
        return if (end <= start) 0f else (start until end).map(::getBoundingBox).let { letters -> letters.maxOf { it.right } - letters.minOf { it.left } }
    }

    private val SemanticsNode.name: String get() = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        ?: config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: children.firstNotNullOfOrNull { it.name.ifEmpty { null } }.orEmpty()

    /** With the keyboard open, the buttons of a window have to stay above it. */
    private fun type(screen: String, vararg buttons: String) {
        compose.onAllNodes(hasSetTextAction()).onLast().reach().performClick()
        val info = automation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        automation.serviceInfo = info
        val keyboard = { automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { android.graphics.Rect().apply(it::getBoundsInScreen) }?.takeIf { it.height() > 200 } }
        compose.waitUntil(10_000) { keyboard() != null }
        Thread.sleep(600)
        look("$screen with keyboard")
        val top = keyboard()!!.top
        for (button in buttons) {
            val node = compose.onAllNodesWithText(button).onLast().fetchSemanticsNode()
            val bottom = node.positionOnScreen.y + node.size.height
            if (bottom > top) problems += "$screen: “$button” is behind the keyboard"
        }
    }

    private fun SemanticsNodeInteraction.reach() = apply { if (fetchSemanticsNode().above.any { it.scrolls }) performScrollTo() }

    private fun report() = assertTrue(problems.distinct().joinToString("\n"), problems.isEmpty())

    private fun closeDialog(button: String = "Cancel") { compose.onAllNodesWithText(button).onLast().performClick(); compose.waitForIdle() }

    @Test fun markupAndSigning() {
        val source = stored(asset("irs_fw9.pdf"), 6)
        home {
            open<Route.Markup> { markup(source) }
            described("Markup page 1")
            for (tool in listOf("Highlight", "Draw", "Comment")) {
                val chip = compose.onAllNodes((hasText(tool) or hasContentDescription(tool)) and hasClickAction()).onFirst()
                chip.assertIsDisplayed().performClick().assertIsSelected()
                look("Markup, $tool")
            }
            visible("Add at center").reach().performClick()
            type("Comment", "Save comment", "Cancel")
            closeDialog()
            onUi { model.pop() }
            val fill = open<Route.Fill> { fill(source) }.session
            described("Form page 1")
            look("Fill & Sign")
            onUi { fill.dialog = FillDialog.TEXT }
            type("Form text", "Place text", "Cancel"); closeDialog()
            onUi { fill.edit() }
            look("Form fields"); type("Form fields", "Apply fields", "Cancel"); closeDialog()
            onUi { fill.signature = SignatureDraft(); fill.dialog = FillDialog.SIGNATURE }
            for (mode in SignatureMode.entries) {
                visible(mode.label).reach().performClick()
                look("Signature, ${mode.label}")
            }
            visible(SignatureMode.TYPE.label).reach().performClick()
            type("Signature", "Place signature", "Cancel"); closeDialog()
            onUi { fill.pending = PendingMark(Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888), "Text", .1f) }
            look("Place on the form")
        }
        report()
    }

    @Test fun printedJobs() {
        val store = PrintHistoryStore(app)
        val before = store.load()
        val states = listOf(PrintJobInfo.STATE_COMPLETED, PrintJobInfo.STATE_FAILED, PrintJobInfo.STATE_BLOCKED)
        store.save(states.map { PrintHistoryEntry("$tag $it", "$tag $it", "Invoice $it", 1, System.currentTimeMillis(), it) })
        try {
            home {
                onUi { model.push(Route.PrintHistory) }
                visible("Clear history")
                for (index in states.indices) {
                    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
                    look("Print history")
                }
            }
        } finally { store.save(before) }
        report()
    }

    @Test fun printingAndConverting() {
        runBlocking { makeFixture(engine, work, "unused.pdf") }
        val photo = work.resolve("Landscape.png")
        val source = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        home {
            onUi { model.push(Route.ImageOrder(ImagePdfDraft(listOf(ImageInput(photo, tag), ImageInput(work.resolve("Portrait.png"), tag)), SourceMode.IMAGES_TO_PDF, null, null))) }
            look("Images to PDF")
            visible("PDF settings").reach().performClick()
            look("PDF settings")
            for (choice in PdfPaper.entries.map { it.label } + PdfMargin.entries.map { it.label } + ImagePdfQuality.entries.map { it.label })
                compose.onAllNodesWithText(choice).onLast().reach().assertIsDisplayed()
            closeDialog("Done")
            onUi { model.pop(); model.push(Route.PreparePrint(PrintSetup(listOf(source.file), 2, tag))) }
            visible("Print options"); look("Print")
            visible("Print options").reach().performClick()
            look("Print options"); type("Print options", "Apply", "Cancel"); closeDialog()
            onUi { model.pop(); model.push(Route.PreparePrint(PrintSetup(listOf(photo, work.resolve("Portrait.png")), 2, tag))) }
            visible("Adjust photos"); look("Print photos")
            visible("Adjust photos").reach().performClick()
            look("Adjust photos"); closeDialog()
            onUi { model.pop(); model.startPrintJob(); model.acceptScan(android.net.Uri.fromFile(makeTextPdf(work.resolve("Job.pdf"))), forPrintJob = true) }
            visible("Print preview"); look("Print job")
            visible("Reorder").reach().performClick(); visible("Move earlier"); look("Reorder pages")
            onUi { while (model.route != null) model.pop() }
            onUi { model.push(Route.EditableFormats(source)) }; look("Editable formats")
            onUi { model.pop(); model.push(Route.CreateTextPdf(TextPdfDraft(initialName = tag))) }; look("Text to PDF")
            onUi { model.pop(); model.push(Route.WebPrint()) }; look("Web page")
            onUi { model.pop(); model.push(Route.Printer) }; look("Printer")
            onUi { model.pop(); model.push(Route.PrintHistory) }; look("Print history")
            onUi { model.pop(); model.push(Route.NetworkDevices) }; look("Printers & scanners")
            onUi { model.pop() }
            for (mode in listOf(SourceMode.PRINT, SourceMode.MERGE, SourceMode.OPEN)) { onUi { model.push(Route.Sources(mode)) }; look("Choose a file, $mode"); onUi { model.pop() } }
        }
        report()
    }

    @Test fun readingAndEditing() {
        val source = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        home {
            for (tab in listOf("Home", "My Files", "Tools")) { visible(tab).performClick(); look(tab) }
            onUi { model.push(Route.ProtectPdf(source)) }; look("Protect")
            onUi { model.protectPdf(source, "sample-password-3") }
            arrived<Route.Detail>(); described("PDF page 1"); look("Saved file")
            compose.onNodeWithContentDescription("PDF actions").performClick(); look("PDF actions")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onAllNodesWithText("Rename").onFirst().reach().performClick()
            type("Rename", "Save", "Cancel"); closeDialog()
            onUi { model.pop(); model.push(Route.Detail(source)) }
            compose.onAllNodesWithText("Page 1 of 2").onFirst().performClick()
            type("Go to page", "Go", "Cancel"); closeDialog()
            onUi { model.pop() }
            open<Route.Edit> { edit(source) }; described("Page 1 preview"); look("Edit PDF")
            visible("Add Text").reach().performClick()
            type("Add text", "Place", "Cancel")
            compose.onNode(hasSetTextAction()).performTextInput("Paid"); closeDialog("Place")
            look("Place on the page"); visible("Cancel").performClick()
            visible("Pages").reach().performClick(); described("Move page 1 down"); look("Pages"); closeDialog("Done")
            onUi { model.pop() }
            val content = open<Route.ContentEdit> { editContent(source) }.session
            look("Edit content")
            val item = runBlocking { engine.contentItems(source.file, 0) }.filterIsInstance<PdfContentItem.Text>().first()
            onUi { content.edit(item) }
            type("Edit existing text", "Apply", "Cancel"); closeDialog()
            onUi { model.pop(); model.push(Route.Extract(source)) }; look("Extract pages")
            onUi { model.pop(); model.compress(source) }; look("Compress")
            visible("Smallest").performClick(); visible("Save smaller copy").reach().performClick()
            visible("This PDF has no pictures", substring = true).assertIsDisplayed(); look("Compress without pictures")
            onUi { model.pop(); model.push(Route.RedactPdf(source, RedactionSession().apply { add(0, PageRegion(.1f, .1f, .5f, .2f)) })) }
            described("Redaction page 1"); look("Redact")
            onUi { model.pop(); model.push(Route.Find(source)) }; look("Find")
            onUi { model.pop(); model.push(Route.Merge(PdfMergeDraft(initial = listOf(source.file, source.file)))) }; look("Merge")
        }
        report()
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun aNewLibrarySaysHowToStart() = home {
        compose.waitForIdle()
        val stored = WorkspaceModel::class.java.getDeclaredField("libraryState\$delegate").apply { isAccessible = true }
        val model = model
        onUi { (stored.get(model) as androidx.compose.runtime.MutableState<LibrarySnapshot>).value = LibrarySnapshot() }
        compose.waitForIdle()
        for (text in listOf("Scan a document or open a file to get started.", "Scan document", "Open file")) {
            val node = compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
            if (node.boundsInRoot.height < node.size.height - 1) problems += "Home: “$text” is not visible without scrolling"
        }
        look("Home without files")
        report()
    }

    @Test fun introductionAndPrices() {
        val workspace = app.getSharedPreferences("workspace", 0)
        val seen = workspace.getBoolean("onboarding_finished", false)
        workspace.edit().remove("onboarding_finished").commit()
        app.getSharedPreferences("access", 0).edit().remove("preview_unlocked").commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                for (page in 1..2) { visible("CONTINUE").assertIsDisplayed(); look("Introduction $page"); visible("CONTINUE").performClick() }
                visible("NO PRINTER\nYET"); look("Printer search")
                visible("CONTINUE").performClick()
                visible("START 3-DAY FREE TRIAL"); look("Prices")
            }
        } finally { workspace.edit().putBoolean("onboarding_finished", seen).commit() }
        report()
    }
}
