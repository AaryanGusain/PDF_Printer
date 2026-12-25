package com.widgetpreneur.pdfprinter

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal fun printableWebAddress(value: String): Uri? {
    val input = value.trim()
    if (input.isEmpty() || input.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri = Uri.parse(if ("://" in input) input else "https://$input")
    return uri.takeIf { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() && it.userInfo.isNullOrEmpty() }
}

/** Browsers share a page as a text that is nothing but its address. */
internal fun sharedWebAddress(text: String): String? =
    text.trim().takeIf { "://" in it || it.startsWith("www.", ignoreCase = true) }?.let(::printableWebAddress)?.toString()

/** With an address in [page] the page opens at once. Otherwise people type one first. */
class WebPrintSession(address: String = "", page: String? = null) {
    var address by mutableStateOf(address)
    /** The page on show. Following a link changes it, and rotating the phone opens it again. */
    var page by mutableStateOf(page)
}

/**
 * One address that is being loaded, with the view that shows it. The next address gets an object of its own, so a view
 * that is on its way out can only report to its own, which nobody looks at any more.
 */
private class PageLoad {
    var view by mutableStateOf<WebView?>(null)
    var visible by mutableStateOf(false)
    var failure by mutableStateOf<String?>(null)
    /** Pages opened in this view so far: the address itself and every link that was followed. */
    var opened by mutableIntStateOf(0)
    /** Which of them has stopped changing, so that it can be printed. */
    var quiet by mutableIntStateOf(0)
    val ready get() = opened > 0 && quiet == opened && failure == null

    fun start() { opened++; visible = false; failure = null }
    fun show() { if (failure == null) visible = true }
}

private const val NO_CONNECTION = "Couldn’t load this page. Check the address or connection."

/** Many pages write their text and pictures after they have loaded. This tells how far one is, and asks for the pictures it saves for scrolling. */
private const val PAGE_STATE = """(function() {
    document.querySelectorAll('img[loading=lazy], iframe[loading=lazy]').forEach(function(late) { late.loading = 'eager'; });
    var waiting = Array.prototype.filter.call(document.images, function(image) { return !image.complete; }).length;
    var text = document.body ? document.body.innerText.length : 0;
    return document.readyState + ' ' + waiting + ' ' + document.getElementsByTagName('*').length + ' ' + text;
})()"""

private suspend fun WebView.pageState(): String = suspendCancellableCoroutine { waiting ->
    evaluateJavascript(PAGE_STATE) { if (waiting.isActive) waiting.resume(it.orEmpty().trim('"')) }
}

/**
 * Waits until the page has loaded and nothing has changed on it for a while. Some pages never stop, never get their last
 * picture or never answer, and those are taken as they are after ten seconds.
 */
private suspend fun WebView.waitUntilQuiet() {
    withTimeoutOrNull(10_000) {
        var last = ""
        var same = 0
        while (same < 3) {
            delay(400)
            val now = pageState()
            same = if (now == last && now.startsWith("complete 0 ")) same + 1 else 0
            last = now
        }
    }
}

@Composable
fun WebPrintScreen(session: WebPrintSession, model: WorkspaceModel) {
    var current by remember { mutableStateOf(PageLoad()) }
    val focus = LocalFocusManager.current
    val activity = LocalActivity.current

    fun load() {
        val target = printableWebAddress(session.address) ?: return
        focus.clearFocus()
        session.page = target.toString()
        current = PageLoad()
    }

    val shown = current
    LaunchedEffect(shown, shown.opened, shown.visible) {
        val number = shown.opened
        if (shown.visible) {
            shown.view?.waitUntilQuiet()
            shown.quiet = number
        }
    }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            OutlinedTextField(session.address, { session.address = it.take(1500) }, Modifier.weight(1f),
                label = { Text("Web address") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { load() }))
            TextButton(onClick = { load() }, enabled = printableWebAddress(session.address) != null,
                modifier = Modifier.padding(start = 6.dp, top = 5.dp)) { Text("Load") }
        }
        val page = session.page
        if (page == null) {
            Text("Open a web page to print it or save it as a PDF.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            // Kept in place when it is done, so that the page doesn’t jump.
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (!shown.ready && shown.failure == null) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            // A web view paints outside its own area unless it is held to it.
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                val failure = shown.failure
                if (failure != PAGE_CRASHED) key(shown) { WebPage(page, shown) { if (current === shown) session.page = it } }
                if (!shown.visible || failure != null) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp)
                    .verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                    Text(failure ?: "Loading ${Uri.parse(page).host}…", textAlign = TextAlign.Center,
                        color = if (failure == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                }
            }
        }
        PrimaryAction("Print or save as PDF", icon = Icons.Rounded.Print, enabled = shown.ready && activity != null) {
            val webView = shown.view
            val manager = activity?.getSystemService(PrintManager::class.java)
            if (webView == null || manager == null) {
                model.error = "Couldn’t open Android’s print sheet."
            } else try {
                val title = cleanName(webView.title.orEmpty(), 120).ifEmpty { "Web page" }
                val job = manager.print(title, webView.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
                model.trackWebPrint(title, job, webView.url?.let(::printableWebAddress)?.toString() ?: session.page)
            } catch (_: RuntimeException) {
                model.error = "Couldn’t open Android’s print sheet."
            }
        }
    }
}

private const val PAGE_CRASHED = "This page needs more memory than your phone can spare. Try a simpler page."

// Pages come from the address the user typed. They run without access to files or to anything else in the app.
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPage(address: String, load: PageLoad, onAddress: (String) -> Unit) {
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                setDownloadListener { _, _, _, _, _ ->
                    load.failure = "This address is a file, not a web page. Download it in your browser, then open it here."
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame && request.url.scheme !in setOf("http", "https")

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        if (printableWebAddress(url) != null) onAddress(url)
                        load.start()
                    }

                    override fun onPageCommitVisible(view: WebView, url: String) = load.show()
                    override fun onPageFinished(view: WebView, url: String) = load.show()

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) load.failure = NO_CONNECTION
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        load.failure = PAGE_CRASHED
                        return true
                    }
                }
                load.view = this
                loadUrl(address)
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = {
            load.view = null
            it.stopLoading()
            it.destroy()
        },
        update = {},
    )
}
