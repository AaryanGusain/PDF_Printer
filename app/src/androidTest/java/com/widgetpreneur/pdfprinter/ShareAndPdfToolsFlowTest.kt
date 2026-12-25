package com.widgetpreneur.pdfprinter

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ShareAndPdfToolsFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val access = app.getSharedPreferences("access", 0)
    private val workspace = app.getSharedPreferences("workspace", 0)
    private val library = DocumentLibrary(app)
    private val fixture = library.scratch()
    private val tag = "Shared Fixture " + UUID.randomUUID().toString().take(8)
    private var oldAccess: Boolean? = null
    private var oldOnboarding: Boolean? = null
    private var oldRecents: String? = null
    private var previousIds = setOf<String>()

    @Before fun captureState() = runBlocking {
        oldAccess = access.all["preview_unlocked"] as? Boolean
        oldOnboarding = workspace.all["onboarding_finished"] as? Boolean
        oldRecents = workspace.getString("recents", null)
        previousIds = library.files().map { it.id }.toSet()
    }

    @After fun cleanup() = runBlocking {
        access.edit().apply {
            if (oldAccess == null) remove("preview_unlocked") else putBoolean("preview_unlocked", oldAccess!!)
        }.commit()
        workspace.edit().apply {
            if (oldOnboarding == null) remove("onboarding_finished") else putBoolean("onboarding_finished", oldOnboarding!!)
            putString("recents", oldRecents)
        }.commit()
        library.files().filter {
            it.id !in previousIds && (it.title.startsWith(tag) || it.title.startsWith("Merged PDF "))
        }.forEach { library.delete(it.id) }
        File(app.filesDir, "incoming-shares").listFiles().orEmpty().forEach { batch ->
            val staged = batch.walkTopDown().filter(File::isFile).toList()
            if (staged.isNotEmpty() && staged.all { it.name.startsWith(tag) }) batch.deleteRecursively()
        }
        fixture.deleteRecursively()
        Unit
    }

    @Test fun coldShareWaitsForOnboardingAndSurvivesActivityRecreation() {
        access.edit().remove("preview_unlocked").commit()
        workspace.edit().remove("onboarding_finished").commit()
        val file = runBlocking { makeFixture(PdfEngine(app), fixture, "$tag.pdf") }
        ActivityScenario.launch<MainActivity>(share(listOf(uri(file)), "application/pdf")).use { scenario ->
            visible("ALL YOUR\nDOCUMENT TOOLS").assertIsDisplayed()
            compose.waitUntil(timeoutMillis = 10_000) {
                File(app.filesDir, "incoming-shares").listFiles().orEmpty().any { directory ->
                    !directory.name.startsWith(".") &&
                        directory.walkTopDown().any { it.name == file.name }
                }
            }
            scenario.recreate()
            visible("CONTINUE").performClick()
            visible("CREATE & EDIT\nPDFs").assertIsDisplayed()
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            visible("ALL YOUR\nDOCUMENT TOOLS").assertIsDisplayed()
            repeat(2) { visible("CONTINUE").performClick() }
            visible("PRINT FROM\nYOUR PHONE").assertIsDisplayed()
            visible("CONTINUE").performClick()
            visible("SCAN. SIGN.\nSEND.").assertIsDisplayed()
            visible("CONTINUE").performClick()
            visible("PRINTERS ON YOUR NETWORK").assertIsDisplayed()
            visible("CONTINUE").performClick()
            visible("START 3-DAY FREE TRIAL").performClick()
            visible(tag).assertIsDisplayed()
            visible("Print").assertIsDisplayed()
            scenario.recreate()
            visible(tag).assertIsDisplayed()
            val matches = runBlocking { library.files().count { it.title == tag } }
            assertEquals(1, matches)
        }
    }

    @Test fun directPdfIntentOpensInViewer() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val file = runBlocking { makeFixture(PdfEngine(app), fixture, "$tag.pdf") }
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri(file), "application/pdf")
            .setPackage(app.packageName).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(MainActivity::class.java.name, open.resolveActivity(app.packageManager)?.className)
        ActivityScenario.launch<MainActivity>(open).use {
            visible(tag).assertIsDisplayed()
            visible("Page 1 of 2").assertIsDisplayed()
        }
    }

    @Test fun warmPdfShareOpensMergeThenExtractsNonconsecutivePages() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val sources = runBlocking {
            val engine = PdfEngine(app)
            listOf(makeFixture(engine, fixture, "$tag A.pdf"), makeFixture(engine, fixture, "$tag B.pdf"))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            visible("Scan document").assertIsDisplayed()
            scenario.onActivity { it.startActivity(share(sources.map(::uri), "application/pdf")) }
            visible("$tag A.pdf").assertIsDisplayed()
            visible("$tag B.pdf").assertIsDisplayed()
            compose.onNodeWithContentDescription("Move file 1 down").performClick()
            visible("Merge files").performClick()
            visible("Page 1 of 4").assertIsDisplayed()
            compose.onNodeWithContentDescription("PDF actions").performClick()
            visible("Extract Pages").performClick()
            visible("Page 1").performClick()
            visible("Page 3").performClick()
            visible("Extract selected pages").performClick()
            visible("Page 1 of 2").assertIsDisplayed()
            assertEquals(2, runBlocking { library.files().count { it.id !in previousIds && it.title.startsWith("Merged PDF ") } })
        }
    }

    @Test fun sharedImagesOpenImageOrder() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        runBlocking { makeFixture(PdfEngine(app), fixture, "$tag.pdf") }
        val paths = listOf("Landscape.png", "Portrait.png")
        val files = paths.mapIndexed { index, name ->
            val renamed = File(fixture, tag + " " + index + ".png")
            check(File(fixture, name).renameTo(renamed))
            renamed
        }
        ActivityScenario.launch<MainActivity>(share(files.map(::uri), "image/*")).use {
            visible("Arrange the images in PDF page order.").assertIsDisplayed()
            visible(files[0].name).assertIsDisplayed()
            visible("Create PDF").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            visible("Scan document").assertIsDisplayed()
        }
    }

    @Test fun sharedFileWithoutReadableAccessShowsError() {
        access.edit().putBoolean("preview_unlocked", true).commit()
        val missing = uri(File(fixture, "$tag Missing.pdf"))
        ActivityScenario.launch<MainActivity>(share(listOf(missing), "application/pdf")).use {
            visible("A shared file is unavailable. Share it again from the original app.").assertIsDisplayed()
            visible("OK").performClick()
            visible("Scan document").assertIsDisplayed()
            assertEquals(previousIds, runBlocking { library.files().map { it.id }.toSet() })
        }
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)

    private fun share(uris: List<Uri>, mime: String): Intent = Intent(app, MainActivity::class.java).apply {
        action = if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
        type = mime
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri("Test share", uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }

    private fun visible(text: String): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text, useUnmergedTree = false)
    }
}
