package com.widgetpreneur.pdfprinter

import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

enum class ExportFormat(val extension: String, val label: String, val description: String, val mime: String) {
    WORD("docx", "Word", "Editable paragraphs · DOCX", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    EXCEL("xlsx", "Excel", "Rows and columns · XLSX", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    POWERPOINT("pptx", "PowerPoint", "Editable slides · PPTX", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    TEXT("txt", "Plain text", "Text in reading order · TXT", "text/plain"),
    CSV("csv", "CSV", "Rows and columns · CSV", "text/csv");

    companion object {
        fun forFile(file: File): ExportFormat? = entries.find { it.extension.equals(file.extension, ignoreCase = true) }
    }
}

internal data class ExportLine(val cells: List<String>, val starts: List<Float>) {
    val text get() = cells.joinToString("  ")
}

internal suspend fun PdfEngine.exportEditable(source: File, output: File, format: ExportFormat): Int {
    val pages = load(source).use { document ->
        if (!document.currentAccessPermission.canExtractContent()) {
            throw FileProblem("This PDF doesn’t allow text export.")
        }
        val reader = PositionedText(document.numberOfPages)
        reader.getText(document)
        reader.pages.map { it.toList() }.toMutableList()
    }
    var recognized = 0
    if (pages.any { it.isEmpty() }) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            for (index in pages.indices) {
                coroutineContext.ensureActive()
                if (pages[index].isNotEmpty()) continue
                val bitmap = thumbnail(source, index, maximum = 2300, forOutput = true)
                try {
                    val text = recognizer.readPage(bitmap, index)
                    val rows = mutableListOf<MutableList<PositionedWord>>()
                    val lines = text.textBlocks.flatMap { it.lines }.sortedBy { it.boundingBox?.centerY() ?: 0 }
                    for (line in lines) {
                        val box = line.boundingBox ?: continue
                        val scale = 612f / bitmap.width
                        val word = PositionedWord(line.text, box.left * scale, box.right * scale,
                            box.height() * scale, box.centerY() * scale)
                        val previous = rows.lastOrNull()
                        if (previous == null || abs(word.baselineY - previous.first().baselineY) > maxOf(4f, word.height * .55f)) {
                            rows.add(mutableListOf(word))
                        } else previous.add(word)
                    }
                    pages[index] = rows.map { group -> exportLine(group.sortedBy { it.left }) }
                    if (pages[index].isNotEmpty()) recognized++
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
    coroutineContext.ensureActive()
    if (pages.all { it.isEmpty() }) throw FileProblem("No readable text was found. Try a clearer document.")
    when (format) {
        ExportFormat.WORD -> writeWord(output, pages)
        ExportFormat.EXCEL -> writeExcel(output, pages)
        ExportFormat.POWERPOINT -> writeSlides(output, pages)
        ExportFormat.TEXT -> output.writeText(pages.joinToString("\n\n\u000c\n\n") { page ->
            page.joinToString("\n") { it.text }
        })
        ExportFormat.CSV -> output.bufferedWriter().use { writer ->
            writer.write("\uFEFF")
            pages.flatMap(::spreadsheetRows).forEach { row ->
                coroutineContext.ensureActive()
                writer.write(row.joinToString(",") { value ->
                    val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') &&
                        !numberCell.matches(value)) "'$value" else value
                    "\"${safe.replace("\"", "\"\"")}\""
                })
                writer.write("\r\n")
            }
        }
    }
    return recognized
}

private data class PositionedWord(
    val text: String, val left: Float, val right: Float, val height: Float, val baselineY: Float = 0f,
)

private fun exportLine(words: List<PositionedWord>): ExportLine {
    val cells = mutableListOf<String>()
    val starts = mutableListOf<Float>()
    var last: PositionedWord? = null
    words.forEach { word ->
        val previous = last
        if (previous == null || word.left - previous.right > maxOf(11f, previous.height * 1.45f)) {
            cells.add(word.text)
            starts.add(word.left)
        } else cells[cells.lastIndex] += " " + word.text
        last = word
    }
    return ExportLine(cells, starts)
}

private class PositionedText(pageCount: Int) : PDFTextStripper() {
    val pages = List(pageCount) { mutableListOf<ExportLine>() }
    private val line = mutableListOf<PositionedWord>()

    init { sortByPosition = true }

    override fun endPage(page: PDPage) { flushLine() }

    override fun writeLineSeparator() { flushLine() }

    override fun writeString(text: String, positions: List<TextPosition>) {
        val first = positions.firstOrNull() ?: return
        val last = positions.last()
        if (text.isNotBlank()) line.add(PositionedWord(text, first.xDirAdj, last.xDirAdj + last.widthDirAdj, first.heightDir))
    }

    private fun flushLine() {
        if (line.isNotEmpty()) {
            pages[currentPageNo - 1].add(exportLine(line))
            line.clear()
        }
    }
}

private fun spreadsheetRows(page: List<ExportLine>): List<List<String>> {
    val anchors = page.maxByOrNull { it.cells.size }?.starts.orEmpty()
    if (anchors.size < 2) return page.map { it.cells }
    return page.map { row ->
        if (row.cells.size == anchors.size) row.cells
        else {
            val columns = MutableList(anchors.size) { "" }
            var after = 0
            row.cells.forEachIndexed { i, text ->
                val last = anchors.size - row.cells.size + i
                val nearest = (after..last).minBy { abs(anchors[it] - row.starts[i]) }
                columns[nearest] = text
                after = nearest + 1
            }
            columns
        }
    }
}

private const val XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val CONTENT = "application/vnd.openxmlformats-officedocument"
private val numberCell = Regex("-?(?:0|[1-9]\\d{0,14})(?:\\.\\d{1,8})?")

private fun String.xml(): String = buildString {
    this@xml.codePoints().forEachOrdered { cp ->
        when (cp) {
            38 -> append("&amp;")
            60 -> append("&lt;")
            62 -> append("&gt;")
            34 -> append("&quot;")
            39 -> append("&apos;")
            9, 10, 13, in 32..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(cp)
        }
    }
}

private fun ZipOutputStream.part(path: String, body: String) {
    putNextEntry(ZipEntry(path))
    write((XML + body).toByteArray(Charsets.UTF_8))
    closeEntry()
}

private fun ZipOutputStream.contentTypes(parts: List<Pair<String, String>>) {
    val overrides = parts.joinToString("") { (path, type) -> """<Override PartName="/$path" ContentType="$type"/>""" }
    part("[Content_Types].xml",
        """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>$overrides</Types>""")
}

private fun ZipOutputStream.relationships(path: String, links: List<Pair<String, String>>) {
    val entries = links.mapIndexed { index, (type, target) ->
        """<Relationship Id="rId${index + 1}" Type="$OFFICE/$type" Target="$target"/>"""
    }.joinToString("")
    part(path, """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$entries</Relationships>""")
}

private fun writeWord(file: File, pages: List<List<ExportLine>>) {
    ZipOutputStream(file.outputStream().buffered()).use { zip ->
        val path = "word/document.xml"
        zip.contentTypes(listOf(path to "$CONTENT.wordprocessingml.document.main+xml"))
        zip.relationships("_rels/.rels", listOf("officeDocument" to path))
        fun paragraph(text: String) = """<w:p><w:r><w:t xml:space="preserve">${text.xml()}</w:t></w:r></w:p>"""
        val body = pages.map { page ->
            buildString {
                var index = 0
                while (index < page.size) {
                    val line = page[index]
                    if (line.cells.size < 2) {
                        append(paragraph(line.text))
                        index++
                    } else {
                        val columns = line.cells.size
                        append("""<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/></w:tblPr><w:tblGrid>""")
                        repeat(columns) { append("""<w:gridCol w:w="${9000 / columns}"/>""") }
                        append("</w:tblGrid>")
                        do {
                            append("<w:tr>")
                            page[index++].cells.forEach { append("<w:tc>${paragraph(it)}</w:tc>") }
                            append("</w:tr>")
                        } while (index < page.size && page[index].cells.size == columns)
                        append("</w:tbl>")
                    }
                }
            }
        }.joinToString("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
        zip.part(path, """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="900" w:right="900" w:bottom="900" w:left="900" w:header="0" w:footer="0" w:gutter="0"/></w:sectPr></w:body></w:document>""")
    }
}

private fun excelColumn(index: Int): String {
    var column = index + 1
    val letters = StringBuilder()
    while (column > 0) {
        column--
        letters.append('A' + column % 26)
        column /= 26
    }
    return letters.reverse().toString()
}

private fun writeExcel(file: File, pages: List<List<ExportLine>>) {
    ZipOutputStream(file.outputStream().buffered()).use { zip ->
        val workbook = "xl/workbook.xml"
        val sheets = pages.indices.map { "worksheets/sheet${it + 1}.xml" }
        zip.contentTypes(listOf(workbook to "$CONTENT.spreadsheetml.sheet.main+xml") +
            sheets.map { "xl/$it" to "$CONTENT.spreadsheetml.worksheet+xml" })
        zip.relationships("_rels/.rels", listOf("officeDocument" to workbook))
        zip.relationships("xl/_rels/workbook.xml.rels", sheets.map { "worksheet" to it })
        val names = sheets.indices.joinToString("") { """<sheet name="Page ${it + 1}" sheetId="${it + 1}" r:id="rId${it + 1}"/>""" }
        val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        zip.part(workbook, """<workbook xmlns="$ns" xmlns:r="$OFFICE"><sheets>$names</sheets></workbook>""")
        pages.forEachIndexed { index, page ->
            val rows = spreadsheetRows(page).mapIndexed { rowIndex, row ->
                val number = rowIndex + 1
                val cells = row.mapIndexed { column, value ->
                    val address = excelColumn(column) + number
                    if (value.isEmpty()) ""
                    else if (numberCell.matches(value) && value.count(Char::isDigit) <= 15) """<c r="$address"><v>$value</v></c>"""
                    else """<c r="$address" t="inlineStr"><is><t xml:space="preserve">${value.xml()}</t></is></c>"""
                }.joinToString("")
                """<row r="$number">$cells</row>"""
            }.joinToString("")
            zip.part("xl/${sheets[index]}", """<worksheet xmlns="$ns"><sheetData>$rows</sheetData></worksheet>""")
        }
    }
}

private const val PPT_NS = """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$OFFICE""""
private const val PPT_GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""
private const val PPT_COLORS = """<p:clrMap accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" bg1="lt1" bg2="lt2" folHlink="folHlink" hlink="hlink" tx1="dk1" tx2="dk2"/>"""

private fun writeSlides(file: File, pages: List<List<ExportLine>>) {
    val slides = pages.flatMap { page ->
        page.map { it.text }.chunked(16).ifEmpty { listOf(emptyList()) }
    }
    val presentation = "ppt/presentation.xml"
    val master = "slideMasters/slideMaster1.xml"
    val layout = "slideLayouts/slideLayout1.xml"
    val theme = "theme/theme1.xml"
    val paths = slides.indices.map { "slides/slide${it + 1}.xml" }
    ZipOutputStream(file.outputStream().buffered()).use { zip ->
        zip.contentTypes(listOf(presentation to "$CONTENT.presentationml.presentation.main+xml",
            "ppt/$master" to "$CONTENT.presentationml.slideMaster+xml",
            "ppt/$layout" to "$CONTENT.presentationml.slideLayout+xml",
            "ppt/$theme" to "$CONTENT.theme+xml") +
            paths.map { "ppt/$it" to "$CONTENT.presentationml.slide+xml" })
        zip.relationships("_rels/.rels", listOf("officeDocument" to presentation))
        zip.relationships("ppt/_rels/presentation.xml.rels", listOf("slideMaster" to master) + paths.map { "slide" to it })
        zip.relationships("ppt/slideMasters/_rels/slideMaster1.xml.rels",
            listOf("slideLayout" to "../$layout", "theme" to "../$theme"))
        zip.relationships("ppt/slideLayouts/_rels/slideLayout1.xml.rels", listOf("slideMaster" to "../$master"))
        val ids = slides.indices.joinToString("") { """<p:sldId id="${256 + it}" r:id="rId${it + 2}"/>""" }
        zip.part(presentation, """<p:presentation $PPT_NS><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx="12192000" cy="6858000" type="screen16x9"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
        zip.part("ppt/$master", """<p:sldMaster $PPT_NS><p:cSld><p:spTree>$PPT_GROUP</p:spTree></p:cSld>$PPT_COLORS<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
        zip.part("ppt/$layout", """<p:sldLayout $PPT_NS type="blank"><p:cSld name="Blank"><p:spTree>$PPT_GROUP</p:spTree></p:cSld></p:sldLayout>""")
        zip.part("ppt/$theme", slideTheme())
        slides.forEachIndexed { index, lines ->
            val page = index + 1
            zip.relationships("ppt/slides/_rels/slide$page.xml.rels", listOf("slideLayout" to "../$layout"))
            val text = lines.joinToString("") {
                """<a:p><a:r><a:rPr lang="en-US" sz="1700"><a:solidFill><a:srgbClr val="201A43"/></a:solidFill><a:latin typeface="Arial"/></a:rPr><a:t>${it.xml()}</a:t></a:r></a:p>"""
            }.ifEmpty { "<a:p/>" }
            zip.part("ppt/${paths[index]}", """<p:sld $PPT_NS><p:cSld><p:spTree>$PPT_GROUP<p:sp><p:nvSpPr><p:cNvPr id="2" name="Editable text"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="685800" y="571500"/><a:ext cx="10820400" cy="5715000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr><p:txBody><a:bodyPr wrap="square"><a:normAutofit/></a:bodyPr><a:lstStyle/>$text</p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>""")
        }
    }
}

private fun slideTheme(): String {
    val colors = listOf("dk1" to "201A43", "lt1" to "FFFFFF", "dk2" to "343054", "lt2" to "F7F6FC",
        "accent1" to "463AD9", "accent2" to "08624F", "accent3" to "943B18", "accent4" to "9B2852",
        "accent5" to "2745B9", "accent6" to "095E70", "hlink" to "2745B9", "folHlink" to "6136A2")
        .joinToString("") { (name, color) -> """<a:$name><a:srgbClr val="$color"/></a:$name>""" }
    val font = """<a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/>"""
    val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
    return """<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="PDF Printer"><a:themeElements><a:clrScheme name="PDF Printer">$colors</a:clrScheme><a:fontScheme name="Arial"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme><a:fmtScheme name="Simple"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"""<a:ln w="9525">$fill<a:prstDash val="solid"/></a:ln>""".repeat(3)}</a:lnStyleLst><a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
}
