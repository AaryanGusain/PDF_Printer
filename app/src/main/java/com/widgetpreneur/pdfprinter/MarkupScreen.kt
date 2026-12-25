package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class MarkupTool(val label: String, val icon: ImageVector, val instruction: String) {
    HIGHLIGHT("Highlight", Icons.Rounded.Highlight, "Drag over text or an area."),
    DRAW("Draw", Icons.Rounded.Draw, "Drag your finger to draw."),
    COMMENT("Comment", Icons.AutoMirrored.Rounded.Comment, "Tap the page to add or edit a comment."),
}

@Composable
fun MarkupScreen(document: OpenDocument, session: MarkupSession, model: WorkspaceModel) {
    var tool by remember(session) { mutableStateOf(MarkupTool.HIGHLIGHT) }
    var highlightColor by remember(session) { mutableStateOf(MarkupColor.YELLOW) }
    var inkColor by remember(session) { mutableStateOf(MarkupColor.INDIGO) }
    var textPages by remember(session) { mutableStateOf<List<PdfTextPage>>(emptyList()) }
    var showComments by remember(session) { mutableStateOf(false) }
    val page = session.page
    val preview = loadPreview(session.base, page) { model.engine.thumbnail(session.base, page, 1500) }
    val comments = session.marks.filterIsInstance<PdfMarkup.Comment>()

    LaunchedEffect(session.base) {
        textPages = try {
            withContext(Dispatchers.IO) { model.engine.indexPdf(session.base, recognizeScans = false) }.pages
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            emptyList()
        }
    }

    PageWorkspace(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), above = {
        FlowRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { session.page-- }, enabled = page > 0) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Previous page")
                }
                Text("Page " + (page + 1) + " of " + document.pages, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                IconButton(onClick = { session.page++ }, enabled = page + 1 < document.pages) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Next page")
                }
            }
            Row {
                IconButton(enabled = session.canUndo, onClick = session::undo) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Undo")
                }
                IconButton(enabled = session.canRedo, onClick = session::redo) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, "Redo")
                }
                IconButton(onClick = { showComments = true }) {
                    Icon(Icons.AutoMirrored.Rounded.Comment, if (comments.isEmpty()) "View comments" else
                        "View comments (" + comments.size + ")")
                }
            }
        }

        BoxWithConstraints {
            val words = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge
            // Without room for all three names, every tool shows only its picture. The line below the page says what the chosen one does.
            // A chip is three gaps of 8 dp, a picture of 16 dp and 8 dp at its end wider than its name.
            val room = with(LocalDensity.current) { ((maxWidth - 12.dp) / 3 - 48.dp).toPx() }
            val named = MarkupTool.entries.all { words.measure(it.label, style, softWrap = false, maxLines = 1).size.width <= room }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (option in MarkupTool.entries) {
                    FilterChip(selected = tool == option, onClick = { tool = option },
                        label = {
                            if (named) Text(option.label, maxLines = 1)
                            else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Icon(option.icon, option.label, Modifier.size(24.dp)) }
                        },
                        leadingIcon = if (named) ({ Icon(option.icon, null, Modifier.size(16.dp)) }) else null,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                }
            }
        }

    }, page = { room ->
        Box(room.clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), contentAlignment = Alignment.Center) {
            val bitmap = preview.image
            if (bitmap == null) PreviewStatus(preview)
            else FittedPdfPage(bitmap, "Markup page " + (page + 1)) {
                MarkupCanvas(
                    session = session, tool = tool, page = page, highlight = highlightColor, ink = inkColor,
                    lines = textPages.getOrNull(page)?.lines.orEmpty(), onComment = { point ->
                        val nearby = comments.firstOrNull { comment ->
                            comment.page == page && Offset(comment.anchor.x - point.x,
                                comment.anchor.y - point.y).getDistance() <= .042f
                        }
                        session.editing = Draft(nearby ?: PdfMarkup.Comment(page, point, ""), nearby?.text.orEmpty())
                    },
                )
            }
        }

    }, below = {
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(tool.instruction, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (tool) {
                MarkupTool.HIGHLIGHT -> ColorChoices(
                    listOf(MarkupColor.YELLOW, MarkupColor.MINT, MarkupColor.PINK), highlightColor, "highlight"
                ) { highlightColor = it }
                MarkupTool.DRAW -> ColorChoices(
                    listOf(MarkupColor.INDIGO, MarkupColor.BLACK, MarkupColor.BLUE), inkColor, "ink"
                ) { inkColor = it }
                MarkupTool.COMMENT -> TextButton(enabled = preview.image != null, onClick = {
                    session.editing = Draft(PdfMarkup.Comment(page, PagePoint(.5f, .5f), ""))
                }) { Text("Add at center") }
            }
        }
        PrimaryAction("Save marked-up copy", icon = Icons.Rounded.Save, enabled = session.dirty) {
            model.saveMarkup(document, session)
        }
    })

    session.editing?.let { draft ->
        val comment = draft.subject
        val saved = comments.any { it.id == comment.id }
        MarkupCommentDialog(draft, saved, onDismiss = { session.editing = null }, onSave = { text ->
            session.change(if (saved) session.marks.map { if (it.id == comment.id) comment.copy(text = text) else it }
                else session.marks + comment.copy(text = text))
            session.editing = null
        }, onDelete = {
            session.change(session.marks.filterNot { it.id == comment.id })
            session.editing = null
        })
    }
    if (showComments) {
        AppDialog("Comments", { showComments = false }, scrolls = false,
            confirmButton = { TextButton(onClick = { showComments = false }) { Text("Done") } }) {
            if (comments.isEmpty()) Text("No comments yet.")
            else LazyColumn {
                items(comments.sortedBy { it.page }, key = { it.id }) { comment ->
                    Column(Modifier.fillMaxWidth().clickable {
                        session.page = comment.page
                        showComments = false
                        session.editing = Draft(comment, comment.text)
                    }.padding(vertical = 10.dp)) {
                        Text("Page " + (comment.page + 1), fontWeight = FontWeight.Bold)
                        Text(comment.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorChoices(colors: List<MarkupColor>, current: MarkupColor, kind: String, onChoose: (MarkupColor) -> Unit) {
    Row {
        for (color in colors) {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { onChoose(color) }
                .semantics { contentDescription = color.label + " " + kind; selected = color == current },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(29.dp).border(if (color == current) 2.dp else 0.dp,
                    if (color == current) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
                    .padding(4.dp).background(color.composeColor, CircleShape))
            }
        }
    }
}

@Composable
private fun MarkupCommentDialog(draft: Draft<PdfMarkup.Comment>, saved: Boolean, onDismiss: () -> Unit,
                                onSave: (String) -> Unit, onDelete: () -> Unit) {
    AppDialog(if (saved) "Edit comment" else "Add comment", onDismiss, closeOutside = false,
        confirmButton = { TextButton(enabled = draft.text.isNotBlank(), onClick = { onSave(draft.text.trim()) }) { Text("Save comment") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) {
        OutlinedTextField(draft.text, { draft.text = it.take(1000) }, label = { Text("Comment text") },
            minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
        if (saved) TextButton(onClick = onDelete) { Text("Delete comment", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun MarkupCanvas(session: MarkupSession, tool: MarkupTool, page: Int, highlight: MarkupColor, ink: MarkupColor,
                         lines: List<List<PdfWord>>, onComment: (PagePoint) -> Unit) {
    val points = remember(page, tool) { mutableStateListOf<PagePoint>() }
    val currentLines by rememberUpdatedState(lines)
    val currentComment by rememberUpdatedState(onComment)
    val input = if (tool == MarkupTool.COMMENT) Modifier.pointerInput(page) {
        detectTapGestures { currentComment(it.normalized(size)) }
    } else Modifier.pointerInput(page, tool, highlight, ink) {
        detectStrokes(
            onStart = { points.clear(); points.add(it.normalized(size)) },
            onCancel = { points.clear() },
            onEnd = { moved ->
                // A dot is a line too short to see, with round ends. Highlighting needs a real drag.
                if (points.size == 1) points.add(points.single().let { it.copy(x = if (it.x < .5f) it.x + .0005f else it.x - .0005f) })
                if (moved || tool == MarkupTool.DRAW) {
                    val mark = if (tool == MarkupTool.HIGHLIGHT) {
                        PdfMarkup.Highlight(page, highlightRegions(points, currentLines), highlight)
                    } else {
                        PdfMarkup.Ink(page, points.toList(), ink)
                    }
                    session.change(session.marks + mark)
                }
                points.clear()
            },
            onMove = { position ->
                val point = position.normalized(size)
                if (points.lastOrNull() != point) {
                    if (points.size < 4000) points.add(point) else points[points.lastIndex] = point
                }
            },
        )
    }

    Canvas(Modifier.fillMaxSize().then(input)) {
        for (mark in session.marks) {
            if (mark.page != page) continue
            when (mark) {
                is PdfMarkup.Highlight -> for (region in mark.regions) paintRegion(region, mark.color.composeColor.copy(alpha = .46f))
                is PdfMarkup.Ink -> paintInk(mark.points, mark.color.composeColor)
                is PdfMarkup.Comment -> paintPin(mark.anchor)
            }
        }
        if (points.size > 1) {
            if (tool == MarkupTool.HIGHLIGHT) {
                for (region in highlightRegions(points, lines)) paintRegion(region, highlight.composeColor.copy(alpha = .46f))
            } else if (tool == MarkupTool.DRAW) paintInk(points, ink.composeColor)
        }
    }
}

private fun highlightRegions(points: List<PagePoint>, lines: List<List<PdfWord>>): List<PageRegion> {
    val span = PageRegion.around(listOf(points.first(), points.last()))
    val paddingX = ((.008f - span.width) / 2f).coerceAtLeast(0f)
    val paddingY = ((.019f - span.height) / 2f).coerceAtLeast(0f)
    val area = PageRegion(span.left - paddingX, span.top - paddingY, span.right + paddingX, span.bottom + paddingY).bounded()
    val text = lines.mapNotNull { line ->
        val words = line.filter { it.bounds.overlaps(area) }
        if (words.isEmpty()) null else PageRegion.around(words.flatMap { it.bounds.corners })
    }
    return text.ifEmpty { listOf(area) }
}

private fun Offset.normalized(size: IntSize) =
    PagePoint((x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f), (y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f))

private val MarkupColor.composeColor get() = Color(0xFF000000.toInt() or rgb)

private fun DrawScope.paintInk(points: List<PagePoint>, color: Color) {
    if (points.size < 2) return
    val path = Path().apply {
        moveTo(points.first().x * size.width, points.first().y * size.height)
        for (index in 1 until points.size) lineTo(points[index].x * size.width, points[index].y * size.height)
    }
    drawPath(path, color, style = Stroke(size.minDimension * .0048f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.paintPin(anchor: PagePoint) {
    val center = Offset(anchor.x * size.width, anchor.y * size.height)
    val radius = size.minDimension * .016f
    drawCircle(MarkupColor.INDIGO.composeColor, radius, center)
    drawLine(Color.White, center + Offset(-radius * .51f, -radius * .18f),
        center + Offset(radius * .51f, -radius * .18f), strokeWidth = radius * .17f)
    drawLine(Color.White, center + Offset(-radius * .51f, radius * .20f),
        center + Offset(radius * .21f, radius * .20f), strokeWidth = radius * .17f)
}
