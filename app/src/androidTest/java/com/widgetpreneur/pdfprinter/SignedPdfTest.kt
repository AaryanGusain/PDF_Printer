package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A changed copy of a digitally signed PDF can lose its signature. People have to know before they save. */
class SignedPdfTest : WorkspaceTest() {
    private val warning = "A rewritten copy may invalidate digital signatures."

    private fun pdf(signed: Boolean): File {
        val plain = makeTextPdf(work.resolve("$tag plain.pdf"))
        if (!signed) return plain
        val file = work.resolve("$tag signed.pdf")
        engine.load(plain).use { pdf ->
            val form = PDAcroForm(pdf).also { pdf.documentCatalog.acroForm = it }
            val signature = PDSignature().apply {
                setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
                setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
                cosObject.setItem(COSName.BYTERANGE, COSArray().apply { listOf(0L, 10L, 20L, 10L).forEach { add(COSInteger.get(it)) } })
                setContents(ByteArray(16) { 1 })
            }
            form.fields = listOf(PDSignatureField(form).also { it.cosObject.setItem(COSName.V, signature) })
            pdf.save(file)
        }
        return file
    }

    private fun tools(signed: Boolean, check: (String) -> Unit) = home {
        val file = runBlocking { library.add(listOf(pdf(signed))).single() }
        for (tool in listOf("Fill & Sign" to "Save filled copy", "Mark up" to "Save marked-up copy", "Edit" to "Save a Copy")) {
            open<Route.Detail> { open(file) }
            visible(tool.first).performClick()
            visible(tool.second).assertExists()
            check(tool.first)
            onUi { model.pop(); model.pop() }
        }
    }

    @Test fun everyEditorWarnsForASignedPdf() = tools(signed = true) { compose.onNodeWithText(warning).assertIsDisplayed() }

    @Test fun nobodyIsWarnedWithoutASignature() = tools(signed = false) { assertEquals(it, 0, compose.onAllNodesWithText(warning).fetchSemanticsNodes().size) }
}
