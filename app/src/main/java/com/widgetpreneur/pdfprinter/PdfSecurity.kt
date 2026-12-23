package com.widgetpreneur.pdfprinter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.floor

class PdfPasswordRequired : FileProblem("This PDF is password-protected. Enter its password to open it.")

data class PdfAccess(val pages: Int, val protected: Boolean, val owner: Boolean, val canPrint: Boolean, val canFind: Boolean, val signed: Boolean = false) {
    val canPrepareSecureCopy get() = !protected || owner
}

internal fun PdfEngine.pdfAccess(file: File, password: String? = null): PdfAccess =
    (if (password == null) load(file) else load(file, password)).use { pdf ->
        val permission = pdf.currentAccessPermission
        if (pdf.numberOfPages == 0) throw FileProblem("This PDF has no pages.")
        PdfAccess(pdf.numberOfPages, pdf.isEncrypted, permission.isOwnerPermission,
            permission.canPrint() && (permission.isOwnerPermission || permission.canPrintFaithful()),
            permission.canExtractContent(), pdf.signatureDictionaries.isNotEmpty())
    }

internal fun usableNewPassword(value: String): Boolean = value.isNotBlank() && value.toByteArray(Charsets.UTF_8).size <= 127

internal fun applyPdfPassword(document: PDDocument, password: String) {
    if (!usableNewPassword(password)) throw FileProblem("Enter a password of up to 127 UTF-8 bytes.")
    document.protect(StandardProtectionPolicy(password, password, AccessPermission()).apply {
        encryptionKeyLength = 256
        isPreferAES = true
    })
}

internal suspend fun PdfEngine.saveProtectedCopy(source: File, output: File, password: String): File = load(source).use { pdf ->
    if (!pdf.currentAccessPermission.isOwnerPermission) throw FileProblem("Use the owner password to change protection.")
    coroutineContext.ensureActive()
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
