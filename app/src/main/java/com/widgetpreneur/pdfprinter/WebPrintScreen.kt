package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

internal fun printableWebAddress(value: String): Uri? {
    val input = value.trim()
    if (input.isEmpty() || input.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri = Uri.parse(if ("://" in input) input else "https://$input")
    return uri.takeIf { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() && it.userInfo.isNullOrEmpty() }
}

class WebPrintSession(address: String = "") {
    var address by mutableStateOf(address)
    /** The page on show. Following a link changes it, and rotating the phone opens it again. */
    var page by mutableStateOf<String?>(null)
}

@Composable
fun WebPrintScreen(session: WebPrintSession, model: WorkspaceModel) {
    // Every load gets a view of its own, so that the page before it cannot report anything about it.
    var request by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<WebView?>(null) }
    val focus = LocalFocusManager.current
    val activity = LocalActivity.current

    fun load() {
        val target = printableWebAddress(session.address) ?: return
        focus.clearFocus()
        loaded = false
        failed = false
        loading = true
        session.page = target.toString()
        request++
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
        if (session.page == null) {
            Text("Open a web page to print it or save it as a PDF.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) Text("Couldn’t load this page. Check the address or connection.", color = MaterialTheme.colorScheme.error)
        if (session.page != null) key(request) {
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                request.isForMainFrame && request.url.scheme !in setOf("http", "https")

                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                if (printableWebAddress(url) != null) session.page = url
                                loading = true
                                failed = false
                                loaded = false
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                loading = false
                                loaded = !failed
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) {
                                    failed = true
                                    loading = false
                                    loaded = false
                                }
                            }
                        }
                        view = this
                        session.page?.let(::loadUrl)
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onRelease = {
                    if (view === it) view = null
                    it.stopLoading()
                    it.destroy()
                },
                update = {},
            )
        }
        PrimaryAction("Print or save as PDF", icon = Icons.Rounded.Print, enabled = loaded && activity != null) {
            val webView = view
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
