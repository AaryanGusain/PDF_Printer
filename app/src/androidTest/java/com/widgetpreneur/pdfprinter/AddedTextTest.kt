package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Text that people add in Edit PDF and in Fill & Sign. */
@RunWith(AndroidJUnit4::class)
class AddedTextTest : WorkspaceTest() {
    /** A page in a light colour, so that a box around added text would be seen. */
    private fun paper(name: String = "$tag Paper", color: FloatArray = floatArrayOf(.8f, 1f, .8f), content: PDPageContentStream.(PDDocument) -> Unit = {}): File =
        work.resolve("$name.pdf").also { file ->
            PDDocument().use { pdf ->
                val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
                PDPageContentStream(pdf, page).use {
                    it.setNonStrokingColor(color[0], color[1], color[2])
                    it.addRect(0f, 0f, 612f, 792f)
                    it.fill()
                    it.content(pdf)
                }
                pdf.save(file)
            }
        }

    private fun withText(source: File, text: String, name: String = "$tag Edited", x: Float = .5f, y: Float = .5f): File = runBlocking {
        val page = engine.readEdits(source).pages.single()
        engine.saveEdit(source, listOf(page.copy(notes = listOf(page.noteAt(text, x, y)))), work.resolve("$name.pdf"))
    }

    /** The colours on a page, without the shades between them at the edges of letters. */
    private fun colors(file: File, place: PageRegion = PageRegion(0f, 0f, 1f, 1f)): Map<Int, Int> {
        val shown = engine.thumbnail(file, 0, 1584)
        val counts = HashMap<Int, Int>()
        for (x in (place.left * shown.width).toInt() until (place.right * shown.width).toInt())
            for (y in (place.top * shown.height).toInt() until (place.bottom * shown.height).toInt()) counts.merge(shown.getPixel(x, y), 1, Int::plus)
        return counts.also { shown.recycle() }
    }

    private fun near(color: Int, red: Int, green: Int, blue: Int, by: Int = 12) =
        Math.abs(Color.red(color) - red) <= by && Math.abs(Color.green(color) - green) <= by && Math.abs(Color.blue(color) - blue) <= by

    @Test fun addedTextIsBlackTextOnThePaperOfThePage() {
        val edited = withText(paper(), "Received in good order\nÜberwiesen am 3. März · Оплачено")
        val text = read(edited)
        for (line in listOf("Received in good order", "Überwiesen am 3. März", "Оплачено")) assertTrue("$line is missing in: $text", line in text)
        val colors = colors(edited)
        assertTrue("There is black ink", colors.filterKeys { near(it, 0, 0, 0, 40) }.values.sum() > 200)
        // Every shade lies between the ink and the paper: no box and no other colour.
        val strange = colors.keys.filterNot { Color.green(it) - Color.red(it) in -8..60 && Math.abs(Color.red(it) - Color.blue(it)) <= 8 }
        assertTrue("Other colours: " + strange.take(5).map { Integer.toHexString(it) }, strange.isEmpty())
        val printed = work.resolve("Printed.pdf")
        runBlocking { printed.outputStream().use { engine.writePrintPages(edited, listOf(0), it) } }
        assertTrue("Printed as text", "Received in good order" in read(printed))
    }

    @Test fun sizeColorAndBackgroundCanBeChosen() {
        val source = stored(paper(), 1)
        home {
            onUi { model.edit(source) }
            arrived<Route.Edit>()
            visible("Add Text").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Paid")
            for (choice in listOf("36", "Red", "Yellow")) visible(choice).performScrollTo().performClick()
            visible("Place").performClick()
            visible("Place in center").performClick()
            visible("Save a Copy").performClick()
            val saved = arrived<Route.Detail>().document
            assertTrue("Paid" in read(saved.file))
            val colors = colors(saved.file)
            val red = colors.filterKeys { near(it, 186, 26, 26, 30) }.values.sum()
            val yellow = colors.filterKeys { near(it, 255, 242, 153) }.values.sum()
            assertTrue("$red red and $yellow yellow pixels", red > 1_000 && yellow > red)
            // The size is kept for the next box, and for this one when it is opened again.
            onUi { model.edit(saved) }
            val session = arrived<Route.Edit>().session
            described("Page 1 preview").performTouchInput { click(center) }
            visible("Edit Text").assertIsDisplayed()
            for (choice in listOf("36", "Red", "Yellow")) visible(choice).performScrollTo().assertIsSelected()
            visible("12").performScrollTo().performClick()
            visible("None").performScrollTo().performClick()
            val before = session.current.let { it.placement(it.notes.single()) }
            visible("Save").performClick()
            compose.waitForIdle()
            val after = session.current.let { it.placement(it.notes.single()) }
            assertEquals("The box stays at its corner", before.left, after.left, .002f)
            assertEquals(before.top, after.top, .002f)
            assertTrue("The box fits its text", after.width() < before.width() / 2)
        }
    }

    @Test fun aSavedTextBoxCanBeChangedAndRemovedWithoutATrace() {
        val source = paper { pdf ->
            beginText(); setNonStrokingColor(0f, 0f, 0f); setFont(PDType1Font.HELVETICA, 14f); newLineAtOffset(72f, 700f); showText("Delivery note"); endText()
        }
        val first = withText(source, "Harbour office", "First")
        assertTrue("Harbour office" in read(first))
        val page = engine.readEdits(first).pages.single()
        val background = engine.editorThumbnail(first, page)
        assertEquals("The editor draws the box itself", 0f, background.ink(PageRegion(.3f, .45f, .7f, .55f)))
        val second = runBlocking { engine.saveEdit(first, listOf(page.copy(notes = listOf(page.noteAt("Warehouse", .5f, .3f, page.notes.single().id)))), work.resolve("Second.pdf")) }
        assertTrue("Warehouse" in read(second) && "Harbour office" !in read(second))
        val last = runBlocking { engine.saveEdit(second, listOf(engine.readEdits(second).pages.single().copy(notes = emptyList())), work.resolve("Last.pdf")) }
        assertEquals("Delivery note", read(last).trim())
        assertTrue("Nothing of a removed text box stays in the file", last.length() < source.length() + 700)
    }

    @Test fun typedTextDatesAndChecksInFillAndSignAreText() {
        val source = stored(paper(), 1)
        home {
            onUi { model.fill(source) }
            val session = arrived<Route.Fill>().session
            visible("Text").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Zoë Kowalczyk")
            visible("Place text").performClick()
            visible("Place in center").performClick()
            visible("Check").performClick()
            described("Form page 1").performTouchInput { click(percentOffset(.2f, .2f)) }
            compose.waitForIdle()
            assertEquals(2, session.marks.size)
            visible("Save filled copy").performClick()
            val saved = arrived<Route.Detail>().document.file
            val text = read(saved)
            assertTrue(text, "Zoë Kowalczyk" in text && "✓" in text)
            // What the screen showed and what was saved lie in the same place.
            val mark = session.marks.first().bounds(612f, 792f)
            val area = PageRegion(mark.left / 612f, mark.top / 792f, mark.right / 612f, mark.bottom / 792f)
            val shown = engine.thumbnail(saved, 0, 1584)
            assertTrue(shown.ink(area) > .03f)
            assertEquals(0f, shown.ink(PageRegion(0f, area.bottom, 1f, 1f)))
            assertEquals(0f, shown.ink(PageRegion(area.right, 0f, 1f, 1f)))
        }
    }

    @Test fun aScanWithAddedTextIsStillReadAndEveryWordIsFoundOnce() {
        val scan = paper(color = floatArrayOf(1f, 1f, 1f)) { pdf ->
            val photo = Bitmap.createBitmap(1224, 1584, Bitmap.Config.ARGB_8888)
            Canvas(photo).apply {
                drawColor(Color.WHITE)
                drawText("HARBOUR INVOICE", 160f, 300f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 72f })
            }
            drawImage(LosslessFactory.createFromImage(pdf, photo), 0f, 0f, 612f, 792f)
        }
        val edited = withText(scan, "Approved")
        val index = runBlocking { engine.indexPdf(edited) }
        assertEquals(1, index.scannedPages)
        for (word in listOf("HARBOUR", "Approved")) assertEquals(word, 1, index.find(word).size)
        val searchable = runBlocking { engine.makeSearchable(edited, work.resolve("Searchable.pdf"), index) }
        val text = read(searchable)
        for (word in listOf("HARBOUR", "Approved")) assertEquals("$word in $text", 1, Regex(word).findAll(text).count())
    }

    @Test fun whereOnlyNotesAreAllowedTheTextGoesOnTopAsText() {
        val source = work.resolve("$tag Notes only.pdf").also { file ->
            engine.load(paper()).use { pdf ->
                pdf.protect(StandardProtectionPolicy("owner-secret", "", AccessPermission().apply {
                    setCanModify(false); setCanAssembleDocument(false); setCanModifyAnnotations(true)
                }).apply { encryptionKeyLength = 256; isPreferAES = true })
                pdf.save(file)
            }
        }
        val edited = withText(source, "Received by Riley")
        engine.load(edited).use { pdf ->
            val note = pdf.getPage(0).annotations.single()
            assertEquals("FreeText", note.subtype)
            assertEquals("Received by Riley", note.contents)
        }
        assertTrue("Shown", engine.thumbnail(edited, 0, 1584).ink(PageRegion(.3f, .45f, .7f, .55f)) > .003f)
        assertEquals("Found", 1, runBlocking { engine.indexPdf(edited) }.find("by Riley").size)
        val page = engine.readEdits(edited).pages.single()
        assertEquals("Received by Riley", page.notes.single().text)
        assertEquals("Not shown twice in the editor", 0f, engine.editorThumbnail(edited, page).ink(PageRegion(.3f, .45f, .7f, .55f)))
        val printed = work.resolve("Printed.pdf")
        runBlocking { printed.outputStream().use { engine.writePrintPages(edited, listOf(0), it) } }
        assertTrue("Printed as text", "Received by Riley" in read(printed))
    }

    @Test fun changingThePrintedTextKeepsTextBoxes() {
        val source = paper { _ ->
            beginText(); setNonStrokingColor(0f, 0f, 0f); setFont(PDType1Font.HELVETICA, 14f); newLineAtOffset(72f, 700f); showText("Total 100"); endText()
        }
        val edited = withText(source, "Approved")
        val item = runBlocking { engine.contentItems(edited, 0) }.filterIsInstance<PdfContentItem.Text>().single()
        val changed = runBlocking { engine.saveContentChanges(edited, work.resolve("Changed.pdf"), mapOf(item.location to ContentChange.Text("Total 200"))) }
        assertTrue("Total 200" in read(changed))
        assertEquals(engine.readEdits(edited).pages.single().notes, engine.readEdits(changed).pages.single().notes)
        assertTrue(engine.thumbnail(changed, 0, 1584).ink(PageRegion(.4f, .47f, .6f, .53f)) > .003f)
    }

    @Test fun textBoxesFromEarlierVersionsStayAndBecomeTextWhenTheyChange() {
        val source = work.resolve("Earlier.pdf")
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val picture = Bitmap.createBitmap(440, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(233, 240, 255)) }
            Canvas(picture).drawRect(12f, 14f, 160f, 40f, Paint().apply { color = Color.rgb(29, 53, 126) })
            val appearance = PDAppearanceStream(pdf).apply { resources = PDResources(); bBox = PDRectangle(220f, 40f) }
            PDPageContentStream(pdf, appearance).use { it.drawImage(LosslessFactory.createFromImage(pdf, picture), 0f, 0f, 220f, 40f) }
            page.annotations = listOf(PDAnnotationRubberStamp().apply {
                annotationName = "PDFPrinter-5f2b"
                contents = "Seen by Kim"
                rectangle = PDRectangle(196f, 376f, 220f, 40f)
                isPrinted = true
                cosObject.setInt(COSName.getPDFName("PDFPrinterAngle"), 0)
                this.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
            })
            pdf.save(source)
        }
        fun pale(file: File) = colors(file).filterKeys { near(it, 233, 240, 255, 3) }.values.sum()
        assertTrue("Shown as before", pale(source) > 20_000)
        val page = engine.readEdits(source).pages.single()
        val note = page.notes.single()
        assertEquals("Seen by Kim", note.text)
        val moved = runBlocking { engine.saveEdit(source, listOf(page.copy(notes = listOf(note.copy(bottom = 500f)))), work.resolve("Moved.pdf")) }
        assertTrue("Text now", "Seen by Kim" in read(moved))
        assertTrue("With the look it had", pale(moved) > 20_000)
        assertEquals(listOf(note.copy(bottom = 500f)), engine.readEdits(moved).pages.single().notes)
    }
}
