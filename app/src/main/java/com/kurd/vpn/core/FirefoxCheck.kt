package com.kurd.vpn.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v6.13.44 Firefox no-captcha browser check (akma: never show or
 * type a captcha). When Mozilla's Fastly anti-bot check flags the
 * carrier exit, the service asks the UI to open Mozilla's own
 * check page in an in-app WebView THROUGH THE SAME carrier exit
 * (SOCKS proxy override). The JS browser check runs by itself;
 * the user types nothing. Solving it whitelists that exit address
 * for the core's sign-in retry on the same carrier. Cookies are
 * never read, logged or transferred by our code.
 */
object FirefoxCheck {
    data class Request(
        val id: Long, val entryPort: Int, val url: String,
    )

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    @Volatile
    private var pending: CompletableDeferred<Boolean>? = null

    /** Ask UI to run the check; true when the page finished and
     *  the user/app confirmed. False on timeout/cancel/no UI. */
    suspend fun run(
        entryPort: Int, url: String, timeoutMs: Long = 600_000,
    ): Boolean {
        if (_request.value != null && pending != null) {
            LogStore.net("فایرفاکس: صفحهٔ کپچای قبلی هنوز باز است؛ تکراری باز نشد")
            return try { pending!!.await() } catch (_: Throwable) { false }
        }
        val deferred = CompletableDeferred<Boolean>()
        pending = deferred
        _request.value = Request(
            System.currentTimeMillis(), entryPort,
            url.ifBlank { "https://accounts.firefox.com/" })
        LogStore.net("فایرفاکس: صفحهٔ بررسی موزیلا داخل برنامه " +
            "از همان خروجی باز می‌شود؛ چیزی ننویس، خودش رد می‌شود…")
        // v6.13.55: check page runs in a separate process and
        // writes its result to a file; poll it alongside the
        // in-process deferred (skip button).
        val reqId = _request.value?.id ?: 0L
        var ok = false
        val deadline = System.currentTimeMillis() + timeoutMs
        val resultFile = Prefs.appCtx?.let {
            java.io.File(it.filesDir, "firefox_check_result.txt") }
        while (System.currentTimeMillis() < deadline) {
            if (deferred.isCompleted) {
                ok = try { deferred.await() } catch (_: Throwable) {
                    false }
                break
            }
            try {
                val t = resultFile?.takeIf { it.isFile }
                    ?.readText()?.trim() ?: ""
                val parts = t.split(":")
                if (parts.size == 2 &&
                    parts[0].toLongOrNull() == reqId) {
                    ok = parts[1] == "1"; break
                }
            } catch (_: Throwable) {}
            kotlinx.coroutines.delay(700)
        }
        _request.value = null
        pending = null
        LogStore.net(
            if (ok) "فایرفاکس: بررسی موزیلا تمام شد؛ ورود دوباره " +
                "از همان خروجی امتحان می‌شود"
            else "فایرفاکس: بررسی موزیلا تمام نشد؛ خروجی بعدی…")
        return ok
    }

    fun complete(ok: Boolean) {
        pending?.complete(ok)
    }
}
