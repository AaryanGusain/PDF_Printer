package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.PrintJob
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/** A print without an [archiveId] is not listed in Print History. */
data class PrintRequest(val file: File, val pageCount: Int, val title: String, val archiveId: String?,
                        val preferredMedia: PrintAttributes.MediaSize? = null, val archived: Boolean = true,
                        val sources: List<String> = emptyList()) {
    fun discard() { file.parentFile?.deleteRecursively() }
}

internal data class PrintableDocumentInfo(val pages: Int, val width: Float, val height: Float) {
    fun mediaSize(): PrintAttributes.MediaSize {
        val short = minOf(width, height)
        val long = maxOf(width, height)
        val size = when {
            abs(short - PdfPaper.A4.width) <= 3 && abs(long - PdfPaper.A4.height) <= 3 ->
                PrintAttributes.MediaSize.ISO_A4
            abs(short - PdfPaper.LETTER.width) <= 3 && abs(long - PdfPaper.LETTER.height) <= 3 ->
                PrintAttributes.MediaSize.NA_LETTER
            else -> PrintAttributes.MediaSize.UNKNOWN_PORTRAIT
        }
        return if (width > height) size.asLandscape() else size.asPortrait()
    }
}

fun Activity.openPrintDialog(request: PrintRequest, engine: PdfEngine): PrintJob {
    val manager = getSystemService(PrintManager::class.java) ?: throw FileProblem("Printing isn’t available on this device.")
    val attributes = PrintAttributes.Builder().apply { request.preferredMedia?.let(::setMediaSize) }.build()
    return manager.print(request.title, PdfPrintAdapter(request, engine), attributes)
}

fun Activity.shareFiles(files: List<File>) {
    if (files.isEmpty()) return
    val uris = files.map { FileProvider.getUriForFile(this, "$packageName.files", it) }
    val multiple = uris.size > 1
    val types = uris.map { contentResolver.getType(it) ?: "application/octet-stream" }.toSet()
    val mime = types.singleOrNull()
        ?: if (files.all { fileKind(it) == FileKind.IMAGE }) "image/*" else "*/*"
    val intent = Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
        type = mime
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newUri(contentResolver, files.first().name, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        if (multiple) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        else putExtra(Intent.EXTRA_STREAM, uris.first())
    }
    startActivity(Intent.createChooser(intent, "Share files"))
}

private class PdfPrintAdapter(
    private val request: PrintRequest,
    private val engine: PdfEngine,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null

    override fun onLayout(
        oldAttributes: PrintAttributes,
        newAttributes: PrintAttributes,
        cancellation: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellation.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder(request.file.name)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(request.pageCount)
            .build()
        callback.onLayoutFinished(info, oldAttributes != newAttributes)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellation: CancellationSignal,
        callback: WriteResultCallback,
    ) {
        worker?.cancel()
        if (cancellation.isCanceled) {
            destination.close()
            callback.onWriteCancelled()
            return
        }
        val selected = (0 until request.pageCount).filter { index -> pages.any { index in it.start..it.end } }
        if (selected.isEmpty()) {
            destination.close()
            callback.onWriteFailed("No pages selected.")
            return
        }
        val job = scope.launch {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                    withContext(Dispatchers.IO) { engine.writePrintPages(request.file, selected, output) }
                }
                if (cancellation.isCanceled) callback.onWriteCancelled()
                else callback.onWriteFinished(mergeRanges(selected))
            } catch (_: CancellationException) {
                callback.onWriteCancelled()
            } catch (_: Exception) {
                callback.onWriteFailed("Couldn’t prepare this print job.")
            } finally {
                cancellation.setOnCancelListener(null)
            }
        }
        worker = job
        cancellation.setOnCancelListener { job.cancel() }
    }

    override fun onFinish() {
        val active = worker
        if (active == null) request.discard()
        else active.invokeOnCompletion { request.discard() }
        scope.cancel()
    }

    private fun mergeRanges(indices: List<Int>): Array<PageRange> {
        val ranges = mutableListOf<PageRange>()
        var start = indices.first()
        var end = start
        for (page in indices.drop(1)) {
            if (page == end + 1) end = page
            else {
                ranges += PageRange(start, end)
                start = page
                end = page
            }
        }
        return (ranges + PageRange(start, end)).toTypedArray()
    }
}
