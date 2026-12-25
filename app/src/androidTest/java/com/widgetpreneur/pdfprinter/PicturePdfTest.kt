package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** The size of a PDF that is made of photos. */
class PicturePdfTest : WorkspaceTest() {
    /** Soft shapes with the fine noise that every camera adds. */
    private val photo by lazy {
        val noise = Random(4)
        Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply {
            setPixels(IntArray(width * height) { at ->
                val light = 130 + 80 * sin((at % width) / 90f) * sin((at / width) / 130f) + noise.nextGaussian().toFloat() * 4
                Color.rgb(light.roundToInt().coerceIn(0, 255), (light * .9f).roundToInt().coerceIn(0, 255), (light * .7f + 20).roundToInt().coerceIn(0, 255))
            }, 0, width, 0, 0, width, height)
        }
    }

    private fun made(quality: ImagePdfQuality): File = runBlocking {
        val source = work.resolve("photo.png")
        if (!source.exists()) source.outputStream().use { photo.compress(Bitmap.CompressFormat.PNG, 100, it) }
        engine.imagesToPdf(listOf(source), work.resolve("${quality.name}.pdf"), ImagePdfOptions(quality = quality))
    }

    @Test fun highQualityLooksLikeThePhotoWithoutItsWeight() {
        val (high, balanced, small) = ImagePdfQuality.entries.map(::made)
        val exact = work.resolve("photo.png").length()
        assertTrue("${high.length()} of $exact bytes", high.length() < exact / 2)
        assertTrue("Better quality takes more: ${high.length()}, ${balanced.length()}, ${small.length()}", high.length() > balanced.length() && balanced.length() > small.length())
        val image = engine.load(high).use { pdf ->
            val resources = pdf.getPage(0).resources
            (resources.getXObject(resources.xObjectNames.single()) as PDImageXObject).also { assertTrue(COSName.DCT_DECODE in it.stream.filters) }.image
        }
        val points = (0 until photo.width step 7).flatMap { x -> (0 until photo.height step 7).map { x to it } }
        val difference = points.map { (x, y) -> abs(Color.green(photo.getPixel(x, y)) - Color.green(image.getPixel(x, y))) }.average()
        assertTrue("Off by $difference of 255", difference < 3)
    }
}
