package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random

/** A signature: kept for the next time, taken off its paper, and put where it belongs. */
@RunWith(AndroidJUnit4::class)
class SignatureTest : WorkspaceTest() {
    private val storage = File(app.filesDir, "reusable-signature.png")
    private var before: ByteArray? = null

    @Before fun keepTheSavedOne() { before = storage.takeIf(File::exists)?.readBytes(); storage.delete() }
    @After fun putTheSavedOneBack() { before?.let(storage::writeBytes) ?: storage.delete() }

    private fun form(): FillSession {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        val session = FillSession(emptyList(), canPlaceMarks = true)
        onUi { model.push(Route.Fill(OpenDocument(source, FileKind.PDF, 2), session)) }
        described("Form page 1")
        return session
    }

    private fun typeSignature(name: String) {
        visible("Type").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput(name)
    }

    private fun place(session: FillSession) {
        visible("Place signature").performClick()
        visible("Tap the page to place signature.")
        described("Form page 1").performTouchInput { down(center); up() }
        compose.waitUntil(patience) { session.marks.isNotEmpty() }
    }

    @Test fun aSavedSignatureCanBeSeenAndDeleted() = home {
        val session = form()
        visible("Sign").performClick()
        typeSignature("Riley Parker")
        visible("Save for reuse on this device").performScrollTo().performClick()
        visible("Place signature").performClick()
        visible("Cancel placement").performClick()
        assertTrue(storage.exists())

        visible("Sign").performClick()
        described("Saved signature").performScrollTo().assertIsDisplayed()
        visible("Use saved signature").performScrollTo().performClick()
        compose.waitUntil(patience) { session.pending != null }
        visible("Cancel placement").performClick()

        visible("Sign").performClick()
        visible("Delete saved signature").performScrollTo().performClick()
        visible("Keep").performClick()
        assertTrue("Nothing is gone before people say so", storage.exists())
        visible("Delete saved signature").performClick()
        compose.onAllNodesWithText("Delete").onLast().performClick()
        compose.waitUntil(patience) { compose.onAllNodesWithText("Use saved signature").fetchSemanticsNodes().isEmpty() }
        visible("Cancel").performClick()
        visible("Sign").performClick()
        visible("Draw your signature")
        compose.waitForIdle()
        assertFalse(storage.exists())
        compose.onNode(androidx.compose.ui.test.hasText("Use saved signature")).assertDoesNotExist()
    }

    /** Blue ink on a sheet that lies half in the shade, with the grain of a phone camera. */
    private fun photographed(): Bitmap {
        val picture = Bitmap.createBitmap(1000, 700, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 1000f, 700f, Color.rgb(236, 231, 220), Color.rgb(150, 146, 138), Shader.TileMode.CLAMP) })
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 45, 130); strokeWidth = 9f; strokeCap = Paint.Cap.ROUND }
        canvas.drawLine(300f, 300f, 700f, 400f, pen)
        canvas.drawLine(700f, 300f, 300f, 400f, pen)
        val random = Random(3)
        for (y in 0 until 700) for (x in 0 until 1000) {
            val grain = random.nextInt(13) - 6
            val color = picture.getPixel(x, y)
            fun part(value: Int) = (value + grain).coerceIn(0, 255)
            picture.setPixel(x, y, Color.rgb(part(Color.red(color)), part(Color.green(color)), part(Color.blue(color))))
        }
        return picture
    }

    @Test fun aPhotographedSignatureLeavesItsPaperBehind() = home {
        val session = form()
        onUi { session.signature = SignatureDraft().apply { mode = SignatureMode.IMAGE; selected = photographed() }; session.dialog = FillDialog.SIGNATURE }
        described("Selected signature")
        place(session)
        val ink = session.marks.single().image
        val pixels = IntArray(ink.width * ink.height).also { ink.getPixels(it, 0, ink.width, 0, 0, ink.width, ink.height) }
        val solid = pixels.filter { Color.alpha(it) > 200 }
        assertTrue("Paper is still there: ${pixels.count { Color.alpha(it) > 0 }} of ${pixels.size}", pixels.count { Color.alpha(it) > 0 } < pixels.size / 5)
        assertTrue("The ink is there and still blue", solid.size > 2000 && solid.count { Color.blue(it) > Color.red(it) + 40 } > solid.size * .95f)
        assertTrue("Cut close to the ink: ${ink.width} x ${ink.height}", ink.width in 400..460 && ink.height in 100..160)
    }

    @Test fun aNewSignatureIsAsHighAsOnPaper() = home {
        val session = form()
        visible("Sign").performClick()
        compose.waitForIdle()
        onUi { session.signature.strokes = listOf(listOf(Offset(.1f, .1f), Offset(.4f, .9f), Offset(.9f, .2f))) }
        place(session)
        val box = session.marks.single().bounds(PDRectangle.LETTER.width, PDRectangle.LETTER.height)
        assertTrue("Half an inch is enough: ${box.height()} points", box.height() <= 36.5f)
        assertTrue("Still readable: ${box.width()} points", box.width() >= 60f)
    }

    @Test fun aPlacedSignatureCanBeMovedMadeSmallerAndDeleted() = home {
        val session = form()
        visible("Sign").performClick()
        typeSignature("Riley Parker")
        place(session)
        val placed = session.marks.single()
        described("Signature").performTouchInput { down(center); moveBy(Offset(0f, 60f)); moveBy(Offset(-40f, 240f)); up() }
        val moved = session.marks.single()
        assertTrue("Dragged down: ${placed.y} to ${moved.y}", moved.y > placed.y + .1f && moved.x < placed.x)
        assertEquals("Moving does not change the size", placed.width, moved.width, .0001f)
        visible("Smaller").performClick()
        val smaller = session.marks.single()
        assertTrue(smaller.width < moved.width * .95f)
        described("Change size").performTouchInput { down(Offset(10f, 10f)); moveBy(Offset(30f, 10f)); moveBy(Offset(150f, 50f)); up() }
        val larger = session.marks.single()
        assertTrue("Pulled larger: ${smaller.width} to ${larger.width}", larger.width > smaller.width * 1.2f)
        fun corner(mark: FillMark) = mark.bounds(612f, 792f).let { it.left to it.top }
        assertEquals("The other corner stays", corner(smaller).first, corner(larger).first, 1f)
        assertEquals(corner(smaller).second, corner(larger).second, 1f)

        // Another mark further down does not matter for the first one.
        visible("Date").performClick()
        visible("Tap the page to place date.")
        described("Form page 1").performTouchInput { down(Offset(centerX, height * .2f)); up() }
        compose.waitUntil(patience) { session.marks.size == 2 }
        recreate()
        described("Signature").performClick()
        visible("Delete").performClick()
        assertEquals(listOf("Date"), session.marks.map { it.label })
    }

    @Test fun aSignatureInAPrintJobCanBeMovedToo() = home {
        val source = makeTextPdf(work.resolve("$tag.pdf"))
        val setup = PrintSetup(listOf(source), 2, tag).apply { packet = PrintPacket(listOf(PrintPacketPage(source, 0), PrintPacketPage(source, 1))) }
        onUi { model.push(Route.PreparePrint(setup)) }
        visible("Sign").performClick()
        typeSignature("Riley Parker")
        visible("Place signature").performClick()
        described("Page to edit").performTouchInput { down(center); up() }
        described("Placed signature").performTouchInput { down(center); moveBy(Offset(0f, 60f)); moveBy(Offset(0f, 150f)); up() }
        val moved = checkNotNull(setup.packet?.pages?.first()?.signature)
        assertTrue("Dragged down to ${moved.y}", moved.y > .6f)
        visible("Smaller").performScrollTo().performClick()
        assertTrue(checkNotNull(setup.packet?.pages?.first()?.signature).width < moved.width)
        visible("Done").performScrollTo().performClick()
        described("First print sheet").assertIsDisplayed()
        visible("Choose printer").performScrollTo().assertIsDisplayed()
    }
}
