package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android keeps the state of the screens while an update is installed. The update may give every class another name, so
 * nothing that Android keeps may name a class of this app.
 */
@RunWith(AndroidJUnit4::class)
class UpdatedAppTest : WorkspaceTest() {
    /** The classes of this app that are named in what Android keeps while the app is closed. */
    private fun keptClasses(): List<String> {
        var kept: ByteArray? = null
        val watch = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
                val parcel = Parcel.obtain()
                try { parcel.writeBundle(outState); kept = parcel.marshall() } finally { parcel.recycle() }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(watch)
        try { recreate() } finally { app.unregisterActivityLifecycleCallbacks(watch) }
        val text = checkNotNull(kept) { "Android kept nothing" }.toString(Charsets.ISO_8859_1)
        assertTrue("The state of the screens is in it", text.length > 200)
        // Java objects carry the name of their class in their bytes.
        return Regex("com\\.widgetpreneur\\.pdfprinter\\.[A-Z]\\w*").findAll(text).map { it.value.substringAfterLast('.') }.distinct().toList()
    }

    @Test fun myFilesKeepsNoClassNames() = home {
        visible("My Files").performClick()
        visible("Favorites").performClick()
        assertEquals(emptyList<String>(), keptClasses())
        visible("No favorites yet", substring = true).assertExists()
    }

    @Test fun aTableKeepsNoClassNames() {
        val sheet = runBlocking { library.add(listOf(work.resolve("$tag.csv").also { it.writeText("Name,Total\nRiley,20\n") })).single() }
        home {
            open<Route.EditableResult> { push(Route.EditableResult(sheet)) }
            assertEquals(emptyList<String>(), keptClasses())
        }
    }

    @Test fun thePricesKeepNoClassNames() = withoutPlan {
        visible("Check printer setup")
        assertEquals(emptyList<String>(), keptClasses())
    }

    @Test fun theIntroductionKeepsNoClassNamesAndItsPage() = withoutPlan(introduced = false) {
        visible("CONTINUE").performClick()
        compose.waitForIdle()
        visible("CONTINUE").performClick()
        visible("PRINTERS ON YOUR NETWORK").assertExists()
        assertEquals(emptyList<String>(), keptClasses())
        visible("PRINTERS ON YOUR NETWORK").assertExists()
    }
}
