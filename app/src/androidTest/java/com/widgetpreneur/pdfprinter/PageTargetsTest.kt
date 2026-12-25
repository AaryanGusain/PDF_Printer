package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Marks, comments and links that another app put into a PDF. */
class PageTargetsTest : WorkspaceTest() {
    /** Another app may save what a mark means and leave its look to the reader. */
    private fun reviewed(password: String? = null): File = work.resolve("Reviewed.pdf").also { file ->
        PDDocument().use { pdf ->
            repeat(3) { pdf.addPage(PDPage(PDRectangle.A4)) }
            val page = pdf.getPage(0)
            PDPageContentStream(pdf, page).use { content ->
                content.beginText(); content.setFont(PDType1Font.HELVETICA, 20f); content.newLineAtOffset(60f, 700f)
                content.showText("An offer with a price, a website and an appendix"); content.endText()
            }
            val red = PDColor(floatArrayOf(1f, 0f, 0f), PDDeviceRGB.INSTANCE)
            fun markup(kind: String, y: Float) = PDAnnotationTextMarkup(kind).apply {
                rectangle = PDRectangle(60f, y, 200f, 20f)
                quadPoints = floatArrayOf(60f, y + 20, 260f, y + 20, 60f, y, 260f, y)
                color = red
                isPrinted = true
            }
            val note = PDAnnotationText().apply {
                rectangle = PDRectangle(500f, 690f, 20f, 20f)
                contents = "Please check this price.\rIt was lower last year."
                titlePopup = "Priya"
                isPrinted = true
            }
            val reply = PDAnnotationText().apply {
                rectangle = PDRectangle(500f, 690f, 20f, 20f)
                contents = "It is right."
                titlePopup = "Tom"
                isHidden = true
                cosObject.setItem(COSName.getPDFName("IRT"), note)
            }
            fun link(x: Float, y: Float) = PDAnnotationLink().apply { rectangle = PDRectangle(x, y, 90f, 9f) }
            page.annotations = listOf(markup("StrikeOut", 600f), markup("Underline", 560f), markup("Squiggly", 520f), note, reply,
                link(60f, 400f).apply { action = PDActionURI().apply { uri = "https://example.org/offer" } },
                link(60f, 300f).apply { action = PDActionGoTo().apply { destination = PDPageFitDestination().apply { this.page = pdf.getPage(1) } } },
                link(60f, 200f).apply { destination = PDNamedDestination("appendix") },
                link(300f, 400f).apply { action = PDActionURI().apply { uri = "file:///sdcard/secret.pdf" } })
            pdf.documentCatalog.cosObject.setItem(COSName.DESTS, COSDictionary().apply {
                setItem(COSName.getPDFName("appendix"), PDPageFitDestination().apply { this.page = pdf.getPage(2) })
            })
            if (password != null) pdf.protect(StandardProtectionPolicy("owner", password, AccessPermission()).apply { encryptionKeyLength = 128 })
            pdf.save(file)
        }
    }

    /** The places of the red marks, by their height on the page, and whether there is a note at its place. */
    private fun Bitmap.marks(): Pair<List<Int>, Boolean> {
        val points = height / PDRectangle.A4.height
        val red = (0 until height).filter { y -> getPixel((160 * points).toInt(), y).let { Color.red(it) > 180 && Color.green(it) < 120 && Color.blue(it) < 120 } }
        val places = listOf(600, 560, 520).filter { mark -> red.any { PDRectangle.A4.height - it / points in mark - 2f..mark + 22f } }
        val black = (0 until height).any { y -> y / points > 200 && getPixel((160 * points).toInt(), y).let { Color.red(it) < 90 } }
        assertFalse("Every mark has its color", black)
        val note = (500..520).any { x -> (690..710).any { y -> getPixel((x * points).toInt(), height - (y * points).toInt()).let { Color.red(it) < 200 } } }
        return places to note
    }

    @Test fun marksWithoutTheirOwnLookAreShown() {
        assertEquals(listOf(600, 560, 520) to true, engine.thumbnail(reviewed()).marks())
    }

    @Test fun marksInAProtectedFileAreShown() {
        val file = reviewed("open")
        engine.rememberPassword(file, "open")
        assertEquals(listOf(600, 560, 520) to true, engine.thumbnail(file).marks())
    }

    @Test fun marksArePrinted() {
        val print = work.resolve("print.pdf")
        runBlocking { print.outputStream().use { engine.writePrintPages(reviewed(), listOf(0, 1, 2), it) } }
        assertEquals(listOf(600, 560, 520) to true, engine.printSheet(print).marks())
    }

    @Test fun aCommentOpensWithItsReplies() {
        val document = stored(reviewed(), 3)
        home {
            open<Route.Detail> { open(runBlocking { library.files() }.first { it.id == document.id }) }
            described("Comment: Please check this price.\nIt was lower last year.").assertIsDisplayed().performClick()
            visible("Please check this price.\nIt was lower last year.")
            for (text in listOf("Priya", "Tom", "It is right.")) visible(text)
            recreate()
            visible("It is right.")
            visible("Done").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("It is right.").assertDoesNotExist()
        }
    }

    @Test fun aLinkGoesToItsPage() {
        val document = stored(reviewed(), 3)
        home {
            open<Route.Detail> { open(runBlocking { library.files() }.first { it.id == document.id }) }
            // Links are often as low as one line of text. A finger a little beside it is enough.
            described("Go to page 2").performTouchInput { click(Offset(center.x, height + 12f)) }
            visible("Page 2 of 3")
            described("Previous page").performClick()
            visible("Page 1 of 3")
            described("Go to page 3").performClick()
            visible("Page 3 of 3")
        }
    }

    @Test fun aWebsiteIsNamedBeforeItOpens() {
        val document = stored(reviewed(), 3)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val opened = mutableListOf<String?>()
        val browser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                opened += intent.dataString
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        home {
            open<Route.Detail> { open(runBlocking { library.files() }.first { it.id == document.id }) }
            instrumentation.addMonitor(browser)
            try {
                described("Link: https://example.org/offer").performClick()
                visible("Open this website?")
                visible("https://example.org/offer")
                visible("Cancel").performClick()
                compose.waitForIdle()
                assertTrue("Nothing opens without a yes", opened.isEmpty())
                described("Link: https://example.org/offer").performClick()
                visible("Open").performClick()
                compose.waitUntil(patience) { opened.isNotEmpty() }
                assertEquals(listOf("https://example.org/offer"), opened.toList())
            } finally { instrumentation.removeMonitor(browser) }
        }
        assertEquals("A file on the phone is not opened by a PDF", 4, engine.targets(document.file).getValue(0).size)
    }
}
