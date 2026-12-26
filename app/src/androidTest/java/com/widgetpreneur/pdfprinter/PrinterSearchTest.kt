package com.widgetpreneur.pdfprinter

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The last page of the introduction looks for printers. */
@RunWith(AndroidJUnit4::class)
class PrinterSearchTest : WorkspaceTest() {
    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { result ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Goes through the introduction of a fresh installation up to its last page. */
    private fun introduction(steps: () -> Unit) {
        val workspace = app.getSharedPreferences("workspace", 0)
        val access = app.getSharedPreferences("access", 0)
        val seen = workspace.getBoolean("onboarding_finished", false)
        workspace.edit().remove("onboarding_finished").commit()
        access.edit().remove("preview_unlocked").commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                for (page in listOf("ALL YOUR\nDOCUMENT TOOLS", "CREATE & EDIT\nPDFs")) {
                    visible(page).assertExists()
                    visible("CONTINUE").performClick()
                }
                steps()
            }
        } finally { workspace.edit().putBoolean("onboarding_finished", seen).commit() }
    }

    private fun shown(text: String, substring: Boolean = true) = compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty()

    @Test fun inFlightModeNoPrinterIsFoundAndNothingOpensByItself() {
        val connected = onWifi()
        // A phone can be set up to stay on Wi-Fi in flight mode, so the Wi-Fi is switched off as well.
        shell("svc wifi disable")
        shell("cmd connectivity airplane-mode enable")
        try {
            // Until the network is really gone, Android still names printers from before.
            compose.waitUntil("The phone is offline", 30_000) { !onWifi() }
            introduction {
                val end = System.currentTimeMillis() + 14_000
                while (System.currentTimeMillis() < end) {
                    compose.waitForIdle()
                    assertFalse("A printer is found in flight mode", shown("FOUND"))
                    assertFalse("The prices open by themselves", shown("FREE TRIAL"))
                    Thread.sleep(150)
                }
                visible("NO PRINTER\nYET").assertIsDisplayed()
                visible("Search again").performScrollTo().performClick()
                visible("SEARCHING\nFOR PRINTER").assertIsDisplayed()
                visible("CONTINUE").performClick()
                visible("START 3-DAY FREE TRIAL").assertIsEnabled()
            }
        } finally {
            shell("cmd connectivity airplane-mode disable")
            if (connected) shell("svc wifi enable")
            // The other tests need the network, and Android can take minutes to look for it again by itself.
            val end = System.currentTimeMillis() + 60_000
            while (connected && !onWifi() && System.currentTimeMillis() < end) { shell("cmd wifi start-scan"); Thread.sleep(3_000) }
        }
    }

    private fun onWifi() = app.getSystemService(ConnectivityManager::class.java).run {
        activeNetwork?.let(::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /** Announces a printer on the network, as a real one does. */
    private fun withPrinter(name: String, steps: () -> Unit) {
        assertTrue("This test needs a phone with Wi-Fi", onWifi())
        val manager = app.getSystemService(NsdManager::class.java)
        val announced = CountDownLatch(1)
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = announced.countDown()
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        ServerSocket(0).use { socket ->
            manager.registerService(NsdServiceInfo().apply { serviceName = name; serviceType = "_ipp._tcp"; port = socket.localPort },
                NsdManager.PROTOCOL_DNS_SD, listener)
            try {
                assertTrue("Android announces the printer", announced.await(20, TimeUnit.SECONDS))
                steps()
            } finally { manager.unregisterService(listener) }
        }
    }

    @Test fun aPrinterOnTheNetworkIsShownWithItsOwnName() = withPrinter("Upstairs $tag") {
        introduction {
            visible("Upstairs $tag").performScrollTo().assertIsDisplayed()
            visible("PRINTER\nFOUND").assertExists()
            Thread.sleep(4_000)
            compose.waitForIdle()
            assertFalse("The prices open by themselves", shown("FREE TRIAL"))
            visible("CONTINUE").performClick()
            visible("START 3-DAY FREE TRIAL").assertIsEnabled()
        }
    }

    /** Before paying, people want to know whether their printer can be reached. */
    @Test fun thePricePageSaysWhetherThereIsAPrinter() = withPrinter("Upstairs $tag") {
        app.getSharedPreferences("access", 0).edit().remove("preview_unlocked").commit()
        app.getSharedPreferences("workspace", 0).edit().putBoolean("onboarding_finished", true).commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            visible("Check printer setup").performScrollTo().performClick()
            visible("Printer found").assertIsDisplayed()
            visible("Upstairs $tag").assertIsDisplayed()
            visible("Close").performClick()
            visible("Check printer setup").assertExists()
        }
    }

    @Test fun printersAndScannersFindsItToo() = withPrinter("Upstairs $tag") {
        home {
            onUi { model.push(Route.NetworkDevices) }
            visible("Find nearby devices").performClick()
            visible("Stop searching").assertIsDisplayed()
            visible("Upstairs $tag").assertIsDisplayed()
            visible("Stop searching").performClick()
            visible("Find nearby devices").assertIsDisplayed()
            visible("Upstairs $tag").assertIsDisplayed()
        }
    }
}
