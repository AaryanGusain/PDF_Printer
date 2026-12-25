package com.widgetpreneur.pdfprinter

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import java.io.File
import java.util.UUID

/** Opens the real app with its tools unlocked and leaves the phone the way it was. */
abstract class WorkspaceTest {
    @get:Rule val compose = createEmptyComposeRule()
    protected val app: Application = ApplicationProvider.getApplicationContext()
    internal val library = DocumentLibrary(app)
    internal val engine = PdfEngine(app)
    internal val work = library.scratch()
    protected val tag = "Test " + UUID.randomUUID().toString().take(8)
    /** How long a screen may take. A run that is meant to fail can say "-e patience 10000", so that it does not wait a minute each time. */
    protected val patience = InstrumentationRegistry.getArguments().getString("patience")?.toLong() ?: 60_000L
    private val access = app.getSharedPreferences("access", 0)
    private val workspace = app.getSharedPreferences("workspace", 0)
    private var previousAccess: Boolean? = null
    private var previousState = mapOf<String, String?>()
    protected var previousIds = setOf<String>()
    private lateinit var launched: ActivityScenario<MainActivity>

    @Before fun unlock() = runBlocking {
        previousAccess = access.all["preview_unlocked"] as? Boolean
        previousState = listOf("recents", "conversions", "pdf_reading_positions").associateWith { workspace.getString(it, null) }
        previousIds = library.files().map { it.id }.toSet()
        access.edit().putBoolean("preview_unlocked", true).commit()
        Unit
    }

    @After fun restore() = runBlocking {
        access.edit().apply { previousAccess?.let { putBoolean("preview_unlocked", it) } ?: remove("preview_unlocked") }.commit()
        workspace.edit().apply { previousState.forEach { (key, value) -> putString(key, value) } }.commit()
        newFiles().forEach { library.delete(it.id) }
        work.deleteRecursively()
        Unit
    }

    internal val model: WorkspaceModel get() {
        lateinit var found: WorkspaceModel
        launched.onActivity { found = ViewModelProvider(it as ComponentActivity)[WorkspaceModel::class.java] }
        return found
    }

    protected fun home(steps: () -> Unit) = ActivityScenario.launch(MainActivity::class.java).use {
        launched = it
        visible("Scan document").assertExists()
        steps()
    }

    /** Opens the app as someone without a plan sees it: from the introduction on or, once it was seen, from the page with the prices on. */
    protected fun withoutPlan(introduced: Boolean = true, intent: Intent = Intent(app, MainActivity::class.java), steps: () -> Unit) {
        val seen = workspace.getBoolean("onboarding_finished", false)
        workspace.edit().putBoolean("onboarding_finished", introduced).commit()
        access.edit().remove("preview_unlocked").commit()
        try {
            ActivityScenario.launch<MainActivity>(intent).use {
                launched = it
                steps()
            }
        } finally { workspace.edit().putBoolean("onboarding_finished", seen).commit() }
    }

    protected fun onUi(action: () -> Unit) { launched.onActivity { action() }; compose.waitForIdle() }

    /** What Android does when the phone is turned: it closes the window and builds it again. */
    protected fun recreate() { compose.waitForIdle(); launched.recreate(); compose.waitForIdle() }

    /** Two touches on one place, both before Android can show whatever the first one opens. */
    protected fun tapTwice(place: Offset) = launched.onActivity { activity ->
        repeat(2) {
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(start, start + 20, action, place.x, place.y, 0)
                activity.window.decorView.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }

    /** Holds the phone sideways during these steps. Android builds the window again on each turn. */
    protected fun turned(steps: () -> Unit) {
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        try { steps() } finally { turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT) }
    }

    private fun turn(request: Int, orientation: Int) {
        launched.onActivity { it.requestedOrientation = request }
        var now = 0
        compose.waitUntil("The phone is turned", 20_000) {
            launched.onActivity { now = it.resources.configuration.orientation }
            now == orientation
        }
        compose.waitForIdle()
    }

    /** Opens a screen in the way its button does and waits for it. */
    internal inline fun <reified T : Route> open(crossinline start: WorkspaceModel.() -> Unit): T {
        val model = model
        onUi { model.start() }
        return arrived()
    }

    internal inline fun <reified T : Route> arrived(): T {
        val model = model
        compose.waitUntil(patience) { model.route is T || model.error != null }
        model.error?.let { throw AssertionError("The app says: $it") }
        compose.waitForIdle()
        return model.route as T
    }

    protected fun visible(text: String, substring: Boolean = false): SemanticsNodeInteraction {
        compose.waitUntil(patience) { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodesWithText(text, substring).onFirst()
    }

    protected fun described(description: String): SemanticsNodeInteraction {
        compose.waitUntil(patience) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodesWithContentDescription(description).onFirst()
    }

    internal fun newFiles() = runBlocking { library.files().filter { it.id !in previousIds } }

    internal fun stored(file: File, pages: Int): OpenDocument = runBlocking {
        library.add(listOf(file)).single().let { OpenDocument(it.file, FileKind.PDF, pages, it.id) }
    }

    internal fun read(file: File): String = engine.load(file).use { PDFTextStripper().getText(it) }

    protected fun asset(name: String): File = work.resolve(name).also { file ->
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
    }
}

/** How much of a part of a picture is ink, from 0 to 1. The place is a part of the whole picture. */
internal fun Bitmap.ink(place: PageRegion, dark: Int = 110): Float {
    var count = 0
    var all = 0
    for (x in (place.left * width).toInt() until (place.right * width).toInt()) for (y in (place.top * height).toInt() until (place.bottom * height).toInt()) {
        val color = getPixel(x, y)
        all++
        if (Color.red(color) < dark && Color.green(color) < dark && Color.blue(color) < dark) count++
    }
    return count / all.coerceAtLeast(1).toFloat()
}
