package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrintPacketScreen(setup: PrintSetup, packet: PrintPacket, model: WorkspaceModel,
                               scan: () -> Unit, saved: () -> Unit, browse: () -> Unit, photos: () -> Unit) {
    var showAdd by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var editingOrder by rememberSaveable { mutableStateOf(false) }
    val signature = packet.pendingSignature
    var focusedPage by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetIndex by rememberSaveable { mutableIntStateOf(0) }
    val pages = packet.pages
    val settings = setup.options
    val range = remember(setup.range, pages.size) { runCatching { parsePrintRange(setup.range, pages.size) } }
    val selected = range.getOrDefault(emptyList())
    val sheets = remember(selected, settings.perSheet) { selected.chunked(settings.perSheet) }
    val sheet = sheetIndex.coerceIn(0, sheets.lastIndex.coerceAtLeast(0))
    val sheetPages = sheets.getOrNull(sheet).orEmpty()
    val editing = editingOrder || signature != null
    val pageIndex = pages.indexOfFirst { it.id.toString() == focusedPage }.takeIf { editing && it >= 0 }
        ?: sheetPages.firstOrNull() ?: 0
    val page = pages.getOrNull(pageIndex)
    val content = remember(pages, sheetPages) { sheetPages.map(pages::get) }
    val preview = if (!editing && content.isNotEmpty()) key(content, settings) {
        val result by produceState(PreviewBitmap()) {
            delay(150)
            value = try { PreviewBitmap(model.printPreview(setup, settings, sheetPages, content)) }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { PreviewBitmap(missing = true) }
        }
        result
    } else PreviewBitmap()

    fun focus(index: Int) { focusedPage = pages.getOrNull(index)?.id?.toString() }
    fun showSheetForPage() {
        val next = sheets.indexOfFirst { pageIndex in it }
        if (next >= 0) sheetIndex = next
    }
    fun placeSignature(x: Float, y: Float) {
        val ink = packet.pendingSignature ?: return
        val target = page ?: return
        packet.sign(target, FillMark(target.sourcePage, x, y, .27f, ink, "Signature"))
        packet.pendingSignature = null
        showSheetForPage()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val previewHeight = (maxHeight * .52f).coerceIn(200.dp, 530.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(setup.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box {
                    TextButton(onClick = { showAdd = true }) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Text("Add files")
                    }
                    DropdownMenu(showAdd, onDismissRequest = { showAdd = false }) {
                        DropdownMenuItem(text = { Text("Browse Files") }, onClick = { showAdd = false; browse() })
                        DropdownMenuItem(text = { Text("My Files") }, onClick = { showAdd = false; saved() })
                        DropdownMenuItem(text = { Text("Choose photos") }, onClick = { showAdd = false; photos() })
                    }
                }
                TextButton(onClick = scan, enabled = !model.scannerStarting) {
                    Icon(Icons.Rounded.DocumentScanner, null, Modifier.size(18.dp)); Text("Scan")
                }
                TextButton(enabled = page != null, onClick = { focus(pageIndex); packet.signatureDraft = SignatureDraft() }) {
                    Icon(Icons.Rounded.Draw, null, Modifier.size(18.dp)); Text("Sign")
                }
                TextButton(enabled = page != null && signature == null, onClick = {
                    focus(pageIndex)
                    editingOrder = !editingOrder
                    if (!editingOrder) showSheetForPage()
                }) {
                    Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp)); Text(if (editingOrder) "Done" else "Reorder")
                }
            }
            if (model.scannerStarting) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.scannerMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

            if (pages.isEmpty()) {
                EmptyCard("Add pages to print", "Scan paper or add files and photos to start a print job.")
            } else {
                val count = if (editing) pages.size else sheets.size
                val position = if (editing) pageIndex else sheet
                val unit = if (editing) "page" else "print sheet"
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (editing) "Page ${pageIndex + 1} of ${pages.size}" else "Print preview", fontWeight = FontWeight.SemiBold)
                        val detail = if (editing) page?.let { "${it.file.nameWithoutExtension} · Page ${it.sourcePage + 1}" }.orEmpty()
                            else if (range.isFailure) "Check the selected range"
                            else "${selected.size} ${if (selected.size == 1) "page" else "pages"} · " +
                                "${sheets.size} ${if (sheets.size == 1) "sheet" else "sheets"}"
                        Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (count > 1) {
                        IconButton(enabled = position > 0, onClick = { if (editing) focus(position - 1) else sheetIndex = position - 1 }) {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous $unit")
                        }
                        if (!editing) Text("${sheet + 1}/$count", style = MaterialTheme.typography.labelMedium)
                        IconButton(enabled = position + 1 < count, onClick = { if (editing) focus(position + 1) else sheetIndex = position + 1 }) {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next $unit")
                        }
                    }
                }
                if (signature != null) Text("Tap the page to place your signature.", color = MaterialTheme.colorScheme.primary)
                Box(Modifier.fillMaxWidth().height(previewHeight).clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        editing && page != null -> PrintPacketPagePreview(page, model, signature != null, ::placeSignature)
                        preview.image != null -> FittedPdfPage(preview.image,
                            if (sheet == 0) "First print sheet" else "Print sheet ${sheet + 1}") {}
                        content.isEmpty() -> Text("Enter a valid page range in Print options.")
                        else -> PreviewStatus(preview)
                    }
                }
                if (signature != null) TextButton(onClick = { packet.pendingSignature = null }) { Text("Cancel placement") }
                if (editingOrder && signature == null && page != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = pageIndex > 0, onClick = { focus(pageIndex); packet.move(pageIndex, -1) }) {
                            Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(18.dp)); Text("Move earlier")
                        }
                        TextButton(enabled = pageIndex < pages.lastIndex, onClick = { focus(pageIndex); packet.move(pageIndex, 1) }) {
                            Icon(Icons.Rounded.ArrowDownward, null, Modifier.size(18.dp)); Text("Move later")
                        }
                        if (page.signature != null) TextButton(onClick = { packet.sign(page, null) }) { Text("Remove signature") }
                        TextButton(onClick = {
                            focusedPage = pages.getOrNull(pageIndex + 1)?.id?.toString() ?: pages.getOrNull(pageIndex - 1)?.id?.toString()
                            packet.remove(page)
                            if (pages.size == 1) editingOrder = false
                        }) { Text("Remove page") }
                    }
                }
            }
            if (!editing && pages.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showOptions = true }) { Text("Print options") }
                    OutlinedButton(enabled = preview.image != null, onClick = { model.savePrintPacket(setup, selected) }) { Text("Save PDF") }
                }
                PrimaryAction("Choose printer", icon = Icons.Rounded.Print, enabled = preview.image != null) {
                    model.sendPrint(setup, selected)
                }
            }
        }
    }
    if (showOptions) PrintOptionsDialog(setup, onClose = { showOptions = false })
    packet.signatureDraft?.let { draft ->
        SignatureDialog(draft, onDismiss = { packet.signatureDraft = null }) { ink ->
            packet.signatureDraft = null
            packet.pendingSignature = ink
        }
    }
}

@Composable
private fun PrintPacketPagePreview(page: PrintPacketPage, model: WorkspaceModel, placing: Boolean,
                                   place: (Float, Float) -> Unit) {
    val preview = loadPreview(page.file, page.sourcePage) { model.engine.thumbnail(page.file, page.sourcePage) }
    val image = preview.image
    if (image == null) PreviewStatus(preview)
    else FittedPdfPage(image, "Page to edit") {
        val onPlace by rememberUpdatedState(place)
        BoxWithConstraints(Modifier.fillMaxSize().semantics {
            if (placing) customActions = listOf(CustomAccessibilityAction("Place in center") {
                onPlace(.5f, .5f)
                true
            })
        }.pointerInput(placing, page.id) {
            if (placing) detectTapGestures { touch -> onPlace(touch.x / size.width, touch.y / size.height) }
        }) {
            page.signature?.let { mark ->
                val bounds = mark.bounds(maxWidth.value, maxHeight.value)
                Image(mark.image.asImageBitmap(), "Placed signature",
                    Modifier.offset(bounds.left.dp, bounds.top.dp).size(bounds.width().dp, bounds.height().dp),
                    contentScale = ContentScale.FillBounds)
            }
        }
    }
}
