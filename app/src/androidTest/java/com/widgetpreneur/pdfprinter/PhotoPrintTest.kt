package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Several photos in one print job: every sheet can be seen, and each photo can be changed and moved by itself. */
@RunWith(AndroidJUnit4::class)
class PhotoPrintTest : WorkspaceTest() {
    /** The left half has the colour of the photo and the right half is black. */
    private fun photo(number: Int, width: Int = 300, height: Int = 200) = work.resolve("$tag $number.png").also { file ->
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        Canvas(picture).drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = COLORS[number - 1] })
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
    }

    private fun print(photos: List<java.io.File>) = onUi { model.push(Route.PreparePrint(PrintSetup(photos, photos.size, tag))) }

    private fun sheet(number: Int): Bitmap =
        described(if (number == 1) "First print sheet" else "Print sheet $number").captureToImage().asAndroidBitmap()

    /** The number of the photo at a place of a sheet, or null where the paper is empty or the photo is black. */
    private fun Bitmap.photoAt(x: Float, y: Float): Int? {
        val seen = getPixel((x * width).toInt(), (y * height).toInt())
        return COLORS.indexOfFirst { color ->
            abs(Color.red(color) - Color.red(seen)) < 40 && abs(Color.green(color) - Color.green(seen)) < 40 && abs(Color.blue(color) - Color.blue(seen)) < 40
        }.takeIf { it >= 0 }?.plus(1)
    }

    /** The photo in the middle of a sheet with one photo, and whether it still lies the way it was taken. */
    private fun Bitmap.single(): Pair<Int?, Boolean> {
        val left = photoAt(.44f, .5f)
        return if (photoAt(.56f, .5f) == null && left != null) left to true
            else (photoAt(.5f, .44f) ?: photoAt(.5f, .56f)) to false
    }

    private fun next() = described("Next print sheet").performClick()

    @Test fun aScreenReaderNamesTheSliders() = home {
        print(listOf(photo(1)))
        visible("Adjust photo").performClick()
        for ((name, value, said) in listOf(Triple("Straighten", 5f, "5°"), Triple("Brightness", 20f, "20"))) {
            described(name).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
            described(name).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, said))
        }
        visible("Straighten 5°").assertExists()
    }

    @Test fun everySheetCanBeSeenBeforePrinting() = home {
        // The first photo is wide, so all sheets are wide, also the last one with its tall photo.
        print((1..8).map { photo(it) } + photo(9, 200, 300))
        visible("Print options").performClick()
        compose.onAllNodesWithText("4").onLast().performScrollTo().performClick()
        visible("Apply").performClick()
        visible("9 photos · 3 sheets").assertIsDisplayed()
        assertEquals(listOf(1, 2, 3, 4), sheet(1).let { listOf(it.photoAt(.2f, .25f), it.photoAt(.7f, .25f), it.photoAt(.2f, .75f), it.photoAt(.7f, .75f)) })
        next(); next()
        val last = sheet(3)
        assertTrue("The paper lies like the first sheet: ${last.width} x ${last.height}", last.width > last.height)
        assertEquals("Only the ninth photo is on the third sheet", listOf(9, null, null),
            listOf(last.photoAt(.23f, .25f), last.photoAt(.7f, .75f), last.photoAt(.2f, .75f)))
        described("Next print sheet").assertIsNotEnabled()
        recreate()
        assertEquals("The sheet is still there after turning the phone", 9, sheet(3).photoAt(.23f, .25f))
    }

    @Test fun changingOnePhotoLeavesTheOthersAlone() = home {
        print((1..3).map { photo(it) })
        visible("Adjust photos").performClick()
        visible("Rotate 90°").performScrollTo().performClick()
        visible("Apply").performClick()
        compose.waitUntil(patience) { sheet(1).single() == 1 to false }
        next()
        assertEquals("The second photo was not turned", 2 to true, sheet(2).single())
    }

    @Test fun aPhotoIsAdjustedWhereItIsAndTheResultCanBeUsedForAll() = home {
        print((1..3).map { photo(it) })
        next()
        assertEquals(2 to true, sheet(2).single())
        visible("Adjust photos").performClick()
        visible("Photo 2 of 3").assertExists()
        visible("Rotate 90°").performScrollTo().performClick()
        recreate()
        visible("Use for all photos").performScrollTo().performClick()
        visible("Use for all photos").assertIsNotEnabled()
        described("Next photo").performScrollTo().performClick()
        visible("Photo 3 of 3").assertExists()
        // The third photo is turned once more than the others.
        visible("Rotate 90°").performScrollTo().performClick()
        visible("Apply").performClick()
        compose.waitUntil(patience) { sheet(2).single() == 2 to false }
        removeFromMemory()
        assertEquals("Kept when Android removes the app from memory", 2 to false, sheet(2).single())
        next()
        sheet(3).let { assertEquals("Upside down, the colour is on the right", listOf(null, 3), listOf(it.photoAt(.44f, .5f), it.photoAt(.56f, .5f))) }
    }

    @Test fun aFilterAndATurnCanBeUsedForAllPhotos() = home {
        fun Bitmap.colours() = (0 until 100).maxOf { at ->
            getPixel(width * (at % 10 * 9 + 5) / 100, height * (at / 10 * 9 + 5) / 100).let { maxOf(Color.red(it), Color.green(it), Color.blue(it)) - minOf(Color.red(it), Color.green(it), Color.blue(it)) }
        }
        print((1..3).map { photo(it) })
        assertTrue("The photo has a colour at first", sheet(1).colours() > 100)
        visible("Adjust photos").performClick()
        visible(PhotoTone.GRAYSCALE.label).performScrollTo().performClick()
        visible("Rotate 90°").performScrollTo().performClick()
        visible("Use for all photos").performScrollTo().performClick()
        visible("Apply").performClick()
        for (number in 1..3) {
            compose.waitUntil(patience) { sheet(number).colours() < 3 }
            val seen = sheet(number)
            fun dark(x: Float, y: Float) = Color.red(seen.getPixel((x * seen.width).toInt(), (y * seen.height).toInt())) < 12
            assertEquals("Photo $number lies on its side", listOf(true, true), listOf(dark(.44f, .5f) == dark(.56f, .5f), dark(.5f, .44f) != dark(.5f, .56f)))
            if (number < 3) next()
        }
    }

    @Test fun theOrderOfThePhotosCanBeChanged() = home {
        print((1..3).map { photo(it) })
        assertEquals(1 to true, sheet(1).single())
        visible("Change order").performClick()
        described("Move photo 3 up").performClick()
        recreate()
        described("Move photo 2 up").performClick()
        // The arrow at the top closes the list first and not the whole print job.
        described("Back").performClick()
        assertEquals("The third photo was moved to the front", 3 to true, sheet(1).single())
        removeFromMemory()
        assertEquals("Kept when Android removes the app from memory", 3 to true, sheet(1).single())
        next()
        assertEquals(1 to true, sheet(2).single())
    }

    private companion object {
        val COLORS = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN, Color.MAGENTA,
            Color.rgb(255, 128, 0), Color.rgb(128, 0, 255), Color.rgb(0, 128, 128))
    }
}
