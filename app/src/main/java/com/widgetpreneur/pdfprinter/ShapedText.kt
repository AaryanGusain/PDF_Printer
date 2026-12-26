package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import java.io.File
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Scripts in which letters join, stack or change places, from Devanagari to Khmer. */
private val shapedScripts = listOf(0x0900..0x109F, 0x1780..0x17FF, 0x1CD0..0x1CFF, 0xA8E0..0xA8FF)

/** What can be drawn as an outline, from left to right. Emoji are pictures, and Arabic and Hebrew come out right without help. */
private fun hasOutline(code: Int) = code < 0x2190 && code !in 0x0590..0x08FF || code in 0xA8E0..0xA8FF

/** One word on a page, letter by letter with the advance of each. [place] leads from the word to the page, in points from the top left corner. */
private class ShapedWord(val letters: List<Pair<String, Float>>, val size: Float, val x: Float, val baseline: Float, val place: FloatArray)

/** The pages that are being drawn for a PDF. */
private val openPages = WeakHashMap<Canvas, MutableList<ShapedWord>>()

/**
 * Android's PDF writer notes one character for each shape that it draws. In Hindi and its relatives a shape can stand for several
 * characters, or for one that is read later, so their words could not be found or copied. Such words are drawn as outlines instead,
 * and their real text is laid over them where nobody sees it, as in a scan with recognized text.
 */
internal class ShapedText {
    private val pages = mutableListOf<List<ShapedWord>>()

    fun startPage(canvas: Canvas) {
        val words = mutableListOf<ShapedWord>()
        pages.add(words)
        synchronized(openPages) { openPages[canvas] = words }
    }

    /** Completes the finished [file]. */
    fun addTo(file: File) {
        if (pages.all { it.isEmpty() } && !chineseWasWritten) return
        val complete = File(file.parentFile, file.name + ".text")
        try {
            PDDocument.load(file).use { pdf ->
                addTo(pdf)
                pdf.save(complete)
            }
            if (!complete.renameTo(file)) throw FileProblem("Couldn’t save this file.")
        } finally { complete.delete() }
    }

    fun addTo(pdf: PDDocument) {
        if (chineseWasWritten) pdf.nameUsualCharacters()
        val letters = LetterFonts(pdf)
        for ((index, words) in pages.withIndex()) {
            if (words.isEmpty()) continue
            val page = pdf.getPage(index)
            val box = page.mediaBox
            val layer = PDFormXObject(pdf).apply { bBox = PDRectangle(box.width, box.height) }
            val used = PDResources()
            layer.cosObject.createOutputStream(COSName.FLATE_DECODE).bufferedWriter(Charsets.US_ASCII).use { out ->
                out.write("1 0 0 -1 0 ${box.height} cm\n")
                for (word in words) {
                    out.write("q ${word.place.joinToString(" ") { it.plain() }} cm BT 3 Tr 1 0 0 -1 ${word.x.plain()} ${word.baseline.plain()} Tm\n")
                    for ((text, advance) in word.letters) {
                        val (font, code) = letters.find(text, (advance / word.size * 1000).roundToInt())
                        val name = COSName.getPDFName("L$font")
                        if (used.getFont(name) == null) used.put(name, letters.fonts[font].font)
                        out.write("/${name.name} ${word.size.plain()} Tf <${"%02X".format(Locale.ROOT, code)}> Tj\n")
                    }
                    out.write("ET Q\n")
                }
            }
            layer.resources = used
            PDPageContentStream(pdf, page, PDPageContentStream.AppendMode.APPEND, true, true).use { it.drawForm(layer) }
        }
        letters.finish()
    }
}

private fun Float.plain(): String = "%.4f".format(Locale.ROOT, this)

/** Fonts whose letters have a width and a meaning but no shape. */
private class LetterFonts(private val pdf: PDDocument) {
    class LetterFont(private val dictionary: COSDictionary) {
        val font = PDType3Font(dictionary)
        // Readers measure the gaps between words by the space of a font. It is about a quarter of the size in all these scripts.
        val letters = mutableListOf(" " to 250)

        fun finish(pdf: PDDocument) {
            fun stream(text: String): COSStream = pdf.document.createCOSStream().also { stream ->
                stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(text.toByteArray(Charsets.US_ASCII)) }
            }
            dictionary.setInt(COSName.LAST_CHAR, letters.size - 1)
            dictionary.setItem(COSName.WIDTHS, COSArray().apply { letters.forEach { add(COSInteger.get(it.second.toLong())) } })
            dictionary.setItem(COSName.TO_UNICODE, stream(buildString {
                append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CMapName /Letters def\n/CMapType 2 def\n")
                append("1 begincodespacerange\n<00> <FF>\nendcodespacerange\n")
                for (part in letters.withIndex().chunked(100)) {
                    append("${part.size} beginbfchar\n")
                    for ((code, letter) in part) append("<${"%02X".format(Locale.ROOT, code)}> <${letter.first.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(Locale.ROOT, it) }}>\n")
                    append("endbfchar\n")
                }
                append("endcmap\nend\nend\n")
            }))
        }
    }

    val fonts = mutableListOf<LetterFont>()
    private val known = HashMap<Pair<String, Int>, Pair<Int, Int>>()

    fun find(text: String, width: Int): Pair<Int, Int> = known.getOrPut(text to width) {
        if (fonts.isEmpty() || fonts.last().letters.size == 256) fonts.add(LetterFont(emptyFont()))
        fonts.last().letters.add(text to width)
        fonts.lastIndex to fonts.last().letters.lastIndex
    }

    fun finish() = fonts.forEach { it.finish(pdf) }

    private fun emptyFont() = COSDictionary().apply {
        fun numbers(vararg values: Float) = COSArray().apply { setFloatArray(values) }
        setItem(COSName.TYPE, COSName.FONT)
        setItem(COSName.SUBTYPE, COSName.TYPE3)
        setItem(COSName.FONT_BBOX, numbers(0f, -300f, 1000f, 1100f))
        setItem(COSName.FONT_MATRIX, numbers(.001f, 0f, 0f, .001f, 0f, 0f))
        setInt(COSName.FIRST_CHAR, 0)
        val nothing = pdf.document.createCOSStream().also { stream -> stream.createOutputStream().use { it.write("0 0 d0".toByteArray()) } }
        val names = (0..255).map { COSName.getPDFName("g$it") }
        setItem(COSName.CHAR_PROCS, COSDictionary().apply { names.forEach { setItem(it, nothing) } })
        setItem(COSName.ENCODING, COSDictionary().apply {
            setItem(COSName.TYPE, COSName.ENCODING)
            setItem(COSName.DIFFERENCES, COSArray().apply { add(COSInteger.ZERO); names.forEach(::add) })
        })
        setItem(COSName.RESOURCES, COSDictionary())
    }
}

/** Fonts draw "fi" as one shape, which the PDF would name as one odd character. Other apps could then not find "confirm". */
internal fun <T : Paint> T.withSeparateLetters(): T = apply { fontFeatureSettings = "'liga' off" }

/** Chinese characters were laid out since the app started. Only then it is worth opening a finished PDF again. */
@Volatile private var chineseWasWritten = false

private fun CharSequence.noteChinese() { if (!chineseWasWritten && any { it.code in 0x3400..0x9FFF }) chineseWasWritten = true }

/** The radicals of dictionaries that look like a usual character but have no normal form in Unicode. */
private val radicals = ("\u2E81厂\u2E85亻\u2E89刂\u2E93幺\u2E96忄\u2E98扌\u2E99攵\u2E9B旡\u2E9E歹\u2EA0民\u2EA1氵\u2EA3灬\u2EA4爫\u2EA6丬\u2EA8犭\u2EAD礻\u2EB0纟\u2EB9耂\u2EBE艹" +
    "\u2EC4西\u2EC5见\u2EC6角\u2EC8讠\u2EC9贝\u2ECB车\u2ECD辶\u2ED0钅\u2ED1長\u2ED3长\u2ED4门\u2ED6阝\u2ED8青\u2ED9韦\u2EDA页\u2EDB风\u2EDC飞\u2EDD食\u2EE0饣\u2EE2马\u2EE3骨\u2EE4鬼\u2EE5鱼\u2EE6鸟\u2EE7卤" +
    "\u2EE8麦\u2EE9黄\u2EEB斉\u2EEC齐\u2EED歯\u2EEE齿\u2EEF竜\u2EF0龙\u2EF2亀\u2EF3龟").chunked(2).associate { it[0].code to it[1].code }

private fun usualCharacter(code: Int): Int = when (code) {
    in 0x2E80..0x2EFF -> radicals[code] ?: Normalizer.normalize(code.toChar().toString(), Normalizer.Form.NFKC)[0].code
    in 0x2F00..0x2FDF -> Normalizer.normalize(code.toChar().toString(), Normalizer.Form.NFKC)[0].code
    else -> code
}

/**
 * Fonts use one shape for a character such as 日 and for the radical in dictionaries that looks the same. Android's PDF writer notes
 * the radical, which has another number, so nobody could find or copy 日本. This notes the usual character instead.
 */
private fun PDDocument.nameUsualCharacters() {
    val maps = document.objects.mapNotNull { (it.getObject() as? COSDictionary)?.getDictionaryObject(COSName.TO_UNICODE) as? COSStream }.toSet()
    for (map in maps) {
        val before = map.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1)
        val after = characterMapParts.replace(before) { part ->
            val range = part.groupValues[1] == "bfrange"
            val entries = (if (range) rangeEntry else letterEntry).findAll(part.groupValues[2]).toList()
            fun Int.hex(digits: Int) = toString(16).uppercase(Locale.ROOT).padStart(digits, '0')
            fun first(entry: MatchResult) = entry.groupValues.last().toInt(16)
            fun length(entry: MatchResult) = if (range) entry.groupValues[2].toInt(16) - entry.groupValues[1].toInt(16) else 0
            if (entries.none { entry -> (0..length(entry)).any { usualCharacter(first(entry) + it) != first(entry) + it } }) return@replace part.value
            val lines = entries.flatMap { entry ->
                val digits = entry.groupValues[1].length
                (0..length(entry)).map { step ->
                    val shape = (entry.groupValues[1].toInt(16) + step).hex(digits)
                    "<$shape> " + (if (range) "<$shape> " else "") + "<${usualCharacter(first(entry) + step).hex(4)}>\n"
                }
            }
            val kind = part.groupValues[1]
            // A block may hold 100 entries.
            lines.chunked(100).joinToString("") { "${it.size} begin$kind\n${it.joinToString("")}end$kind\n" }
        }
        if (after != before) map.createOutputStream(COSName.FLATE_DECODE).use { it.write(after.toByteArray(Charsets.ISO_8859_1)) }
    }
}

private val characterMapParts = Regex("\\d+\\s+begin(bfchar|bfrange)(.*?)end\\1\\s*", RegexOption.DOT_MATCHES_ALL)
private val letterEntry = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]{4})>")
private val rangeEntry = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]{4})>")

private fun CharSequence.needsShaping() = any { letter -> shapedScripts.any { letter.code in it } }

/** Draws one line of text on a page or a picture. */
internal fun Canvas.drawLine(text: String, x: Float, baseline: Float, paint: Paint) {
    text.noteChinese()
    if (text.needsShaping() && text.codePoints().allMatch(::hasOutline)) ShapedWordSpan().draw(this, text, 0, text.length, x, baseline, paint)
    else drawText(text, x, baseline, paint)
}

/** Marks the words of a text that [ShapedText] has to take care of. The words around them in the same text go along, which keeps their order. */
internal fun CharSequence.withShapedWords(paint: TextPaint, widest: Float): CharSequence {
    noteChinese()
    if (!needsShaping()) return this
    val marked = this as? SpannableStringBuilder ?: SpannableStringBuilder(this)
    val text = marked.toString()
    // Thai and Khmer have no spaces, so this asks for the places where a line may end.
    val breaks = BreakIterator.getLineInstance().apply { setText(text) }
    var start = breaks.first()
    var end = breaks.next()
    while (end != BreakIterator.DONE) {
        var from = start
        val last = start + text.substring(start, end).trimEnd().length
        while (from < last && text[from].isWhitespace()) from++
        while (from < last) {
            val to = marked.nextSpanTransition(from, last, CharacterStyle::class.java)
            // A word that is wider than its line must stay divisible.
            if (text.substring(from, to).codePoints().allMatch(::hasOutline) && Layout.getDesiredWidth(marked, from, to, paint) <= widest) {
                marked.setSpan(ShapedWordSpan(), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            from = to
        }
        start = end
        end = breaks.next()
    }
    return marked
}

private class ShapedWordSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, metrics: Paint.FontMetricsInt?): Int {
        metrics?.let(paint::getFontMetricsInt)
        return paint.measureText(text, start, end).roundToInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
        draw(canvas, text, start, end, x, y.toFloat(), paint)

    fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, baseline: Float, paint: Paint) {
        // Android leaves color and underline to the span.
        val ink = TextPaint(paint)
        (text as? Spanned)?.getSpans(start, end, CharacterStyle::class.java)?.forEach { if (it !is MetricAffectingSpan) it.updateDrawState(ink) }
        val page = synchronized(openPages) { openPages[canvas] }
        if (page == null) {
            canvas.drawText(text, start, end, x, baseline, ink)
            return
        }
        val word = text.substring(start, end)
        val outline = Path()
        ink.getTextPath(word, 0, word.length, x, baseline, outline)
        canvas.drawPath(outline, ink)
        if (ink.isUnderlineText) {
            val thick = if (Build.VERSION.SDK_INT >= 29) ink.underlineThickness else ink.textSize / 18
            val line = baseline + if (Build.VERSION.SDK_INT >= 29) ink.underlinePosition else ink.textSize / 9
            canvas.drawRect(x, line, x + ink.measureText(word), line + thick, ink)
        }
        val letters = mutableListOf<Pair<String, Float>>()
        val ends = BreakIterator.getCharacterInstance().apply { setText(word) }
        var from = 0
        var passed = 0f
        while (true) {
            val to = ends.next()
            if (to == BreakIterator.DONE) break
            val reached = ink.getRunAdvance(word, 0, word.length, 0, word.length, false, to)
            letters.add(word.substring(from, to) to (reached - passed).coerceAtLeast(0f))
            from = to
            passed = reached
        }
        val matrix = FloatArray(9)
        @Suppress("DEPRECATION") // It is only out of use for windows. A page of a PDF still knows its place.
        canvas.matrix.getValues(matrix)
        page.add(ShapedWord(letters, ink.textSize, x, baseline, floatArrayOf(matrix[Matrix.MSCALE_X], matrix[Matrix.MSKEW_Y], matrix[Matrix.MSKEW_X],
            matrix[Matrix.MSCALE_Y], matrix[Matrix.MTRANS_X], matrix[Matrix.MTRANS_Y])))
    }
}
