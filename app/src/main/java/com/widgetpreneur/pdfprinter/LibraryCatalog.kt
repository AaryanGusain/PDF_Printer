package com.widgetpreneur.pdfprinter

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

data class LibraryFolder(val id: String, val name: String)
/** What a tool did to a copy. [word] ends its name. */
enum class FileChange(val word: String) {
    EDITED("Edited"), MARKED_UP("Marked Up"), FILLED("Filled"), PROTECTED("Protected"), REDACTED("Redacted"),
    SEARCHABLE("Searchable"), COMPRESSED("Compressed"), EXTRACTED("Extracted")
}
data class LibraryPlacement(
    val folderId: String? = null, val favorite: Boolean = false, val trashedAt: Long? = null,
    /** The name of a copy without the word that its tool added. Null once people have named it themselves. */
    val base: String? = null,
    /** Everything that was done since the original, in this order. */
    val changes: List<FileChange> = emptyList(),
) {
    val changeLabel: String? get() = changes.joinToString(", ") { it.word.lowercase() }.replaceFirstChar(Char::uppercase).ifEmpty { null }
}
data class LibrarySnapshot(
    val files: List<LibraryFile> = emptyList(),
    val folders: List<LibraryFolder> = emptyList(),
    val placements: Map<String, LibraryPlacement> = emptyMap(),
    val recentlyDeleted: List<LibraryFile> = emptyList(),
) {
    fun placement(id: String): LibraryPlacement = placements[id] ?: LibraryPlacement()
}

internal data class Catalog(
    val folders: List<LibraryFolder> = emptyList(),
    val placements: Map<String, LibraryPlacement> = emptyMap(),
)

internal class LibraryCatalog(root: File) {
    private val file = AtomicFile(File(root, ".catalog.json"))

    fun read(): Catalog {
        val data = try { file.readFully().toString(Charsets.UTF_8) }
        catch (_: FileNotFoundException) {
            if (file.baseFile.exists()) throw FileProblem("Couldn’t read My Files information.")
            return Catalog()
        }
        return try {
            val root = JSONObject(data)
            val folders = root.getJSONArray("folders")
            val records = root.getJSONObject("files")
            Catalog(List(folders.length()) { i ->
                val row = folders.getJSONObject(i)
                LibraryFolder(row.getString("id"), row.getString("name"))
            }, buildMap {
                for (id in records.keys()) {
                    val record = records.getJSONObject(id)
                    put(id, LibraryPlacement(record.optString("folder").takeIf(String::isNotEmpty),
                        record.optBoolean("favorite"), record.optLong("trashed").takeIf { it > 0 },
                        record.optString("base").takeIf(String::isNotEmpty),
                        record.optString("changes").split(',').mapNotNull { name -> FileChange.entries.firstOrNull { it.name == name } }))
                }
            })
        } catch (_: org.json.JSONException) {
            throw FileProblem("Couldn’t read My Files information.")
        }
    }

    fun write(catalog: Catalog) {
        val folders = JSONArray()
        for (folder in catalog.folders) folders.put(JSONObject().put("id", folder.id).put("name", folder.name))
        val placements = JSONObject()
        for ((id, record) in catalog.placements) {
            if (record == LibraryPlacement()) continue
            placements.put(id, JSONObject().put("folder", record.folderId).put("favorite", record.favorite)
                .put("trashed", record.trashedAt).put("base", record.base)
                .put("changes", record.changes.joinToString(",") { it.name }.ifEmpty { null }))
        }
        val bytes = JSONObject().put("folders", folders).put("files", placements).toString().toByteArray()
        val stream = try { file.startWrite() }
        catch (_: IOException) { throw FileProblem("Couldn’t save My Files information. Check available storage.") }
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (_: IOException) {
            file.failWrite(stream)
            throw FileProblem("Couldn’t save My Files information. Check available storage.")
        }
    }
}
