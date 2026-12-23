package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Office files reduced to the parts real Word, Excel and PowerPoint write for each feature. */
@RunWith(AndroidJUnit4::class)
class OfficeFidelityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(context)
    private val scratch = DocumentLibrary(context).scratch()

    @After fun clean() { scratch.deleteRecursively() }

    // Excel

    @Test fun excelNumbersDatesAndCurrenciesMatchTheirCellFormats() {
        val text = text(sheet(
            styles = """<numFmts count="4"><numFmt numFmtId="164" formatCode="[${'$'}-F400]h:mm:ss\ AM/PM"/>
                <numFmt numFmtId="165" formatCode="[${'$'}₹-4009]\ #,##0.00"/><numFmt numFmtId="166" formatCode="mmm\-yy"/>
                <numFmt numFmtId="167" formatCode="&quot;${'$'}&quot;#,##0.00"/></numFmts>
                <cellXfs>${listOf(0, 164, 165, 39, 2, 166, 22, 20, 167, 14, 10).joinToString("") { "<xf numFmtId=\"$it\"/>" }}</cellXfs>""",
            rows = listOf("19.989999999999998" to 0, "0.375" to 1, "1200" to 2, "1234.56" to 3, "10.125" to 4,
                "45658" to 5, "45658.75" to 6, "0.5625" to 7, "42.5" to 8, "45658" to 9, "0.125" to 10, "1234567.25" to 0,
                "7.0000000000000007E-2" to 0)
                .mapIndexed { index, (value, style) -> """<row r="${index + 1}"><c r="A${index + 1}" s="$style"><v>$value</v></c></row>""" }
                .joinToString("")))
        val lines = text.lines().map(String::trim)
        for (expected in listOf("19.99", "9:00:00 AM", "₹ 1,200.00", "1,234.56", "10.13", "Jan-25", "2025-01-01 18:00", "13:30",
            "\$42.50", "2025-01-01", "12.50%", "1234567.25", "0.07")) {
            assertTrue("$expected missing from $lines", expected in lines)
        }
        fun shown(code: String, value: String) = ExcelNumberFormat(code).format(value)
        assertEquals("1.024", shown(".000", "1.024"))
        assertEquals("12.50%", shown(".00%", "0.125"))
        assertEquals("\$5.25", shown("\$.00", "5.25"))
        assertEquals("00:45", shown("00\\:00", "45"))
        assertEquals("000-12-3456", shown("000\\-00\\-0000", "123456"))
        assertEquals("1,23,456", shown("##\\,##\\,##0", "123456"))
        assertEquals("0 days 6 hrs", shown("d \"days\" h \"hrs\"", "0.25"))
        assertEquals("-5.0%", shown("[Red][<0]-0.0%;0.0%", "-0.05"))
        assertEquals("-3.0", shown("[<100]0.0;0", "-3"))
        assertEquals("-5 (low)", shown("[<1000]0 \"(low)\";0 \"(high)\"", "-5"))
        // One condition leaves the other sections their usual meaning.
        for ((value, expected) in listOf("5000" to "5K", "500" to "500", "0" to "0", "-500" to "(500)"))
            assertEquals(expected, shown("[>=1000]#,##0,\"K\";(#,##0);0", value))
        for ((value, expected) in listOf("0.05" to "▲5.0%", "0" to "0.0%", "-0.05" to "▼5.0%"))
            assertEquals(expected, shown("[Color10][>0]\"▲\"0.0%;[Red]\"▼\"0.0%;0.0%", value))
        assertEquals("10.0000", shown("[>=100]0.00;0.000;0.0000", "10"))
        assertEquals("3", shown("[=1]\"Male\";[=2]\"Female\"", "3"))
        // The section for text does not count.
        assertEquals("-1,234.50", shown("#,##0.00;@", "-1234.5"))
        assertEquals("0.00", shown("#,##0.00;(#,##0.00);@", "0"))
        // Excel's "red, no minus sign" style: the colour is all that marks a loss.
        val loss = ExcelNumberFormat("#,##0.00;[Red]#,##0.00")
        assertEquals("1,234.10", loss.format("-1234.1"))
        assertEquals(Color.RED, loss.foreground("-1234.1"))
        assertNull(loss.foreground("1234.1"))
        val red = convert(sheet("""<numFmts count="1"><numFmt numFmtId="164" formatCode="#,##0.00;[Red]#,##0.00"/></numFmts>
            <fonts><font><sz val="40"/></font></fonts><cellXfs><xf numFmtId="164"/></cellXfs>""", """<row r="1"><c r="A1"><v>-1111</v></c></row>"""))
        assertTrue("The loss is not red", hasColor(red, Color.RED))
    }

    // Fixtures

    private fun p(text: String) = "<w:p><w:r><w:t>$text</w:t></w:r></w:p>"
    private fun ap(text: String, properties: String = "") = "<a:p>$properties<a:r><a:t>$text</a:t></a:r></a:p>"
    private fun frame(x: Int, y: Int, w: Int = 400, h: Int = 80) =
        """<a:xfrm><a:off x="${x * 12700}" y="${y * 12700}"/><a:ext cx="${w * 12700}" cy="${h * 12700}"/></a:xfrm>"""
    private fun box(text: String, x: Int, y: Int) =
        """<p:sp><p:nvPr/><p:spPr>${frame(x, y)}</p:spPr><p:txBody><a:bodyPr wrap="square"/>${ap(text)}</p:txBody></p:sp>"""

    private fun rels(vararg items: Pair<String, String>) = "<Relationships>" + items.mapIndexed { index, (type, target) ->
        """<Relationship Id="rId${index + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/$type" Target="$target"/>"""
    }.joinToString("") + "</Relationships>"

    private fun sheet(styles: String, rows: String, columns: String = "", theme: String? = null): File = office("Sheet.xlsx", buildMap {
        put("_rels/.rels", rels("officeDocument" to "xl/workbook.xml"))
        put("xl/workbook.xml", """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>""")
        put("xl/_rels/workbook.xml.rels", rels("worksheet" to "worksheets/sheet1.xml", "styles" to "styles.xml", "theme" to "theme/theme1.xml"))
        put("xl/styles.xml", "<styleSheet>$styles</styleSheet>")
        put("xl/worksheets/sheet1.xml", "<worksheet>$columns<sheetData>$rows</sheetData></worksheet>")
        if (theme != null) put("xl/theme/theme1.xml", theme)
    })

    private fun word(body: String, numbering: String? = null, media: List<Int> = emptyList()): File = office("Document.docx", buildMap {
        put("_rels/.rels", rels("officeDocument" to "word/document.xml"))
        put("word/document.xml", """<w:document xmlns:w="urn:w" xmlns:mc="urn:mc" xmlns:w16se="urn:w16se" xmlns:wp="urn:wp" xmlns:a="urn:a" xmlns:pic="urn:pic" xmlns:wpg="urn:wpg" xmlns:wpc="urn:wpc"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><w:body>$body</w:body></w:document>""")
        put("word/_rels/document.xml.rels", rels("numbering" to "numbering.xml", *media.indices.map { "image" to "media/image$it.png" }.toTypedArray()))
        if (numbering != null) put("word/numbering.xml", numbering)
    }, media.withIndex().associate { (index, color) -> "word/media/image$index.png" to png(color) })

    private fun png(color: Int) = java.io.ByteArrayOutputStream().also { output ->
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
    }.toByteArray()

    private fun slides(slide: String, layout: String = ""): File {
        val ns = """xmlns:p="urn:p" xmlns:a="urn:a" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships""""
        val master = """<p:sldMaster $ns><p:cSld><p:spTree>
            <p:sp><p:nvPr><p:ph type="body" idx="1"/></p:nvPr><p:spPr>${frame(40, 100)}</p:spPr></p:sp>
            <p:sp><p:nvPr><p:ph type="dt" sz="half" idx="2"/></p:nvPr><p:spPr>${frame(40, 380, h = 20)}</p:spPr><p:txBody><a:bodyPr/>
            <a:lstStyle><a:lvl1pPr algn="l"><a:defRPr sz="1200"><a:solidFill><a:schemeClr val="tx1"><a:tint val="75000"/></a:schemeClr></a:solidFill></a:defRPr></a:lvl1pPr></a:lstStyle></p:txBody></p:sp>
            </p:spTree></p:cSld><p:txStyles><p:titleStyle/><p:bodyStyle><a:lvl1pPr><a:buFont typeface="Arial"/><a:buChar char="•"/><a:defRPr sz="2800"/></a:lvl1pPr></p:bodyStyle>
            <p:otherStyle><a:lvl1pPr><a:defRPr sz="1800"/></a:lvl1pPr></p:otherStyle></p:txStyles></p:sldMaster>"""
        val theme = """<a:theme xmlns:a="urn:a"><a:clrScheme name="Office"><a:dk1><a:srgbClr val="000000"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
            <a:accent1><a:srgbClr val="4472C4"/></a:accent1></a:clrScheme></a:theme>"""
        return office("Deck.pptx", mapOf(
            "_rels/.rels" to rels("officeDocument" to "ppt/presentation.xml"),
            "ppt/presentation.xml" to """<p:presentation $ns><p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst><p:sldSz cx="9144000" cy="5143500"/></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to rels("slide" to "slides/slide1.xml"),
            "ppt/slides/slide1.xml" to "<p:sld $ns><p:cSld><p:spTree>$slide</p:spTree></p:cSld></p:sld>",
            "ppt/slides/_rels/slide1.xml.rels" to rels("slideLayout" to "../slideLayouts/slideLayout1.xml"),
            "ppt/slideLayouts/slideLayout1.xml" to "<p:sldLayout $ns><p:cSld><p:spTree>$layout</p:spTree></p:cSld></p:sldLayout>",
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to rels("slideMaster" to "../slideMasters/slideMaster1.xml"),
            "ppt/slideMasters/slideMaster1.xml" to master,
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to rels("theme" to "../theme/theme1.xml"),
            "ppt/theme/theme1.xml" to theme,
        ))
    }

    private fun office(name: String, parts: Map<String, String>, media: Map<String, ByteArray> = emptyMap()): File = scratch.resolve(name).apply {
        ZipOutputStream(outputStream()).use { zip ->
            (parts.mapValues { it.value.toByteArray() } + media).forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun file(name: String, bytes: ByteArray): File = scratch.resolve(name).apply { writeBytes(bytes) }

    private fun convert(input: File): File = scratch.resolve(input.nameWithoutExtension + ".pdf").also { output ->
        runBlocking { engine.officeToPdf(input, output, PdfPaper.LETTER) }
    }

    private fun text(input: File): String = engine.load(convert(input)).use { PDFTextStripper().apply { sortByPosition = true }.getText(it) }

    private fun glyphSizes(pdf: File): Map<Char, Float> = buildMap {
        engine.load(pdf).use { document ->
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    text.unicode?.firstOrNull()?.let { putIfAbsent(it, text.yScale) }
                    super.processTextPosition(text)
                }
            }.getText(document)
        }
    }

    private fun pixel(pdf: File, x: Float, y: Float): Int {
        val width = engine.load(pdf).use { it.getPage(0).mediaBox.width }
        val bitmap = engine.thumbnail(pdf, 0, 1600)
        return try { (bitmap.width / width).let { scale -> bitmap.getPixel((x * scale).toInt(), (y * scale).toInt()) } } finally { bitmap.recycle() }
    }

    private fun hasColor(pdf: File, color: Int): Boolean {
        val bitmap = engine.thumbnail(pdf, 0, 900)
        return try { (0 until bitmap.height).any { y -> (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) == color } } } finally { bitmap.recycle() }
    }

    private fun assertColor(message: String, expected: Int, actual: Int, tolerance: Int = 3) {
        val difference = listOf(Color.red(expected) - Color.red(actual), Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual))
        assertTrue(message + ": expected #%06X, got #%06X".format(expected and 0xFFFFFF, actual and 0xFFFFFF), difference.all { kotlin.math.abs(it) <= tolerance })
    }
}
