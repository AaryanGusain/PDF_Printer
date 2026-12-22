package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.multipdf.PDFCloneUtility
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

internal suspend fun PdfEngine.mergePdfs(inputs: List<File>, output: File): File {
    if (inputs.size < 2) throw FileProblem("Choose at least two PDFs.")
    val merger = PDFMergerUtility()
    PDDocument(memoryUsage()).use { destination ->
        inputs.forEach { file ->
            coroutineContext.ensureActive()
            load(file).use { source ->
                source.requireAssembly()
                merger.appendDocument(destination, source)
            }
        }
        coroutineContext.ensureActive()
        destination.save(output)
    }
    check(output, FileKind.PDF)
    return output
}

internal suspend fun PdfEngine.extractPages(file: File, selected: Set<Int>, output: File): File {
    load(file).use { source ->
        source.requireAssembly()
        if (!source.currentAccessPermission.canExtractContent()) {
            throw FileProblem("This PDF doesn’t allow exporting its pages.")
        }
        if (selected.isEmpty()) throw FileProblem("Select at least one page.")
        if (selected.any { it !in 0 until source.numberOfPages }) throw FileProblem("One of the selected pages no longer exists.")

        PDDocument(memoryUsage()).use { destination ->
            val copier = PDFCloneUtility(destination)
            selected.sorted().forEach { index ->
                coroutineContext.ensureActive()
                val original = source.getPage(index)
                val pageDictionary = COSDictionary(original.cosObject).apply {
                    removeItem(COSName.PARENT)
                    removeItem(COSName.ANNOTS)
                    removeItem(COSName.STRUCT_PARENTS)
                }
                PDPage(pageDictionary).apply {
                    resources = original.resources
                    mediaBox = original.mediaBox
                    cropBox = original.cropBox
                    rotation = original.rotation
                }
                val page = PDPage(copier.cloneForNewDocument(pageDictionary) as COSDictionary)
                destination.addPage(page)
                page.annotations = original.annotations.map { annotation ->
                    val dictionary = COSDictionary(annotation.cosObject).apply {
                        // A source annotation can refer back to its old page or a removed page.
                        for (key in listOf(COSName.P, COSName.PARENT, COSName.getPDFName("Popup"), COSName.getPDFName("IRT"))) {
                            removeItem(key)
                        }
                        if (annotation is PDAnnotationLink) {
                            removeItem(COSName.DEST)
                            if (annotation.action is PDActionGoTo) removeItem(COSName.A)
                        }
                    }
                    PDAnnotation.createAnnotation(copier.cloneForNewDocument(dictionary)).apply { setPage(page) }
                }
            }
            coroutineContext.ensureActive()
            destination.save(output)
        }
    }
    check(output, FileKind.PDF)
    return output
}

private fun PDDocument.requireAssembly() {
    val permission = currentAccessPermission
    if (!permission.canAssembleDocument() || (isEncrypted && !permission.isOwnerPermission)) {
        throw FileProblem("This PDF doesn’t allow page changes. Choose an unrestricted copy.")
    }
}

data class PdfSizeReduction(val before: Long, val after: Long)

internal suspend fun PdfEngine.compressPdf(file: File, output: File): PdfSizeReduction? {
    val before = file.length()
    var accepted = false
    try {
        val changed = load(file).use { document ->
            val permission = document.currentAccessPermission
            if (!permission.canModify() || (document.isEncrypted && !permission.isOwnerPermission)) {
                throw FileProblem("This PDF doesn’t allow compression. Choose an unrestricted copy.")
            }
            val compressor = PdfImageCompressor(document)
            document.pages.forEach { page -> compressor.visit(page.resources) }
            coroutineContext.ensureActive()
            if (compressor.changed) document.save(output)
            compressor.changed
        }
        if (!changed || output.length() >= before) return null
        check(output, FileKind.PDF)
        accepted = true
        return PdfSizeReduction(before, output.length())
    } finally {
        if (!accepted) output.delete()
    }
}

private class PdfImageCompressor(private val document: PDDocument) {
    private val visited = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
    private val replacements = IdentityHashMap<COSStream, PDImageXObject?>()
    var changed = false
        private set

    suspend fun visit(root: PDResources?) {
        if (root == null) return
        val pending = ArrayDeque<PDResources>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val resources = pending.removeLast()
            if (!visited.add(resources.cosObject)) continue

            for (name in resources.xObjectNames.toList()) {
                coroutineContext.ensureActive()
                when (val xObject = resources.getXObject(name)) {
                    is PDFormXObject -> xObject.resources?.let(pending::add)
                    is PDImageXObject -> {
                        val key = xObject.cosObject
                        if (!replacements.containsKey(key)) replacements[key] = recompress(xObject)
                        val smaller = replacements[key] ?: continue
                        replacements[smaller.cosObject] = null
                        resources.put(name, smaller)
                        changed = true
                    }
                }
            }
        }
    }

    private fun recompress(image: PDImageXObject): PDImageXObject? {
        val oldLength = image.cosObject.getLong(COSName.LENGTH)
        if (oldLength < 32_768 || image.width < 1 || image.height < 1 || image.isStencil ||
            image.bitsPerComponent != 8 || image.cosObject.containsKey(COSName.DECODE) ||
            image.cosObject.containsKey(COSName.MASK) || image.cosObject.containsKey(COSName.SMASK) ||
            image.cosObject.getInt(COSName.getPDFName("SMaskInData"), 0) != 0) return null

        return try {
            val color = image.colorSpace
            if (color !is PDDeviceRGB && color !is PDDeviceGray) return null
            val longest = max(image.width, image.height)
            val original = image.getImage(null, (longest / 2_200).coerceAtLeast(1))
            try {
                val scale = (2_200f / max(original.width, original.height)).coerceAtMost(1f)
                val bitmap = if (scale < 1f) {
                    Bitmap.createScaledBitmap(original, (original.width * scale).roundToInt().coerceAtLeast(1),
                        (original.height * scale).roundToInt().coerceAtLeast(1), true)
                } else original
                try {
                    val encoded = JPEGFactory.createFromImage(document, bitmap, .80f)
                    encoded.interpolate = image.interpolate
                    encoded.takeIf { it.cosObject.getLong(COSName.LENGTH) < oldLength }
                } finally {
                    if (bitmap !== original) bitmap.recycle()
                }
            } finally { original.recycle() }
        } catch (_: IOException) {
            null
        }
    }
}
