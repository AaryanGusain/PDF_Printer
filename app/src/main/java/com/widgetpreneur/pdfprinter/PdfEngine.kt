package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class EditablePage(
    val source: Int, val rotation: Int, val originalRotation: Int,
    val width: Float, val height: Float, val cropX: Float, val cropY: Float,
    val notes: List<PdfNote>
) {
    val turned: Boolean get() = rotation % 180 != 0
    val displayedWidth: Float get() = if (turned) height else width
    val displayedHeight: Float get() = if (turned) width else height

    /** A text box with its middle at this place of the page as it is shown, or as near as the edges allow. */
    fun noteAt(
        text: String, viewX: Float, viewY: Float, id: String = UUID.randomUUID().toString(), style: TextBoxStyle = TextBoxStyle(),
    ): PdfNote {
        val (x, y) = when (rotation) {
            90 -> viewY to viewX
            180 -> (1f - viewX) to viewY
            270 -> (1f - viewY) to (1f - viewX)
            else -> viewX to (1f - viewY)
        }
        val box = textBoxSize(text, style, displayedWidth, displayedHeight)
        val noteWidth = if (turned) box.height else box.width
        val noteHeight = if (turned) box.width else box.height
        val left = (x * width - noteWidth / 2).coerceIn(0f, max(0f, width - noteWidth)) + cropX
        val bottom = (y * height - noteHeight / 2).coerceIn(0f, max(0f, height - noteHeight)) + cropY
        return PdfNote(id, text, left, bottom, noteWidth, noteHeight, rotation, box.style)
    }

    /** The same box with other words or another look. Its upper left corner stays where it is. */
    fun rewritten(note: PdfNote, text: String, style: TextBoxStyle): PdfNote {
        val before = placement(note)
        val size = placement(noteAt(text, .5f, .5f, note.id, style))
        return noteAt(text, before.left + size.width() / 2, before.top + size.height() / 2, note.id, style)
    }

    /** The text box under a finger. Small ones can be hit a little beside them too. */
    fun noteNear(viewX: Float, viewY: Float, reachX: Float, reachY: Float): PdfNote? =
        notes.lastOrNull { placement(it).contains(viewX, viewY) } ?: notes.lastOrNull { note ->
            val place = placement(note)
            kotlin.math.abs(viewX - place.centerX()) <= max(reachX, place.width() / 2) && kotlin.math.abs(viewY - place.centerY()) <= max(reachY, place.height() / 2)
        }

    // PDF crop coordinates start at the lower-left. Compose places items from the upper-left.
    fun placement(note: PdfNote): RectF {
        val x = (note.left - cropX) / width
        val y = (note.bottom - cropY) / height
        val w = note.width / width
        val h = note.height / height
        return when (rotation) {
            90 -> RectF(y, x, y + h, x + w)
            180 -> RectF(1 - x - w, y, 1 - x, y + h)
            270 -> RectF(1 - y - h, 1 - x - w, 1 - y, 1 - x)
            else -> RectF(x, 1 - y - h, x + w, 1 - y)
        }
    }
}

data class EditSource(
    val pages: List<EditablePage>,
    val canAnnotate: Boolean,
    val canOrganize: Boolean,
)

class PdfEngine(context: Context) {
    private val cache = context.cacheDir
    private val library = DocumentLibrary(context.applicationContext)

    /** What lies on the pages besides their own content. */
    private class PageExtras(val markup: Boolean, val annotations: Boolean, val notes: Boolean, val addedText: Boolean, val targets: Map<Int, List<PageTarget>>)

    /** What a PDF told when it was read with [password]. */
    private class PdfFacts(val password: String?, val access: PdfAccess, private val found: Result<PageExtras>) {
        val complete get() = found.isSuccess
        val extras: PageExtras get() = found.getOrThrow()
    }

    private class KnownPdf { var facts: PdfFacts? = null }

    /** What a picture of a page is for: to read it, to lie under the text boxes that are being edited, or to recognize the words of a scan. */
    private enum class PageView { READ, EDIT, SCAN }
    private val credentials = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal fun passwordFor(file: File): String? = credentials[previewKey(file)]
    internal fun rememberPassword(file: File, password: String) { credentials[previewKey(file)] = password }
    internal fun forgetPassword(file: File) {
        val prefix = file.path + ":"
        credentials.keys.filter { it.startsWith(prefix) }.forEach {
            credentials.remove(it)
            knownPdfs.remove(it)
        }
    }
    internal fun forgetPasswords() { credentials.clear(); knownPdfs.evictAll() }
    private val knownPdfs = LruCache<String, KnownPdf>(12)
    private val markupPreviews = object : LruCache<String, File>(2) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: File, newValue: File?) {
            oldValue.parentFile?.deleteRecursively()
        }
    }

    init { PDFBoxResourceLoader.init(context.applicationContext) }

    fun check(file: File, expected: FileKind): Int = when (expected) {
        FileKind.PDF -> pdfAccess(file).let { access ->
            if (access.protected) access.pages
            else openRenderer(file).use { it.pageCount.also { count -> if (count == 0) throw FileProblem("This PDF has no pages.") } }
        }
        FileKind.IMAGE -> {
            decodeImage(file, 96).recycle()
            1
        }
        FileKind.EDITABLE -> {
            validateOfficeInput(file)
            1
        }
    }

    // List previews open only page one, without using passwords held by the reader.
    private val listThumbnails = android.util.LruCache<String, Bitmap>(40)

    fun firstPageThumbnail(file: File): Bitmap {
        val key = previewKey(file)
        return listThumbnails.get(key) ?: openRenderer(file).use {
            renderPage(it, 0, 160).also { bitmap -> listThumbnails.put(key, bitmap) }
        }
    }

    fun thumbnail(file: File, page: Int = 0, maximum: Int = 1600, forOutput: Boolean = false): Bitmap =
        if (fileKind(file) == FileKind.IMAGE) decodeImage(file, maximum)
        else showPage(file, page, maximum, PageView.READ, forOutput)

    /** The first sheet of a finished print file. */
    internal fun printSheet(file: File): Bitmap = openRenderer(file).use { renderPage(it, 0, 1200) }

    /** The page without its text boxes. The editor draws those itself. */
    fun editorThumbnail(file: File, page: EditablePage, maximum: Int = 1600): Bitmap = showPage(file, page.source, maximum, PageView.EDIT)

    /** The page without text that was added in this app. That text can be read from the file. */
    internal fun ocrThumbnail(file: File, page: Int): Bitmap = showPage(file, page, 2300, PageView.SCAN)

    private fun showPage(file: File, index: Int, maximum: Int, view: PageView, forOutput: Boolean = false): Bitmap {
        val facts = try { facts(file) } catch (_: FileProblem) { null }
        if (facts?.access?.protected != true) return previewRenderer(file, facts, view, forOutput).use { renderPage(it, index, maximum) }
        // Files that only restrict changes open without a password on every Android version.
        if (passwordFor(file).isNullOrEmpty() || android.os.Build.VERSION.SDK_INT >= 35) {
            val native = try { previewRenderer(file, facts, view) } catch (_: Exception) { null }
            if (native != null) return native.use { renderPage(it, index, maximum) }
        }
        return load(file).use { pdf -> drawPage(pdf, index, maximum, view) }
    }

    /** Draws a page of an open document, without a file for Android to read it from. */
    private fun drawPage(pdf: PDDocument, index: Int, maximum: Int, view: PageView): Bitmap {
        val source = pdf.getPage(index)
        when (view) {
            PageView.READ -> Unit
            PageView.EDIT -> source.removeNotes(pdf.rights)
            PageView.SCAN -> source.removeAddedText()
        }
        val showMarkup = view != PageView.SCAN
        val page = PdfPageLayout(source)
        val scale = min(3f, maximum.toFloat() / max(page.width, page.height).coerceAtLeast(1f))
        // PDFBox draws every highlight opaque, which hides the words under it. Those are painted here instead.
        val highlights = if (showMarkup) source.markupToPaint(index, page) else emptyList()
        source.annotations = if (showMarkup) source.annotations.filter { it.isDrawn(printing = false) && !it.appMarkup() && !it.isHighlight() }.onEach { runCatching { it.look(pdf) } } else emptyList()
        return com.tom_roush.pdfbox.rendering.PDFRenderer(pdf).renderImage(index, scale).also { bitmap ->
            paintMarkup(bitmap, highlights)
        }
    }

    /** A page of a form the way the saved copy will show it. */
    internal suspend fun filledPage(file: File, index: Int, fields: Map<String, String>, maximum: Int = 1600): Bitmap {
        if (fields.isEmpty()) return thumbnail(file, index, maximum)
        return load(file).use { pdf ->
            pdf.fillIn(fields)
            val page = pdf.getPage(index)
            val password = passwordFor(file)?.takeIf(String::isNotEmpty)
            // Before Android 15 the system can’t show a PDF with a password.
            if (password != null && android.os.Build.VERSION.SDK_INT < 35) return@use drawPage(pdf, index, maximum, PageView.READ)
            flattenAnnotations(pdf, page, printing = false)
            for (other in pdf.numberOfPages - 1 downTo 0) if (other != index) pdf.removePage(other)
            coroutineContext.ensureActive()
            val folder = library.scratch()
            try {
                val copy = File(folder, "filled-page.pdf")
                saveCopy(pdf, file, copy)
                openRenderer(copy, password).use { renderPage(it, 0, maximum) }
            } finally { folder.deleteRecursively() }
        }
    }

    /** From Android 15 on the system draws the answers in a form. Their text is known and need not be read from the picture. */
    private fun PDAnnotation.isLaterThanTheScan() = appMarkup() || this is PDAnnotationWidget

    private fun previewKey(file: File) = file.path + ":" + file.length() + ":" + file.lastModified()

    /**
     * Reading a long PDF takes a second or more on many phones, so what it told is kept until the file or its password changes.
     * Two pages that are shown at the same time wait for one reading instead of doing it twice.
     */
    private fun facts(file: File): PdfFacts {
        val known = known(file)
        return synchronized(known) {
            val password = passwordFor(file)
            known.facts?.takeIf { it.password == password } ?: load(file, password.orEmpty()).use { document ->
                // Damaged notes don’t stop a file from opening. They are reported where the pages are shown or saved.
                val extras = try { Result.success(document.extras()) } catch (failure: Exception) { Result.failure(failure) }
                PdfFacts(password, document.access(), extras)
            }.also { if (it.complete) known.facts = it }
        }
    }

    private fun known(file: File): KnownPdf = previewKey(file).let { key ->
        synchronized(knownPdfs) { knownPdfs.get(key) ?: KnownPdf().also { knownPdfs.put(key, it) } }
    }

    /** [copy] was made from [file] byte by byte, so it need not be read again. */
    internal fun knowAlso(copy: File, file: File) {
        val facts = known(file).let { known -> synchronized(known) { known.facts } }
        if (facts != null && copy.length() == file.length()) known(copy).let { known -> synchronized(known) { known.facts = facts } }
    }

    private fun PDDocument.extras(): PageExtras {
        val pages = pages.toList()
        return PageExtras(pages.any { page -> page.annotations.any { it.isLaterThanTheScan() } },
            pages.any { page -> page.annotations.any { it.isDrawn(printing = false) } }, pages.any { it.hasNotes }, pages.any { it.hasAddedText }, targets(pages))
    }

    /** What can be tapped on each page. */
    internal fun targets(file: File): Map<Int, List<PageTarget>> = facts(file).extras.targets

    /** What the owner of a PDF allows, with the password it was opened with. */
    internal fun access(file: File): PdfAccess = facts(file).access

    private fun previewRenderer(file: File, facts: PdfFacts?, view: PageView, forOutput: Boolean = false): PdfRenderer {
        val password = passwordFor(file)?.takeIf(String::isNotEmpty)
        val extras = facts?.extras
        val asSaved = extras == null || when (view) {
            PageView.READ -> !extras.annotations
            PageView.EDIT -> !extras.annotations && !extras.notes
            PageView.SCAN -> !extras.markup && !extras.addedText
        }
        if (asSaved) return openRenderer(file, password)
        return synchronized(markupPreviews) {
            val key = previewKey(file) + ":" + view
            val ready = markupPreviews.get(key)?.takeIf { it.isFile }
            if (ready != null) openRenderer(ready, password)
            else {
                val folder = library.scratch()
                try {
                    val preview = File(folder, "render-preview.pdf")
                    // Annotations render differently across Android versions, or not at all.
                    // Flatten them into a temporary rendering copy and keep the saved PDF editable.
                    load(file).use { document ->
                        document.pages.forEach { page ->
                            if (view == PageView.SCAN) {
                                page.removeAddedText()
                                page.annotations = page.annotations.filterNot { it.isLaterThanTheScan() }
                            } else {
                                if (view == PageView.EDIT) page.removeNotes(document.rights)
                                flattenAnnotations(document, page, printing = false)
                            }
                        }
                        saveCopy(document, file, preview)
                    }
                    openRenderer(preview, password).also { markupPreviews.put(key, preview) }
                } catch (failure: Exception) {
                    folder.deleteRecursively()
                    if (forOutput || view == PageView.EDIT || facts?.access?.protected == true) throw failure
                    // Without room for the copy the pages can still be read. Only the annotations are missing, which a saved file must not hide.
                    openRenderer(file, password)
                }
            }
        }
    }

    suspend fun imagesToPdf(images: List<File>, output: File, options: ImagePdfOptions = ImagePdfOptions()): File {
        if (images.isEmpty()) throw FileProblem("Choose at least one image.")
        return try {
            PDDocument(memoryUsage()).use { pdf ->
                images.forEach { image ->
                    coroutineContext.ensureActive()
                    val bitmap = decodeImage(image, 2500)
                    try {
                        val landscape = bitmap.width > bitmap.height
                        val width = if (landscape) options.paper.height else options.paper.width
                        val height = if (landscape) options.paper.width else options.paper.height
                        val page = PDPage(PDRectangle(width, height))
                        pdf.addPage(page)
                        val margin = options.margin.points * 2
                        val scale = min((width - margin) / bitmap.width, (height - margin) / bitmap.height)
                        val w = bitmap.width * scale
                        val h = bitmap.height * scale
                        val quality = options.quality.jpeg
                        val imageObject = if (quality == null) LosslessFactory.createFromImage(pdf, bitmap)
                            else jpegPhoto(pdf, bitmap, quality)
                        PDPageContentStream(pdf, page).use { content ->
                            content.drawImage(imageObject, (width - w) / 2, (height - h) / 2, w, h)
                        }
                    } finally { bitmap.recycle() }
                }
                coroutineContext.ensureActive()
                pdf.save(output)
            }
            output
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    /** JPEG has no transparency, so see-through parts get the white of the paper. */
    internal fun jpegPhoto(pdf: PDDocument, bitmap: Bitmap, quality: Float): PDImageXObject {
        if (!bitmap.hasAlpha()) return JPEGFactory.createFromImage(pdf, bitmap, quality)
        val opaque = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(opaque).apply {
                drawColor(Color.WHITE)
                drawBitmap(bitmap, 0f, 0f, null)
            }
            opaque.setHasAlpha(false)
            JPEGFactory.createFromImage(pdf, opaque, quality)
        } finally { opaque.recycle() }
    }

    /** [progress] hears which page is next, and of how many. */
    suspend fun pdfToImages(file: File, folder: File, progress: (Int, Int) -> Unit = { _, _ -> }): List<File> {
        load(file).use { document ->
            if (!PdfUse.CONVERT.allowedBy(document.rights)) throw FileProblem("This PDF doesn’t allow exporting its pages.")
        }
        val facts = facts(file)
        val pages = facts.access.pages
        return (if (facts.access.protected) null else previewRenderer(file, facts, PageView.READ, forOutput = true)).use { renderer ->
            val width = max(2, pages.toString().length)
            val prefix = cleanName(file.nameWithoutExtension, 150)
            List(pages) { index ->
                coroutineContext.ensureActive()
                progress(index + 1, pages)
                val image = if (renderer == null) showPage(file, index, 2200, PageView.READ, forOutput = true) else renderPage(renderer, index, 2200)
                val suffix = (index + 1).toString().padStart(width, '0')
                val output = File(folder, "$prefix - page $suffix.jpg")
                try {
                    output.writeBy { stream ->
                        if (!image.compress(Bitmap.CompressFormat.JPEG, 89, stream)) throw FileProblem("Couldn’t export this page.")
                    }
                } finally { image.recycle() }
                output
            }
        }
    }

    fun readEdits(file: File): EditSource = load(file).use { document ->
        val rights = document.rights
        EditSource(document.pages.mapIndexed { index, page -> page.editable(index, rights) },
            PdfRight.ANNOTATE in rights || PdfRight.CHANGE in rights, PdfRight.PAGES in rights)
    }

    suspend fun saveEdit(original: File, pages: List<EditablePage>, output: File): File = load(original).use { document ->
        val source = document.pages.toList()
        if (pages.isEmpty() || pages.any { it.source !in source.indices } ||
            pages.map { it.source }.distinct().size != pages.size) throw FileProblem("Keep at least one valid page.")
        val order = pages.map { it.source }
        val rights = document.rights
        val reorganized = order != source.indices.toList()
        if (reorganized && PdfRight.PAGES !in rights) throw FileProblem("This PDF doesn’t allow page changes.")

        pages.forEach { edit ->
            coroutineContext.ensureActive()
            val page = source[edit.source]
            if (edit.rotation != quarterTurn(page.rotation)) {
                if (PdfRight.PAGES !in rights) throw FileProblem("This PDF doesn’t allow page changes.")
                page.rotation = edit.rotation
            }
            if (page.notes(rights) != edit.notes) {
                if (PdfRight.ANNOTATE !in rights && PdfRight.CHANGE !in rights) throw FileProblem("This PDF doesn’t allow adding text.")
                document.putNotes(page, edit.notes)
            }
        }
        if (reorganized) {
            val keep = order.map { source[it] }
            // Page attributes may be inherited from a page tree node being removed.
            keep.forEach { page ->
                page.mediaBox = page.mediaBox
                page.cropBox = page.cropBox
                page.resources = page.resources
                page.rotation = page.rotation
            }
            source.forEach(document::removePage)
            keep.forEach(document::addPage)
            document.forgetFieldsOf(source - keep.toSet())
        }
        coroutineContext.ensureActive()
        saveCopy(document, original, output)
        output
    }

    fun printPageCount(file: File): Int = printDocumentInfo(file).pages

    internal fun printDocumentInfo(file: File): PrintableDocumentInfo = load(file).use { document ->
        requireFullPrintAccess(document)
        if (document.numberOfPages == 0) throw FileProblem("This PDF has no pages.")
        val page = PdfPageLayout(document.getPage(0))
        PrintableDocumentInfo(document.numberOfPages, page.width, page.height)
    }

    suspend fun writePrintPages(file: File, indices: List<Int>, sink: OutputStream) {
        coroutineContext.ensureActive()
        load(file).use { document ->
            requireFullPrintAccess(document)
            val chosenPages = indices.map(document::getPage)
            // Links are not drawn, unless they have a look of their own.
            val asSaved = chosenPages.all { page -> !page.hasNotes && page.annotations.all { it.subtype == "Link" && !it.isDrawn(printing = true) } }
            if (!document.isEncrypted && asSaved && indices.size == document.numberOfPages && indices.withIndex().all { it.index == it.value }) {
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                    }
                }
            } else {
                val keep = indices.toSet()
                for (page in (document.numberOfPages - 1) downTo 0) {
                    coroutineContext.ensureActive()
                    if (page !in keep) document.removePage(page)
                }
                for (page in chosenPages) {
                    coroutineContext.ensureActive()
                    flattenAnnotations(document, page, printing = true)
                    page.forgetNotes()
                    // From Android 15 on the system draws form fields itself, also those that are not meant for paper.
                    page.annotations = emptyList()
                }
                document.documentCatalog.acroForm = null
                if (document.isEncrypted) document.isAllSecurityToBeRemoved = true
                document.save(sink)
            }
        }
    }

    internal fun requireFullPrintAccess(document: PDDocument) {
        val permission = document.currentAccessPermission
        if (!permission.canPrint()) throw FileProblem("This PDF doesn’t allow printing.")
        if (!permission.isOwnerPermission && !permission.canPrintFaithful()) {
            throw FileProblem("This PDF allows low-resolution printing only. Open it with the owner password for full-quality printing.")
        }
    }

    private fun PDPage.editable(index: Int, rights: Set<PdfRight>): EditablePage {
        val box = cropBox
        if (!box.width.isFinite() || !box.height.isFinite() || box.width < 1 || box.height < 1) {
            throw FileProblem("This PDF has invalid page dimensions.")
        }
        val normalizedRotation = quarterTurn(rotation)
        return EditablePage(index, normalizedRotation, normalizedRotation, box.width, box.height,
            box.lowerLeftX, box.lowerLeftY, notes(rights))
    }

    internal fun memoryUsage(): MemoryUsageSetting = MemoryUsageSetting.setupMixed(16L * 1024 * 1024).setTempDir(cache)

    internal fun load(file: File, password: String = passwordFor(file).orEmpty()): PDDocument = try {
        PDDocument.load(file, password, memoryUsage())
    } catch (_: InvalidPasswordException) {
        throw PdfPasswordRequired()
    } catch (failure: IOException) {
        throw failure.asProblem("Couldn’t open this PDF. It may be damaged.")
    }

    private fun openRenderer(file: File, password: String? = null): PdfRenderer {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            if (password != null && android.os.Build.VERSION.SDK_INT >= 35) {
                PdfRenderer(descriptor, android.graphics.pdf.LoadParams.Builder().setPassword(password).build())
            } else PdfRenderer(descriptor)
        } catch (_: SecurityException) {
            descriptor.close()
            throw PdfPasswordRequired()
        } catch (failure: IOException) {
            descriptor.close()
            throw failure.asProblem("Couldn’t open this PDF. It may be damaged.")
        }
        return renderer
    }

    private fun renderPage(renderer: PdfRenderer, index: Int, maximum: Int): Bitmap =
        renderer.openPage(index).use { page ->
            val scale = min(3f, maximum.toFloat() / max(page.width, page.height).coerceAtLeast(1))
            val bitmap = Bitmap.createBitmap(max(1, (page.width * scale).roundToInt()),
                max(1, (page.height * scale).roundToInt()), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            try {
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            } catch (error: Throwable) {
                bitmap.recycle()
                throw error
            }
        }

    private fun decodeImage(file: File, maximum: Int): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val scale = min(1f, maximum.toFloat() / max(width, height))
            decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
        }
    } catch (failure: IOException) {
        throw failure.asProblem("Couldn’t read this image. It may be damaged. Choose a supported image file.")
    }
}
