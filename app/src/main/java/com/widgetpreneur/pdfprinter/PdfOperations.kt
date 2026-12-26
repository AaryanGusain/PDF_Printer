package com.widgetpreneur.pdfprinter

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.multipdf.PDFCloneUtility
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

internal suspend fun PdfEngine.mergePdfs(inputs: List<File>, output: File): File {
    if (inputs.size < 2) throw FileProblem("Choose at least two PDFs.")
    val merger = PDFMergerUtility()
    PDDocument(memoryUsage()).use { destination ->
        inputs.forEach { file ->
            coroutineContext.ensureActive()
            load(file).use { source ->
                if (source.isEncrypted) throw FileProblem(protectedInMerge(listOf(file)))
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
        if (!PdfUse.EXTRACT.allowedBy(source.rights)) throw FileProblem("This PDF doesn’t allow taking out pages.")
        if (selected.isEmpty()) throw FileProblem("Select at least one page.")
        if (selected.any { it !in 0 until source.numberOfPages }) throw FileProblem("One of the selected pages no longer exists.")

        // The form itself stays behind, so its answers become part of their pages.
        for (index in selected) flattenAnnotations(source, source.getPage(index), printing = false) { it is PDAnnotationWidget }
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
                page.annotations = original.annotations.filterNot { it is PDAnnotationWidget }.map { annotation ->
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
            saveCopy(destination, file, output, original = source)
        }
    }
    return output
}

internal fun protectedInMerge(files: List<File>) = files.joinToString { "“${it.nameWithoutExtension}”" } +
    (if (files.size == 1) " is" else " are") + " protected, and a merged PDF would lose that protection. Choose PDFs that aren’t protected."
