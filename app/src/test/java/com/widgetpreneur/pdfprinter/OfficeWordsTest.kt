package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertTrue
import org.junit.Test

/** Only the newer Office files can be read, so the texts that offer it name them before anything is chosen. */
class OfficeWordsTest {
    @Test fun theOfficeFilesThatCanBeReadAreNamed() {
        for (text in listOf(SourceMode.OFFICE_TO_PDF.prompt, PdfTool.OFFICE_TO_PDF.summary))
            for (ending in listOf(".docx", ".xlsx", ".pptx")) assertTrue("“$text” does not name $ending", ending in text)
    }
}
