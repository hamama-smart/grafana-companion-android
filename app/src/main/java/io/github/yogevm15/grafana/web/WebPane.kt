package io.github.yogevm15.grafana.web

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.util.ExternalLinks
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.ServerAddress
import io.github.yogevm15.grafana.util.withParameters
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the pages need from the app around them. */
interface WebPaneHost {
    val activity: Activity
    val downloads: Downloads

    /** Asks for files to upload. [onResult] gets null when nothing was chosen. */
    fun chooseFiles(intent: Intent, onResult: (Array<Uri>?) -> Unit)

    /** Asks Grafana whether the user is still signed in. */
    fun checkSession(onResult: (SessionCheck) -> Unit)
}

sealed interface SessionCheck {
    data object Valid : SessionCheck
    data object Ended : SessionCheck
    data class Unknown(val problem: ConnectProblem) : SessionCheck
}

/** Why a page can't be shown. */
sealed interface PageFailure {
    data class Unreachable(val problem: ConnectProblem) : PageFailure

    /** The server sent the page to another site. */
    data class LeadsElsewhere(val host: String) : PageFailure

    /** The page used up its memory or crashed, more than once in a short time. */
    data object Crashed : PageFailure

    /** Android's WebView is turned off, missing, or being updated right now. */
    data object NoWebView : PageFailure
}

/**
 * One web page of the server, with its state for the native screen around it.
 * It lives apart from the composition: the page keeps running while another
 * screen is shown, until [destroy].
 */
@Stable
class WebPane(
    private val host: WebPaneHost,
    private val urls: GrafanaUrls,
    private val kind: Kind,
    startUrl: String,
    private var dark: Boolean,
) {
    enum class Kind { PAGE, LOGIN }

    var webView by mutableStateOf<WebView?>(null)
        private set
    var url by mutableStateOf(startUrl)
        private set
    var title by mutableStateOf<String?>(null)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var failure by mutableStateOf<PageFailure?>(null)
        private set

    /** Whether something was drawn since the last full load started. */
    var hasContent by mutableStateOf(false)
        private set
    val isLoading: Boolean get() = progress < 100 && failure == null

    /** The page's address or title changed. */
    var onMoved: () -> Unit = {}

    /** Whether a dashboard that the page is about to go to is shown by the app instead. The page then stays where it was. */
    var takesOver: (url: String) -> Boolean = { false }

    /** The last one that was. Grafana may still be adding to its address. */
    private var takenDashboard: String? = null

    /**
     * Grafana, or a sign-in page in front of it, wants the user to sign in again. A page that
     * was opened to sign in somewhere else, as at `login/github`, has come back to Grafana's own form.
     */
    var onLoginRequired: () -> Unit = {}

    /** Whether Grafana's own menu is hidden. Its address doesn't always say so. */
    var isKiosk by mutableStateOf(urls.isKiosk(startUrl))
        private set

    /** Whether Grafana's own form would only repeat what the app shows itself. */
    private val skipsForm = kind == Kind.LOGIN && startUrl != urls.login

    private var requestedUrl = startUrl

    /** The page being fetched, until the first bytes of it are shown. */
    private var pendingUrl: String? = startUrl
    private var failed = false
    private var lastCrash = 0L
    private var isDestroyed = false

    /** Set while the page waits for the user to sign in again. */
    private var isSignedOut = false

    /** Changes with every load, so that a late answer about an earlier one can be told apart. */
    private var loads = 0

    init {
        webView = createWebView()?.also { it.loadUrl(startUrl) }
    }

    fun load(address: String) {
        val target = withChrome(address)
        loads++
        isSignedOut = false
        requestedUrl = target
        pendingUrl = target
        failed = false
        failure = null
        progress = 0
        hasContent = false
        val view = webView ?: createWebView()?.also { webView = it } ?: return
        view.loadUrl(target)
    }

    /** Loads the page again, or tries again after a failure. */
    fun reload() = load(if (failed || failure != null) requestedUrl else url)

    /** Loads the page that had to wait for the user to sign in again. */
    fun resumeAfterSignIn() {
        if (isSignedOut) load(pendingUrl ?: url)
    }

    private fun requireLogin() {
        isSignedOut = true
        onLoginRequired()
    }

    /** Changes the address without loading the page again, when Grafana is running in it. */
    fun moveTo(target: String) {
        val view = webView
        if (view == null || isLoading || failure != null) return load(target)
        url = target
        view.evaluateJavascript(PageScripts.moveTo(target), null)
        onMoved()
    }

    /** Shows or hides Grafana's menu and keeps the page as it is. Grafana only takes this up on a fresh load. */
    fun showMenu(isVisible: Boolean) {
        isKiosk = !isVisible
        replaceCurrent()
    }

    /** Loads the page in place of itself, so that Back doesn't return to how it was. */
    private fun replaceCurrent() {
        val target = withChrome(url)
        val view = webView
        if (view == null || !hasContent || failure != null) return load(target)
        requestedUrl = target
        pendingUrl = target
        hasContent = false
        view.evaluateJavascript(PageScripts.replacePage(target), null)
    }

    /** Runs the dashboard's queries again and keeps the page as it is. */
    fun refreshData() {
        val view = webView
        if (view == null || isLoading || failure != null) return reload()
        view.evaluateJavascript(PageScripts.REFRESH_DASHBOARD) { if (it != "true" && !isDestroyed) reload() }
    }

    /** Sets how often the dashboard reloads its data, or null for never. */
    fun setAutoRefresh(interval: String?) {
        val view = webView ?: return
        view.evaluateJavascript(PageScripts.setAutoRefresh(interval.orEmpty())) { result ->
            if (result != "true" && !isDestroyed) withParameters(url, mapOf("refresh" to interval))?.let(::load)
        }
    }

    fun goBack() {
        loads++
        failed = false
        failure = null
        webView?.goBack()
    }

    fun setDark(value: Boolean) {
        if (dark == value) return
        dark = value
        webView?.setBackgroundColor(pageColor(value))
        // Grafana reads the theme when it loads. With its menu showing, someone may
        // be editing or waiting for an answer, so that page keeps the old theme.
        if (kind == Kind.PAGE && isKiosk) replaceCurrent()
    }

    private fun withChrome(address: String) =
        if (kind == Kind.PAGE) urls.withChrome(address, dark, isKiosk) ?: address else address

    fun setTextZoom(fontScale: Float) {
        webView?.settings?.textZoom = (fontScale * 100).toInt()
    }

    fun destroy() {
        isDestroyed = true
        onMoved = {}
        takesOver = { false }
        onLoginRequired = {}
        webView?.let(::dispose)
        webView = null
    }

    private fun dispose(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView? = try {
        WebView(host.activity)
    } catch (_: RuntimeException) {
        fail(PageFailure.NoWebView, requestedUrl)
        null
    }?.apply {
        setBackgroundColor(pageColor(dark))
        CookieManager.getInstance().setAcceptCookie(true)
        // Some sign-in services check their own session in a frame.
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, kind == Kind.LOGIN)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // Links that open a new window come to onCreateWindow.
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webViewClient = PageClient()
        webChromeClient = PageChromeClient()
        setDownloadListener { target, _, disposition, type, _ -> download(target, disposition, type) }
        if (kind == Kind.PAGE) addPageScripts(this)
    }

    private fun addPageScripts(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val origin = setOf(urls.origin)
        WebViewCompat.addDocumentStartJavaScript(view, PageScripts.HIDE_TIME_CONTROLS, origin)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(view, PageScripts.DOWNLOAD_CHANNEL, origin) { _, message, _, isMainFrame, _ ->
            if (isMainFrame) message.data?.let(host.downloads::onPageMessage)
        }
        WebViewCompat.addDocumentStartJavaScript(view, PageScripts.CATCH_DOWNLOADS, origin)
    }

    private fun download(target: String, disposition: String?, type: String?) = when {
        target.startsWith("data:") -> host.downloads.fromDataUrl(target)
        urls.isSameOrigin(target) -> host.downloads.fromServer(urls.base, target, disposition, type)
        target.startsWith("http") -> ExternalLinks.open(host.activity, target)
        // blob: addresses only arrive here when the WebView is too old to catch them in the page.
        else -> host.downloads.onPageMessage("""{"op":"error","id":""}""")
    }

    private fun pageColor(dark: Boolean) = if (dark) Color.rgb(0x11, 0x12, 0x17) else Color.rgb(0xF4, 0xF5, 0xF5)

    /** [address] is what trying again loads. */
    private fun fail(what: PageFailure, address: String) {
        requestedUrl = address
        failed = true
        failure = what
        progress = 100
    }

    /** Decides where a link or redirect goes. True means that the WebView must not load it. */
    private fun intercept(target: String, isRedirect: Boolean, hasGesture: Boolean): Boolean {
        val parsed = target.toHttpUrlOrNull()
        if (parsed == null) {
            if (target.startsWith("about:") || target.startsWith("blob:")) return false
            ExternalLinks.open(host.activity, target)
            return true
        }
        val onServer = urls.pathOf(target) != null
        if (skipsForm && isForm(target)) {
            // Before the page loads: it would use up what Grafana has to say about the failed sign-in.
            onLoginRequired()
            return true
        }
        if (kind == Kind.LOGIN) {
            // Signing in may lead through other sites, but only encrypted ones.
            val plainHttp = !parsed.isHttps && !ServerAddress.isLocalHost(parsed.host)
            // Links on Grafana's own page, such as Documentation, aren't part of signing in.
            val leaving = !urls.isSameOrigin(target) && urls.isSameOrigin(url) && hasGesture && !isRedirect
            if (!plainHttp && !leaving) return false
            ExternalLinks.open(host.activity, target)
            return true
        }
        if (urls.isLoginPage(target)) {
            requireLogin()
            return true
        }
        if (isRedirect && !urls.isSameOrigin(target)) {
            redirectedAway(target)
            return true
        }
        if (onServer) return false
        ExternalLinks.open(host.activity, target)
        return true
    }

    /**
     * The server sent the page to another site. That is a sign-in page in front of
     * Grafana, or Grafana itself when its root_url isn't the address in use here:
     * short links are always answered with that one.
     */
    private fun redirectedAway(target: String) {
        val from = pendingUrl ?: url
        val load = loads
        host.checkSession { session ->
            if (isDestroyed || load != loads || from != (pendingUrl ?: url)) return@checkSession
            val here = urls.onThisServer(target)?.takeIf { urls.pathOf(from)?.startsWith("goto/") == true && !urls.isLoginPage(it) }
            when {
                session == SessionCheck.Ended -> requireLogin()
                session is SessionCheck.Unknown -> fail(PageFailure.Unreachable(session.problem), from)
                here != null -> load(here)
                // A link to another site by way of this one. The page it was on is still there.
                hasContent -> {
                    pendingUrl = null
                    ExternalLinks.open(host.activity, target)
                }
                else -> fail(PageFailure.LeadsElsewhere(target.toHttpUrlOrNull()?.host.orEmpty()), from)
            }
        }
    }

    private fun isForm(target: String) = urls.pathOf(target)?.substringBefore('?')?.substringBefore('#') == "login"

    private fun moved(view: WebView, newUrl: String) {
        if (failed || newUrl == "about:blank") return
        if (skipsForm && isForm(newUrl)) return onLoginRequired()
        if (kind == Kind.PAGE && urls.isLoginPage(newUrl)) return requireLogin()
        val dashboard = urls.dashboardUid(newUrl)?.takeIf { kind == Kind.PAGE }
        if (dashboard != null && newUrl != url) {
            if (dashboard == takenDashboard) return
            if (takesOver(newUrl)) {
                takenDashboard = dashboard
                if (view.canGoBack()) view.goBack()
                return
            }
        }
        takenDashboard = null
        url = newUrl
        canGoBack = view.canGoBack()
        onMoved()
    }

    private inner class PageClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && intercept(request.url.toString(), request.isRedirect, request.hasGesture()).also { isTaken ->
                if (!isTaken) pendingUrl = request.url.toString()
            }

        override fun onPageStarted(view: WebView, startedUrl: String, favicon: Bitmap?) {
            // Also called for the browser's own error page. Only load() and goBack() end a failure.
            if (failed) return
            // Sent to sign in: the page that was asked for is still to come.
            if (kind == Kind.LOGIN || !urls.isLoginPage(startedUrl)) {
                pendingUrl = null
                requestedUrl = startedUrl
            }
            hasContent = false
            moved(view, startedUrl)
        }

        override fun onPageCommitVisible(view: WebView, visibleUrl: String) {
            if (!failed) hasContent = true
        }

        override fun doUpdateVisitedHistory(view: WebView, visitedUrl: String, isReload: Boolean) = moved(view, visitedUrl)

        override fun onPageFinished(view: WebView, finishedUrl: String) {
            CookieManager.getInstance().flush()
            if (failed) return
            hasContent = true
            progress = 100
            moved(view, finishedUrl)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val name = request.url.host.orEmpty()
            fail(
                PageFailure.Unreachable(
                    when (error.errorCode) {
                        ERROR_HOST_LOOKUP -> ConnectProblem.HostNotFound(name)
                        ERROR_CONNECT -> ConnectProblem.Refused(name)
                        ERROR_TIMEOUT -> ConnectProblem.TimedOut(name)
                        ERROR_FAILED_SSL_HANDSHAKE -> ConnectProblem.UntrustedCertificate(name)
                        else -> ConnectProblem.Unreachable(name)
                    },
                ),
                request.url.toString(),
            )
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (!request.isForMainFrame || response.statusCode < 500) return
            fail(PageFailure.Unreachable(ConnectProblem.ServerError(request.url.host.orEmpty(), response.statusCode)), request.url.toString())
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            // Also called for parts of a page. Those just stay out.
            val name = error.url.toHttpUrlOrNull()?.host.orEmpty()
            val page = pendingUrl ?: return
            if (page.toHttpUrlOrNull()?.host != name) return
            fail(
                PageFailure.Unreachable(
                    if (error.primaryError == SslError.SSL_IDMISMATCH) ConnectProblem.WrongCertificateName(name)
                    else ConnectProblem.UntrustedCertificate(name),
                ),
                page,
            )
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            dispose(view)
            if (isDestroyed || view !== webView) return true
            webView = null
            canGoBack = false
            val now = System.currentTimeMillis()
            // A page that keeps crashing would do so forever. Leave it to the user.
            if (now - lastCrash < CRASH_WINDOW_MS) fail(PageFailure.Crashed, url) else load(url)
            lastCrash = now
            return true
        }
    }

    private inner class PageChromeClient : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (!failed) progress = newProgress
        }

        override fun onReceivedTitle(view: WebView, newTitle: String?) {
            if (failed) return
            title = newTitle
            onMoved()
        }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val intent = params.createIntent().apply {
                if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            host.chooseFiles(intent, callback::onReceiveValue)
            return true
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            // The address of a new window is only known once a WebView starts loading it.
            val catcher = WebView(view.context)
            var isCaught = false
            catcher.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    caught(request.url.toString())
                    return true
                }

                override fun onPageStarted(view: WebView, startedUrl: String, favicon: Bitmap?) {
                    if (startedUrl != "about:blank") caught(startedUrl)
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (!isCaught) catcher.destroy()
                    isCaught = true
                    return true
                }

                private fun caught(target: String) {
                    if (isCaught) return
                    isCaught = true
                    catcher.stopLoading()
                    catcher.post { catcher.destroy() }
                    if (!isDestroyed && !intercept(target, isRedirect = false, hasGesture = isUserGesture)) webView?.loadUrl(target)
                }
            }
            (result.obj as WebView.WebViewTransport).webView = catcher
            result.sendToTarget()
            return true
        }
    }

    private companion object {
        const val CRASH_WINDOW_MS = 30_000L
    }
}
