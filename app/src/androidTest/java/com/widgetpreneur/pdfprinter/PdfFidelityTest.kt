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
