package com.acplus.tv.ui.policy

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import com.acplus.tv.BuildConfig
import com.acplus.tv.R
import com.acplus.tv.policy.LockOwnedSurface
import com.acplus.tv.wallpaper.PhoneServer
import com.planyourtv.log.TvLog

private const val TAG = "AerialKidsWall"
private const val RETRY_MS = 10_000L
private const val REQUEST_FILE_CHOOSER = 0x4b57

/** The page's own bar back button asks the host to close through this private scheme. */
private const val HOST_SCHEME = "planyourtv-kidswall"

/**
 * The children-wallpaper page the QR opens, in a full-screen WebView hosted by its own activity.
 *
 * The parent app shows this same page by loading it into an activity-owned WebView. Embedding a
 * WebView in the desktop's Compose tree instead leaves the browser's media-query viewport at
 * zero height on the phone build (window.innerWidth/Height still report the real screen), so the
 * vh-sized sheets — the media sheet and the download preview — collapse even though the page
 * body renders. This activity mirrors the parent app's browser surface: an ordinary light-window
 * activity whose only content is the WebView, so the page sees the geometry it sees when a phone
 * scans the QR.
 *
 * The link comes from the same local service the QR uses, only over loopback, so no code is
 * drawn or scanned. TV keeps the QR untouched.
 */
class KidsWallWebActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var statusView: TextView? = null
    private var pendingChoice: ValueCallback<Array<Uri>>? = null
    private var reloadScheduled = false

    /**
     * Holds the watchdog's own-surface marker while this page is visible. Without it the
     * no-guard lock watchdog reads the page as an app the child opened and brings the lock
     * desktop back about half a second after it opened.
     */
    private var holdsLockOwnedSurface = false

    @Volatile
    private var destroyed = false

    /** Asks the local service for the QR's page, then loads it. Retried until the page opens. */
    private val pollForLink = object : Runnable {
        override fun run() {
            if (destroyed) return
            Thread({
                val link = PhoneServer.kidsWallLoopbackLink(this@KidsWallWebActivity)
                main.post {
                    if (destroyed) return@post
                    when (link) {
                        is PhoneServer.Companion.KidsWallLink.Ready -> showPage(link.url)
                        PhoneServer.Companion.KidsWallLink.NoSubject -> {
                            showStatus(getString(R.string.cc_kidswall_no_child))
                            main.postDelayed(this, RETRY_MS)
                        }
                        PhoneServer.Companion.KidsWallLink.ServerUnavailable,
                        PhoneServer.Companion.KidsWallLink.NoNetwork -> {
                            showStatus(getString(R.string.cc_kidswall_unavailable))
                            main.postDelayed(this, RETRY_MS)
                        }
                    }
                }
            }, "kidswall-link").start()
        }
    }

    // The page picks its palette from prefers-color-scheme, which follows this activity's
    // uiMode; the QR's browser always shows the light palette. Wrap the base context in light
    // mode so a dark-mode device sees the same page as the scan. The activity's window and
    // display still come from the framework, not from this context.
    override fun attachBaseContext(newBase: Context) {
        val light = Configuration(newBase.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_NO
        }
        super.attachBaseContext(newBase.createConfigurationContext(light))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        holdLockOwnedSurface()
        // Theme.Aerial (and the phone shell on top of it) is the TV's black; the page is light.
        window.setBackgroundDrawable(ColorDrawable(Color.WHITE))
        applyLightSystemBars()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        val page = buildKidsWallWebView()
        root.addView(
            page,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        val status = TextView(this).apply {
            text = "…"
            setTextColor(Color.parseColor("#5A6B7A"))
            textSize = 15f
            gravity = Gravity.CENTER
        }
        root.addView(
            status,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        webView = page
        statusView = status
        pollForLink.run()
    }

    private fun showPage(url: String) {
        val page = webView ?: return
        statusView?.visibility = View.GONE
        page.visibility = View.VISIBLE
        // Load only once this view has a real size, like the parent app does after its activity
        // is laid out. A WebView that starts loading at 0x0 keeps that empty size as the page's
        // media-query viewport: width still resolves from the width=device-width meta, but
        // 100vh/dvh and every height media query read 0 for good, collapsing all the vh-sized
        // sheets even though window.innerWidth/Height report the real screen. The link can
        // arrive before the first layout pass (the WebView is GONE until then), so wait for the
        // layout that the visibility change triggers instead of loading immediately.
        if (page.width > 0 && page.height > 0) {
            page.loadUrl(url)
            return
        }
        page.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                if (v.width <= 0 || v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                page.loadUrl(url)
            }
        })
    }

    private fun showStatus(message: CharSequence) {
        statusView?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    private fun scheduleReload() {
        if (destroyed || reloadScheduled) return
        reloadScheduled = true
        main.postDelayed({
            if (!destroyed) {
                reloadScheduled = false
                webView?.reload()
            }
        }, RETRY_MS)
    }

    /** White system bars with dark icons, the way the parent app's light shell looks. */
    @Suppress("DEPRECATION")
    private fun applyLightSystemBars() {
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        var flags = window.decorView.systemUiVisibility
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = backOut()

    /**
     * Back on the web page: close what the page has open first, exactly as its own Escape
     * handling would, and leave when the library root has nothing left to close. The page's
     * bar back button asks for this through [HOST_SCHEME]; the system Back key and gesture
     * land here too.
     */
    private fun backOut() {
        val page = webView
        if (page == null) {
            finish()
            return
        }
        page.evaluateJavascript(BACK_SCRIPT) { result ->
            // The page answers "true" when it used Back itself (a sheet, or a setup page over
            // the library); at the library there is nowhere left to go and the door closes.
            if (result != "true") finish()
        }
    }

    /**
     * The page's bar back button is the only embedded-page affordance that needs the host;
     * it navigates to [HOST_SCHEME]. Everything else stays inside the WebView.
     */
    private fun handleHostUrl(uri: Uri): Boolean {
        if (uri.scheme != HOST_SCHEME) return false
        if (uri.host == "back") backOut()
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_FILE_CHOOSER) {
            val callback = pendingChoice
            pendingChoice = null
            val uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            runCatching { callback?.onReceiveValue(uris) }
                .onFailure { TvLog.w(TAG, "could not answer the file chooser", it) }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    override fun onStop() {
        releaseLockOwnedSurface()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        releaseLockOwnedSurface()
        main.removeCallbacksAndMessages(null)
        runCatching { pendingChoice?.onReceiveValue(null) }
        pendingChoice = null
        webView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.stopLoading()
            view.clearHistory()
            view.removeAllViews()
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    /** Marks this page as the app's own front surface for the no-guard lock watchdog. */
    private fun holdLockOwnedSurface() {
        if (holdsLockOwnedSurface) return
        holdsLockOwnedSurface = true
        LockOwnedSurface.enter()
    }

    private fun releaseLockOwnedSurface() {
        if (!holdsLockOwnedSurface) return
        holdsLockOwnedSurface = false
        LockOwnedSurface.exit()
    }

    private fun buildKidsWallWebView(): WebView {
        // Field builds can attach chrome://inspect; the page's own console errors explain a
        // broken sheet, and TvLog forwards them to logcat when the build keeps the trace on.
        if (BuildConfig.DEBUG_LOGS) WebView.setWebContentsDebuggingEnabled(true)
        return WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            // The exact settings the parent app (:parent MainActivity) uses to show this same
            // page over the LAN from a scanned code; the page is built for that browser
            // surface, so the in-app door matches it instead of relying on WebView defaults.
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = false
                setSupportZoom(true)
                builtInZoomControls = false
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                setSupportMultipleWindows(false)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setForceDarkAllowed(false)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                settings.isAlgorithmicDarkeningAllowed = false
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                settings.forceDark = WebSettings.FORCE_DARK_OFF
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean = request?.url?.let(::handleHostUrl) ?: false

                // API 21 and 22 never call the request-based overload.
                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                    url != null && handleHostUrl(Uri.parse(url))

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    reloadScheduled = false
                    super.onPageStarted(view, url, favicon)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    statusView?.visibility = View.GONE
                    super.onPageFinished(view, url)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        showStatus(getString(R.string.cc_kidswall_unavailable))
                        scheduleReload()
                    }
                }

                // API 21 and 22 never call the request-based overload.
                @Deprecated("Deprecated in Java")
                override fun onReceivedError(
                    view: WebView?,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String?,
                ) {
                    if (failingUrl != null && failingUrl == view?.url) {
                        showStatus(getString(R.string.cc_kidswall_unavailable))
                        scheduleReload()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    if (filePathCallback == null || fileChooserParams == null) return false
                    runCatching { pendingChoice?.onReceiveValue(null) }
                    pendingChoice = filePathCallback
                    return try {
                        startActivityForResult(fileChooserParams.createIntent(), REQUEST_FILE_CHOOSER)
                        true
                    } catch (e: Exception) {
                        pendingChoice = null
                        runCatching { filePathCallback.onReceiveValue(null) }
                        TvLog.w(TAG, "no system picker for the wallpaper upload", e)
                        false
                    }
                }

                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    // The page draws its sheets from script; an exception there leaves only a
                    // backdrop on screen, which is invisible without this line.
                    val where = "${message.sourceId()}:${message.lineNumber()}"
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        TvLog.w(TAG, "page console error: ${message.message()} ($where)")
                    } else {
                        TvLog.i(TAG, "page console: ${message.message()} ($where)")
                    }
                    return true
                }
            }
        }
    }
}

/**
 * Back on the web page: close what the page has open first, exactly as its own Escape handling
 * would, and report whether it did. The library root has nothing to close.
 */
private const val BACK_SCRIPT = """
(function () {
  var root = document.getElementById('parentCenterRoot');
  var sheet = document.getElementById('parentSheetRoot');
  var inConfig = root && root.classList.contains('parent-media-config-root');
  if (sheet || inConfig) {
    document.dispatchEvent(new KeyboardEvent('keydown', {
      key: 'Escape', bubbles: true, cancelable: true
    }));
    return true;
  }
  return false;
})()
"""