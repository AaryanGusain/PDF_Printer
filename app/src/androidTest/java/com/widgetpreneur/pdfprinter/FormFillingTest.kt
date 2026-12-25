package com.widgetpreneur.pdfprinter

import android.graphics.PointF
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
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
