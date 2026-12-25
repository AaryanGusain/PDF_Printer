package com.widgetpreneur.pdfprinter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

private enum class FileFilter(val label: String) { ALL("All files"), FAVORITES("Favorites"), TRASH("Recently Deleted") }
private data class NameRequest(val title: String, val label: String, val initial: String, val button: String, val save: (String) -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilesScreen(model: WorkspaceModel, share: (List<File>) -> Unit, saveToFiles: (File) -> Unit,
                         filesOnly: Boolean) {
    var filter by rememberSaveable { mutableStateOf(FileFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var naming by remember { mutableStateOf<NameRequest?>(null) }
    var removingFolder by remember { mutableStateOf<LibraryFolder?>(null) }
    var moving by remember { mutableStateOf<Set<String>?>(null) }
    var deleting by remember { mutableStateOf<Set<String>?>(null) }
    val state = model.libraryState
    val folder = state.folders.firstOrNull { it.id == model.currentFolder }
    val prompt = query.trim()
    val records = when (filter) {
        FileFilter.TRASH -> state.recentlyDeleted
        FileFilter.FAVORITES -> state.files.filter { state.placement(it.id).favorite }
        FileFilter.ALL -> if (prompt.isNotEmpty() && folder == null) state.files
            else state.files.filter { state.placement(it.id).folderId == folder?.id }
    }
    val shown = records.filter { it.file.name.contains(prompt, ignoreCase = true) }
    val folders = if (filter == FileFilter.ALL && folder == null && prompt.isBlank()) state.folders else emptyList()
    val chosen = shown.filter { it.id in selected }
    val chosenIds = chosen.mapTo(linkedSetOf()) { it.id }
    val allFavorite = chosen.isNotEmpty() && chosen.all { state.placement(it.id).favorite }

    fun reset() { selected = emptySet(); selecting = false }
    fun returnToRoot() { query = ""; model.currentFolder = null; reset() }
    fun renameFolder(entry: LibraryFolder) {
        naming = NameRequest("Rename folder", "Folder name", entry.name, "Save") { model.renameFolder(entry, it) }
    }
    fun newFolder(ids: Set<String> = emptySet()) {
        naming = NameRequest("New folder", "Folder name", "", if (ids.isEmpty()) "Create" else "Create and move") {
            model.createFolder(it, ids)
            reset()
        }
    }

    BackHandler(selecting || folder != null || filter != FileFilter.ALL) {
        if (selecting) reset() else { filter = FileFilter.ALL; returnToRoot() }
    }
    // Without a plan nothing can be brought in, so an empty library stays empty and needs no controls.
    val nothingToManage = filesOnly && state.files.isEmpty() && state.recentlyDeleted.isEmpty() && state.folders.isEmpty()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (filesOnly) PlanCard(model.waitingNotice, model::closeSavedFiles)
        if (!nothingToManage) OutlinedTextField(query, { query = it; selected = emptySet() }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Search files") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            shape = RoundedCornerShape(16.dp))
        if (!nothingToManage) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in FileFilter.entries) FilterChip(filter == option, {
                filter = option
                returnToRoot()
            }, { Text(option.label) })
        }
        if (folder != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::returnToRoot) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to folders") }
                Box(Modifier.weight(1f)) { SectionLabel(folder.name) }
                FolderMenu(folder, onRename = { renameFolder(folder) }, onRemove = { removingFolder = folder })
            }
        }
        if (selecting) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(chosen.size.toString() + " selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(enabled = shown.isNotEmpty(), onClick = {
                    selected = if (chosen.size == shown.size) emptySet() else shown.mapTo(linkedSetOf()) { it.id }
                }) { Text(if (chosen.isNotEmpty() && chosen.size == shown.size) "Clear selection" else "Select all") }
                TextButton(onClick = ::reset) { Text("Done") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (filter == FileFilter.TRASH) {
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { model.restoreFiles(chosenIds); reset() }) { Text("Restore") }
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { deleting = chosenIds }) { Text("Delete permanently") }
                } else {
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { moving = chosenIds }) { Text("Move") }
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { model.favoriteFiles(chosenIds, !allFavorite); reset() }) {
                        Text(if (allFavorite) "Unfavorite" else "Favorite")
                    }
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { share(chosen.map { it.file }) }) { Text("Share") }
                    TextButton(enabled = chosen.isNotEmpty(), onClick = { model.trashFiles(chosenIds); reset() }) { Text("Trash") }
                }
            }
        } else if (!nothingToManage) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (filter == FileFilter.ALL && folder == null && (!filesOnly || state.files.isNotEmpty())) TextButton(onClick = { newFolder() }) {
                    Icon(Icons.Rounded.CreateNewFolder, null, Modifier.padding(end = 6.dp))
                    Text("New folder")
                }
                Box(Modifier.weight(1f))
                TextButton(enabled = shown.isNotEmpty(), onClick = { selecting = true }) { Text("Select") }
            }
        }

        if (shown.isEmpty() && folders.isEmpty()) {
            when {
                prompt.isNotEmpty() -> EmptyCard("No matching files", "Try a different name.")
                filter == FileFilter.TRASH -> EmptyCard("Recently Deleted is empty", "Deleted files appear here until you restore or permanently delete them.")
                filter == FileFilter.FAVORITES -> EmptyCard("No favorites yet", "Favorite a file from its actions menu.")
                folder != null -> EmptyCard("This folder is empty", "Import files here or move files from My Files.")
                filesOnly -> EmptyCard("No saved files", "Nothing was saved on this phone yet.")
                else -> EmptyCard("No saved files", "Imported documents and PDFs you create will appear here.")
            }
            if (!filesOnly && filter == FileFilter.ALL && prompt.isEmpty()) TextButton(onClick = model::openLibraryImporter) { Text("Import a file") }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(folders, key = { it.id }) { entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            val count = state.files.count { state.placement(it.id).folderId == entry.id }
                            ActionRow(entry.name, if (count == 1) "1 file" else "$count files", Icons.Rounded.Folder,
                                tone = ActionTone.VIOLET) { reset(); model.currentFolder = entry.id }
                        }
                        FolderMenu(entry, onRename = { renameFolder(entry) }, onRemove = { removingFolder = entry })
                    }
                }
                items(shown, key = { it.id }) { item ->
                    val location = state.placement(item.id)
                    val folderLabel = if (folder == null) state.folders.firstOrNull { it.id == location.folderId }?.name else null
                    val detail = if (filter == FileFilter.TRASH) location.trashedAt?.let {
                        "Deleted " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))
                    } else folderLabel
                    if (selecting) {
                        FileRow(item, previewEngine = model.engine, favorite = location.favorite, selected = item.id in selected, detail = detail,
                            onOpen = { selected = if (item.id in selected) selected - item.id else selected + item.id })
                    } else {
                        FileRow(item, previewEngine = model.engine, favorite = location.favorite, detail = detail,
                            onOpen = { if (filter == FileFilter.TRASH) { selected = setOf(item.id); selecting = true } else model.open(item) }) { close ->
                            if (filter == FileFilter.TRASH) {
                                DropdownMenuItem(text = { Text("Restore") }, onClick = { close(); model.restoreFiles(setOf(item.id)) })
                                DropdownMenuItem(text = { Text("Delete permanently") }, onClick = { close(); deleting = setOf(item.id) })
                            } else {
                                if (!filesOnly) {
                                    DropdownMenuItem(text = { Text("Print") }, onClick = {
                                        close()
                                        model.useSaved(listOf(item), SourceMode.PRINT)
                                    })
                                    if (item.kind == FileKind.EDITABLE) DropdownMenuItem(text = { Text("Convert to PDF") }, onClick = {
                                        close()
                                        model.useSaved(listOf(item), SourceMode.OFFICE_TO_PDF)
                                    })
                                }
                                DropdownMenuItem(text = { Text(if (location.favorite) "Remove from favorites" else "Add to favorites") },
                                    onClick = { close(); model.favoriteFiles(setOf(item.id), !location.favorite) })
                                DropdownMenuItem(text = { Text("Move to folder") }, onClick = { close(); moving = setOf(item.id) })
                                DropdownMenuItem(text = { Text("Rename") }, onClick = {
                                    close()
                                    naming = NameRequest("Rename file", "File name", item.title, "Save") { model.rename(item, it) }
                                })
                                DropdownMenuItem(text = { Text("Share") }, onClick = { close(); share(listOf(item.file)) })
                                DropdownMenuItem(text = { Text("Save to Files") }, onClick = { close(); saveToFiles(item.file) })
                                DropdownMenuItem(text = { Text("Move to Recently Deleted") }, onClick = {
                                    close(); model.trashFiles(setOf(item.id))
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    naming?.let { request ->
        NameDialog(request.title, request.label, request.initial, request.button, close = { naming = null }, save = request.save)
    }
    removingFolder?.let { entry ->
        AppDialog("Remove folder?", { removingFolder = null },
            confirmButton = { TextButton(onClick = { model.removeFolder(entry); removingFolder = null }) { Text("Remove folder") } },
            dismissButton = { TextButton(onClick = { removingFolder = null }) { Text("Cancel") } }) {
            Text("Files in “" + entry.name + "” will move to My Files.")
        }
    }
    moving?.let { ids ->
        AppDialog("Move to folder", { moving = null }, scrolls = false,
            confirmButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } }) {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                item {
                    ActionRow("My Files root", "Keep these files outside folders", Icons.Rounded.Folder) {
                        model.moveFiles(ids, null); reset(); moving = null
                    }
                }
                items(state.folders, key = { it.id }) { entry ->
                    ActionRow(entry.name, "Move selected files here", Icons.Rounded.Folder, tone = ActionTone.VIOLET) {
                        model.moveFiles(ids, entry.id); reset(); moving = null
                    }
                }
                item { TextButton(onClick = { moving = null; newFolder(ids) }) { Text("Create folder and move") } }
            }
        }
    }
    deleting?.let { ids ->
        val quantity = if (ids.size == 1) "1 file" else ids.size.toString() + " files"
        AppDialog("Permanently delete $quantity?", { deleting = null },
            confirmButton = { TextButton(onClick = {
                model.permanentlyDeleteFiles(ids); deleting = null; reset()
            }) { Text("Delete permanently", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }) {
            Text("These files will be removed from this app and can’t be restored.")
        }
    }
}

/** Tells people without a plan why the tools are not here, and what is left for them. */
@Composable
private fun PlanCard(waiting: String?, seePlans: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer) {
            if (waiting != null) Text(waiting, fontWeight = FontWeight.SemiBold)
            Text("The tools need a plan. Files you saved earlier stay here. You can read, share, and save them at any time.",
                style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = seePlans, modifier = Modifier.heightIn(min = 48.dp)) { Text("See plans") }
    }
}

@Composable
private fun FolderMenu(folder: LibraryFolder, onRename: () -> Unit, onRemove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Rounded.MoreVert, "Actions for folder " + folder.name) }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem(text = { Text("Rename folder") }, onClick = { expanded = false; onRename() })
            DropdownMenuItem(text = { Text("Remove folder") }, onClick = { expanded = false; onRemove() })
        }
    }
}
