package com.widgetpreneur.pdfprinter

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.text.Layout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

class TextPdfDraft(
    initial: String = "",
    initialName: String = "New PDF",
    val print: Boolean = false,
    val labels: Boolean = false,
    paper: PdfPaper = PdfPaper.usual(),
) {
    var saved by mutableStateOf(initial)
        private set
    var text by mutableStateOf(initial)
    val changed get() = text != saved
    var name by mutableStateOf(initialName)
    var paper by mutableStateOf(paper)
    val fileName get() = cleanName(name.trim().let { if (it.endsWith(".pdf", true)) it.dropLast(4) else it }, 155)

    /** The file in My Files that was made from this text last, and the name it got here. */
    internal var made: LibraryFile? = null
    internal var madeAs: String? = null

    internal fun markSaved(file: LibraryFile, name: String) { saved = text; made = file; madeAs = name }
}

@Composable
fun CreateTextPdfScreen(draft: TextPdfDraft, replaces: () -> LibraryFile?, submit: (replace: Boolean) -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) AppDialog("Replace “${draft.made?.file?.name}”?", { asking = false },
        { TextButton(onClick = { asking = false; submit(true) }) { Text("Replace") } },
        { TextButton(onClick = { asking = false; submit(false) }) { Text("Keep both") } }) {
        Text("The text has changed since this PDF was saved. Keep both if this is another document.")
    }
    FlowColumn {
        OutlinedTextField(draft.name, { draft.name = it.take(170) },
            label = { Text("PDF file name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.text, { draft.text = it.take(100_000) }, label = {
            Text(if (draft.labels) "Labels" else "Document text")
        }, placeholder = {
            Text(if (draft.labels) "One label per block" else if (draft.print) "Paste text from an email or another app" else "Leave empty for a blank PDF")
        }, minLines = 5, maxLines = 12, modifier = Modifier.fillMaxWidth())
        if (draft.labels) {
            Text("Separate labels with a blank line. Each sheet fits 30 labels on US Letter paper.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            SectionLabel("Paper")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (paper in PdfPaper.entries)
                    ChoiceChip(draft.paper == paper, { draft.paper = paper }, { Text(paper.label) })
            }
        }
        val label = when {
            draft.labels -> "Prepare labels"
            draft.print -> "Prepare print"
            else -> "Create PDF"
        }
        PrimaryAction(label, icon = Icons.Rounded.Description,
            enabled = draft.fileName.isNotEmpty() && (!draft.labels && !draft.print || draft.text.isNotBlank()),
            onClick = { if (replaces() != null) asking = true else submit(false) })
    }
}

internal suspend fun PdfEngine.createTextPdf(output: File, text: String, paper: PdfPaper, labels: Boolean): Int {
    val cancellation = coroutineContext
    val pdf = PdfDocument()
    val pages = OfficePages(pdf) { cancellation.ensureActive() }
    try {
        if (labels) {
            val entries = text.trim().split(Regex("(?:\\r?\\n)[\\t ]*(?:\\r?\\n)+")).filter(String::isNotBlank)
            if (entries.isEmpty()) throw FileProblem("Enter at least one label.")
            for (batch in entries.chunked(30)) {
                val canvas = pages.start(PdfPaper.LETTER.width, PdfPaper.LETTER.height)
                for ((index, text) in batch.withIndex()) {
                    val width = 189f
                    val height = 72f
                    val x = 13.5f + index % 3 * 198f
                    val y = 36f + index / 3 * 72f
                    var layout = officeLayout(listOf(OfficeRun(text, 11f, Color.BLACK)), width - 12f, Layout.Alignment.ALIGN_NORMAL)
                    if (layout.height > height - 10f) {
                        layout = officeLayout(listOf(OfficeRun(text, 8f, Color.BLACK)), width - 12f, Layout.Alignment.ALIGN_NORMAL)
                    }
                    if (layout.height > height - 10f) throw FileProblem("Label " + (index + 1) + " is too long to fit on the sheet.")
                    canvas.save()
                    canvas.translate(x + 6f, y + (height - layout.height) / 2f)
                    layout.draw(canvas)
                    canvas.restore()
                }
            }
        } else {
            val flow = OfficeFlow(pages, OfficeSheet(paper.width, paper.height, 48f, 48f, 48f, 48f))
            text.lineSequence().forEach { line ->
                cancellation.ensureActive()
                if (line.isBlank()) flow.space(13f)
                else flow.paragraph(officeLayout(listOf(OfficeRun(line)), flow.width))
            }
        }
        pages.finish()
        output.writeBy(pdf::writeTo)
        pages.shaped.addTo(output)
        check(output, FileKind.PDF)
        return pages.count
    } finally {
        pages.finish()
        pdf.close()
    }
}
