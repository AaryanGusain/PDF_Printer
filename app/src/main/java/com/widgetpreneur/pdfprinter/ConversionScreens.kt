package com.widgetpreneur.pdfprinter

import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale
import kotlin.math.abs

enum class PdfPaper(val label: String, val width: Float, val height: Float) {
    LETTER("US Letter", 612f, 792f), A4("A4", 595.28f, 841.89f);

    companion object {
        /** The usual paper where the owner of the phone lives. Android knows it for every country. */
        fun usual(place: Locale = Locale.getDefault()): PdfPaper {
            val millimeters = LocaleData.getPaperSize(ULocale.forLocale(place))
            return entries.minBy { abs(it.width / 72 * 25.4f - millimeters.width) + abs(it.height / 72 * 25.4f - millimeters.height) }
        }
    }
}

enum class PdfMargin(val label: String, val points: Float) {
    NONE("None", 0f), NORMAL("Normal", 18f), WIDE("Wide", 36f)
}

enum class ImagePdfQuality(val label: String, val jpeg: Float) {
    HIGH("High quality", .92f), BALANCED("Balanced", .84f), SMALL("Smaller file", .60f)
}

data class ImagePdfOptions(
    val paper: PdfPaper = PdfPaper.usual(),
    val margin: PdfMargin = PdfMargin.NORMAL,
    val quality: ImagePdfQuality = ImagePdfQuality.HIGH,
)

class ImagePdfDraft(val inputs: List<ImageInput>, val mode: SourceMode, val shareId: String?, folder: File?,
                    current: List<ImageInput> = inputs, val paper: PdfPaper = PdfPaper.usual()) {
    var images by mutableStateOf(current)
        private set
    var name by mutableStateOf(datedName(if (mode == SourceMode.SCAN_PHOTOS) "Scan" else "Photos"))
    val outputName: String get() {
        val entered = name.trim()
        val stem = if (entered.endsWith(".pdf", ignoreCase = true)) entered.dropLast(4) else entered
        return cleanName(stem, 160)
    }
    var options by mutableStateOf(ImagePdfOptions(paper))
    val changed get() = images != inputs || options != ImagePdfOptions(paper)
    val staged = mutableListOf<File>().apply { if (folder != null) add(folder) }

    fun add(inputs: List<ImageInput>, directory: File? = null) {
        images = (images + inputs).distinctBy { it.file }
        if (directory != null) staged.add(directory)
    }

    fun move(index: Int, offset: Int) {
        if (index in images.indices && index + offset in images.indices) {
            images = images.toMutableList().apply { add(index + offset, removeAt(index)) }
        }
    }

    fun remove(index: Int) { images = images.filterIndexed { i, _ -> i != index } }
}

@Composable
fun ConversionSetupScreen(draft: ImagePdfDraft, engine: PdfEngine, addPhotos: () -> Unit,
                          browse: () -> Unit, myFiles: () -> Unit, finish: () -> Unit) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var sources by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(draft.name, { draft.name = it.take(160) }, singleLine = true,
                    label = { Text("PDF filename") }, suffix = { Text(".pdf") }, modifier = Modifier.fillMaxWidth())
            }
            item {
                ActionRow("PDF settings",
                    "${draft.options.paper.label} · ${draft.options.margin.label} margins · ${draft.options.quality.label}",
                    Icons.Rounded.Description, tone = ActionTone.VIOLET) { settings = true }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Pages (${draft.images.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Arrange the images in PDF page order.", style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        TextButton(onClick = { sources = true }) { Text("Add images") }
                        DropdownMenu(sources, onDismissRequest = { sources = false }) {
                            listOf("Photos" to addPhotos, "Browse Files" to browse, "My Files" to myFiles).forEach { (title, open) ->
                                DropdownMenuItem(text = { Text(title) }, onClick = { sources = false; open() })
                            }
                        }
                    }
                }
            }
            itemsIndexed(draft.images, key = { _, image -> image.file.path }) { index, image ->
                PictureRow(image.file, image.title, index, draft.images.size, "page", engine, draft::move) {
                    IconButton(onClick = { draft.remove(index) }) { Icon(Icons.Rounded.Close, "Remove page ${index + 1}") }
                }
            }
        }
        PrimaryAction("Create PDF", enabled = draft.images.isNotEmpty() && draft.outputName.isNotEmpty(),
            icon = Icons.Rounded.Description, onClick = finish)
    }
    if (settings) AppDialog("PDF settings", { settings = false }, confirmButton = { TextButton(onClick = { settings = false }) { Text("Done") } }) {
        SettingChoices("Paper", PdfPaper.entries, draft.options.paper, PdfPaper::label) { draft.options = draft.options.copy(paper = it) }
        SettingChoices("Margins", PdfMargin.entries, draft.options.margin, PdfMargin::label) { draft.options = draft.options.copy(margin = it) }
        SettingChoices("Quality", ImagePdfQuality.entries, draft.options.quality, ImagePdfQuality::label) { draft.options = draft.options.copy(quality = it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> SettingChoices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    Text(title, fontWeight = FontWeight.SemiBold)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        options.forEach { option -> ChoiceChip(option == selected, { choose(option) }, { Text(label(option)) }) }
    }
}

@Composable
fun EditableFormatScreen(document: OpenDocument, export: (ExportFormat) -> Unit) {
    var format by rememberChoice(ExportFormat.WORD)
    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(document.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("Choose an editable format. Text and tables are reconstructed from the PDF.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            itemsIndexed(ExportFormat.entries) { _, option ->
                val icon = when (option) {
                    ExportFormat.WORD -> Icons.Rounded.Description
                    ExportFormat.EXCEL, ExportFormat.CSV -> Icons.Rounded.GridOn
                    ExportFormat.POWERPOINT -> Icons.Rounded.Slideshow
                    ExportFormat.TEXT -> Icons.Rounded.TextFields
                }
                val tone = when (option) {
                    ExportFormat.WORD -> ActionTone.INDIGO
                    ExportFormat.EXCEL -> ActionTone.MINT
                    ExportFormat.POWERPOINT -> ActionTone.APRICOT
                    ExportFormat.TEXT -> ActionTone.VIOLET
                    ExportFormat.CSV -> ActionTone.AQUA
                }
                ChoiceCard(option.label, option.description, icon, tone, option == format) { format = option }
            }
        }
        PrimaryAction("Export ${format.extension.uppercase()}", icon = Icons.Rounded.Save) { export(format) }
    }
}

/** One of a few ways to do something. */
@Composable
private fun ChoiceCard(title: String, description: String, icon: ImageVector, tone: ActionTone, selected: Boolean, choose: () -> Unit) {
    Surface(selected, choose, Modifier.semantics { role = Role.RadioButton }, shape = RoundedCornerShape(15.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            IconBox(icon, 38.dp, tone)
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall)
            }
            RadioButton(selected, onClick = null, modifier = Modifier.padding(12.dp))
        }
    }
}

/** What people chose for a smaller copy, and what came of it when there was nothing to gain. */
@Stable
class CompressionChoice(level: PdfCompression = PdfCompression.SMALLER, limit: CompressionLimit? = null, tried: PdfCompression? = null) {
    var level by mutableStateOf(level)
    var limit by mutableStateOf(limit)
        private set
    var tried by mutableStateOf(tried)
        private set

    /** Why another try would be of no use. A picture that is small enough for one level may still be too large for the next. */
    val reason: String? get() {
        val tried = tried ?: return null
        return when {
            limit == CompressionLimit.ALREADY_SMALL && level > tried -> null
            limit == CompressionLimit.ALREADY_SMALL && tried < PdfCompression.entries.last() ->
                "“${tried.label}” would not make this PDF smaller. “${PdfCompression.entries[tried.ordinal + 1].label}” may still help."
            else -> limit?.reason
        }
    }

    fun stopped(level: PdfCompression, limit: CompressionLimit?) { tried = level; this.limit = limit }

    /** A copy that would only be a little smaller. People decide whether they want it all the same. */
    var little by mutableStateOf<PdfSizeReduction?>(null)
}

@Composable
fun CompressScreen(document: OpenDocument, choice: CompressionChoice, save: (evenIfLittle: Boolean) -> Unit) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, document.file.length())
    val list = rememberLazyListState()
    LaunchedEffect(choice.reason) {
        // With large text, the reason is below the part of the list that people see.
        if (choice.reason != null) list.animateScrollToItem(PdfCompression.entries.size + 1)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyColumn(Modifier.weight(1f), list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(document.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("$size now. Pictures become smaller, text stays as it is.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            items(PdfCompression.entries) { level ->
                ChoiceCard(level.label, level.description, if (level == PdfCompression.SMALLER) Icons.Rounded.Print else Icons.Rounded.Email,
                    if (level == PdfCompression.SMALLER) ActionTone.INDIGO else ActionTone.AQUA, level == choice.level) { choice.level = level }
            }
            choice.reason?.let { reason ->
                item { Text(reason, Modifier.padding(4.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.SemiBold) }
            }
        }
        SignatureNotice(document)
        PrimaryAction("Save smaller copy", enabled = choice.reason == null, icon = Icons.Rounded.Save) { save(false) }
    }
    choice.little?.let { little ->
        fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
        val gain = if (little.percent == 0) "less than 1%" else "only ${little.percent}%"
        AppDialog("Little to gain", { choice.little = null }, dismissButton = { TextButton({ choice.little = null }) { Text("Cancel") } },
            confirmButton = { TextButton({ choice.little = null; save(true) }) { Text("Save it anyway") } }) {
            Text("The copy would be $gain smaller: ${size(little.after)} instead of ${size(little.before)}. Most of this PDF is not pictures, or they are small already.")
        }
    }
}

@Composable
fun EditableResultScreen(item: LibraryFile, recognizedPages: Int?, mode: SourceMode, usualPaper: PdfPaper, saved: @Composable () -> Unit,
                         share: () -> Unit, save: () -> Unit, open: () -> Unit, allowConversion: Boolean = true, made: Boolean = false,
                         convert: (String, SheetFit, PdfPaper) -> Unit) {
    val format = ExportFormat.forFile(item.file)
    var name by rememberSaveable(item.title) { mutableStateOf(item.title) }
    var fit by rememberSaveable(item.id) { mutableStateOf(SheetFit.READABLE) }
    var paper by rememberChoice(usualPaper, item.id)
    val outputName = cleanName(name.trim().let { if (it.endsWith(".pdf", ignoreCase = true)) it.dropLast(4) else it }, 155)
    FlowColumn {
        saved()
        IconBox(Icons.Rounded.Description, 60.dp, ActionTone.INDIGO)
        SectionLabel(item.title)
        Text(listOfNotNull(format?.label, format?.extension?.uppercase()).distinct().joinToString(" · ") + " · " +
            Formatter.formatShortFileSize(LocalContext.current, item.file.length()))
        if (recognizedPages != null && recognizedPages > 0) {
            Text("Text recognized on ${recognizedPages} scanned ${if (recognizedPages == 1) "page" else "pages"}. Review the result before using it.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (made) PrimaryAction(if (format == ExportFormat.TEXT) "Open text file" else "Open ${format?.label.orEmpty()} file",
            icon = Icons.Rounded.FileOpen, onClick = open)
        else if (format != null && allowConversion) {
            Spacer(Modifier.height(3.dp))
            OutlinedTextField(name, { name = it.take(220) }, label = { Text("PDF file name") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (format == ExportFormat.EXCEL || format == ExportFormat.CSV) {
                SettingChoices("Wide sheets", SheetFit.entries, fit, { it.label }) { fit = it }
                Text(fit.explanation, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            // Word and PowerPoint files say themselves how large their pages are.
            if (format == ExportFormat.EXCEL || format == ExportFormat.CSV || format == ExportFormat.TEXT)
                SettingChoices("Paper", PdfPaper.entries, paper, PdfPaper::label) { paper = it }
            if (format == ExportFormat.EXCEL) Text("Sheets that were set up for another paper keep it.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            PrimaryAction(if (mode == SourceMode.PRINT) "Convert and preview" else "Convert to PDF",
                icon = Icons.Rounded.Description, enabled = outputName.isNotEmpty()) { convert(outputName, fit, paper) }
        }
        if (!made) ActionRow("Open in another app", "Open this document", Icons.Rounded.FileOpen, onClick = open)
        ActionRow("Save to Files", "Choose a folder for this copy", Icons.Rounded.Save, onClick = save)
        ActionRow("Share", "Send this editable document", Icons.Rounded.Share, tone = ActionTone.VIOLET, onClick = share)
    }
}

@Composable
fun ConversionHistoryScreen(items: List<List<LibraryFile>>, folderName: (List<LibraryFile>) -> String?, open: (LibraryFile) -> Unit, openAll: (List<LibraryFile>) -> Unit) {
    Column(Modifier.fillMaxSize().padding(17.dp)) {
        if (items.isEmpty()) EmptyCard("No conversions yet", "Your saved conversions appear here.")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.first().id }) { files ->
                val folder = if (files.size > 1) folderName(files) else null
                if (folder == null) FileRow(files.first(), onOpen = { open(files.first()) })
                else ActionRow(folder, "${files.size} pictures", Icons.Rounded.Folder, tone = ActionTone.VIOLET) { openAll(files) }
            }
        }
    }
}
