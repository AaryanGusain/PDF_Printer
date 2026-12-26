package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The files are more important than the list with their folders, favorites and deletions. */
@RunWith(AndroidJUnit4::class)
class DamagedListTest : WorkspaceTest() {
    private val root = File(app.filesDir, "library")
    private val list = File(root, ".catalog.json")

    /** Does something to the list and puts the one from before back afterwards. */
    private fun withList(damage: () -> Unit, steps: () -> Unit) {
        val before = list.takeIf { it.isFile }?.readBytes()
        val others = root.list().orEmpty().toSet()
        damage()
        try { steps() } finally {
            list.deleteRecursively()
            root.listFiles().orEmpty().filter { it.name.startsWith(".catalog") && it.name !in others }.forEach { it.delete() }
            before?.let(list::writeBytes)
        }
    }

    @Test fun aDamagedListDoesNotCloseTheAppAndKeepsEveryFile() {
        val active = stored(makeTextPdf(work.resolve("$tag Active.pdf")), 2)
        val deleted = stored(makeTextPdf(work.resolve("$tag Deleted.pdf")), 2)
        runBlocking { library.trash(setOf(deleted.id!!)) }
        val broken = "{\"folders\":[{\"id\":"
        withList({ list.writeText(broken) }) {
            home {
                compose.waitUntil(patience) { model.items.map { it.id }.containsAll(listOf(active.id, deleted.id)) }
                visible("Folders, favorites and deletions were reset", substring = true).assertIsDisplayed()
                assertTrue("The damaged list is kept", root.listFiles().orEmpty().any { it.name.startsWith(".catalog") && it.name != list.name && it.readText() == broken })
                onUi { model.error = null }
                recreate()
                onUi { model.reloadSavedState() }
                compose.waitForIdle()
                Thread.sleep(500)
                assertNull("It is said once", model.error)
                // The new list works.
                runBlocking { library.favorite(setOf(active.id!!), true) }
                assertTrue(runBlocking { library.snapshot() }.placement(active.id!!).favorite)
            }
        }
    }

    @Test fun aListThatAndroidCannotReadDoesNotCloseTheApp() {
        val file = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        withList({ list.delete(); assertTrue(list.mkdirs()) }) {
            home {
                visible("Couldn’t read My Files information.", substring = true).assertIsDisplayed()
                onUi { model.error = null; model.reloadSavedState() }
                visible("Couldn’t read My Files information.", substring = true).assertIsDisplayed()
                // As soon as it can be read again, everything is back.
                assertTrue(list.delete())
                onUi { model.error = null; model.reloadSavedState() }
                compose.waitUntil(patience) { model.items.any { it.id == file.id } }
            }
        }
    }
}
