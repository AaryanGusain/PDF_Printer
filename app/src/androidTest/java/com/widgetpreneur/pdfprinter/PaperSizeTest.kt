package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/** New pages get the paper that people have at home. */
@RunWith(AndroidJUnit4::class)
class PaperSizeTest : WorkspaceTest() {
    private val before = Locale.getDefault()
    private val chosen = app.getSharedPreferences("workspace", 0)
    private var paper: String? = null

    @Before fun forgetThePaper() { paper = chosen.getString("paper", null); chosen.edit().remove("paper").commit() }
    @After fun remember() {
        Locale.setDefault(before)
        chosen.edit().apply { paper?.let { putString("paper", it) } ?: remove("paper") }.commit()
    }

    private fun liveIn(place: Locale) = Locale.setDefault(place)

    private fun width(file: File) = engine.load(file).use { it.getPage(0).mediaBox.run { minOf(width, height) }.roundToInt() }

    private fun convert(file: File, before: () -> Unit = {}): Int {
        val item = runBlocking { library.add(listOf(file)).single() }
        onUi { model.push(Route.EditableResult(item)) }
        visible("Convert to PDF")
        before()
        visible("Convert to PDF").performScrollTo().performClick()
        return width(arrived<Route.Detail>().document.file)
    }

    private fun table() = work.resolve("$tag.csv").apply { writeText("Item,Price\nChair,40\nLamp,12\n") }

    private fun workbook(setup: String): File = work.resolve("$tag.xlsx").also { file ->
        fun rels(type: String, target: String) = "<Relationships><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$type\" Target=\"$target\"/></Relationships>"
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in mapOf(
                "_rels/.rels" to rels("officeDocument", "xl/workbook.xml"),
                "xl/workbook.xml" to """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Year" sheetId="1" r:id="rId1"/></sheets></workbook>""",
                "xl/_rels/workbook.xml.rels" to rels("worksheet", "worksheets/sheet1.xml"),
                "xl/worksheets/sheet1.xml" to "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>Chair</t></is></c></row></sheetData>$setup</worksheet>",
            )) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        }
    }

    @Test fun aPhoneFromGermanyGetsA4() = home {
        liveIn(Locale.GERMANY)
        assertEquals("A table", 595, convert(table()))
        assertEquals("A text file", 595, convert(work.resolve("$tag.txt").apply { writeText("Guten Tag") }))
        onUi { model.push(Route.CreateTextPdf(TextPdfDraft(initialName = tag))) }
        visible("A4").performScrollTo().assertIsSelected()
        liveIn(Locale.US)
        assertEquals("In the United States", 612, convert(table()))
    }

    @Test fun thePaperThatWasUsedLastComesFirstNextTime() = home {
        liveIn(Locale.US)
        onUi { model.tab = Tab.TOOLS }
        visible("Create a PDF").performClick()
        visible("US Letter").performScrollTo().assertIsSelected()
        visible("A4").performScrollTo().performClick()
        visible("Create PDF").performScrollTo().performClick()
        assertEquals(595, width(arrived<Route.Detail>().document.file))
        onUi { model.pop() }
        removeFromMemory()
        onUi { while (model.route != null) model.pop() }
        onUi { model.tab = Tab.TOOLS }
        visible("Create a PDF").performClick()
        visible("A4").performScrollTo().assertIsSelected()
        assertEquals("Tables get it too", 595, convert(table()))
    }

    @Test fun anExcelFileKeepsThePaperItWasMadeFor() = home {
        liveIn(Locale.US)
        assertEquals("A4 in the file", 595, convert(workbook("<pageSetup paperSize=\"9\"/>")))
        assertEquals("Letter in the file", 612, convert(workbook("<pageSetup paperSize=\"1\"/>")) { visible("A4").performScrollTo().performClick() })
        assertEquals("Nothing in the file", 595, convert(workbook("")) { visible("A4").performScrollTo().performClick() })
    }

    @Test fun olderOfficeFilesAreNamedBeforeSomebodyLooksForThem() = home {
        val words = "Older .doc, .xls and .ppt files can’t be read. Save them as .docx, .xlsx or .pptx first."
        for (mode in listOf(SourceMode.PRINT, SourceMode.OPEN, SourceMode.OFFICE_TO_PDF)) {
            onUi { model.push(Route.Sources(mode)) }
            visible(words).performScrollTo().assertIsDisplayed()
            onUi { model.pop() }
        }
        onUi { model.push(Route.Sources(SourceMode.MERGE)) }
        visible("Browse Files")
        assertEquals("One that came from another app", words, unreadable(File("Report.DOC")))
        assertEquals("Merging is for PDFs", 0, compose.onAllNodesWithText(words).fetchSemanticsNodes().size)
    }
}
