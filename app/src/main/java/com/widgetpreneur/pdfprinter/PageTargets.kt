package com.widgetpreneur.pdfprinter

import android.graphics.PointF
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionNamed
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination

/** A place on a page that answers when it is tapped. */
internal sealed interface PageTarget {
    val area: PageRegion
    /** For people who don’t see the page. */
    val name: String

    /** [address] is a website, an email address or a phone number. */
    data class Link(override val area: PageRegion, val address: String) : PageTarget {
        private val scheme = address.substringBefore(':')
        val shown = if (scheme == "mailto" || scheme == "tel") address.substringAfter(':').substringBefore('?') else address
        val question = when (scheme) {
            "mailto" -> "Write an email?"
            "tel" -> "Call this number?"
            else -> "Open this website?"
        }
        override val name = "Link: $shown"
    }

    data class Jump(override val area: PageRegion, val page: Int) : PageTarget {
        override val name = "Go to page ${page + 1}"
    }

    /** What somebody wrote, and what others replied. */
    data class Comment(override val area: PageRegion, val said: List<Remark>) : PageTarget {
        override val name = "Comment: " + said.first().text.take(100)
    }

    data class Remark(val author: String?, val text: String)
}

/** The address the way Android opens it. A PDF can come from anybody, so everything else than a website, an email or a call is left alone. */
internal fun linkAddress(written: String): String? {
    val address = written.trim()
    if (address.any(Char::isISOControl)) return null
    if (address.startsWith("www.", ignoreCase = true)) return "https://$address"
    val scheme = address.substringBefore(':', "").lowercase()
    val rest = address.substringAfter(':', "")
    return "$scheme:$rest".takeIf { scheme in setOf("http", "https", "mailto", "tel") && rest.trim('/').isNotEmpty() }
}

private val inReplyTo = COSName.getPDFName("IRT")
private val PDAnnotation.repliesTo get() = cosObject.getDictionaryObject(inReplyTo) as? COSDictionary

/** A reply belongs into the window with the comment it answers, not on the page. */
internal val PDAnnotation.isReply get() = subtype == "Text" && repliesTo != null

/** The links and comments of each page that has some. */
internal fun PDDocument.targets(pages: List<PDPage>): Map<Int, List<PageTarget>> {
    val numbers = pages.withIndex().associate { (index, page) -> page.cosObject to index }
    return pages.withIndex().associate { (index, page) -> index to page.targets(this, index, numbers) }.filterValues { it.isNotEmpty() }
}

private fun PDPage.targets(pdf: PDDocument, index: Int, numbers: Map<COSDictionary, Int>): List<PageTarget> {
    val visible = annotations.filterNot { it.isHidden || it.isNoView }
    if (visible.isEmpty()) return emptyList()
    val layout = PdfPageLayout(this)
    val replies = annotations.filter { it.isReply }.groupBy { it.commentItAnswers() }
    return visible.mapNotNull { annotation ->
        // One link with broken data must not cost the others.
        runCatching {
            val box = annotation.rectangle ?: return@runCatching null
            val area = PageRegion.around(listOf(layout.toDisplay(PointF(box.lowerLeftX, box.lowerLeftY)), layout.toDisplay(PointF(box.upperRightX, box.upperRightY)))).bounded()
            if (area.width <= 0f || area.height <= 0f) null
            else if (annotation is PDAnnotationLink) annotation.target(pdf, area, index, numbers)
            else annotation.comment(area, replies[annotation.cosObject].orEmpty())
        }.getOrNull()
    }
}

private fun PDAnnotationLink.target(pdf: PDDocument, area: PageRegion, here: Int, numbers: Map<COSDictionary, Int>): PageTarget? {
    fun PDDestination?.page(): Int? {
        val place = if (this is PDNamedDestination) pdf.documentCatalog.findNamedDestinationPage(this) else this as? PDPageDestination
        return place?.page?.let { numbers[it.cosObject] } ?: place?.pageNumber
    }
    val action = action
    if (action is PDActionURI) return linkAddress(action.uri.orEmpty())?.let { PageTarget.Link(area, it) }
    val page = when (action) {
        is PDActionGoTo -> action.destination.page()
        is PDActionNamed -> when (action.n) {
            "NextPage" -> here + 1
            "PrevPage" -> here - 1
            "FirstPage" -> 0
            "LastPage" -> numbers.size - 1
            else -> null
        }
        null -> destination.page()
        else -> null
    }
    // The page is in view already, so a link to itself would do nothing.
    return page?.takeIf { it != here && it in 0 until numbers.size }?.let { PageTarget.Jump(area, it) }
}

private fun PDAnnotation.comment(area: PageRegion, replies: List<PDAnnotation>): PageTarget.Comment? {
    // The text of a text box is on the page already.
    if (this !is PDAnnotationMarkup || isReply || subtype == PDAnnotationMarkup.SUB_TYPE_FREETEXT) return null
    // A stamp without an author, for example a signature from this app, only says what it is.
    if (this is PDAnnotationRubberStamp && titlePopup.isNullOrBlank()) return null
    val said = (listOf(this) + replies.sortedBy { (it as PDAnnotationMarkup).creationDate }).mapNotNull { it.remark() }
    return if (said.isEmpty()) null else PageTarget.Comment(area, said)
}

private fun PDAnnotation.remark(): PageTarget.Remark? {
    // Acrobat also notes this way who accepted or rejected something.
    if (cosObject.containsKey("StateModel")) return null
    val text = contents?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()
    return if (text.isNullOrEmpty()) null
        else PageTarget.Remark((this as PDAnnotationMarkup).titlePopup?.trim()?.takeIf { it.isNotEmpty() && !appMarkup() }, text)
}

/** Somebody can also reply to a reply. */
private fun PDAnnotation.commentItAnswers(): COSDictionary? {
    var answered = repliesTo
    repeat(100) { answered = answered?.getDictionaryObject(inReplyTo) as? COSDictionary ?: return answered }
    return answered
}
