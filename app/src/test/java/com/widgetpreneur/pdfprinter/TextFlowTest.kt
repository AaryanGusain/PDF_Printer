package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertEquals
import org.junit.Test

/** Marking text with a finger, from nothing but words and their places. */
class TextFlowTest {
    private val words = mutableListOf<PdfWord>()

    /** Prints words on a page of 600 by 800 points. Letters are 5 points wide and 10 tall. */
    private fun print(text: String, x: Float, y: Float, place: (PageRegion) -> PageRegion = { it }, turn: Int = 0) {
        var left = x
        for (word in text.split(' ')) {
            val right = left + word.length * 5
            words += PdfWord(word, place(PageRegion(left / 600, y / 800, right / 600, (y + 10) / 800)), WordLook(10f), turn)
            left = right + 3
        }
    }

    /** What is marked, line by line. */
    private fun mark(fromX: Float, fromY: Float, toX: Float, toY: Float, turn: Int = 0, page: PdfTextPage = PdfTextPage(0, listOf(words), 600f, 800f)) =
        TextFlow(page).between(PagePoint(fromX / 600, fromY / 800).turned(turn), PagePoint(toX / 600, toY / 800).turned(turn)).map { region ->
            words.filter { it.bounds.center.let { at -> at.x in region.left..region.right && at.y in region.top..region.bottom } }.joinToString(" ") { it.text }
        }

    private fun paragraph() {
        print("one two three four five six", 50f, 100f)
        print("seven eight nine ten eleven", 50f, 112f)
        print("twelve thirteen", 50f, 124f)
    }

    @Test fun textIsMarkedFromTheFirstToTheLastWord() {
        paragraph()
        assertEquals(listOf("three four five six", "seven eight nine ten eleven", "twelve"), mark(95f, 105f, 70f, 129f))
    }

    @Test fun itDoesNotMatterWhereTheFingerStarts() {
        paragraph()
        assertEquals(listOf("three four five six", "seven eight nine ten eleven", "twelve"), mark(70f, 129f, 95f, 105f))
        assertEquals(listOf("two three"), mark(100f, 105f, 75f, 105f))
    }

    @Test fun aFingerThatDriftsALittleStaysInItsLine() {
        paragraph()
        assertEquals(listOf("two three four"), mark(72f, 103f, 120f, 110f))
        assertEquals(listOf("two three four"), mark(72f, 108f, 120f, 101f))
    }

    @Test fun theEmptyRestOfAShortLineBelongsToIt() {
        paragraph()
        assertEquals(listOf("nine ten eleven", "twelve thirteen"), mark(112f, 117f, 185f, 129f))
    }

    @Test fun columnsAreReadOneAfterTheOther() {
        for (line in 0..7) {
            print("left side text line number $line", 50f, 100f + line * 12)
            print("right side text line number $line", 330f, 100f + line * 12)
        }
        assertEquals(listOf("text line number 1", "left side text line number 2", "left side"), mark(100f, 117f, 85f, 141f))
        assertEquals(listOf("text line number 6", "left side text line number 7", "right side text line number 0", "right side"), mark(100f, 177f, 370f, 117f))
    }

    @Test fun textThatRunsSidewaysIsMarkedAlongItsLines() {
        // Printed on an upright page of 800 by 600 points, then the page is turned.
        for ((index, line) in listOf("one two three four five six", "seven eight nine ten eleven", "twelve thirteen").withIndex())
            print(line, 50f, 100f + index * 12, { it.turned(90) }, 90)
        assertEquals(listOf("three four five six", "seven eight nine ten eleven", "twelve"),
            mark(95f, 105f, 70f, 129f, 90, PdfTextPage(0, listOf(words), 800f, 600f)))
    }

    @Test fun linesThatRunFromRightToLeftStartOnTheRight() {
        // The words as they lie on the paper, from left to right.
        print("ואז הלכנו הביתה", 400f, 100f)
        print("אחרי יום ארוך", 410f, 112f)
        assertEquals(listOf("ואז הלכנו", "ארוך"), mark(440f, 105f, 460f, 117f))
    }
}
