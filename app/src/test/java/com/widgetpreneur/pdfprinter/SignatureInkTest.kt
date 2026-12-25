package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

/** Pictures of a cross drawn on paper, 600 by 400, in the ways people photograph a signature. */
class SignatureInkTest {
    private val width = 600
    private val height = 400

    private class Taken(val pixels: IntArray, val ink: List<Int>, val paper: List<Int>)

    /** [light] is how bright the paper is at a place, from 0 to 1. [ink] is how much of the light the pen leaves. */
    private fun photo(ink: Float, thick: Int, light: (x: Int, y: Int) -> Float): Taken {
        val random = Random(11)
        val drawn = mutableListOf<Int>()
        val empty = mutableListOf<Int>()
        val pixels = IntArray(width * height) { at ->
            val x = at % width
            val y = at / width
            val away = minOf(abs((x - 200) - (y - 100)), abs((x - 200) + (y - 100) - 200))
            val inside = x in 200..400 && y in 100..300
            val pen = inside && away <= thick / 2
            if (pen) drawn += at else if (!inside || away > thick / 2 + 3) empty += at
            val value = (240 * light(x, y) * (if (pen) ink else 1f) + random.nextGaussian() * 3).toInt().coerceIn(0, 255)
            (255 shl 24) or (value shl 16) or (value shl 8) or value
        }
        return Taken(pixels, drawn, empty)
    }

    private fun Taken.checkInk(name: String) {
        assertTrue("$name: ink was found", keepInk(pixels, width, height))
        fun share(places: List<Int>, test: (Int) -> Boolean) = places.count { test(pixels[it] ushr 24) } / places.size.toFloat()
        val kept = share(ink) { it > 170 }
        val haze = share(paper) { it > 40 }
        assertTrue("$name: $kept of the ink is left", kept > .97f)
        assertTrue("$name: $haze of the paper is left", haze < .005f)
    }

    @Test fun aPenOnEvenPaper() = photo(.2f, 6) { _, _ -> 1f }.checkInk("Pen")
    @Test fun aSheetThatLiesInAGradientOfShade() = photo(.25f, 6) { x, y -> 1f - .5f * (x + y) / (width + height) }.checkInk("Gradient")
    @Test fun theShadowOfAPhoneAcrossTheSheet() = photo(.2f, 6) { x, _ -> if (x < 260) 1f else (1f - (x - 260) / 80f).coerceIn(.6f, 1f) }.checkInk("Shadow")
    @Test fun aPencilIsLighterThanAPen() = photo(.65f, 5) { _, _ -> .95f }.checkInk("Pencil")
    @Test fun aThickMarker() = photo(.1f, 36) { _, _ -> .9f }.checkInk("Marker")

    @Test fun paperWithoutAnyInkIsLeftAlone() {
        val blank = photo(1f, 6) { x, _ -> 1f - .3f * x / width }
        val before = blank.pixels.copyOf()
        assertFalse(keepInk(blank.pixels, width, height))
        assertTrue("Nothing was changed", before.contentEquals(blank.pixels))
    }
}
