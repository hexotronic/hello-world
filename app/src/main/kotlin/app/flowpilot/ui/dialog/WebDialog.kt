package app.flowpilot.ui.dialog

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.WebAllow
import app.flowpilot.blocks.WebPages
import java.io.ByteArrayInputStream

/**
 * Dialog web?: a WebView with OK/Cancel (RESEARCH §34). The HTML page is served at
 * http://localhost; loading http://localhost/ok or /cancel closes the dialog.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebDialog(request: DialogRequest.Web, onAnswer: (DialogResult) -> Unit) {
    var okEnabled by remember { mutableStateOf(false) }
    var scriptOk by remember { mutableStateOf(false) }
    var answered by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val pattern = remember(request.okPattern) { request.okPattern?.let(::Regex) }
    val height = (LocalConfiguration.current.screenHeightDp * 0.6f).dp

    fun answer(result: DialogResult) {
        if (answered) return
        answered = true
        onAnswer(result)
    }

    fun exit(url: String, title: String?): Boolean {
        val kind = WebPages.exit(url) ?: return false
        answer(DialogResult.Web(kind == "ok", url, title))
        return true
    }

    Column {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(height),
            factory = { context ->
                WebView(context).apply {
                    val allowed = request.allowed
                    settings.javaScriptEnabled = WebAllow.JAVASCRIPT.id in allowed
                    settings.domStorageEnabled = WebAllow.DOM_STORAGE.id in allowed
                    settings.allowFileAccess = WebAllow.FILE.id in allowed
                    settings.allowContentAccess = WebAllow.CONTENT.id in allowed
                    settings.mixedContentMode = if (WebAllow.MIXED_CONTENT.id in allowed) {
                        WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    } else {
                        WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    val zoom = WebAllow.ZOOM.id in allowed
                    settings.setSupportZoom(zoom)
                    settings.builtInZoomControls = zoom
                    settings.displayZoomControls = false
                    settings.useWideViewPort = !request.confineViewport
                    settings.loadWithOverviewMode = !request.confineViewport
                    request.userAgent?.let { settings.userAgentString = it }
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun setOkButtonEnabled(enabled: Boolean) {
                            post { scriptOk = enabled }
                        }
                    }, "flowpilot")
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean =
                            exit(req.url.toString(), view.title)

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            if (exit(url, view.title)) view.stopLoading()
                        }

                        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                            okEnabled = pattern?.matches(url) == true
                        }

                        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                            val url = req.url.toString().trimEnd('/')
                            val html = request.html
                            return if (url == WebPages.HOME && html != null) {
                                WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                            } else {
                                null
                            }
                        }
                    }
                    loadUrl(request.url)
                    webView = this
                }
            },
        )
        Buttons(
            onCancel = { answer(DialogResult.Cancelled) },
            ok = {
                val view = webView
                val url = view?.url
                if (view == null || !view.settings.javaScriptEnabled) {
                    answer(DialogResult.Web(true, url, view?.title))
                } else {
                    // A page can keep the dialog open by cancelling the "flowpilot.ok" event.
                    view.evaluateJavascript(
                        "(function(){return window.dispatchEvent(new Event('flowpilot.ok',{cancelable:true}));})()",
                    ) { result -> if (result != "false") answer(DialogResult.Web(true, url, view.title)) }
                }
            },
            okEnabled = okEnabled || scriptOk,
        )
    }
    DisposableEffect(Unit) {
        onDispose { webView?.destroy() }
    }
}
