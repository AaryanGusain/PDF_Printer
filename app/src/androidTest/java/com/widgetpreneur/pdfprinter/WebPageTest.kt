package com.widgetpreneur.pdfprinter

import android.content.Intent
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Prints pages that a small server on the phone itself provides. */
@RunWith(AndroidJUnit4::class)
class WebPageTest : WorkspaceTest() {
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val address = "http://127.0.0.1:${server.localPort}"
    private val pages = HashMap<String, Pair<Long, String>>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val path = it.getInputStream().bufferedReader().readLine().split(' ')[1]
                            val (wait, body) = pages[path] ?: (0L to "")
                            Thread.sleep(wait)
                            val type = if (path.endsWith(".zip")) "application/zip" else "text/html; charset=utf-8"
                            val content = body.toByteArray()
                            it.getOutputStream().write(("HTTP/1.1 ${if (path in pages) "200 OK" else "404 Not Found"}\r\nContent-Type: $type\r\n" +
                                "Content-Length: ${content.size}\r\nConnection: close\r\n\r\n").toByteArray() + content)
                        }
                    }
                }
            }
        }
    }

    @After fun stop() { server.close() }

    private fun load(path: String) {
        onUi { model.push(Route.WebPrint()) }
        loadNext(address + path)
    }

    /** Types an address where another one may already stand. */
    private fun loadNext(address: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(address)
        visible("Load").performClick()
    }

    private val printable = hasText("Print or save as PDF") and isEnabled()

    private fun waitUntilPrintable(words: String, limit: Long = 20_000) {
        compose.waitUntil("\"$words\" can be printed", limit) { compose.onAllNodes(printable).fetchSemanticsNodes().isNotEmpty() }
        val text = pageText()
        assertTrue(text, words in text)
    }

    private fun pageText(): String {
        var text = ""
        val done = CountDownLatch(1)
        onUi {
            val page = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstNotNullOfOrNull { webView(it.window.decorView) }
            checkNotNull(page) { "No web page on the screen" }.evaluateJavascript("document.body.innerText") { text = it; done.countDown() }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return text
    }

    private fun runOnPage(script: String) = onUi {
        androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstNotNullOf { webView(it.window.decorView) }.evaluateJavascript(script, null)
    }

    private fun webView(view: View): WebView? = view as? WebView
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { webView(group.getChildAt(it)) } }

    @Test fun wordsAPageWritesByItselfAreThereBeforeItCanBePrinted() {
        pages["/"] = 0L to """<html><body><h1>Boarding pass</h1><div id="seat"></div><script>
            setTimeout(function() { fetch('/seat').then(function(answer) { return answer.text(); })
                .then(function(seat) { document.getElementById('seat').innerText = seat; }); }, 300);
        </script></body></html>"""
        pages["/seat"] = 300L to "Seat 14C"
        home {
            load("/")
            compose.waitUntil(20_000) { compose.onAllNodes(hasText("Print or save as PDF") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(pageText(), "Boarding pass" in pageText() && "Seat 14C" in pageText())
        }
    }

    @Test fun theAddressAndTheProgressStayVisibleWhileAPageLoads() {
        pages["/slow"] = 5_000L to "<html><body><h1>At last</h1></body></html>"
        home {
            load("/slow")
            visible("Loading 127.0.0.1…").assertIsDisplayed()
            repeat(6) {
                Thread.sleep(300)
                val field = compose.onNode(hasSetTextAction()).captureToImage().asAndroidBitmap()
                assertTrue("The address box is painted over", field.words() > .005f)
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Loading 127.0.0.1…").fetchSemanticsNodes().isEmpty() }
            compose.waitUntil(20_000) { compose.onAllNodes(hasText("Print or save as PDF") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            assertTrue("At last" in pageText())
        }
    }

    @Test fun everyAddressLoadedOnTheSameScreenCanBePrinted() {
        pages["/first"] = 0L to "<html><body><h1>First page</h1></body></html>"
        pages["/second"] = 0L to "<html><body><h1>Second page</h1></body></html>"
        home {
            load("/first")
            waitUntilPrintable("First page")
            loadNext("$address/second")
            waitUntilPrintable("Second page")
            loadNext("$address/first")
            waitUntilPrintable("First page")
        }
    }

    @Test fun aGoodAddressAfterAMistypedOneCanBePrinted() {
        pages["/"] = 0L to "<html><body><h1>The right page</h1></body></html>"
        home {
            onUi { model.push(Route.WebPrint()) }
            loadNext("http://127.0.0.1:1/")
            visible("Couldn’t load this page.", substring = true).assertIsDisplayed()
            compose.onAllNodes(printable).assertCountEquals(0)
            loadNext("$address/")
            waitUntilPrintable("The right page")
        }
    }

    @Test fun aLinkOnThePageCanBeFollowedAndPrinted() {
        pages["/"] = 0L to "<html><body><h1>Contents</h1><a href='/chapter'>Chapter</a></body></html>"
        pages["/chapter"] = 0L to "<html><body><h1>Chapter one</h1></body></html>"
        home {
            load("/")
            waitUntilPrintable("Contents")
            repeat(3) {
                runOnPage("document.querySelector('a').click()")
                compose.waitUntil(20_000) { "Chapter one" in pageText() }
                waitUntilPrintable("Chapter one")
                runOnPage("history.back()")
                compose.waitUntil(20_000) { "Contents" in pageText() }
                waitUntilPrintable("Contents")
            }
        }
    }

    @Test fun thePageCanStillBePrintedAfterTurningThePhone() {
        pages["/first"] = 0L to "<html><body><h1>First page</h1></body></html>"
        pages["/second"] = 0L to "<html><body><h1>Second page</h1></body></html>"
        home {
            load("/first")
            waitUntilPrintable("First page")
            turned {
                waitUntilPrintable("First page")
                loadNext("$address/second")
                waitUntilPrintable("Second page")
            }
            waitUntilPrintable("Second page")
        }
    }

    @Test fun aPictureThatNeverArrivesDoesNotKeepThePageFromBeingPrinted() {
        pages["/"] = 0L to "<html><body><h1>Opening hours</h1><img src='/never.png'></body></html>"
        pages["/never.png"] = 90_000L to ""
        home {
            load("/")
            waitUntilPrintable("Opening hours", 25_000)
        }
    }

    @Test fun aPageThatDoesNotAnswerCanBePrintedAfterTenSeconds() {
        // Keeps the page busy, so that it answers no question of the app in this time.
        pages["/"] = 0L to """<html><body><h1>Busy page</h1><script>
            setTimeout(function() { var end = Date.now() + 40000; while (Date.now() < end) {} }, 500);
        </script></body></html>"""
        home {
            load("/")
            compose.waitUntil("The button is active", 25_000) { compose.onAllNodes(printable).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    /** What a browser sends when a page is shared. */
    private fun share(text: String) = onActivity {
        it.startActivity(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, "Ferry times"))
    }

    @Test fun aSharedAddressOpensThePageItself() {
        pages["/ferry"] = 0L to "<html><body><h1>The ferry leaves at 7:40</h1></body></html>"
        home {
            share("$address/ferry\n")
            waitUntilPrintable("The ferry leaves at 7:40")
            visible("$address/ferry").assertIsDisplayed()
        }
    }

    /** The address box showed the new page while the old one stayed below it, ready to be printed by mistake. */
    @Test fun anAddressSharedWhileAnotherPageIsOpenReplacesIt() {
        pages["/ferry"] = 0L to "<html><body><h1>The ferry leaves at 7:40</h1></body></html>"
        pages["/train"] = 0L to "<html><body><h1>The train leaves at 9:15</h1></body></html>"
        home {
            share("$address/ferry")
            waitUntilPrintable("The ferry leaves at 7:40")
            share("$address/train")
            visible("$address/train").assertIsDisplayed()
            compose.waitUntil("The shared page is on show", 20_000) { "The train leaves at 9:15" in pageText() }
            waitUntilPrintable("The train leaves at 9:15")
            described("Back").performClick()
            visible("$address/ferry").assertIsDisplayed()
            compose.waitUntil("The first page is back", 20_000) { "The ferry leaves at 7:40" in pageText() }
        }
    }

    @Test fun aSharedTextWithAnAddressInItStaysAText() = home {
        for (text in listOf("Ferry times: $address/ferry", "Meet at 7.40", "ferry.times")) {
            share(text)
            assertEquals(text, arrived<Route.CreateTextPdf>().draft.text)
            described("Back").performClick()
            visible("Scan document")
        }
    }

    @Test fun aFileInsteadOfAPageIsExplained() {
        pages["/tickets.zip"] = 0L to "not a page"
        home {
            load("/tickets.zip")
            visible("This address is a file, not a web page.", substring = true).assertIsDisplayed()
            visible("Print or save as PDF").assertIsNotEnabled()
        }
    }

    /** Dark text on a light screen or light text on a dark one. */
    private fun android.graphics.Bitmap.words(): Float {
        val light = (0 until width).flatMap { x -> (0 until height).map { y -> Color.luminance(getPixel(x, y)) } }
        val background = light.sorted()[light.size / 2]
        return light.count { kotlin.math.abs(it - background) > .4f } / light.size.toFloat()
    }
}
