package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.Xml
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.ArrayDeque
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

internal data class OfficePdfResult(val pages: Int, val notes: List<String>)

internal fun validateOfficeInput(source: File) {
    val format = ExportFormat.forFile(source) ?: throw FileProblem("Choose a DOCX, XLSX, PPTX, TXT, or CSV file.")
    if (!source.isFile) throw FileProblem("This file is no longer available.")
    val fallback = when (format) {
        ExportFormat.WORD -> "word/document.xml"
        ExportFormat.EXCEL -> "xl/workbook.xml"
        ExportFormat.POWERPOINT -> "ppt/presentation.xml"
        else -> return
    }
    try {
        OfficePackage(source) {}.use { office ->
            if (!office.contains(office.mainPart(fallback))) {
                throw FileProblem("The selected file does not contain a readable " + format.label + " document.")
            }
        }
    } catch (_: ZipException) {
        throw FileProblem("This Office file is damaged or password-protected.")
    }
}

internal suspend fun PdfEngine.officeToPdf(source: File, output: File, paper: PdfPaper, fit: SheetFit = SheetFit.READABLE): OfficePdfResult {
    val format = ExportFormat.forFile(source) ?: throw FileProblem("Choose a DOCX, XLSX, PPTX, TXT, or CSV file.")
    val job = coroutineContext
    val pdf = PdfDocument()
    try {
        val notes = linkedSetOf<String>()
        val outputPages = OfficePages(pdf) { job.ensureActive() }
        try {
            when (format) {
                ExportFormat.TEXT -> {
                    val flow = OfficeFlow(outputPages, OfficeSheet(paper.width, paper.height, 48f, 48f, 48f, 48f))
                    readOfficeText(source, 8 * 1024 * 1024).removeSuffix("\n").removeSuffix("\r").lineSequence().forEach { line ->
                        job.ensureActive()
                        flow.paragraph(officeLayout(listOf(OfficeRun(line)), flow.width))
                    }
                    flow.finish()
                }
                ExportFormat.CSV -> renderDelimitedSheet(source, outputPages, paper, notes, fit)
                else -> OfficePackage(source) { job.ensureActive() }.use { office ->
                    when (format) {
                        ExportFormat.WORD -> renderWord(office, outputPages, paper, notes)
                        ExportFormat.EXCEL -> renderWorkbook(office, outputPages, paper, notes, fit)
                        ExportFormat.POWERPOINT -> renderSlides(office, outputPages, notes)
                        else -> error("Unexpected format")
                    }
                }
            }
            job.ensureActive()
            if (outputPages.count == 0) throw FileProblem("There are no visible pages to convert.")
            output.writeBy(pdf::writeTo)
            outputPages.shaped.addTo(output)
        } catch (problem: ZipException) {
            throw FileProblem("This Office file is damaged or password-protected.")
        } finally {
            outputPages.finish()
        }
        check(output, FileKind.PDF)
        return OfficePdfResult(outputPages.count, notes.toList())
    } finally { pdf.close() }
}

/** Text files carry no encoding of their own: honour a byte order mark, then UTF-8, then the Windows code page. */
internal fun readOfficeText(source: File, maximum: Int): String {
    val bytes = source.inputStream().limited(maximum).use { it.readBytes() }
    fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    return when {
        starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            // A cut-off or damaged UTF-8 file still has more good characters than bad ones.
            val repaired = String(bytes, Charsets.UTF_8)
            val broken = repaired.count { it == '\uFFFD' }
            if (repaired.count { it.code > 127 } > 2 * broken) repaired else String(bytes, charset("windows-1252"))
        }
    }
}

internal data class OfficeNode(
    val name: String,
    val attributes: Map<String, String>,
    val children: List<OfficeNode>,
    val text: String,
) {
    operator fun get(name: String) = attributes[name].orEmpty()
    fun child(name: String): OfficeNode? = children.firstOrNull { it.name == name }
    fun children(name: String): List<OfficeNode> = children.filter { it.name == name }
    fun descendants(name: String): Sequence<OfficeNode> =
        children.asSequence().flatMap { node ->
            if (node.name == name) sequenceOf(node) + node.descendants(name) else node.descendants(name)
        }
    fun flag(name: String) = this[name] in setOf("1", "true", "on")
    fun number(name: String): Float? = this[name].toFloatOrNull()?.takeIf(Float::isFinite)
    fun isOn() = get("val") !in setOf("0", "false", "off", "none")
}

internal data class OfficeRelation(val id: String, val category: String, val target: String)

internal class OfficePackage(source: File, private val ensureActive: () -> Unit) : AutoCloseable {
    private val archive = ZipFile(source)

    override fun close() = archive.close()

    fun contains(part: String) = archive.getEntry(part) != null

    fun xml(part: String): OfficeNode? {
        ensureActive()
        return archive.getEntry(part)?.let { entry ->
            archive.getInputStream(entry).limited(48 * 1024 * 1024).use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                parser.setInput(input, null)
                while (parser.eventType != XmlPullParser.START_TAG && parser.eventType != XmlPullParser.END_DOCUMENT) parser.next()
                if (parser.eventType != XmlPullParser.START_TAG) null
                else {
                    var budget = 650_000
                    readOfficeNode(parser) {
                        if (budget-- <= 0) throw FileProblem("This Office file contains too many elements.")
                        if (budget % 256 == 0) ensureActive()
                    }
                }
            }
        }
    }

    fun relations(part: String): List<OfficeRelation> {
        val folder = part.substringBeforeLast('/', "")
        val name = part.substringAfterLast('/')
        val sidecar = if (folder.isEmpty()) "_rels/$name.rels" else "$folder/_rels/$name.rels"
        return xml(sidecar)?.children("Relationship").orEmpty().mapNotNull { relation ->
            if (relation["TargetMode"].equals("External", ignoreCase = true)) return@mapNotNull null
            resolveOfficePath(folder, relation["Target"])?.let { path ->
                OfficeRelation(relation["Id"], relation["Type"].substringAfterLast('/'), path)
            }
        }
    }

    fun mainPart(fallback: String): String = relations("").firstOrNull { it.category == "officeDocument" }?.target ?: fallback

    fun bitmap(part: String): Bitmap? {
        ensureActive()
        val entry = archive.getEntry(part) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        archive.getInputStream(entry).limited(30 * 1024 * 1024).use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > 2400) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return archive.getInputStream(entry).limited(30 * 1024 * 1024).use { BitmapFactory.decodeStream(it, null, options) }
    }
}

private fun readOfficeNode(parser: XmlPullParser, checkBudget: () -> Unit): OfficeNode {
    checkBudget()
    if (parser.depth > 90) throw FileProblem("This Office file has an invalid document structure.")
    val name = parser.name
    val attributes = buildMap {
        for (index in 0 until parser.attributeCount) {
            val key = parser.getAttributeName(index)
            val prefix = parser.getAttributePrefix(index)
            val value = parser.getAttributeValue(index)
            if (!prefix.isNullOrEmpty()) {
                put("$prefix:$key", value)
                if (parser.getAttributeNamespace(index).endsWith("/relationships")) put("rel:$key", value)
            }
            putIfAbsent(key, value)
        }
    }
    val children = mutableListOf<OfficeNode>()
    val text = StringBuilder()
    while (true) {
        when (parser.next()) {
            XmlPullParser.START_TAG -> children += readOfficeNode(parser, checkBudget)
            XmlPullParser.TEXT -> text.append(parser.text)
            XmlPullParser.END_TAG -> return OfficeNode(name, attributes, children, text.toString())
            XmlPullParser.END_DOCUMENT -> throw FileProblem("This Office file contains incomplete document data.")
        }
    }
}

private fun resolveOfficePath(folder: String, target: String): String? {
    if (target.isBlank() || target.contains(':') || target.contains('\\')) return null
    val decoded = android.net.Uri.decode(target)
    if (decoded.contains(':') || decoded.contains('\\')) return null
    val segments = ArrayDeque<String>()
    val path = if (decoded.startsWith('/') || folder.isEmpty()) decoded else "$folder/$decoded"
    for (piece in path.split('/')) {
        when (piece) {
            "", "." -> Unit
            ".." -> if (segments.pollLast() == null) return null
            else -> segments.addLast(piece)
        }
    }
    return segments.joinToString("/").takeIf(String::isNotEmpty)
}

internal fun InputStream.limited(maximum: Int): InputStream = object : FilterInputStream(this) {
    private var total = 0L
    override fun read(): Int = super.read().also { if (it != -1) charge(1L) }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        super.read(bytes, offset, length).also { if (it > 0) charge(it.toLong()) }

    override fun skip(count: Long): Long = super.skip(count.coerceAtLeast(0L)).also(::charge)

    private fun charge(count: Long) {
        total += count
        if (total > maximum) throw FileProblem("An Office file component is too large to convert on this device.")
    }
}

internal class OfficePages(private val pdf: PdfDocument, private val checkActive: () -> Unit) {
    private var page: PdfDocument.Page? = null
    var count = 0
        private set
    val shaped = ShapedText()

    fun start(width: Float, height: Float): Canvas {
        checkActive()
        finish()
        if (count >= 500) throw FileProblem("This conversion would create more than 500 PDF pages.")
        val info = PdfDocument.PageInfo.Builder(width.roundToInt().coerceIn(72, 2400),
            height.roundToInt().coerceIn(72, 2400), ++count).create()
        val next = pdf.startPage(info)
        page = next
        return next.canvas.apply { drawColor(Color.WHITE); shaped.startPage(this) }
    }

    fun finish() {
        page?.let(pdf::finishPage)
        page = null
    }
}

internal data class OfficeSheet(val width: Float, val height: Float, val left: Float, val top: Float,
                                val right: Float, val bottom: Float)

internal class OfficeFlow(private val pages: OfficePages, private val sheet: OfficeSheet) {
    val width = sheet.width - sheet.left - sheet.right
    val left get() = sheet.left
    val usableHeight get() = sheet.height - sheet.top - sheet.bottom
    private val end get() = sheet.height - sheet.bottom
    private var canvas = pages.start(sheet.width, sheet.height)
    private var cursor = sheet.top

    fun newPage() {
        if (cursor <= sheet.top) return
        canvas = pages.start(sheet.width, sheet.height)
        cursor = sheet.top
    }

    fun space(height: Float) {
        cursor = (cursor + height).coerceIn(sheet.top, end)
    }

    fun block(height: Float, draw: (Canvas, Float, Float) -> Unit) {
        val actual = height.coerceIn(1f, usableHeight)
        if (cursor + actual > end) newPage()
        canvas.save()
        canvas.clipRect(sheet.left, cursor, sheet.left + width, cursor + actual)
        draw(canvas, cursor, actual)
        canvas.restore()
        cursor += actual
    }

    fun paragraph(layout: StaticLayout, indent: Float = 0f) {
        var line = 0
        while (line < layout.lineCount) {
            val top = layout.getLineTop(line)
            var next = line
            while (next < layout.lineCount && layout.getLineTop(next + 1) - top <= end - cursor) next++
            if (next == line && cursor > sheet.top) {
                newPage()
                continue
            }
            if (next == line) next++
            val height = layout.getLineTop(next) - top
            val visible = height.toFloat().coerceAtMost(end - cursor)
            canvas.save()
            canvas.clipRect(sheet.left + indent, cursor, sheet.left + indent + layout.width, cursor + visible)
            canvas.translate(sheet.left + indent, cursor - top)
            layout.draw(canvas)
            canvas.restore()
            cursor += visible
            line = next
            if (line < layout.lineCount) newPage()
        }
    }

    fun finish() = pages.finish()
}

internal data class OfficeRun(
    val text: String, val size: Float = 11f, val foreground: Int = Color.BLACK, val bold: Boolean = false,
    val italic: Boolean = false, val underline: Boolean = false, val family: String = "sans-serif",
)

private fun officeText(runs: List<OfficeRun>): SpannableStringBuilder {
    val text = SpannableStringBuilder()
    for (run in runs) {
        if (run.text.isEmpty()) continue
        val start = text.length
        text.append(run.text)
        val end = text.length
        fun span(style: Any) = text.setSpan(style, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span(AbsoluteSizeSpan(run.size.roundToInt().coerceIn(5, 250)))
        span(ForegroundColorSpan(run.foreground))
        span(TypefaceSpan(run.family))
        if (run.bold || run.italic) span(StyleSpan((if (run.bold) Typeface.BOLD else 0) or (if (run.italic) Typeface.ITALIC else 0)))
        if (run.underline) span(UnderlineSpan())
    }
    return text
}

internal fun officeTextWidth(run: OfficeRun): Float = Layout.getDesiredWidth(officeText(listOf(run)), TextPaint(Paint.ANTI_ALIAS_FLAG).withSeparateLetters())

internal fun officeLayout(runs: List<OfficeRun>, width: Float, alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
                         spacing: Float = 1.08f, fallbackSize: Float = 11f): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).withSeparateLetters().apply { textSize = fallbackSize; color = Color.BLACK }
    val text = officeText(runs).withShapedWords(paint, width)
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.roundToInt().coerceAtLeast(1))
        .setAlignment(alignment).setIncludePad(false).setLineSpacing(0f, spacing).build()
}

internal fun officeColor(hex: String): Int? {
    val value = hex.trim().removePrefix("#")
    if (value.length != 6 && value.length != 8) return null
    return value.takeLast(6).toIntOrNull(16)?.let { Color.BLACK or it }
}

/** Lighter and darker variants of a theme colour change its luminance and keep its hue. */
internal fun officeLuminance(color: Int, change: (Float) -> Float): Int {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color, hsl)
    hsl[2] = change(hsl[2]).coerceIn(0f, 1f)
    return ColorUtils.HSLToColor(hsl)
}

internal fun officeFamily(name: String, default: String = "sans-serif"): String {
    val font = name.lowercase()
    return when {
        font.isBlank() -> default
        "courier" in font || "mono" in font || "consolas" in font -> "monospace"
        "times" in font || "cambria" in font || "garamond" in font || font == "georgia" -> "serif"
        else -> "sans-serif"
    }
}

/** A list number in Word's naming: decimal, lowerLetter, upperLetter, lowerRoman or upperRoman. */
internal fun officeNumber(value: Int, format: String): String = when {
    value < 1 -> value.toString()
    format == "decimalZero" -> value.toString().padStart(2, '0')
    format == "lowerLetter" || format == "upperLetter" -> {
        // Lists run a to z, then aa, bb and so on.
        val letter = 'a' + (value - 1) % 26
        letter.toString().repeat(((value - 1) / 26 + 1).coerceAtMost(12))
    }
    format == "lowerRoman" || format == "upperRoman" -> {
        var rest = value.coerceAtMost(3999)
        listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix",
            5 to "v", 4 to "iv", 1 to "i").joinToString("") { (size, text) -> text.repeat(rest / size).also { rest %= size } }
    }
    else -> value.toString()
}.let { if (format.startsWith("upper")) it.uppercase() else it }

internal fun officeAlignment(value: String) = when (value) {
    "center", "ctr", "centerContinuous" -> Layout.Alignment.ALIGN_CENTER
    "right", "r", "end" -> Layout.Alignment.ALIGN_OPPOSITE
    else -> Layout.Alignment.ALIGN_NORMAL
}
