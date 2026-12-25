package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibrarySecurityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = DocumentLibrary(context)
    private val work = library.scratch()
    private val engine = PdfEngine(context)
    private val ids = mutableListOf<String>()
    private val folders = mutableListOf<String>()

    @After fun clean() = runBlocking {
        ids.forEach { library.delete(it) }
        folders.forEach { library.deleteFolder(it) }
        work.deleteRecursively()
        Unit
    }

    @Test fun foldersFavoritesAndRecentlyDeletedPersistWithoutMovingOriginalBytes() = runBlocking {
        val name = "Library test " + UUID.randomUUID().toString().take(6)
        val original = makeTextPdf(work.resolve("$name A.pdf"))
        val second = original.copyTo(work.resolve("$name B.pdf"))
        val pair = library.add(listOf(original, second))
        ids += pair.map { it.id }
        val folder = library.createFolder(name, ids.toSet())
        folders += folder.id
        library.favorite(ids.toSet(), true)
        library.trash(ids.toSet())

        val afterRestart = DocumentLibrary(context)
        val trash = afterRestart.snapshot()
        assertEquals(emptyList<LibraryFile>(), trash.files.filter { it.id in ids })
        assertEquals(ids.toSet(), trash.recentlyDeleted.filter { it.id in ids }.map { it.id }.toSet())
        assertEquals(folder.id, trash.placement(ids[0]).folderId)
        assertTrue(trash.placement(ids[0]).favorite)
        assertTrue(trash.placement(ids[0]).trashedAt != null)
        assertArrayEquals(original.readBytes(), pair[0].file.readBytes())

        afterRestart.restore(setOf(ids[0]))
        afterRestart.renameFolder(folder.id, "$name renamed")
        assertEquals(folder.id, afterRestart.snapshot().placement(ids[0]).folderId)
        assertTrue(afterRestart.snapshot().placement(ids[0]).favorite)
        afterRestart.emptyTrash(ids.toSet()) // A restored document can’t be permanently deleted by a stale selection.
        assertTrue(pair[0].file.isFile)
        assertFalse(pair[1].file.exists())
        afterRestart.deleteFolder(folder.id)
        assertEquals(null, afterRestart.snapshot().placement(ids[0]).folderId)
        assertTrue(afterRestart.snapshot().placement(ids[0]).favorite)
        assertArrayEquals(original.readBytes(), pair[0].file.readBytes())
    }

    @Test fun authenticatesAesProtectedCopiesAndHonorsRestrictedPdfPermissions() = runBlocking {
        val source = privateFixture(work.resolve("Source.pdf"))
        val initial = source.readBytes()
        val password = "layered-paper-547"
        val secured = engine.saveProtectedCopy(source, work.resolve("Secured.pdf"), password)
        assertTrue(runCatching { engine.pdfAccess(secured) }.exceptionOrNull() is PdfPasswordRequired)
        assertTrue(runCatching { engine.pdfAccess(secured, "bad password") }.exceptionOrNull() is PdfPasswordRequired)
        val access = engine.pdfAccess(secured, password)
        assertTrue(access.protected && access.owner && access.canPrint && access.refusal(PdfUse.FIND) == null)
        engine.rememberPassword(secured, password)
        engine.load(secured).use {
            assertEquals(256, it.encryption.length)
            assertEquals(5, it.encryption.version)
            assertTrue(PDFTextStripper().getText(it).contains("PRIVATE-55021"))
        }
        val preview = engine.thumbnail(secured, 0, 700)
        try { assertTrue(preview.width > 100) } finally { preview.recycle() }
        val printed = work.resolve("Printed.pdf")
        printed.outputStream().use { engine.writePrintPages(secured, listOf(0, 1), it) }
        assertFalse(engine.pdfAccess(printed).protected)
        val changed = engine.saveProtectedCopy(secured, work.resolve("Changed.pdf"), "new-owner-key")
        assertTrue(runCatching { engine.pdfAccess(changed, password) }.exceptionOrNull() is PdfPasswordRequired)
        assertTrue(engine.pdfAccess(changed, "new-owner-key").protected)
        engine.forgetPassword(secured)
        assertTrue(runCatching { engine.pdfAccess(secured) }.exceptionOrNull() is PdfPasswordRequired)

        val restricted = work.resolve("Restricted.pdf")
        engine.load(source).use { pdf ->
            val permissions = AccessPermission().apply {
                setCanPrint(false)
                setCanPrintFaithful(false)
                setCanModify(false)
                setCanExtractContent(false)
            }
            pdf.protect(StandardProtectionPolicy("owner-key", "viewer-key", permissions).apply { encryptionKeyLength = 256 })
            pdf.save(restricted)
        }
        val reader = engine.pdfAccess(restricted, "viewer-key")
        assertFalse(reader.owner || reader.canPrint || reader.refusal(PdfUse.FIND) == null || reader.canPrepareSecureCopy)
        engine.rememberPassword(restricted, "viewer-key")
        assertTrue(runCatching { engine.printPageCount(restricted) }.exceptionOrNull() is FileProblem)
        assertTrue(runCatching { engine.saveProtectedCopy(restricted, work.resolve("Bad.pdf"), "escape-key") }
            .exceptionOrNull() is FileProblem)
        assertTrue(runCatching {
            engine.saveRedactedCopy(restricted, work.resolve("Bad redact.pdf"), mapOf(0 to listOf(PageRegion(.1f, .1f, .4f, .3f))))
        }.exceptionOrNull() is FileProblem)
        assertArrayEquals(initial, source.readBytes())
    }

    @Test fun removesCoveredPixelsHiddenTextMetadataAndAttachmentsFromRedactedCopies() = runBlocking {
        val source = privateFixture(work.resolve("Source.pdf"))
        val initial = source.readBytes()
        val redactions = mapOf(0 to listOf(PageRegion(.1f, .101f, .55f, .26f)),
            1 to listOf(PageRegion(.77f, .10f, .90f, .55f)))
        val redacted = engine.saveRedactedCopy(source, work.resolve("Redacted.pdf"), redactions)
        engine.load(redacted).use { clean ->
            assertEquals(2, clean.numberOfPages)
            assertTrue(PDFTextStripper().getText(clean).isBlank())
            assertNull(clean.documentInformation.title)
            assertNull(clean.documentCatalog.names)
            assertTrue(clean.pages.all { it.annotations.isEmpty() && !it.resources.fontNames.iterator().hasNext() })
            assertEquals(PDRectangle.LETTER.height, clean.getPage(1).mediaBox.width, 1f)
        }
        for ((page, region) in redactions) {
            val bitmap = engine.thumbnail(redacted, page, 620)
            try {
                assertEquals(Color.BLACK, bitmap.getPixel((region.single().center.x * bitmap.width).toInt(),
                    (region.single().center.y * bitmap.height).toInt()))
                assertEquals(Color.WHITE, bitmap.getPixel(5, 5))
                val visible = PagePoint(.722f, .497f).turned(if (page == 0) 0 else 90)
                val pixel = bitmap.getPixel((visible.x * bitmap.width).toInt(), (visible.y * bitmap.height).toInt())
                assertTrue(Color.blue(pixel) > Color.red(pixel) + 120)
            } finally { bitmap.recycle() }
        }
        assertArrayEquals(initial, source.readBytes())
        val encrypted = engine.saveProtectedCopy(source, work.resolve("Source Protected.pdf"), "keep-this-protected")
        engine.rememberPassword(encrypted, "keep-this-protected")
        val protectedRedaction = engine.saveRedactedCopy(encrypted, work.resolve("Protected Redacted.pdf"), redactions)
        assertTrue(runCatching { engine.pdfAccess(protectedRedaction) }.exceptionOrNull() is PdfPasswordRequired)
        engine.load(protectedRedaction, "keep-this-protected").use {
            assertTrue(it.isEncrypted)
            assertTrue(PDFTextStripper().getText(it).isBlank())
        }
    }

    private fun privateFixture(file: File): File = PDDocument().use { pdf ->
        pdf.documentInformation.title = "Hidden data PRIVATE-55021"
        pdf.documentCatalog.cosObject.setItem(COSName.NAMES, COSDictionary().apply {
            setItem(COSName.getPDFName("EmbeddedFiles"), COSDictionary().apply {
                setItem(COSName.getPDFName("PrivateMarker"), COSString("PRIVATE-55021"))
            })
        })
        repeat(2) { index ->
            val page = PDPage(PDRectangle.LETTER).apply { rotation = if (index == 0) 0 else 90 }
            pdf.addPage(page)
            PDPageContentStream(pdf, page).use { out ->
                out.setNonStrokingColor(.94f, .72f, .16f)
                out.addRect(69f, 625f, 255f, 78f)
                out.fill()
                out.setNonStrokingColor(0f, .3f, .9f)
                out.addRect(420f, 380f, 45f, 36f)
                out.fill()
                out.setNonStrokingColor(0f, 0f, 0f)
                out.beginText()
                out.setFont(PDType1Font.HELVETICA, 16f)
                out.newLineAtOffset(80f, 669f)
                out.showText("PRIVATE-55021")
                out.endText()
            }
        }
        pdf.save(file)
        file
    }
}
