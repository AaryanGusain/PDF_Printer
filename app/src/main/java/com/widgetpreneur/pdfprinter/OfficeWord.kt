package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import kotlin.math.min

internal fun renderWord(office: OfficePackage, pages: OfficePages, paper: PdfPaper, notes: MutableSet<String>) {
    val part = office.mainPart("word/document.xml")
    val body = office.xml(part)?.child("body") ?: throw FileProblem("This Word file doesn’t contain a readable document.")
    val relations = office.relations(part)
    val settings = body.child("sectPr")
    val size = settings?.child("pgSz")
    val width = size?.number("w")?.div(20f)?.coerceIn(240f, 2000f) ?: paper.width
    val height = size?.number("h")?.div(20f)?.coerceIn(240f, 2000f) ?: paper.height
    val margin = settings?.child("pgMar")
    fun marginPoints(key: String, dimension: Float) = (margin?.number(key)?.div(20f) ?: 48f).coerceIn(0f, dimension * .3f)
    val flow = OfficeFlow(pages, OfficeSheet(width, height, marginPoints("left", width), marginPoints("top", height),
        marginPoints("right", width), marginPoints("bottom", height)))
    val styles = relations.firstOrNull { it.category == "styles" }?.let { office.xml(it.target) }
    val numbering = relations.firstOrNull { it.category == "numbering" }?.let { office.xml(it.target) }
    val renderer = WordLayout(office, flow, styles, numbering, relations.associate { it.id to it.target }, notes)
    for (element in body.contents()) {
        when (element.name) {
            "p" -> renderer.paragraph(element)
            "tbl" -> renderer.table(element)
            "altChunk" -> notes.add("Embedded documents were skipped.")
        }
    }
    if (relations.any { it.category in setOf("header", "footer", "footnotes", "endnotes") }) {
        notes.add("Review headers, footers, and notes before printing.")
    }
    if (body.descendants("sectPr").any { it !== settings }) notes.add("Section layouts use the last section’s paper and margins.")
    flow.finish()
}

/** Paragraphs, tables, rows and cells, including those wrapped in content controls at any depth. */
private fun OfficeNode.contents(): List<OfficeNode> = children.flatMap { node ->
    when (node.name) {
        "sdt" -> node.child("sdtContent")?.contents().orEmpty()
        "customXml", "sdtContent" -> node.contents()
        else -> listOf(node)
    }
}

private fun OfficeNode.contents(name: String) = contents().filter { it.name == name }

/** The runs of this paragraph alone: a text box anchored in it has paragraphs, and runs, of its own. */
private fun OfficeNode.runs(): Sequence<OfficeNode> = children.asSequence().flatMap { node ->
    when (node.name) {
        "r" -> sequenceOf(node) + node.children("ruby").asSequence().flatMap { it.child("rubyBase")?.runs().orEmpty() }
        "moveFrom" -> emptySequence()
        "AlternateContent" -> node.versions().map { it.runs().toList() }.firstOrNull { it.isNotEmpty() }.orEmpty().asSequence()
        else -> node.runs()
    }
}

private fun OfficeNode.plainText(): String = when (name) {
    "t" -> text
    "tab" -> "    "
    "br", "cr" -> "\n"
    "noBreakHyphen" -> "‑"
    // Emoji are stored this way.
    "AlternateContent" -> versions().map { version -> version.children.joinToString("") { it.plainText() } }.firstOrNull { it.isNotEmpty() }.orEmpty()
    else -> ""
}

/** Word stores newer content twice, once for current and once for older versions. */
private fun OfficeNode.versions(): List<OfficeNode> = listOfNotNull(child("Choice"), child("Fallback"))

private fun OfficeNode.graphic(): OfficeNode = if (name != "AlternateContent") this
    else versions().firstOrNull { it.textBoxes().isNotEmpty() || it.pictures().isNotEmpty() } ?: this

private fun OfficeNode.textBoxes(): List<OfficeNode> =
    if (name == "txbxContent") listOf(this) else children.flatMap { it.textBoxes() }

/** A part of a drawing that places what is in it by its own coordinates. */
private class DrawingFrame(val area: RectF = RectF(0f, 0f, 1f, 1f), private val origin: OfficeNode? = null, private val extent: OfficeNode? = null) {
    fun place(transform: OfficeNode?): RectF {
        val width = extent?.number("cx") ?: 0f
        val height = extent?.number("cy") ?: 0f
        val at = transform?.child("off")
        val size = transform?.child("ext")
        if (at == null || size == null || width <= 0f || height <= 0f) return area
        val left = area.left + ((at.number("x") ?: 0f) - (origin?.number("x") ?: 0f)) / width * area.width()
        val top = area.top + ((at.number("y") ?: 0f) - (origin?.number("y") ?: 0f)) / height * area.height()
        return RectF(left, top, left + (size.number("cx") ?: 0f) / width * area.width(), top + (size.number("cy") ?: 0f) / height * area.height())
    }
}

/** The pictures of a drawing and the part of it each one covers. In groups and canvases every picture has its own place. */
private fun OfficeNode.pictures(frame: DrawingFrame = DrawingFrame(), size: OfficeNode? = null): List<Pair<String, RectF>> {
    fun inside(frame: DrawingFrame, size: OfficeNode?) = children.flatMap { it.pictures(frame, size) }
    return when (name) {
        "txbxContent" -> emptyList()
        "blip" -> listOf(this["rel:embed"] to frame.area)
        "inline", "anchor" -> inside(frame, child("extent"))
        "wpc" -> inside(DrawingFrame(frame.area, extent = size), size)
        "wgp", "grpSp" -> child("grpSpPr")?.child("xfrm").let { inside(DrawingFrame(frame.place(it), it?.child("chOff"), it?.child("chExt")), size) }
        "pic", "wsp" -> inside(DrawingFrame(frame.place(child("spPr")?.child("xfrm"))), size)
        else -> inside(frame, size)
    }
}

private data class WordListItem(val marker: String, val indent: OfficeNode?)

/** Counts numbered paragraphs the way numbering.xml describes them. */
private class WordLists(numbering: OfficeNode?, private val styleById: Map<String, OfficeNode>) {
    private val definitions = numbering?.children("abstractNum").orEmpty().associateBy { it["abstractNumId"] }
    private val lists = numbering?.children("num").orEmpty().associateBy { it["numId"] }
    private val counters = mutableMapOf<String, IntArray>()
    private val restarted = mutableSetOf<String>()

    fun next(properties: List<OfficeNode>, styleId: String): WordListItem? {
        fun setting(name: String) = properties.asReversed().firstNotNullOfOrNull { it.child("numPr")?.child(name)?.get("val") }
        val id = setting("numId") ?: return null
        if (id == "0") return null
        val list = lists[id]
        var definition = definitions[list?.child("abstractNumId")?.get("val")]
        definition?.child("numStyleLink")?.get("val")?.let { link ->
            val linked = styleById[link]?.child("pPr")?.child("numPr")?.child("numId")?.get("val")
            definition = definitions[lists[linked]?.child("abstractNumId")?.get("val")] ?: definition
        }
        val overrides = list?.children("lvlOverride").orEmpty().associateBy { it["ilvl"].toIntOrNull() }
        val levels = definition?.children("lvl").orEmpty().associateBy { it["ilvl"].toIntOrNull() } +
            overrides.mapNotNull { (level, change) -> change.child("lvl")?.let { level to it } }
        val level = (setting("ilvl")?.toIntOrNull() ?: levels.entries.firstOrNull { it.value.child("pStyle")?.get("val") == styleId }?.key ?: 0)
            .coerceIn(0, 8)
        val shape = levels[level] ?: return WordListItem("•  ", null)

        fun first(at: Int) = overrides[at]?.child("startOverride")?.get("val")?.toIntOrNull()
            ?: levels[at]?.child("start")?.get("val")?.toIntOrNull() ?: 1
        val counts = counters.getOrPut(definition?.get("abstractNumId") ?: id) { IntArray(9) { UNUSED } }
        if (overrides.values.any { it.child("startOverride") != null } && restarted.add(id)) counts.fill(UNUSED)
        for (parent in 0 until level) if (counts[parent] == UNUSED) counts[parent] = first(parent)
        counts[level] = if (counts[level] == UNUSED) first(level) else counts[level] + 1
        counts.fill(UNUSED, level + 1, counts.size)

        val format = shape.child("numFmt")?.get("val").orEmpty()
        val template = shape.child("lvlText")?.get("val").orEmpty()
        val marker = when (format) {
            "none" -> ""
            // Bullets usually point into Symbol or Wingdings, which Android does not have.
            "bullet" -> if (template.isEmpty()) "" else if (template == "o") "◦" else if (template[0] in '\uE000'..'\uF8FF') "•" else template
            else -> template.replace(Regex("%([1-9])")) { match ->
                val at = match.groupValues[1].toInt() - 1
                val style = if (shape.child("isLgl")?.isOn() == true) "decimal" else levels[at]?.child("numFmt")?.get("val").orEmpty()
                officeNumber(counts[at].coerceAtLeast(0), style)
            }
        }
        return WordListItem(if (marker.isEmpty()) "" else "$marker  ", shape.child("pPr"))
    }

    private companion object { const val UNUSED = Int.MIN_VALUE }
}

private const val MISSING_GRAPHICS = "Some Office drawings or embedded graphics could not be displayed."

private class WordLayout(private val office: OfficePackage, private val flow: OfficeFlow, styles: OfficeNode?, numbering: OfficeNode?,
                         private val targets: Map<String, String>, private val notes: MutableSet<String>) {
    private val defaultRun = styles?.child("docDefaults")?.child("rPrDefault")?.child("rPr")
    private val styleById = styles?.children("style").orEmpty().associateBy { it["styleId"] }
    private val defaultParagraph = styleById.values.firstOrNull { it["type"] == "paragraph" && it.flag("default") }
    private val lists = WordLists(numbering, styleById)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFADB5C5.toInt(); strokeWidth = .55f }
    private val fill = Paint()

    fun paragraph(node: OfficeNode) {
        val property = node.child("pPr")
        val chosenStyle = styleById[property?.child("pStyle")?.get("val")] ?: defaultParagraph
        val style = chain(chosenStyle)
        val styled = style.mapNotNull { it.child("pPr") }
        val listed = listItem(node)
        // Direct formatting wins over the list level, and the list level wins over the style it was added to.
        val properties = if (property?.child("numPr") != null) styled + listOfNotNull(listed?.indent, property)
            else listOfNotNull(listed?.indent) + styled + listOfNotNull(property)
        val runDefaults = listOfNotNull(defaultRun) + style.mapNotNull { it.child("rPr") }
        fun p(name: String) = properties.asReversed().firstNotNullOfOrNull { it.child(name) }
        if (p("pageBreakBefore")?.isOn() == true) flow.newPage()
        val indent = p("ind")
        val start = (indent?.number("left") ?: indent?.number("start") ?: 0f).div(20f).coerceIn(0f, flow.width * .45f)
        val end = (indent?.number("right") ?: indent?.number("end") ?: 0f).div(20f).coerceIn(0f, flow.width * .2f)
        val spacing = p("spacing")
        flow.space((spacing?.number("before") ?: 0f).div(20f).coerceIn(0f, 100f))
        val alignment = officeAlignment(p("jc")?.get("val").orEmpty())
        val text = mutableListOf<OfficeRun>()
        if (listed != null) text += appearance(runDefaults).copy(text = listed.marker)
        text.removeAll { it.text.isEmpty() }
        var used = false
        fun drawText() {
            if (text.isEmpty()) return
            val lineSpacing = if (spacing?.get("lineRule") == "auto") {
                spacing.number("line")?.div(240f)?.coerceIn(.8f, 3f) ?: 1.08f
            } else 1.08f
            flow.paragraph(officeLayout(text, flow.width - start - end, alignment, spacing = lineSpacing), start)
            text.clear()
            used = true
        }
        val boxes = mutableListOf<OfficeNode>()
        for (run in node.runs()) {
            val formatting = runDefaults + chain(styleById[run.child("rPr")?.child("rStyle")?.get("val")]).mapNotNull {
                it.child("rPr")
            } + listOfNotNull(run.child("rPr"))
            val appearance = appearance(formatting)
            for (item in run.children) {
                when (item.name) {
                    "br" -> {
                        if (item["type"] == "page") {
                            drawText()
                            flow.newPage()
                            used = true
                        } else text.add(appearance.copy(text = "\n"))
                    }
                    "drawing", "pict", "AlternateContent" -> {
                        val graphic = item.graphic()
                        val inside = graphic.textBoxes()
                        val pictures = graphic.pictures()
                        val characters = item.plainText()
                        boxes.addAll(inside)
                        if (pictures.isNotEmpty()) {
                            drawText()
                            image(graphic, pictures, start, flow.width - start - end)
                            used = true
                        } else if (characters.isNotEmpty()) text.add(appearance.copy(text = characters))
                        else if (inside.isEmpty()) notes.add(MISSING_GRAPHICS)
                    }
                    else -> item.plainText().let { if (it.isNotEmpty()) text.add(appearance.copy(text = it)) }
                }
            }
        }
        drawText()
        if (boxes.isNotEmpty()) {
            notes.add("Text boxes were placed after the paragraph they belong to.")
            for (box in boxes) box.contents().forEach { if (it.name == "p") paragraph(it) else if (it.name == "tbl") table(it) }
        } else if (!used) flow.space(appearance(runDefaults).size)
        flow.space((spacing?.number("after")?.div(20f) ?: 5f).coerceIn(0f, 100f))
    }

    private fun listItem(paragraph: OfficeNode): WordListItem? {
        val property = paragraph.child("pPr")
        val style = styleById[property?.child("pStyle")?.get("val")] ?: defaultParagraph
        return lists.next(chain(style).mapNotNull { it.child("pPr") } + listOfNotNull(property), style?.get("styleId").orEmpty())
    }

    fun table(node: OfficeNode) {
        val rows = node.contents("tr")
        val grid = node.child("tblGrid")?.children("gridCol")?.map { (it.number("w") ?: 1200f).coerceAtLeast(20f) }.orEmpty()
        val guessedColumns = rows.maxOfOrNull { row -> row.contents("tc").sumOf(::span) } ?: return
        val widths = if (grid.isEmpty()) List(guessedColumns.coerceIn(1, 128)) { 1f } else grid.take(128)
        val scale = flow.width / widths.sum()
        for (row in rows) {
            val entries = mutableListOf<WordTableCell>()
            var index = 0
            for (cell in row.contents("tc")) {
                if (index >= widths.size) break
                val length = span(cell).coerceAtMost(widths.size - index)
                val width = widths.subList(index, index + length).sum() * scale
                val shade = officeColor(cell.child("tcPr")?.child("shd")?.get("fill").orEmpty())
                val content = cell.contents("p").flatMap { paragraph ->
                    listOf(paragraph) + paragraph.runs().flatMap { run -> run.children }.flatMap { it.graphic().textBoxes() }.flatMap { it.contents("p") }
                }.map { paragraph ->
                    val props = listOfNotNull(defaultRun)
                    val runs = paragraph.runs().map { run ->
                        val text = run.children.joinToString("") { it.plainText() }
                        appearance(props + listOfNotNull(run.child("rPr"))).copy(text = text)
                    }.toList()
                    val marker = listItem(paragraph)?.let { appearance(props).copy(text = it.marker) }
                    officeLayout(listOfNotNull(marker) + runs, (width - 9f).coerceAtLeast(1f),
                        officeAlignment(paragraph.child("pPr")?.child("jc")?.get("val").orEmpty()))
                }
                if (cell.descendants("drawing").any() || cell.contents("tbl").isNotEmpty()) {
                    notes.add("Some embedded table content was skipped.")
                }
                entries.add(WordTableCell(width, shade, content))
                index += length
            }
            drawRow(entries)
        }
        flow.space(8f)
    }

    private fun drawRow(cells: List<WordTableCell>) {
        val contentHeight = cells.maxOfOrNull { it.content.sumOf { layout -> layout.height }.toFloat() } ?: return
        val height = (contentHeight + 9f).coerceAtLeast(20f)
        var segment = 0f
        while (segment < height) {
            val part = min(height - segment, flow.usableHeight)
            flow.block(part) { canvas, y, _ ->
                var x = flow.left
                for (cell in cells) {
                    cell.shade?.let {
                        fill.color = it
                        canvas.drawRect(x, y, x + cell.width, y + part, fill)
                    }
                    canvas.drawLine(x, y, x, y + part, border)
                    canvas.drawLine(x, y, x + cell.width, y, border)
                    canvas.drawLine(x, y + part, x + cell.width, y + part, border)
                    canvas.save()
                    canvas.clipRect(x, y, x + cell.width, y + part)
                    canvas.translate(x + 4.5f, y + 4.5f - segment)
                    cell.content.forEach { layout -> layout.draw(canvas); canvas.translate(0f, layout.height.toFloat()) }
                    canvas.restore()
                    x += cell.width
                    canvas.drawLine(x, y, x, y + part, border)
                }
            }
            segment += part
        }
    }

    private fun image(node: OfficeNode, pictures: List<Pair<String, RectF>>, indent: Float, room: Float) {
        val bitmaps = pictures.mapNotNull { (id, place) -> targets[id]?.let(office::bitmap)?.let { it to place } }
        if (bitmaps.size < pictures.size) notes.add(MISSING_GRAPHICS)
        val first = bitmaps.firstOrNull()?.first ?: return
        try {
            val extent = node.descendants("extent").firstOrNull()
            val width = extent?.number("cx")?.div(12700f) ?: first.width * .75f
            val height = extent?.number("cy")?.div(12700f) ?: first.height * .75f
            if (width <= 0f || height <= 0f) return
            val scale = minOf(1f, room / width, flow.usableHeight / height)
            flow.block(height * scale) { canvas, y, visible ->
                val x = flow.left + indent
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                for ((bitmap, place) in bitmaps) {
                    canvas.drawBitmap(bitmap, null, RectF(x + place.left * width * scale, y + place.top * visible,
                        x + place.right * width * scale, y + place.bottom * visible), paint)
                }
            }
            flow.space(4f)
        } finally { bitmaps.forEach { it.first.recycle() } }
    }

    private fun chain(style: OfficeNode?): List<OfficeNode> {
        val result = mutableListOf<OfficeNode>()
        var item = style
        while (item != null && result.size < 12 && result.none { it === item }) {
            result.add(item)
            item = styleById[item.child("basedOn")?.get("val")]
        }
        return result.asReversed()
    }

    private fun span(node: OfficeNode): Int =
        node.child("tcPr")?.child("gridSpan")?.get("val")?.toIntOrNull()?.coerceIn(1, 128) ?: 1

    private fun appearance(properties: List<OfficeNode>): OfficeRun {
        fun part(name: String) = properties.asReversed().firstNotNullOfOrNull { it.child(name) }
        val fonts = part("rFonts")
        return OfficeRun("", size = (part("sz")?.number("val")?.div(2f) ?: 11f).coerceIn(5f, 180f),
            foreground = officeColor(part("color")?.get("val").orEmpty()) ?: Color.BLACK,
            bold = part("b")?.isOn() == true, italic = part("i")?.isOn() == true, underline = part("u")?.isOn() == true,
            family = officeFamily(fonts?.get("ascii").orEmpty().ifEmpty { fonts?.get("hAnsi").orEmpty() }))
    }

    private data class WordTableCell(val width: Float, val shade: Int?, val content: List<StaticLayout>)
}
