package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SourceScreen(mode: SourceMode, saved: () -> Unit, browse: () -> Unit, photos: () -> Unit,
                 scan: () -> Unit, setup: () -> Unit, history: () -> Unit, printPhotos: () -> Unit, printText: () -> Unit,
                 printLabels: () -> Unit, printWeb: () -> Unit, startPrintJob: () -> Unit) {
    FlowColumn {
        Text(mode.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (mode == SourceMode.PRINT) ActionRow("Build a print job", "Add files, scan, sign, and arrange pages",
            Icons.Rounded.Print, tone = ActionTone.INDIGO, onClick = startPrintJob)
        ActionRow("My Files", "Choose a saved file", Icons.Rounded.Folder, tone = ActionTone.VIOLET, onClick = saved)
        ActionRow("Browse Files", "Open the Android file picker", Icons.Rounded.FolderOpen,
            tone = ActionTone.APRICOT, onClick = browse)
        if (mode.accepts(FileKind.EDITABLE)) Text(OLDER_OFFICE, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
        if (mode.acceptsImages) ActionRow("Photos", "Choose from your photo library", Icons.Rounded.Image,
            tone = ActionTone.AQUA, onClick = photos)
        if (mode == SourceMode.PRINT) {
            ActionRow(SourceMode.PRINT_PHOTOS.title, "Arrange photos on a sheet", Icons.Rounded.Image,
                tone = ActionTone.APRICOT, onClick = printPhotos)
            ActionRow("Scan to Print", "Capture a paper document", Icons.Rounded.DocumentScanner,
                tone = ActionTone.INDIGO, onClick = scan)
            ActionRow("Text or email", "Paste or share the text to print", Icons.Rounded.Description,
                tone = ActionTone.ROSE, onClick = printText)
            ActionRow("Labels", "Make a sheet of address or product labels", Icons.Rounded.Description,
                tone = ActionTone.AQUA, onClick = printLabels)
            ActionRow("Web page", "Open a page to print or save as PDF", Icons.Rounded.Article,
                tone = ActionTone.VIOLET, onClick = printWeb)
            Spacer(Modifier.height(5.dp))
            ActionRow("Set Up Printer", "Find printers or manage services", Icons.Rounded.Print,
                tone = ActionTone.MINT, onClick = setup)
            ActionRow("Print History", "See previous jobs and reprint", Icons.Rounded.History,
                tone = ActionTone.VIOLET, onClick = history)
        }
    }
}

@Composable
fun SavedSourceScreen(mode: SourceMode, files: List<LibraryFile>, onChoose: (List<LibraryFile>) -> Unit) {
    var picked by rememberPicked()
    val candidates = files.filter { mode.accepts(it.kind) }
    val selection = picked.mapNotNull { id -> candidates.firstOrNull { it.id == id } }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
        if (candidates.isEmpty()) {
            EmptyCard("No matching files", "Go back to choose from your device.")
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(candidates, key = { it.id }) { item ->
                    val number = selection.indexOf(item) + 1
                    val unit = if (mode == SourceMode.MERGE || mode == SourceMode.PRINT_JOB_FILES) "file" else "image"
                    val subtitle = item.kind.label + if (number > 0) " · Selected as $unit $number" else ""
                    val pdf = item.kind == FileKind.PDF
                    ActionRow(item.file.name, subtitle,
                        if (number > 0) Icons.Rounded.CheckCircle
                        else if (pdf) Icons.Rounded.Description else Icons.Rounded.Image,
                        tone = if (number > 0 || !pdf) ActionTone.MINT else ActionTone.ROSE,
                    ) {
                        if (mode.multiple) {
                            picked = if (number > 0) picked - item.id else picked + item.id
                        } else onChoose(listOf(item))
                    }
                }
            }
            if (mode.multiple) {
                val cta = when (mode) {
                    SourceMode.MERGE -> "Add selected PDFs"
                    SourceMode.PRINT_JOB_FILES -> "Add selected files"
                    SourceMode.PRINT_PHOTOS -> "Prepare print"
                    else -> "Review page order"
                }
                PrimaryAction(cta, enabled = selection.isNotEmpty(), modifier = Modifier.padding(top = 8.dp)) {
                    onChoose(selection)
                }
            }
        }
    }
}

@Composable
fun ScanScreen(starting: Boolean, diagnostic: String?, scan: () -> Unit, photos: (SourceMode) -> Unit,
               browse: (SourceMode) -> Unit) {
    FlowColumn {
        IconBox(Icons.Rounded.DocumentScanner, 57.dp, ActionTone.INDIGO)
        SectionLabel("Scan a document")
        Text(diagnostic ?: "Capture one or more pages and save them as a single PDF.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (starting) {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(21.dp), strokeWidth = 2.dp)
                Text("Opening camera…")
            }
        } else {
            PrimaryAction("Open camera", icon = Icons.Rounded.CameraAlt, onClick = scan)
        }
        ActionRow("Choose photos", "Create a PDF from your photo library", Icons.Rounded.Image, tone = ActionTone.AQUA) {
            photos(SourceMode.SCAN_PHOTOS)
        }
        ActionRow("Browse images", "Open images from Files", Icons.Rounded.FolderOpen, tone = ActionTone.APRICOT) {
            browse(SourceMode.SCAN_PHOTOS)
        }
    }
}

@Composable
fun ExportResults(files: List<LibraryFile>, folder: String?, open: (LibraryFile) -> Unit, share: (List<File>) -> Unit, toGallery: (List<LibraryFile>) -> Unit) {
    // Everything scrolls with the pictures, so that the buttons stay on top of a long list and leave it room sideways.
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentPadding = PaddingValues(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item("saved") {
            val quantity = if (files.size == 1) "1 JPEG" else files.size.toString() + " JPEGs"
            Text("$quantity saved to My Files" + if (folder == null) "." else ", in the folder “$folder”.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item("share") { PrimaryAction("Share images", icon = Icons.Rounded.Share) { share(files.map { it.file }) } }
        // Before Android 10 an app needs access to all pictures of the phone for this.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) item("gallery") {
            ActionRow("Save to gallery", "See them next to your photos", Icons.Rounded.PhotoLibrary, tone = ActionTone.MINT) { toGallery(files) }
        }
        items(files, key = { it.id }) { file -> FileRow(file, onOpen = { open(file) }) }
    }
}

data class PreviewBitmap(val image: Bitmap? = null, val missing: Boolean = false)

@Composable
fun loadPreview(vararg keys: Any?, dispatcher: CoroutineDispatcher = Dispatchers.IO, render: () -> Bitmap): PreviewBitmap {
    val result by produceState(PreviewBitmap(), keys = keys) {
        value = PreviewBitmap()
        value = try {
            PreviewBitmap(withContext(dispatcher) { render() })
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            PreviewBitmap(missing = true)
        }
    }
    return result
}

@Composable
fun DocumentScreen(
    document: OpenDocument, model: WorkspaceModel, share: (List<File>) -> Unit,
    reader: PdfReaderState, officeNotes: List<String> = emptyList(), filesOnly: Boolean = false, saved: @Composable () -> Unit = {},
) {
    val largeText = LocalDensity.current.fontScale >= 1.4f
    var showNotes by rememberSaveable(document.file) { mutableStateOf(false) }
    val page = rememberPdfPage(reader) { model.rememberPdfPage(document, it) }
    // The pages say it if the file can’t be read.
    val targets by produceState(emptyMap<Int, List<PageTarget>>(), document.file) {
        if (document.kind == FileKind.PDF) value = withContext(Dispatchers.IO) { runCatching { model.engine.targets(document.file) } }.getOrDefault(emptyMap())
    }
    /** The page and the place in its list. */
    var opened by rememberSaveable(document.file) { mutableStateOf<IntArray?>(null) }
    // Upright, a page is seen as a whole. Sideways that would make it tiny, so it fills the width there.
    val sideways = LocalWindowInfo.current.containerSize.run { width > height }
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val half = maxHeight / 2
            Column(Modifier.fillMaxSize()) {
                // At least half of the room stays for the pages, also with large text.
                Column(Modifier.heightIn(max = half).verticalScroll(rememberScrollState())) {
                    saved()
                    if (officeNotes.isNotEmpty()) {
                        TextButton(onClick = { showNotes = true }, modifier = Modifier.padding(horizontal = 13.dp)) {
                            Text("Review conversion notes")
                        }
                    }
                }
                key(document.file) {
                    if (document.kind == FileKind.PDF) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 13.dp)) {
                            val viewportHeight = maxHeight
                            val viewportWidth = maxWidth
                            fun pageHeight(index: Int): Dp = (viewportWidth / reader.shape(index)).let { if (sideways) it else minOf(it, viewportHeight) }
                            // Leave room below the final page so even a short page can align at the top.
                            fun minimum(index: Int) = if (index == document.pages - 1) viewportHeight else 0.dp
                            val density = LocalDensity.current
                            val openHeight = with(density) { maxOf(pageHeight(reader.page), minimum(reader.page)).roundToPx() }
                            LaunchedEffect(reader, reader.page, viewportWidth, openHeight) {
                                reader.keepPlace(viewportWidth, openHeight, with(density) { viewportHeight.roundToPx() })
                            }
                            LazyColumn(Modifier.fillMaxSize(), state = reader.pages,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(document.pages) { index ->
                                    val preview = loadPreview(document.file, index, sideways) {
                                        model.engine.thumbnail(document.file, index, maximum = if (sideways) 2800 else 1600)
                                    }
                                    val image = preview.image
                                    LaunchedEffect(image) { if (image != null) reader.learn(index, image) }
                                    Box(Modifier.heightIn(min = minimum(index))) {
                                        if (image != null) {
                                            ZoomablePreview(image, "PDF page " + (index + 1),
                                                Modifier.fillMaxWidth().height(pageHeight(index))
                                                    .background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                marks = reader.found?.takeIf { it.page == index }?.boxes.orEmpty(), onTap = { reader.found = null },
                                                targets = targets[index].orEmpty(), onTarget = {
                                                    if (it is PageTarget.Jump) reader.requestedPage = it.page
                                                    else opened = intArrayOf(index, targets.getValue(index).indexOf(it))
                                                }) {
                                                model.engine.thumbnail(document.file, index, maximum = 2800)
                                            }
                                        } else {
                                            Box(Modifier.fillMaxWidth().height(if (preview.missing) minOf(68.dp, viewportHeight) else pageHeight(index)),
                                                contentAlignment = Alignment.Center) { PreviewStatus(preview) }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val preview = loadPreview(document.file) { model.engine.thumbnail(document.file) }
                        Box(Modifier.weight(1f).fillMaxWidth().padding(14.dp), contentAlignment = Alignment.Center) {
                            val image = preview.image
                            if (image != null) ZoomablePreview(image, "Image preview", Modifier.fillMaxSize()) {
                                model.engine.thumbnail(document.file, maximum = 2800)
                            } else PreviewStatus(preview)
                        }
                    }
                }
            }
        }

        val hasPageControls = document.kind == FileKind.PDF && document.pages > 1
        val protection = when {
            document.security == null -> null
            model.engine.passwordFor(document.file).isNullOrEmpty() -> "Protected by its owner"
            else -> "Password protected"
        }
        val documentLabel = when {
            document.kind == FileKind.IMAGE -> "Image"
            !hasPageControls && protection != null -> "1 page · $protection"
            !hasPageControls -> "1 page"
            else -> protection
        }
        val label = @Composable {
            if (documentLabel != null) {
                Text(documentLabel, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
        fun refused(use: PdfUse) = document.security?.refusal(use) != null
        val actions = buildList {
            if (!filesOnly) add(PageAction("Print", Icons.Rounded.Print, document.security?.printRefusal != null) { model.print(document) })
            add(PageAction("Share", Icons.Rounded.Share) { share(listOf(document.file)) })
            if (!filesOnly && document.kind == FileKind.PDF && document.id != null) {
                add(PageAction("Edit", Icons.Rounded.Edit, refused(PdfUse.EDIT)) { model.edit(document) })
                add(PageAction("Mark up", Icons.Rounded.BorderColor, refused(PdfUse.MARKUP)) { model.markup(document) })
                add(PageAction(SourceMode.FILL.title, Icons.Rounded.Draw, refused(PdfUse.FILL)) { model.fill(document) })
            }
        }
        val bar = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
        if (lowWindow()) {
            // Everything in one row, as long as the text is not too large for that.
            FlowRow(bar.padding(horizontal = 13.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                itemVerticalAlignment = Alignment.CenterVertically) {
                if (hasPageControls) PdfPageControls(document, reader, page, model.engine)
                label()
                if (document.id == null) Button({ model.saveScan(document) }) { Text("Save PDF") }
                for (action in actions) PreviewAction(action, Modifier)
            }
        } else Column(bar.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (hasPageControls) PdfPageControls(document, reader, page, model.engine, Modifier.fillMaxWidth())
            label()
            if (document.id == null) {
                PrimaryAction("Save PDF", icon = Icons.Rounded.Save) { model.saveScan(document) }
            }
            if (actions.size > 3) StackedActions(actions)
            else if (largeText) for (action in actions) PreviewAction(action, Modifier.fillMaxWidth())
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (action in actions) PreviewAction(action, Modifier.weight(1f)) }
        }
    }
    opened?.let { (page, place) -> targets[page]?.getOrNull(place) }?.let { target -> TargetDialog(target, model) { opened = null } }
    if (showNotes) {
        AppDialog("Review before printing", { showNotes = false },
            confirmButton = { TextButton(onClick = { showNotes = false }) { Text("Done") } }) { Text(officeNotes.joinToString("\n\n")) }
    }
}

@Composable
private fun TargetDialog(target: PageTarget, model: WorkspaceModel, close: () -> Unit) {
    when (target) {
        is PageTarget.Link -> {
            val uriHandler = LocalUriHandler.current
            AppDialog(target.question, close, dismissButton = { TextButton(close) { Text("Cancel") } }, confirmButton = {
                TextButton({
                    close()
                    runCatching { uriHandler.openUri(target.address) }.onFailure { model.error = "No app could open this link." }
                }) { Text("Open") }
            }) { SelectionContainer { Text(target.shown) } }
        }
        is PageTarget.Comment -> AppDialog("Comment", close, confirmButton = { TextButton(close) { Text("Done") } }) {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    target.said.forEach { remark ->
                        Column {
                            if (remark.author != null) Text(remark.author, style = MaterialTheme.typography.labelLarge)
                            Text(remark.text)
                        }
                    }
                }
            }
        }
        is PageTarget.Jump -> Unit
    }
}

private class PageAction(val name: String, val icon: ImageVector, val refused: Boolean = false, val start: () -> Unit)

@Composable
private fun PreviewAction(action: PageAction, modifier: Modifier) {
    OutlinedButton(onClick = action.start, modifier = modifier.refused(action.refused), contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(action.icon, null, Modifier.size(17.dp))
        Spacer(Modifier.size(5.dp))
        Text(action.name)
    }
}

/** Many tools side by side, each with its picture above its name. They share two rows where the names don’t fit into one. */
@Composable
private fun StackedActions(actions: List<PageAction>) {
    BoxWithConstraints {
        val words = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp)
        val gap = 6.dp
        val widest = with(LocalDensity.current) { actions.maxOf { words.measure(it.name, style, softWrap = false, maxLines = 1).size.width }.toDp() } + 6.dp
        val inRow = if ((maxWidth - gap * (actions.size - 1)) / actions.size >= widest) actions.size else (actions.size + 1) / 2
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in actions.chunked(inRow)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (action in row) OutlinedButton(onClick = action.start, modifier = Modifier.weight(1f).heightIn(min = 52.dp).refused(action.refused),
                    shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(action.icon, null, Modifier.size(20.dp))
                        Text(action.name, style = style, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
fun PreviewStatus(preview: PreviewBitmap) {
    if (preview.missing) Text("This preview couldn’t be loaded.")
    else CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
}
