package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class PrintSetup(val sources: List<File>, val pages: Int, val title: String, val scratch: File? = null,
                 val protectedInput: Boolean = false, paper: PdfPaper = PdfPaper.usual()) {
    val photos = sources.firstOrNull()?.let(::fileKind) == FileKind.IMAGE
    /** The photos in the order they are printed in, each with its own changes. */
    internal var photoList by mutableStateOf(if (photos) sources.map { PrintPhoto(it) } else emptyList())
    internal var packet: PrintPacket? = null
    internal val pageCount get() = packet?.pages?.size ?: pages
    var options by mutableStateOf(if (photos) PrintLayout(paper = paper) else PrintLayout(margin = PdfMargin.NONE))
    var range by mutableStateOf("")
    /** What was changed in an open window and not applied yet. */
    internal var optionsDraft by mutableStateOf<PrintOptionsDraft?>(null)
    internal var photoDraft by mutableStateOf<PhotoDraft?>(null)
    internal fun changeOptions() { optionsDraft = PrintOptionsDraft(options, range) }
    internal fun movePhoto(index: Int, offset: Int) {
        if (index in photoList.indices && index + offset in photoList.indices)
            photoList = photoList.toMutableList().apply { add(index + offset, removeAt(index)) }
    }
}

@Stable
internal class PrintOptionsDraft(options: PrintLayout, range: String) {
    var options by mutableStateOf(options)
    var range by mutableStateOf(range)
}

/** The open window that changes one photo at a time. */
@Stable
internal class PhotoDraft(photos: List<PrintPhoto>, index: Int) {
    var photos by mutableStateOf(photos)
        private set
    var index by mutableIntStateOf(index)
    var cropping by mutableStateOf(false)
    val file get() = photos[index].file
    var settings: PhotoPrintSettings
        get() = photos[index].settings
        set(value) { photos = photos.toMutableList().also { it[index] = it[index].copy(settings = value) } }
    var turns: Int
        get() = (settings.angle / 90f).roundToInt()
        set(value) { settings = settings.copy(angle = value * 90f + straighten) }
    var straighten: Float
        get() = settings.angle - turns * 90f
        set(value) { settings = settings.copy(angle = turns * 90f + value) }
    val sameForAll get() = photos.all { it.settings == settings }

    fun useForAll() { photos = photos.map { it.copy(settings = settings) } }
}

@Composable
fun PrintSetupScreen(setup: PrintSetup, model: WorkspaceModel) {
    val selected = remember(setup.range, setup.pages) { runCatching { parsePrintRange(setup.range, setup.pages) } }
    val pages = selected.getOrNull().orEmpty()
    val settings = setup.options
    var sheetIndex by rememberSaveable { mutableIntStateOf(0) }
    var ordering by rememberSaveable { mutableStateOf(false) }
    val sheets = remember(pages, settings.perSheet) { pages.chunked(settings.perSheet) }
    val sheet = sheetIndex.coerceIn(0, sheets.lastIndex.coerceAtLeast(0))
    val summary = if (selected.isFailure) "Check the selected range"
        else if (pages.isEmpty()) "No pages selected"
        else (if (pages.size == 1) "1 " + if (setup.photos) "photo" else "page"
            else pages.size.toString() + if (setup.photos) " photos" else " pages") +
            " · " + (if (sheets.size == 1) "1 sheet" else "${sheets.size} sheets")
    val preview by produceState(PreviewBitmap(), setup, settings, pages, sheet, setup.photoList) {
        value = PreviewBitmap()
        if (pages.isEmpty()) {
            value = PreviewBitmap(missing = true)
        } else {
            delay(180)
            value = try { PreviewBitmap(model.printPreview(setup, settings, pages, sheet)) }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { PreviewBitmap(missing = true) }
        }
    }
    if (ordering) PhotoOrder(setup, model.engine) { ordering = false }
    else BoxWithConstraints(Modifier.fillMaxSize()) {
        // Sideways or with large text there is no room left for the preview, so the screen scrolls instead.
        val tight = maxHeight < 200.dp + 180.dp * LocalDensity.current.fontScale
        val height = maxHeight
        Column(Modifier.fillMaxSize().then(if (tight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(setup.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sheets.size > 1) Steps(sheet, sheets.size, "print sheet", "${sheet + 1}/${sheets.size}") { sheetIndex = it }
            }
            Box((if (tight) Modifier.height((height * .8f).coerceAtLeast(180.dp)) else Modifier.weight(1f)).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp), contentAlignment = Alignment.Center) {
                val bitmap = preview.image
                if (bitmap != null && pages.isNotEmpty()) FittedPdfPage(bitmap, sheetName(sheet)) {}
                else if (pages.isNotEmpty()) PreviewStatus(preview)
                else Text("Enter a valid page range.", style = MaterialTheme.typography.bodyMedium)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(setup::changeOptions, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Settings, null, modifier = Modifier.padding(end = 5.dp))
                    Text("Print options")
                }
                if (setup.photos) OutlinedButton({
                    setup.photoDraft = PhotoDraft(setup.photoList, sheets.getOrNull(sheet)?.first() ?: 0)
                }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Tune, null, modifier = Modifier.padding(end = 5.dp))
                    Text(if (setup.pages == 1) "Adjust photo" else "Adjust photos")
                }
                if (setup.photoList.size > 1) OutlinedButton({ ordering = true }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.SwapVert, null, modifier = Modifier.padding(end = 5.dp))
                    Text("Change order")
                }
            }
            PrimaryAction("Choose printer", icon = Icons.Rounded.Print, enabled = pages.isNotEmpty() && preview.image != null) {
                model.sendPrint(setup, pages)
            }
        }
    }
    setup.optionsDraft?.let { PrintOptionsDialog(setup, it) }
    setup.photoDraft?.let { PhotoOptionsDialog(setup, it, model) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrintOptionsDialog(setup: PrintSetup, draft: PrintOptionsDraft) {
    val edited = draft.options
    val range = draft.range
    val onClose = { setup.optionsDraft = null }
    val validation = remember(range, setup.pageCount) { runCatching { parsePrintRange(range, setup.pageCount) } }
    AppDialog("Print options", onClose,
        confirmButton = { TextButton(enabled = validation.isSuccess, onClick = {
            setup.options = edited
            setup.range = range
            onClose()
        }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }) {
        if (setup.pageCount > 1 || range.isNotEmpty()) {
            OutlinedTextField(range, { draft.range = it.take(800) }, label = { Text(if (setup.photos) "Photos" else "Pages") },
                placeholder = { Text("All") }, isError = validation.isFailure,
                supportingText = {
                    val label = if (validation.isSuccess) "Leave blank for all, or enter a range."
                        else validation.exceptionOrNull()?.message.orEmpty()
                    Text(label)
                }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        Text("Paper", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!setup.photos) FilterChip(edited.paper == null, { draft.options = edited.copy(paper = null) }, { Text("Original") })
            for (paper in PdfPaper.entries)
                FilterChip(edited.paper == paper, { draft.options = edited.copy(paper = paper) }, { Text(paper.label) })
        }
        Text("Orientation", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in PrintRotation.entries)
                FilterChip(edited.orientation == option, { draft.options = edited.copy(orientation = option) }, { Text(option.label) })
        }
        Text(if (setup.photos) "Photos per sheet" else "Pages per sheet", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (number in listOf(1, 2, 4))
                FilterChip(edited.perSheet == number, { draft.options = edited.copy(perSheet = number) }, { Text(number.toString()) })
        }
        Text("Margins", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (margin in PdfMargin.entries)
                FilterChip(edited.margin == margin, { draft.options = edited.copy(margin = margin) }, { Text(margin.label) })
        }
        Text("Size on paper", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (fit in PrintFit.entries) FilterChip(edited.fit == fit, { draft.options = edited.copy(fit = fit) }, { Text(fit.label) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoOptionsDialog(setup: PrintSetup, draft: PhotoDraft, model: WorkspaceModel) {
    val settings = draft.settings
    val several = draft.photos.size > 1
    val onClose = { setup.photoDraft = null }
    val file = draft.file
    val original = loadPreview(file) { model.engine.thumbnail(file, maximum = 750) }
    AppDialog(if (!several) "Adjust photo" else "Adjust photos", onClose,
        confirmButton = { TextButton(onClick = {
            setup.photoList = draft.photos
            onClose()
        }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }) {
        if (several) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Photo ${draft.index + 1} of ${draft.photos.size}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Steps(draft.index, draft.photos.size, "photo") { draft.index = it }
        }
        val image = original.image
        // Cropping happens on the whole upright photo. Otherwise this shows what will be printed.
        if (image != null && draft.cropping) PhotoCropPreview(image, settings.crop) { crop -> draft.settings = draft.settings.copy(crop = crop) }
        else Box(Modifier.fillMaxWidth().height(185.dp).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(5.dp), contentAlignment = Alignment.Center) {
            if (image == null) PreviewStatus(original)
            else key(image) {
                val adjusted by produceState(image, settings) {
                    value = withContext(Dispatchers.Default) { adjustedPhoto(image, settings) }
                }
                FittedPdfPage(adjusted, "Adjusted photo") {}
            }
        }
        Text(if (draft.cropping) "Drag on the image to keep an area." else if (!several)
            "Adjustments apply to the print copy." else if (draft.sameForAll) "All photos have the same adjustments."
            else "Adjustments apply to this photo only.",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(draft.cropping, { draft.cropping = !draft.cropping }, { Text("Crop") })
            TextButton(onClick = { draft.settings = settings.copy(crop = PhotoPrintSettings().crop) }) { Text("Reset crop") }
            TextButton(onClick = { draft.turns = (draft.turns + 1) % 4 }) { Text("Rotate 90°") }
        }
        Text("Straighten " + draft.straighten.roundToInt() + "°", style = MaterialTheme.typography.labelLarge)
        Slider(draft.straighten, { draft.straighten = it }, Modifier.semantics {
            contentDescription = "Straighten"
            stateDescription = "${draft.straighten.roundToInt()}°"
        }, valueRange = -15f..15f)
        Text("Brightness", style = MaterialTheme.typography.labelLarge)
        Slider(settings.brightness, { draft.settings = settings.copy(brightness = it) }, Modifier.semantics {
            contentDescription = "Brightness"
            stateDescription = settings.brightness.roundToInt().toString()
        }, valueRange = -60f..60f)
        Text("Filter", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tone in PhotoTone.entries)
                FilterChip(settings.tone == tone, { draft.settings = settings.copy(tone = tone) }, { Text(tone.label) })
        }
        if (several) OutlinedButton(draft::useForAll, Modifier.fillMaxWidth(), enabled = !draft.sameForAll) { Text("Use for all photos") }
    }
}

@Composable
private fun PhotoOrder(setup: PrintSetup, engine: PdfEngine, done: () -> Unit) {
    BackHandler(onBack = done)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("The photos are printed in this order.", style = MaterialTheme.typography.bodyMedium) }
            itemsIndexed(setup.photoList, key = { _, photo -> photo.file.path }) { index, photo ->
                PictureRow(photo.file, photo.file.nameWithoutExtension, index, setup.photoList.size, "photo", engine, setup::movePhoto)
            }
        }
        PrimaryAction("Done", icon = Icons.Rounded.Check, onClick = done)
    }
}

/** A picture in a list that people put in order. */
@Composable
internal fun PictureRow(file: File, title: String, index: Int, count: Int, unit: String, engine: PdfEngine,
                        move: (Int, Int) -> Unit, more: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
        .padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val thumbnail = loadPreview(file) { engine.thumbnail(file, maximum = 160) }.image
        if (thumbnail != null) Image(thumbnail.asImageBitmap(), null,
            Modifier.size(34.dp).clip(RoundedCornerShape(7.dp)), contentScale = ContentScale.Crop)
        else IconBox(Icons.Rounded.AddPhotoAlternate, 34.dp, ActionTone.AQUA)
        Text((index + 1).toString(), Modifier.padding(start = 8.dp), fontWeight = FontWeight.Bold)
        Text(title, Modifier.weight(1f).padding(start = 6.dp),
            maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        IconButton(enabled = index > 0, onClick = { move(index, -1) }) {
            Icon(Icons.Rounded.ArrowUpward, "Move $unit ${index + 1} up")
        }
        IconButton(enabled = index < count - 1, onClick = { move(index, 1) }) {
            Icon(Icons.Rounded.ArrowDownward, "Move $unit ${index + 1} down")
        }
        more()
    }
}

internal fun sheetName(index: Int) = if (index == 0) "First print sheet" else "Print sheet ${index + 1}"

/** Goes back and forth, one [unit] at a time. */
@Composable
internal fun Steps(position: Int, count: Int, unit: String, label: String? = null, go: (Int) -> Unit) {
    IconButton(enabled = position > 0, onClick = { go(position - 1) }) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous $unit")
    }
    if (label != null) Text(label, style = MaterialTheme.typography.labelMedium)
    IconButton(enabled = position + 1 < count, onClick = { go(position + 1) }) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next $unit")
    }
}

@Composable
internal fun PhotoCropPreview(bitmap: Bitmap, crop: PageRegion, change: (PageRegion) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    var start by remember { mutableStateOf<PagePoint?>(null) }
    var drag by remember { mutableStateOf<PageRegion?>(null) }
    Box(Modifier.fillMaxWidth().height(185.dp).clip(RoundedCornerShape(14.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant).padding(5.dp)) {
        FittedPdfPage(bitmap, "Photo crop preview") {
            val gesture = Modifier.pointerInput(bitmap) {
                fun Offset.point() = PagePoint((x / size.width).coerceIn(0f, 1f), (y / size.height).coerceIn(0f, 1f))
                detectStrokes(
                    onStart = { start = it.point() },
                    onMove = { position -> start?.let { drag = PageRegion.around(listOf(it, position.point())) } },
                    onEnd = {
                        drag?.takeIf { it.width >= .06f && it.height >= .06f }?.let(change)
                        start = null; drag = null
                    },
                    onCancel = { start = null; drag = null },
                )
            }
            Canvas(Modifier.fillMaxSize().then(gesture)) {
                val area = drag ?: crop
                for (shade in listOf(PageRegion(0f, 0f, 1f, area.top), PageRegion(0f, area.bottom, 1f, 1f),
                    PageRegion(0f, area.top, area.left, area.bottom), PageRegion(area.right, area.top, 1f, area.bottom))) {
                    paintRegion(shade, Color.Black.copy(alpha = .46f))
                }
                drawRect(accent, Offset(area.left * size.width, area.top * size.height),
                    Size(area.width * size.width, area.height * size.height), style = Stroke(2.dp.toPx()))
            }
        }
    }
}
