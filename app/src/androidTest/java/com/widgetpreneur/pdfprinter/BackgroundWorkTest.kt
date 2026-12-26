package com.widgetpreneur.pdfprinter

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Long work while people use another app. */
class BackgroundWorkTest : WorkspaceTest() {
    private val title = "Long ${System.nanoTime()}"
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val notifications = app.getSystemService(NotificationManager::class.java)

    @Before fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(app.packageName, "android.permission.POST_NOTIFICATIONS")
        notifications.cancelAll()
    }

    @After fun leaveNothing() = runBlocking {
        notifications.cancelAll()
        library.snapshot().folders.filter { it.name.startsWith(title) }.forEach { library.deleteFolder(it.id) }
    }

    private fun export(pages: Int) {
        val file = work.resolve("$title.pdf")
        PDDocument().use { pdf -> repeat(pages) { pdf.addPage(PDPage(PDRectangle.A4)) }; pdf.save(file) }
        val item = runBlocking { library.add(listOf(file)).single() }
        onActivity { model.useSaved(listOf(item), SourceMode.PDF_TO_IMAGES) }
        until("The export runs") { model.progress != null }
    }

    /** Without Compose, which has nothing to say while the window is not on screen. */
    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            assertTrue("$what (not within $seconds s)", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
    }

    private fun useAnotherApp() {
        automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        until("Another app is in front") { automation.rootInActiveWindow?.packageName.let { it != null && it != app.packageName } }
    }

    private fun comeBack() {
        automation.executeShellCommand("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/.MainActivity").close()
        until("The app is back") { automation.rootInActiveWindow?.packageName == app.packageName }
    }

    @Suppress("DEPRECATION") // Android still tells an app about its own services.
    private fun protected() = app.getSystemService(ActivityManager::class.java).getRunningServices(20).any { it.service.className.endsWith("WorkService") && it.foreground }

    private fun notification(title: String): Notification? = notifications.activeNotifications.map { it.notification }
        .firstOrNull { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == title }

    @Test fun workIsShownAndGoesOnWhileAnotherAppIsOpen() = home {
        export(150)
        useAnotherApp()
        until("Android knows that the app is busy", 10) { protected() }
        until("The page is shown") { notification("Exporting pages…")?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.matches(Regex("Page \\d+ of 150")) == true }
        val shown = notification("Exporting pages…")!!.extras
        assertEquals(150, shown.getInt(Notification.EXTRA_PROGRESS_MAX))
        val before = shown.getInt(Notification.EXTRA_PROGRESS)
        until("The count goes on") { (notification("Exporting pages…")?.extras?.getInt(Notification.EXTRA_PROGRESS) ?: 150) > before }

        until("The export is finished", 120) { model.busy == null }
        assertEquals(150, (model.route as Route.Exported).files.size)
        until("People are told") { notification("Finished: exporting pages") != null }
        until("The app is not busy any more") { !protected() && notification("Exporting pages…") == null }

        // If Android removes the app now, the result is there at the next start.
        val stored = File(app.filesDir, "screens").listFiles().orEmpty().maxBy(File::lastModified).readText()
        assertTrue("The result is stored", "\"exported\"" in stored)

        comeBack()
        visible("150 JPEGs saved to My Files", substring = true)
        until("The message is not needed any more") { notification("Finished: exporting pages") == null }
    }

    @Test fun workCanBeCanceledFromItsNotification() = home {
        export(400)
        useAnotherApp()
        until("The work is shown") { notification("Exporting pages…") != null }
        notification("Exporting pages…")!!.actions.single().actionIntent.send()
        until("The work stops") { model.busy == null }
        until("Nothing is shown any more") { !protected() && notifications.activeNotifications.isEmpty() }
        comeBack()
        visible("Scan document")
        assertNull(model.error)
        assertTrue("Nothing is left behind", runBlocking { library.files() }.none { it.file.extension == "jpg" && it.title.startsWith(title) })
    }

    @Test fun theMessageGoesWhenPeopleComeBack() = home {
        export(150)
        useAnotherApp()
        until("The work is shown") { protected() }
        comeBack()
        until("The window shows it again") { !protected() && notification("Exporting pages…") == null }
        until("The export is finished", 120) { model.busy == null }
        assertNull("Nobody has to be told", notification("Finished: exporting pages"))
        visible("150 JPEGs saved to My Files", substring = true)
    }

    @Test fun workThatAndroidStoppedIsReported() = home {
        export(400)
        removeFromMemory()
        visible("The app was closed before this was finished: Exporting pages. Please start it again.")
        onUi { model.dismissError() }
        removeFromMemory()
        assertNull("It is told once", model.error)
    }
}
