package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun UnlockPdfScreen(route: Route.UnlockPdf, unlock: (String) -> Unit) {
    var password by remember(route) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun submit() { focus.clearFocus(); unlock(password) }
    FlowColumn {
        IconBox(Icons.Rounded.Lock, 54.dp, ActionTone.VIOLET)
        SectionLabel(route.item.title)
        Text(if (route.sealed != null) "Enter the password again to go back to where you were in this PDF."
            else if (route.owner) "Enter the owner password to manage protection or redact this PDF."
            else if (route.forPrint) "Enter the password for this PDF before sending it to a printer."
            else if (route.mode != SourceMode.OPEN) "Enter the password for this PDF to continue with “${route.mode.title}”."
            else "Enter the password to view the document.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        SecretField(password, {
            password = it
            route.passwordError = null
        }, if (route.owner) "Owner password" else "PDF password", route.passwordError, ImeAction.Done) {
            if (password.isNotEmpty()) submit()
        }
        PrimaryAction(if (route.forPrint) "Unlock and prepare print" else "Unlock PDF",
            icon = Icons.Rounded.Lock, enabled = password.isNotEmpty(), onClick = ::submit)
    }
}

@Composable
internal fun ProtectPdfScreen(document: OpenDocument, save: (String) -> Unit) {
    var password by remember(document.file) { mutableStateOf("") }
    var confirm by remember(document.file) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val valid = usableNewPassword(password) && password == confirm
    FlowColumn {
        IconBox(Icons.Rounded.Lock, 54.dp, ActionTone.VIOLET)
        SectionLabel(document.title)
        Text("Save an encrypted copy that asks for a password when opened.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (document.signed || document.security?.signed == true) Text("A rewritten copy may invalidate digital signatures.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SecretField(password, { password = it }, "New password",
            if (password.isNotEmpty() && !usableNewPassword(password)) "Enter a password of up to 127 UTF-8 bytes." else null,
            ImeAction.Next)
        SecretField(confirm, { confirm = it }, "Confirm password",
            if (confirm.isNotEmpty() && password != confirm) "The passwords don’t match." else null, ImeAction.Done) {
            if (valid) { focus.clearFocus(); save(password) }
        }
        PrimaryAction("Save protected copy", icon = Icons.Rounded.Password, enabled = valid) {
            focus.clearFocus()
            save(password)
        }
    }
}

@Composable
private fun SecretField(value: String, update: (String) -> Unit, label: String, error: String? = null,
                        action: ImeAction, onDone: () -> Unit = {}) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(value, { update(it.take(1024)) }, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = true, isError = error != null, supportingText = error?.let { message -> { Text(message) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = action),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    if (show) "Hide password" else "Show password")
            }
        })
}

class RedactionSession {
    var boxes by mutableStateOf<List<Pair<Int, PageRegion>>>(emptyList())
        private set
    var page by mutableIntStateOf(0)
    val marks get() = boxes.groupBy({ it.first }, { it.second })
    val count get() = boxes.size

    fun add(page: Int, region: PageRegion) { boxes = boxes + (page to region) }
    fun undo() { if (boxes.isNotEmpty()) boxes = boxes.dropLast(1) }
    fun clear(page: Int) { boxes = boxes.filterNot { it.first == page } }
}

@Composable
internal fun RedactPdfScreen(document: OpenDocument, session: RedactionSession, engine: PdfEngine, save: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val page = session.page
    val preview = loadPreview(document.file, page) { engine.thumbnail(document.file, page, 1900) }
    val regions = session.marks[page].orEmpty()
    var start by remember(page) { mutableStateOf<PagePoint?>(null) }
    var drag by remember(page) { mutableStateOf<PageRegion?>(null) }
    val overlay = Color(0xFF251A37)

    PageWorkspace(Modifier.padding(horizontal = 15.dp, vertical = 9.dp), spacing = 9.dp, above = {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { session.page-- }, enabled = page > 0) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Previous page")
            }
            Text("Page " + (page + 1) + " of " + document.pages, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            IconButton(onClick = { session.page++ }, enabled = page + 1 < document.pages) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Next page")
            }
        }
    }, page = { room ->
        Box(room.clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap == null) PreviewStatus(preview)
            else FittedPdfPage(bitmap, "Redaction page " + (page + 1)) {
                Canvas(Modifier.fillMaxSize().pointerInput(page) {
                    fun Offset.point() = PagePoint((x / size.width).coerceIn(0f, 1f), (y / size.height).coerceIn(0f, 1f))
                    detectStrokes(onStart = { start = it.point() }, onMove = { position ->
                        start?.let { drag = PageRegion.around(listOf(it, position.point())) }
                    }, onEnd = {
                        val marked = drag
                        if (marked != null && marked.width >= .007f && marked.height >= .005f) session.add(page, marked)
                        drag = null
                        start = null
                    }, onCancel = { drag = null; start = null })
                }) {
                    for (region in regions + listOfNotNull(drag)) {
                        paintRegion(region, overlay.copy(alpha = .86f))
                        drawRect(Color.Black, Offset(region.left * size.width, region.top * size.height),
                            Size(region.width * size.width, region.height * size.height), style = Stroke(width = 1.5.dp.toPx()))
                    }
                }
            }
        }
    }, below = {
        Text(if (session.count == 0) "Drag a box over each area to remove."
            else if (session.count == 1) "1 area marked" else session.count.toString() + " areas marked",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton(enabled = session.count > 0, onClick = session::undo) { Text("Undo last") }
            TextButton(enabled = regions.isNotEmpty(), onClick = { session.clear(page) }) { Text("Clear page") }
        }
        PrimaryAction("Save redacted copy", enabled = session.count > 0 && preview.image != null) { confirm = true }
    })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Apply permanent redaction?") },
        text = { Text("The new PDF contains only page images with the marked areas removed. Searchable text, links, form fields, and hidden document data are removed from the copy.") },
        confirmButton = { TextButton(onClick = { confirm = false; save() }) { Text("Apply and save") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
