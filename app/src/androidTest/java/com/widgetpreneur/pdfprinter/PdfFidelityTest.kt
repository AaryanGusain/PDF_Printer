package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random

@RunWith(AndroidJUnit4::class)
class PdfFidelityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine = PdfEngine(context)
    private val work = DocumentLibrary(context).scratch()

    @After fun clean() { work.deleteRecursively() }

    @Test fun replacementTextOutsideTheEmbeddedSubsetKeepsItsLetters() = runBlocking {
        val source = work.resolve("Subset.pdf")
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val font = PDFBoxResourceLoader.getStream("com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf")
                .use { PDType0Font.load(pdf, it, true) }
            PDPageContentStream(pdf, page).use { it.text(font, "Draft price", 72f, 700f) }
            pdf.save(source)
        }
        val item = engine.contentItems(source, 0).filterIsInstance<PdfContentItem.Text>().single()
        val edited = engine.saveContentChanges(source, work.resolve("Edited.pdf"), mapOf(item.location to ContentChange.Text("Quick zloty Łódź")))
        assertTrue(read(edited), "Quick zloty Łódź" in read(edited))
        engine.load(edited).use { pdf ->
            val resources = pdf.getPage(0).resources
            resources.fontNames.forEach { assertTrue("Font ${it.name} has no embedded program", resources.getFont(it).isEmbedded) }
        }
    }

    @Test fun formFieldsAcceptNamesOutsideTheFieldFont() = runBlocking {
        val source = form { form, page ->
            listOf("Name" to 680f, "City" to 640f).forEach { (name, y) ->
                val field = PDTextField(form).apply { partialName = name }
                form.fields.add(field)
                field.widgets.first().apply { rectangle = PDRectangle(50f, y, 260f, 24f); this.page = page; page.annotations.add(this) }
            }
        }
        val filled = engine.saveFill(source, work.resolve("Filled.pdf"), mapOf("Name" to "Łukasz Şahin", "City" to "Pune"), emptyList())
        val text = read(filled)
        assertTrue(text, "Łukasz Şahin" in text && "Pune" in text)
        // Android draws what no embedded font can: other scripts, right-to-left text and emoji.
        for (value in listOf("राम शर्मा", "山田太郎", "₹500", "שלום", "Yes 👍")) {
            val page = engine.thumbnail(engine.saveFill(source, work.resolve("Filled.pdf"), mapOf("Name" to value), emptyList()), 0, 1600)
            try {
                val scale = page.width / 612f
                val ink = (52..308).flatMap { x -> (90..110).map { y -> page.getPixel((x * scale).toInt(), (y * scale).toInt()) } }.count { it != Color.WHITE }
                assertTrue("$value left $ink marks in its field", ink > 40)
                val outside = (52..308).count { x -> page.getPixel((x * scale).toInt(), (130 * scale).toInt()) != Color.WHITE }
                assertEquals("$value stays inside its field", 0, outside)
            } finally { page.recycle() }
        }
    }

    @Test fun typedLineBreaksAndRightAlignmentWorkInEveryAlphabet() = runBlocking {
        fun ink(value: String, alignment: Int): android.graphics.Rect {
            val source = form { form, page ->
                val field = PDTextField(form).apply { partialName = "Name"; q = alignment }
                form.fields.add(field)
                field.widgets.first().apply { rectangle = PDRectangle(50f, 680f, 260f, 24f); this.page = page; page.annotations.add(this) }
            }
            val page = engine.thumbnail(runBlocking { engine.saveFill(source, work.resolve("Filled.pdf"), mapOf("Name" to value), emptyList()) }, 0, 1600)
            return try {
                val scale = page.width / 612f
                android.graphics.Rect().apply {
                    for (x in 52..308) for (y in 88..112) {
                        if (Color.red(page.getPixel((x * scale).toInt(), (y * scale).toInt())) < 128) if (isEmpty) set(x, y, x + 1, y + 1) else union(x, y)
                    }
                }
            } finally { page.recycle() }
        }
        val plain = ink("山田太郎", 0)
        val broken = ink("山田太郎\n", 0)
        assertTrue("Enter shrinks the text from ${plain.height()} to ${broken.height()} points", broken.height() >= plain.height() - 1)
        for (value in listOf("שלום", "山田太郎")) {
            assertTrue("$value on the left: ${ink(value, 0)}", ink(value, 0).right < 180)
            assertTrue("$value on the right: ${ink(value, 2)}", ink(value, 2).left > 180)
        }
    }

    @Test fun dropdownPrintsTheChosenLabel() = runBlocking {
        val source = form { form, page ->
            val field = PDComboBox(form).apply { partialName = "Country"; setOptions(listOf("US", "IN"), listOf("United States", "India")) }
            form.fields.add(field)
            field.widgets.first().apply { rectangle = PDRectangle(50f, 640f, 260f, 24f); this.page = page; page.annotations.add(this) }
        }
        assertEquals(listOf("US" to "United States", "IN" to "India"), engine.readFill(source).fields.single().options)
        val text = read(engine.saveFill(source, work.resolve("Filled.pdf"), mapOf("Country" to "US"), emptyList()))
        assertTrue(text, "United States" in text)
    }

    @Test fun newTextOnARotatedPageReadsUpright() = runBlocking {
        for (rotation in listOf(90, 180, 270)) {
            val source = work.resolve("Rotated $rotation.pdf")
            PDDocument().use { pdf -> pdf.addPage(PDPage(PDRectangle.LETTER).apply { this.rotation = rotation }); pdf.save(source) }
            val page = engine.readEdits(source).pages.single()
            val note = page.noteAt("Approved", .5f, .5f)
            val placed = page.placement(note)
            assertTrue("$rotation: the box should be wider than it is tall", placed.width() * page.displayedWidth > placed.height() * page.displayedHeight)
            val edited = engine.saveEdit(source, listOf(page.copy(notes = listOf(note))), work.resolve("Edited $rotation.pdf"))
            val printed = work.resolve("Printed $rotation.pdf")
            printed.outputStream().use { engine.writePrintPages(edited, listOf(0), it) }
            for (file in listOf(edited, printed)) assertUprightText(file, placed)
            val reopened = engine.readEdits(edited).pages.single()
            assertEquals(placed, reopened.placement(reopened.notes.single()).let { android.graphics.RectF(it) })
            // Turning the page later turns the text with it.
            val turned = reopened.copy(rotation = (rotation + 90) % 360)
            val side = turned.placement(turned.notes.single())
            assertTrue(side.width() * turned.displayedWidth < side.height() * turned.displayedHeight)
        }
    }

    @Test fun exportedImagesIncludeMarkup() = runBlocking {
        val source = makeTextPdf(work.resolve("Source.pdf"))
        val area = PageRegion(.4f, .4f, .6f, .6f)
        val marked = engine.saveMarkup(source, work.resolve("Marked.pdf"), listOf(PdfMarkup.Highlight(0, listOf(area), MarkupColor.PINK)))
        val expected = pixel(marked, area.center)
        assertNotEquals(Color.WHITE, expected)
        assertClose("JPEG of the marked page", expected, pixel(engine.pdfToImages(marked, work).first(), area.center))
    }

    @Test fun annotationsFromOtherAppsStayVisibleOnScreenInImagesAndOnPaper() = runBlocking {
        val source = work.resolve("Stamped.pdf")
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            // A stamp whose appearance box has its own origin and scale, as other editors write them.
            val appearance = PDAppearanceStream(pdf).apply { resources = PDResources(); bBox = PDRectangle(10f, 20f, 50f, 25f) }
            PDPageContentStream(pdf, appearance).use { it.setNonStrokingColor(0f, 0f, 1f); it.addRect(10f, 20f, 50f, 25f); it.fill() }
            page.annotations.add(PDAnnotationRubberStamp().apply {
                rectangle = PDRectangle(206f, 346f, 200f, 100f)
                isPrinted = true
                this.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
            })
            // A form field that was filled in elsewhere.
            val form = PDAcroForm(pdf)
            pdf.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 24 Tf 0 g"
            val field = PDTextField(form).apply { partialName = "Name" }
            form.fields.add(field)
            field.widgets.first().apply { rectangle = PDRectangle(206f, 640f, 200f, 40f); isPrinted = true; this.page = page; page.annotations.add(this) }
            field.value = "Riley Parker"
            pdf.save(source)
        }
        val inside = listOf(PagePoint(.36f, .46f), PagePoint(.5f, .5f), PagePoint(.64f, .54f))
        val outside = listOf(PagePoint(.3f, .5f), PagePoint(.7f, .5f), PagePoint(.5f, .4f), PagePoint(.5f, .6f))
        val printed = work.resolve("Printed.pdf")
        engine.composePrintPdf(listOf(source), printed, PrintLayout(paper = PdfPaper.LETTER, margin = PdfMargin.NONE, perSheet = 1,
            orientation = PrintRotation.PORTRAIT), listOf(0))
        val original = work.resolve("Printed as is.pdf")
        original.outputStream().use { engine.writePrintPages(source, listOf(0), it) }
        for (file in listOf(printed, original, source, engine.pdfToImages(source, work).single())) {
            inside.forEach { assertClose("${file.name} shows the stamp at $it", Color.BLUE, pixel(file, it)) }
            outside.forEach { assertClose("${file.name} is blank at $it", Color.WHITE, pixel(file, it)) }
            val page = engine.thumbnail(file, 0, 792)
            try {
                val ink = (210..400).sumOf { x -> (115..150).count { y -> Color.red(page.getPixel(x * page.width / 612, y * page.height / 792)) < 128 } }
                assertTrue("${file.name} shows the filled-in field, found $ink dark pixels", ink > 200)
            } finally { page.recycle() }
        }
    }

    private fun screenOnlyField() = form { form, page ->
        val field = PDTextField(form).apply { partialName = "Name" }
        form.fields.add(field)
        field.widgets.first().apply { rectangle = PDRectangle(50f, 680f, 260f, 24f); this.page = page; page.annotations.add(this) }
        field.value = "Screen only"
    }

    /** Dark points where [screenOnlyField] has its field. */
    private fun marks(bitmap: Bitmap) = try {
        (52..308).sumOf { x -> (90..110).count { y -> Color.red(bitmap.getPixel(x * bitmap.width / 612, y * bitmap.height / 792)) < 128 } }
    } finally { bitmap.recycle() }

    @Test fun aFieldThatIsNotPrintedStaysOffEveryKindOfSheet() = runBlocking {
        val source = screenOnlyField()
        for ((name, options) in listOf("the original size" to PrintLayout(margin = PdfMargin.NONE),
            "another paper" to PrintLayout(paper = PdfPaper.LETTER, orientation = PrintRotation.PORTRAIT, margin = PdfMargin.NONE))) {
            val sheet = work.resolve("Sheet for $name.pdf")
            engine.composePrintPdf(listOf(source), sheet, options, listOf(0))
            assertEquals("Printed on $name", 0, marks(engine.printSheet(sheet)))
            // Android and the printer get this file, so nothing may be left in it for them to decide on.
            engine.load(sheet).use { pdf ->
                assertEquals("Left for $name", 0, pdf.getPage(0).annotations.size)
                assertNull("Left for $name", pdf.documentCatalog.acroForm)
            }
        }
    }

    @Test fun printPreviewShowsOnlyWhatIsPrintedAndLeavesNoCopy() = runBlocking {
        val source = screenOnlyField()
        assertTrue("The reader shows the field", marks(engine.thumbnail(source, 0, 1200)) > 40)
        fun copies() = File(context.cacheDir, "transfers").walkTopDown().count { it.name == "render-preview.pdf" }
        val before = copies()
        val sheet = work.resolve("Sheet.pdf")
        engine.composePrintPdf(listOf(source), sheet, PrintLayout(margin = PdfMargin.NONE), listOf(0), preview = true)
        assertEquals("The field is not marked for printing", 0, marks(engine.printSheet(sheet)))
        assertEquals("The preview left a copy behind", before, copies())
    }

    @Test fun aDamagedAnnotationDoesNotHideThePage() = runBlocking {
        val marked = engine.saveMarkup(makeTextPdf(work.resolve("Source.pdf")), work.resolve("Marked.pdf"),
            listOf(PdfMarkup.Ink(0, listOf(PagePoint(.2f, .3f), PagePoint(.8f, .3f)), MarkupColor.BLUE), PdfMarkup.Comment(0, PagePoint(.2f, .9f), "Check")))
        val damaged = work.resolve("Damaged.pdf")
        engine.load(marked).use { pdf ->
            pdf.getPage(0).annotations.last().cosObject.setString(COSName.RECT, "broken")
            pdf.save(damaged)
        }
        assertClose("the other annotation", pixel(marked, PagePoint(.5f, .3f)), pixel(damaged, PagePoint(.5f, .3f)))
        assertTrue(pixel(damaged, PagePoint(.5f, .3f)) != Color.WHITE)
    }

    @Test fun markupStaysVisibleAfterPasswordProtection() = runBlocking {
        val source = makeTextPdf(work.resolve("Source.pdf"))
        val area = PageRegion(.4f, .4f, .6f, .6f)
        val line = PdfMarkup.Ink(0, listOf(PagePoint(.2f, .3f), PagePoint(.8f, .3f)), MarkupColor.BLUE)
        val marked = engine.saveMarkup(source, work.resolve("Marked.pdf"), listOf(PdfMarkup.Highlight(0, listOf(area), MarkupColor.PINK), line,
            PdfMarkup.Comment(0, PagePoint(.2f, .9f), "Check this")))
        val page = engine.readEdits(marked).pages.first()
        val noted = engine.saveEdit(marked, listOf(page.copy(notes = listOf(page.noteAt("Reviewed", .5f, .75f)))) + engine.readEdits(marked).pages.drop(1),
            work.resolve("Noted.pdf"))
        val secure = engine.saveProtectedCopy(noted, work.resolve("Secure.pdf"), "open sesame")
        engine.rememberPassword(secure, "open sesame")
        assertClose("highlight", pixel(noted, area.center), pixel(secure, area.center), 12)
        assertClose("line", pixel(noted, PagePoint(.5f, .3f)), pixel(secure, PagePoint(.5f, .3f)), 12)
        assertClose("comment", pixel(noted, PagePoint(.191f, .9f)), pixel(secure, PagePoint(.191f, .9f)), 12)
        assertClose("text box", pixel(noted, PagePoint(.6f, .75f)), pixel(secure, PagePoint(.6f, .75f)), 12)
    }

    @Test fun automaticOrientationFollowsTheFirstPhoto() = runBlocking {
        val wide = image("Wide.png", 400, 300) { drawColor(Color.RED) }
        val tall = image("Tall.png", 300, 400) { drawColor(Color.RED) }
        for ((photo, landscape) in listOf(wide to true, tall to false)) {
            val output = work.resolve(photo.nameWithoutExtension + ".pdf")
            engine.composePrintPdf(listOf(photo), output, PrintLayout(paper = PdfPaper.LETTER), listOf(0))
            engine.load(output).use { val box = it.getPage(0).mediaBox; assertEquals(photo.name, landscape, box.width > box.height) }
        }
        val turned = work.resolve("Turned.pdf")
        engine.composePrintPdf(listOf(wide), turned, PrintLayout(paper = PdfPaper.LETTER, photo = PhotoPrintSettings(angle = 90f)), listOf(0))
        engine.load(turned).use { val box = it.getPage(0).mediaBox; assertTrue("A photo turned 90 degrees is tall", box.height > box.width) }
        val pair = work.resolve("Pair.pdf")
        engine.composePrintPdf(listOf(wide, wide), pair, PrintLayout(paper = PdfPaper.LETTER, perSheet = 2), listOf(0, 1))
        engine.load(pair).use { val box = it.getPage(0).mediaBox; assertTrue("Two wide photos stack on tall paper", box.height > box.width) }
    }

    @Test fun redactedScansStayCloseToTheirOriginalSize() = runBlocking {
        val random = Random(4)
        val scan = image("Scan.png", 1240, 1754) {
            val paint = Paint()
            for (y in 0 until 1754 step 2) for (x in 0 until 1240 step 2) {
                val shade = 236 + random.nextInt(18)
                paint.color = Color.rgb(shade, shade, shade - 4)
                drawRect(x.toFloat(), y.toFloat(), x + 2f, y + 2f, paint)
            }
            drawText("Card 4471 9921", 200f, 400f, Paint().apply { textSize = 60f })
        }
        val source = engine.imagesToPdf(listOf(scan), work.resolve("Scan.pdf"), ImagePdfOptions(quality = ImagePdfQuality.BALANCED))
        val mark = PageRegion(.1f, .15f, .9f, .3f)
        val output = engine.saveRedactedCopy(source, work.resolve("Redacted.pdf"), mapOf(0 to listOf(mark)))
        assertClose("The marked area is solid black", Color.BLACK, pixel(output, mark.center), 4)
        assertTrue("Redacted copy is ${output.length() / 1024} KB for a ${source.length() / 1024} KB scan", output.length() < source.length() * 5)
        val text = engine.saveRedactedCopy(makeTextPdf(work.resolve("Text.pdf")), work.resolve("Text redacted.pdf"), mapOf(0 to listOf(mark)))
        assertTrue("Plain text pages stay small: ${text.length() / 1024} KB", text.length() < 400 * 1024)
    }

    private fun assertUprightText(file: File, placed: android.graphics.RectF) {
        val bitmap = engine.thumbnail(file, 0, 1600)
        try {
            // "Approved" starts at the left edge of the box and is several times wider than tall when it reads upright.
            var left = Int.MAX_VALUE; var right = 0; var top = Int.MAX_VALUE; var bottom = 0
            for (y in (placed.top * bitmap.height).toInt() + 3 until (placed.bottom * bitmap.height).toInt() - 3)
                for (x in (placed.left * bitmap.width).toInt() + 3 until (placed.right * bitmap.width).toInt() - 3)
                    if (Color.red(bitmap.getPixel(x, y)) < 120) { left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y) }
            assertTrue("${file.name}: no text found", right > left)
            assertTrue("${file.name}: text is ${right - left} x ${bottom - top}", right - left > 2 * (bottom - top))
            assertTrue("${file.name}: text starts at the left", left - placed.left * bitmap.width < placed.width() * bitmap.width * .2f)
        } finally { bitmap.recycle() }
    }

    private fun form(build: (PDAcroForm, PDPage) -> Unit): File = work.resolve("Form.pdf").also { file ->
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.LETTER).also(pdf::addPage)
            val form = PDAcroForm(pdf)
            pdf.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            build(form, page)
            pdf.save(file)
        }
    }

    private fun PDPageContentStream.text(font: com.tom_roush.pdfbox.pdmodel.font.PDFont, text: String, x: Float, y: Float) {
        beginText(); setFont(font, 16f); setTextMatrix(Matrix.getTranslateInstance(x, y)); showText(text); endText()
    }

    private fun image(name: String, width: Int, height: Int, draw: Canvas.() -> Unit): File = work.resolve(name).also { file ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try { Canvas(bitmap).draw(); file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
    }

    private fun read(pdf: File): String = engine.load(pdf).use { PDFTextStripper().getText(it) }

    private fun pixel(file: File, where: PagePoint): Int {
        val bitmap = engine.thumbnail(file, 0, 800)
        return try { bitmap.getPixel((bitmap.width * where.x).toInt(), (bitmap.height * where.y).toInt()) } finally { bitmap.recycle() }
    }

    private fun assertClose(message: String, expected: Int, actual: Int, tolerance: Int = 8) {
        val near = listOf(Color.red(expected) - Color.red(actual), Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual))
            .all { kotlin.math.abs(it) <= tolerance }
        assertTrue(message + ": expected #%06X, got #%06X".format(expected and 0xFFFFFF, actual and 0xFFFFFF), near)
    }
}
