package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
        if (mode.acceptsImages) ActionRow("Photos", "Choose from your photo library", Icons.Rounded.Image,
            tone = ActionTone.AQUA, onClick = photos)
        if (mode == SourceMode.PRINT) {
            ActionRow("Print multiple photos", "Arrange photos on a sheet", Icons.Rounded.Image,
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
    var selection by remember { mutableStateOf<List<LibraryFile>>(emptyList()) }
    val candidates = files.filter { mode.accepts(it.kind) }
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
                            selection = if (number > 0) selection.filterNot { it.id == item.id } else selection + item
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
fun ExportResults(files: List<LibraryFile>, open: (LibraryFile) -> Unit, share: (List<File>) -> Unit) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        val quantity = if (files.size == 1) "1 JPEG" else files.size.toString() + " JPEGs"
        Text("$quantity saved to My Files.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(files, key = { it.id }) { file -> FileRow(file, onOpen = { open(file) }) }
        }
        PrimaryAction("Share images", icon = Icons.Rounded.Share) { share(files.map { it.file }) }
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
    reader: PdfReaderState, reduction: PdfSizeReduction? = null, officeNotes: List<String> = emptyList(), filesOnly: Boolean = false,
    deleteScan: (() -> Unit)? = null,
) {
    val largeText = LocalDensity.current.fontScale >= 1.4f
    var showNotes by remember(document.file) { mutableStateOf(false) }
    val page = rememberPdfPage(reader) { model.rememberPdfPage(document, it) }
    Column(Modifier.fillMaxSize()) {
        if (officeNotes.isNotEmpty()) {
            TextButton(onClick = { showNotes = true }, modifier = Modifier.padding(horizontal = 13.dp)) {
                Text("Review conversion notes")
            }
        }
        reduction?.let {
            val context = LocalContext.current
            val before = Formatter.formatFileSize(context, it.before)
            val after = Formatter.formatFileSize(context, it.after)
            val saved = Formatter.formatFileSize(context, it.before - it.after)
            Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 6.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text("Saved a smaller copy", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text("$before → $after · $saved saved", color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        key(document.file) {
            if (document.kind == FileKind.PDF) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 13.dp)) {
                    val viewportHeight = maxHeight
                    val viewportWidth = maxWidth
                    LazyColumn(Modifier.fillMaxSize(), state = reader.pages,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(document.pages) { index ->
                            val preview = loadPreview(document.file, index) { model.engine.thumbnail(document.file, index) }
                            val image = preview.image
                            // Leave room below the final page so even a short page can align at the top.
                            val minimum = if (index == document.pages - 1) viewportHeight else 0.dp
                            Box(Modifier.heightIn(min = minimum)) {
                                if (image != null) {
                                    val pageHeight = minOf(viewportHeight, viewportWidth * (image.height.toFloat() / image.width))
                                    ZoomablePreview(image, "PDF page " + (index + 1),
                                        Modifier.fillMaxWidth().height(pageHeight)
                                            .background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                        model.engine.thumbnail(document.file, index, maximum = 2800)
                                    }
                                } else {
                                    val placeholderHeight = if (preview.missing) 68.dp else 420.dp
                                    Box(Modifier.fillMaxWidth().height(minOf(placeholderHeight, viewportHeight)),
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

        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val hasPageControls = document.kind == FileKind.PDF && document.pages > 1
            if (hasPageControls) PdfPageControls(document, reader, page, model.engine)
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
            if (documentLabel != null) {
                Text(documentLabel, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
            if (deleteScan != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("Saved to My Files", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = deleteScan) { Text("Delete scan") }
                }
            }
            if (document.id == null) {
                PrimaryAction("Save PDF", icon = Icons.Rounded.Save) { model.saveScan(document) }
            }
            if (largeText) {
                if (!filesOnly) {
                    PreviewAction("Print", Icons.Rounded.Print, Modifier.fillMaxWidth()) { model.print(document) }
                }
                PreviewAction("Share", Icons.Rounded.Share, Modifier.fillMaxWidth()) { share(listOf(document.file)) }
                if (!filesOnly && document.kind == FileKind.PDF && document.id != null) {
                    PreviewAction("Edit", Icons.Rounded.Edit, Modifier.fillMaxWidth()) { model.edit(document) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!filesOnly) {
                        PreviewAction("Print", Icons.Rounded.Print, Modifier.weight(1f)) { model.print(document) }
                    }
                    PreviewAction("Share", Icons.Rounded.Share, Modifier.weight(1f)) { share(listOf(document.file)) }
                    if (!filesOnly && document.kind == FileKind.PDF && document.id != null) {
                        PreviewAction("Edit", Icons.Rounded.Edit, Modifier.weight(1f)) { model.edit(document) }
                    }
                }
            }
        }
    }
    if (showNotes) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showNotes = false },
            title = { Text("Review before printing") },
            text = { Text(officeNotes.joinToString("\n\n")) },
            confirmButton = { TextButton(onClick = { showNotes = false }) { Text("Done") } }
        )
    }
}

@Composable
private fun PreviewAction(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                          modifier: Modifier, action: () -> Unit) {
    OutlinedButton(onClick = action, modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
        Icon(icon, null, Modifier.size(17.dp))
        Spacer(Modifier.size(5.dp))
        Text(text)
    }
}

@Composable
fun PreviewStatus(preview: PreviewBitmap) {
    if (preview.missing) Text("This preview couldn’t be loaded.")
    else CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
}
