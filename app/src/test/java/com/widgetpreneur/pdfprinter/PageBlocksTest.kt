package com.widgetpreneur.pdfprinter

import org.junit.Assert.*
import org.junit.Test

/** Reading order, paragraphs and tables, from nothing but words and their places. */
class PageBlocksTest {
    private val page = mutableListOf<PageWord>()

    /** Letters are half as wide as they are tall, which is close to most fonts. */
    private fun print(text: String, x: Float, y: Float, size: Float = 10f, bold: Boolean = false) {
        var left = x
        for (word in text.split(' ')) {
            val width = word.length * size * .5f
            page += PageWord(word, PageRegion(left, y, left + width, y + size), WordLook(size, bold))
            left += width + size * .25f
        }
    }

    /** Fills lines up to a width, the way a writing program does. */
    private fun flow(text: String, x: Float, y: Float, width: Float, size: Float = 10f, pitch: Float = 12f): Float {
        var line = ""
        var top = y
        for (word in text.split(' ')) {
            val longer = if (line.isEmpty()) word else "$line $word"
            if (longer.length * size * .5f > width && line.isNotEmpty()) { print(line, x, top, size); top += pitch; line = word } else line = longer
        }
        print(line, x, top, size)
        return top + pitch
    }

    private fun text() = pageBlocks(page).map { block ->
        when (block) {
            is PageBlock.Paragraph -> block.text
            is PageBlock.Table -> block.rows.joinToString("|") { row -> row.joinToString(";") { cell -> cell?.joinToString(" ") { it.text }.orEmpty() } }
        }
    }

    private val first = "The harbour was quiet that morning and only two boats had left before the fog came in from the open sea and covered the houses along the quay"
    private val second = "Nobody in the village remembered a winter like this one because the ice had reached the old lighthouse and the road to the north was closed for weeks"

    @Test fun aParagraphIsOneParagraph() {
        val next = flow(first, 50f, 100f, 300f)
        flow(second, 50f, next + 8f, 300f)
        assertEquals(listOf(first, second), text())
    }

    @Test fun paragraphsWithoutSpaceBetweenThemAreToldApartByTheirLastLine() {
        val next = flow(first, 50f, 100f, 300f)
        flow(second, 50f, next, 300f)
        assertEquals(listOf(first, second), text())
    }

    @Test fun aLineWithManyWordsInAnotherSizeStaysInItsParagraph() {
        print("The harbour was quiet that morning and only two boats had", 50f, 100f)
        print("left, here is", 50f, 112f); print("some text in a font for programs", 113f, 111f, 11.5f)
        print("because the ice had reached the old lighthouse", 50f, 124f)
        assertEquals(listOf("The harbour was quiet that morning and only two boats had left, here is some text in a font for programs " +
            "because the ice had reached the old lighthouse"), text())
    }

    @Test fun shortLinesStayOnTheirOwn() {
        print("12 Harbour Road", 50f, 100f); print("Galway", 50f, 112f); print("Ireland", 50f, 124f)
        flow(first, 50f, 160f, 400f)
        assertEquals(listOf("12 Harbour Road", "Galway", "Ireland", first), text())
    }

    @Test fun aWordDividedAtTheEndOfALineIsPutTogether() {
        print("The harbour was quiet that mor-", 50f, 100f); print("ning and only two boats had left", 50f, 112f)
        assertEquals(listOf("The harbour was quiet that morning and only two boats had left"), text())
    }

    @Test fun columnsAreReadOneAfterTheOther() {
        print("News from the coast", 180f, 50f, 24f)
        flow(first, 50f, 100f, 230f); flow(second, 320f, 100f, 230f)
        print("Page 4 of 12 and the end of this issue of the paper", 170f, 700f, 9f)
        assertEquals(listOf("News from the coast", first, second, "Page 4 of 12 and the end of this issue of the paper"), text())
    }

    @Test fun noWordIsLostOrRepeated() {
        val random = java.util.Random(7)
        repeat(300) {
            page.clear()
            repeat(20 + random.nextInt(120)) { n -> print("w$n", random.nextFloat() * 500, random.nextFloat() * 700, 6f + random.nextInt(20)) }
            val out = pageBlocks(page).flatMap { block -> if (block is PageBlock.Paragraph) block.lines.flatMap { it.words } else (block as PageBlock.Table).rows.flatten().filterNotNull().flatten() }
            assertEquals(page.map { it.text }.sorted(), out.map { it.text }.sorted())
        }
    }

    @Test fun textBesideATallTitleIsNoTable() {
        print("W-9", 50f, 40f, 24f); print("Request for Taxpayer", 200f, 44f, 14f)
        print("Rev. March", 50f, 70f, 7f); print("Identification Number", 210f, 66f, 14f)
        print("Before you begin", 50f, 90f, 8f); print("read the instructions first", 330f, 90f, 8f)
        assertTrue(pageBlocks(page).none { it is PageBlock.Table })
    }

    @Test fun aParagraphInsetOnBothSidesIsNotCenteredAndStaysWhole() {
        val next = flow("$first $second", 50f, 100f, 400f)
        val end = flow("$second $first", 100f, next + 20f, 300f)
        flow("$first $second", 50f, end + 20f, 400f)
        assertEquals(listOf("$first $second", "$second $first", "$first $second"), text())
        assertTrue(pageBlocks(page).all { (it as PageBlock.Paragraph).align == TextAlign.LEFT })
    }

    @Test fun threeColumnsWithLinesAtDifferentHeights() {
        val third = first.split(' ').reversed().joinToString(" ")
        flow(first, 40f, 100f, 160f); flow(second, 222f, 105f, 160f); flow(third, 404f, 98f, 160f)
        assertEquals(listOf(first, second, third), text())
    }

    @Test fun aTableKeepsItsRows() {
        flow(first, 50f, 60f, 480f)
        val rows = listOf(listOf("Item", "Pieces", "Price"), listOf("Blue rope", "12", "48.00"), listOf("Lamp oil", "3", "9.75"), listOf("Net", "", "120.00"), listOf("Hooks", "250", "31.20"))
        rows.forEachIndexed { i, row -> row.forEachIndexed { c, cell -> if (cell.isNotEmpty()) print(cell, if (c == 0) 50f else 200f + 120f * c - cell.length * 5f, 200f + 14f * i) } }
        assertEquals(listOf(first, rows.joinToString("|") { it.joinToString(";") }), text())
    }

    /** Phone numbers make every row longer than three words, which is not yet a column of text. */
    @Test fun aWideTableIsNotTornIntoTwoColumns() {
        for ((rows, columns) in listOf(5 to 7, 10 to 6, 12 to 7)) {
            page.clear()
            val cells = List(rows) { r -> List(columns) { c -> if (r == 0) "Head$c" else if (c == 0) "Row$r" else if (c == 1) "+49 30 ${1000 + r}" else "${(r * 7919 + c * 104729) % 99999}" } }
            cells.forEachIndexed { r, row -> row.forEachIndexed { c, cell -> print(cell, 54f + 480f / columns * c, 85f + 24f * r) } }
            assertEquals("$rows x $columns", listOf(cells.joinToString("|") { it.joinToString(";") }), text())
        }
    }

    @Test fun threeColumnsWithLinesAtTheSameHeight() {
        val third = first.split(' ').reversed().joinToString(" ")
        flow(first, 40f, 100f, 160f); flow(second, 222f, 100f, 160f); flow(third, 404f, 100f, 160f)
        assertEquals(listOf(first, second, third), text())
    }

    @Test fun listEntriesAndHeadingsStartTheirOwnParagraphs() {
        print("What to bring", 50f, 60f, 16f)
        var y = 90f
        for (entry in listOf("• $first", "• $second", "• Boots")) y = flow(entry, 50f, y, 300f)
        assertEquals(listOf("What to bring", "• $first", "• $second", "• Boots"), text())
    }

    @Test fun aTitleInTheMiddleIsCentered() {
        print("Minutes", 218f, 40f, 20f); flow(first, 50f, 90f, 460f)
        assertEquals(TextAlign.CENTER, (pageBlocks(page).first() as PageBlock.Paragraph).align)
        assertEquals(TextAlign.LEFT, (pageBlocks(page).last() as PageBlock.Paragraph).align)
    }

    @Test fun aLookThatChangesInsideALineIsKept() {
        print("Total due", 50f, 100f, bold = true); print("before Friday", 97f, 100f)
        val runs = (pageBlocks(page).single() as PageBlock.Paragraph).runs
        assertEquals(listOf("Total due " to true, "before Friday" to false), runs.map { it.text to it.look.bold })
    }

    /** In a printed form the lines of a column end almost, but not exactly, at the same place. One long line must not cut the columns in two. */
    @Test fun aLineThatEndsAHairLaterDoesNotDivideTheColumns() {
        val words = mutableListOf<PageWord>()
        fun line(name: String, index: Int, from: Float, to: Float) = repeat(6) { word ->
            val width = (to - from) / 6
            words += PageWord("$name$index", PageRegion(from + word * width, 100f + index * 10f, from + word * width + width - if (word < 5) 2f else 0f, 108f + index * 10f), WordLook(8f))
        }
        for (index in 0 until 40) {
            line("left", index, 36f, if (index == 17) 291.4f else 290.2f)
            line("right", index, 316f, 572f)
        }
        assertEquals((0 until 40).map { "left$it" } + (0 until 40).map { "right$it" }, pageLines(words).map { it.words.first().text })
    }
}
