package com.widgetpreneur.pdfprinter

import kotlin.math.abs
import kotlin.math.hypot

/** The words of a page in the order in which people read them, to mark text from one place to another. */
internal class TextFlow(page: PdfTextPage) {
    private val words = page.lines.flatten().filter { it.bounds.width > 0f && it.bounds.height > 0f }
    private val directions = words.groupBy { it.turn }.map { (turn, words) -> Direction(turn, words, page) }

    fun touches(area: PageRegion) = words.any { it.bounds.overlaps(area) }

    /** One place for every line with words between [start] and [end]. It doesn’t matter which of the two comes first in the text. */
    fun between(start: PagePoint, end: PagePoint): List<PageRegion> =
        directions.minByOrNull { it.distance(start) }?.between(start, end).orEmpty()

    /** Text that runs in the same direction, turned upright. Writing that goes from right to left is seen in a mirror, so its lines start on the left too. */
    private class Direction(private val turn: Int, words: List<PdfWord>, page: PdfTextPage) {
        private val width = if (turn % 180 == 0) page.width else page.height
        private val height = if (turn % 180 == 0) page.height else page.width
        private val mirrored = words.flatMap { it.text.toList() }.map { it.directionality }.let { all ->
            all.count { it == CharDirectionality.RIGHT_TO_LEFT || it == CharDirectionality.RIGHT_TO_LEFT_ARABIC } > all.count { it == CharDirectionality.LEFT_TO_RIGHT }
        }
        private val lines = pageColumns(words.map { word ->
            val place = upright(word.bounds)
            PageWord(word.text, place, word.look ?: WordLook(place.height))
        }).flatMap { (lines, column) -> lines.map { it to column } }

        private fun upright(region: PageRegion) =
            region.turned((360 - turn) % 360).scaled(width, height).let { if (mirrored) it.mirrored(width) else it }

        private fun upright(point: PagePoint) = upright(PageRegion(point.x, point.y, point.x, point.y)).let { PagePoint(it.left, it.top) }

        private fun shown(place: PageRegion) =
            (if (mirrored) place.mirrored(width) else place).scaled(1f / width, 1f / height).turned(turn).bounded()

        /** How far a place is from a line. The empty rest of a short line belongs to it as well, up to the end of its column. */
        private fun PagePoint.from(line: Pair<PageLine, ClosedFloatingPointRange<Float>>): Float {
            val (text, column) = line
            return hypot(maxOf(column.start - x, x - column.endInclusive, 0f), maxOf(text.place.top - y, y - text.place.bottom, 0f))
        }

        private fun nearest(point: PagePoint) = lines.indices.minWith(compareBy({ point.from(lines[it]) }, { abs(point.y - lines[it].first.middle) }))

        fun distance(point: PagePoint) = upright(point).let { place -> lines.minOf { place.from(it) } }

        fun between(start: PagePoint, end: PagePoint): List<PageRegion> {
            val from = upright(start)
            val first = nearest(from)
            // Nobody moves a finger exactly along a line. A little up or down is still the same line.
            val to = upright(end).let { if (abs(it.y - from.y) < lines[first].first.place.height * .75f) it.copy(y = from.y) else it }
            val last = nearest(to)
            val forward = first < last || first == last && from.x <= to.x
            val opening = if (forward) first to from.x else last to to.x
            val closing = if (forward) last to to.x else first to from.x
            return (opening.first..closing.first).mapNotNull { index ->
                val marked = lines[index].first.words.filter { word ->
                    (index > opening.first || word.place.right > opening.second) && (index < closing.first || word.place.left < closing.second)
                }
                if (marked.isEmpty()) null else shown(PageRegion.around(marked.flatMap { it.place.corners }))
            }
        }
    }
}
