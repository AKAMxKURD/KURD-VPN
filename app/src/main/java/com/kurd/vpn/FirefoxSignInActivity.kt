package com.kurd.vpn

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SecretStore
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Mozilla's real sign-in page inside the app (own code, method
 * from the ArchaVPN review). The WebView presents as desktop
 * Firefox on Windows and opens accounts.firefox.com as the
 * browser's own WebChannel flow (service=vpn), so Mozilla
 * shows its normal browser sign-in — captcha / email code,
 * when asked, appear on that real page inside the app and the
 * user does them there; nothing is bypassed and nothing jumps
 * out to another app. A small script listens for Mozilla's
 * own WebChannel messages; on fxaccounts:login Mozilla hands
 * back email/uid/sessionToken and we store ONLY encrypted
 * blobs in the result file. The password is never seen.
 *
 * After login the page sometimes shows a red "Something went
 * wrong" while the sign-in is actually confirmed: we cover it
 * with «یک لحظه…» and the main process polls Mozilla for
 * session verification. No «تمام شد» button, no login loop.
 * Runs in the :mozilla process like the check page, so a
 * WebView death cannot kill the app.
 */
class FirefoxSignInActivity : Activity() {
    private var webView: WebView? = null
    private var cover: TextView? = null
    private var done = false
    private var reqId = 0L

    private fun finishWith(ok: Boolean, session: String = "",
        email: String = "") {
        if (done) return
        done = true
        try {
            // Encrypted blobs only — the raw session/email
            // never touch disk or logs.
            Prefs.init(this)
            val json = JSONObject().put("id", reqId)
                .put("ok", if (ok) 1 else 0)
            if (session.isNotBlank()) {
                SecretStore.put("firefox_session_tmp", session)
                json.put("session",
                    Prefs.str("firefox_session_tmp", ""))
                Prefs.setStrSync("firefox_session_tmp", "")
            }
            if (email.isNotBlank()) {
                SecretStore.put("firefox_email_tmp", email)
                json.put("email",
                    Prefs.str("firefox_email_tmp", ""))
                Prefs.setStrSync("firefox_email_tmp", "")
            }
            File(filesDir, "firefox_signin_result.txt")
                .writeText(json.toString())
        } catch (_: Throwable) {}
        try { webView?.stopLoading(); webView?.destroy() }
        catch (_: Throwable) {}
        finish()
    }

    /** JS bridge: Mozilla's page posts the login here. */
    inner class Bridge {
        @JavascriptInterface
        fun postMessage(json: String) {
            try {
                val o = JSONObject(json)
                if (o.optString("t") == "login") {
                    val account = o.optJSONObject("account")
                        ?: return
                    val session =
                        account.optString("sessionToken", "")
                    val email = account.optString("email", "")
                    if (session.isBlank()) return
                    runOnUiThread {
                        // Cover the page (its red error after
                        // the email code is a known false
                        // alarm); verification is polled by
                        // the main process.
                        cover?.visibility = View.VISIBLE
                        Handler(Looper.getMainLooper())
                            .postDelayed({
                                finishWith(true, session, email)
                            }, 1_200)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun random43(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(bytes,
            android.util.Base64.URL_SAFE or
                android.util.Base64.NO_WRAP or
                android.util.Base64.NO_PADDING)
    }

    private fun signInUrl(): String {
        val verifier = random43()
        val challenge = android.util.Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(
                verifier.toByteArray(Charsets.US_ASCII)),
            android.util.Base64.URL_SAFE or
                android.util.Base64.NO_WRAP or
                android.util.Base64.NO_PADDING)
        val params = linkedMapOf(
            "context" to "oauth_webchannel_v1",
            "service" to "vpn",
            "client_id" to "5882386c6d801776",
            "state" to random43(),
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "access_type" to "offline",
            "response_type" to "code",
            "action" to "email",
            "entrypoint" to "kurdvpn",
        )
        return "https://accounts.firefox.com/?" +
            params.entries.joinToString("&") { "${it.key}=${it.value}" }
    }

    // Own WebChannel listener: answers the page's status
    // questions like the browser does and forwards the login
    // Mozilla itself announces. Only on Mozilla's origin.
    private val channelJs = """
        (() => {
          if (location.origin !== 'https://accounts.firefox.com'
              || window.kurdChannel || !window.kurdSignIn) return;
          window.kurdChannel = true;
          const reply = (command, messageId, data) =>
            window.dispatchEvent(new CustomEvent(
              'WebChannelMessageToContent',
              { detail: { id: 'account_updates',
                message: { command, messageId, data } } }));
          window.addEventListener('WebChannelMessageToChrome',
            (e) => {
              let d;
              try { d = typeof e.detail === 'string'
                ? JSON.parse(e.detail) : e.detail; }
              catch (err) { return; }
              if (!d || d.id !== 'account_updates' || !d.message)
                return;
              const { command, messageId, data } = d.message;
              if (command === 'fxaccounts:fxa_status')
                reply(command, messageId, {
                  clientId: '5882386c6d801776',
                  capabilities: { engines: [],
                    multiService: true, pairing: false,
                    choose_what_to_sync: false,
                    keys_optional: true,
                    can_link_account_uid: true } });
              else if (command === 'fxaccounts:can_link_account')
                reply(command, messageId, { ok: true });
              else if (command ===
                  'fxaccounts:oauth_flow_is_active')
                reply(command, messageId, { isActive: true });
              else if (command === 'fxaccounts:login' && data
                  && data.sessionToken)
                window.kurdSignIn.postMessage(JSON.stringify({
                  t: 'login',
                  account: { email: data.email,
                    sessionToken: data.sessionToken,
                    uid: data.uid,
                    verified: !!data.verified } }));
            });
        })();
        true;
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reqId = intent.getLongExtra("reqId", 0L)
        val port = intent.getIntExtra("port", 0)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
            setBackgroundColor(0xFF140608.toInt())
        }
        root.addView(TextView(this).apply {
            text = "ورود به حساب موزیلا\n" +
                "1. ایمیل و رمز را در همین صفحهٔ موزیلا بزن.\n" +
                "2. کپچا یا کد ایمیل اگر آمد، همان‌جا انجامش بده.\n" +
                "3. تمام شد خودش بسته می‌شود و اتصال ادامه پیدا می‌کند."
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
        })
        val wv = try { WebView(this) } catch (e: Throwable) {
            finishWith(false); return
        }
        webView = wv
        try {
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mediaPlaybackRequiresUserGesture = true
                cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
                // Present as desktop Firefox on Windows, the
                // way the browser itself signs in.
                userAgentString = "Mozilla/5.0 (Windows NT 10.0; " +
                    "Win64; x64; rv:140.0) Gecko/20100101 " +
                    "Firefox/140.0"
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
            wv.addJavascriptInterface(Bridge(), "kurdSignIn")
            wv.webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?, isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    val transport = resultMsg?.obj as?
                        WebView.WebViewTransport ?: return false
                    transport.webView = wv
                    resultMsg.sendToTarget()
                    return true
                }
            }
            wv.webViewClient = object : WebViewClient() {
                override fun onPageStarted(
                    view: WebView?, u: String?,
                    favicon: android.graphics.Bitmap?,
                ) {
                    // Inject the listener as early as possible
                    // on Mozilla's origin only.
                    if (u != null &&
                        u.startsWith("https://accounts.firefox.com"))
                        view?.evaluateJavascript(channelJs, null)
                }
                override fun onPageFinished(
                    view: WebView?, u: String?,
                ) {
                    if (u != null &&
                        u.startsWith("https://accounts.firefox.com"))
                        view?.evaluateJavascript(channelJs, null)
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
                    val host = request.url?.host ?: ""
                    return !(u.startsWith("https://") &&
                        (host == "accounts.firefox.com" ||
                            host.endsWith(".firefox.com") ||
                            host.endsWith(".mozilla.org") ||
                            host.endsWith(".mozilla.com")))
                }
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    finishWith(false)
                    return true
                }
            }
            var loaded = false
            fun loadOnce() {
                if (!loaded) {
                    loaded = true
                    try { wv.loadUrl(signInUrl()) }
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
        val frame = FrameLayout(this)
        frame.addView(wv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT))
        cover = TextView(this).apply {
            text = "یک لحظه…\nورود انجام شد، تأیید نشست " +
                "از موزیلا پرسیده می‌شود."
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(0xFF140608.toInt())
            visibility = View.GONE
        }
        frame.addView(cover, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(Button(this).apply {
            text = "رد کن"
            setOnClickListener { finishWith(false) }
        })
        setContentView(root)
        // Hard cap 15 min: captcha + email code take time,
        // but never hang forever.
        Handler(Looper.getMainLooper())
            .postDelayed({ finishWith(false) }, 900_000)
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
