package com.widgetpreneur.pdfprinter

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A picture of the PDF. [name] is its file inside the document, [cut] the share that is hidden on each side. */
internal data class ExportPicture(val place: PageRegion, val name: String, val cut: PageRegion? = null)

/** A line in another direction than the page, such as a note along its edge. 90 degrees reads downwards. */
internal data class TurnedText(val text: String, val place: PageRegion, val look: WordLook, val degrees: Int)

/** One page of the PDF, measured in points from the top left corner. */
internal class ExportPage(
    val width: Float, val height: Float, val words: List<PageWord>, val pictures: List<ExportPicture> = emptyList(),
    val turned: List<TurnedText> = emptyList(), private val rules: List<PageRegion> = emptyList(),
) {
    val blocks = pageBlocks(words)

    /** Whether the PDF draws lines between the rows of this table. */
    fun isRuled(table: PageBlock.Table): Boolean {
        val place = table.place
        val across = rules.filter { it.width > it.height && it.overlaps(PageRegion(place.left, place.top - 12f, place.right, place.bottom + 12f)) }
        return across.map { it.top.roundToInt() }.distinct().size > maxOf(1, table.rows.size / 2)
    }

    /** Text and pictures in reading order: a picture comes before the first text below its middle. */
    fun flow(): List<Any> {
        val flow = blocks.toMutableList<Any>()
        for (picture in pictures.sortedWith(compareBy({ it.place.top }, { it.place.left }))) {
            fun beside(item: Any) = item is PageBlock && item.place.left < picture.place.right && item.place.right > picture.place.left
            val next = flow.indexOfFirst { beside(it) && (it as PageBlock).place.center.y >= picture.place.center.y }
            val last = flow.indexOfLast { beside(it) || it is ExportPicture }
            flow.add(if (next >= 0) next else if (last >= 0) last + 1 else flow.size, picture)
        }
        return flow
    }
}

/** The size of ordinary text decides what is a heading. */
private class Headings(pages: List<ExportPage>) {
    private val body = pages.flatMap { it.words }.groupBy { it.look.size }.maxByOrNull { (_, words) -> words.sumOf { it.text.length } }?.key ?: 11f
    private val sizes = pages.flatMap { page -> page.blocks.filterIsInstance<PageBlock.Paragraph>().filter(::standsOut).map { it.size } }
        .distinct().sortedDescending().take(3)

    private fun standsOut(paragraph: PageBlock.Paragraph) =
        paragraph.size >= body * 1.15f && paragraph.lines.size <= 3 && paragraph.text.length <= 160 && paragraph.text.any { it.isLetter() }

    fun level(paragraph: PageBlock.Paragraph): Int? =
        if (standsOut(paragraph)) sizes.indexOf(paragraph.size).takeIf { it >= 0 }?.plus(1) else null
}

private const val XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val CONTENT = "application/vnd.openxmlformats-officedocument"
private const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006"

internal fun String.xml(): String = buildString {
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
    val defaults = listOf("rels" to "application/vnd.openxmlformats-package.relationships+xml", "xml" to "application/xml",
        "jpeg" to "image/jpeg", "png" to "image/png").joinToString("") { (end, type) -> """<Default Extension="$end" ContentType="$type"/>""" }
    part("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">$defaults$overrides</Types>""")
}

private fun ZipOutputStream.relationships(path: String, links: List<Pair<String, String>>) {
    val entries = links.mapIndexed { index, (type, target) ->
        """<Relationship Id="rId${index + 1}" Type="$OFFICE/$type" Target="$target"/>"""
    }.joinToString("")
    part(path, """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$entries</Relationships>""")
}

private val WordFont.family get() = when (this) {
    WordFont.SANS -> "Arial"
    WordFont.SERIF -> "Times New Roman"
    WordFont.MONO -> "Courier New"
}
private val WordLook.hex get() = "%06X".format(java.util.Locale.ROOT, color and 0xFFFFFF)
private fun Float.twips() = (this * 20).roundToInt()
private fun Float.emu() = (this * 12700).roundToLong()

/** Letters reach a little higher and lower than the box around the words. */
private const val LINE = 1.17f
private val PageLine.start get() = place.top + place.height * .83f - size * .92f
private val PageBlock.Paragraph.pitch
    get() = if (lines.size > 1) (lines.last().middle - lines.first().middle) / (lines.size - 1) else size * LINE

private fun pictureShare(cut: PageRegion?) = cut?.let {
    fun part(value: Float) = (value * 100_000).roundToInt()
    """<a:srcRect l="${part(it.left)}" t="${part(it.top)}" r="${part(it.right)}" b="${part(it.bottom)}"/>"""
}.orEmpty()

/** Numbers end at the same place, words start at the same place. */
private fun PageBlock.Table.aligned(column: Int): TextAlign {
    val cells = rows.mapNotNull { it[column] }
    val starts = cells.map { it.first().place.left }
    val ends = cells.map { it.last().place.right }
    val middles = starts.zip(ends) { a, b -> (a + b) / 2 }
    fun List<Float>.spread() = sumOf { abs(it - sorted()[size / 2]).toDouble() }
    val (left, right, middle) = listOf(starts, ends, middles).map { it.spread() }
    return when {
        cells.size < 2 || left <= right && left <= middle -> TextAlign.LEFT
        right <= middle -> TextAlign.RIGHT
        else -> TextAlign.CENTER
    }
}

/** The width of the columns and the space beside their text, so that text and numbers stay where they are. */
private class TableGrid(table: PageBlock.Table) {
    val aligned = table.columns.indices.map { table.aligned(it) }
    val edges = buildList {
        val columns = table.columns
        add(columns.first().start - if (aligned.first() == TextAlign.LEFT) 0f else 6f)
        for (i in 1..columns.lastIndex) {
            val from = columns[i - 1].endInclusive
            val to = maxOf(columns[i].start, from)
            val space = minOf(6f, (to - from) / 2f)
            // The free space goes to the side where longer text would need it.
            add(when {
                aligned[i - 1] == TextAlign.LEFT && aligned[i] == TextAlign.LEFT -> to - space
                aligned[i - 1] == TextAlign.RIGHT && aligned[i] == TextAlign.RIGHT -> from + space
                else -> (from + to) / 2f
            })
        }
        add(columns.last().run { endInclusive + 6f + if (aligned.last() == TextAlign.LEFT) (endInclusive - start) * .1f else 0f })
    }
    val widths = edges.zipWithNext { a, b -> (b - a).coerceAtLeast(4f) }
    val left = table.columns.mapIndexed { i, column -> when (aligned[i]) {
        TextAlign.LEFT -> column.start - edges[i]
        TextAlign.CENTER -> column.start + column.endInclusive - edges[i] - edges[i + 1]
        TextAlign.RIGHT -> 0f
    }.coerceAtLeast(0f) }
    val right = table.columns.mapIndexed { i, column -> when (aligned[i]) {
        TextAlign.LEFT -> 0f
        TextAlign.CENTER -> edges[i] + edges[i + 1] - column.start - column.endInclusive
        TextAlign.RIGHT -> edges[i + 1] - column.endInclusive
    }.coerceAtLeast(0f) }
}

private val slideSide = mapOf(TextAlign.LEFT to "l", TextAlign.CENTER to "ctr", TextAlign.RIGHT to "r")

private fun cellRuns(words: List<PageWord>): List<TextRun> = PageBlock.Paragraph(listOf(PageLine(listOf(words))), TextAlign.LEFT, 0f..0f).runs

internal fun ZipOutputStream.wordTypes() {
    contentTypes(listOf("word/document.xml" to "$CONTENT.wordprocessingml.document.main+xml", "word/styles.xml" to "$CONTENT.wordprocessingml.styles+xml"))
    relationships("_rels/.rels", listOf("officeDocument" to "word/document.xml"))
}

/** Writes the pages as running text: paragraphs, headings, tables and pictures, on paper of the size of the PDF. */
internal fun ZipOutputStream.writeWord(pages: List<ExportPage>) {
    val names = pages.flatMap { it.pictures }.map { it.name }.distinct()
    relationships("word/_rels/document.xml.rels", listOf("styles" to "styles.xml") + names.map { "image" to "media/$it" })
    part("word/styles.xml", wordStyles())
    val headings = Headings(pages)
    var drawings = 0
    val body = StringBuilder()
    var index = 0
    while (index < pages.size) {
        val first = pages[index]
        val section = pages.drop(index).takeWhile { abs(it.width - first.width) < 1f && abs(it.height - first.height) < 1f }
        val places = section.flatMap { page -> page.blocks.map { it.place } + page.pictures.map { it.place } }
        val left = (places.minOfOrNull { it.left } ?: 54f).coerceIn(18f, first.width * .3f)
        val right = (first.width - (places.maxOfOrNull { it.right } ?: (first.width - 54f))).coerceIn(18f, first.width * .3f)
        val top = (places.minOfOrNull { it.top } ?: 54f).coerceIn(18f, first.height * .3f)
        val bottom = ((first.height - (places.maxOfOrNull { it.bottom } ?: 0f)) / 2f).coerceIn(18f, 54f)
        val room = first.width - left - right
        section.forEachIndexed { number, page ->
            val flow = page.flow() + page.turned
            var y = top
            var breaks = number > 0
            // The gaps of the page are kept as long as everything still fits on one page.
            val heights = flow.map { item ->
                when (item) {
                    is PageBlock.Paragraph -> ceil(item.lines.sumOf { it.place.width.toDouble() } / room * .98).toInt().coerceIn(1, item.lines.size) * item.pitch
                    is PageBlock -> item.place.height * 1.1f
                    is ExportPicture -> item.place.height * minOf(1f, room / item.place.width)
                    else -> (item as TurnedText).look.size * LINE
                }
            }
            val gaps = flow.zip(heights) { item, height ->
                val start = when (item) {
                    is PageBlock.Paragraph -> item.lines.first().start
                    is PageBlock -> item.place.top
                    is ExportPicture -> item.place.top
                    else -> y
                }
                val gap = if (start < y - 24f) 8f else (start - y).coerceAtLeast(0f)
                y = maxOf(start, if (start < y - 24f) 0f else y) + height
                gap
            }
            val spare = (first.height - top - bottom - heights.sum()).coerceAtLeast(0f)
            val share = if (gaps.sum() > spare) spare / gaps.sum() else 1f
            if (flow.isEmpty()) body.append(wordParagraph("", breaks))
            flow.forEachIndexed { i, item ->
                val gap = gaps[i] * share
                when (item) {
                    is PageBlock.Paragraph -> body.append(wordParagraph(item, breaks, gap, left, headings.level(item)))
                    is PageBlock.Table -> {
                        if (breaks || i == 0 || flow[i - 1] is PageBlock.Table) body.append(wordParagraph("", breaks, thin = true))
                        body.append(wordTable(item, page.isRuled(item), left))
                        if (flow.getOrNull(i + 1) !is PageBlock.Paragraph) body.append(wordParagraph("", thin = true))
                    }
                    is ExportPicture -> body.append(wordPicture(item, names.indexOf(item.name) + 2, ++drawings, breaks, gap, left, room))
                    is TurnedText -> body.append(wordParagraph(wordRuns(listOf(TextRun(item.text, item.look))), breaks))
                }
                breaks = false
            }
        }
        index += section.size
        val turned = if (first.width > first.height) """ w:orient="landscape"""" else ""
        val shape = """<w:sectPr><w:pgSz w:w="${first.width.twips()}" w:h="${first.height.twips()}"$turned/><w:pgMar w:top="${top.twips()}" w:right="${right.twips()}" w:bottom="${bottom.twips()}" w:left="${left.twips()}" w:header="0" w:footer="0" w:gutter="0"/></w:sectPr>"""
        body.append(if (index < pages.size) """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="20" w:lineRule="exact"/>$shape</w:pPr></w:p>""" else shape)
    }
    part("word/document.xml", """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$OFFICE" xmlns:wp="$DRAWING/wordprocessingDrawing" xmlns:a="$DRAWING/main" xmlns:pic="$DRAWING/picture"><w:body>$body</w:body></w:document>""")
}

private fun wordParagraph(runs: String, breaks: Boolean = false, thin: Boolean = false): String {
    val page = if (breaks) "<w:pageBreakBefore/>" else ""
    val space = if (thin) """<w:spacing w:before="0" w:after="0" w:line="20" w:lineRule="exact"/>""" else ""
    return "<w:p><w:pPr>$page$space</w:pPr>$runs</w:p>"
}

private fun wordParagraph(paragraph: PageBlock.Paragraph, breaks: Boolean, gap: Float, margin: Float, level: Int?): String = buildString {
    val first = paragraph.lines.first()
    val left = (if (paragraph.lines.size > 1) paragraph.lines.drop(1).minOf { it.place.left } else first.place.left) - paragraph.column.start
    append("<w:p><w:pPr>")
    if (level != null) append("""<w:pStyle w:val="Heading$level"/>""")
    if (breaks) append("<w:pageBreakBefore/>")
    if (first.cells.size > 1) {
        append("<w:tabs>")
        first.cells.drop(1).forEach { cell ->
            val end = cell.last().place.right
            val atEdge = cell === first.cells.last() && paragraph.column.endInclusive - end < 3f
            val at = (if (atEdge) end else cell.first().place.left) - margin
            append("""<w:tab w:val="${if (atEdge) "right" else "left"}" w:pos="${at.coerceAtLeast(1f).twips()}"/>""")
        }
        append("</w:tabs>")
    }
    val line = if (paragraph.lines.size > 1) """ w:line="${paragraph.pitch.twips()}" w:lineRule="atLeast"""" else ""
    append("""<w:spacing w:before="${gap.twips()}" w:after="0"$line/>""")
    if (paragraph.align == TextAlign.LEFT) {
        val opening = if (paragraph.lines.size > 1) first.place.left - paragraph.column.start - left else 0f
        val turn = if (opening >= 0) """w:firstLine="${opening.twips()}"""" else """w:hanging="${(-opening).twips()}""""
        if (left > 1f || abs(opening) > 1f) append("""<w:ind w:left="${left.coerceAtLeast(0f).twips()}" $turn/>""")
    } else append("""<w:jc w:val="${paragraph.align.name.lowercase()}"/>""")
    append("</w:pPr>")
    append(wordRuns(paragraph.runs))
    append("</w:p>")
}

private fun wordRuns(runs: List<TextRun>) = runs.joinToString("") { run ->
    val look = run.look
    val style = (if (look.bold) "<w:b/>" else "") + (if (look.italic) "<w:i/>" else "") +
        (if (look.color and 0xFFFFFF != 0) """<w:color w:val="${look.hex}"/>""" else "")
    val size = (look.size * 2).roundToInt().coerceIn(2, 800)
    val text = run.text.split('\t').joinToString("<w:tab/>") { if (it.isEmpty()) "" else """<w:t xml:space="preserve">${it.xml()}</w:t>""" }
    """<w:r><w:rPr><w:rFonts w:ascii="${look.font.family}" w:hAnsi="${look.font.family}" w:cs="${look.font.family}"/>$style<w:sz w:val="$size"/><w:szCs w:val="$size"/></w:rPr>$text</w:r>"""
}

private fun wordTable(table: PageBlock.Table, ruled: Boolean, margin: Float): String = buildString {
    val grid = TableGrid(table)
    val widths = grid.widths.map { it.twips() }
    append("""<w:tbl><w:tblPr><w:tblW w:w="${widths.sum()}" w:type="dxa"/><w:tblInd w:w="${(grid.edges.first() - margin).coerceAtLeast(0f).twips()}" w:type="dxa"/>""")
    if (ruled) append(listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("", "<w:tblBorders>", "</w:tblBorders>") {
        """<w:$it w:val="single" w:sz="4" w:space="0" w:color="A6A6A6"/>"""
    })
    append("""<w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>""")
    widths.forEach { append("""<w:gridCol w:w="$it"/>""") }
    append("</w:tblGrid>")
    table.rows.forEachIndexed { index, row ->
        val gap = if (index == 0) 0f else (table.lines[index].start - table.lines[index - 1].start - table.lines[index - 1].size * LINE).coerceIn(0f, 24f)
        append("<w:tr>")
        row.forEachIndexed { column, cell ->
            append("""<w:tc><w:tcPr><w:tcW w:w="${widths[column]}" w:type="dxa"/><w:tcMar><w:left w:w="${grid.left[column].twips()}" w:type="dxa"/><w:right w:w="${grid.right[column].twips()}" w:type="dxa"/></w:tcMar></w:tcPr><w:p><w:pPr><w:spacing w:before="${gap.twips()}" w:after="0"/><w:jc w:val="${grid.aligned[column].name.lowercase()}"/></w:pPr>""")
            if (cell != null) append(wordRuns(cellRuns(cell)))
            append("</w:p></w:tc>")
        }
        append("</w:tr>")
    }
    append("</w:tbl>")
}

private fun wordPicture(picture: ExportPicture, link: Int, id: Int, breaks: Boolean, gap: Float, margin: Float, room: Float): String {
    val scale = minOf(1f, room / picture.place.width)
    val size = """cx="${(picture.place.width * scale).emu().coerceAtLeast(1)}" cy="${(picture.place.height * scale).emu().coerceAtLeast(1)}""""
    val before = picture.place.left - margin
    val centered = before > room * .06f && abs(before - (margin + room - picture.place.right)) <= room * .04f
    val side = if (centered) """<w:jc w:val="center"/>""" else ""
    val indent = if (!centered && before > 1f && scale == 1f) """<w:ind w:left="${before.twips()}"/>""" else ""
    val page = if (breaks) "<w:pageBreakBefore/>" else ""
    return """<w:p><w:pPr>$page<w:spacing w:before="${gap.twips()}" w:after="0"/>$indent$side</w:pPr><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent $size/><wp:docPr id="$id" name="Picture $id"/><a:graphic><a:graphicData uri="$DRAWING/picture"><pic:pic><pic:nvPicPr><pic:cNvPr id="$id" name="Picture $id"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rId$link"/>${pictureShare(picture.cut)}<a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext $size/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
}

private fun wordStyles(): String {
    val headings = (1..3).joinToString("") { level ->
        """<w:style w:type="paragraph" w:styleId="Heading$level"><w:name w:val="heading $level"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:outlineLvl w:val="${level - 1}"/></w:pPr></w:style>"""
    }
    return """<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/><w:sz w:val="22"/><w:szCs w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:before="0" w:after="0"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>$headings</w:styles>"""
}

private const val PPT_NS = """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="$DRAWING/main" xmlns:r="$OFFICE""""
private const val PPT_GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""
private const val PPT_COLORS = """<p:clrMap accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" bg1="lt1" bg2="lt2" folHlink="folHlink" hlink="hlink" tx1="dk1" tx2="dk2"/>"""
private const val MASTER = "slideMasters/slideMaster1.xml"
private const val LAYOUT = "slideLayouts/slideLayout1.xml"
private const val THEME = "theme/theme1.xml"

internal fun ZipOutputStream.slideTypes(count: Int) {
    contentTypes(listOf("ppt/presentation.xml" to "$CONTENT.presentationml.presentation.main+xml",
        "ppt/$MASTER" to "$CONTENT.presentationml.slideMaster+xml", "ppt/$LAYOUT" to "$CONTENT.presentationml.slideLayout+xml",
        "ppt/$THEME" to "$CONTENT.theme+xml") + (1..count).map { "ppt/slides/slide$it.xml" to "$CONTENT.presentationml.slide+xml" })
    relationships("_rels/.rels", listOf("officeDocument" to "ppt/presentation.xml"))
}

/** Writes one slide for every page. Text, tables and pictures stay where they are on the page. */
internal fun ZipOutputStream.writeSlides(pages: List<ExportPage>) {
    // PowerPoint accepts slides between 1 and 56 inches.
    val size = pages.first().let { page ->
        val scale = (72f / minOf(page.width, page.height)).coerceAtLeast(1f).coerceAtMost(4032f / maxOf(page.width, page.height))
        page.width * scale to page.height * scale
    }
    relationships("ppt/_rels/presentation.xml.rels", listOf("slideMaster" to MASTER) + pages.indices.map { "slide" to "slides/slide${it + 1}.xml" })
    relationships("ppt/slideMasters/_rels/slideMaster1.xml.rels", listOf("slideLayout" to "../$LAYOUT", "theme" to "../$THEME"))
    relationships("ppt/slideLayouts/_rels/slideLayout1.xml.rels", listOf("slideMaster" to "../$MASTER"))
    val ids = pages.indices.joinToString("") { """<p:sldId id="${256 + it}" r:id="rId${it + 2}"/>""" }
    part("ppt/presentation.xml", """<p:presentation $PPT_NS><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx="${size.first.emu()}" cy="${size.second.emu()}"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
    part("ppt/$MASTER", """<p:sldMaster $PPT_NS><p:cSld><p:bg><p:bgRef idx="1001"><a:schemeClr val="bg1"/></p:bgRef></p:bg><p:spTree>$PPT_GROUP</p:spTree></p:cSld>$PPT_COLORS<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
    part("ppt/$LAYOUT", """<p:sldLayout $PPT_NS type="blank"><p:cSld name="Blank"><p:spTree>$PPT_GROUP</p:spTree></p:cSld></p:sldLayout>""")
    part("ppt/$THEME", slideTheme())
    pages.forEachIndexed { index, page ->
        val names = page.pictures.map { it.name }.distinct()
        relationships("ppt/slides/_rels/slide${index + 1}.xml.rels", listOf("slideLayout" to "../$LAYOUT") + names.map { "image" to "../media/$it" })
        part("ppt/slides/slide${index + 1}.xml", """<p:sld $PPT_NS><p:cSld><p:spTree>$PPT_GROUP${SlideShapes(page, names, size).all()}</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>""")
    }
}

private class SlideShapes(private val page: ExportPage, private val names: List<String>, slide: Pair<Float, Float>) {
    private val scale = minOf(slide.first / page.width, slide.second / page.height)
    private val across = (slide.first - page.width * scale) / 2f
    private val down = (slide.second - page.height * scale) / 2f
    private var id = 1

    fun all(): String = buildString {
        page.pictures.forEach { append(picture(it)) }
        val open = mutableListOf<PageBlock.Paragraph>()
        fun finish() { if (open.isNotEmpty()) append(textBox(open)); open.clear() }
        for (block in page.blocks) when (block) {
            is PageBlock.Table -> { finish(); append(table(block)) }
            is PageBlock.Paragraph -> if (block.lines.first().cells.size > 1) {
                finish()
                block.lines.first().cells.forEach { words ->
                    val cell = PageLine(listOf(words))
                    append(textBox(listOf(PageBlock.Paragraph(listOf(cell), TextAlign.LEFT, cell.place.left..cell.place.right))))
                }
            } else {
                if (open.isNotEmpty() && !belongTogether(open.last(), block)) finish()
                open.add(block)
            }
        }
        finish()
        page.turned.forEach { append(turned(it)) }
    }

    /** Paragraphs that follow each other closely share a text box. */
    private fun belongTogether(above: PageBlock.Paragraph, below: PageBlock.Paragraph): Boolean {
        val gap = below.place.top - above.place.bottom
        return above.column == below.column && gap >= -2f && gap < minOf(above.size, below.size) * 1.6f
    }

    private fun place(left: Float, top: Float, width: Float, height: Float, name: String = "a:xfrm", turn: Int = 0) =
        """<$name${if (turn == 0) "" else """ rot="${turn * 60_000}""""}><a:off x="${(across + left * scale).emu()}" y="${(down + top * scale).emu()}"/><a:ext cx="${(width * scale).emu().coerceAtLeast(1)}" cy="${(height * scale).emu().coerceAtLeast(1)}"/></$name>"""

    private fun shape(name: String, frame: String, text: String) =
        """<p:sp><p:nvSpPr><p:cNvPr id="${++id}" name="$name $id"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr>$frame<a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr><p:txBody><a:bodyPr wrap="square" lIns="0" tIns="0" rIns="0" bIns="0"><a:noAutofit/></a:bodyPr><a:lstStyle/>$text</p:txBody></p:sp>"""

    private fun textBox(paragraphs: List<PageBlock.Paragraph>): String {
        val first = paragraphs.first()
        val left = paragraphs.minOf { it.place.left }
        val right = paragraphs.maxOf { it.place.right }
        val top = first.lines.first().start
        val bottom = paragraphs.last().lines.last().let { it.start + it.size * LINE }
        // Fonts differ a little in width. Without room for the longest line, its last word drops to the next line.
        val extra = paragraphs.maxOf { paragraph -> paragraph.lines.maxOf { it.place.left - left + it.room } }.minus(right - left).coerceAtLeast(0f) + 2f
        val before = when {
            paragraphs.all { it.align == TextAlign.CENTER } -> extra / 2f
            paragraphs.all { it.align == TextAlign.RIGHT } -> extra
            else -> 0f
        }
        var end = top
        val text = paragraphs.joinToString("") { paragraph ->
            val gap = (paragraph.lines.first().start - end).coerceAtLeast(0f)
            end = paragraph.lines.last().let { it.start + it.size * LINE }
            paragraph(paragraph, gap, left)
        }
        return shape("Text", place(left - before, top, right - left + extra, bottom - top), text)
    }

    private fun paragraph(paragraph: PageBlock.Paragraph, gap: Float, start: Float): String {
        val first = paragraph.lines.first()
        val left = (if (paragraph.lines.size > 1) paragraph.lines.drop(1).minOf { it.place.left } else first.place.left) - start
        val opening = first.place.left - start - left
        val room = if (paragraph.align == TextAlign.LEFT) """ marL="${(left * scale).emu().coerceIn(0, 51206400)}" indent="${(opening * scale).emu().coerceIn(-51206400, 51206400)}"""" else ""
        val pitch = if (paragraph.lines.size > 1) """<a:lnSpc><a:spcPts val="${(paragraph.pitch * scale * 100).roundToInt().coerceIn(0, 158400)}"/></a:lnSpc>""" else ""
        return """<a:p><a:pPr$room algn="${slideSide[paragraph.align]}">$pitch<a:spcBef><a:spcPts val="${(gap * scale * 100).roundToInt().coerceIn(0, 158400)}"/></a:spcBef><a:buNone/></a:pPr>${runs(paragraph.runs)}</a:p>"""
    }

    private fun runs(runs: List<TextRun>) = runs.joinToString("") { run ->
        val look = run.look
        val style = (if (look.bold) """ b="1"""" else "") + (if (look.italic) """ i="1"""" else "")
        """<a:r><a:rPr sz="${(look.size * scale * 100).roundToInt().coerceIn(100, 400000)}"$style><a:solidFill><a:srgbClr val="${look.hex}"/></a:solidFill><a:latin typeface="${look.font.family}"/><a:cs typeface="${look.font.family}"/></a:rPr><a:t>${run.text.xml()}</a:t></a:r>"""
    }

    private fun table(table: PageBlock.Table): String {
        val grid = TableGrid(table)
        val top = table.lines.first().start
        val starts = table.lines.map { it.start } + (table.lines.last().let { it.start + it.size * LINE })
        val line = if (page.isRuled(table)) """<a:solidFill><a:srgbClr val="A6A6A6"/></a:solidFill>""" else "<a:noFill/>"
        val lines = listOf("lnL", "lnR", "lnT", "lnB").joinToString("") { """<a:$it w="6350">$line</a:$it>""" }
        val rows = table.rows.mapIndexed { index, row ->
            row.mapIndexed { column, cell ->
                """<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="${slideSide[grid.aligned[column]]}"/>${if (cell == null) """<a:endParaRPr sz="100"/>""" else runs(cellRuns(cell))}</a:p></a:txBody><a:tcPr marL="${(grid.left[column] * scale).emu()}" marR="${(grid.right[column] * scale).emu()}" marT="0" marB="0">$lines<a:noFill/></a:tcPr></a:tc>"""
            }.joinToString("", """<a:tr h="${((starts[index + 1] - starts[index]).coerceAtLeast(1f) * scale).emu()}">""", "</a:tr>")
        }.joinToString("")
        val columns = grid.widths.joinToString("") { """<a:gridCol w="${(it * scale).emu()}"/>""" }
        return """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="${++id}" name="Table $id"/><p:cNvGraphicFramePr><a:graphicFrameLocks noGrp="1"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr>${place(grid.edges.first(), top, grid.widths.sum(), starts.last() - top, "p:xfrm")}<a:graphic><a:graphicData uri="$DRAWING/table"><a:tbl><a:tblPr/><a:tblGrid>$columns</a:tblGrid>$rows</a:tbl></a:graphicData></a:graphic></p:graphicFrame>"""
    }

    private fun picture(picture: ExportPicture): String {
        val place = picture.place
        return """<p:pic><p:nvPicPr><p:cNvPr id="${++id}" name="Picture $id"/><p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId${names.indexOf(picture.name) + 2}"/>${pictureShare(picture.cut)}<a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr>${place(place.left, place.top, place.width, place.height)}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>"""
    }

    private fun turned(text: TurnedText): String {
        val middle = text.place.center
        val across = text.degrees % 180 != 0
        val length = (if (across) text.place.height else text.place.width) * 1.12f + 8f
        val height = maxOf(if (across) text.place.width else text.place.height, text.look.size * LINE)
        val frame = place(middle.x - length / 2f, middle.y - height / 2f, length, height, turn = text.degrees)
        return shape("Text", frame, """<a:p><a:pPr algn="ctr"/>${runs(listOf(TextRun(text.text, text.look)))}</a:p>""")
    }
}

private fun slideTheme(): String {
    val colors = listOf("dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "343054", "lt2" to "F7F6FC",
        "accent1" to "463AD9", "accent2" to "08624F", "accent3" to "943B18", "accent4" to "9B2852",
        "accent5" to "2745B9", "accent6" to "095E70", "hlink" to "2745B9", "folHlink" to "6136A2")
        .joinToString("") { (name, color) -> """<a:$name><a:srgbClr val="$color"/></a:$name>""" }
    val font = """<a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/>"""
    val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
    return """<a:theme xmlns:a="$DRAWING/main" name="PDF Printer"><a:themeElements><a:clrScheme name="PDF Printer">$colors</a:clrScheme><a:fontScheme name="Arial"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme><a:fmtScheme name="Simple"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"""<a:ln w="9525">$fill<a:prstDash val="solid"/></a:ln>""".repeat(3)}</a:lnStyleLst><a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
}

/** The rows of a page for a spreadsheet: every table with its columns, all other text line by line. */
internal fun ExportPage.sheetRows(): List<List<String>> = blocks.flatMap { block ->
    when (block) {
        is PageBlock.Paragraph -> block.lines.map { line -> line.cells.map { it.joined() } }
        is PageBlock.Table -> block.rows.map { row -> row.map { it?.joined().orEmpty() } }
    }
} + turned.map { listOf(it.text) }

internal fun ExportPage.textLines(): List<String> = blocks.flatMap { block ->
    when (block) {
        is PageBlock.Paragraph -> block.lines
        is PageBlock.Table -> block.lines
    }.map { it.text }
} + turned.map { it.text }

private fun List<PageWord>.joined() = joinToString(" ") { it.text }

private val numberCell = Regex("-?(?:0|[1-9]\\d{0,14})(?:\\.\\d{1,8})?")

/** A phone number, an amount or a dash in an empty place of a table. Without letters nothing can be called. */
private val signedNumbers = Regex("[+-]\\s*[\\d\\s().,/-]*[%€$£]?")
/** A spreadsheet would show the result, even though it was a phone number. */
private val calculation = Regex("[+-]\\s*[\\d.,]+(?:\\s*[/+-]\\s*[\\d.,]+)+")

internal fun csvRow(row: List<String>): String = row.joinToString(",", postfix = "\r\n") { value ->
    // A spreadsheet must not run text of the PDF as a formula.
    val text = value.trim()
    val formula = text.firstOrNull() in listOf('=', '+', '-', '@') && (!signedNumbers.matches(text) || calculation.matches(text))
    val safe = if (formula) "'$value" else value
    "\"${safe.replace("\"", "\"\"")}\""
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

internal fun ZipOutputStream.writeExcel(pages: List<ExportPage>) {
    val workbook = "xl/workbook.xml"
    val sheets = pages.indices.map { "worksheets/sheet${it + 1}.xml" }
    contentTypes(listOf(workbook to "$CONTENT.spreadsheetml.sheet.main+xml") + sheets.map { "xl/$it" to "$CONTENT.spreadsheetml.worksheet+xml" })
    relationships("_rels/.rels", listOf("officeDocument" to workbook))
    relationships("xl/_rels/workbook.xml.rels", sheets.map { "worksheet" to it })
    val names = sheets.indices.joinToString("") { """<sheet name="Page ${it + 1}" sheetId="${it + 1}" r:id="rId${it + 1}"/>""" }
    val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    part(workbook, """<workbook xmlns="$ns" xmlns:r="$OFFICE"><sheets>$names</sheets></workbook>""")
    pages.forEachIndexed { index, page ->
        val rows = page.sheetRows().mapIndexed { rowIndex, row ->
            val number = rowIndex + 1
            val cells = row.mapIndexed { column, value ->
                val address = excelColumn(column) + number
                if (value.isEmpty()) ""
                else if (numberCell.matches(value) && value.count(Char::isDigit) <= 15) """<c r="$address"><v>$value</v></c>"""
                else """<c r="$address" t="inlineStr"><is><t xml:space="preserve">${value.xml()}</t></is></c>"""
            }.joinToString("")
            """<row r="$number">$cells</row>"""
        }.joinToString("")
        part("xl/${sheets[index]}", """<worksheet xmlns="$ns"><sheetData>$rows</sheetData></worksheet>""")
    }
}
