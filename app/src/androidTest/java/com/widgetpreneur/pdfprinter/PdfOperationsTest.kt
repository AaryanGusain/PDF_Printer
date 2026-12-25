package com.widgetpreneur.pdfprinter

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class PdfOperationsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(), "pdf-tools-test-").toFile()
    private val engine = PdfEngine(app)

    @After
    fun cleanup() { root.deleteRecursively() }

    @Test fun mergeAndExtractKeepOrderRotationGeometryAndEditableNotes() = runBlocking {
        val first = pdf("First.pdf", "ALPHA ONE", "ALPHA TWO")
        val second = pdf("Second.pdf", "BETA ONE", "BETA TWO", "BETA THREE")
        val pages = engine.readEdits(second).pages.toMutableList()
        val editedPage = pages[0].copy(rotation = 90)
        val note = editedPage.noteAt("Keep this note", .42f, .50f)
        pages[0] = editedPage.copy(notes = listOf(note))
        val marked = engine.saveEdit(second, pages, File(root, "Second marked.pdf"))
        val originalHash = hash(marked)

        val merged = engine.mergePdfs(listOf(marked, first), File(root, "Combined.pdf"))
        assertEquals(listOf("BETAONEKeepthisnote", "BETATWO", "BETATHREE", "ALPHAONE", "ALPHATWO"), textByPage(merged))
        val extracted = engine.extractPages(merged, linkedSetOf(3, 0), File(root, "Extracted.pdf"))
        assertEquals(listOf("BETAONEKeepthisnote", "ALPHAONE"), textByPage(extracted))
        val copied = engine.readEdits(extracted).pages
        assertEquals(90, copied[0].rotation)
        assertEquals(pages[0].width, copied[0].width, .01f)
        assertEquals(pages[0].height, copied[0].height, .01f)
        assertEquals(pages[0].cropX, copied[0].cropX, .01f)
        assertEquals(note.id, copied[0].notes.single().id)
        assertEquals(note.text, copied[0].notes.single().text)
        assertArrayEquals(originalHash, hash(marked))
    }

    @Test fun reducesMultipageScansWithSelectableTextAndPrintsTheCopy() = runBlocking {
        val scan = File(root, "Dense scan.pdf")
        PDDocument().use { document ->
            val image = Bitmap.createBitmap(2_600, 1_500, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
            val random = Random(42)
            val row = IntArray(image.width)
            val embedded = try {
                repeat(image.height) { y ->
                    row.indices.forEach { x ->
                        val shade = 135 + random.nextInt(100)
                        row[x] = Color.rgb(shade, shade, shade)
                    }
                    image.setPixels(row, 0, image.width, 0, y, image.width, 1)
                }
                JPEGFactory.createFromImage(document, image, .98f)
            } finally { image.recycle() }

            repeat(2) { index ->
                val page = PDPage(PDRectangle.LETTER)
                document.addPage(page)
                PDPageContentStream(document, page).use {
                    it.drawImage(embedded, 40f, 90f, 510f, 410f)
                    writeText(it, "SCAN TEXT " + (index + 1))
                }
            }
            document.save(scan)
        }

        val sourceHash = hash(scan)
        val compressed = File(root, "Dense scan Compressed.pdf")
        val sizes = requireNotNull(engine.compressPdf(scan, compressed))
        assertEquals(scan.length(), sizes.before)
        assertEquals(compressed.length(), sizes.after)
        assertTrue(sizes.after < sizes.before / 2)
        assertArrayEquals(sourceHash, hash(scan))
        assertEquals(listOf("SCANTEXT1", "SCANTEXT2"), textByPage(compressed))
        assertEquals(2, engine.printPageCount(compressed))

        val rendered = engine.thumbnail(compressed, maximum = 400)
        try {
            val sample = rendered.getPixel(rendered.width / 2, (rendered.height * .6f).toInt())
            assertTrue("The scan image should render inside the PDF", Color.red(sample) in 115..245)
        } finally { rendered.recycle() }
        val bytes = ByteArrayOutputStream()
        engine.writePrintPages(compressed, listOf(0, 1), bytes)
        val printed = File(root, "Printed scan.pdf").apply { writeBytes(bytes.toByteArray()) }
        assertEquals(2, engine.check(printed, FileKind.PDF))
    }

    @Test fun skipsUnhelpfulCompressionAndHandlesRestrictedOrLockedPdfs() = runBlocking {
        val source = pdf("Text.pdf", "TEXT ONLY")
        val output = File(root, "No smaller copy.pdf")
        val digest = hash(source)
        assertNull(engine.compressPdf(source, output))
        assertFalse(output.exists())
        assertArrayEquals(digest, hash(source))

        val restricted = File(root, "Restricted.pdf")
        engine.load(source).use { document ->
            val permissions = AccessPermission().apply {
                setCanAssembleDocument(false)
                setCanExtractContent(false)
                setCanModify(false)
            }
            document.protect(StandardProtectionPolicy("owner-secret", "", permissions))
            document.save(restricted)
        }
        assertTrue(runCatching { engine.mergePdfs(listOf(source, restricted), output) }.exceptionOrNull() is FileProblem)
        assertTrue(runCatching { engine.extractPages(restricted, setOf(0), output) }.exceptionOrNull() is FileProblem)
        assertTrue(runCatching { engine.compressPdf(restricted, output) }.exceptionOrNull() is FileProblem)

        val locked = File(root, "Locked.pdf")
        engine.load(source).use { document ->
            document.protect(StandardProtectionPolicy("owner-secret", "reader-secret", AccessPermission()))
            document.save(locked)
        }
        val failure = runCatching { engine.extractPages(locked, setOf(0), output) }.exceptionOrNull()
        assertTrue(failure is FileProblem && failure.message.orEmpty().contains("password-protected"))
    }

    private fun pdf(name: String, vararg words: String): File = File(root, name).also { file ->
        PDDocument().use { document ->
            words.forEachIndexed { index, word ->
                val page = PDPage(if (index % 2 == 0) PDRectangle.LETTER else PDRectangle.A4)
                if (index == 0) page.cropBox = PDRectangle(12f, 19f, 570f, 720f)
                document.addPage(page)
                PDPageContentStream(document, page).use { writeText(it, word) }
            }
            document.save(file)
        }
    }

    private fun writeText(stream: PDPageContentStream, text: String) {
        stream.beginText()
        stream.setFont(PDType1Font.HELVETICA, 24f)
        stream.newLineAtOffset(42f, 700f)
        stream.showText(text)
        stream.endText()
    }

    private fun textByPage(file: File): List<String> = engine.load(file).use { document ->
        (1..document.numberOfPages).map { page ->
            PDFTextStripper().apply {
                startPage = page
                endPage = page
            }.getText(document).filter(Char::isLetterOrDigit)
        }
    }

    private fun hash(file: File): ByteArray = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
}
