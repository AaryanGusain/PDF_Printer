package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Debug
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import kotlin.concurrent.thread

/** A holiday album is printed in one go. The phone has to hold one sheet at a time, not all of them. */
@RunWith(AndroidJUnit4::class)
class ManyPhotosTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(context)
    private val work = DocumentLibrary(context).scratch()

    @After fun clean() { work.deleteRecursively() }

    @Test fun printingManyPhotosNeedsNoMoreMemoryThanPrintingFewer() = runBlocking {
        val photo = photo(work.resolve("photo.jpg"))
        // With a handful of photos Android has not collected anything yet, and how much that leaves differs between its versions.
        val few = peak { engine.composePrintPdf(List(FEWER) { photo }, work.resolve("few.pdf"), PrintLayout(paper = PdfPaper.LETTER), (0 until FEWER).toList()) }
        val many = peak { engine.composePrintPdf(List(COUNT) { photo }, work.resolve("many.pdf"), PrintLayout(paper = PdfPaper.LETTER), (0 until COUNT).toList()) }
        Log.i("ManyPhotosTest", "$FEWER photos: $few MB, $COUNT photos: $many MB, file ${work.resolve("many.pdf").length() / 1_000_000} MB")
        assertEquals(COUNT, engine.check(work.resolve("many.pdf"), FileKind.PDF))
        // Two decoded photos of slack for buffers that have not been collected yet.
        assertTrue("$FEWER photos need $few MB, $COUNT photos need $many MB", many < few + 2 * 15)
    }

    @Test fun croppedAndTurnedPhotosLandTheRightWayUp() = runBlocking {
        // Red, green, blue and black quarters inside a white frame that is cropped away.
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val quarters = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.BLACK)
        for (y in 100 until 300) for (x in 100 until 300) bitmap.setPixel(x, y, quarters[(x - 100) / 100 + (y - 100) / 100 * 2])
        val photo = work.resolve("Quarters.png")
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val output = work.resolve("Quarters.pdf")
        engine.composePrintPdf(listOf(photo), output, PrintLayout(PdfPaper.LETTER, PrintRotation.PORTRAIT, margin = PdfMargin.NONE),
            listOf(0), photos = listOf(PhotoPrintSettings(crop = PageRegion(.25f, .25f, .75f, .75f), angle = 90f)))
        val page = engine.thumbnail(output, 0, 792)
        val side = page.width / 4
        // A quarter turn to the right brings the lower left corner to the top left.
        val found = listOf(-side to -side, side to -side, -side to side, side to side)
            .map { (x, y) -> page.getPixel(page.width / 2 + x, page.height / 2 + y) }
        for ((expected, actual) in listOf(Color.BLUE, Color.RED, Color.BLACK, Color.GREEN).zip(found)) {
            assertTrue(found.joinToString { Integer.toHexString(it) }, listOf(Color.red(expected) - Color.red(actual),
                Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual)).all { kotlin.math.abs(it) < 25 })
        }
        assertEquals("The rest of the sheet stays white", Color.WHITE, page.getPixel(page.width / 2, 20))
    }

    /** The most memory in use while [work] runs, above what was in use before it, in megabytes. */
    private fun peak(work: suspend () -> Unit): Long {
        fun used() = Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().run { totalMemory() - freeMemory() }
        System.gc(); System.runFinalization(); System.gc()
        Thread.sleep(300)
        val before = used()
        var highest = before
        var running = true
        val watch = thread { while (running) { highest = maxOf(highest, used()); Thread.sleep(5) } }
        try { runBlocking { work() } } finally { running = false; watch.join() }
        return (highest - before) / 1_000_000
    }

    /** Twelve megapixels with grain, like a phone camera makes. */
    private fun photo(file: File): File {
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val random = Random(7)
        val row = IntArray(4000)
        for (y in 0 until 3000) {
            for (x in row.indices) {
                val grain = random.nextInt(24)
                row[x] = Color.rgb((x / 20 + grain).coerceAtMost(255), (y / 15 + grain).coerceAtMost(255), 120 + grain)
            }
            bitmap.setPixels(row, 0, 4000, 0, y, 4000, 1)
        }
        try { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } } finally { bitmap.recycle() }
        return file
    }

    private companion object { const val FEWER = 30; const val COUNT = 120 }
}
