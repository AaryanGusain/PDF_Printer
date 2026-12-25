package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Rule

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
    private var introduced = false
    private var previousState = mapOf<String, String?>()
    protected var previousIds = setOf<String>()
    private lateinit var launched: ActivityScenario<MainActivity>

    @Before fun unlock() = runBlocking {
        previousAccess = access.all["preview_unlocked"] as? Boolean
        introduced = workspace.getBoolean("onboarding_finished", false)
        previousState = listOf("recents", "conversions", "pdf_reading_positions").associateWith { workspace.getString(it, null) }
        previousIds = library.files().map { it.id }.toSet()
        access.edit().putBoolean("preview_unlocked", true).commit()
        Unit
    }

    @After fun restore() = runBlocking {
        access.edit().apply { previousAccess?.let { putBoolean("preview_unlocked", it) } ?: remove("preview_unlocked") }.commit()
        workspace.edit().apply { previousState.forEach { (key, value) -> putString(key, value) } }.putBoolean("onboarding_finished", introduced).commit()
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

    /** Opens the app the way another app does it. */
    protected fun launched(intent: Intent, steps: (activity: () -> Activity) -> Unit) = ActivityScenario.launch<MainActivity>(intent).use { scenario ->
        launched = scenario
        lateinit var window: Activity
        scenario.onActivity { window = it }
        steps { window }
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

    /** The subscription runs out while the app is open. Whoever has one saw the introduction long ago. */
    @Suppress("UNCHECKED_CAST")
    protected fun planEnds() {
        access.edit().remove("preview_unlocked").commit()
        val unlocked = WorkspaceModel::class.java.getDeclaredField("previewUnlocked\$delegate").apply { isAccessible = true }
        val model = model
        onUi { model.finishOnboarding() }
        onUi { (unlocked.get(model) as MutableState<Boolean>).value = false }
    }

    /** Android takes the app out of memory and opens it again later. */
    protected fun removeFromMemory() {
        val before = model
        compose.waitForIdle()
        app.withoutMemory { launched.recreate() }
        before.viewModelScope.cancel()
        assertNotSame("The app was really removed", before, model)
        compose.waitForIdle()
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

    protected fun onActivity(action: (Activity) -> Unit) { launched.onActivity { action(it) } }

    private fun keyboardOpen(): Boolean {
        var open = false
        launched.onActivity { open = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        return open
    }

    /** Fills the only field of a screen. While a keyboard connects, it puts the field back to what it held before, so this looks whether the text stays. */
    protected fun type(text: String) {
        val field = compose.onNode(hasSetTextAction())
        compose.waitUntil("The keyboard is open", patience) {
            // Android forgets the wish for a keyboard while the window is not in front yet, so it is tapped again.
            if (!keyboardOpen()) field.performClick()
            Thread.sleep(1_000)
            keyboardOpen()
        }
        compose.waitUntil("“$text” stays in the field", patience) {
            field.performTextReplacement(text)
            Thread.sleep(400)
            compose.waitForIdle()
            field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == text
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

    internal fun read(file: File): String = engine.load(file).use { it.visibleText() }

    protected fun asset(name: String): File = work.resolve(name).also { file ->
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
    }
}

/** Android keeps the saved state of the screen and drops everything the app had in memory, without telling it. */
@Suppress("UNCHECKED_CAST")
internal fun Application.withoutMemory(recreate: () -> Unit) {
    val forget = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
            val models = ViewModelStore::class.java.getDeclaredField("map").apply { isAccessible = true }
            (models.get((activity as ComponentActivity).viewModelStore) as MutableMap<String, Any>).clear()
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    registerActivityLifecycleCallbacks(forget)
    try { recreate() } finally { unregisterActivityLifecycleCallbacks(forget) }
}

/** The words that people see on the pages, also those in the fields of a form. The fields of the open [PDDocument] are gone afterwards. */
internal fun PDDocument.visibleText(): String {
    documentCatalog.acroForm?.flatten()
    return PDFTextStripper().getText(this)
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
