package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class PrintSetup(val sources: List<File>, val pages: Int, val title: String, val scratch: File? = null,
                 val protectedInput: Boolean = false) {
    val photos = sources.firstOrNull()?.let(::fileKind) == FileKind.IMAGE
    internal var packet: PrintPacket? = null
    internal val pageCount get() = packet?.pages?.size ?: pages
    var options by mutableStateOf(if (photos) PrintLayout(paper = PdfPaper.LETTER) else PrintLayout(margin = PdfMargin.NONE))
    var range by mutableStateOf("")
    /** What was changed in an open window and not applied yet. */
    internal var optionsDraft by mutableStateOf<PrintOptionsDraft?>(null)
    internal var photoDraft by mutableStateOf<PhotoDraft?>(null)
    internal fun changeOptions() { optionsDraft = PrintOptionsDraft(options, range) }
}

@Stable
internal class PrintOptionsDraft(options: PrintLayout, range: String) {
    var options by mutableStateOf(options)
    var range by mutableStateOf(range)
}

@Stable
internal class PhotoDraft(photo: PhotoPrintSettings) {
    var photo by mutableStateOf(photo)
    var cropping by mutableStateOf(false)
    var turns by mutableIntStateOf((photo.angle / 90f).roundToInt())
    var straighten by mutableFloatStateOf((photo.angle - turns * 90f).coerceIn(-15f, 15f))
    val settings get() = photo.copy(angle = turns * 90f + straighten)
}

@Composable
fun PrintSetupScreen(setup: PrintSetup, model: WorkspaceModel) {
    val selected = remember(setup.range, setup.pages) { runCatching { parsePrintRange(setup.range, setup.pages) } }
    val pages = selected.getOrNull().orEmpty()
    val settings = setup.options
    val summary = if (selected.isFailure) "Check the selected range"
        else if (pages.isEmpty()) "No pages selected"
        else {
            val sheets = (pages.size + settings.perSheet - 1) / settings.perSheet
            (if (pages.size == 1) "1 " + if (setup.photos) "photo" else "page"
             else pages.size.toString() + if (setup.photos) " photos" else " pages") +
                " · " + (if (sheets == 1) "1 sheet" else "$sheets sheets")
        }
    val preview by produceState(PreviewBitmap(), setup, settings, pages.take(settings.perSheet)) {
        value = PreviewBitmap()
        if (pages.isEmpty()) {
            value = PreviewBitmap(missing = true)
        } else {
            delay(180)
            value = try { PreviewBitmap(model.printPreview(setup, settings, pages)) }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { PreviewBitmap(missing = true) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Sideways or with large text there is no room left for the preview, so the screen scrolls instead.
        val tight = maxHeight < 200.dp + 180.dp * LocalDensity.current.fontScale
        val height = maxHeight
        Column(Modifier.fillMaxSize().then(if (tight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(setup.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box((if (tight) Modifier.height((height * .8f).coerceAtLeast(180.dp)) else Modifier.weight(1f)).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp), contentAlignment = Alignment.Center) {
                val bitmap = preview.image
                if (bitmap != null && pages.isNotEmpty()) FittedPdfPage(bitmap, "First print sheet") {}
                else if (pages.isNotEmpty()) PreviewStatus(preview)
                else Text("Enter a valid page range.", style = MaterialTheme.typography.bodyMedium)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(setup::changeOptions, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Settings, null, modifier = Modifier.padding(end = 5.dp))
                    Text("Print options")
                }
                if (setup.photos) OutlinedButton({ setup.photoDraft = PhotoDraft(setup.options.photo) }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Tune, null, modifier = Modifier.padding(end = 5.dp))
                    Text(if (setup.pages == 1) "Adjust photo" else "Adjust photos")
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
    val photo = draft.photo
    val settings = draft.settings
    val onClose = { setup.photoDraft = null }
    val original = loadPreview(setup.sources.first()) { model.engine.thumbnail(setup.sources.first(), maximum = 750) }
    AppDialog(if (setup.pages == 1) "Adjust photo" else "Adjust photos", onClose,
        confirmButton = { TextButton(onClick = {
            setup.options = setup.options.copy(photo = settings)
            onClose()
        }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }) {
        original.image?.let { image ->
            // Cropping happens on the whole upright photo. Otherwise this shows what will be printed.
            if (draft.cropping) PhotoCropPreview(image, photo.crop) { crop -> draft.photo = photo.copy(crop = crop) }
            else {
                val adjusted by produceState(image, image, settings) {
                    value = withContext(Dispatchers.Default) { adjustedPhoto(image, settings) }
                }
                Box(Modifier.fillMaxWidth().height(185.dp).clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).padding(5.dp)) {
                    FittedPdfPage(adjusted, "Adjusted photo") {}
                }
            }
        }
        Text(if (draft.cropping) "Drag on the image to keep an area." else if (setup.pages == 1)
            "Adjustments apply to the print copy." else "The same adjustments apply to every selected photo.",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(draft.cropping, { draft.cropping = !draft.cropping }, { Text("Crop") })
            TextButton(onClick = { draft.photo = photo.copy(crop = PhotoPrintSettings().crop) }) { Text("Reset crop") }
            TextButton(onClick = { draft.turns = (draft.turns + 1) % 4 }) { Text("Rotate 90°") }
        }
        Text("Straighten " + draft.straighten.roundToInt() + "°", style = MaterialTheme.typography.labelLarge)
        Slider(draft.straighten, { draft.straighten = it }, valueRange = -15f..15f)
        Text("Brightness", style = MaterialTheme.typography.labelLarge)
        Slider(photo.brightness, { draft.photo = photo.copy(brightness = it) }, valueRange = -60f..60f)
        Text("Filter", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tone in PhotoTone.entries)
                FilterChip(photo.tone == tone, { draft.photo = photo.copy(tone = tone) }, { Text(tone.label) })
        }
    }
}

@Composable
private fun PhotoCropPreview(bitmap: Bitmap, crop: PageRegion, change: (PageRegion) -> Unit) {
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
