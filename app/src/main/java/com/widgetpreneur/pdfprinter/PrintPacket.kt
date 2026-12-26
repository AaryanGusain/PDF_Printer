package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal data class PrintPacketPage(
    val file: File,
    val sourcePage: Int,
    val id: UUID = UUID.randomUUID(),
    val signature: FillMark? = null,
)

internal class PrintPacket(initial: List<PrintPacketPage> = emptyList(), current: List<PrintPacketPage> = initial) {
    var savedPages = initial
        private set
    var pages by mutableStateOf(current)
        private set
    val staged = mutableListOf<File>()
    /** A finished signature that still needs its place, and the one being written. */
    var pendingSignature by mutableStateOf<Bitmap?>(null)
    var signatureDraft by mutableStateOf<SignatureDraft?>(null)
    val changed get() = pages != savedPages

    fun markSaved() { savedPages = pages }

    fun add(pages: List<PrintPacketPage>, folder: File) {
        staged.add(folder)
        this.pages = this.pages + pages
    }

    fun move(index: Int, offset: Int) {
        val destination = index + offset
        if (index !in pages.indices || destination !in pages.indices) return
        pages = pages.toMutableList().apply { add(destination, removeAt(index)) }
    }

    fun remove(page: PrintPacketPage) { pages = pages.filter { it.id != page.id } }

    fun sign(page: PrintPacketPage, signature: FillMark?) {
        pages = pages.map { if (it.id == page.id) it.copy(signature = signature) else it }
    }
}

internal fun printsAlone(file: File) =
    "“${file.nameWithoutExtension}” is protected or digitally signed, so it can’t be combined with other files. Print it on its own."

/** The preview, saved PDF, and spooler output use the same ordered, signed pages. */
internal suspend fun PdfEngine.composePrintPacket(
    pages: List<PrintPacketPage>, output: File, options: PrintLayout, work: File,
) {
    if (pages.isEmpty()) throw FileProblem("Select at least one page to print.")
    val first = pages.first().file
    val indices = pages.map { it.sourcePage }
    if (pages.all { it.file == first && it.signature == null } && indices == indices.distinct().sorted()) {
        composePrintPdf(listOf(first), output, options, indices)
        return
    }

    val assembled = File.createTempFile("assembled-", ".pdf", work)
    try {
        val merger = PDFMergerUtility()
        PDDocument(memoryUsage()).use { packet ->
            val offsets = mutableMapOf<File, Int>()
            for (file in pages.map { it.file }.distinct()) {
                coroutineContext.ensureActive()
                load(file).use { source ->
                    requireFullPrintAccess(source)
                    if (source.isEncrypted || !source.currentAccessPermission.canAssembleDocument() ||
                        source.signatureDictionaries.isNotEmpty()) {
                        throw FileProblem(printsAlone(file))
                    }
                    offsets[file] = packet.numberOfPages
                    merger.appendDocument(packet, source)
                }
            }
            val originals = packet.pages.toList()
            val ordered = pages.map { page -> originals[offsets.getValue(page.file) + page.sourcePage] }
            originals.forEach(packet::removePage)
            ordered.forEach(packet::addPage)
            packet.appendFillMarks(pages.mapIndexedNotNull { index, page -> page.signature?.copy(page = index) })
            coroutineContext.ensureActive()
            packet.save(assembled)
        }
        composePrintPdf(listOf(assembled), output, options, pages.indices.toList())
    } finally {
        assembled.delete()
    }
}
