package com.widgetpreneur.pdfprinter

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class FileKind(val label: String) { PDF("PDF"), IMAGE("Image"), EDITABLE("Editable document") }

data class LibraryFile(val id: String, val file: File, val kind: FileKind) {
    val title: String get() = file.nameWithoutExtension
}

fun fileKind(file: File): FileKind? {
    val extension = file.extension.lowercase(Locale.ROOT)
    return when {
        extension == "pdf" -> FileKind.PDF
        ExportFormat.forFile(file) != null -> FileKind.EDITABLE
        extension in setOf("heic", "heif", "avif") ||
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.startsWith("image/") == true -> FileKind.IMAGE
        else -> null
    }
}

internal const val OLDER_OFFICE = "Older .doc, .xls and .ppt files can’t be read. Save them as .docx, .xlsx or .pptx first."

/** Why a file cannot be used, for example one that came from another app. */
internal fun unreadable(file: File) =
    if (file.extension.lowercase(Locale.ROOT) in setOf("doc", "xls", "ppt")) OLDER_OFFICE else "Choose a PDF, photo, or Office document."

fun cleanName(text: String, bytes: Int = 190): String {
    val clean = text.map { if (it.isISOControl() || it in "/\\:") '-' else it }.joinToString("")
        .trim().trim('.').trim()
    val result = StringBuilder()
    var remaining = bytes
    clean.codePoints().forEachOrdered { point ->
        if (remaining >= 0) {
            val chars = String(Character.toChars(point))
            remaining -= chars.toByteArray().size
            if (remaining >= 0) result.append(chars)
        }
    }
    return result.toString().trimEnd('.', ' ')
}

private const val KEPT_AFTER_DELETING = 30 * 24 * 60 * 60 * 1000L

fun datedName(prefix: String): String =
    "$prefix " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())

class DocumentLibrary(private val context: Context) {
    private val root = File(context.filesDir, "library")
    private val transfers = File(context.cacheDir, "transfers")
    private val drafts = File(context.filesDir, "drafts")
    private val catalog = LibraryCatalog(root)

    private companion object {
        // Model, renderer and test clients can hold different instances for the same app library.
        val lock = Mutex()
    }

    fun scratch(): File = File(transfers, UUID.randomUUID().toString()).apply { makeDirectory() }

    /** Files that belong to unfinished work. Unlike scratch files, Android can’t clear them when storage runs low. */
    fun draftFolder(): File = File(drafts, UUID.randomUUID().toString()).apply { makeDirectory() }

    fun clearOldTransfers(reserved: Set<File> = emptySet()) {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1_000
        listOf(transfers, drafts).flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.lastModified() < cutoff && it !in reserved }.forEach { it.deleteRecursively() }
        root.listFiles()?.filter { it.isDirectory && it.name.startsWith('.') && it.lastModified() < cutoff }
            ?.forEach { it.deleteRecursively() }
    }

    /** The copies that annotated pages are shown from. The one of a deleted file must not stay, and all others are made again when needed. */
    private fun deletePreviews() = transfers.listFiles().orEmpty().filter { File(it, PREVIEW_NAME).exists() }.forEach { it.deleteRecursively() }

    suspend fun files(): List<LibraryFile> = snapshot().files

    suspend fun snapshot(): LibrarySnapshot = lock.withLock {
        val state = catalog.read()
        val all = list()
        val active = all.filter { state.placements[it.id]?.trashedAt == null }
        val deleted = all.filter { state.placements[it.id]?.trashedAt != null }
            .sortedByDescending { state.placements[it.id]?.trashedAt }
        LibrarySnapshot(active, state.folders.sortedBy { it.name.lowercase(Locale.ROOT) }, state.placements, deleted)
    }

    /** True once after the list of folders, favorites and deletions was damaged and had to start empty. */
    suspend fun takeReset(): Boolean = lock.withLock { catalog.takeReset() }

    suspend fun createFolder(name: String, move: Set<String> = emptySet()): LibraryFolder = lock.withLock {
        val state = catalog.read()
        val sanitized = folderName(name, state)
        val folder = LibraryFolder(UUID.randomUUID().toString(), sanitized)
        root.makeDirectory()
        val active = if (move.isEmpty()) emptySet() else list()
            .filter { state.placements[it.id]?.trashedAt == null }.mapTo(hashSetOf()) { it.id }
        if (!active.containsAll(move)) throw FileProblem("Some selected files have moved. Refresh the selection and try again.")
        val assigned = move.associateWith { id -> (state.placements[id] ?: LibraryPlacement()).copy(folderId = folder.id) }
        catalog.write(state.copy(folders = state.folders + folder, placements = state.placements + assigned))
        folder
    }

    suspend fun renameFolder(id: String, name: String) = lock.withLock {
        val state = catalog.read()
        if (state.folders.none { it.id == id }) throw FileProblem("This folder is no longer available.")
        val sanitized = folderName(name, state, id)
        catalog.write(state.copy(folders = state.folders.map { if (it.id == id) it.copy(name = sanitized) else it }))
    }

    suspend fun deleteFolder(id: String) = lock.withLock {
        val state = catalog.read()
        catalog.write(state.copy(folders = state.folders.filterNot { it.id == id },
            placements = state.placements.mapValues { (_, record) ->
                if (record.folderId == id) record.copy(folderId = null) else record
            }))
    }

    suspend fun move(ids: Set<String>, folderId: String?) = updateFiles(ids, false) { state, record ->
        if (folderId != null && state.folders.none { it.id == folderId }) throw FileProblem("This folder is no longer available.")
        record.copy(folderId = folderId)
    }

    suspend fun favorite(ids: Set<String>, enabled: Boolean) = updateFiles(ids, false) { _, record ->
        record.copy(favorite = enabled)
    }

    suspend fun trash(ids: Set<String>) {
        val time = System.currentTimeMillis()
        updateFiles(ids, false) { _, record -> record.copy(trashedAt = time) }
    }

    suspend fun restore(ids: Set<String>) = updateFiles(ids, true) { _, record -> record.copy(trashedAt = null) }

    suspend fun emptyTrash(ids: Set<String>) = lock.withLock {
        val state = catalog.read()
        val selected = list().filter { it.id in ids && state.placements[it.id]?.trashedAt != null }
        // If a deletion fails, surviving files stay in Recently Deleted.
        try { selected.forEach(::removeFile) }
        finally {
            deletePreviews()
            val remaining = list().mapTo(hashSetOf()) { it.id }
            catalog.write(state.copy(placements = state.placements.filterKeys { it in remaining }))
        }
    }

    /** Deletes what has been in Recently Deleted for 30 days. Files from before the app said so have 30 days from [since] on. */
    suspend fun deleteExpired(since: Long, now: Long = System.currentTimeMillis()) {
        val state = snapshot()
        val expired = state.recentlyDeleted.filter { maxOf(state.placement(it.id).trashedAt ?: now, since) < now - KEPT_AFTER_DELETING }
        if (expired.isNotEmpty()) emptyTrash(expired.mapTo(hashSetOf()) { it.id })
    }

    private suspend fun updateFiles(ids: Set<String>, fromTrash: Boolean,
                                    change: (Catalog, LibraryPlacement) -> LibraryPlacement) = lock.withLock {
        if (ids.isEmpty()) return@withLock
        val state = catalog.read()
        val existing = list().mapTo(hashSetOf()) { it.id }
        if (ids.any { id -> id !in existing || (state.placements[id]?.trashedAt != null) != fromTrash }) {
            throw FileProblem("Some selected files have moved. Refresh the selection and try again.")
        }
        val placements = state.placements.toMutableMap()
        for (id in ids) placements[id] = change(state, placements[id] ?: LibraryPlacement())
        catalog.write(state.copy(placements = placements))
    }

    private fun folderName(name: String, catalog: Catalog, except: String? = null): String {
        val clean = cleanName(name, 90).ifEmpty { throw FileProblem("Enter a folder name.") }
        if (catalog.folders.any { it.id != except && it.name.equals(clean, ignoreCase = true) }) {
            throw FileProblem("A folder already has this name.")
        }
        return clean
    }

    suspend fun filesInBatch(id: String): List<LibraryFile> = lock.withLock { listBatch(File(root, id)) }

    suspend fun add(sources: List<File>, batchId: String = UUID.randomUUID().toString(), destinationFolder: String? = null): List<LibraryFile> =
        lock.withLock { store(sources, batchId, LibraryPlacement(folderId = destinationFolder)) }

    /** Keeps files that belong together in a folder of their own. */
    suspend fun addFolder(name: String, sources: List<File>): List<LibraryFile> =
        lock.withLock { store(sources, UUID.randomUUID().toString(), LibraryPlacement(), newFolder = name) }

    /**
     * Keeps a changed copy next to its original. Its name says only what was done last, because a name that grows with
     * each tool is soon cut off. My Files shows the rest.
     */
    suspend fun addCopy(copy: File, original: String?, title: String, change: FileChange): LibraryFile = lock.withLock {
        val known = original?.let { catalog.read().placements[it] } ?: LibraryPlacement()
        val base = known.base ?: title
        store(listOf(copy), UUID.randomUUID().toString(),
            LibraryPlacement(folderId = known.folderId, base = base, changes = (known.changes + change).distinct()),
            cleanName(base, 160) + " " + change.word).single()
    }

    private suspend fun store(sources: List<File>, batchId: String, placement: LibraryPlacement, title: String? = null, newFolder: String? = null): List<LibraryFile> {
        if (sources.isEmpty()) throw FileProblem("Choose at least one file.")
        root.makeDirectory()
        val stage = File(root, ".$batchId")
        val target = File(root, batchId)
        if (target.isDirectory) {
            val committed = listBatch(target)
            if (committed.isEmpty()) throw FileProblem("The previously saved file is no longer in My Files.")
            return committed
        }
        val savedAt = System.currentTimeMillis()
        val state = catalog.read()
        val taken = list().filter { state.placements[it.id]?.trashedAt == null }.mapTo(hashSetOf()) { it.file.name.lowercase(Locale.ROOT) }
        try {
            val added = sources.map { source ->
                coroutineContext.ensureActive()
                val type = fileKind(source) ?: throw FileProblem("Choose a PDF or a supported image.")
                if (!source.isFile) throw FileProblem("A selected file is no longer available.")
                val id = UUID.randomUUID().toString()
                val folder = File(stage, id).apply { makeDirectory() }
                val base = cleanName(title ?: source.nameWithoutExtension).ifEmpty { "Document" }
                val extension = "." + source.extension.lowercase(Locale.ROOT)
                // Two files with one name could not be told apart in a list.
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base + extension else "$base ($it)$extension" }
                    .first { taken.add(it.lowercase(Locale.ROOT)) }
                val copy = File(folder, name)
                copyFile(source, copy)
                copy.setLastModified(savedAt)
                LibraryFile(id, File(File(target, id), name), type)
            }
            coroutineContext.ensureActive()
            val folder = newFolder?.let { wished ->
                val base = cleanName(wished, 80).ifEmpty { "Pictures" }
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }
                    .first { name -> state.folders.none { it.name.equals(name, ignoreCase = true) } }
                LibraryFolder(UUID.randomUUID().toString(), name)
            }
            val place = if (folder == null) placement else placement.copy(folderId = folder.id)
            val folders = state.folders + listOfNotNull(folder)
            if (place != LibraryPlacement()) {
                if (place.folderId != null && folders.none { it.id == place.folderId }) throw FileProblem("This folder is no longer available.")
                catalog.write(state.copy(folders = folders, placements = state.placements + added.associate { it.id to place }))
            }
            if (!stage.renameTo(target)) {
                if (folder != null) catalog.write(state) // Nobody needs an empty folder.
                throw FileProblem("Couldn’t save the files. Check available storage.")
            }
            return added
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    suspend fun rename(id: String, proposed: String) = lock.withLock {
        val item = list().firstOrNull { it.id == id } ?: throw FileProblem("This file is no longer in My Files.")
        val typed = proposed.trim().let { if (it.endsWith("." + item.file.extension, ignoreCase = true)) it.dropLast(item.file.extension.length + 1) else it }
        val base = cleanName(typed).ifEmpty { throw FileProblem("Enter a file name.") }
        val target = File(item.file.parentFile, "$base." + item.file.extension)
        if (item.file.name != target.name && !item.file.renameTo(target)) {
            throw FileProblem("Couldn’t rename this file.")
        }
        val state = catalog.read()
        val known = state.placements[id]
        if (known?.base != null) catalog.write(state.copy(placements = state.placements + (id to known.copy(base = null))))
    }

    /** Puts a [newer] version in the place of [item]. Null when somebody has renamed or deleted it since, and with that made it their own. */
    suspend fun update(item: LibraryFile, newer: File): LibraryFile? = lock.withLock {
        val current = list().firstOrNull { it.id == item.id && it.file == item.file } ?: return@withLock null
        if (catalog.read().placements[item.id]?.trashedAt != null) return@withLock null
        val folder = scratch()
        try {
            val stage = File(folder, current.file.name)
            copyFile(newer, stage)
            if (!stage.renameTo(current.file)) throw FileProblem("Couldn’t save this file.")
        } finally { folder.deleteRecursively() }
        list().first { it.id == item.id }
    }

    suspend fun delete(id: String): Unit = lock.withLock {
        val item = list().firstOrNull { it.id == id } ?: return@withLock
        removeFile(item)
        val state = catalog.read()
        if (id in state.placements) catalog.write(state.copy(placements = state.placements - id))
    }

    private fun removeFile(item: LibraryFile) {
        val folder = item.file.parentFile ?: throw FileProblem("Couldn’t delete this file.")
        if (!folder.deleteRecursively()) throw FileProblem("Couldn’t delete this file.")
        folder.parentFile?.let { if (it.list()?.isEmpty() == true) it.delete() }
    }

    suspend fun importUris(uris: List<Uri>, scratch: File): List<File> {
        if (uris.isEmpty()) throw FileProblem("Choose at least one file.")
        val resolver = context.contentResolver
        return uris.mapIndexed { index, uri ->
            coroutineContext.ensureActive()
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                .orEmpty().substringAfterLast('/').substringAfterLast('\\')
            // "Contract v2.1" has a dot but no file type: only a type this app opens counts as one.
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .takeIf { it.matches(Regex("[a-z0-9]{1,7}")) && fileKind(File("file.$it")) != null }
            val mime = resolver.getType(uri)
            val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            val base = cleanName(if (extension == null) name else name.substringBeforeLast('.')).ifEmpty { "Document " + (index + 1) }
            val folder = File(scratch, index.toString()).apply { makeDirectory() }
            val output = File(folder, base + "." + (extension ?: fromMime ?: "dat"))
            resolver.openInputStream(uri)?.use { input ->
                output.outputStream().use { destination -> copyContents(input, destination) }
            } ?: throw FileProblem("Couldn’t read the selected file.")
            output
        }
    }

    suspend fun exportFile(source: File, destination: Uri) = lock.withLock {
        val resolver = context.contentResolver
        var saved = false
        try {
            source.inputStream().use { input ->
                val output = resolver.openOutputStream(destination, "wt")
                    ?: throw FileProblem("Couldn’t open the selected location.")
                output.use { copyContents(input, it) }
            }
            saved = true
        } finally {
            // The system create picker returns a newly created document.
            if (!saved && DocumentsContract.isDocumentUri(context, destination)) {
                runCatching { DocumentsContract.deleteDocument(resolver, destination) }
            }
        }
    }

    private suspend fun copyFile(source: File, destination: File) {
        source.inputStream().use { input ->
            destination.outputStream().use { output -> copyContents(input, output) }
        }
    }

    private suspend fun copyContents(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
        }
    }

    private fun list(): List<LibraryFile> = root.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith('.') }
        .flatMap(::listBatch)
        .sortedWith(compareByDescending<LibraryFile> { it.file.lastModified() }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.name })

    private fun listBatch(batch: File): List<LibraryFile> =
        batch.listFiles().orEmpty().mapNotNull { folder ->
            val file = folder.listFiles()?.singleOrNull { it.isFile } ?: return@mapNotNull null
            fileKind(file)?.let { LibraryFile(folder.name, file, it) }
        }
}

/** What [PdfEngine] calls the copy of a PDF that it shows pages from. */
internal const val PREVIEW_NAME = "render-preview.pdf"
