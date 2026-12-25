package com.widgetpreneur.pdfprinter

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class DocumentEngineTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val testRoot = Files.createTempDirectory(app.cacheDir.toPath(), "document-test-").toFile()
    private val engine = PdfEngine(app)

    @After
    fun cleanUp() { testRoot.deleteRecursively() }

    @Test
    fun imagesConvertInSelectionOrderAndExportNumberedJpegs() = runBlocking {
        val red = paintImage(testRoot, "Red.png", Color.RED, 320, 180)
        val green = paintImage(testRoot, "Green.png", Color.GREEN, 180, 320)
        val pdf = engine.imagesToPdf(listOf(green, red), File(testRoot, "Ordered.pdf"))
        assertEquals(2, engine.check(pdf, FileKind.PDF))
        val frames = engine.pdfToImages(pdf, testRoot)
        assertEquals(listOf("Ordered - page 01.jpg", "Ordered - page 02.jpg"), frames.map(File::getName))

        val first = engine.thumbnail(frames[0], maximum = 400)
        val second = engine.thumbnail(frames[1], maximum = 400)
        try {
            assertTrue(first.height > first.width)
            assertTrue(second.width > second.height)
            val sample1 = first.getPixel(first.width / 2, first.height / 2)
            val sample2 = second.getPixel(second.width / 2, second.height / 2)
            assertTrue(Color.green(sample1) > 200 && Color.red(sample1) < 30)
            assertTrue(Color.red(sample2) > 200 && Color.green(sample2) < 30)
        } finally {
            first.recycle()
            second.recycle()
        }
    }

    @Test
    fun saveEditedCopyPreservesOriginalAndReopensEditableText() = runBlocking {
        val original = makeFixture(engine, testRoot, "Source.pdf")
        val originalBytes = original.readBytes()
        val input = engine.readEdits(original)
        val rotated = input.pages[1].copy(rotation = 90)
        val note = rotated.noteAt("Reviewed", .5f, .5f)
        val output = engine.saveEdit(original, listOf(rotated.copy(notes = listOf(note))), File(testRoot, "Edited.pdf"))

        val reopened = engine.readEdits(output)
        assertEquals(1, reopened.pages.size)
        val page = reopened.pages.first()
        assertEquals(90, page.rotation)
        assertEquals(note.id, page.notes.single().id)
        assertEquals("Reviewed", page.notes.single().text)
        assertNoteVisible(output)
        val exported = engine.pdfToImages(output, testRoot).single()
        assertNoteVisible(exported)

        val printed = File(testRoot, "Printed edit.pdf")
        printed.outputStream().use { engine.writePrintPages(output, listOf(0), it) }
        assertTrue(engine.readEdits(printed).pages.single().notes.isEmpty())
        assertNoteVisible(printed)
        val deleted = engine.saveEdit(output, listOf(page.copy(notes = emptyList())), File(testRoot, "Removed.pdf"))
        assertTrue(engine.readEdits(deleted).pages.single().notes.isEmpty())
        assertArrayEquals(originalBytes, original.readBytes())
    }

    /** "Reviewed" has to be black and in the middle, on the page’s own colour and without a box around it. */
    private fun assertNoteVisible(file: File) {
        val rendered = engine.thumbnail(file, maximum = 1600)
        try {
            assertTrue(rendered.width > rendered.height)
            val paper = rendered.getPixel(rendered.width / 2, rendered.height * 42 / 100)
            fun light(x: Int, y: Int) = Color.green(rendered.getPixel(x, y))
            val rows = (rendered.height * 45 / 100..rendered.height * 55 / 100)
            val columns = (rendered.width * 40 / 100..rendered.width * 60 / 100)
            val ink = rows.flatMap { y -> columns.filter { x -> light(x, y) < Color.green(paper) / 2 }.map { x -> x to y } }
            assertTrue("Expected the text in " + file.name + ", found " + ink.size, ink.size > 150)
            assertTrue("The text is in the middle", ink.map { it.first }.average().toInt() in rendered.width * 48 / 100..rendered.width * 52 / 100)
            val beside = rendered.getPixel(ink.minOf { it.first } - 6, rendered.height / 2)
            assertTrue("No box around the text", listOf(Color::red, Color::green, Color::blue).all { kotlin.math.abs(it(beside) - it(paper)) < 12 })
        } finally { rendered.recycle() }
    }

    @Test
    fun printCanWritePageRangeAndRejectsDamagedPdf() = runBlocking {
        val pdf = makeFixture(engine, testRoot, "Input.pdf")
        assertEquals(2, engine.printPageCount(pdf))
        val bytes = ByteArrayOutputStream()
        engine.writePrintPages(pdf, listOf(1), bytes)
        val printed = File(testRoot, "Printed.pdf").apply { writeBytes(bytes.toByteArray()) }
        assertEquals(1, engine.check(printed, FileKind.PDF))

        val damaged = File(testRoot, "Broken.pdf").apply { writeText("not a PDF") }
        val invalid = runCatching { engine.check(damaged, FileKind.PDF) }.exceptionOrNull()
        assertTrue(invalid is FileProblem)
    }

    @Test
    fun libraryCommitsWholeBatchesAndKeepsIdsOnRename() = runBlocking {
        val provider = object : ContextWrapper(app) {
            override fun getFilesDir(): File = File(testRoot, "files")
        }
        val library = DocumentLibrary(provider)
        val pdf = makeFixture(engine, testRoot, "Library.pdf")
        val original = library.add(listOf(pdf, pdf))
        assertEquals(2, original.size)
        val failed = runCatching { library.add(listOf(pdf, File(testRoot, "Missing.pdf"))) }
        assertTrue(failed.isFailure)
        assertEquals(original.map { it.id }.toSet(), library.files().map { it.id }.toSet())
        val kept = original.first()
        library.rename(kept.id, "New title")
        assertEquals("New title.pdf", library.files().single { it.id == kept.id }.file.name)
        library.delete(kept.id)
        assertEquals(listOf(original.last().id), library.files().map { it.id })
    }
}

internal suspend fun makeFixture(engine: PdfEngine, root: File, filename: String): File {
    val red = paintImage(root, "Landscape.png", Color.RED, 320, 180)
    val green = paintImage(root, "Portrait.png", Color.GREEN, 180, 320)
    return engine.imagesToPdf(listOf(red, green), File(root, filename))
}

private fun paintImage(root: File, name: String, color: Int, width: Int, height: Int): File {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        bitmap.eraseColor(color)
        return File(root, name).apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    } finally { bitmap.recycle() }
}
