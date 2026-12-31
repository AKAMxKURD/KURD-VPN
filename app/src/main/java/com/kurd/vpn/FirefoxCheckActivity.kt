package com.kurd.vpn

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * v6.13.55: Mozilla check page in a SEPARATE process (:mozilla).
 * On Akam's phone the WebView renderer / memory pressure killed
 * the whole app twice. Here, if this process dies, only the
 * check page dies; the main app keeps running and falls back
 * to the next carrier. Result is written to a small file the
 * main process polls. User types nothing; no captcha solving.
 *
 * v6.13.58+: this page is NOT part of the normal connect flow
 * anymore (clean carriers rotate instead, akma: never show a
 * captcha). If it is ever opened and Mozilla turns the check
 * into a real captcha, it closes ITSELF at once (JS probe for
 * captcha markers) instead of sticking on "verifying" like
 * his 2026-12-31 log, and the hard cap is 45s.
 */
class FirefoxCheckActivity : Activity() {
    private var webView: WebView? = null
    private var done = false
    private var reqId = 0L

    private fun finishWith(ok: Boolean) {
        if (done) return
        done = true
        try {
            File(filesDir, "firefox_check_result.txt")
                .writeText("$reqId:${if (ok) 1 else 0}")
        } catch (_: Throwable) {}
        try { webView?.stopLoading(); webView?.destroy() }
        catch (_: Throwable) {}
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reqId = intent.getLongExtra("reqId", 0L)
        val port = intent.getIntExtra("port", 0)
        val url = intent.getStringExtra("url")
            ?: "https://accounts.firefox.com/"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
            setBackgroundColor(0xFF140608.toInt())
        }
        root.addView(TextView(this).apply {
            text = "بررسی موزیلا\n" +
                "1. کپچا را رد کن.\n" +
                "2. تمام شد دکمهٔ «تمام شد» را بزن تا ورود ادامه پیدا کند."
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
        })
        val wv = try { WebView(this) } catch (e: Throwable) {
            finishWith(false); return
        }
        webView = wv
        try {
            // Software layer + no images: far less memory on a
            // weak phone; the JS check still runs.
            wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mediaPlaybackRequiresUserGesture = true
                cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
            try {
                wv.setRendererPriorityPolicy(
                    WebView.RENDERER_PRIORITY_BOUND, true)
            } catch (_: Throwable) {}
            CookieManager.getInstance().setAcceptCookie(true)
            try {
                CookieManager.getInstance()
                    .setAcceptThirdPartyCookies(wv, true)
            } catch (_: Throwable) {}
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            try { wv.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO } catch (_: Throwable) {}
            wv.webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?, isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    // Captcha popup loads in same WebView.
                    val transport = resultMsg?.obj as?
                        WebView.WebViewTransport ?: return false
                    transport.webView = wv
                    resultMsg.sendToTarget()
                    return true
                }
            }
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(
                    view: WebView?, u: String?,
                ) {
                    // Never auto-close: user may be typing
                    // email / solving captcha. Only the
                    // «تمام شد» / «رد کن» buttons finish.
                    try { CookieManager.getInstance().flush() }
                    catch (_: Throwable) {}
                }
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val u = request?.url?.toString() ?: return true
                    // Keep http(s) inside this WebView; block
                    // external-app schemes that jump out.
                    return !(u.startsWith("https://") ||
                        u.startsWith("http://"))
                }
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    finishWith(false)
                    return true
                }
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    // Keep page open on error; user can
                    // retry / press رد کن. Never jump out.
                }
            }
            var loaded = false
            fun loadOnce() {
                if (!loaded) {
                    loaded = true
                    try { wv.loadUrl(url) }
                    catch (_: Throwable) { finishWith(false) }
                }
            }
            try {
                if (androidx.webkit.WebViewFeature.isFeatureSupported(
                        androidx.webkit.WebViewFeature
                            .PROXY_OVERRIDE) && port > 0) {
                    val cfg = androidx.webkit.ProxyConfig.Builder()
                        .addProxyRule("socks5://127.0.0.1:$port")
                        .build()
                    androidx.webkit.ProxyController.getInstance()
                        .setProxyOverride(cfg,
                            { cmd -> Handler(Looper.getMainLooper())
                                .post { cmd.run(); loadOnce() } },
                            { loadOnce() })
                } else loadOnce()
            } catch (_: Throwable) { loadOnce() }
        } catch (_: Throwable) {
            finishWith(false); return
        }
        root.addView(wv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(Button(this).apply {
            text = "تمام شد، ادامه بده"
            setOnClickListener { finishWith(true) }
        })
        root.addView(Button(this).apply {
            text = "رد کن"
            setOnClickListener { finishWith(false) }
        })
        setContentView(root)
        // Hard cap: never hang forever (was 85s; his log stuck).
        Handler(Looper.getMainLooper())
            .postDelayed({ finishWith(false) }, 300_000)
    }

    override fun onBackPressed() {
        val wv = webView
        if (wv != null && wv.canGoBack()) wv.goBack()
        else finishWith(false)
    }
    override fun onPause() {
        try { CookieManager.getInstance().flush() }
        catch (_: Throwable) {}
        super.onPause()
    }
    override fun onDestroy() {
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.PROXY_OVERRIDE)) {
                androidx.webkit.ProxyController.getInstance()
                    .clearProxyOverride({ it.run() }, {})
            }
        } catch (_: Throwable) {}
        super.onDestroy()
    }
}
