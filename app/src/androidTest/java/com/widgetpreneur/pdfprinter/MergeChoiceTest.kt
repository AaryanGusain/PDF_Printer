package com.widgetpreneur.pdfprinter

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which files get into the list of Merge PDFs. */
class MergeChoiceTest : WorkspaceTest() {
    @Test fun theSameFileCanBeAddedTwice() {
        val form = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        home {
            val draft = open<Route.Merge> { chooseTool(SourceMode.MERGE) }.draft
            val item = runBlocking { library.files() }.first { it.id == form.id }
            repeat(2) { onUi { model.useSaved(listOf(item), SourceMode.MERGE) } }
            assertEquals(2, draft.files.size)
            onUi { model.merge(draft) }
            assertEquals(4, arrived<Route.Detail>().document.pages)
        }
    }
}
