package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.ListAlt
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

private fun textMark(value: String, label: String) = formTextBitmap(value).let { PendingMark(it, label, formTextWidth(it), value) }

@Composable
fun FillSignScreen(document: OpenDocument, session: FillSession, model: WorkspaceModel) {
    val pending = session.pending
    val currentPage = session.page
    val preview = formPage(document, currentPage, session.changesOn(currentPage), model)
    val zoom = rememberSaveable(currentPage, saver = PageZoom.Saver) { PageZoom() }
    val boxes = remember(session.fields, currentPage) {
        session.fields.flatMap { field -> field.boxes.filter { it.page == currentPage }.map { field to it } }
    }

    fun place(x: Float, y: Float) {
        val ink = session.pending ?: return
        session.marks = session.marks + FillMark(currentPage, x, y, ink.width, ink.bitmap, ink.label, ink.text)
        session.pending = null
    }

    PageWorkspace(Modifier.padding(horizontal = 15.dp, vertical = 8.dp), above = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Page ${currentPage + 1} of ${document.pages}", fontWeight = FontWeight.Bold)
                Text(pending?.let { "Tap the page to place ${it.label.lowercase()}." }
                    ?: if (boxes.isNotEmpty()) "Tap a shaded box to fill it in. Pinch to zoom." else "Choose a tool to fill this document.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { session.page-- }, enabled = currentPage > 0) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous page")
            }
            IconButton(onClick = { session.page++ }, enabled = currentPage + 1 < document.pages) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next page")
            }
        }
    }, page = { room ->
        val image = preview.image
        BoxWithConstraints(room
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(8.dp)
            .then(if (image == null) Modifier else Modifier.zoomGestures(zoom, image)),
            contentAlignment = Alignment.Center) {
            if (image == null) PreviewStatus(preview)
            else {
                val ratio = image.width.toFloat() / image.height
                val w = minOf(maxWidth, maxHeight * ratio)
                val h = w / ratio
                Box(Modifier.zoomed(zoom).size(w, h).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    .semantics {
                        customActions = if (pending == null) zoom.actions else listOf(CustomAccessibilityAction("Place in center") {
                            place(.5f, .5f)
                            true
                        })
                    }.pointerInput(pending, currentPage) {
                        if (pending != null) detectTapGestures { touch ->
                            place(touch.x / size.width, touch.y / size.height)
                        }
                    }) {
                    Image(image.asImageBitmap(), "Form page ${currentPage + 1}", Modifier.fillMaxSize())
                    session.marks.filter { it.page == currentPage }.forEach { mark ->
                        val bounds = mark.bounds(w.value, h.value)
                        Image(mark.image.asImageBitmap(), mark.label,
                            Modifier.offset(bounds.left.dp, bounds.top.dp).size(bounds.width().dp, bounds.height().dp),
                            contentScale = ContentScale.FillBounds)
                    }
                    boxes.forEach { (field, box) ->
                        val place = Modifier.offset(w * box.place.left, h * box.place.top).size(w * box.place.width, h * box.place.height)
                        FormBox(field, box, session, place, enabled = pending == null)
                    }
                }
            }
        }
    }, below = {
        if (pending != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { session.pending = null }) { Text("Cancel placement") }
                TextButton(onClick = { place(.5f, .5f) }, enabled = preview.image != null) { Text("Place in center") }
            }
        } else {
            if (session.fields.isNotEmpty()) {
                ActionRow("Form fields", "${session.fields.count { session.values[it.name] != it.value }} updated",
                    Icons.Rounded.ListAlt, tone = ActionTone.MINT) {
                    session.edit()
                }
            }
            if (session.canPlaceMarks) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    FillTool("Text", Icons.Rounded.TextFields, ActionTone.INDIGO) {
                        session.typed = ""
                        session.dialog = FillDialog.TEXT
                    }
                    FillTool("Date", Icons.Rounded.DateRange, ActionTone.AQUA) {
                        session.pending = textMark(DateFormat.getDateInstance(DateFormat.SHORT).format(Date()), "Date")
                    }
                    FillTool("Check", Icons.Rounded.Check, ActionTone.MINT) {
                        session.pending = PendingMark(formTextBitmap("✓"), "Checkmark", .035f, "✓")
                    }
                    FillTool("Sign", Icons.Rounded.Draw, ActionTone.VIOLET) {
                        session.signature = SignatureDraft()
                        session.dialog = FillDialog.SIGNATURE
                    }
                }
            }
            if (session.marks.isNotEmpty()) {
                TextButton(onClick = { session.marks = session.marks.dropLast(1) }) {
                    Icon(Icons.Rounded.Undo, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Undo last mark")
                }
            }
        }
        PrimaryAction("Save filled copy", enabled = session.dirty && pending == null) { model.saveFill(document, session) }
    })
    val close = { session.dialog = null }
    when (session.dialog) {
        FillDialog.TEXT -> FillTextDialog(session, close) { value ->
            session.pending = textMark(value, "Text")
            close()
        }
        FillDialog.FIELD, FillDialog.FIELDS -> FillFieldsDialog(session, close)
        FillDialog.SIGNATURE -> SignatureDialog(session.signature, close) { image ->
            session.pending = PendingMark(image, "Signature", .27f)
            close()
        }
        null -> Unit
    }
}

/** The page with everything filled in so far. While a new picture is drawn the last one stays, so that the page never blinks. */
@Composable
private fun formPage(document: OpenDocument, page: Int, values: Map<String, String>, model: WorkspaceModel): PreviewBitmap {
    var shown by remember(document.file, page) { mutableStateOf(PreviewBitmap()) }
    LaunchedEffect(document.file, page, values) {
        try {
            shown = PreviewBitmap(withContext(Dispatchers.IO) { model.engine.filledPage(document.file, page, values) })
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (failure: Exception) {
            if (shown.image == null) shown = PreviewBitmap(missing = true)
            else model.error = (failure as? FileProblem)?.message ?: "Couldn’t show this entry on the page."
        }
    }
    return shown
}

// The page is white in dark mode too.
private val fillable = Color(0xFF4B3BD6)

@Composable
private fun FormBox(field: FillField, box: FieldBox, session: FillSession, place: Modifier, enabled: Boolean) {
    val value = session.values[field.name].orEmpty()
    val option = field.options.firstOrNull { it.first == box.option }?.second
    val action = when {
        field.check -> Modifier.toggleable(value == "yes", enabled, Role.Checkbox) { session.tap(field, box) }
        option != null -> Modifier.selectable(value == box.option, enabled, Role.RadioButton) { session.tap(field, box) }
        else -> Modifier.clickable(enabled, onClickLabel = "Fill in", role = Role.Button) { session.tap(field, box) }
            .semantics { stateDescription = (field.options.firstOrNull { it.first == value }?.second ?: value).ifBlank { "Empty" } }
    }
    Box(place.background(fillable.copy(alpha = .1f)).border(.5.dp, fillable.copy(alpha = .35f)).then(if (enabled) action else Modifier)
        .semantics { contentDescription = listOfNotNull(field.label, option).joinToString(", ") })
}

/** Typed or drawn work is only given up with Cancel, not by a touch beside the dialog. */
internal val keepOpen = DialogProperties(dismissOnClickOutside = false)

@Composable
private fun FillTool(
    label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tone: ActionTone, onClick: () -> Unit,
) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        IconBox(icon, 42.dp, tone)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun FillTextDialog(session: FillSession, onDismiss: () -> Unit, place: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, properties = keepOpen, title = { Text("Add form text") },
        text = { OutlinedTextField(session.typed, { session.typed = it.take(120) }, label = { Text("Text") }, singleLine = true) },
        confirmButton = { TextButton(enabled = session.typed.isNotBlank(), onClick = { place(session.typed.trim()) }) { Text("Place text") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** One field when its box was tapped, otherwise all of them. */
@Composable
private fun FillFieldsDialog(session: FillSession, onDismiss: () -> Unit) {
    val single = session.fields.takeIf { session.dialog == FillDialog.FIELD }?.firstOrNull { it.name == session.editing }
    val pages = remember(session.fields) { session.fields.groupBy { it.page } }
    AlertDialog(onDismissRequest = onDismiss, properties = keepOpen, title = { Text(if (single == null) "Form fields" else "Fill in") },
        text = {
            if (single != null) Column(Modifier.verticalScroll(rememberScrollState())) { FieldEntry(single, session, focused = true) }
            else LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                pages.forEach { (page, fields) ->
                    if (pages.size > 1) item { Text("Page ${page + 1}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(fields, key = { it.name }) { FieldEntry(it, session) }
                }
            }
        }, confirmButton = {
            TextButton(onClick = { session.values = session.entries; onDismiss() }) { Text(if (single == null) "Apply fields" else "Apply") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun FieldEntry(field: FillField, session: FillSession, focused: Boolean = false) {
    val value = session.entries[field.name].orEmpty()
    fun update(newValue: String) { session.entries = session.entries + (field.name to newValue) }
    when {
        field.check -> CheckRow(field.label, value == "yes") { update(if (it) "yes" else "no") }
        field.options.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var expanded by remember { mutableStateOf(false) }
            Text(field.label, fontWeight = FontWeight.SemiBold)
            Box {
                OutlinedButton(onClick = { expanded = true }) {
                    Text(field.options.firstOrNull { it.first == value }?.second ?: "Choose an option")
                }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    field.options.forEach { (key, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { update(key); expanded = false })
                    }
                }
            }
        }
        // Labels taken from the page can be long, and one inside the text box would be cut off.
        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val focus = remember { FocusRequester() }
            Text(field.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.clearAndSetSemantics {})
            OutlinedTextField(value, { update(it.take(field.maxLength.takeIf { n -> n > 0 } ?: 4000)) },
                Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = field.label }, singleLine = !field.multiline)
            if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

/** A check box whose words can be tapped too. */
@Composable
internal fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}

@Composable
internal fun SignatureDialog(draft: SignatureDraft, onDismiss: () -> Unit, onUse: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val engine = remember { PdfEngine(context) }
    val storage = remember { File(context.filesDir, "reusable-signature.png") }
    val reusable = loadPreview(storage) { android.graphics.BitmapFactory.decodeFile(storage.path) ?: error("No saved signature") }.image
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            try {
                draft.selected = withContext(Dispatchers.IO) {
                    val library = DocumentLibrary(context)
                    val scratch = library.scratch()
                    try { engine.thumbnail(library.importUris(listOf(uri), scratch).single(), maximum = 1100) }
                    finally { scratch.deleteRecursively() }
                }
            } catch (_: Exception) {
                error = "Couldn’t read this image."
            } finally { importing = false }
        }
    }
    val ready = when (draft.mode) {
        SignatureMode.DRAW -> draft.strokes.any { it.size > 1 }
        SignatureMode.TYPE -> draft.typed.isNotBlank()
        SignatureMode.IMAGE -> draft.selected != null
    }

    AlertDialog(onDismissRequest = onDismiss, properties = keepOpen, title = { Text("Add a signature") },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SignatureMode.entries.forEach {
                        FilterChip(selected = draft.mode == it, onClick = { draft.mode = it; error = null }, label = { Text(it.label) })
                    }
                }
                when (draft.mode) {
                    SignatureMode.DRAW -> {
                        Canvas(Modifier.fillMaxWidth().height(125.dp).clip(RoundedCornerShape(12.dp))
                            // The ink is dark because it goes on paper, so the pad stays white in dark mode too.
                            .background(Color.White).pointerInput(Unit) {
                                fun normalize(p: Offset) = Offset((p.x / size.width).coerceIn(0f, 1f),
                                    (p.y / size.height).coerceIn(0f, 1f))
                                detectStrokes(onStart = { draft.strokes = draft.strokes + listOf(listOf(normalize(it))) },
                                    // Clear can be tapped while another finger still rests on the pad.
                                    onMove = { point -> draft.strokes.lastOrNull()?.let { draft.strokes = draft.strokes.dropLast(1) + listOf(it + normalize(point)) } },
                                    onEnd = {}, onCancel = {})
                            }) {
                            draft.strokes.forEach { line ->
                                if (line.size == 1) drawCircle(Color(0xFF171D36), 1.25.dp.toPx(),
                                    Offset(line.single().x * size.width, line.single().y * size.height))
                                line.zipWithNext().forEach { (a,b) ->
                                    drawLine(Color(0xFF171D36), Offset(a.x * size.width, a.y * size.height),
                                        Offset(b.x * size.width, b.y * size.height), 2.5.dp.toPx(), StrokeCap.Round)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Draw your signature", style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { draft.strokes = emptyList() }, enabled = draft.strokes.isNotEmpty()) { Text("Clear") }
                        }
                    }
                    SignatureMode.TYPE -> OutlinedTextField(draft.typed, { draft.typed = it.take(65) },
                        label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    SignatureMode.IMAGE -> {
                        draft.selected?.let { Image(it.asImageBitmap(), "Selected signature", Modifier.fillMaxWidth().height(90.dp)) }
                        OutlinedButton(enabled = !importing, onClick = {
                            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Text(if (importing) "Loading image…" else "Choose signature image") }
                    }
                }
                if (reusable != null) TextButton(onClick = { onUse(reusable) }) { Text("Use saved signature") }
                CheckRow("Save for reuse on this device", draft.reuse) { draft.reuse = it }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = ready && !importing, onClick = {
                val ink = when (draft.mode) {
                    SignatureMode.DRAW -> drawnSignature(draft.strokes)
                    SignatureMode.TYPE -> formTextBitmap(draft.typed.trim(), signature = true)
                    SignatureMode.IMAGE -> checkNotNull(draft.selected)
                }
                if (draft.reuse) scope.launch {
                    importing = true
                    try {
                        withContext(Dispatchers.IO) { saveReusableSignature(storage, ink) }
                        onUse(ink)
                    } catch (_: Exception) { error = "Couldn’t save the reusable signature." }
                    finally { importing = false }
                } else onUse(ink)
            }) { Text("Place signature") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private fun drawnSignature(strokes: List<List<Offset>>): Bitmap {
    val width = 760f
    val height = 320f
    val points = strokes.flatten()
    val left = points.minOf { it.x } * width - 9f
    val top = points.minOf { it.y } * height - 9f
    val right = points.maxOf { it.x } * width + 9f
    val bottom = points.maxOf { it.y } * height + 9f
    val bitmap = Bitmap.createBitmap((right-left).toInt().coerceAtLeast(1), (bottom-top).toInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(23, 29, 54)
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }
    strokes.forEach { line ->
        if (line.size == 1) canvas.drawCircle(line.single().x * width - left, line.single().y * height - top, pen.strokeWidth / 2, pen)
        line.zipWithNext().forEach { (a,b) ->
            canvas.drawLine(a.x * width - left, a.y * height - top, b.x * width - left, b.y * height - top, pen)
        }
    }
    return bitmap
}
