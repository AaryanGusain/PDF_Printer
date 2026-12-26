package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** A PDF made from a text is only replaced by one with another text when somebody asked for it. */
@RunWith(AndroidJUnit4::class)
class ChangedTextTest : WorkspaceTest() {
    private fun names() = newFiles().map { it.file.name }.toSet()

    private fun start(labels: Boolean = false) = onUi {
        model.push(Route.CreateTextPdf(TextPdfDraft(initialName = "$tag Note", print = !labels, labels = labels).also { it.text = "First text" }))
    }

    private fun make(label: String = "Prepare print") = visible(label).performScrollTo().performClick()

    private fun made() { arrived<Route.PreparePrint>(); onUi { model.pop() } }

    private fun write(text: String) = onUi { (model.route as Route.CreateTextPdf).draft.text = text }

    private fun texts() = newFiles().associate { it.file.name to read(it.file) }

    @Test fun aDifferentTextCanBeKeptBesideTheFirst() = home {
        start(); make(); made()
        write("Second text"); make()
        visible("Replace “$tag Note.pdf”?").assertIsDisplayed()
        assertEquals("Nothing is replaced before the answer", setOf("$tag Note.pdf"), names())
        recreate()
        visible("Keep both").performClick(); made()
        assertEquals(setOf("$tag Note.pdf", "$tag Note (2).pdf"), names())
        assertTrue("First text" in texts().getValue("$tag Note.pdf"))
        assertTrue("Second text" in texts().getValue("$tag Note (2).pdf"))
        // The same text again is no question and no new file.
        make(); made()
        assertEquals(2, newFiles().size)
    }

    @Test fun aCorrectionCanReplaceTheFirst() = home {
        start(); make(); made()
        write("Corrected text"); make()
        visible("Replace").performClick(); made()
        assertEquals(setOf("$tag Note.pdf"), names())
        assertTrue("Corrected text" in texts().getValue("$tag Note.pdf"))
    }

    @Test fun aSecondSheetOfLabelsAsksToo() = home {
        start(labels = true); make("Prepare labels"); made()
        write("Second address"); make("Prepare labels")
        visible("Keep both").performClick(); made()
        assertEquals(setOf("$tag Note.pdf", "$tag Note (2).pdf"), names())
        assertTrue("First text" in texts().getValue("$tag Note.pdf"))
    }
}
