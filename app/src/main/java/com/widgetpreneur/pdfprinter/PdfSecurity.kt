package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.DecryptionMaterial
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandler
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.floor

class PdfPasswordRequired : FileProblem("This PDF is password-protected. Enter its password to open it.")

/** What the owner of a PDF lets other people do with it. */
enum class PdfRight { FILL, ANNOTATE, CHANGE, PAGES, COPY }

/** A tool, the rights it needs, and how to say that the file rules it out. */
enum class PdfUse(val words: String, private val needs: (Set<PdfRight>) -> Boolean) {
    FILL("filling it in or signing it", { PdfRight.FILL in it || PdfRight.ANNOTATE in it || PdfRight.CHANGE in it }),
    MARKUP("adding marks or comments", { PdfRight.ANNOTATE in it }),
    EDIT("adding text or changing its pages", { PdfRight.ANNOTATE in it || PdfRight.PAGES in it }),
    CONTENT("changing its content", { PdfRight.CHANGE in it }),
    COMPRESS("changing it, not even to make it smaller", { PdfRight.CHANGE in it }),
    EXTRACT("taking out pages", { PdfRight.PAGES in it && PdfRight.COPY in it }),
    CONVERT("copying its content into another file", { PdfRight.COPY in it }),
    FIND("searching its text", { PdfRight.COPY in it });

    fun allowedBy(rights: Set<PdfRight>) = needs(rights)
}

data class PdfAccess(
    val pages: Int, val protected: Boolean, val owner: Boolean, val canPrint: Boolean, val rights: Set<PdfRight>, val signed: Boolean = false,
) {
    val canPrepareSecureCopy get() = !protected || owner
    /** Why a tool can’t be used, or null when it can. */
    fun refusal(use: PdfUse): String? = if (use.allowedBy(rights)) null else refusal(use.words)
    val printRefusal get() = if (canPrint) null else refusal("full-quality printing")
    private fun refusal(words: String) = "The owner of this PDF doesn’t allow $words. $OWNER_HINT"
}

internal const val OWNER_HINT = "If you have the owner password, choose “Unlock as owner” in PDF actions."

internal val PDDocument.rights: Set<PdfRight> get() = currentAccessPermission.run {
    buildSet {
        if (canModify()) add(PdfRight.CHANGE)
        if (canModifyAnnotations()) add(PdfRight.ANNOTATE)
        // Whoever may add notes may also fill in fields, and whoever may change everything may also move pages.
        if (canFillInForm() || canModifyAnnotations()) add(PdfRight.FILL)
        if (canAssembleDocument() || canModify()) add(PdfRight.PAGES)
        if (canExtractContent()) add(PdfRight.COPY)
    }
}

/** A [password] that is given is always tried on the file itself. */
internal fun PdfEngine.pdfAccess(file: File, password: String? = null): PdfAccess =
    if (password == null) access(file) else load(file, password).use { it.access() }

internal fun PDDocument.access(): PdfAccess {
    val permission = currentAccessPermission
    if (numberOfPages == 0) throw FileProblem("This PDF has no pages.")
    return PdfAccess(numberOfPages, isEncrypted, permission.isOwnerPermission,
        permission.canPrint() && (permission.isOwnerPermission || permission.canPrintFaithful()), rights, signatureDictionaries.isNotEmpty())
}

/** Encrypts a changed PDF with the key it was opened with. Its passwords and limits stay as they are, and nobody needs to know them. */
private class SameProtection(opened: SecurityHandler) : SecurityHandler() {
    init {
        encryptionKey = opened.encryptionKey
        keyLength = opened.getKeyLength().toShort()
        isAES = opened.isAES
        setDecryptMetadata(opened.isDecryptMetadata)
        currentAccessPermission = opened.currentAccessPermission
    }

    override fun hasProtectionPolicy() = true
    override fun prepareDocumentForEncryption(document: PDDocument) = Unit
    override fun prepareForDecryption(encryption: PDEncryption, id: COSArray, material: DecryptionMaterial) = error("Only used for saving")

    override fun encryptStream(stream: COSStream, objectNumber: Long, generation: Int) {
        if (isDecryptMetadata || stream.getItem(COSName.TYPE) != COSName.METADATA) super.encryptStream(stream, objectNumber, generation)
    }
}

/** Saves [pdf], which was made from [source], with the same protection as [source]. */
internal fun PdfEngine.saveCopy(pdf: PDDocument, source: File, output: File, original: PDDocument = pdf) {
    if (original.isEncrypted) {
        if (pdf !== original) {
            val protection = COSDictionary(original.encryption.cosObject)
            pdf.setEncryptionDictionary(PDEncryption(protection))
            pdf.document.setEncryptionDictionary(protection)
            pdf.document.documentID = original.document.documentID // Part of the key in older files.
        }
        pdf.encryption.securityHandler = SameProtection(original.encryption.securityHandler)
    }
    pdf.save(output)
    passwordFor(source)?.let { rememberPassword(output, it) }
    check(output, FileKind.PDF)
}

private const val SHORTEST_PASSWORD = 6
internal const val PASSWORD_HINT = "Use $SHORTEST_PASSWORD characters or more."

/** What is wrong with a password that somebody thinks up now. One that a PDF already has may be shorter. */
internal fun newPasswordProblem(value: String): String? = when {
    value.length < SHORTEST_PASSWORD -> PASSWORD_HINT
    value.isBlank() -> "Use more than spaces."
    value.isTooLong() -> TOO_LONG
    else -> null
}

private const val TOO_LONG = "This password is too long."
/** A PDF keeps 127 bytes of a password. Longer ones would open with a part of them. */
private fun String.isTooLong() = toByteArray(Charsets.UTF_8).size > 127

internal fun applyPdfPassword(document: PDDocument, password: String) {
    if (password.isTooLong()) throw FileProblem(TOO_LONG)
    document.protect(StandardProtectionPolicy(password, password, AccessPermission()).apply {
        encryptionKeyLength = 256
        isPreferAES = true
    })
}

internal suspend fun PdfEngine.saveProtectedCopy(source: File, output: File, password: String): File = load(source).use { pdf ->
    if (!pdf.currentAccessPermission.isOwnerPermission) throw FileProblem("Use the owner password to change protection.")
    coroutineContext.ensureActive()
    newPasswordProblem(password)?.let { throw FileProblem(it) }
    applyPdfPassword(pdf, password)
    pdf.save(output)
    val result = pdfAccess(output, password)
    if (!result.protected || runCatching { pdfAccess(output, "") }.exceptionOrNull() !is PdfPasswordRequired) {
        throw FileProblem("Couldn’t verify the password on the new copy.")
    }
    output
}

internal suspend fun PdfEngine.saveRedactedCopy(
    source: File, output: File, marks: Map<Int, List<PageRegion>>,
): File = load(source).use { original ->
    if (!original.currentAccessPermission.isOwnerPermission) throw FileProblem("Use the owner password to redact this PDF.")
    if (marks.isEmpty() || marks.values.flatten().isEmpty()) throw FileProblem("Mark at least one area to redact.")
    if (marks.keys.any { it !in 0 until original.numberOfPages }) throw FileProblem("A selected page is no longer available.")

    PDDocument(memoryUsage()).use { clean ->
        for (index in 0 until original.numberOfPages) {
            coroutineContext.ensureActive()
            val layout = PdfPageLayout(original.getPage(index))
            val bitmap = thumbnail(source, index, 2700, forOutput = true)
            try {
                val paint = Paint().apply { color = Color.BLACK; isAntiAlias = false }
                val canvas = Canvas(bitmap)
                for (region in marks[index].orEmpty()) {
                    val box = region.bounded()
                    if (box.width <= 0f || box.height <= 0f) throw FileProblem("A redaction box is empty.")
                    val left = (floor(box.left * bitmap.width) - 1).coerceAtLeast(0f)
                    val top = (floor(box.top * bitmap.height) - 1).coerceAtLeast(0f)
                    val right = (ceil(box.right * bitmap.width) + 1).coerceAtMost(bitmap.width.toFloat())
                    val bottom = (ceil(box.bottom * bitmap.height) + 1).coerceAtMost(bitmap.height.toFloat())
                    canvas.drawRect(left, top, right, bottom, paint)
                }
                // Only the rendered, masked pixels enter the output. Source streams, text,
                // annotations, metadata and attachments never become part of the new PDF.
                val page = PDPage(PDRectangle(layout.width, layout.height))
                clean.addPage(page)
                bitmap.setHasAlpha(false)
                // Lossless is smaller and sharper for typed pages, but many times larger for scanned paper.
                val image = listOf(LosslessFactory.createFromImage(clean, bitmap), JPEGFactory.createFromImage(clean, bitmap, .88f))
                    .minBy { it.cosObject.length }
                PDPageContentStream(clean, page).use { it.drawImage(image, 0f, 0f, layout.width, layout.height) }
            } finally {
                bitmap.recycle()
            }
        }
        val password = passwordFor(source)
        if (original.isEncrypted && !password.isNullOrEmpty()) applyPdfPassword(clean, password)
        coroutineContext.ensureActive()
        clean.save(output)
        if (pdfAccess(output, password.orEmpty()).pages != original.numberOfPages) throw FileProblem("The redacted PDF is incomplete.")
    }
    output
}
