package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.StaticLayout
import java.io.File
import java.io.PushbackReader

internal fun renderWorkbook(office: OfficePackage, pages: OfficePages, paper: PdfPaper, notes: MutableSet<String>) {
    val part = office.mainPart("xl/workbook.xml")
    val book = office.xml(part)?.takeIf { it.name == "workbook" }
        ?: throw FileProblem("This Excel file doesn’t contain a readable workbook.")
    val relations = office.relations(part)
    val targets = relations.associateBy { it.id }
    val strings = relations.firstOrNull { it.category == "sharedStrings" }?.let {
        office.xml(it.target)?.children("si")?.map(::cellString)
    }.orEmpty()
    val styles = relations.firstOrNull { it.category == "styles" }?.let { office.xml(it.target) }
    val theme = relations.firstOrNull { it.category == "theme" }?.let { office.xml(it.target) }?.descendants("clrScheme")?.firstOrNull()
    val looks = SpreadsheetStyles(styles, theme, book.child("workbookPr")?.flag("date1904") == true)
    val allSheets = book.child("sheets")?.children("sheet").orEmpty()
    val printAreas = book.child("definedNames")?.children("definedName").orEmpty()
        .filter { it["name"] == "_xlnm.Print_Area" }.associateBy { it["localSheetId"] }
    val pagePainter = SpreadsheetPages(pages, paper)
    for ((index, sheet) in allSheets.withIndex()) {
        if (sheet["state"] in setOf("hidden", "veryHidden")) continue
        val target = targets[sheet["rel:id"]] ?: continue
        if (target.category != "worksheet") {
            notes.add("Dedicated chart sheets were skipped.")
            continue
        }
        val grid = office.xml(target.target) ?: throw FileProblem("Couldn’t read the worksheet “" + sheet["name"] + "”.")
        val extents = grid.child("cols")?.children("col")?.mapNotNull { col ->
            val start = col["min"].toIntOrNull()?.minus(1) ?: return@mapNotNull null
            val end = col["max"].toIntOrNull()?.minus(1) ?: start
            val width = ((col.number("width") ?: 9f) * 5.5f + 9f).coerceIn(26f, 300f)
            SheetColumn(start..end, width, col.flag("hidden"))
        }.orEmpty()
        val rows = mutableListOf<SpreadsheetRow>()
        for ((ordinal, row) in grid.child("sheetData")?.children("row").orEmpty().withIndex()) {
            if (row.flag("hidden")) continue
            val rowNumber = row["r"].toIntOrNull() ?: ordinal + 1
            val nextCells = linkedMapOf<Int, SpreadsheetCell>()
            for ((cellIndex, cell) in row.children("c").withIndex()) {
                val column = excelColumn(cell["r"]) ?: cellIndex
                if (column !in 0..16383 || extents.any { column in it.range && it.hidden }) continue
                val style = looks.get(cell["s"].toIntOrNull())
                val value = cell.child("v")?.text.orEmpty()
                val type = cell["t"]
                val text = when (type) {
                    "s" -> value.toIntOrNull()?.let(strings::getOrNull).orEmpty()
                    "inlineStr" -> cell.child("is")?.let(::cellString).orEmpty()
                    "b" -> if (value == "1") "TRUE" else "FALSE"
                    "str", "e", "d" -> value
                    else -> looks.format(value, style.numberFormat)
                }
                if (cell.child("f") != null && (value.isBlank() || value == "0" && type == "str")) {
                    notes.add("Some formulas had no saved result.")
                }
                // Blank cells painted white only hide the grid lines. They must not add pages.
                if (text.isNotEmpty() || style.fill != null && (style.fill != Color.WHITE || style.border)) {
                    val numeric = value.toBigDecimalOrNull() != null && type in setOf("", "n", "b")
                    val foreground = if (numeric && type != "b") looks.foreground(value, style.numberFormat) else null
                    val look = if (foreground == null) style else style.copy(run = style.run.copy(foreground = foreground))
                    nextCells[column] = SpreadsheetCell(text.take(32_767), look, numeric)
                }
            }
            if (nextCells.isNotEmpty()) rows.add(SpreadsheetRow(rowNumber, row.number("ht"), nextCells))
        }
        if (grid.children.any { it.name in setOf("drawing", "legacyDrawing", "picture", "oleObjects") }) {
            notes.add("Review worksheet charts and graphics before printing.")
        }
        val area = printAreas[index.toString()]?.text
        if (area != null && ',' in area) notes.add("Multiple Excel print areas were combined into the used worksheet area.")
        val validArea = area?.takeUnless { ',' in it }?.substringAfterLast('!')?.let(::excelRange)
        val selectedRows = if (validArea == null) rows else rows.mapNotNull { row ->
            if (row.number !in validArea.first) null
            else row.copy(cells = row.cells.filterKeys { it in validArea.second }).takeIf { it.cells.isNotEmpty() }
        }
        val merges = grid.child("mergeCells")?.children("mergeCell").orEmpty().mapNotNull { excelRange(it["ref"]) }
        val orientation = grid.child("pageSetup")?.get("orientation")
        val headings = grid.child("printOptions")?.let { it.flag("headings") || it.flag("gridLines") } == true
        pagePainter.draw(sheet["name"], selectedRows, extents, orientation, merges, headings)
    }
}

internal fun renderDelimitedSheet(source: File, pages: OfficePages, paper: PdfPaper) {
    val rows = mutableListOf<SpreadsheetRow>()
    val content = readOfficeText(source, 12 * 1024 * 1024)
    val separator = csvSeparator(content)
    PushbackReader(content.removePrefix("sep=$separator").reader()).use { reader ->
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoting = false
        var ordinal = 1
        fun finishField() {
            if (fields.size >= 16_384) throw FileProblem("This CSV has too many columns.")
            fields.add(field.toString())
            field.clear()
        }
        fun finishRow() {
            val cells = fields.mapIndexedNotNull { index, value ->
                if (value.isEmpty()) null else index to SpreadsheetCell(value)
            }.toMap()
            if (cells.isNotEmpty()) rows.add(SpreadsheetRow(ordinal, null, cells))
            if (++ordinal > 50_000) throw FileProblem("This CSV has too many rows to convert on this device.")
            fields.clear()
        }
        while (true) {
            val next = reader.read()
            if (next == -1) break
            val char = next.toChar()
            if (quoting) {
                if (char == '"') {
                    val lookahead = reader.read()
                    if (lookahead == '"'.code) field.append('"')
                    else {
                        quoting = false
                        if (lookahead != -1) reader.unread(lookahead)
                    }
                } else field.append(char)
            } else when {
                char == '"' && field.isEmpty() -> quoting = true
                char == separator -> finishField()
                char == '\r' || char == '\n' -> {
                    if (char == '\r') {
                        val lookahead = reader.read()
                        if (lookahead != '\n'.code && lookahead != -1) reader.unread(lookahead)
                    }
                    finishField()
                    finishRow()
                }
                else -> field.append(char)
            }
            if (field.length > 32_767) throw FileProblem("A CSV cell is too long to convert.")
        }
        if (quoting) throw FileProblem("This CSV contains an incomplete quoted field.")
        if (field.isNotEmpty() || fields.isNotEmpty()) {
            finishField()
            finishRow()
        }
    }
    SpreadsheetPages(pages, paper).draw(source.nameWithoutExtension, rows, emptyList(), null, emptyList(), true)
}

/** Excel writes semicolons where the comma is the decimal separator, and tabs for "Unicode text". */
private fun csvSeparator(content: String): Char {
    if (content.startsWith("sep=")) content.getOrNull(4)?.let { return it }
    val lines = mutableListOf(mutableMapOf<Char, Int>())
    var quoted = false
    var decimalCommas = true
    for ((index, char) in content.withIndex()) {
        if (char == '"') quoted = !quoted
        else if (quoted) continue
        else if (char == '\n' || char == '\r') { if (lines.size == 40) break else lines.add(mutableMapOf()) }
        else if (char == ',' || char == ';' || char == '\t') {
            lines.last().merge(char, 1, Int::plus)
            if (char == ',' && !(content.getOrElse(index - 1) { ' ' }.isDigit() && content.getOrElse(index + 1) { ' ' }.isDigit())) decimalCommas = false
        }
    }
    // The separator comes equally often on most lines. The commas of "1,50" and the semicolons of a list do not.
    val candidates = if (decimalCommas) listOf('\t', ';', ',') else listOf('\t', ',', ';')
    return candidates.maxWith(compareBy(
        { mark -> lines.mapNotNull { it[mark] }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0 },
        { mark -> lines.count { mark in it } },
    ))
}

private fun cellString(node: OfficeNode) = node.children.filter { it.name == "t" || it.name == "r" }
    .joinToString("") { if (it.name == "t") it.text else it.child("t")?.text.orEmpty() }

private fun excelColumn(address: String): Int? {
    val name = address.removePrefix("$").takeWhile { it in 'A'..'Z' }
    if (name.isEmpty() || name.length > 3) return null
    return name.fold(0) { result, char -> result * 26 + (char - 'A' + 1) } - 1
}

private fun excelRange(address: String): Pair<IntRange, IntRange>? {
    val from = address.substringBefore(':').replace("$", "")
    val to = address.substringAfter(':', from).replace("$", "")
    val first = from.dropWhile(Char::isLetter).toIntOrNull() ?: return null
    val last = to.dropWhile(Char::isLetter).toIntOrNull() ?: return null
    val left = excelColumn(from) ?: return null
    val right = excelColumn(to) ?: return null
    return first..last to left..right
}

private data class SpreadsheetRow(val number: Int, val height: Float?, val cells: Map<Int, SpreadsheetCell>)
private data class SpreadsheetCell(val text: String, val style: SpreadsheetLook = SpreadsheetLook(), val numeric: Boolean = false)
private data class SheetColumn(val range: IntRange, val width: Float, val hidden: Boolean)
private data class SpreadsheetLook(
    val run: OfficeRun = OfficeRun("", size = 10f), val fill: Int? = null, val border: Boolean = false,
    val horizontal: String = "", val numberFormat: Int = 0,
)

// The 64 indexed colours every workbook can refer to. The first eight are repeated.
internal val excelPalette = ("000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF 000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF " +
    "800000 008000 000080 808000 800080 008080 C0C0C0 808080 9999FF 993366 FFFFCC CCFFFF 660066 FF8080 0066CC CCCCFF " +
    "000080 FF00FF FFFF00 00FFFF 800080 800000 008080 0000FF 00CCFF CCFFFF CCFFCC FFFF99 99CCFF FF99CC CC99FF FFCC99 " +
    "3366FF 33CCCC 99CC00 FFCC00 FF9900 FF6600 666699 969696 003366 339966 003300 333300 993300 993366 333399 333333").split(' ')

private class SpreadsheetStyles(node: OfficeNode?, theme: OfficeNode?, private val date1904: Boolean) {
    private val palette = node?.child("colors")?.child("indexedColors")?.children("rgbColor")?.map { it["rgb"] }?.takeIf { it.isNotEmpty() }
        ?: excelPalette
    private val themeColors = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
        .map { name -> theme?.child(name)?.children?.firstOrNull()?.let { officeColor(it["lastClr"].ifEmpty { it["val"] }) } }
    private fun color(node: OfficeNode?): Int? {
        if (node == null) return null
        val base = officeColor(node["rgb"]) ?: node["theme"].toIntOrNull()?.let(themeColors::getOrNull)
            ?: node["indexed"].toIntOrNull()?.let(palette::getOrNull)?.let(::officeColor) ?: return null
        val tint = node.number("tint")?.coerceIn(-1f, 1f) ?: return base
        return officeLuminance(base) { if (tint < 0) it * (1 + tint) else it * (1 - tint) + tint }
    }
    private val fonts = node?.child("fonts")?.children("font").orEmpty().map { font ->
        OfficeRun("", size = (font.child("sz")?.number("val") ?: 10f).coerceIn(5f, 60f),
            foreground = color(font.child("color")) ?: Color.BLACK,
            bold = font.child("b")?.isOn() == true, italic = font.child("i")?.isOn() == true,
            underline = font.child("u")?.isOn() == true,
            family = officeFamily(font.child("name")?.get("val").orEmpty()))
    }
    private val fills = node?.child("fills")?.children("fill").orEmpty().map { fill ->
        fill.child("patternFill")?.takeIf { it["patternType"] == "solid" }?.let { color(it.child("fgColor")) }
            // One colour of the gradient keeps white headings readable.
            ?: color(fill.child("gradientFill")?.child("stop")?.child("color"))
    }
    private val borders = node?.child("borders")?.children("border").orEmpty().map { border ->
        border.children.any { it["style"].isNotEmpty() }
    }
    private val numbers = node?.child("numFmts")?.children("numFmt").orEmpty()
        .associate { it["numFmtId"].toIntOrNull() to it["formatCode"] }
    private val appearances = node?.child("cellXfs")?.children("xf").orEmpty().map { style ->
        fun lookup(name: String) = style[name].toIntOrNull() ?: 0
        SpreadsheetLook(fonts.getOrNull(lookup("fontId")) ?: OfficeRun("", size = 10f),
            fills.getOrNull(lookup("fillId")), borders.getOrNull(lookup("borderId")) == true,
            style.child("alignment")?.get("horizontal").orEmpty(), lookup("numFmtId"))
    }

    fun get(index: Int?) = appearances.getOrNull(index ?: 0) ?: SpreadsheetLook()

    private val formats = mutableMapOf<Int, ExcelNumberFormat>()

    private fun numberFormat(style: Int) = formats.getOrPut(style) {
        ExcelNumberFormat(numbers[style]?.takeIf(String::isNotBlank) ?: excelBuiltInFormats[style] ?: "General", date1904)
    }

    fun format(raw: String, style: Int): String = numberFormat(style).format(raw)
    fun foreground(raw: String, style: Int): Int? = numberFormat(style).foreground(raw)
}

private class SpreadsheetPages(private val pages: OfficePages, private val paper: PdfPaper) {
    private val margin = 34f
    private val top = 70f
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCAD1DE.toInt(); strokeWidth = .55f }
    private val strongGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF555D71.toInt(); strokeWidth = .75f }
    private val background = Paint()
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF25224C.toInt(); textSize = 17f }

    fun draw(name: String, rows: List<SpreadsheetRow>, widths: List<SheetColumn>, orientation: String?,
             merges: List<Pair<IntRange, IntRange>>, showGrid: Boolean) {
        if (rows.isEmpty()) return
        val used = rows.flatMapTo(sortedSetOf()) { it.cells.keys }
        val shown = (used.first()..used.last()).filterNot { id -> widths.any { id in it.range && it.hidden } }
        val preferred = shown.associateWith { column ->
            val width = widths.firstOrNull { column in it.range }?.width
                ?: ((rows.asSequence().mapNotNull { it.cells[column]?.text?.length }.take(500).maxOrNull() ?: 5) * 5.5f + 12f)
                    .coerceIn(45f, 185f)
            maxOf(width, longestWord(column, rows, merges).coerceAtMost(185f))
        }
        val landscape = orientation == "landscape" || orientation != "portrait" && preferred.values.sum() > paper.width - 2 * margin
        val pageWidth = if (landscape) paper.height else paper.width
        val pageHeight = if (landscape) paper.width else paper.height
        val bands = mutableListOf<MutableList<Int>>()
        var width = 0f
        for (column in shown) {
            if (bands.isEmpty() || width + preferred.getValue(column) > pageWidth - 2 * margin) {
                bands.add(mutableListOf())
                width = 0f
            }
            bands.last().add(column)
            width += preferred.getValue(column)
        }
        for ((bandIndex, band) in bands.withIndex()) {
            val heading = if (bands.size == 1) name else "$name · Columns " + (bandIndex + 1) + " of " + bands.size
            var canvas = start(pageWidth, pageHeight, heading)
            var y = top
            for (row in rows) {
                val cells = cellsFor(row, band, preferred, merges)
                if (cells.none { it.layout != null || it.cell?.style?.fill != null }) continue
                val height = maxOf(row.height ?: 16f, (cells.maxOfOrNull { it.layout?.height ?: 0 } ?: 0) + 8f)
                var rowOffset = 0f
                while (rowOffset < height) {
                    val slice = (height - rowOffset).coerceAtMost(pageHeight - margin - top)
                    if (y + slice > pageHeight - margin) {
                        canvas = start(pageWidth, pageHeight, heading)
                        y = top
                    }
                    drawRow(canvas, y, slice, rowOffset, cells, showGrid)
                    y += slice
                    rowOffset += slice
                }
            }
        }
        pages.finish()
    }

    /** The room a column needs so that no number or single word is broken across two lines. */
    private fun longestWord(column: Int, rows: List<SpreadsheetRow>, merges: List<Pair<IntRange, IntRange>>): Float {
        val merged = merges.filter { (_, columns) -> column in columns && columns.first != columns.last }.map { it.first }
        val words = rows.asSequence().filter { row -> merged.none { row.number in it } }.mapNotNull { it.cells[column] }
            .flatMap { cell -> cell.text.splitToSequence(' ', '\n', '\t').map { cell.style.run.copy(text = it) } }
        return words.sortedByDescending { it.text.length * it.size }.take(12).maxOfOrNull { officeTextWidth(it) + 10f } ?: 0f
    }

    private fun start(width: Float, height: Float, name: String) = pages.start(width, height).apply {
        save()
        clipRect(margin, 0f, width - margin, top)
        drawText(name, margin, 49f, title)
        restore()
    }

    private fun cellsFor(row: SpreadsheetRow, band: List<Int>, widths: Map<Int, Float>,
                         merges: List<Pair<IntRange, IntRange>>): List<PaintedCell> {
        val painted = mutableListOf<PaintedCell>()
        var pos = 0
        while (pos < band.size) {
            val column = band[pos]
            val horizontalMerge = merges.firstOrNull { (rows, columns) -> row.number == rows.first && column in columns }
            val length = if (horizontalMerge == null) 1
                else band.subList(pos, band.size).takeWhile { it in horizontalMerge.second }.size.coerceAtLeast(1)
            val width = band.subList(pos, pos + length).sumOf { widths.getValue(it).toDouble() }.toFloat()
            val cell = row.cells[column]
            val layout = cell?.takeIf { it.text.isNotEmpty() }?.let {
                val alignment = officeAlignment(it.style.horizontal.ifEmpty { if (it.numeric) "right" else "left" })
                officeLayout(listOf(it.style.run.copy(text = it.text)), width - 8f, alignment)
            }
            painted.add(PaintedCell(width, cell, layout))
            pos += length
        }
        return painted
    }

    private fun drawRow(canvas: Canvas, y: Float, height: Float, offset: Float,
                        cells: List<PaintedCell>, showGrid: Boolean) {
        var x = margin
        for (entry in cells) {
            val end = x + entry.width
            entry.cell?.style?.fill?.let {
                background.color = it
                canvas.drawRect(x, y, end, y + height, background)
            }
            if (showGrid || entry.cell?.style?.border == true) {
                val pen = if (entry.cell?.style?.border == true) strongGrid else grid
                canvas.drawLine(x, y, end, y, pen)
                canvas.drawLine(x, y + height, end, y + height, pen)
                canvas.drawLine(x, y, x, y + height, pen)
                canvas.drawLine(end, y, end, y + height, pen)
            }
            entry.layout?.let { layout ->
                canvas.save()
                canvas.clipRect(x + 1, y, end - 1, y + height)
                canvas.translate(x + 4f, y + 4f - offset)
                layout.draw(canvas)
                canvas.restore()
            }
            x = end
        }
    }

    private data class PaintedCell(val width: Float, val cell: SpreadsheetCell?, val layout: StaticLayout?)
}
