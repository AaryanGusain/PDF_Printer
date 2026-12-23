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

    @Test fun excelIndexedAndThemeColoursKeepTheirMeaning() {
        val pdf = convert(sheet(
            styles = """<fonts><font><sz val="11"/></font><font><color theme="0"/></font></fonts>
                <fills><fill><patternFill patternType="none"/></fill>
                <fill><patternFill patternType="solid"><fgColor indexed="22"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor indexed="48"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor theme="9" tint="0.79998168889431442"/></patternFill></fill></fills>
                <cellXfs><xf fillId="0"/><xf fillId="1"/><xf fillId="2"/><xf fillId="3"/></cellXfs>""",
            rows = (1..3).joinToString("") { """<row r="$it" ht="40"><c r="A$it" s="$it" t="str"><v>x</v></c></row>""" },
            theme = """<a:theme xmlns:a="urn:a"><a:themeElements><a:clrScheme name="Office"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1>
                <a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="44546A"/></a:dk2><a:lt2><a:srgbClr val="E7E6E6"/></a:lt2>
                <a:accent1><a:srgbClr val="4472C4"/></a:accent1><a:accent2><a:srgbClr val="ED7D31"/></a:accent2><a:accent3><a:srgbClr val="A5A5A5"/></a:accent3>
                <a:accent4><a:srgbClr val="FFC000"/></a:accent4><a:accent5><a:srgbClr val="5B9BD5"/></a:accent5><a:accent6><a:srgbClr val="70AD47"/></a:accent6>
                <a:hlink><a:srgbClr val="0563C1"/></a:hlink><a:folHlink><a:srgbClr val="954F72"/></a:folHlink></a:clrScheme></a:themeElements></a:theme>"""))
        assertColor("indexed 22 is 25% grey", 0xFFC0C0C0.toInt(), pixel(pdf, 74f, 105f))
        assertColor("indexed 48 is light blue", 0xFF3366FF.toInt(), pixel(pdf, 74f, 145f))
        assertColor("Accent 6, lighter 80%", 0xFFE2EFDA.toInt(), pixel(pdf, 74f, 185f))
        val gradient = convert(sheet("""<fills><fill><gradientFill degree="90"><stop position="0"><color rgb="FF4472C4"/></stop><stop position="1"><color rgb="FF000000"/></stop></gradientFill></fill></fills>
            <cellXfs><xf fillId="0"/></cellXfs>""", """<row r="1" ht="40"><c r="A1" s="0" t="str"><v>x</v></c></row>"""))
        assertColor("first colour of the gradient", 0xFF4472C4.toInt(), pixel(gradient, 74f, 105f))
        val painted = convert(sheet("""<fills><fill/><fill><patternFill patternType="solid"><fgColor rgb="FFFFFFFF"/></patternFill></fill></fills>
            <cellXfs><xf fillId="0"/><xf fillId="1"/></cellXfs>""", (1..200).joinToString("") { """<row r="$it"><c r="A$it" s="1"${if (it == 1) " t=\"str\"><v>x</v></c>" else "/>"}</row>""" }))
        assertEquals("White blank cells added pages", 1, engine.load(painted).use { it.numberOfPages })
        val boxes = convert(sheet("""<fills><fill><patternFill patternType="solid"><fgColor rgb="FFFFFFFF"/></patternFill></fill></fills>
            <borders><border><left style="thin"/></border></borders><cellXfs><xf fillId="0" borderId="0"/></cellXfs>""",
            """<row r="1" ht="40"><c r="A1" s="0" t="str"><v>x</v></c></row><row r="2" ht="40"><c r="A2" s="0"/></row>"""))
        val left = engine.thumbnail(boxes, 0, 792).let { page -> (115..145).count { y -> (30..38).any { x -> Color.red(page.getPixel(x, y)) < 200 } } }
        assertTrue("The empty box to fill in is missing", left > 25)
        assertEquals(0xFF008000.toInt(), ExcelNumberFormat("[Color10]0;[Red]0").foreground("5"))
    }

    @Test fun numbersAndHeadingsStayOnOneLine() {
        val csv = text(file("orders.csv", "ITEM,AMOUNT,CUSTOMER\nPaper,12.50,Ann\n".toByteArray()))
        assertTrue(csv, "AMOUNT" in csv && "CUSTOMER" in csv)
        val sheet = text(sheet("", """<row r="1"><c r="A1"><v>20250115</v></c></row>""",
            columns = """<cols><col min="1" max="1" width="9" customWidth="1"/></cols>"""))
        assertTrue(sheet, "20250115" in sheet)
    }

    @Test fun textAndCsvHonourTheirEncodingAndSeparator() {
        val sentence = "Café menu – 5 €"
        assertTrue(sentence in text(file("ansi.txt", sentence.toByteArray(charset("windows-1252")))))
        assertTrue(sentence in text(file("utf8.txt", sentence.toByteArray())))
        assertTrue(sentence in text(file("utf16.txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sentence.toByteArray(Charsets.UTF_16LE))))
        val german = text(file("german.csv", "Name;City;Amount\r\nZoë;Köln;12,50\r\n".toByteArray(charset("windows-1252"))))
        assertFalse(german, ';' in german)
        assertTrue(german, listOf("Zoë", "Köln", "12,50").all { it in german })
        val tabs = text(file("tabs.csv", "Name\tCity\nAnn\tPune, India\n".toByteArray()))
        assertTrue(tabs, "Pune, India" in tabs)
        val quoted = text(file("quoted.csv", "\"a;b\",\"c;d\"\n\"e;f\",g\n".toByteArray()))
        assertTrue(quoted, "a;b" in quoted && "e;f" in quoted)
        val lists = text(file("lists.csv", ("name,skills\n" + "Ann,excel;word;slides\n".repeat(3)).toByteArray()))
        assertTrue(lists, "excel;word;slides" in lists && ',' !in lists)
        val decimals = text(file("decimals.csv", ("a;b;c\n" + "1,5;2,5;3,5\n".repeat(20)).toByteArray()))
        assertTrue(decimals, "2,5" in decimals && ';' !in decimals)
        val cutOff = text(file("cut.txt", "Crème brûlée à la carte, déjà vu".toByteArray() + 0xC3.toByte()))
        assertTrue(cutOff, "Crème brûlée à la carte, déjà vu" in cutOff)
        fun pages(content: String) = engine.load(convert(file("lines.txt", content.toByteArray()))).use { it.numberOfPages }
        val full = (1..200).last { pages("x\n".repeat(it - 1) + "x") == 1 }
        assertEquals("The last line break added a page", 1, pages("x\n".repeat(full)))
    }

    // Word

    @Test fun wordTextBoxesPrintOnceAndKeepTheirLines() {
        val box = "<w:txbxContent>${p("Call us")}${p("555-0100")}</w:txbxContent>"
        val text = text(word("""<w:p><w:r><w:t>Before</w:t></w:r><w:r><mc:AlternateContent><mc:Choice Requires="wps"><w:drawing>$box</w:drawing></mc:Choice>
            <mc:Fallback><w:pict>$box</w:pict></mc:Fallback></mc:AlternateContent></w:r></w:p>"""))
        val lines = text.lines().map(String::trim)
        assertEquals(text, 1, lines.count { it == "Call us" })
        assertEquals(text, 1, lines.count { it == "555-0100" })
        assertTrue(text, "Before" in lines)
    }

    @Test fun wordEmojiStayInTheirSentenceAndGroupedPicturesInTheirPlace() {
        val emoji = """<mc:AlternateContent><mc:Choice Requires="w16se"><w16se:symEx w16se:font="Segoe UI Emoji" w16se:char="263A"/></mc:Choice>
            <mc:Fallback><w:t>☺</w:t></mc:Fallback></mc:AlternateContent>"""
        val sentence = "<w:p><w:r><w:t>Thanks </w:t></w:r><w:r>$emoji</w:r><w:r><w:t> see you</w:t></w:r></w:p>"
        val text = text(word(sentence))
        assertTrue(text, text.lines().any { "Thanks" in it && "see you" in it && "☺" in it })

        fun picture(id: String, x: Int) = """<pic:pic><pic:blipFill><a:blip r:embed="$id"/></pic:blipFill>
            <pic:spPr><a:xfrm><a:off x="$x" y="0"/><a:ext cx="100" cy="100"/></a:xfrm></pic:spPr></pic:pic>"""
        val group = """<w:p><w:r><mc:AlternateContent><mc:Choice Requires="wpg"><w:drawing><wp:inline><wp:extent cx="${300 * 12700}" cy="${100 * 12700}"/><a:graphic><a:graphicData>
            <wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="300" cy="100"/><a:chOff x="0" y="0"/><a:chExt cx="300" cy="100"/></a:xfrm></wpg:grpSpPr>
            ${picture("rId2", 0)}${picture("rId3", 200)}</wpg:wgp></a:graphicData></a:graphic></wp:inline></w:drawing></mc:Choice></mc:AlternateContent></w:r></w:p>"""
        val canvas = """<w:p><w:r><mc:AlternateContent><mc:Choice Requires="wpc"><w:drawing><wp:inline><wp:extent cx="300" cy="100"/><a:graphic><a:graphicData>
            <wpc:wpc>${picture("rId2", 0)}${picture("rId3", 200)}</wpc:wpc></a:graphicData></a:graphic></wp:inline></w:drawing></mc:Choice></mc:AlternateContent></w:r></w:p>"""
            .replace(Regex("(cx|cy|x)=\"(\\d+)\"")) { "${it.groupValues[1]}=\"${it.groupValues[2].toInt() * 12700}\"" }
        for (drawing in listOf(group, canvas)) {
            val pdf = convert(word(drawing, media = listOf(Color.RED, Color.BLUE)))
            assertColor("first picture", Color.RED, pixel(pdf, 72f + 50f, 72f + 50f))
            assertColor("space between them", Color.WHITE, pixel(pdf, 72f + 150f, 72f + 50f))
            assertColor("second picture", Color.BLUE, pixel(pdf, 72f + 250f, 72f + 50f))
        }
    }

    @Test fun wordNumberedListsKeepTheirNumbers() {
        fun item(text: String, level: Int = 0, id: Int = 1) =
            """<w:p><w:pPr><w:numPr><w:ilvl w:val="$level"/><w:numId w:val="$id"/></w:numPr></w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"""
        fun level(index: Int, format: String, text: String) = """<w:lvl w:ilvl="$index"><w:start w:val="1"/><w:numFmt w:val="$format"/>
            <w:lvlText w:val="$text"/><w:pPr><w:ind w:left="${720 * (index + 1)}" w:hanging="360"/></w:pPr></w:lvl>"""
        val numbering = """<w:numbering xmlns:w="urn:w"><w:abstractNum w:abstractNumId="4">${level(0, "decimal", "%1.")}${level(1, "lowerLetter", "%2)")}
            ${level(2, "lowerRoman", "%1.%3")}</w:abstractNum><w:abstractNum w:abstractNumId="5">${level(0, "bullet", "\uF0B7")}</w:abstractNum>
            <w:num w:numId="1"><w:abstractNumId w:val="4"/></w:num><w:num w:numId="2"><w:abstractNumId w:val="5"/></w:num></w:numbering>"""
        val text = text(word(item("Scope") + item("Payment") + item("Deposit", 1) + item("Balance", 1) + item("Termination") + item("Notice", 1) +
            item("Deep", 2) + item("Dot", 0, 2) + item("Plain", 0, 0), numbering))
        val lines = text.lines().map { it.trim().replace(Regex("\\s+"), " ") }
        for (expected in listOf("1. Scope", "2. Payment", "a) Deposit", "b) Balance", "3. Termination", "a) Notice", "3.i Deep", "• Dot", "Plain")) {
            assertTrue("$expected missing from $lines", expected in lines)
        }
    }

    @Test fun wordTablesKeepContentControlsAndLineBreaks() {
        val control = "<w:sdt><w:sdtContent>${p("Total due \$480")}</w:sdtContent></w:sdt>"
        val cell = "<w:tc><w:p><w:r><w:t>123 Main St</w:t><w:br/><w:t>Springfield</w:t></w:r></w:p></w:tc>"
        val nested = "<w:sdt><w:sdtContent><w:sdt><w:sdtContent>${p("Works cited")}</w:sdtContent></w:sdt></w:sdtContent></w:sdt>"
        val text = text(word("""<w:tbl><w:tblGrid><w:gridCol w:w="4000"/><w:gridCol w:w="4000"/><w:gridCol w:w="4000"/></w:tblGrid>
            <w:tr>$cell<w:sdt><w:sdtContent><w:tc>${p("Wrapped cell")}</w:tc></w:sdtContent></w:sdt><w:tc>$control</w:tc></w:tr></w:tbl>$nested"""))
        assertFalse(text, "StSpringfield" in text)
        for (expected in listOf("123 Main St", "Springfield", "Wrapped cell", "Total due \$480", "Works cited")) assertTrue("$expected in $text", expected in text)
    }

    // PowerPoint

    @Test fun slideTextBoxesTablesAndSubtitlesHaveNoStrayBullets() {
        val text = text(slides(
            layout = """<p:sp><p:nvPr><p:ph type="subTitle" idx="1"/></p:nvPr><p:spPr>${frame(40, 40)}</p:spPr><p:txBody><a:bodyPr/><a:lstStyle><a:lvl1pPr marL="0"><a:buNone/></a:lvl1pPr></a:lstStyle></p:txBody></p:sp>""",
            slide = """<p:sp><p:nvPr><p:ph type="subTitle" idx="1"/></p:nvPr><p:spPr/><p:txBody><a:bodyPr/>${ap("Q1 review")}</p:txBody></p:sp>
                ${box("Revenue", 40, 130)}
                <p:graphicFrame><p:nvPr/><p:xfrm><a:off x="${40 * 12700}" y="${220 * 12700}"/><a:ext cx="${400 * 12700}" cy="${60 * 12700}"/></p:xfrm>
                <a:graphic><a:graphicData><a:tbl><a:tblGrid><a:gridCol w="100"/><a:gridCol w="100"/><a:gridCol w="100"/></a:tblGrid>
                <a:tr h="100"><a:tc gridSpan="2"><a:txBody><a:bodyPr/>${ap("Item details")}</a:txBody></a:tc><a:tc hMerge="1"><a:txBody><a:bodyPr/>${ap("")}</a:txBody></a:tc>
                <a:tc><a:txBody><a:bodyPr/>${ap("Total")}</a:txBody></a:tc></a:tr></a:tbl></a:graphicData></a:graphic></p:graphicFrame>
                <p:sp><p:nvPr><p:ph idx="7"/></p:nvPr><p:spPr>${frame(40, 300)}</p:spPr><p:txBody><a:bodyPr/>
                ${ap("First step", """<a:pPr><a:buFont typeface="+mj-lt"/><a:buAutoNum type="arabicPeriod"/></a:pPr>""")}
                ${ap("Second step", """<a:pPr><a:buFont typeface="+mj-lt"/><a:buAutoNum type="arabicPeriod"/></a:pPr>""")}${ap("Point")}</p:txBody></p:sp>"""))
        val lines = text.lines().map { it.trim().replace(Regex("\\s+"), " ") }
        assertTrue("Merged table row lost a cell: $lines", lines.any { "Total" in it })
        for (expected in listOf("Q1 review", "Revenue", "1. First step", "2. Second step", "• Point")) assertTrue("$expected missing from $lines", expected in lines)
        assertFalse(text, "• Item" in text.replace(Regex(" +"), " "))
    }

    @Test fun secondContentPlaceholderDoesNotInheritTheDateStyle() {
        val pdf = convert(slides(
            layout = """<p:sp><p:nvPr><p:ph sz="half" idx="1"/></p:nvPr><p:spPr>${frame(20, 100)}</p:spPr></p:sp>
                <p:sp><p:nvPr><p:ph sz="half" idx="2"/></p:nvPr><p:spPr>${frame(20, 260)}</p:spPr></p:sp>""",
            slide = """<p:sp><p:nvPr><p:ph sz="half" idx="1"/></p:nvPr><p:spPr/><p:txBody><a:bodyPr/>${ap("Left")}</p:txBody></p:sp>
                <p:sp><p:nvPr><p:ph sz="half" idx="2"/></p:nvPr><p:spPr/><p:txBody><a:bodyPr/>${ap("Right")}</p:txBody></p:sp>"""))
        val sizes = glyphSizes(pdf)
        assertEquals("Both columns use the body size", sizes.getValue('L'), sizes.getValue('R'), .5f)
        assertEquals(28f, sizes.getValue('R'), 1f)
    }

    @Test fun lighterAndDarkerThemeColoursAreApplied() {
        val pdf = convert(slides(slide = """<p:sp><p:nvPr/><p:spPr>${frame(40, 40)}<a:prstGeom prst="rect"/><a:solidFill><a:schemeClr val="accent1">
            <a:lumMod val="20000"/><a:lumOff val="80000"/></a:schemeClr></a:solidFill></p:spPr></p:sp>
            <p:sp><p:nvPr/><p:spPr>${frame(40, 200)}<a:prstGeom prst="rect"/><a:solidFill><a:schemeClr val="bg1"><a:lumMod val="50000"/></a:schemeClr></a:solidFill></p:spPr></p:sp>
            <p:sp><p:nvPr/><p:spPr>${frame(40, 320)}<a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="4472C4"><a:tint val="20000"/></a:srgbClr></a:solidFill></p:spPr></p:sp>"""))
        assertColor("Accent 1, lighter 80%", 0xFFDAE3F3.toInt(), pixel(pdf, 200f, 60f), 6)
        assertColor("White, darker 50%", 0xFF7F7F7F.toInt(), pixel(pdf, 200f, 220f), 4)
        assertColor("20% tint is nearly white", 0xFFDAE3F3.toInt(), pixel(pdf, 200f, 340f), 6)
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
