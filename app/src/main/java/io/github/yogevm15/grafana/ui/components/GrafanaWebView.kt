package io.github.yogevm15.grafana.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.yogevm15.grafana.util.UrlUtils

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GrafanaWebView(
    url: String,
    serverUrl: String,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    allowExternalNavigation: Boolean = false,
    onWebViewCreated: (WebView) -> Unit = {},
    onPageChanged: (String) -> Unit = {},
    onPageFinished: (String) -> Unit = {},
    onError: (String) -> Unit = {},
    onCanGoBackChanged: (Boolean) -> Unit = {},
) {
    val currentServerUrl by rememberUpdatedState(serverUrl)
    val currentAllowExternal by rememberUpdatedState(allowExternalNavigation)
    val currentOnPageChanged by rememberUpdatedState(onPageChanged)
    val currentOnPageFinished by rememberUpdatedState(onPageFinished)
    val currentOnError by rememberUpdatedState(onError)
    val currentOnCanGoBackChanged by rememberUpdatedState(onCanGoBackChanged)
    var progress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableIntStateOf(0) }

    val webViewHolder = remember { arrayOfNulls<WebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder[0]?.let { view ->
                view.stopLoading()
                view.destroy()
            }
            webViewHolder[0] = null
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(if (darkTheme) Color.parseColor("#111217") else Color.WHITE)
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(this, false)

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                        loadWithOverviewMode = true
                        useWideViewPort = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        cacheMode = WebSettings.LOAD_DEFAULT
                        mixedContentMode = if (serverUrl.startsWith("https://")) {
                            WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        } else {
                            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        }
                        mediaPlaybackRequiresUserGesture = true
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val target = request?.url?.toString() ?: return false
                            if (currentAllowExternal || UrlUtils.isSameOrigin(currentServerUrl, target)) {
                                return false
                            }
                            if (UrlUtils.isSafeExternalUrl(target)) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                                }
                            }
                            return true
                        }

                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            super.onPageFinished(view, finishedUrl)
                            CookieManager.getInstance().flush()
                            if (finishedUrl != null) {
                                currentOnPageChanged(finishedUrl)
                                currentOnPageFinished(finishedUrl)
                            }
                            currentOnCanGoBackChanged(view?.canGoBack() == true)
                        }

                        override fun doUpdateVisitedHistory(
                            view: WebView?,
                            visitedUrl: String?,
                            isReload: Boolean,
                        ) {
                            super.doUpdateVisitedHistory(view, visitedUrl, isReload)
                            if (visitedUrl != null) {
                                currentOnPageChanged(visitedUrl)
                            }
                            currentOnCanGoBackChanged(view?.canGoBack() == true)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            super.onReceivedError(view, request, error)
                            if (request?.isForMainFrame == true) {
                                val desc = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                    ?: "Failed to load page"
                                currentOnError(desc)
                            }
                        }
                    }

                    webViewHolder[0] = this
                    webViewRef += 1
                    tag = url
                    onWebViewCreated(this)
                    loadUrl(url)
                }
            },
            update = { view ->
                view.setBackgroundColor(if (darkTheme) Color.parseColor("#111217") else Color.WHITE)
                if (view.tag != url) {
                    view.tag = url
                    if (view.url != url && webViewRef > 0) {
                        view.loadUrl(url)
                    }
                }
            },
        )

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
            )
        }
    }
}
