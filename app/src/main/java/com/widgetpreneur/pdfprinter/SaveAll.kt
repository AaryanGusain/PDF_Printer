package com.widgetpreneur.pdfprinter

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

/** What a file is called when it is handed to another app. */
internal fun mimeType(file: File): String = ExportFormat.forFile(file)?.mime
    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"

/**
 * Copies everything in My Files into a new folder called [name] inside [place], sorted into the same folders. Either all of it
 * is there afterwards or nothing, so that nobody relies on half a copy.
 */
internal suspend fun ContentResolver.saveAll(library: LibrarySnapshot, place: Uri, name: String, progress: (Int, Int) -> Unit): Int {
    fun create(parent: Uri, type: String, title: String) = DocumentsContract.createDocument(this, parent, type, title)
        ?: throw FileProblem("Couldn’t save to this folder. Choose another one.")
    fun directory(parent: Uri, title: String) = create(parent, DocumentsContract.Document.MIME_TYPE_DIR, title)

    val target = try {
        directory(DocumentsContract.buildDocumentUriUsingTree(place, DocumentsContract.getTreeDocumentId(place)), name)
    } catch (failure: Exception) { throw failure.asProblem("Couldn’t save to this folder. Choose another one.") }
    try {
        val folders = mutableMapOf<String, Uri>()
        library.files.forEachIndexed { index, item ->
            coroutineContext.ensureActive()
            progress(index + 1, library.files.size)
            val folder = library.folders.firstOrNull { it.id == library.placement(item.id).folderId }
            val parent = if (folder == null) target else folders.getOrPut(folder.id) { directory(target, cleanName(folder.name)) }
            val copy = create(parent, mimeType(item.file), item.file.name)
            (openOutputStream(copy, "w") ?: throw FileProblem("Couldn’t save to this folder. Choose another one.")).use { output ->
                item.file.inputStream().use { it.copyTo(output) }
            }
        }
        return library.files.size
    } catch (failure: Throwable) {
        try { DocumentsContract.deleteDocument(this, target) } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
        throw failure
    }
}
