package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.StaticLayout
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal fun renderSlides(office: OfficePackage, pages: OfficePages, notes: MutableSet<String>) {
    val part = office.mainPart("ppt/presentation.xml")
    val deck = office.xml(part)?.takeIf { it.name == "presentation" }
        ?: throw FileProblem("This PowerPoint file doesn’t contain a readable presentation.")
    val size = deck.child("sldSz")
    val originalWidth = size?.number("cx")?.div(12700f)?.takeIf { it > 0 } ?: 720f
    val originalHeight = size?.number("cy")?.div(12700f)?.takeIf { it > 0 } ?: 405f
    val scale = minOf(1f, 2000f / maxOf(originalWidth, originalHeight))
    val targets = office.relations(part).filter { it.category == "slide" }.associate { it.id to it.target }
    val ids = deck.child("sldIdLst")?.children("sldId").orEmpty()
    val slideLayoutCache = mutableMapOf<String, SlideTemplate>()

    for (id in ids) {
        val slidePart = targets[id["rel:id"]] ?: throw FileProblem("A PowerPoint slide could not be located.")
        val slide = office.xml(slidePart) ?: throw FileProblem("A PowerPoint slide could not be opened.")
        if (slide["show"] in setOf("0", "false")) continue
        val relations = office.relations(slidePart)
        val layout = relations.firstOrNull { it.category == "slideLayout" }?.target?.let { layoutPart ->
            slideLayoutCache.getOrPut(layoutPart) {
                val node = office.xml(layoutPart)
                val bindings = office.relations(layoutPart)
                val masterPart = bindings.firstOrNull { it.category == "slideMaster" }?.target
                val master = masterPart?.let(office::xml)
                val masterRelations = masterPart?.let(office::relations).orEmpty()
                val themePart = masterRelations.firstOrNull { it.category == "theme" }?.target
                val palette = themePart?.let(office::xml)?.descendants("clrScheme")?.firstOrNull()
                SlideTemplate(node, master, bindings, masterRelations, palette)
            }
        } ?: SlideTemplate(null, null, emptyList(), emptyList(), null)
        val canvas = pages.start(originalWidth * scale, originalHeight * scale)
        canvas.scale(scale, scale)
        val renderer = SlideLayout(office, canvas, originalWidth, originalHeight, layout, deck.child("defaultTextStyle"), notes)
        renderer.draw(slide, relations)
    }
    pages.finish()
}

private val bulletKinds = setOf("buNone", "buChar", "buAutoNum", "buBlip")

private data class SlideTemplate(val layout: OfficeNode?, val master: OfficeNode?, val layoutRelations: List<OfficeRelation>,
                                 val masterRelations: List<OfficeRelation>, val palette: OfficeNode?)

private class SlideLayout(private val office: OfficePackage, private val canvas: Canvas, private val width: Float,
                          private val height: Float, private val base: SlideTemplate, private val defaultText: OfficeNode?,
                          private val notes: MutableSet<String>) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect get() = RectF(0f, 0f, width, height)
    private val masterTree = base.master?.child("cSld")?.child("spTree")
    private val layoutTree = base.layout?.child("cSld")?.child("spTree")

    private val defaultPalette = mapOf(
        "dk1" to Color.BLACK, "lt1" to Color.WHITE, "dk2" to 0xFF1F497D.toInt(),
        "lt2" to 0xFFEEECE1.toInt(), "accent1" to 0xFF4F81BD.toInt(), "accent2" to 0xFFC0504D.toInt(),
        "accent3" to 0xFF9BBB59.toInt(), "accent4" to 0xFF8064A2.toInt(), "accent5" to 0xFF4BACC6.toInt(),
        "accent6" to 0xFFF79646.toInt(), "hlink" to Color.BLUE,
    )

    fun draw(slide: OfficeNode, relations: List<OfficeRelation>) {
        val slideContent = slide.child("cSld")
        val background = slideContent?.child("bg") ?: base.layout?.child("cSld")?.child("bg") ?: base.master?.child("cSld")?.child("bg")
        if (background != null) {
            val color = color(background.child("bgPr")?.child("solidFill")) ?: color(background.child("bgRef"))
            if (color != null) canvas.drawColor(color)
            else if (background.descendants("blipFill").any()) notes.add("A slide background image could not be displayed.")
        }
        if (slide["showMasterSp"] !in setOf("0", "false") && base.layout?.get("showMasterSp") !in setOf("0", "false")) {
            masterTree?.let { layer(it, base.masterRelations.associate { item -> item.id to item.target }, decorative = true) }
        }
        layoutTree?.let { layer(it, base.layoutRelations.associate { item -> item.id to item.target }, decorative = true) }
        slideContent?.child("spTree")?.let { layer(it, relations.associate { item -> item.id to item.target }) }
    }

    private fun layer(tree: OfficeNode, assets: Map<String, String>, decorative: Boolean = false) {
        for (shape in tree.children) {
            if (decorative && placeholder(shape) != null) continue
            when (shape.name) {
                "sp", "cxnSp", "pic", "graphicFrame" -> shape(shape, assets)
                "grpSp" -> group(shape, assets)
                "AlternateContent" -> {
                    val fallback = shape.child("Fallback") ?: shape.child("Choice")
                    if (fallback != null) layer(fallback, assets, decorative)
                }
                "contentPart" -> notes.add("Some embedded slide objects were skipped.")
            }
        }
    }

    private fun group(node: OfficeNode, assets: Map<String, String>) {
        val transform = node.child("grpSpPr")?.child("xfrm")
        val frame = frame(transform)
        val childWidth = transform?.child("chExt")?.let { units(it, "cx") } ?: 0f
        val childHeight = transform?.child("chExt")?.let { units(it, "cy") } ?: 0f
        if (frame == null || childWidth <= 0 || childHeight <= 0) {
            layer(node, assets)
            return
        }
        canvas.save()
        transform(transform, frame)
        canvas.translate(frame.left, frame.top)
        canvas.scale(frame.width() / childWidth, frame.height() / childHeight)
        val childOrigin = transform?.child("chOff")
        if (childOrigin != null) canvas.translate(-units(childOrigin, "x"), -units(childOrigin, "y"))
        layer(node, assets)
        canvas.restore()
    }

    private fun shape(node: OfficeNode, assets: Map<String, String>) {
        val prop = node.child("spPr")
        val ph = placeholder(node)
        val layout = ph?.let { matchPlaceholder(layoutTree, it) }
        val inherited = ph?.let { masterPlaceholder(placeholder(layout) ?: it) }
        val resolvedTransform = prop?.child("xfrm") ?: node.child("xfrm") ?: layout?.child("spPr")?.child("xfrm")
            ?: inherited?.child("spPr")?.child("xfrm")
        val frame = frame(resolvedTransform) ?: if (ph == null) return else defaultFrame(ph)
        val style = when (ph?.get("type")) {
            "title", "ctrTitle" -> "titleStyle"
            null, "dt", "ftr", "sldNum" -> "otherStyle"
            else -> "bodyStyle"
        }
        canvas.save()
        transform(resolvedTransform, frame)
        when (node.name) {
            "pic" -> picture(node, frame, assets)
            "graphicFrame" -> {
                val table = node.descendants("tbl").firstOrNull()
                if (table != null) table(table, frame)
                else notes.add("Some charts, SmartArt, or embedded objects were skipped.")
            }
            else -> {
                drawShape(node, prop, frame)
                node.child("txBody")?.let { body ->
                    text(body, frame, style, layout?.child("txBody"), inherited?.child("txBody"))
                }
            }
        }
        canvas.restore()
    }

    private fun drawShape(node: OfficeNode, prop: OfficeNode?, frame: RectF) {
        val style = node.child("style")
        val shapeName = prop?.child("prstGeom")?.get("prst").orEmpty()
        val fill = if (prop?.child("noFill") != null) null
            else color(prop?.child("solidFill")) ?: style?.child("fillRef")?.takeIf { it["idx"] != "0" }?.let(::color)
        val line = prop?.child("ln")
        val stroke = if (line?.child("noFill") != null) null else color(line?.child("solidFill"))
        val lineWidth = line?.number("w")?.div(12700f)?.coerceIn(.25f, 32f) ?: 1f
        if (shapeName == "line" || node.name == "cxnSp") {
            pen.color = stroke ?: color(style?.child("lnRef")) ?: Color.BLACK
            pen.strokeWidth = lineWidth
            pen.style = Paint.Style.STROKE
            canvas.drawLine(frame.left, frame.top, frame.right, frame.bottom, pen)
            return
        }
        fun draw(value: Int, paintStyle: Paint.Style) {
            pen.color = value
            pen.style = paintStyle
            pen.strokeWidth = lineWidth
            when (shapeName) {
                "ellipse" -> canvas.drawOval(frame, pen)
                "roundRect" -> {
                    val corner = minOf(frame.width(), frame.height()) * .16f
                    canvas.drawRoundRect(frame, corner, corner, pen)
                }
                "triangle", "rtTriangle", "diamond", "chevron", "rightArrow" -> canvas.drawPath(polygon(shapeName, frame), pen)
                else -> canvas.drawRect(frame, pen)
            }
        }
        if (prop?.child("gradFill") != null || prop?.child("custGeom") != null) {
            notes.add("Some gradients or custom slide shapes were simplified.")
        }
        fill?.let { draw(it, Paint.Style.FILL) }
        stroke?.let { draw(it, Paint.Style.STROKE) }
    }

    private fun polygon(name: String, frame: RectF): Path {
        val vertices = when (name) {
            "triangle" -> listOf(.5f to 0f, 1f to 1f, 0f to 1f)
            "rtTriangle" -> listOf(0f to 0f, 1f to 1f, 0f to 1f)
            "diamond" -> listOf(.5f to 0f, 1f to .5f, .5f to 1f, 0f to .5f)
            "rightArrow" -> listOf(0f to .24f, .58f to .24f, .58f to 0f, 1f to .5f, .58f to 1f, .58f to .76f, 0f to .76f)
            else -> listOf(0f to 0f, .72f to 0f, 1f to .5f, .72f to 1f, 0f to 1f, .28f to .5f)
        }
        return Path().apply {
            for ((index, pt) in vertices.withIndex()) {
                val x = frame.left + pt.first * frame.width()
                val y = frame.top + pt.second * frame.height()
                if (index == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
    }

    private fun picture(node: OfficeNode, frame: RectF, assets: Map<String, String>) {
        val fill = node.child("blipFill")
        val part = assets[fill?.child("blip")?.get("rel:embed")]
        val bitmap = part?.let(office::bitmap)
        if (bitmap == null) {
            notes.add("Some embedded pictures could not be displayed.")
            return
        }
        try {
            val crop = fill?.child("srcRect")
            fun edge(key: String, units: Int) = ((crop?.number(key) ?: 0f) / 100_000f * units).roundToInt()
            val source = Rect(edge("l", bitmap.width).coerceIn(0, bitmap.width - 1),
                edge("t", bitmap.height).coerceIn(0, bitmap.height - 1),
                (bitmap.width - edge("r", bitmap.width)).coerceIn(1, bitmap.width),
                (bitmap.height - edge("b", bitmap.height)).coerceIn(1, bitmap.height))
            if (!source.isEmpty) canvas.drawBitmap(bitmap, source, frame, picturePaint)
        } finally { bitmap.recycle() }
    }

    private fun table(node: OfficeNode, frame: RectF) {
        val grid = node.child("tblGrid")?.children("gridCol")?.map { (it.number("w") ?: 1f).coerceAtLeast(1f) }.orEmpty()
        val rows = node.children("tr")
        if (rows.isEmpty() || grid.isEmpty()) return
        val heights = rows.map { (it.number("h") ?: 1f).coerceAtLeast(1f) }
        val scaleX = frame.width() / grid.sum()
        val scaleY = frame.height() / heights.sum()
        var y = frame.top
        for ((rowIndex, row) in rows.withIndex()) {
            val rowHeight = heights[rowIndex] * scaleY
            var x = frame.left
            var col = 0
            for (cell in row.children("tc")) {
                // The cell that spans to the right has already taken the place of these.
                if (cell.flag("hMerge")) continue
                if (col >= grid.size) break
                val span = (cell["gridSpan"].toIntOrNull() ?: 1).coerceIn(1, grid.size - col)
                val cellWidth = grid.subList(col, col + span).sum() * scaleX
                val area = RectF(x, y, x + cellWidth, y + rowHeight)
                val fill = color(cell.child("tcPr")?.child("solidFill")) ?: if (rowIndex == 0) 0xFFE4E9F2.toInt() else Color.WHITE
                pen.style = Paint.Style.FILL
                pen.color = fill
                canvas.drawRect(area, pen)
                pen.style = Paint.Style.STROKE
                pen.strokeWidth = .4f
                pen.color = 0xFFB7C0CC.toInt()
                canvas.drawRect(area, pen)
                cell.child("txBody")?.let { text(it, area, "otherStyle", null, null) }
                x += cellWidth
                col += span
            }
            y += rowHeight
        }
    }

    private fun text(body: OfficeNode, frame: RectF, style: String, holder: OfficeNode?, master: OfficeNode?) {
        val title = style == "titleStyle"
        val bodyProps = body.child("bodyPr")
        fun inset(key: String, default: Float) = bodyProps?.number(key)?.div(12700f) ?: default
        val usable = RectF(frame.left + inset("lIns", 7.2f), frame.top + inset("tIns", 3.6f),
            frame.right - inset("rIns", 7.2f), frame.bottom - inset("bIns", 3.6f))
        if (usable.width() <= 1f || usable.height() <= 1f) return
        val masterStyles = base.master?.child("txStyles")?.child(style)
        val paragraphs = body.children("p")
        fun level(paragraph: OfficeNode) = (paragraph.child("pPr")?.get("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
        fun defaults(paragraph: OfficeNode): List<OfficeNode> {
            val levelKey = "lvl" + (level(paragraph) + 1) + "pPr"
            return listOfNotNull(defaultText?.child(levelKey).takeIf { style == "otherStyle" }, masterStyles?.child(levelKey),
                master?.child("lstStyle")?.child(levelKey), holder?.child("lstStyle")?.child(levelKey), holder?.child("p")?.child("pPr"),
                body.child("lstStyle")?.child(levelKey), paragraph.child("pPr"))
        }
        val counters = IntArray(9)
        val numbering = arrayOfNulls<String>(9)
        // PowerPoint leaves empty paragraphs unmarked and numbers consecutive paragraphs of one level.
        val markers = paragraphs.map { paragraph ->
            if (paragraph.children.none { (it.name == "r" || it.name == "fld") && it.child("t")?.text.orEmpty().isNotEmpty() }) return@map null
            val level = level(paragraph)
            val chosen = defaults(paragraph).asReversed().firstNotNullOfOrNull { property -> property.children.firstOrNull { it.name in bulletKinds } }
            val type = chosen?.takeIf { it.name == "buAutoNum" }?.get("type")
            counters[level] = if (type != null && type == numbering[level]) counters[level] + 1
                else chosen?.get("startAt")?.toIntOrNull() ?: 1
            numbering[level] = type
            numbering.fill(null, level + 1)
            when (chosen?.name) {
                "buAutoNum" -> autoNumber(counters[level], type.orEmpty())
                "buChar" -> {
                    val font = defaults(paragraph).asReversed().firstNotNullOfOrNull { it.child("buFont")?.get("typeface") }.orEmpty()
                    // Android has neither Wingdings nor Symbol, where a letter stands for the bullet.
                    if ("Wingdings" in font || font == "Symbol") "•" else chosen["char"]
                }
                "buBlip" -> "•"
                else -> null
            }?.takeIf(String::isNotEmpty)
        }
        fun layout(factor: Float): List<StaticLayout> = paragraphs.mapIndexed { index, paragraph ->
            val defaults = defaults(paragraph)
            val baseRun = defaults.mapNotNull { it.child("defRPr") } + listOfNotNull(paragraph.child("endParaRPr"))
            val alignment = defaults.asReversed().firstNotNullOfOrNull { it["algn"].takeIf(String::isNotEmpty) }.orEmpty()
            val fallback = if (title) 34f else if (style == "otherStyle") 18f else 20f
            val runs = buildList {
                markers[index]?.let { add(run("$it  ", baseRun, fallback, factor, title)) }
                for (piece in paragraph.children) {
                    if (piece.name == "r" || piece.name == "fld")
                        add(run(piece.child("t")?.text.orEmpty(), baseRun + listOfNotNull(piece.child("rPr")), fallback, factor, title))
                    else if (piece.name == "br") add(run("\n", baseRun, fallback, factor, title))
                }
            }
            officeLayout(runs, usable.width(), officeAlignment(alignment), spacing = 1.03f, fallbackSize = fallback * factor)
        }
        var factor = (bodyProps?.child("normAutofit")?.number("fontScale") ?: 100_000f) / 100_000f
        factor = factor.coerceIn(.3f, 1f)
        var layouts = layout(factor)
        val total = layouts.sumOf { it.height }
        if (total > usable.height() && total > 0 && bodyProps?.child("noAutofit") == null) {
            factor = (factor * usable.height() / total * .96f).coerceAtLeast(.27f)
            layouts = layout(factor)
        }
        val drawHeight = layouts.sumOf { it.height }
        val offset = when (bodyProps?.get("anchor")) {
            "ctr" -> ((usable.height() - drawHeight) / 2f).coerceAtLeast(0f)
            "b" -> (usable.height() - drawHeight).coerceAtLeast(0f)
            else -> 0f
        }
        canvas.save()
        canvas.clipRect(usable)
        canvas.translate(usable.left, usable.top + offset)
        for (layout in layouts) {
            layout.draw(canvas)
            canvas.translate(0f, layout.height.toFloat())
        }
        canvas.restore()
        if (drawHeight > usable.height() + 2) notes.add("Some slide text exceeds its original text box.")
    }

    private fun autoNumber(value: Int, type: String): String {
        val number = officeNumber(value, when {
            type.startsWith("alphaLc") -> "lowerLetter"
            type.startsWith("alphaUc") -> "upperLetter"
            type.startsWith("romanLc") -> "lowerRoman"
            type.startsWith("romanUc") -> "upperRoman"
            else -> "decimal"
        })
        return when {
            type.endsWith("ParenBoth") -> "($number)"
            type.endsWith("ParenR") -> "$number)"
            type.endsWith("Period") -> "$number."
            else -> number
        }
    }

    private fun run(text: String, props: List<OfficeNode>, fallback: Float, scale: Float, title: Boolean): OfficeRun {
        fun attribute(key: String) = props.asReversed().firstNotNullOfOrNull { it[key].takeIf(String::isNotEmpty) }
        val color = props.asReversed().firstNotNullOfOrNull { color(it.child("solidFill")) }
        val size = attribute("sz")?.toFloatOrNull()?.takeIf(Float::isFinite)?.div(100f) ?: fallback
        val font = props.asReversed().firstNotNullOfOrNull { it.child("latin")?.get("typeface") }.orEmpty()
        return OfficeRun(text, (size * scale).coerceIn(5f, 160f), color ?: Color.BLACK,
            bold = attribute("b")?.let { it in setOf("1", "true") } ?: title,
            italic = attribute("i") in setOf("1", "true"),
            underline = attribute("u")?.let { it != "none" } == true,
            family = officeFamily(font))
    }

    private fun transform(node: OfficeNode?, rect: RectF) {
        val angle = node?.number("rot")?.div(60_000f) ?: 0f
        if (angle != 0f) canvas.rotate(angle, rect.centerX(), rect.centerY())
        val x = if (node?.flag("flipH") == true) -1f else 1f
        val y = if (node?.flag("flipV") == true) -1f else 1f
        if (x != 1f || y != 1f) canvas.scale(x, y, rect.centerX(), rect.centerY())
    }

    private fun frame(node: OfficeNode?): RectF? {
        val origin = node?.child("off") ?: return null
        val size = node.child("ext") ?: return null
        val x = units(origin, "x")
        val y = units(origin, "y")
        val w = units(size, "cx")
        val h = units(size, "cy")
        return RectF(x, y, x + w, y + h).takeIf { w >= 0f && h >= 0f }
    }

    private fun units(node: OfficeNode, name: String) = ((node.number(name) ?: 0f) / 12700f).coerceIn(-15_000f, 15_000f)

    private fun defaultFrame(ph: OfficeNode): RectF = when (ph["type"]) {
        "title", "ctrTitle" -> RectF(width * .06f, height * .04f, width * .94f, height * .26f)
        "subTitle" -> RectF(width * .12f, height * .46f, width * .88f, height * .72f)
        else -> RectF(width * .06f, height * .24f, width * .94f, height * .92f)
    }

    private fun placeholder(node: OfficeNode?) = node?.descendants("ph")?.firstOrNull()

    private fun matchPlaceholder(tree: OfficeNode?, query: OfficeNode): OfficeNode? {
        val nodes = tree?.children.orEmpty().mapNotNull { node -> placeholder(node)?.let { it to node } }
        val idx = query["idx"].ifEmpty { "0" }
        return nodes.firstOrNull { (ph, _) -> ph["idx"].ifEmpty { "0" } == idx && query["type"] == ph["type"] }?.second
            ?: nodes.firstOrNull { (ph, _) -> ph["idx"].ifEmpty { "0" } == idx }?.second
            ?: query["type"].takeIf(String::isNotEmpty)?.let { type -> nodes.firstOrNull { it.first["type"] == type }?.second }
    }

    /** Masters are matched by type alone: their numbering is their own, so a layout's second column shares its index with the date. */
    private fun masterPlaceholder(query: OfficeNode): OfficeNode? {
        val type = when (val name = query["type"]) {
            "ctrTitle" -> "title"
            "title", "dt", "ftr", "sldNum", "hdr" -> name
            else -> "body"
        }
        return masterTree?.children.orEmpty().firstOrNull { placeholder(it)?.get("type") == type }
    }

    private fun color(node: OfficeNode?): Int? {
        val value = node?.children?.firstOrNull { it.name in setOf("srgbClr", "schemeClr", "sysClr", "prstClr") } ?: return null
        val baseColor = when (value.name) {
            "srgbClr" -> officeColor(value["val"])
            "sysClr" -> officeColor(value["lastClr"])
            "prstClr" -> runCatching { Color.parseColor(value["val"]) }.getOrNull()
            else -> {
                val code = when (val name = value["val"]) {
                    "tx1" -> "dk1"
                    "tx2" -> "dk2"
                    "bg1" -> "lt1"
                    "bg2" -> "lt2"
                    else -> name
                }
                val theme = base.palette?.child(code)?.children?.firstOrNull()
                officeColor(theme?.get("lastClr").orEmpty().ifEmpty { theme?.get("val").orEmpty() }) ?: defaultPalette[code]
            }
        } ?: return null
        var alpha = 1f
        var color = baseColor
        // Changes apply in the order they are written.
        for (change in value.children) {
            val amount = (change.number("val") ?: continue) / 100_000f
            fun mix(target: Int) = Color.rgb((Color.red(color) * amount + target * (1 - amount)).roundToInt().coerceIn(0, 255),
                (Color.green(color) * amount + target * (1 - amount)).roundToInt().coerceIn(0, 255),
                (Color.blue(color) * amount + target * (1 - amount)).roundToInt().coerceIn(0, 255))
            when (change.name) {
                "alpha" -> alpha = amount.coerceIn(0f, 1f)
                "lumMod" -> color = officeLuminance(color) { it * amount }
                "lumOff" -> color = officeLuminance(color) { it + amount }
                "tint" -> color = mix(255)
                "shade" -> color = mix(0)
            }
        }
        return ColorUtils.setAlphaComponent(color, (alpha * 255).roundToInt())
    }
}
