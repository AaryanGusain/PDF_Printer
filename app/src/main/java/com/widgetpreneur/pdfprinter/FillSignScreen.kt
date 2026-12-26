package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.Paint
import android.util.AtomicFile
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.ListAlt
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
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
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun textMark(value: String, label: String) = formTextBitmap(value).let { PendingMark(it, label, formTextWidth(it), value) }

@Composable
fun FillSignScreen(document: OpenDocument, session: FillSession, model: WorkspaceModel) {
    val pending = session.pending
    val currentPage = session.page
    val preview = formPage(document, currentPage, session.changesOn(currentPage), model)
    val zoom = rememberPageZoom(currentPage)
    val boxes = remember(session.fields, currentPage) {
        session.fields.flatMap { field -> field.boxes.filter { it.page == currentPage }.map { field to it } }
    }

    val chosen = session.chosen?.takeIf { pending == null && session.marks.getOrNull(it)?.page == currentPage }

    fun place(x: Float, y: Float) {
        val ink = session.pending ?: return
        session.add(FillMark(currentPage, x, y, ink.width, ink.bitmap, ink.label, ink.text))
        session.pending = null
    }

    PageWorkspace(Modifier.padding(horizontal = 15.dp, vertical = 8.dp), above = {
        Column(Modifier.fillMaxWidth()) {
            PageStepper(currentPage, document.pages) { session.page = it }
            Text(pending?.let { "Tap the page to place ${it.label.lowercase()}." }
                ?: if (chosen != null) "Drag it to move it, or its dot to change its size."
                else if (boxes.isNotEmpty()) "Tap a shaded box to fill it in. Pinch to zoom." else "Choose a tool to fill this document.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, page = { room ->
        val image = preview.image
        BoxWithConstraints(room
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(8.dp)
            .then(if (image == null) Modifier else Modifier.zoomGestures(zoom, image.shape)),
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
                        detectTapGestures { touch ->
                            if (pending != null) place(touch.x / size.width, touch.y / size.height)
                            else session.chosen = null
                        }
                    }) {
                    Image(image.asImageBitmap(), "Form page ${currentPage + 1}", Modifier.fillMaxSize())
                    boxes.forEach { (field, box) ->
                        val place = Modifier.offset(w * box.place.left, h * box.place.top).size(w * box.place.width, h * box.place.height)
                        FormBox(field, box, session, place, enabled = pending == null)
                    }
                    // Marks lie on top of the boxes, so that a signature on a signature field can be caught.
                    session.marks.forEachIndexed { index, mark ->
                        if (mark.page == currentPage) key(index) {
                            PlacedMark(mark, w, h, mark.label, index == chosen, zoom.scale, { session.chosen = index },
                                if (pending == null) { { session.change(index, it) } } else null)
                        }
                    }
                }
            }
        }
    }, below = {
        if (pending != null) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
            val shape = preview.image?.shape
            if (chosen != null && shape != null)
                MarkTools(session.marks[chosen], shape, { session.change(chosen, it) }, "Delete") { session.remove(chosen) }
            else if (session.marks.isNotEmpty()) {
                TextButton(onClick = { session.remove(session.marks.lastIndex) }) {
                    Icon(Icons.Rounded.Undo, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Undo last mark")
                }
            }
        }
        if (pending == null && session.fields.isNotEmpty()) {
            CheckRow("Lock the answers", session.lock, Modifier.refused(document.security?.refusal(PdfUse.CONTENT) != null),
                if (session.lock) "Nobody can change them in the copy." else "They can be corrected in the copy.") { model.lockAnswers(document, session, it) }
        }
        SignatureNotice(document)
        PrimaryAction("Save filled copy", enabled = (session.dirty || session.lock) && pending == null) { model.saveFill(document, session) }
    })
    val close = { session.dialog = null }
    when (session.dialog) {
        FillDialog.TEXT -> FillTextDialog(session, close) { value ->
            session.pending = textMark(value, "Text")
            close()
        }
        FillDialog.FIELD, FillDialog.FIELDS -> FillFieldsDialog(session, close)
        FillDialog.SIGNATURE -> SignatureDialog(session.signature, close) { image ->
            session.pending = PendingMark(image, "Signature", signatureWidth(image))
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
    AppDialog("Add form text", onDismiss, closeOutside = false,
        confirmButton = { TextButton(enabled = session.typed.isNotBlank(), onClick = { place(session.typed.trim()) }) { Text("Place text") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        OutlinedTextField(session.typed, { session.typed = it.take(120) }, label = { Text("Text") }, singleLine = true)
    }
}

/** One field when its box was tapped, otherwise all of them. */
@Composable
private fun FillFieldsDialog(session: FillSession, onDismiss: () -> Unit) {
    val single = session.fields.takeIf { session.dialog == FillDialog.FIELD }?.firstOrNull { it.name == session.editing }
    val pages = remember(session.fields) { session.fields.groupBy { it.page } }
    AppDialog(if (single == null) "Form fields" else "Fill in", onDismiss, closeOutside = false, scrolls = single != null, confirmButton = {
        TextButton(onClick = { session.values = session.entries; onDismiss() }) { Text(if (single == null) "Apply fields" else "Apply") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        if (single != null) FieldEntry(single, session, focused = true)
        else LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            pages.forEach { (page, fields) ->
                if (pages.size > 1) item { Text("Page ${page + 1}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                items(fields, key = { it.name }) { FieldEntry(it, session) }
            }
        }
    }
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
internal fun CheckRow(label: String, checked: Boolean, modifier: Modifier = Modifier, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(checked, onCheckedChange = null)
        Column {
            Text(label)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
internal fun SignatureDialog(draft: SignatureDraft, onDismiss: () -> Unit, onUse: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val engine = remember { PdfEngine(context) }
    val storage = remember { File(context.filesDir, "reusable-signature.png") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }
    val reusable = loadPreview(storage, deleted) { android.graphics.BitmapFactory.decodeFile(storage.path) ?: error("No saved signature") }.image
    val photo = draft.selected
    val part = remember(photo, draft.crop) { photo?.cut(draft.crop) }
    val taken by produceState<InkSearch?>(null, part) {
        value = null
        if (part != null) value = InkSearch(withContext(Dispatchers.Default) { signatureInk(part) })
    }
    val picture = if (draft.keepPaper) part else taken?.let { it.ink ?: part }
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
                    try { engine.thumbnail(library.importUris(listOf(uri), scratch).single(), maximum = 1600) }
                    finally { scratch.deleteRecursively() }
                }
                draft.crop = PageRegion(0f, 0f, 1f, 1f)
            } catch (_: Exception) {
                error = "Couldn’t read this image."
            } finally { importing = false }
        }
    }
    val ready = when (draft.mode) {
        SignatureMode.DRAW -> draft.strokes.any { it.size > 1 }
        SignatureMode.TYPE -> draft.typed.isNotBlank()
        SignatureMode.IMAGE -> picture != null
    }

    AppDialog("Add a signature", onDismiss, closeOutside = false, confirmButton = {
        TextButton(enabled = ready && !importing, onClick = {
            val ink = when (draft.mode) {
                SignatureMode.DRAW -> drawnSignature(draft.strokes)
                SignatureMode.TYPE -> formTextBitmap(draft.typed.trim(), signature = true)
                SignatureMode.IMAGE -> checkNotNull(picture)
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
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        if (reusable != null) {
            InkOnPaper(reusable, "Saved signature")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onUse(reusable) }) { Text("Use saved signature") }
                TextButton(onClick = { deleting = true }) { Text("Delete saved signature") }
            }
            Text("Or make a new one", style = MaterialTheme.typography.labelLarge)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SignatureMode.entries.forEach {
                ChoiceChip(selected = draft.mode == it, onClick = { draft.mode = it; error = null }, label = { Text(it.label) })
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
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("Draw your signature", style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { draft.strokes = emptyList() }, enabled = draft.strokes.isNotEmpty()) { Text("Clear") }
                }
            }
            SignatureMode.TYPE -> OutlinedTextField(draft.typed, { draft.typed = it.take(65) },
                label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            SignatureMode.IMAGE -> {
                if (photo != null) {
                    PhotoCropPreview(photo, draft.crop) { draft.crop = it }
                    Text("Drag around the signature if there is more in the picture.", style = MaterialTheme.typography.bodySmall)
                    if (picture == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else InkOnPaper(picture, "Selected signature")
                    CheckRow("Remove the paper", !draft.keepPaper,
                        detail = if (!draft.keepPaper && taken?.ink == null && taken != null) "No ink stands out here, so the picture stays as it is." else null) {
                        draft.keepPaper = !it
                    }
                }
                OutlinedButton(enabled = !importing, onClick = {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text(if (importing) "Loading image…" else if (photo == null) "Choose signature image" else "Choose another image") }
            }
        }
        CheckRow("Save for reuse on this device", draft.reuse, detail = if (reusable != null) "Replaces the saved one." else null) { draft.reuse = it }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (deleting) AppDialog("Delete the saved signature?", { deleting = false }, confirmButton = {
        TextButton(onClick = {
            deleting = false
            scope.launch {
                withContext(Dispatchers.IO) { AtomicFile(storage).delete() }
                deleted = true
            }
        }) { Text("Delete") }
    }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } }) {
        Text("It stays in the documents that you signed with it.")
    }
}

/** What came of looking for ink in a picture. */
private class InkSearch(val ink: Bitmap?)

/** The ink is dark because it goes on paper, so the paper is white in dark mode too. */
@Composable
private fun InkOnPaper(ink: Bitmap, description: String) = Image(remember(ink) { ink.asImageBitmap() }, description,
    Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(6.dp))

private fun Bitmap.cut(area: PageRegion): Bitmap {
    val left = (area.left * width).toInt().coerceIn(0, width - 1)
    val top = (area.top * height).toInt().coerceIn(0, height - 1)
    return Bitmap.createBitmap(this, left, top, (area.width * width).toInt().coerceIn(1, width - left), (area.height * height).toInt().coerceIn(1, height - top))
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
