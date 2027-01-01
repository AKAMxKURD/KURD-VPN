package com.kurd.vpn.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Browser-style Mozilla sign-in request (own code, method from
 * the ArchaVPN review): the UI opens FirefoxSignInActivity —
 * Mozilla's real sign-in page in an in-app WebView presenting
 * as desktop Firefox, through the same carrier exit. Captcha /
 * email code, when Mozilla asks, are shown by that real page
 * inside the app; nothing is bypassed and nothing jumps out.
 * Mozilla hands the session back itself (fxaccounts:login);
 * the password is never seen by our code. The activity writes
 * only ENCRYPTED blobs to the result file; here we store them
 * and then poll Mozilla every 3s until the session is
 * verified (up to 15 min) — no «تمام شد» button, no login
 * loop, and the page's red error is covered in the activity.
 */
object FirefoxSignIn {
    data class Request(val id: Long, val entryPort: Int)

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    @Volatile
    private var pending: CompletableDeferred<Boolean>? = null

    fun complete(ok: Boolean) { pending?.complete(ok) }

    /** True when a verified session is stored afterwards. */
    suspend fun run(entryPort: Int): Boolean {
        if (_request.value != null && pending != null) {
            LogStore.net("Firefox: صفحهٔ ورود موزیلا هنوز باز " +
                "است؛ تکراری باز نشد")
            return try { pending!!.await() }
                catch (_: Throwable) { false }
        }
        val deferred = CompletableDeferred<Boolean>()
        pending = deferred
        val reqId = System.currentTimeMillis()
        _request.value = Request(reqId, entryPort)
        LogStore.net("Firefox: صفحهٔ واقعی ورود موزیلا داخل " +
            "برنامه باز می‌شود؛ ایمیل و رمز را همان‌جا بزن، " +
            "کپچا یا کد ایمیل اگر آمد همان‌جا انجامش بده…")
        val resultFile = Prefs.appCtx?.let {
            java.io.File(it.filesDir, "firefox_signin_result.txt") }
        var gotLogin = false
        // User may need minutes for captcha + email code.
        val deadline = System.currentTimeMillis() + 900_000L
        while (System.currentTimeMillis() < deadline) {
            if (deferred.isCompleted) break
            try {
                val t = resultFile?.takeIf { it.isFile }
                    ?.readText()?.trim() ?: ""
                if (t.isNotBlank()) {
                    val json = JSONObject(t)
                    if (json.optLong("id") == reqId) {
                        val sessionBlob =
                            json.optString("session", "")
                        val emailBlob = json.optString("email", "")
                        if (sessionBlob.isNotBlank()) {
                            // Encrypted blob only; decrypts via
                            // SecretStore in this process.
                            Prefs.setStrSync("firefox_session",
                                sessionBlob)
                            if (emailBlob.isNotBlank()) {
                                Prefs.setStrSync("firefox_email",
                                    emailBlob)
                                val email = SecretStore
                                    .get("firefox_email").trim()
                                if (email.isNotBlank()) {
                                    val session = SecretStore
                                        .get("firefox_session")
                                    FirefoxAccounts.addSession(
                                        email, session)
                                }
                            }
                            gotLogin = true
                            LogStore.net("Firefox: موزیلا نشست " +
                                "را داد؛ تأیید نشست از سرور " +
                                "پرسیده می‌شود…")
                        }
                        break
                    }
                }
            } catch (_: Throwable) {}
            delay(700)
        }
        _request.value = null
        pending = null
        if (!gotLogin) {
            LogStore.error("NET", "Firefox: ورود موزیلا تمام " +
                "نشد (صفحه بسته شد یا طول کشید)")
            return false
        }
        // Poll verification every 3s, up to 15 minutes: the
        // page may show a red error while the sign-in is in
        // fact confirmed; the server is the judge.
        val verifyDeadline = System.currentTimeMillis() + 900_000L
        var polls = 0
        while (System.currentTimeMillis() < verifyDeadline) {
            if (FirefoxMozilla.sessionVerified()) {
                LogStore.net("Firefox: نشست موزیلا تأیید شد؛ " +
                    "ورود انجام شد")
                return true
            }
            polls++
            if (polls == 1 || polls % 20 == 0)
                LogStore.net("Firefox: هنوز منتظر تأیید نشست " +
                    "موزیلا… (تلاش $polls)")
            delay(3_000)
        }
        LogStore.error("NET", "Firefox: نشست موزیلا در 15 " +
            "دقیقه تأیید نشد؛ کد ایمیل را کامل کن و دوباره بزن")
        return false
    }
}
