package com.widgetpreneur.pdfprinter

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TestPageTest : WorkspaceTest() {
    private val chosen = app.getSharedPreferences("workspace", 0)
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** The page as Android's print page gets it. */
    private fun printed(look: (File) -> Unit) {
        val started = System.currentTimeMillis()
        onUi { model.push(Route.Printer) }
        visible("Find printers with a test page").performScrollTo().performClick()
        compose.waitUntil("Android shows its print page", 30_000) { automation.rootInActiveWindow?.packageName == "com.android.printspooler" }
        try {
            look(app.cacheDir.walk().filter { it.extension == "pdf" && it.lastModified() >= started - 1_000 }.maxBy(File::lastModified))
        } finally {
            automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            compose.waitUntil("The app is back", 30_000) { automation.rootInActiveWindow?.packageName == app.packageName }
        }
    }

    @Test fun theTestPageShowsWhatAPrinterCanDo() = home {
        val before = chosen.getString("paper", null)
        for (paper in PdfPaper.entries) {
            chosen.edit().putString("paper", paper.name).commit()
            printed { file ->
                val words = read(file)
                assertTrue(words, "Your printer works" in words)
                assertTrue("The paper speaks about paper, not about the phone: $words", "print sheet" !in words)
                PDDocument.load(file).use { pdf ->
                    assertEquals(1, pdf.numberOfPages)
                    assertEquals(paper.width, pdf.getPage(0).mediaBox.width, 1f)
                    assertEquals(paper.height, pdf.getPage(0).mediaBox.height, 1f)
                }
                val sheet = engine.printSheet(file)
                for ((name, color) in listOf("cyan" to Color.CYAN, "magenta" to Color.MAGENTA, "yellow" to Color.YELLOW, "black" to Color.BLACK,
                    "gray" to Color.rgb(128, 128, 128))) assertTrue("$name is on the page", sheet.shows(color))
            }
            onUi { model.pop() }
        }
        chosen.edit().putString("paper", before).commit()
    }

    @Test fun theTestPageIsNotAPrintJobOfTheUser() = home {
        val before = model.printHistory
        printed { }
        assertEquals(before, model.printHistory)
    }

    private fun Bitmap.shows(color: Int): Boolean {
        fun near(one: Int, other: Int) = kotlin.math.abs(one - other) < 6
        return (0 until height step 4).any { y -> (0 until width step 4).count { x ->
            getPixel(x, y).let { near(Color.red(it), Color.red(color)) && near(Color.green(it), Color.green(color)) && near(Color.blue(it), Color.blue(color)) }
        } >= 10 }
    }
}
