package ai.arena.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import java.io.File

/**
 * The entire UI is https://arena.ai/ rendered edge to edge.
 *
 * - Status bar and navigation bar are transparent; the page colour is painted behind them.
 * - The WebView lives inside a container that is padded by the system bar / cutout /
 *   keyboard insets, so web content never slides under the bars (no "safe area" overflow).
 * - Cookies, localStorage, IndexedDB, service workers and the HTTP cache stay in the app's
 *   private WebView profile, so the session survives restarts.
 * - The last URL and the scroll position (including inner scroll containers) are restored.
 */
class MainActivity : ComponentActivity(), BridgeHost {

    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var webView: WebView
    private lateinit var store: SessionStore
    private lateinit var bridge: Bridge

    private var documentScript: ScriptHandler? = null
    private var docScriptSupported = false
    private var fallbackInjected = false
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermissionRequest: PermissionRequest? = null

    private var barColor: Int = 0
    private var restoredUrl: String? = null
    private var mainFrameRetries = 0
    private var offlineShown = false

    // Back behaves like a browser: walk the real history, then land on the arena.ai homepage
    // (as the root, so nothing sits behind it), and only then exit the app.
    private var atHomeBottom = false

    // Long-press the Back button reloads the current page (a manual escape hatch for when the
    // page is stuck / the site did not reconnect on its own).
    private val backKeyHandler = Handler(Looper.getMainLooper())
    private var backLongPressHandled = false
    private val backLongPressRunnable = Runnable {
        backLongPressHandled = true
        runCatching { webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        reloadCurrentPage()
    }

    /** True when the last main-frame load failed (network error), until a page loads again. */
    private var lastMainFrameError = false

    /** True while the built-in offline page is on screen (survives that page's own reload). */
    private var offlineActive = false

    // Connectivity monitoring so the app reconnects on its own, the way Chrome does, instead of
    // leaving a dead page (or the site's own error screen) after a brief network drop / handover.
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isPaused = false

    // Set only by a genuine onLost while backgrounded — i.e. connectivity actually dropped, which
    // can kill the site's live connection. Merely backgrounding the app can also make Android fire
    // onLost/onAvailable on the *per-app* default-network callback (background data / Doze network
    // restrictions), with no real outage; that used to be treated the same as a real drop and caused
    // a soft reload on every switch to the background. Only a real loss should trigger the recovery
    // reload, and only via the callback registered below that reflects actual device connectivity.
    private var networkLostWhileAway = false

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileCallback
            pendingFileCallback = null
            if (callback == null) return@registerForActivityResult
            val uris = try {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            } catch (_: Throwable) {
                null
            }
            callback.onReceiveValue(uris)
        }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val request = pendingPermissionRequest
            pendingPermissionRequest = null
            if (request == null) return@registerForActivityResult

            val granted = mutableListOf<String>()
            if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                isGranted(Manifest.permission.RECORD_AUDIO)
            ) {
                granted += PermissionRequest.RESOURCE_AUDIO_CAPTURE
            }
            if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                isGranted(Manifest.permission.CAMERA)
            ) {
                granted += PermissionRequest.RESOURCE_VIDEO_CAPTURE
            }
            try {
                if (granted.isEmpty()) request.deny() else request.grant(granted.toTypedArray())
            } catch (t: Throwable) {
                Log.w(TAG, "Cannot answer permission request", t)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = SessionStore(this)
        bridge = Bridge(this)

        root = FrameLayout(this)
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        configureWindow()
        applyBarsColor(ContextCompat.getColor(this, R.color.window_bg))
        installInsetsHandling()

        webView = createWebView()
        content.addView(webView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        installNetworkMonitoring()

        // Restore the full back/forward history (not just the last URL) so the system back
        // button keeps walking the site's real pages across app restarts instead of stopping
        // at a single frozen page from the previous session. Always read from the private file
        // (see onSaveInstanceState for why the history never travels through savedInstanceState).
        val savedWebState = restoreNavigationState()
        val restoredState = savedWebState?.let { runCatching { webView.restoreState(it) }.getOrNull() }
        if (restoredState == null) {
            webView.loadUrl(initialUrl())
        } else {
            webView.url?.let(::onVisitedUrl)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    atHomeBottom = false
                    webView.goBack()
                } else if (isAtHome()) {
                    // Already on the homepage with nothing behind it: quit.
                    persistSession()
                    finish()
                } else if (!atHomeBottom) {
                    // Out of history on some intermediate page: go to the arena.ai homepage as the
                    // root. location.replace() rewrites the current entry instead of pushing a new
                    // one, so the homepage becomes a dead end and the next Back exits.
                    atHomeBottom = true
                    goHomeAsRoot()
                } else {
                    // We already tried to reach the homepage; never loop — just exit.
                    persistSession()
                    finish()
                }
            }
        })
    }

    // ---------------------------------------------------------------- window chrome

    @Suppress("DEPRECATION")
    private fun configureWindow() {
        // Modern devices: draw edge to edge and inset the web content ourselves so the
        // page background paints behind the transparent system bars.
        // Older devices (API 24-29) cannot report keyboard insets while edge to edge, so
        // they keep the classic fit-system-windows layout, which also gives the safe area.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
        }

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.navigationBarDividerColor = Color.TRANSPARENT
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // No grey scrim behind transparent bars (Android 10+ "contrast enforcement").
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun installInsetsHandling() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = maxOf(bars.bottom, ime.bottom)
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun applyBarsColor(color: Int) {
        if (color == barColor) return
        barColor = color
        root.setBackgroundColor(color)
        window.setBackgroundDrawable(ColorDrawable(color))
        applyIconAppearance(darkPage = ColorUtils.calculateLuminance(color) < 0.45)
    }

    private fun applyIconAppearance(darkPage: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !darkPage
        controller.isAppearanceLightNavigationBars = !darkPage
    }

    // ---------------------------------------------------------------- web view

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = WebView(this)
        view.setBackgroundColor(Color.TRANSPARENT)
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.overScrollMode = View.OVER_SCROLL_NEVER

        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            blockNetworkImage = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            mediaPlaybackRequiresUserGesture = true
            javaScriptCanOpenWindowsAutomatically = true
            // Everything must stay inside this one WebView: no popup windows.
            setSupportMultipleWindows(false)
            allowContentAccess = true
            allowFileAccess = true
            setGeolocationEnabled(false)
            userAgentString = chromeLikeUserAgent(userAgentString)
        }

        // Keep the login alive: accept first- and third-party cookies (Google/SSO flows and
        // cross-subdomain auth rely on them) so the session is not dropped after a while.
        runCatching {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(view, true)
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            // The site ships its own light/dark theme; never let WebView invert it.
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, false)
        }

        view.webViewClient = SiteClient()
        view.webChromeClient = SiteChromeClient()
        view.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueDownload(url, userAgent, contentDisposition, mimeType)
        }

        installBridge(view)
        installDocumentScript(view)

        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        return view
    }

    /**
     * WebView identifies itself with "; wv" and "Version/4.0", which many sites treat as an
     * embedded browser (and refuse logins). Reporting the plain Chrome UA avoids that.
     * Set [NORMALIZE_USER_AGENT] to false to send the untouched WebView UA.
     */
    private fun chromeLikeUserAgent(defaultUserAgent: String): String {
        if (!NORMALIZE_USER_AGENT) return defaultUserAgent
        return defaultUserAgent
            .replace("; wv", "")
            .replace(" Version/4.0", "")
    }

    private fun installBridge(view: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                view,
                BRIDGE_NAME,
                SITE_ORIGINS,
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        webView: WebView,
                        message: WebMessageCompat,
                        sourceOrigin: Uri,
                        isMainFrame: Boolean,
                        replyProxy: JavaScriptReplyProxy
                    ) {
                        if (!isMainFrame) return
                        val data = message.data ?: return
                        bridge.handle(data, sourceOrigin)
                    }
                }
            )
        } else {
            view.addJavascriptInterface(LegacyBridge(), LEGACY_BRIDGE_NAME)
        }
    }

    private fun installDocumentScript(view: WebView) {
        docScriptSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        documentScript = if (docScriptSupported) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(view, InjectedScripts.DOCUMENT_START, SITE_ORIGINS)
            }.getOrNull()
        } else {
            null
        }
    }

    private inner class LegacyBridge {
        @JavascriptInterface
        fun postMessage(json: String) {
            // JavascriptInterface calls arrive on a background thread.
            runOnUiThread { bridge.handle(json, null) }
        }
    }

    // ---------------------------------------------------------------- session

    private fun initialUrl(): String {
        intent?.data?.let { uri ->
            if (uri.scheme == "http" || uri.scheme == "https") return uri.toString()
        }
        return store.lastUrl() ?: BASE_URL
    }

    private fun onVisitedUrl(url: String) {
        if (!url.startsWith("http")) return
        store.saveLastUrl(url)
        maybeRestorePosition(url)
    }

    private fun maybeRestorePosition(url: String) {
        // Guard: don't try to restore before the page actually has the injected script. On modern
        // WebViews it runs at document start; on the fallback path it is injected in onPageFinished,
        // which is also when we get a chance to run the restore.
        if (!docScriptSupported && !fallbackInjected) return

        val key = url.substringBefore('#')
        if (restoredUrl == key) return
        val saved = store.scrollFor(url) ?: store.scrollFor(key) ?: return
        restoredUrl = key
        val script = "(function(){try{window.__arena&&window.__arena.restore&&window.__arena.restore(" +
            saved.toString() +
            ");}catch(e){}})();"
        runCatching { webView.evaluateJavascript(script, null) }
    }

    private fun persistSession() {
        runCatching { webView.evaluateJavascript(InjectedScripts.REPORT_NOW, null) }
        runCatching { CookieManager.getInstance().flush() }
    }

    /** The WebView keeps cookies/HTML cache on disk; flush() guarantees cookies hit the disk. */
    private fun persistCookies() {
        runCatching { CookieManager.getInstance().flush() }
    }

    // ---------------------------------------------------------------- connectivity

    /**
     * Watches the system connectivity. After a genuine drop (or a Wi-Fi/data handover) the
     * WebView's sockets and the site's live connection can die silently, leaving the page stuck
     * with its own error screen. Chrome recovers because the user hits reload; here we retry for
     * them: when the network comes back after a real loss, we reload the current page so the site
     * reconnects on its own.
     *
     * Registered as a plain capability request (device-wide), not registerDefaultNetworkCallback:
     * the default-network callback is scoped to this app's uid and also reacts to background data
     * / Doze restrictions, so it can report onLost/onAvailable purely from backgrounding the app
     * with no real outage — which used to cause a soft reload on every switch to the background.
     */
    private fun installNetworkMonitoring() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    if (!isPaused && (offlineActive || lastMainFrameError) && isNetworkAvailable()) {
                        reloadCurrentPage()
                    }
                }
            }

            override fun onLost(network: Network) {
                runOnUiThread {
                    if (isPaused) networkLostWhileAway = true
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching { cm.registerNetworkCallback(request, callback) }.isSuccess ||
            runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        if (registered) networkCallback = callback
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Reloads the current page from the network so the site re-establishes its connection. */
    private fun reloadCurrentPage() {
        if (!::webView.isInitialized) return
        val target = when {
            offlineActive -> store.lastUrl() ?: BASE_URL
            else -> webView.url?.takeIf { it.startsWith("http") } ?: (store.lastUrl() ?: BASE_URL)
        }
        offlineActive = false
        lastMainFrameError = false
        restoredUrl = null
        runCatching { webView.loadUrl(target) }
    }

    override fun onPause() {
        isPaused = true
        persistSession()
        saveNavigationState()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        isPaused = false
        val lostWhileAway = networkLostWhileAway
        networkLostWhileAway = false
        if ((offlineActive || lastMainFrameError) && isNetworkAvailable()) {
            // The page is known to be broken and the network is back: retry immediately.
            reloadCurrentPage()
        } else if (lostWhileAway && isNetworkAvailable()) {
            // Connectivity genuinely dropped and came back while we were backgrounded, which can
            // have killed the site's live connection; reload so it reconnects, the way Chrome
            // would. Simply having been in the background is not reason enough on its own.
            reloadCurrentPage()
        }
    }

    // ---------------------------------------------------------------- back button

    /**
     * Back is handled here at the key level so a short press walks the history (via the
     * OnBackPressedCallback) while a long press reloads the current page. This only fires for the
     * hardware / 3-button Back key; gesture navigation has no "hold" and is handled by the callback.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.repeatCount == 0) {
                backLongPressHandled = false
                backKeyHandler.postDelayed(backLongPressRunnable, BACK_LONG_PRESS_MS)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            backKeyHandler.removeCallbacks(backLongPressRunnable)
            if (backLongPressHandled) {
                backLongPressHandled = false
                return true // long press already reloaded; swallow the release
            }
            onBackPressedDispatcher.onBackPressed() // short press → normal back
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** Navigates to the arena.ai homepage without adding a history entry (becomes the root). */
    private fun goHomeAsRoot() {
        val before = webView.url
        val js = "try{location.replace('$BASE_URL');}catch(e){}"
        runCatching { webView.evaluateJavascript(js, null) }
        // The site is a single-page app: location.replace() rewrites the current entry, so the
        // homepage ends up with nothing behind it. If JS cannot run at all (error page, dead
        // renderer) the URL never changes — detect that and fall back to a plain load.
        root.postDelayed({
            if (!isAtHome() && webView.url == before) {
                runCatching { webView.loadUrl(BASE_URL) }
                root.postDelayed({ runCatching { webView.clearHistory() } }, 1500L)
            }
        }, 1500L)
    }

    /** Persists the WebView back/forward history so it survives a process restart. */
    private fun saveNavigationState() {
        if (!::webView.isInitialized) return
        runCatching {
            val bundle = Bundle()
            if (webView.saveState(bundle) == null) return
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(bundle)
                val bytes = parcel.marshall()
                val tmp = File(filesDir, "$HISTORY_FILE.tmp")
                tmp.writeBytes(bytes)
                val dst = File(filesDir, HISTORY_FILE)
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) tmp.copyTo(dst, overwrite = true)
            } finally {
                parcel.recycle()
            }
        }.onFailure { Log.w(TAG, "saveNavigationState failed", it) }
    }

    /** Reads the persisted back/forward history, if any (returns null when absent/corrupt). */
    private fun restoreNavigationState(): Bundle? = runCatching {
        val file = File(filesDir, HISTORY_FILE)
        if (!file.exists()) return@runCatching null
        val bytes = file.readBytes()
        if (bytes.isEmpty()) return@runCatching null
        val parcel = Parcel.obtain()
        try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            parcel.readBundle(MainActivity::class.java.classLoader)
        } finally {
            parcel.recycle()
        }
    }.onFailure { Log.w(TAG, "restoreNavigationState failed", it) }.getOrNull()

    override fun onStop() {
        super.onStop()
        persistCookies()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The OS may reclaim the WebView's renderer while we sit in the background; flush
        // cookies whenever the UI is hidden so the session is on disk before that happens.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            persistCookies()
        }
    }

    /**
     * Intentionally does NOT put the WebView's navigation state into [outState]: the system
     * delivers that Bundle to the OS process over Binder (notably right when the Overview /
     * recent-apps screen is opened), and WebView's saveState() can easily hold enough page data
     * to exceed the ~1MB Binder transaction limit, crashing the app with
     * TransactionTooLargeException the moment multitasking is opened. The history is already
     * persisted to a private file in [saveNavigationState] (called from onPause, which always
     * runs before this), and restored from there in onCreate — so nothing is lost by leaving
     * outState alone here.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        persistSession()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { uri ->
            val scheme = uri.scheme
            if (scheme == "http" || scheme == "https") webView.loadUrl(uri.toString())
        }
    }

    override fun onDestroy() {
        networkCallback?.let { cb -> connectivityManager?.let { runCatching { it.unregisterNetworkCallback(cb) } } }
        networkCallback = null
        runCatching { documentScript?.remove() }
        documentScript = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        runCatching { webView.destroy() }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- bridge host

    override fun currentPageUrl(): String? = webView.url

    override fun onBridgeUrl(url: String) {
        store.saveLastUrl(url)
    }

    override fun onBridgeScroll(url: String, y: Float, x: Float, scrollers: JSONArray) {
        store.saveScroll(url, y, x, scrollers)
    }

    override fun onBridgeTheme(scheme: String, background: String, themeColor: String) {
        val color = CssColor.parse(background) ?: CssColor.parse(themeColor)
        if (color != null) {
            applyBarsColor(color)
        } else {
            applyIconAppearance(darkPage = scheme.equals("dark", ignoreCase = true))
        }
    }

    override fun onBridgeReload() {
        if (!offlineShown) webView.reload()
    }

    // ---------------------------------------------------------------- navigation

    private inner class SiteClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Only main-frame navigations are routed. Sub-resources and embedded iframes
            // (e.g. the OAuth account chooser) keep loading inside the WebView untouched.
            if (!request.isForMainFrame) return false
            return handleNavigation(request.url)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            handleNavigation(Uri.parse(url))

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            restoredUrl = null
            mainFrameRetries = 0
            offlineShown = false
            fallbackInjected = false
            if (!docScriptSupported) {
                // Fallback for WebViews without DOCUMENT_START_SCRIPT support.
                runCatching { view.evaluateJavascript(InjectedScripts.DOCUMENT_START, null) }
            }
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            onVisitedUrl(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            mainFrameRetries = 0
            offlineShown = false
            // A real page finished loading: clear the "broken" flag. The built-in offline page
            // also fires this, so guard on offlineActive to keep the error state for recovery.
            if (!offlineActive) lastMainFrameError = false
            if (!docScriptSupported) {
                // Re-inject for WebViews without DOCUMENT_START_SCRIPT support; now the script is
                // guaranteed to exist, so the restore that follows can run.
                runCatching { view.evaluateJavascript(InjectedScripts.DOCUMENT_START, null) }
                fallbackInjected = true
            }
            onVisitedUrl(url)
            runCatching {
                view.evaluateJavascript(
                    "(function(){try{window.__arena&&window.__arena.reportAll&&window.__arena.reportAll();}catch(e){}})();",
                    null
                )
            }
            persistCookies()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            onVisitedUrl(url)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            val failedUrl = request.url.toString()
            if (!failedUrl.startsWith("http")) return
            val code = error.errorCode
            if (code == WebViewClient.ERROR_UNSUPPORTED_SCHEME || code == WebViewClient.ERROR_UNKNOWN) return

            Log.w(TAG, "Main frame failed ($code) for $failedUrl")
            lastMainFrameError = true
            if (mainFrameRetries < MAX_MAIN_FRAME_RETRIES) {
                mainFrameRetries++
                root.postDelayed({
                    if (!isFinishing && !isDestroyed) webView.loadUrl(failedUrl)
                }, 700L * mainFrameRetries)
                return
            }
            showOfflinePage()
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
            Log.e(TAG, "SSL error ${error.primaryError} for ${error.url}")
            handler.cancel()
            if (!error.url.isNullOrEmpty() && isSiteHost(Uri.parse(error.url).host)) {
                showOfflinePage()
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            val target = view.url ?: store.lastUrl() ?: BASE_URL
            val crashed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || detail.didCrash()
            Log.e(TAG, "WebView renderer gone (crashed=$crashed); rebuilding for $target")
            rebuildWebView(target)
            return true
        }
    }

    private inner class SiteChromeClient : WebChromeClient() {

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams
        ): Boolean {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = filePathCallback
            return try {
                fileChooserLauncher.launch(fileChooserParams.createIntent())
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Cannot open the file picker", t)
                pendingFileCallback = null
                filePathCallback.onReceiveValue(null)
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val wanted = mutableListOf<String>()
            request.resources.forEach { resource ->
                when (resource) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> wanted += Manifest.permission.RECORD_AUDIO
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> wanted += Manifest.permission.CAMERA
                }
            }
            if (wanted.isEmpty()) {
                request.deny()
                return
            }
            val missing = wanted.filterNot(::isGranted)
            if (missing.isEmpty()) {
                grantMedia(request)
            } else {
                pendingPermissionRequest = request
                mediaPermissionLauncher.launch(missing.toTypedArray())
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String,
            callback: GeolocationPermissions.Callback
        ) {
            callback.invoke(origin, false, false)
        }

        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message
        ): Boolean = false

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "console: ${consoleMessage.message()} @${consoleMessage.lineNumber()}")
            }
            return true
        }
    }

    private fun grantMedia(request: PermissionRequest) {
        val granted = request.resources.filter {
            when (it) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> isGranted(Manifest.permission.RECORD_AUDIO)
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> isGranted(Manifest.permission.CAMERA)
                else -> false
            }
        }
        try {
            if (granted.isEmpty()) request.deny() else request.grant(granted.toTypedArray())
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot answer media permission request", t)
        }
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- helpers

    private fun rebuildWebView(targetUrl: String) {
        val old = webView
        content.removeView(old)
        runCatching { documentScript?.remove() }
        documentScript = null
        restoredUrl = null
        runCatching { old.destroy() }

        webView = createWebView()
        content.addView(webView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        webView.loadUrl(targetUrl)
    }

    private fun showOfflinePage() {
        if (offlineShown) return
        offlineShown = true
        offlineActive = true
        mainFrameRetries = 0
        runCatching {
            webView.loadDataWithBaseURL(BASE_URL, OfflinePage.html(this), "text/html", "utf-8", BASE_URL)
        }
    }

    /**
     * Routes a main-frame navigation:
     * - arena.ai (and subdomains) stay inside the app.
     * - Identity-provider hosts (Google/Apple sign-in) also stay inside the app, because an
     *   OAuth session completed in another browser would not be shared with this WebView.
     * - Every other http(s) link is handed off to Chrome so the site never traps the user.
     * - Non-web schemes are handled by [openOutsideWebView].
     */
    private fun handleNavigation(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "http" || scheme == "https") {
            val host = uri.host?.lowercase()
            if (isSiteHost(host) || isAuthHost(host)) {
                // A real navigation is starting (user tapped a link / the offline "retry" link),
                // so drop the offline/error state and let this load run normally.
                offlineActive = false
                lastMainFrameError = false
                return false // keep in the WebView
            }
            return openInBrowser(uri)
        }
        return openOutsideWebView(uri)
    }

    /** Opens an external link in Chrome (preferred) or the user's default browser. */
    private fun openInBrowser(uri: Uri): Boolean {
        val generic = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val chrome = Intent(generic).setPackage(CHROME_PACKAGE)
        val canOpenChrome = runCatching {
            packageManager.resolveActivity(chrome, 0) != null
        }.getOrDefault(false)
        return try {
            startActivity(if (canOpenChrome) chrome else generic)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No browser handles $uri; keeping it in the WebView")
            false
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot open browser for $uri", t)
            false
        }
    }

    /**
     * Sign-in providers that must never be redirected to an external browser: the login
     * must complete inside our WebView so the resulting session cookie lands in our profile.
     */
    private fun isAuthHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        if (isSiteHost(h)) return false
        return AUTH_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** Non-web schemes (mailto:, tel:, intent:, ...) go to the system. */
    private fun openOutsideWebView(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "http" || scheme == "https") return false
        // Let WebView handle special URLs (blobs/data URIs may be used by the site for PDFs, etc.)
        if (scheme == "blob" || scheme == "data" || scheme == "about") return false
        // Block file: and javascript: for security.
        if (scheme == "file" || scheme == "javascript") return true

        return try {
            val intent = if (scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No app handles $uri")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot open $uri", t)
            true
        }
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (!url.startsWith("http")) {
            Log.w(TAG, "Download scheme not supported: $url")
            return
        }
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        runCatching {
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(fileName)
                .setMimeType(mimeType)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName)
            userAgent?.let { request.addRequestHeader("User-Agent", it) }
            CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
        }.onFailure { Log.e(TAG, "Download failed", it) }
    }

    /** True when the WebView is on the arena.ai homepage (root path of the site). */
    private fun isAtHome(): Boolean {
        val uri = webView.url?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return false
        if (!isSiteHost(uri.host)) return false
        val path = uri.path
        return path.isNullOrEmpty() || path == "/"
    }

    private fun isSiteHost(host: String?): Boolean {
        val value = host?.lowercase() ?: return false
        return value == "arena.ai" || value.endsWith(".arena.ai")
    }

    private companion object {
        const val TAG = "Arena"
        const val BASE_URL = "https://arena.ai/"
        const val BRIDGE_NAME = "ArenaHost"
        const val LEGACY_BRIDGE_NAME = "ArenaNative"
        const val HISTORY_FILE = "web_history.bundle"
        const val MAX_MAIN_FRAME_RETRIES = 2
        const val BACK_LONG_PRESS_MS = 550L
        const val NORMALIZE_USER_AGENT = true
        const val CHROME_PACKAGE = "com.android.chrome"

        val SITE_ORIGINS = setOf("https://arena.ai", "https://*.arena.ai")

        /**
         * Sign-in providers kept inside the WebView (never bounced to Chrome). Broad enough to
         * cover Google's account/consent screens and Apple sign-in, so an OAuth round-trip can
         * finish here and leave its session cookie in this app's profile.
         */
        val AUTH_HOSTS = setOf(
            "accounts.google.com",
            "accounts.youtube.com",
            "consent.google.com",
            "myaccount.google.com",
            "appleid.apple.com",
        )
    }
}