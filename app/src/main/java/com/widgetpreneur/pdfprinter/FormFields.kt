package com.widgetpreneur.pdfprinter

import android.graphics.PointF
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/** Where a field is on its page. One radio button has a box for every [option]. */
data class FieldBox(val page: Int, val place: PageRegion, val option: String? = null)

data class FillField(
    val name: String, val label: String, val value: String,
    val check: Boolean = false, val options: List<Pair<String, String>> = emptyList(),
    val maxLength: Int = 0, val multiline: Boolean = false, val boxes: List<FieldBox> = emptyList(),
) {
    val page get() = boxes.firstOrNull()?.page ?: 0
}

/** The stored code of each option with the label people see. */
internal fun PDChoice.choices() = optionsExportValues.ifEmpty { options }.zip(optionsDisplayValues.ifEmpty { options })

/** The fields people can fill in, in the order of the pages, named the way the form names them. */
internal fun PDDocument.fillableFields(): List<FillField> {
    val form = documentCatalog.acroForm ?: return emptyList()
    val pageOf = IdentityHashMap<COSDictionary, Int>()
    pages.forEachIndexed { index, page ->
        (page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { annotations ->
            for (i in 0 until annotations.size()) (annotations.getObject(i) as? COSDictionary)?.let { pageOf[it] = index }
        }
    }
    val layouts = HashMap<Int, PdfPageLayout>()
    val fields = form.fieldTree.filter { field ->
        !field.isReadOnly && field.fullyQualifiedName != null && when (field) {
            is PDChoice -> !field.isMultiSelect
            is PDTextField, is PDCheckBox, is PDRadioButton -> true
            else -> false
        }
    }.map { field ->
        field to field.widgets.mapIndexedNotNull { index, widget ->
            val page = pageOf[widget.cosObject]
            val place = page?.let { widget.placeOn(layouts.getOrPut(it) { PdfPageLayout(getPage(it)) }) }
            if (page == null || place == null) null else FieldBox(page, place, (field as? PDButton)?.optionOf(widget, index))
        }
    }.filter { (_, boxes) -> boxes.isNotEmpty() } // Nobody can see the others, on paper or here.

    // Many forms describe their fields for screen readers. The rest only have the words printed around them.
    val described = fields.associate { (field, _) -> field to field.alternateFieldName?.trim()?.takeUnless { it.isBlank() || it.isInternalName() } }
    val mayRead = currentAccessPermission.run { canExtractContent() || canExtractForAccessibility() }
    val printed = fields.filter { (field, _) -> mayRead && (described[field] == null || field.isGroup()) }
        .flatMap { (_, boxes) -> boxes.map { it.page } }.distinct().associateWith { page ->
            val layout = layouts.getValue(page)
            PrintedLabels(printedWords(page), fields.flatMap { (_, boxes) -> boxes.filter { it.page == page }.map { it.place } }, layout.width, layout.height)
        }
    val found = fields.map { (field, boxes) ->
        val first = boxes.first()
        val group = field.isGroup()
        val label = described[field]
            ?: printed[first.page]?.let { if (field is PDButton && !group) it.beside(first.place) else it.before(first.place) }
            ?: field.partialName?.takeIf(readableName::matches).orEmpty()
        val value = field.valueAsString.orEmpty()
        val name = field.fullyQualifiedName
        when (field) {
            is PDTextField -> FillField(name, label, value, maxLength = field.maxLen.coerceAtLeast(0), multiline = field.isMultiline, boxes = boxes)
            is PDChoice -> FillField(name, label, field.value.firstOrNull().orEmpty(), options = field.choices(), boxes = boxes)
            is PDButton -> if (!group) FillField(name, label, if ((field as PDCheckBox).isChecked) "yes" else "no", check = true, boxes = boxes)
            else {
                val options = boxes.mapNotNull { box -> box.option?.let { it to box } }.distinctBy { it.first }.mapIndexed { index, (option, box) ->
                    option to (printed[box.page]?.beside(box.place) ?: option.takeIf(readableName::matches) ?: "Option ${index + 1}")
                }
                FillField(name, label, value, options = numbered(options.map { it.second }).mapIndexed { i, shown -> options[i].first to shown }, boxes = boxes)
            }
            else -> error("Unexpected field")
        }
    }.sortedBy { it.page }

    val position = HashMap<Int, Int>()
    val named = found.map { field ->
        val number = position.merge(field.page, 1, Int::plus)
        field.label.ifBlank { "Page ${field.page + 1}, box $number" }
    }
    return numbered(named).mapIndexed { i, label -> found[i].copy(label = label) }
}

/** Without its page nobody sees an answer any more, but it would still be in the file. */
internal fun PDDocument.forgetFieldsOf(removed: List<PDPage>) {
    val form = documentCatalog.cosObject.getCOSDictionary(COSName.ACRO_FORM) ?: return
    val gone = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
    for (page in removed) (page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { all -> for (i in 0 until all.size()) all.getObject(i)?.let(gone::add) }
    /** Whether anything is left of a field, or of a group of fields. */
    fun clear(fields: COSArray): Boolean {
        for (i in fields.size() - 1 downTo 0) {
            val field = fields.getObject(i)
            val parts = (field as? COSDictionary)?.getDictionaryObject(COSName.KIDS) as? COSArray
            if (field in gone || parts != null && parts.size() > 0 && !clear(parts)) fields.remove(i)
        }
        return fields.size() > 0
    }
    (form.getDictionaryObject(COSName.FIELDS) as? COSArray)?.let(::clear)
}

/** Radio buttons, and check boxes that share a name but each stand for something else. */
private fun PDField.isGroup() = this is PDRadioButton || this is PDCheckBox && onValues.size > 1

private fun PDButton.optionOf(widget: PDAnnotationWidget, index: Int): String? =
    exportValues.getOrNull(index) ?: (widget.appearance?.normalAppearance?.cosObject as? COSDictionary)
        ?.keySet()?.firstOrNull { it != COSName.OFF }?.name

private fun PDAnnotationWidget.placeOn(page: PdfPageLayout): PageRegion? {
    val box = rectangle ?: return null
    if (isHidden || isNoView) return null
    return PageRegion.around(listOf(PointF(box.lowerLeftX, box.lowerLeftY), PointF(box.upperRightX, box.upperRightY)).map(page::toDisplay))
        .bounded().takeIf { it.width > 0f && it.height > 0f }
}

private val internalName = Regex("""\[\d+]|^\S*[_#]\S*$""")
private fun String.isInternalName() = internalName.containsMatchIn(this)

/** “Name” or “Date of birth”, but not “f1_01[0]”, “Text12” or “undefined”. */
private val readableName = Regex("""\p{Lu}\p{L}+( \p{L}+)*""")

/** Tells fields with the same label apart. */
private fun numbered(labels: List<String>): List<String> {
    val total = labels.groupingBy { it }.eachCount()
    val seen = HashMap<String, Int>()
    return labels.map { label ->
        val count = total.getValue(label)
        if (count == 1) label else "$label (${seen.merge(label, 1, Int::plus)} of $count)"
    }
}

/** Finds the words that belong to a box on a printed form: in front of it, above it, or behind a check box. */
private class PrintedLabels(lines: List<List<PdfWord>>, boxes: List<PageRegion>, private val width: Float, private val height: Float) {
    /** Dots or a line often lead from the words to their box. [reach] is where those end. */
    private class Phrase(val text: String, val place: PageRegion, val reach: Float, val leads: Boolean)

    private val boxes = boxes.map(::points)
    private val phrases = lines.flatMap(::phrases)

    /** The label of something to fill in. */
    fun before(place: PageRegion): String? {
        val box = points(place)
        val inside = phrases.filter { box.contains(it.place.center) }.minByOrNull { it.place.top }
        if (inside != null) return shorten(inside.text)
        val left = phrases.filter { it.reach <= box.left + 3f && it.place.center.y in box.top - 3f..box.bottom + 3f && free(it.place, box) }
            .maxByOrNull { it.reach }?.takeIf { box.left - it.reach <= 200f }
        val above = phrases.filter { it.place.bottom <= box.top + 4f && it.place.sharedWidth(box) > 0f && free(it.place, box) }
            .minWithOrNull(compareBy({ -it.place.bottom }, { it.place.left }))?.takeIf { box.top - it.place.bottom <= 30f }
        if (left == null && above == null) return beforeRow(box) ?: below(box)?.let { shorten(it.text) }
        val toLeft = if (left == null) Float.MAX_VALUE else box.left - left.reach
        val toAbove = if (above == null) Float.MAX_VALUE else box.top - above.place.bottom
        val heading = above != null && abs(above.place.left - box.left) <= 8f && toAbove <= 14f && toLeft > 3f
        return shorten(if (left != null && !heading && (toLeft <= 24f || toLeft <= 2 * toAbove)) continued(left) else paragraph(checkNotNull(above)))
    }

    /** A number is often split over several boxes, and only the first one is near the words. */
    private fun beforeRow(box: PageRegion): String? = boxes.filter { it.right <= box.left && box.left - it.right <= 24f && it.center.y in box.top..box.bottom }
        .maxByOrNull { it.right }?.let { before(PageRegion(it.left / width, it.top / height, it.right / width, it.bottom / height)) }

    private fun below(box: PageRegion) = phrases.filter { it.place.top >= box.bottom - 4f && it.place.top - box.bottom <= 12f &&
        it.place.sharedWidth(box) > 0f && free(it.place, box) }.minByOrNull { it.place.top }

    /** The label of a check box or radio button, which usually comes after it. */
    fun beside(place: PageRegion): String? {
        val box = points(place)
        val line = phrases.filter { it.place.center.y in box.top - 4f..box.bottom + 4f && free(it.place, box) }
        // Lines can be so close that two of them touch the box. The one at its height belongs to it.
        fun distance(words: Phrase, gap: Float) = gap + 4 * abs(words.place.center.y - box.center.y)
        val behind = line.filter { it.place.left >= box.right - 3f && it.place.left - box.right <= 40f }.minByOrNull { distance(it, it.place.left - box.right) }
        val before = line.filter { it.reach <= box.left + 3f && box.left - it.reach <= 40f }.minByOrNull { distance(it, box.left - it.reach) }
        val near = before?.takeIf { it.leads } ?: behind ?: before
        return near?.let { shorten(continued(it)) } ?: before(place)
    }

    /** A line that starts in the middle of a sentence belongs to the one above it. */
    private fun continued(last: Phrase): String {
        val lines = mutableListOf(last)
        while (lines.last().text.first().isLowerCase() && lines.size < 8) lines += lineAbove(lines.last()) ?: break
        return lines.reversed().joinToString(" ") { it.text }
    }

    private fun lineAbove(line: Phrase): Phrase? = line.place.let { place ->
        phrases.filter { it.place.bottom < place.bottom - 1f && place.top - it.place.bottom <= place.height * .7f && it.place.sharedWidth(place) > 0f &&
            abs(it.place.height - place.height) <= place.height * .2f && free(it.place, place) }
            .maxWithOrNull(compareBy({ it.place.bottom }, { -it.place.left }))
    }

    /** A label can take a few lines, and the one that names the box comes first. Longer text belongs to the page instead. */
    private fun paragraph(last: Phrase): String {
        val lines = mutableListOf(last)
        while (lines.size <= 4) lines += lineAbove(lines.last()) ?: break
        return if (lines.size > 4) last.text else lines.reversed().joinToString(" ") { it.text }
    }

    /** One line of the page often holds several labels, separated by boxes or by wide gaps. */
    private fun phrases(line: List<PdfWord>): List<Phrase> {
        val runs = mutableListOf<MutableList<Pair<String, PageRegion>>>()
        for (word in line.sortedBy { it.bounds.left }) {
            val place = points(word.bounds)
            val previous = runs.lastOrNull()?.last()?.second
            val apart = previous == null || !word.text.isLeader() && place.left - previous.right > maxOf(place.height, previous.height) * 1.2f ||
                boxes.any { it.center.x in previous.right - 2f..place.left + 2f && it.top < place.bottom && it.bottom > place.top }
            if (apart) runs.add(mutableListOf())
            runs.last().add(word.text to place)
        }
        return runs.mapNotNull { run ->
            val words = run.dropWhile { it.first.isLeader() }.dropLastWhile { it.first.isLeader() }
            val text = words.joinToString(" ") { it.first }.replace(leaders, " ").trim().trimEnd(':', ' ')
            if (text.none(Char::isLetter)) null else Phrase(text, PageRegion.around(words.flatMap { it.second.corners }), run.maxOf { it.second.right },
                leadsOn.containsMatchIn(run.joinToString(" ") { it.first }))
        }
    }

    /** Whether no other box lies between the words and the box. */
    private fun free(words: PageRegion, box: PageRegion): Boolean = boxes.none { other ->
        other != box && !box.contains(other.center) && if (words.right <= box.left + 3f || words.left >= box.right - 3f) {
            val gap = minOf(words.right, box.right)..maxOf(words.left, box.left)
            other.center.x in gap && other.top < box.bottom && other.bottom > box.top
        } else {
            val gap = minOf(words.bottom, box.bottom)..maxOf(words.top, box.top)
            other.center.y in gap && other.sharedWidth(box) > 0f && other.sharedWidth(words) > 0f
        }
    }

    private fun String.isLeader() = none(Char::isLetterOrDigit)
    private fun points(place: PageRegion) = PageRegion(place.left * width, place.top * height, place.right * width, place.bottom * height)
    private fun PageRegion.contains(point: PagePoint) = point.x in left..right && point.y in top..bottom
    private fun PageRegion.sharedWidth(other: PageRegion) = minOf(right, other.right) - maxOf(left, other.left)

    private fun shorten(text: String): String {
        val sentence = firstSentence.find(text)?.groupValues?.get(1) ?: text
        if (sentence.length <= LONGEST) return sentence.replace(fullStop, "$1").trimEnd(':', ' ')
        return sentence.take(LONGEST).substringBeforeLast(' ').trimEnd(',', ';', ':', '(', ' ') + "…"
    }

    private companion object {
        const val LONGEST = 80
        val leaders = Regex("""_{2,}|(\.\s*){3,}|…{2,}""")
        val leadsOn = Regex("""[_.…]\s*[_.…]$""")
        val fullStop = Regex("""(\p{L}{4,})\.$""")
        val firstSentence = Regex("""^(.{12,}?)[.?!] \p{Lu}""")
    }
}
