package com.widgetpreneur.pdfprinter

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OfficeConversionTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(context)
    private val library = DocumentLibrary(context)
    private val scratch = library.scratch()

    @After fun clean() { scratch.deleteRecursively() }

    private fun asset(name: String): File = scratch.resolve(name).apply {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assets.open("office/$name").use { input -> outputStream().use(input::copyTo) }
    }

    private fun pageText(pdfFile: File, page: Int): String =
        engine.load(pdfFile).use { PDFTextStripper().apply { startPage = page; endPage = page }.getText(it) }

    @Test fun convertsOfficeDocumentsAndPrintsTheirSelectedPages() = runBlocking {
        val requirements = listOf(
            listOf("Studio Agreement.docx", "Ridge Studio Agreement", "Payment Schedule"),
            listOf("Studio Budget.xlsx", "Color proofs", "Next year"),
            listOf("Studio Slides.pptx", "Ridge Studio Kickoff", "Print Checklist"),
        )
        for ((name, firstText, secondText) in requirements) {
            val input = asset(name)
            engine.check(input, FileKind.EDITABLE)
            val original = input.readBytes()
            val pdf = scratch.resolve(input.nameWithoutExtension + ".pdf")
            val result = engine.officeToPdf(input, pdf, PdfPaper.LETTER)
            val first = pageText(pdf, 1)
            val second = pageText(pdf, 2)
            assertEquals(name + " page count", 2, result.pages)
            assertTrue(first, firstText in first)
            assertTrue(second, secondText in second)
            if (name.endsWith(".docx")) assertTrue(first, "Design delivery" in first)
            if (name.endsWith(".xlsx")) {
                assertTrue(first, "600.00" in first)
                assertFalse(first, "Outside print area" in first)
                assertFalse(second, "Private tally" in second)
            }
            if (name.endsWith(".pptx")) {
                engine.load(pdf).use { assertEquals(720f, it.getPage(0).mediaBox.width, 1f) }
                val image = engine.thumbnail(pdf, 0, 480)
                try { assertTrue(Color.blue(image.getPixel(10, 10)) > Color.red(image.getPixel(10, 10))) }
                finally { image.recycle() }
            }
            val printed = scratch.resolve(input.nameWithoutExtension + " printed.pdf")
            printed.outputStream().use { engine.writePrintPages(pdf, listOf(1), it) }
            assertEquals(1, engine.check(printed, FileKind.PDF))
            assertTrue(secondText in pageText(printed, 1))
            assertArrayEquals(original, input.readBytes())
        }
    }

    @Test fun opensSharedWordDocumentAndConvertsInTheWorkspace() {
        val access = context.getSharedPreferences("access", 0)
        val state = context.getSharedPreferences("workspace", 0)
        val oldAccess = access.all["preview_unlocked"] as? Boolean
        val oldRecents = state.getString("recents", null)
        val oldConversions = state.getString("conversions", null)
        val source = scratch.resolve("Office QA Agreement.docx")
        check(asset("Studio Agreement.docx").renameTo(source))
        val before = runBlocking { library.files().map { it.id }.toSet() }
        try {
            access.edit().putBoolean("preview_unlocked", true).commit()
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", source)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setClass(context, MainActivity::class.java)
                setDataAndType(uri, ExportFormat.WORD.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ActivityScenario.launch<MainActivity>(intent).use {
                compose.waitUntil(timeoutMillis = 20_000) {
                    compose.onAllNodesWithText("Office QA Agreement").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(hasText("Convert to PDF") and hasClickAction()).performClick()
                compose.waitUntil(timeoutMillis = 20_000) {
                    compose.onAllNodesWithText("Page 1 of 2").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Print").assertIsDisplayed()
                val saved = runBlocking { library.files().single { it.file.name == "Office QA Agreement.pdf" && it.id !in before } }
                assertTrue("Payment Schedule" in pageText(saved.file, 2))
            }
        } finally {
            access.edit().apply {
                if (oldAccess == null) remove("preview_unlocked") else putBoolean("preview_unlocked", oldAccess)
            }.commit()
            state.edit().putString("recents", oldRecents).putString("conversions", oldConversions).commit()
            runBlocking {
                library.files().filter { it.id !in before && it.title == "Office QA Agreement" }.forEach { library.delete(it.id) }
            }
        }
    }
}
