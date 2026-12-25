package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Filling in a form the way people do: tap a box on the page, type, look at the page, save. */
@RunWith(AndroidJUnit4::class)
class FormFillingTest : WorkspaceTest() {
    @Test fun fieldsAreNamedAfterTheWordsPrintedNextToThem() {
        val fields = engine.readFill(application()).fields.associateBy { it.name }
        fun label(name: String) = fields.getValue(name).label
        assertEquals("Full name", label("f1_01[0]"))
        assertEquals("Street and number", label("f1_02[0]"))
        assertEquals("I live alone", label("c1_1[0]"))
        assertEquals("The form’s own description comes first", "Date you moved in", label("f1_03[0]"))
        assertEquals("Payment", label("r1[0]"))
        assertEquals(listOf("1" to "Cash", "2" to "Bank transfer"), fields.getValue("r1[0]").options)
        assertEquals("Without words nearby the place has to do", "Page 2, box 1", label("f2_01[0]"))
    }

    @Test fun noFieldOfARealFormShowsItsInternalName() {
        val labels = engine.readFill(asset("irs_fw9.pdf")).fields.map { it.label }
        labels.forEach { android.util.Log.i("FormFillingTest", it) }
        assertEquals(23, labels.size)
        assertEquals("No two fields look the same", labels.size, labels.toSet().size)
        assertTrue(labels.toString(), labels.none { "[" in it || "_" in it })
        for (words in listOf("Name of entity/individual", "Business name", "C corporation", "Partnership", "Address", "City, state", "Social security number", "Employer identification number", "3b If on line 3a you checked")) {
            assertTrue("$words in $labels", labels.any { words in it })
        }
    }

    @Test fun tappingABoxOnThePageOpensThatFieldAndTheEntryShowsBeforeSaving() {
        val source = asset("irs_fw9.pdf")
        val name = places(source).getValue("topmostSubform[0].Page1[0].f1_01[0]")
        home {
            val document = stored(source, 6)
            val session = open<Route.Fill> { fill(document) }.session
            described("Form page 1").assertIsDisplayed()
            val before = pagePicture().ink(name)
            tapPage(name)
            compose.waitUntil(30_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextInput("Riley Parker")
            visible("Apply").performClick()
            assertEquals("Riley Parker", session.values.entries.single { it.value.isNotEmpty() && it.value != "no" }.value)
            compose.waitUntil(60_000) { pagePicture().ink(name) > before + .002f }
            visible("Save filled copy").performClick()
            assertTrue("Riley Parker" in read(arrived<Route.Detail>().document.file))
        }
    }

    @Test fun tappingACheckBoxOrAnOptionOnThePageSetsIt() {
        val source = application()
        val places = places(source)
        home {
            val document = stored(source, 2)
            val session = open<Route.Fill> { fill(document) }.session
            described("Form page 1").assertIsDisplayed()
            tapPage(places.getValue("c1_1[0]"))
            assertEquals("yes", session.values["c1_1[0]"])
            tapPage(places.getValue("r1[0] 2"))
            assertEquals("2", session.values["r1[0]"])
            tapPage(places.getValue("c1_1[0]"))
            assertEquals("A second tap takes it back", "no", session.values["c1_1[0]"])
            onUi { session.values = session.values + ("c1_1[0]" to "yes") }
            compose.waitUntil(60_000) { pagePicture().ink(places.getValue("c1_1[0]")) > .05f }
        }
    }

    @Test fun theWordsNextToACheckBoxCanBeTapped() {
        home {
            val document = stored(application(), 2)
            open<Route.Fill> { fill(document) }
            visible("Form fields").performClick()
            val row = compose.onNode(isToggleable() and hasText("I live alone"))
            row.assertIsOff().assertHeightIsAtLeast(48.dp).assertTouchHeightIsEqualTo(48.dp)
            compose.onNodeWithText("I live alone", useUnmergedTree = true).performClick()
            row.assertIsOn()
            visible("Cancel").performClick()
            visible("Sign").performClick()
            compose.onNodeWithText("Save for reuse on this device", useUnmergedTree = true).performClick()
            compose.onNode(isToggleable() and hasText("Save for reuse on this device")).assertIsOn()
        }
    }

    @Test fun aTypingMistakeCanBeCorrectedInTheSavedCopy() {
        home {
            val document = stored(application(), 2)
            val session = open<Route.Fill> { fill(document) }.session
            onUi { session.values += mapOf("f1_01[0]" to "Rily Parker", "r1[0]" to "1") }
            visible("Save filled copy").performClick()
            val copy = arrived<Route.Detail>().document
            val again = open<Route.Fill> { fill(copy) }.session
            assertEquals("Rily Parker", again.values["f1_01[0]"])
            assertEquals("1", again.values["r1[0]"])
            onUi { again.values += ("f1_01[0]" to "Riley Parker") }
            visible("Save filled copy").performClick()
            val corrected = arrived<Route.Detail>().document.file
            assertTrue("Riley Parker" in read(corrected))
            assertFalse("The mistake is still in the file", holds(corrected, "Rily"))
        }
    }

    @Test fun everyKindOfAnswerCanBeReadBackAndChanged() = runBlocking {
        val source = application()
        val mistaken = mapOf("f1_01[0]" to "राम शर्मा", "f1_02[0]" to "שלום", "f1_03[0]" to "Łukasz", "c1_1[0]" to "yes", "r1[0]" to "2", "d2_01[0]" to "IN")
        val meant = mapOf("f1_01[0]" to "山田太郎", "f1_02[0]" to "Main Street 5", "f1_03[0]" to "Şahin", "c1_1[0]" to "no", "r1[0]" to "1", "d2_01[0]" to "US")
        fun answers(file: File) = engine.readFill(file).fields.associate { it.name to it.value }.filterKeys { it in meant }
        val first = engine.saveFill(source, work.resolve("First.pdf"), mistaken, emptyList())
        assertEquals(mistaken, answers(first))
        assertTrue("People see the label and not the code", "India" in read(first))
        val corrected = engine.saveFill(first, work.resolve("Corrected.pdf"), meant, emptyList())
        assertEquals(meant, answers(corrected))
        val direct = engine.saveFill(source, work.resolve("Direct.pdf"), meant, emptyList())
        for (page in 0..1) assertTrue("Page ${page + 1} shows something of the first answers",
            engine.thumbnail(corrected, page, 1600).sameAs(engine.thumbnail(direct, page, 1600)))
        engine.load(corrected).use { pdf ->
            val streams = pdf.document.objects.mapNotNull { it.`object` as? COSStream }
            assertEquals("Only the picture of the new name", 1, streams.count { it.getDictionaryObject(COSName.SUBTYPE) == COSName.IMAGE && it.containsKey(COSName.SMASK) })
        }
        assertTrue("Each correction makes the file larger: ${first.length()}, ${corrected.length()}", corrected.length() < first.length() * 1.2)
    }

    /** This form has everything a second time for Adobe’s programs, and a signature that allows Adobe Reader to fill in the unchanged file. */
    @Test fun aFilledTaxFormCanBeCorrectedInOtherProgramsToo() = runBlocking {
        val source = asset("irs_fw9.pdf")
        val before = engine.load(source).use { pdf -> assertNotNull(pdf.documentCatalog.cosObject.getItem("Perms")); assertTrue(pdf.documentCatalog.acroForm.hasXFA()); pdf.documentCatalog.acroForm.fieldTree.count() }
        val name = "topmostSubform[0].Page1[0].f1_01[0]"
        engine.load(engine.saveFill(source, work.resolve("Filled.pdf"), mapOf(name to "Rily Parker"), emptyList())).use { pdf ->
            val form = pdf.documentCatalog.acroForm
            assertEquals(before, form.fieldTree.count())
            assertEquals("Rily Parker", form.getField(name).valueAsString)
            assertFalse("The second copy still has the old answers", form.hasXFA())
            assertNull("Adobe Reader would lock the form", pdf.documentCatalog.cosObject.getItem("Perms"))
        }
    }

    @Test fun answersBelongToThePageForSearchExportPrintAndCopies() = runBlocking {
        val filled = answered("Riley Parker", "Secret 4471")
        assertEquals("Found", 1, engine.indexPdf(filled).find("Riley Parker").size)
        val text = work.resolve("Export.txt").also { engine.exportEditable(filled, it, ExportFormat.TEXT) }.readText()
        assertTrue("Exported: $text", "Riley Parker" in text && "Secret 4471" in text)
        val first = engine.extractPages(filled, setOf(0), work.resolve("Extracted.pdf"))
        assertTrue("Taken along with the page", "Riley Parker" in read(first))
        assertFalse("Left out with the other page", holds(first, "4471"))
        val merged = engine.mergePdfs(listOf(filled, answered("Sam Lee", "Second")), work.resolve("Merged.pdf"))
        assertEquals(setOf("Riley Parker", "Secret 4471", "Sam Lee", "Second"), engine.readFill(merged).fields.map { it.value }.filter { " " in it || it == "Second" }.toSet())
    }

    @Test fun anAnswerThatIsAPictureIsExportedToo() = runBlocking {
        val filled = engine.saveFill(application(), work.resolve("Filled.pdf"), mapOf("f1_01[0]" to "राम शर्मा"), emptyList())
        val word = work.resolve("Export.docx").also { engine.exportEditable(filled, it, ExportFormat.WORD) }
        java.util.zip.ZipFile(word).use { zip -> assertEquals(1, zip.entries().asSequence().count { "media/" in it.name }) }
    }

    @Test fun aScannedFormIsReadOnceWithItsAnswers() = runBlocking {
        val scan = work.resolve("Scan.pdf")
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val photo = Bitmap.createBitmap(1224, 1584, Bitmap.Config.ARGB_8888)
            Canvas(photo).apply {
                drawColor(Color.WHITE)
                drawText("HARBOUR REGISTRATION", 160f, 300f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 72f })
            }
            PDPageContentStream(pdf, page).use { it.drawImage(LosslessFactory.createFromImage(pdf, photo), 0f, 0f, 612f, 792f) }
            val form = PDAcroForm(pdf).also { pdf.documentCatalog.acroForm = it }
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 18 Tf 0 g"
            val field = PDTextField(form).apply { partialName = "Name" }.also(form.fields::add)
            field.widgets.first().apply { rectangle = PDRectangle(80f, 500f, 300f, 30f); this.page = page; page.annotations.add(this) }
            pdf.save(scan)
        }
        val filled = engine.saveFill(scan, work.resolve("Filled.pdf"), mapOf("Name" to "Approved"), emptyList())
        val index = engine.indexPdf(filled)
        assertEquals(1, index.scannedPages)
        for (word in listOf("HARBOUR", "Approved")) assertEquals(word, 1, index.find(word).size)
    }

    @Test fun aRemovedPageTakesItsAnswersAlong() = runBlocking {
        val filled = answered("Riley Parker", "Secret 4471")
        assertTrue(holds(filled, "4471"))
        val shorter = engine.saveEdit(filled, engine.readEdits(filled).pages.take(1), work.resolve("Shorter.pdf"))
        assertFalse("The answer of the removed page is still in the file", holds(shorter, "4471"))
        assertEquals("Riley Parker", engine.readFill(shorter).fields.first { it.name == "f1_01[0]" }.value)
        val redacted = engine.saveRedactedCopy(filled, work.resolve("Redacted.pdf"), mapOf(0 to listOf(PageRegion(.1f, .05f, .9f, .2f))))
        assertFalse(holds(redacted, "Riley") || holds(redacted, "4471"))
    }

    @Test fun whatPeopleTypeIsPrinted() = runBlocking {
        val filled = engine.saveFill(application(), work.resolve("Filled.pdf"), mapOf("f1_01[0]" to "Riley Parker"), emptyList())
        val printed = work.resolve("Printed.pdf")
        printed.outputStream().use { engine.writePrintPages(filled, listOf(0), it) }
        assertTrue("Riley Parker" in read(printed))
    }

    @Test fun lockedAnswersStayAsTheyAre() {
        home {
            val document = stored(application(), 2)
            val session = open<Route.Fill> { fill(document) }.session
            onUi { session.values += mapOf("f1_01[0]" to "Riley Parker") }
            fun lock() = compose.onNode(isToggleable() and hasText("Lock the answers", substring = true))
            visible("Lock the answers", substring = true)
            lock().assertIsOff().assertHeightIsAtLeast(48.dp).performClick()
            lock().assertIsOn()
            removeFromMemory()
            visible("Lock the answers", substring = true)
            lock().assertIsOn()
            visible("Save filled copy").performClick()
            val copy = arrived<Route.Detail>().document
            assertTrue("Riley Parker" in read(copy.file))
            assertEquals("Fields that can still be changed", emptyList<FillField>(), engine.readFill(copy.file).fields)
        }
    }

    /** A form that was filled in with another program. */
    private fun answered(name: String, note: String): File = work.resolve("$name.pdf").also { output ->
        engine.load(application()).use { pdf ->
            val form = pdf.documentCatalog.acroForm
            form.getField("f1_01[0]").setValue(name)
            form.getField("f2_01[0]").setValue(note)
            pdf.save(output)
        }
    }

    /** Whether [text] is anywhere in the file, also where no page shows it. */
    private fun holds(file: File, text: String): Boolean = engine.load(file).use { pdf ->
        fun found(value: COSBase?): Boolean = when (value) {
            is COSString -> text in value.string
            is COSStream -> value.createInputStream().use { text in String(it.readBytes(), Charsets.ISO_8859_1) } || value.entrySet().any { found(it.value) }
            is COSDictionary -> value.entrySet().any { found(it.value) }
            is COSArray -> value.any { found(it) }
            else -> false // Every object is looked at by itself.
        }
        pdf.document.objects.any { found(it.`object`) }
    }

    private fun pagePicture() = described("Form page 1").captureToImage().asAndroidBitmap()
    private fun tapPage(place: PageRegion) {
        described("Form page 1").performTouchInput { click(percentOffset(place.center.x, place.center.y)) }
        compose.waitForIdle()
    }

    /** Where the boxes are, read separately from the app. */
    private fun places(file: File): Map<String, PageRegion> = engine.load(file).use { pdf ->
        val page = PdfPageLayout(pdf.getPage(0))
        pdf.documentCatalog.acroForm.fieldTree.flatMap { field -> field.widgets.mapIndexed { i, widget -> Triple(field, i, widget.rectangle) } }
            .associate { (field, i, box) ->
                field.fullyQualifiedName + (if (field is PDRadioButton) " ${i + 1}" else "") to PageRegion.around(
                    listOf(page.toDisplay(PointF(box.lowerLeftX, box.lowerLeftY)), page.toDisplay(PointF(box.upperRightX, box.upperRightY))))
            }
    }

    /** A form as design programs export it: internal names, and labels that are only printed. */
    private fun application(): File = work.resolve("$tag.pdf").also { output ->
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val last = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val form = PDAcroForm(pdf).also { pdf.documentCatalog.acroForm = it }
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            PDPageContentStream(pdf, page).use { content ->
                fun print(text: String, x: Float, y: Float) {
                    content.beginText(); content.setFont(PDType1Font.HELVETICA, 11f); content.newLineAtOffset(x, y); content.showText(text); content.endText()
                }
                print("Full name:", 50f, 706f)
                print("Street and number", 50f, 672f)
                print("Moved in", 50f, 606f)
                print("I live alone", 70f, 562f)
                print("Payment", 50f, 520f)
                print("Cash", 180f, 520f)
                print("Bank transfer", 270f, 520f)
            }
            fun add(field: PDField, name: String, on: PDPage, vararg boxes: PDRectangle) {
                field.partialName = name
                form.fields.add(field)
                val widgets = if (boxes.size == 1) field.widgets else boxes.map { PDAnnotationWidget() }
                widgets.forEachIndexed { i, widget ->
                    widget.rectangle = boxes[i]
                    widget.page = on
                    if (field is PDButton) widget.appearance = marks(pdf, (i + 1).toString(), boxes[i])
                    if (field is PDButton) widget.cosObject.setItem(COSName.AS, COSName.OFF)
                    on.annotations.add(widget)
                }
                if (field is PDRadioButton) field.widgets = widgets
            }
            add(PDTextField(form), "f1_01[0]", page, PDRectangle(130f, 700f, 300f, 20f))
            add(PDTextField(form), "f1_02[0]", page, PDRectangle(50f, 646f, 380f, 20f))
            add(PDTextField(form).apply { alternateFieldName = "Date you moved in" }, "f1_03[0]", page, PDRectangle(130f, 600f, 120f, 20f))
            add(PDCheckBox(form), "c1_1[0]", page, PDRectangle(50f, 560f, 12f, 12f))
            add(PDRadioButton(form), "r1[0]", page, PDRectangle(160f, 518f, 12f, 12f), PDRectangle(250f, 518f, 12f, 12f))
            add(PDTextField(form), "f2_01[0]", last, PDRectangle(50f, 400f, 300f, 20f))
            add(PDComboBox(form).apply { setOptions(listOf("US", "IN"), listOf("United States", "India")) }, "d2_01[0]", last, PDRectangle(50f, 300f, 300f, 20f))
            pdf.save(output)
        }
    }

    private fun marks(pdf: PDDocument, on: String, box: PDRectangle) = PDAppearanceDictionary().apply {
        fun drawing(filled: Boolean) = PDAppearanceStream(pdf).apply {
            bBox = PDRectangle(box.width, box.height)
            cosObject.createOutputStream().use { if (filled) it.write("0 g 2 2 ${box.width - 4} ${box.height - 4} re f".toByteArray()) }
        }
        cosObject.setItem(COSName.N, COSDictionary().apply {
            setItem(COSName.getPDFName(on), drawing(true))
            setItem(COSName.OFF, drawing(false))
        })
    }
}
