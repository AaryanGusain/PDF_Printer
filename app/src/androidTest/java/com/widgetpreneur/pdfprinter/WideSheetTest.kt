package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Sheets that are wider than the paper. */
@RunWith(AndroidJUnit4::class)
class WideSheetTest : WorkspaceTest() {
    /** One row for every shop and one column for every month, like most sheets people print. */
    private fun sheet(name: String, columns: Int, rows: Int = 70): File = work.resolve("$tag $name.csv").apply {
        writeText((listOf("Shop") + (1..columns).map { "Month${it}X" }).joinToString(",") + "\n" +
            (1..rows).joinToString("\n") { row -> (listOf("Shop${row}X") + (1..columns).map { "${1000 + row * it}.25" }).joinToString(",") })
    }

    private fun pages(pdf: File): List<Pair<Boolean, String>> = engine.load(pdf).use { document ->
        document.pages.mapIndexed { index, page ->
            (page.mediaBox.width > page.mediaBox.height) to PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }.getText(document)
        }
    }

    private fun convert(source: File): List<Pair<Boolean, String>> = runBlocking {
        val output = work.resolve(source.nameWithoutExtension + ".pdf")
        engine.officeToPdf(source, output, PdfPaper.LETTER)
        pages(output)
    }

    @Test fun aSheetThatStaysReadableIsMadeSmallerInsteadOfCut() {
        val pages = convert(sheet("Year", 14))
        for (shop in 1..70) assertEquals("Shop $shop is on one page, with all its months", 1, pages.count { "Shop${shop}X" in it.second })
        for ((landscape, text) in pages) {
            assertTrue(landscape)
            assertTrue("First and last column title on every page: $text", "Shop\\b".toRegex() in text && "Month14X" in text)
        }
    }

    @Test fun aVeryWideSheetRepeatsTheRowNamesAndColumnTitles() {
        val pages = convert(sheet("Decade", 40)).map { it.second }
        for (text in pages) {
            assertTrue("Column titles on every page: $text", "Shop\\b".toRegex() in text && "Month\\d+X".toRegex() in text)
            assertTrue("Row names on every page: $text", "Shop\\d+X".toRegex() in text)
        }
        for (month in 1..40) assertTrue("Month$month", pages.any { "Month${month}X" in it })
        for (shop in 1..70) assertEquals("Shop $shop is on one page of each strip", pages.count { "Shop1X" in it }, pages.count { "Shop${shop}X" in it })
        assertTrue("Few strips: ${pages.count { "Shop1X" in it }}", pages.count { "Shop1X" in it } <= 3)
    }

    /** An Excel file whose author chose “Fit all columns on one page” and two rows to repeat at the top. */
    private fun preparedSheet(): File = work.resolve("$tag Prepared.xlsx").also { file ->
        fun rels(type: String, target: String) = "<Relationships><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$type\" Target=\"$target\"/></Relationships>"
        fun row(number: Int, cells: List<String>) = "<row r=\"$number\">" + cells.mapIndexed { i, text ->
            "<c r=\"${if (i < 26) "" else ('A' + i / 26 - 1).toString()}${'A' + i % 26}$number\" t=\"inlineStr\"><is><t>$text</t></is></c>"
        }.joinToString("") + "</row>"
        val rows = listOf(row(1, listOf("Turnover")), row(2, listOf("Shop") + (1..40).map { "Month${it}X" })) +
            (3..150).map { number -> row(number, listOf("Shop${number}X") + (1..40).map { "${1000 + number * it}.25" }) }
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in mapOf(
                "_rels/.rels" to rels("officeDocument", "xl/workbook.xml"),
                "xl/workbook.xml" to """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Year" sheetId="1" r:id="rId1"/></sheets>
                    <definedNames><definedName name="_xlnm.Print_Titles" localSheetId="0">Year!${'$'}1:${'$'}2</definedName></definedNames></workbook>""",
                "xl/_rels/workbook.xml.rels" to rels("worksheet", "worksheets/sheet1.xml"),
                "xl/worksheets/sheet1.xml" to "<worksheet><sheetPr><pageSetUpPr fitToPage=\"1\"/></sheetPr><sheetData>${rows.joinToString("")}</sheetData><pageSetup orientation=\"landscape\" fitToHeight=\"0\"/></worksheet>",
            )) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        }
    }

    @Test fun whatTheAuthorOfASheetChoseForPrintingIsFollowed() {
        val pages = convert(preparedSheet())
        assertTrue("More than one page, to see what is repeated", pages.size > 1)
        for ((landscape, text) in pages) {
            assertTrue(landscape)
            assertTrue("All columns and both title rows on every page: $text", "Turnover" in text && "Shop\\b".toRegex() in text && "Month1X" in text && "Month40X" in text)
        }
        for (shop in 3..150) assertEquals("Shop $shop", 1, pages.count { "Shop${shop}X" in it.second })
    }

    @Test fun theUserCanAskForAllColumnsOnOnePage() {
        val source = runBlocking { library.add(listOf(sheet("Decade", 40))).single() }
        home {
            open<Route.EditableResult> { useSaved(listOf(source), SourceMode.OPEN) }
            visible("Fit all columns").performScrollTo().performClick()
            visible("Convert to PDF").performScrollTo().performClick()
            val pages = pages(arrived<Route.Detail>().document.file)
            for ((_, text) in pages) assertTrue(text, "Shop\\b".toRegex() in text && "Month1X" in text && "Month40X" in text)
        }
    }

    /** Nobody asked for the name of the file on the paper. */
    @Test fun aTableHasNoTitleThatIsNotInIt() = runBlocking {
        val table = work.resolve("export_2026-12.csv").apply { writeText((listOf("Item,Price") + (1..120).map { "Chair$it,$it" }).joinToString("\n")) }
        val pdf = work.resolve("Export.pdf")
        engine.officeToPdf(table, pdf, PdfPaper.LETTER)
        val words = lines(pdf).flatMap { it.split(" ") }.toSet()
        assertEquals("Words that are not in the file", emptySet<String>(), words - table.readText().split(",", "\n").toSet())
        val wide = work.resolve("export_wide.csv").apply { writeText((1..40).joinToString(",") { "Month$it" } + "\n" + (1..40).joinToString(",") { "${it * 1000}.25" }) }
        engine.officeToPdf(wide, pdf, PdfPaper.LETTER)
        assertTrue("No part numbers either", lines(pdf).none { "Part" in it || "export" in it })
    }

    private fun lines(pdf: File) = engine.load(pdf).use { PDFTextStripper().getText(it) }.lines().filter(String::isNotBlank).map(String::trim)
}
