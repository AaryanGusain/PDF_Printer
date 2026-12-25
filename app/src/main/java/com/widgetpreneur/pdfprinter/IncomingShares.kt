package com.widgetpreneur.pdfprinter

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal fun Intent.sharedStreams(): List<Uri>? {
    val streams = when (action) {
        Intent.ACTION_VIEW -> listOfNotNull(data)
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return null
    }
    if (streams.isNotEmpty()) return streams.distinct()
    // With shared text, the clip only holds a picture for the share sheet's preview.
    if (action == Intent.ACTION_SEND && type == "text/plain" && hasExtra(Intent.EXTRA_TEXT)) return emptyList()
    return clipData?.let { data -> (0 until data.itemCount).mapNotNull { data.getItemAt(it).uri } }.orEmpty().distinct()
}

internal data class SharedBatch(val directory: File, val files: List<File>) {
    val id: String get() = directory.name
}

internal class IncomingShares(context: Context, private val library: DocumentLibrary, private val engine: PdfEngine) {
    private val root = File(context.filesDir, "incoming-shares")
    private val lock = Mutex()

    /** Shares open in a window. Every share starts another window, and it must leave the files of the others alone. */
    private companion object { val open = java.util.concurrent.ConcurrentHashMap.newKeySet<String>() }
    private val claimed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun claim(id: String): Boolean = open.add(id).also { if (it) claimed.add(id) }

    /** Lets the next window pick up shares this one did not finish. */
    fun release() { open.removeAll(claimed) }

    /** Shares that arrived but were never opened. [reserved] belongs to windows that will open their own again. */
    suspend fun ready(reserved: Set<File> = emptySet()): List<SharedBatch> = lock.withLock {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { directory ->
            if (directory.name in open || directory in reserved) null
            else if (directory.lastModified() < cutoff) {
                directory.deleteRecursively()
                null
            } else if (directory.name.startsWith('.')) null
            else {
                val files = directory.listFiles().orEmpty()
                    .sortedBy { it.name.toIntOrNull() ?: Int.MAX_VALUE }
                    .mapNotNull { it.listFiles()?.singleOrNull { file -> file.isFile } }
                SharedBatch(directory, files).takeIf { files.isNotEmpty() && claim(directory.name) }
            }
        }.sortedBy { it.directory.lastModified() }
    }

    suspend fun stage(uris: List<Uri>): SharedBatch = lock.withLock {
        if (uris.isEmpty() || uris.any { it.scheme != "content" }) {
            throw FileProblem("Share a PDF, photo, or Office document from another app.")
        }
        if (!root.isDirectory && !root.mkdirs()) throw FileProblem("Couldn’t open local storage.")
        val id = UUID.randomUUID().toString()
        val work = File(root, ".$id")
        val ready = File(root, id)
        try {
            val sources = try {
                library.importUris(uris, work)
            } catch (_: SecurityException) {
                throw FileProblem("Can’t access the shared files. Share them again from the original app.")
            } catch (_: FileNotFoundException) {
                throw FileProblem("A shared file is unavailable. Share it again from the original app.")
            }

            val kinds = sources.map { file ->
                val kind = fileKind(file) ?: throw FileProblem("Share a PDF, photo, or Office document.")
                try {
                    engine.check(file, kind)
                    if (sources.size != 1 && kind == FileKind.PDF && engine.pdfAccess(file).protected) {
                        throw FileProblem(sharedProtected(file))
                    }
                } catch (required: PdfPasswordRequired) {
                    if (kind != FileKind.PDF || sources.size != 1) throw FileProblem(sharedProtected(file))
                }
                kind
            }
            if (sources.size > 1 && FileKind.EDITABLE in kinds) throw FileProblem("Open one Office document at a time.")
            if (kinds.distinct().size != 1) throw FileProblem("Share PDFs and images in separate batches.")
            coroutineContext.ensureActive()
            claim(id)
            if (!work.renameTo(ready)) throw FileProblem("Couldn’t prepare the shared files.")
            ready.setLastModified(System.currentTimeMillis())
            SharedBatch(ready, sources.map { File(ready, it.relativeTo(work).path) })
        } finally {
            if (work.exists()) work.deleteRecursively()
        }
    }
}

private fun sharedProtected(file: File) = "“${file.nameWithoutExtension}” is protected. Share protected PDFs one at a time."
