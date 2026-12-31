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
                "1. کپچا را رد کن (مثل اسپایدر).\n" +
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
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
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
            wv.webChromeClient = WebChromeClient()
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(
                    view: WebView?, u: String?,
                ) {
                    val title = view?.title ?: ""
                    if (!title.contains("Client Challenge", true)) {
                        Handler(Looper.getMainLooper())
                            .postDelayed({ finishWith(true) }, 4_000)
                    } else {
                        // Challenge page: probe for a real
                        // captcha; if present close at once —
                        // the user must never be left staring
                        // at a captcha to type (akma order).
                        val probe = object : Runnable {
                            override fun run() {
                                if (done) return
                                try {
                                    view?.evaluateJavascript(
                                        "(function(){var t=" +
                                            "(document.body?" +
                                            "document.body.innerText" +
                                            ":'').toLowerCase();" +
                                            "var h=document" +
                                            ".documentElement" +
                                            ".innerHTML.toLowerCase();" +
                                            "return (t.indexOf(" +
                                            "'captcha')>=0||" +
                                            "h.indexOf('px-captcha')" +
                                            ">=0||h.indexOf(" +
                                            "'hcaptcha')>=0||" +
                                            "h.indexOf('recaptcha')" +
                                            ">=0)?'captcha':'ok';})()"
                                    ) { r ->
                                        if (r != null &&
                                            r.contains("captcha"))
                                            Handler(Looper.getMainLooper())
                                                .postDelayed(this, 5_000)
                                        else if (!done)
                                            Handler(
                                                Looper
                                                    .getMainLooper())
                                                .postDelayed(
                                                    this, 3_000)
                                    }
                                } catch (_: Throwable) {
                                    finishWith(false)
                                }
                            }
                        }
                        Handler(Looper.getMainLooper())
                            .postDelayed(probe, 3_000)
                    }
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
                    if (request?.isForMainFrame == true) {
                        Handler(Looper.getMainLooper())
                            .postDelayed({ finishWith(false) }, 1_500)
                    }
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
            .postDelayed({ finishWith(false) }, 180_000)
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
