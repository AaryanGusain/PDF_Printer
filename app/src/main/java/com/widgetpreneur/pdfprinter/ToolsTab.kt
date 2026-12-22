package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal enum class PdfTool(val mode: SourceMode, val summary: String, val icon: ImageVector, val tone: ActionTone) {
    IMAGES_TO_PDF(SourceMode.IMAGES_TO_PDF, "Combine photos into one PDF", Icons.Rounded.AddPhotoAlternate, ActionTone.VIOLET),
    OFFICE_TO_PDF(SourceMode.OFFICE_TO_PDF, "Convert Word, Excel, PowerPoint, or text", Icons.Rounded.Article, ActionTone.APRICOT),
    PDF_TO_IMAGES(SourceMode.PDF_TO_IMAGES, "Save pages as JPEGs", Icons.Rounded.PhotoLibrary, ActionTone.MINT),
    EDIT(SourceMode.EDIT, "Add text and organize pages", Icons.Rounded.EditNote, ActionTone.PDF_RED),
    FILL(SourceMode.FILL, "Fill forms and place signatures", Icons.Rounded.Draw, ActionTone.VIOLET),
    EXPORT_EDITABLE(SourceMode.EXPORT_EDITABLE, "Export Word, Excel, slides, or text", Icons.Rounded.Article, ActionTone.INDIGO),
    MERGE(SourceMode.MERGE, "Combine multiple PDFs", Icons.Rounded.LibraryAdd, ActionTone.INDIGO),
    EXTRACT(SourceMode.EXTRACT, "Save selected pages", Icons.Rounded.FileCopy, ActionTone.ROSE),
    COMPRESS(SourceMode.COMPRESS, "Make scans and PDFs smaller", Icons.Rounded.Compress, ActionTone.AQUA),
}

@Composable
internal fun ToolsTab(onTool: (SourceMode) -> Unit, create: () -> Unit, web: () -> Unit, history: () -> Unit) {
    FlowColumn {
        SectionLabel("Work with PDFs")
        ActionRow("Create a PDF", "Start with blank paper or typed text", Icons.Rounded.EditNote, tone = ActionTone.APRICOT,
            onClick = create)
        ToolPair(PdfTool.FILL, PdfTool.EDIT, onTool)
        ToolPair(PdfTool.MERGE, PdfTool.EXTRACT, onTool)
        ActionRow(PdfTool.COMPRESS.mode.title, PdfTool.COMPRESS.summary, PdfTool.COMPRESS.icon,
            tone = PdfTool.COMPRESS.tone) { onTool(SourceMode.COMPRESS) }
        Spacer(Modifier.size(6.dp))
        SectionLabel("Convert")
        ActionRow(PdfTool.OFFICE_TO_PDF.mode.title, PdfTool.OFFICE_TO_PDF.summary, PdfTool.OFFICE_TO_PDF.icon,
            tone = PdfTool.OFFICE_TO_PDF.tone) { onTool(SourceMode.OFFICE_TO_PDF) }
        ToolPair(PdfTool.IMAGES_TO_PDF, PdfTool.PDF_TO_IMAGES, onTool)
        ActionRow(PdfTool.EXPORT_EDITABLE.mode.title, PdfTool.EXPORT_EDITABLE.summary, PdfTool.EXPORT_EDITABLE.icon,
            tone = PdfTool.EXPORT_EDITABLE.tone) { onTool(SourceMode.EXPORT_EDITABLE) }
        ActionRow("Web page to PDF", "Open a page and save it through Android printing", Icons.Rounded.Article,
            tone = ActionTone.AQUA, onClick = web)
        ActionRow("Conversion History", "Open and share previous exports", Icons.Rounded.History,
            tone = ActionTone.AQUA, onClick = history)
    }
}

@Composable
private fun ToolPair(first: PdfTool, second: PdfTool, open: (SourceMode) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.35f) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionRow(first.mode.title, first.summary, first.icon, tone = first.tone) { open(first.mode) }
                ActionRow(second.mode.title, second.summary, second.icon, tone = second.tone) { open(second.mode) }
            }
        } else {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolCard(first, Modifier.weight(1f).fillMaxHeight()) { open(first.mode) }
                ToolCard(second, Modifier.weight(1f).fillMaxHeight()) { open(second.mode) }
            }
        }
    }
}

@Composable
private fun ToolCard(tool: PdfTool, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val tone = tool.tone.colors()
    val surface = MaterialTheme.colorScheme.surface
    Column(
        modifier.clip(shape).background(lerp(surface, tone.container, .46f))
            .border(1.dp, lerp(MaterialTheme.colorScheme.outlineVariant, tone.container, .5f), shape)
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 122.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            IconBox(tool.icon, 42.dp, tool.tone)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = tone.ink)
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(tool.mode.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            Text(tool.summary, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
