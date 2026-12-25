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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A text box in unrotated page coordinates. [angle] is the page rotation at which its text reads upright. */
data class PdfNote(
    val id: String, val text: String,
    val left: Float, val bottom: Float, val width: Float, val height: Float, val angle: Int = 0,
) {
    val uprightWidth: Float get() = if (angle % 180 != 0) height else width
    val uprightHeight: Float get() = if (angle % 180 != 0) width else height
}

data class EditablePage(
    val source: Int, val rotation: Int, val originalRotation: Int,
    val width: Float, val height: Float, val cropX: Float, val cropY: Float,
    val notes: List<PdfNote>
) {
    val turned: Boolean get() = rotation % 180 != 0
    val displayedWidth: Float get() = if (turned) height else width
    val displayedHeight: Float get() = if (turned) width else height

    fun noteAt(text: String, viewX: Float, viewY: Float, id: String = UUID.randomUUID().toString()): PdfNote {
        val (x, y) = when (rotation) {
            90 -> viewY to viewX
            180 -> (1f - viewX) to viewY
            270 -> (1f - viewY) to (1f - viewX)
            else -> viewX to (1f - viewY)
        }
        val textWidth = min(220f, displayedWidth * .86f)
        val textHeight = max(32f, textLayout(text, textWidth, 2f).height / 2f + 14).coerceAtMost(displayedHeight * .90f)
        val noteWidth = if (turned) textHeight else textWidth
        val noteHeight = if (turned) textWidth else textHeight
        val left = (x * width - noteWidth / 2).coerceIn(0f, max(0f, width - noteWidth)) + cropX
        val bottom = (y * height - noteHeight / 2).coerceIn(0f, max(0f, height - noteHeight)) + cropY
        return PdfNote(id, text, left, bottom, noteWidth, noteHeight, rotation)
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

private const val NOTE_PREFIX = "PDFPrinter-"
private const val TEXT_SIZE = 13f
// Absent in text boxes saved by earlier versions, which were always laid out for an unrotated page.
private val noteAngle = COSName.getPDFName("PDFPrinterAngle")

/** A text box added in this app’s editor. */
internal fun PDAnnotation.isTextBox() = annotationName?.startsWith(NOTE_PREFIX) == true

private fun textLayout(text: String, width: Float, scale: Float): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(29, 53, 126)
        textSize = TEXT_SIZE * scale
    }
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, ((width - 12) * scale).roundToInt()))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .build()
}

fun notePreviewBitmap(note: PdfNote): Bitmap {
    val scale = 2f
    val bitmap = Bitmap.createBitmap(max(1, (note.uprightWidth * scale).roundToInt()),
        max(1, (note.uprightHeight * scale).roundToInt()), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(233, 240, 255))
    canvas.translate(6 * scale, 7 * scale)
    textLayout(note.text, note.uprightWidth, scale).draw(canvas)
    return bitmap
}

class PdfEngine(context: Context) {
    private val cache = context.cacheDir
    private val library = DocumentLibrary(context.applicationContext)
    private data class PreviewInfo(val pages: List<EditablePage>, val hasMarkup: Boolean, val hasAnnotations: Boolean, val protected: Boolean)
    private val credentials = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal fun passwordFor(file: File): String? = credentials[previewKey(file)]
    internal fun rememberPassword(file: File, password: String) { credentials[previewKey(file)] = password }
    internal fun forgetPassword(file: File) {
        val prefix = file.path + ":"
        credentials.keys.filter { it.startsWith(prefix) }.forEach { credentials.remove(it) }
        previewInfoCache.remove(previewKey(file))
    }
    internal fun forgetPasswords() { credentials.clear(); previewInfoCache.evictAll() }
    private val previewInfoCache = LruCache<String, PreviewInfo>(5)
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
        else {
            val info = try { previewInfo(file) } catch (_: FileProblem) { null }
            if (info?.protected == true) renderProtected(file, page, maximum, info)
            else previewRenderer(file, info, forOutput = forOutput).use { renderPage(it, page, maximum, info?.pages?.getOrNull(page)) }
        }

    /** The first sheet of a finished print file. What is still an annotation in it was not meant for paper. */
    internal fun printSheet(file: File): Bitmap = openRenderer(file).use { renderPage(it, 0, 1200) }

    fun editorThumbnail(file: File, page: EditablePage): Bitmap =
        previewRenderer(file, previewInfo(file)).use { renderPage(it, page.source, 1600) }

    internal fun ocrThumbnail(file: File, page: Int): Bitmap {
        val info = previewInfo(file)
        return if (info.protected) renderProtected(file, page, 2300, info, showMarkup = false)
        else previewRenderer(file, info, showMarkup = false).use { renderPage(it, page, 2300) }
    }

    private fun renderProtected(file: File, index: Int, maximum: Int, info: PreviewInfo, showMarkup: Boolean = true): Bitmap {
        val edits = info.pages.getOrNull(index)?.takeIf { showMarkup }
        // Files that only restrict changes open without a password on every Android version.
        if (passwordFor(file).isNullOrEmpty() || android.os.Build.VERSION.SDK_INT >= 35) {
            val native = try { previewRenderer(file, info, showMarkup) } catch (_: Exception) { null }
            if (native != null) return native.use { renderPage(it, index, maximum, edits) }
        }
        return load(file).use { pdf -> drawPage(pdf, index, maximum, edits, showMarkup) }
    }

    /** Draws a page of an open document, without a file for Android to read it from. */
    private fun drawPage(pdf: PDDocument, index: Int, maximum: Int, edits: EditablePage?, showMarkup: Boolean = true): Bitmap {
        val source = pdf.getPage(index)
        val page = PdfPageLayout(source)
        val scale = min(3f, maximum.toFloat() / max(page.width, page.height).coerceAtLeast(1f))
        // PDFBox draws every highlight opaque, which hides the words under it. Those are painted here instead.
        val highlights = if (showMarkup) source.markupToPaint(index, page) else emptyList()
        source.annotations = if (showMarkup) source.annotations.filterNot { it.isTextBox() || it.appMarkup() || it.isHighlight() } else emptyList()
        return com.tom_roush.pdfbox.rendering.PDFRenderer(pdf).renderImage(index, scale).also { bitmap ->
            paintMarkup(bitmap, highlights)
            if (edits != null) drawNotePreviews(bitmap, edits)
        }
    }

    /** A page of a form the way the saved copy will show it. */
    internal suspend fun filledPage(file: File, index: Int, fields: Map<String, String>, maximum: Int = 1600): Bitmap {
        if (fields.isEmpty()) return thumbnail(file, index, maximum)
        return load(file).use { pdf ->
            pdf.fillIn(fields)
            val page = pdf.getPage(index)
            val edits = page.editable(index)
            // The contents of a protected file only leave its protection on the screen, never in a temporary file.
            if (pdf.isEncrypted) return@use drawPage(pdf, index, maximum, edits)
            flattenAnnotations(pdf, page, printing = false)
            for (other in pdf.numberOfPages - 1 downTo 0) if (other != index) pdf.removePage(other)
            coroutineContext.ensureActive()
            val folder = library.scratch()
            try {
                val copy = File(folder, "filled-page.pdf")
                pdf.save(copy)
                openRenderer(copy).use { renderPage(it, 0, maximum, edits) }
            } finally { folder.deleteRecursively() }
        }
    }

    private fun previewKey(file: File) = file.path + ":" + file.length() + ":" + file.lastModified()

    private fun previewInfo(file: File): PreviewInfo {
        val key = previewKey(file)
        return previewInfoCache.get(key) ?: load(file).use { document ->
            val pages = document.pages.toList()
            PreviewInfo(pages.mapIndexed { index, page -> page.editable(index) },
                pages.any { page -> page.annotations.any { it.appMarkup() } },
                pages.any { page -> page.annotations.any { it.isDrawn(printing = false) } }, document.isEncrypted).also { previewInfoCache.put(key, it) }
        }
    }

    private fun previewRenderer(file: File, info: PreviewInfo?, showMarkup: Boolean = true, forOutput: Boolean = false): PdfRenderer {
        val password = passwordFor(file)?.takeIf(String::isNotEmpty)
        if (info == null || !(if (showMarkup) info.hasAnnotations else info.hasMarkup)) return openRenderer(file, password)
        return synchronized(markupPreviews) {
            val key = previewKey(file) + ":" + showMarkup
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
                            if (showMarkup) flattenAnnotations(document, page, printing = false)
                            else page.annotations = page.annotations.filterNot { it.appMarkup() }
                        }
                        // The rendering copy of a file with a password gets the same password.
                        if (document.isEncrypted) {
                            if (password == null) document.isAllSecurityToBeRemoved = true else applyPdfPassword(document, password)
                        }
                        document.save(preview)
                    }
                    openRenderer(preview, password).also { markupPreviews.put(key, preview) }
                } catch (failure: Exception) {
                    folder.deleteRecursively()
                    if (forOutput || info.protected) throw failure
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

    suspend fun pdfToImages(file: File, folder: File): List<File> {
        load(file).use { document ->
            if (!document.currentAccessPermission.canExtractContent()) throw FileProblem("This PDF doesn’t allow exporting its pages.")
        }
        val info = previewInfo(file)
        return previewRenderer(file, info, forOutput = true).use { renderer ->
            val width = max(2, renderer.pageCount.toString().length)
            val prefix = cleanName(file.nameWithoutExtension, 150)
            (0 until renderer.pageCount).map { index ->
                coroutineContext.ensureActive()
                val image = renderPage(renderer, index, 2200, info.pages.getOrNull(index))
                val suffix = (index + 1).toString().padStart(width, '0')
                val output = File(folder, "$prefix - page $suffix.jpg")
                try {
                    output.outputStream().use { stream ->
                        if (!image.compress(Bitmap.CompressFormat.JPEG, 89, stream)) throw FileProblem("Couldn’t export this page.")
                    }
                } finally { image.recycle() }
                output
            }
        }
    }

    fun readEdits(file: File): EditSource = load(file).use { document ->
        val permissions = document.currentAccessPermission
        EditSource(document.pages.mapIndexed { index, page -> page.editable(index) },
            permissions.canModifyAnnotations(), permissions.canAssembleDocument())
    }

    suspend fun saveEdit(original: File, pages: List<EditablePage>, output: File): File = load(original).use { document ->
        val source = document.pages.toList()
        if (pages.isEmpty() || pages.any { it.source !in source.indices } ||
            pages.map { it.source }.distinct().size != pages.size) throw FileProblem("Keep at least one valid page.")
        val order = pages.map { it.source }
        val permission = document.currentAccessPermission
        val reorganized = order != source.indices.toList()
        if (reorganized && !permission.canAssembleDocument()) throw FileProblem("This PDF doesn’t allow page changes.")

        pages.forEach { edit ->
            coroutineContext.ensureActive()
            val page = source[edit.source]
            if (edit.rotation != rotation(page.rotation)) {
                if (!permission.canAssembleDocument()) throw FileProblem("This PDF doesn’t allow page changes.")
                page.rotation = edit.rotation
            }
            if (page.editable(edit.source).notes != edit.notes) {
                if (!permission.canModifyAnnotations()) throw FileProblem("This PDF doesn’t allow annotations.")
                val retained = page.annotations.filterNot { it.isTextBox() }
                page.annotations = retained + edit.notes.map { createNote(document, it) }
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
        }
        coroutineContext.ensureActive()
        document.save(output)
        check(output, FileKind.PDF)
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
            val chosenPages = indices.map { index -> document.getPage(index).let { it to it.editable(index).notes } }
            val requiresFlattening = chosenPages.any { it.second.isNotEmpty() || it.first.annotations.any { mark -> mark.isDrawn(printing = true) } }
            if (!document.isEncrypted && !requiresFlattening && indices.size == document.numberOfPages && indices.withIndex().all { it.index == it.value }) {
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
                for ((page, notes) in chosenPages) {
                    coroutineContext.ensureActive()
                    flattenPrintNotes(document, page, notes)
                    flattenAnnotations(document, page, printing = true)
                }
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

    internal fun flattenPrintArtwork(document: PDDocument, page: PDPage) {
        flattenPrintNotes(document, page, page.editable(0).notes)
        flattenAnnotations(document, page, printing = true)
    }

    private fun drawNotePreviews(bitmap: Bitmap, page: EditablePage) {
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (note in page.notes) {
            val area = page.placement(note)
            val cx = area.centerX() * bitmap.width
            val cy = area.centerY() * bitmap.height
            val turn = page.rotation - note.angle
            val w = if (turn % 180 != 0) area.height() * bitmap.height else area.width() * bitmap.width
            val h = if (turn % 180 != 0) area.width() * bitmap.width else area.height() * bitmap.height
            val image = notePreviewBitmap(note)
            try {
                canvas.save()
                canvas.rotate(turn.toFloat(), cx, cy)
                canvas.drawBitmap(image, null, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), paint)
            } finally {
                canvas.restore()
                image.recycle()
            }
        }
    }

    private fun flattenPrintNotes(document: PDDocument, page: PDPage, notes: List<PdfNote>) {
        if (notes.isEmpty()) return
        PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { content ->
            notes.forEach { note ->
                content.drawImage(noteImage(document, note), note.imagePlace(note.left, note.bottom))
            }
        }
        page.annotations = page.annotations.filterNot { it.isTextBox() }
    }

    private fun noteImage(document: PDDocument, note: PdfNote): PDImageXObject {
        val bitmap = notePreviewBitmap(note)
        return try { LosslessFactory.createFromImage(document, bitmap) } finally { bitmap.recycle() }
    }

    /** Turns the picture against the page rotation, so that it reads upright on the rotated page. */
    private fun PdfNote.imagePlace(x: Float, y: Float): Matrix = when (angle) {
        90 -> Matrix(0f, height, -width, 0f, x + width, y)
        180 -> Matrix(-width, 0f, 0f, -height, x + width, y + height)
        270 -> Matrix(0f, -height, width, 0f, x, y + height)
        else -> Matrix(width, 0f, 0f, height, x, y)
    }

    private fun createNote(document: PDDocument, note: PdfNote): PDAnnotationRubberStamp {
        val image = noteImage(document, note)

        val appearance = PDAppearanceStream(document).apply {
            resources = PDResources()
            bBox = PDRectangle(note.width, note.height)
        }
        PDPageContentStream(document, appearance).use { stream ->
            stream.drawImage(image, note.imagePlace(0f, 0f))
        }
        return PDAnnotationRubberStamp().apply {
            annotationName = NOTE_PREFIX + note.id
            contents = note.text
            cosObject.setInt(noteAngle, note.angle)
            rectangle = PDRectangle(note.left, note.bottom, note.width, note.height)
            isPrinted = true
            this.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
        }
    }

    private fun PDPage.editable(index: Int): EditablePage {
        val box = cropBox
        if (!box.width.isFinite() || !box.height.isFinite() || box.width < 1 || box.height < 1) {
            throw FileProblem("This PDF has invalid page dimensions.")
        }
        val notes = annotations.mapNotNull { annotation ->
            val name = annotation.annotationName ?: return@mapNotNull null
            if (!name.startsWith(NOTE_PREFIX)) return@mapNotNull null
            val bounds = annotation.rectangle ?: return@mapNotNull null
            PdfNote(name.removePrefix(NOTE_PREFIX), annotation.contents.orEmpty(),
                bounds.lowerLeftX, bounds.lowerLeftY, bounds.width, bounds.height, rotation(annotation.cosObject.getInt(noteAngle, 0)))
        }
        val normalizedRotation = rotation(rotation)
        return EditablePage(index, normalizedRotation, normalizedRotation, box.width, box.height,
            box.lowerLeftX, box.lowerLeftY, notes)
    }

    internal fun memoryUsage(): MemoryUsageSetting = MemoryUsageSetting.setupMixed(16L * 1024 * 1024).setTempDir(cache)

    internal fun load(file: File, password: String = passwordFor(file).orEmpty()): PDDocument = try {
        PDDocument.load(file, password, memoryUsage())
    } catch (_: InvalidPasswordException) {
        throw PdfPasswordRequired()
    } catch (_: IOException) {
        throw FileProblem("Couldn’t open this PDF. It may be damaged.")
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
        } catch (_: IOException) {
            descriptor.close()
            throw FileProblem("Couldn’t open this PDF. It may be damaged.")
        }
        return renderer
    }

    private fun renderPage(renderer: PdfRenderer, index: Int, maximum: Int, edits: EditablePage? = null): Bitmap =
        renderer.openPage(index).use { page ->
            val scale = min(3f, maximum.toFloat() / max(page.width, page.height).coerceAtLeast(1))
            val bitmap = Bitmap.createBitmap(max(1, (page.width * scale).roundToInt()),
                max(1, (page.height * scale).roundToInt()), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            try {
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (edits != null) drawNotePreviews(bitmap, edits)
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
    } catch (_: IOException) {
        throw FileProblem("Couldn’t read this image. Choose a supported image file.")
    }

    private fun rotation(angle: Int): Int = ((angle % 360 + 360) % 360 / 90) * 90
}
