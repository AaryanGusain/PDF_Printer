package com.widgetpreneur.pdfprinter

import kotlin.math.abs

enum class WordFont { SANS, SERIF, MONO }

data class WordLook(val size: Float, val bold: Boolean = false, val italic: Boolean = false, val font: WordFont = WordFont.SANS, val color: Int = 0)

/** A word and its place on the page, in points from the top left corner. [room] is its width in the font of the copy. */
internal data class PageWord(val text: String, val place: PageRegion, val look: WordLook, val room: Float = place.right - place.left) {
    val middle get() = (place.top + place.bottom) / 2f
}

/** Words next to each other. Wide gaps divide a line into cells. */
internal class PageLine(val cells: List<List<PageWord>>) {
    val words = cells.flatten()
    val place = PageRegion.around(words.flatMap { it.place.corners })
    val middle = (place.top + place.bottom) / 2f
    val size = words.groupBy { it.look.size }.maxBy { (_, same) -> same.sumOf { it.text.length } }.key
    /** The sizes in which much of the line is printed. Letters of equal width, or names of keys, often have a size of their own. */
    val sizes = words.groupBy { it.look.size }.mapValues { (_, same) -> same.sumOf { it.text.length } }
        .let { found -> found.filterValues { it >= found.values.sum() * .25f }.keys }
    val room get() = place.width + words.sumOf { (it.room - it.place.width).toDouble() }.toFloat()
    val text get() = cells.joinToString("  ") { cell -> cell.joinToString(" ") { it.text } }
}

internal class TextRun(val text: String, val look: WordLook)
internal enum class TextAlign { LEFT, CENTER, RIGHT }

/** A part of a page, in the order in which people read it. */
internal sealed interface PageBlock {
    val place: PageRegion

    class Paragraph(val lines: List<PageLine>, val align: TextAlign, val column: ClosedFloatingPointRange<Float>) : PageBlock {
        override val place = PageRegion.around(lines.flatMap { it.place.corners })
        val size = lines.groupBy { it.size }.maxBy { (_, same) -> same.sumOf { line -> line.words.sumOf { it.text.length } } }.key
        /** Lines are joined the way they were written: with a space, or without the hyphen that only divides a word. */
        val runs: List<TextRun> by lazy {
            val runs = mutableListOf<TextRun>()
            fun add(text: String, look: WordLook) {
                val last = runs.lastOrNull()
                if (last != null && (last.look == look || text.isBlank())) runs[runs.lastIndex] = TextRun(last.text + text, last.look)
                else runs.add(TextRun(text, look))
            }
            lines.forEachIndexed { index, line ->
                val next = lines.getOrNull(index + 1)?.words?.first()?.text
                line.cells.forEachIndexed { cell, words ->
                    if (cell > 0) add("\t", words.first().look)
                    words.forEachIndexed { i, word ->
                        val ends = i == words.lastIndex && cell == line.cells.lastIndex
                        val divided = ends && next != null && word.text.length > 2 && word.text.last() in "-\u00AD" &&
                            word.text[word.text.length - 2].isLowerCase() && next.first().isLowerCase()
                        add(if (divided) word.text.dropLast(1) else word.text, word.look)
                        if (!divided && (!ends || next != null && !(word.text.last().isIdeographic() && next.first().isIdeographic()))) add(" ", word.look)
                    }
                }
            }
            runs
        }
        val text get() = runs.joinToString("") { it.text }.trim()
    }

    /** Every row has a cell, or nothing, for each of the [columns]. */
    class Table(val rows: List<List<List<PageWord>?>>, val columns: List<ClosedFloatingPointRange<Float>>, val lines: List<PageLine>) : PageBlock {
        override val place = PageRegion.around(lines.flatMap { it.place.corners })
    }
}

private fun Char.isIdeographic() = code in 0x3040..0x30FF || code in 0x3400..0x9FFF || code in 0xF900..0xFAFF

/** Brings the words of a page into reading order: heading, first column, second column. Tables keep their rows. */
internal fun pageBlocks(words: List<PageWord>): List<PageBlock> {
    if (words.isEmpty()) return emptyList()
    return columns(words, area(words)).flatMap { (part, area) -> blocks(lines(part), area) }
}

internal fun pageLines(words: List<PageWord>): List<PageLine> = pageColumns(words).flatMap { (lines, _) -> lines }

/** The lines of a page in reading order, together with how far the column reaches in which they stand. */
internal fun pageColumns(words: List<PageWord>): List<Pair<List<PageLine>, ClosedFloatingPointRange<Float>>> =
    if (words.isEmpty()) emptyList() else columns(words, area(words)).map { (part, area) -> lines(part) to area }

private fun area(words: List<PageWord>) = words.minOf { it.place.left }..words.maxOf { it.place.right }

private typealias Part = Pair<List<PageWord>, ClosedFloatingPointRange<Float>>

private fun columns(words: List<PageWord>, area: ClosedFloatingPointRange<Float>, depth: Int = 0): List<Part> {
    val (above, left, right, below) = (if (depth < 12) split(words) else null) ?: return listOf(words to area)
    return listOf(above to area, left to area(left.ifEmpty { words }), right to area(right.ifEmpty { words }), below to area)
        .filter { it.first.isNotEmpty() }.flatMap { (part, area) -> columns(part, area, depth + 1) }
}

/** Finds the tallest empty strip with a column of text on both sides. Returns what is above it, left, right and below. */
private fun split(words: List<PageWord>): List<List<PageWord>>? {
    if (words.size < 12) return null
    val size = words.map { it.look.size }.sorted()[words.size / 2]
    val width = size * 1.1f
    val sorted = words.sortedBy { it.middle }
    // Columns end where the whole page has a wide gap, for example above and below a picture.
    var bottom = sorted.first().place.bottom
    val gaps = sorted.indices.filter { i -> (sorted[i].place.top - bottom > size * 2.5f).also { bottom = maxOf(bottom, sorted[i].place.bottom) } }
    val strips = mutableListOf<Triple<Float, Int, Int>>()
    // Of the lines that end almost at the same place, the longest one counts. It would cross the strip beside the others.
    for (left in words.map { it.place.right + .5f }.groupBy { (it / 2f).toInt() }.map { it.value.max() }) {
        val crossing = sorted.filter { it.place.left < left + width - 1f && it.place.right > left }.map { it.middle to it.place.height / 2f }
        var from = 0
        for ((middle, half) in crossing + (Float.POSITIVE_INFINITY to 0f)) {
            // The rest of a line that crosses the strip stays with that line.
            val to = sorted.indexOfFirst { it.middle >= middle - half }.let { if (it < 0) sorted.size else it }
            if (to > from) (listOf(from) + gaps.filter { it in from + 1 until to } + to).zipWithNext { a, b -> if (b - a >= 12) strips.add(Triple(left, a, b)) }
            from = sorted.indexOfFirst { it.middle > middle + half }.let { if (it < 0) sorted.size else it }
        }
    }
    // The same gap is found many times, once for every word that ends beside it.
    return strips.sortedByDescending { (_, from, to) -> to - from }
        .distinctBy { (left, from, to) -> Triple(from, to, (from until to).count { sorted[it].place.right <= left }) }.take(60)
        .firstNotNullOfOrNull { (gap, from, to) ->
            val (left, right) = sorted.subList(from, to).partition { it.place.right <= gap }
            if (left.size < 6 || right.size < 6 || !areColumns(lines(left), lines(right))) null
            else listOf(sorted.subList(0, from), left, right, sorted.subList(to, sorted.size))
        }
}

/** Columns of text are read one after the other. The columns of a table belong together, row by row. */
private fun areColumns(left: List<PageLine>, right: List<PageLine>): Boolean {
    if (left.size < 3 || right.size < 3) return false
    if (left.isProse() && right.isProse()) return true
    val fewer = if (left.size < right.size) left else right
    val other = if (left.size < right.size) right else left
    val level = fewer.count { line -> other.any { abs(it.middle - line.middle) <= line.size * .25f } }
    return level < fewer.size * .5f
}

private fun List<PageLine>.isProse(): Boolean {
    val width = maxOf { it.place.right } - minOf { it.place.left }
    // A row of a table has more than 3 words too, but they are spread over its cells.
    return sumOf { it.words.size } >= sumOf { it.cells.size } * 3.5f && map { it.place.width }.sorted()[size / 2] >= width * .6f
}

private fun lines(words: List<PageWord>): List<PageLine> {
    val rows = mutableListOf<MutableList<PageWord>>()
    var top = 0f
    var bottom = 0f
    for (word in words.sortedBy { it.middle }) {
        val shared = minOf(bottom, word.place.bottom) - maxOf(top, word.place.top)
        if (rows.isEmpty() || shared < minOf(bottom - top, word.place.height) * .5f) {
            rows.add(mutableListOf(word))
            top = word.place.top
            bottom = word.place.bottom
        } else {
            // The tallest word decides, so that a small raised number doesn’t start a new line.
            if (word.place.height > bottom - top) { top = word.place.top; bottom = word.place.bottom }
            rows.last().add(word)
        }
    }
    return rows.map { row ->
        val cells = mutableListOf<MutableList<PageWord>>()
        for (word in row.sortedBy { it.place.left }) {
            val last = cells.lastOrNull()?.last()
            if (last == null || word.place.left - last.place.right > maxOf(11f, last.look.size)) cells.add(mutableListOf())
            cells.last().add(word)
        }
        PageLine(cells)
    }
}

private fun blocks(lines: List<PageLine>, area: ClosedFloatingPointRange<Float>): List<PageBlock> {
    val blocks = mutableListOf<PageBlock>()
    val text = mutableListOf<PageLine>()
    fun finishText() { blocks += paragraphs(text, area); text.clear() }
    var index = 0
    while (index < lines.size) {
        val table = table(lines, index)
        if (table == null) text.add(lines[index++])
        else {
            finishText()
            blocks.add(table)
            index += table.lines.size
        }
    }
    finishText()
    return blocks
}

/** The cells of a table row are printed in about the same size. */
private val PageLine.isRow get() = cells.size >= 2 && words.maxOf { it.look.size } <= words.minOf { it.look.size } * 1.6f

private fun table(lines: List<PageLine>, start: Int): PageBlock.Table? {
    if (!lines[start].isRow) return null
    var end = start
    var index = start + 1
    while (index < lines.size && lines[index].place.top - lines[index - 1].place.bottom <= lines[index].size * 2.5f) {
        if (lines[index].isRow) end = index
        else if (lines[index].cells.size >= 2 || index - end > 2) break // Lines of one cell only belong to the table when more rows follow.
        index++
    }
    val rows = lines.subList(start, end + 1)
    if (rows.count { it.cells.size >= 2 } < 2 || !lineUp(rows.filter { it.cells.size >= 2 })) return null
    val columns = rows.maxBy { it.cells.size }.cells.map { cell -> cell.first().place.left to cell.last().place.right }.toMutableList()
    val placed = rows.map { row ->
        val cells = MutableList<List<PageWord>?>(columns.size) { null }
        var after = 0
        row.cells.forEachIndexed { i, cell ->
            val left = cell.first().place.left
            val right = cell.last().place.right
            val last = columns.size - row.cells.size + i
            // Words start at the same place and numbers end at the same place.
            val column = (after..last).minBy { c ->
                val (from, to) = columns[c]
                minOf(abs(from - left), abs(to - right), abs((from + to) - (left + right)) / 2)
            }
            cells[column] = cell
            after = column + 1
        }
        cells
    }
    val extents = columns.indices.map { c -> placed.mapNotNull { it[c] }.let { cells -> cells.minOf { it.first().place.left }..cells.maxOf { it.last().place.right } } }
    return PageBlock.Table(placed, extents, rows)
}

/** In a table something after the first column starts, ends or is centered at the same place in two rows. */
private fun lineUp(rows: List<PageLine>): Boolean {
    val cells = rows.flatMapIndexed { row, line -> line.cells.drop(1).map { Triple(row, it.first().place.left, it.last().place.right) } }
    val near = rows.first().size * .5f
    return cells.any { (row, left, right) -> cells.any { (other, from, to) ->
        other != row && minOf(abs(from - left), abs(to - right), abs((from + to) - (left + right)) / 2f) <= near
    } }
}

private val listMark = Regex("""^([•‣◦▪●○■□–—*·-]|\(?(\d{1,3}|[a-zA-Z]|[ivxIVX]{1,4})[.)])$""")

/** One line with many words in another font can still belong to the lines around it. */
private fun PageLine.isAsLargeAs(other: PageLine) = abs(size - other.size) <= size * .08f ||
    sizes.any { size -> other.sizes.any { abs(size - it) <= size * .08f } }

private fun paragraphs(lines: List<PageLine>, area: ClosedFloatingPointRange<Float>): List<PageBlock.Paragraph> {
    if (lines.isEmpty()) return emptyList()
    val pitches = lines.zipWithNext { a, b -> b.middle - a.middle }.sorted()
    val pitch = pitches.getOrElse(pitches.size / 2) { 0f }
    val groups = mutableListOf(mutableListOf(lines.first()))
    for ((line, next) in lines.zipWithNext()) {
        val group = groups.last()
        val listed = listMark.matches(group.first().words.first().text)
        val indented = if (group.size > 1) abs(next.place.left - group[1].place.left) > next.size * .8f
            else next.place.left > group.first().place.left + next.size * (if (listed) 4f else .8f)
        val distance = next.middle - line.middle
        val continues = line.cells.size == 1 && next.cells.size == 1 && line.isAsLargeAs(next) && !indented &&
            distance <= minOf(maxOf(pitch * 1.25f, line.size * 1.35f), line.size * 3f) && !listMark.matches(next.words.first().text) &&
            line.words.all { it.look.bold } == next.words.all { it.look.bold } &&
            // The writer started a new line on purpose when the next word still had room on this one. A block can be narrower than the rest.
            lines.filter { abs(it.place.left - next.place.left) <= next.size * .5f }.maxOf { maxOf(it.place.right, line.place.right) } - line.place.right < next.words.first().place.width + line.size * .35f
        if (continues) group.add(next) else groups.add(mutableListOf(next))
    }
    return groups.map { group ->
        val room = area.endInclusive - area.start
        val before = group.minOf { it.place.left } - area.start
        val after = area.endInclusive - group.maxOf { it.place.right }
        val sameStart = group.size > 2 && group.drop(1).all { abs(it.place.left - group[1].place.left) <= it.size * .3f }
        val align = when {
            sameStart -> TextAlign.LEFT
            before > room * .06f && abs(before - after) <= room * .04f -> TextAlign.CENTER
            before > room * .35f && after <= room * .02f -> TextAlign.RIGHT
            else -> TextAlign.LEFT
        }
        PageBlock.Paragraph(group, align, area)
    }
}
