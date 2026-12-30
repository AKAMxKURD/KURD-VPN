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
        entryPort: Int, url: String, timeoutMs: Long = 90_000,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pending = deferred
        _request.value = Request(
            System.currentTimeMillis(), entryPort,
            url.ifBlank { "https://accounts.firefox.com/" })
        LogStore.net("فایرفاکس: صفحهٔ بررسی موزیلا داخل برنامه " +
            "از همان خروجی باز می‌شود؛ چیزی ننویس، خودش رد می‌شود…")
        val ok = withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: false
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
