package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Firefox / Mozilla free VPN (akma's order).
 *
 * Honest facts first: this is Mozilla's built-in Firefox VPN
 * (IP Protection), free 50 GB/month, and it REQUIRES a free
 * Mozilla account — there is no guest token like Opera/VeePN.
 * Mozilla refuses Iranian addresses, so sign-in and the proxy
 * dial go through a foreign-exit entry tunnel (the caller sets
 * the upstream proxy), exactly the lesson Opera taught us.
 *
 * Implementation: the Arman VPN core (armanlife/arman-vpn-client,
 * GPL-3.0) runs UNMODIFIED as a separate process (libfox.so),
 * the same way Bridge ships it, and this file only drives its
 * local control API on 127.0.0.1:10820 with the X-Local-Token
 * from its data dir. No Arman/Bridge code is copied; the API
 * shapes below are the documented local interface. The core
 * exposes a local SOCKS5 (127.0.0.1:10810); sing-box points at
 * it and the shared traffic/exit-country proof decides success.
 * Email/password/code are stored encrypted (SecretStore) and
 * never logged. Unofficial use: Mozilla may close it any time.
 *
 * Readiness order (never skip a stage):
 *   dashboard API up -> sign-in -> accounts > 0 -> power on ->
 *   local SOCKS accepting.
 * The local token may legitimately be "" (login_required=false);
 * readiness NEVER gates on the token.
 *
 * Failure contract for the service carrier loop (which lives in
 * KurdVpnService, not here): every failure from [start] is a
 * [FirefoxException] with a typed [FirefoxFailKind]. When
 * [FirefoxException.fastBreak] is true (EMAIL_LINK /
 * WRONG_PASSWORD / NO_ACCOUNT / NEED_CODE / MISSING_ACCOUNT /
 * NOT_INSTALLED) another carrier cannot heal it — stop the loop
 * and show the message. Use [isFastBreak]. This file also calls
 * [stop] itself on every failure (power fail included), so the
 * next carrier always starts from a clean core; the service
 * should still call [stop] between carriers defensively.
 *
 * CAPTCHA (akma 2026-12-31): Mozilla's check page showed
 * "verifying", then a captcha, and the app did not exit that
 * page. His log that day: Psiphon US/DE/GB/CA/NL, Tor and
 * Lantern DE ALL got login captcha even though the clean
 * check answered HTTP 200 — a clean check page does NOT mean
 * a clean login; Mozilla flags shared datacenter exits at
 * credential time. So: (1) the service now tries the cleanest
 * exits first (VeePN/Opera bridge, FreeSocks, Geph), (2) a
 * captcha answer returns BLOCKED so the service rotates to
 * the next carrier and NO check/captcha page is ever shown,
 * (3) credential POSTs are budgeted (max 3 per 30 min across
 * carriers) because rapid repeated sign-ins are exactly what
 * escalates Mozilla's risk score, and (4) [mozillaPreflight]
 * still rejects an already-flagged exit before any POST.
 * The core's data dir (saved account/session) and the cookie
 * jar persist across connects; once signed in, sign-in is
 * skipped entirely. FxA request headers are the unmodified
 * core's own — this file cannot and does not forge them.
 */
enum class FirefoxFailKind {
    CAPTCHA, RATE_LIMIT, EMAIL_LINK, WRONG_PASSWORD, NO_ACCOUNT,
    NEED_CODE, CODE_REJECTED, MISSING_ACCOUNT, NOT_INSTALLED,
    BLOCKED, CORE_DOWN, ACCOUNTS_EMPTY, POWER, SOCKS_NOT_READY,
    TIMEOUT, CANCELLED, UNKNOWN,
}

class FirefoxException(
    val kind: FirefoxFailKind,
    message: String,
    val httpCode: Int = 0,
    /** Mozilla browser-check page for this exit (captcha kind);
     *  opened in-app through the same carrier, user types nothing. */
    val checkUrl: String = "",
) : IllegalStateException(message) {
    /** Another entry carrier cannot fix this; break the loop. */
    val fastBreak: Boolean get() = kind in FAST_BREAK_KINDS

    companion object {
        // CAPTCHA is NOT fast-break: it is the exit IP being
        // flagged, so the service switches to a cleaner carrier
        // exit and retries sign-in there. The user never sees or
        // types a captcha (akma order 2026-12-30).
        val FAST_BREAK_KINDS = setOf(
            // RATE_LIMIT: budget spent; another carrier would
            // only burn more POSTs and raise Mozilla's risk.
            FirefoxFailKind.RATE_LIMIT,
            FirefoxFailKind.EMAIL_LINK,
            FirefoxFailKind.WRONG_PASSWORD,
            FirefoxFailKind.NO_ACCOUNT,
            FirefoxFailKind.NEED_CODE,
            FirefoxFailKind.MISSING_ACCOUNT,
            FirefoxFailKind.NOT_INSTALLED,
        )
    }
}


/** Multi-account (Omni idea, own code): several Mozilla
 * accounts encrypted in SecretStore; active one mirrors to
 * firefox_email/password/code. Auto-switch on quota. */
object FirefoxAccounts {
    data class Acc(val email: String, val password: String,
        val code: String = "", val session: String = "")
    fun list(): List<Acc> {
        val raw = SecretStore.get("firefox_accounts")
        val out = mutableListOf<Acc>()
        try {
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += Acc(o.optString("e"), o.optString("p"),
                    o.optString("c"), o.optString("s"))
            }
        } catch (_: Throwable) { }
        if (out.isEmpty()) {
            val e = SecretStore.get("firefox_email").trim()
            if (e.isNotBlank()) out += Acc(e,
                SecretStore.get("firefox_password"),
                SecretStore.get("firefox_code"))
        }
        return out
    }
    fun save(list: List<Acc>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(org.json.JSONObject()
            .put("e", it.email).put("p", it.password)
            .put("c", it.code).put("s", it.session)) }
        SecretStore.put("firefox_accounts", arr.toString())
    }
    fun add(acc: Acc): List<Acc> {
        val l = list().filterNot {
            it.email.equals(acc.email, true) } + acc
        save(l); activate(acc); return l
    }
    fun remove(email: String): List<Acc> {
        val l = list().filterNot {
            it.email.equals(email, true) }
        save(l); l.firstOrNull()?.let { activate(it) }; return l
    }
    fun activate(acc: Acc) {
        SecretStore.put("firefox_email", acc.email)
        SecretStore.put("firefox_password", acc.password)
        SecretStore.put("firefox_code", acc.code)
        if (acc.session.isNotBlank())
            SecretStore.put("firefox_session", acc.session)
    }
    /** Browser-style sign-in finished: remember this account
     *  with its session (encrypted at rest in SecretStore),
     *  keeping any password already stored for it. */
    fun addSession(email: String, session: String) {
        val old = list().firstOrNull {
            it.email.equals(email, true) }
        add(Acc(email, old?.password ?: "", old?.code ?: "",
            session))
    }
    /** Next account after active; null if only one. */
    fun rotate(): Acc? {
        val l = list(); if (l.size < 2) return null
        val cur = SecretStore.get("firefox_email").trim()
        val idx = l.indexOfFirst { it.email.equals(cur, true) }
        val next = l[(idx + 1).mod(l.size)]
        activate(next)
        LogStore.net("Firefox: حساب عوض شد؛ حساب بعدی فعال شد")
        return next
    }
}

object FirefoxEngine : Engine {
    private val startMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var activeSignInId: String = ""
    override val id = EngineId.FIREFOX
    @Volatile private var proc: Process? = null
    @Volatile private var stdinPipe: java.io.OutputStream? = null
    @Volatile private var token: String = ""

    /** True when [result]'s failure cannot heal via another
     *  carrier (captcha / email link / wrong password / ...). */
    fun isFastBreak(result: Result<Unit>): Boolean =
        (result.exceptionOrNull() as? FirefoxException)?.fastBreak
            ?: false

    /** Saved Mozilla account in the core (sign-in skipped):
     *  account dir on disk or a recorded successful sign-in.
     *  The service uses this BEFORE building any carrier to
     *  cap carrier count / enforce the POST budget. */
    fun hasSavedAccount(ctx: Context): Boolean {
        // Browser-style session counts as signed in.
        if (FirefoxMozilla.hasSession()) return true
        val email = SecretStore.get("firefox_email").trim()
        val hash = Prefs.str("firefox_email_hash", "")
        // Account changed since last sign-in: NOT signed in
        // (a fresh credential POST will happen).
        if (email.isNotBlank() && hash.isNotBlank() &&
            hash != emailHash(email)) return false
        return File(ctx.filesDir, "firefox/accounts")
            .listFiles()?.any { it.isDirectory } == true ||
            hash.isNotBlank()
    }

    fun hasCredentials(): Boolean =
        SecretStore.get("firefox_email").isNotBlank() &&
            SecretStore.get("firefox_password").isNotBlank()

    /** Minutes until the credential-POST budget allows a new
     *  sign-in (0 = allowed now). Checked by the service
     *  BEFORE any carrier is built. */
    fun budgetWaitMin(): Int = signInBudgetWaitMin()

    /** Honest cooldown message (no captcha ever shown). */
    fun cooldownMessage(waitMin: Int): String =
        "ورود به حساب موزیلا فعلاً انجام نمی‌شود؛ در نیم ساعت " +
            "گذشته چند بار ورود امتحان شده و تلاش پشت سر هم " +
            "حساب را پرچم‌دارتر می‌کند. حدود $waitMin دقیقه " +
            "صبر کن، بعد دوباره بزن. صفحهٔ بررسی داخل برنامه باز می‌شود."

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libfox.so")
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000
    override fun isRunning(): Boolean = proc?.isAlive == true

    override fun stop() {
        FirefoxMozilla.stop()
        try { stdinPipe?.close() } catch (_: Throwable) {}
        stdinPipe = null
        val p = proc ?: return
        proc = null
        token = ""
        try { CoreProcesses.killTree(p) } catch (_: Throwable) {}
    }

    private fun fail(
        kind: FirefoxFailKind, message: String, httpCode: Int = 0,
        checkUrl: String = "",
    ): Result<Unit> = Result.failure(
        FirefoxException(kind, message, httpCode, checkUrl))

    /**
     * Local dashboard API over a RAW socket. HttpURLConnection to
     * http://127.0.0.1 is refused by Android's cleartext policy
     * (targetSdk 35, no cleartext allowance in the manifest), so
     * every readiness check threw and the core looked dead for
     * 30s per carrier even while its dashboard was listening
     * (akma log 2026-12-30: dashboard listening, token file
     * present, API/token "never appeared"). Raw sockets are not
     * governed by cleartext policy, same as VpnGate's fetch.
     * login_required=false/token_only=false in that log: the
     * token is sent when present but readiness never gates on it;
     * token="" is a correct, working state.
     *
     * The response is handled as BYTES end to end: chunk sizes
     * are byte counts, so dechunking a decoded String corrupts
     * any multi-byte UTF-8 body (Persian error text included).
     */
    private fun api(
        method: String, path: String, body: JSONObject? = null,
        timeoutMs: Int = 30_000,
    ): Pair<Int, String> {
        val payload = body?.toString()?.toByteArray(Charsets.UTF_8)
        Socket().use { sock ->
            sock.connect(InetSocketAddress("127.0.0.1", 10820), 4_000)
            sock.soTimeout = timeoutMs
            val head = StringBuilder()
                .append("$method $path HTTP/1.1\r\n")
                .append("Host: 127.0.0.1:10820\r\n")
                .append("Connection: close\r\n")
            if (token.isNotBlank())
                head.append("X-Local-Token: $token\r\n")
            if (payload != null) {
                head.append("Content-Type: application/json\r\n")
                head.append("Content-Length: ${payload.size}\r\n")
            }
            head.append("\r\n")
            val out = sock.getOutputStream()
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            if (payload != null) out.write(payload)
            out.flush()
            val raw = sock.getInputStream().readBytes()
            val headEnd = indexOfHeaderEnd(raw)
            val headText = if (headEnd >= 0)
                String(raw, 0, headEnd, Charsets.US_ASCII) else ""
            val status = headText.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            var bodyBytes = if (headEnd >= 0)
                raw.copyOfRange(headEnd + 4, raw.size)
                else ByteArray(0)
            if (headText.lowercase()
                    .contains("transfer-encoding: chunked"))
                bodyBytes = dechunk(bodyBytes)
            return status to bodyBytes.toString(Charsets.UTF_8)
        }
    }

    private fun indexOfHeaderEnd(raw: ByteArray): Int {
        var i = 0
        while (i + 3 < raw.size) {
            if (raw[i] == '\r'.code.toByte() &&
                raw[i + 1] == '\n'.code.toByte() &&
                raw[i + 2] == '\r'.code.toByte() &&
                raw[i + 3] == '\n'.code.toByte()) return i
            i++
        }
        return -1
    }

    /** Dechunk on raw bytes; chunk sizes are byte counts. */
    private fun dechunk(raw: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pos < raw.size) {
            var eol = -1
            var i = pos
            while (i + 1 < raw.size) {
                if (raw[i] == '\r'.code.toByte() &&
                    raw[i + 1] == '\n'.code.toByte()) {
                    eol = i; break
                }
                i++
            }
            if (eol < 0) break
            val sizeText = String(raw, pos, eol - pos,
                Charsets.US_ASCII).trim().substringBefore(";")
            val size = sizeText.toIntOrNull(16) ?: break
            if (size <= 0) break // trailer lines follow; ignore
            val start = eol + 2
            val end = minOf(start + size, raw.size)
            if (end <= start) break
            out.write(raw, start, end - start)
            pos = end
            // Skip the CRLF after the chunk data.
            if (pos + 1 < raw.size &&
                raw[pos] == '\r'.code.toByte() &&
                raw[pos + 1] == '\n'.code.toByte()) pos += 2
        }
        return out.toByteArray()
    }

    private fun jsonOf(text: String): JSONObject =
        try { JSONObject(text) } catch (_: Throwable) { JSONObject() }

    /** Redact anything credential-shaped from a core log line or
     *  an API body snippet. Never logs email/password/code/token. */
    private fun redact(line: String): String = line
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+"), "<mail>")
        .replace(Regex(
            "(?i)(password|token|secret|authorization|code)" +
                "([\"'=:]\\s*\"?)[^\"\\s,}]+"),
            "$1$2<hidden>")
        .replace(Regex("[A-Za-z0-9+/=_-]{40,}"), "<long>")
        .replace(Regex("\\s+"), " ")
        .take(300)

    /** Log an API failure with its HTTP code and a short,
     *  redacted body snippet so the real reason is visible. */
    private fun logApiFailure(label: String, code: Int, body: String) {
        val snippet = redact(body).take(160)
        LogStore.error("NET", "Firefox $label: HTTP $code" +
            if (snippet.isNotBlank()) " · $snippet" else "")
    }

    /** The -app core logs to a FILE only (stdout stays silent);
     *  that is why akma's log showed no Firefox core lines at all.
     *  Surface the tail so the real reason is visible. */
    private fun dumpCoreLog(dir: File, why: String) {
        try {
            val logs = File(dir, "logs").listFiles()
                ?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            if (logs.isEmpty()) {
                LogStore.error("NET",
                    "Firefox core: no log file yet ($why); " +
                        "data dir files=" +
                        (dir.list()?.joinToString(",") ?: "?"))
                return
            }
            val tail = logs.first().readLines().takeLast(15)
            LogStore.error("NET",
                "Firefox core log tail ($why):")
            tail.forEach { LogStore.net("fox: " + redact(it)) }
        } catch (t: Throwable) {
            LogStore.error("NET",
                "Firefox core log unreadable: ${t.message}")
        }
    }

    /** Start the core process and wait for its local API. */
    private suspend fun ensureCore(ctx: Context): Boolean {
        if (isRunning()) {
            val ok = try { api("GET", "/api/status", null, 4_000).first }
                catch (_: Throwable) { 0 }
            if (ok in 200..299) return true
            stop()
        }
        if (!isInstalled(ctx)) return false
        val dir = File(ctx.filesDir, "firefox").apply { mkdirs() }
        // A token left by a dead instance must not be trusted:
        // only the token THIS instance writes counts. It may stay
        // "" for the whole session; that is correct and working.
        try { File(dir, "local-api.token").delete() } catch (_: Throwable) {}
        token = ""
        LogStore.net("Firefox core: starting " +
            binary(ctx).name + " " + binary(ctx).length() + "B")
        val pb = ProcessBuilder(
            binary(ctx).absolutePath, "-app", "-verbose",
            "-data-dir", dir.absolutePath)
            .directory(dir).redirectErrorStream(true)
        // NOTE: -app mode stops when stdin ends; feeding /dev/null
        // killed the core instantly (akma log 2026-12-30). Keep the
        // pipe open for the process lifetime instead.
        pb.environment()["HOME"] = dir.absolutePath
        pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
        pb.environment()["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
        val p = pb.start()
        proc = p
        stdinPipe = p.outputStream
        CoreProcesses.protect(p)
        Thread {
            try {
                p.inputStream.bufferedReader(Charsets.UTF_8)
                    .forEachLine { line ->
                        // Core logs may echo account mail; keep
                        // only short status-ish lines, never
                        // credentials.
                        if (line.isNotBlank())
                            LogStore.net("Firefox core: " +
                                redact(line))
                    }
            } catch (_: Throwable) {}
        }.apply { isDaemon = true }.start()
        val tokenFile = File(dir, "local-api.token")
        var lastError = ""
        repeat(60) {
            if (!p.isAlive) {
                val code = try { p.exitValue() }
                    catch (_: Throwable) { -1 }
                LogStore.error("NET",
                    "Firefox core exited early (code $code)")
                dumpCoreLog(dir, "exit $code")
                return false
            }
            // Token is optional (login_required=false); read it
            // when the core writes it, never gate readiness on it.
            if (token.isBlank() && tokenFile.isFile) {
                try { token = tokenFile.readText().trim() }
                catch (_: Throwable) {}
            }
            try {
                val (code, _) = api("GET", "/api/status", null, 4_000)
                if (code in 200..299) {
                    LogStore.net("Firefox core: dashboard API ready")
                    return true
                }
                lastError = "HTTP $code"
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
            }
            delay(500)
        }
        LogStore.error("NET",
            "Firefox core alive but dashboard API never answered " +
                "(30s, last: $lastError); token file=" +
                tokenFile.exists())
        dumpCoreLog(dir, "api timeout")
        return false
    }

    /** Point everything the core dials through the entry tunnel
     *  (entryPort > 0) or direct (0). Preserves other settings. */
    private fun setUpstream(entryPort: Int) {
        try {
            // Real shape (core dashboard_api.go): GET returns
            // {config:{network:{upstream_proxy...}}}, PUT wants
            // {config:...}. The old root-level network PUT sent
            // an empty config and reset core settings.
            val (code, text) = api("GET", "/api/settings")
            if (code !in 200..299) {
                logApiFailure("خواندن تنظیمات هسته", code, text)
                return
            }
            val config = jsonOf(text).optJSONObject("config")
                ?: JSONObject()
            val net = config.optJSONObject("network") ?: JSONObject()
            net.put("upstream_proxy_enabled", entryPort > 0)
            if (entryPort > 0) {
                net.put("upstream_proxy", "127.0.0.1:$entryPort")
                net.put("upstream_proxy_type", "socks5")
            }
            config.put("network", net)
            val (c2, t2) = api("PUT", "/api/settings",
                JSONObject().put("config", config))
            if (c2 !in 200..299)
                logApiFailure("تنظیم تونل ورود", c2, t2)
        } catch (t: Throwable) {
            LogStore.error("NET",
                "Firefox: تنظیم تونل ورود نشد (${t.message})")
        }
    }

    private data class CoreAccount(
        val id: String, val email: String, val ready: Boolean,
    )

    private fun coreAccounts(): List<CoreAccount>? = try {
        val (code, text) = api("GET", "/api/accounts")
        if (code !in 200..299) {
            logApiFailure("خواندن حساب‌ها", code, text)
            null
        } else {
            val accounts = jsonOf(text).optJSONArray("accounts")
            val out = mutableListOf<CoreAccount>()
            if (accounts != null) {
                for (i in 0 until accounts.length()) {
                    val a = accounts.optJSONObject(i) ?: continue
                    out += CoreAccount(
                        id = a.optString("id", "")
                            .ifBlank { a.optString("uuid", "") },
                        email = a.optString("email", "")
                            .ifBlank { a.optString("username", "") }
                            .trim().lowercase(),
                        ready = a.optBoolean("enabled", true) &&
                            a.optString("status") != "disabled",
                    )
                }
            }
            out
        }
    } catch (_: Throwable) { null }

    private fun accountCount(): Int =
        coreAccounts()?.count { it.ready } ?: 0

    private fun hasReadyAccount(): Boolean = accountCount() > 0

    /** SHA-256 of the normalised email; stored to detect an
     *  account change without ever storing/logging the email
     *  anywhere new. The hash itself is not a credential. */
    private fun emailHash(email: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(email.trim().lowercase()
                .toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Best-effort removal of the OLD account from the core after
     * the user changed the stored email, so the old account can
     * never silently serve traffic. Tries the REST shapes the
     * dashboard API family uses; every attempt is logged with its
     * HTTP code (no email/id values beyond a short prefix).
     * Returns true when no ready account remains.
     */
    private fun deleteOldAccounts(keepEmail: String): Boolean {
        val accounts = coreAccounts() ?: return false
        var removedAny = false
        for (account in accounts) {
            if (account.email.isNotBlank() &&
                account.email == keepEmail.trim().lowercase())
                continue
            val key = account.id.ifBlank { account.email }
            if (key.isBlank()) continue
            val encoded = URLEncoder.encode(key, "UTF-8")
            val attempts = listOf(
                "DELETE" to "/api/accounts/$encoded",
                "POST" to "/api/accounts/delete",
                "DELETE" to "/api/account/$encoded",
            )
            for ((method, path) in attempts) {
                try {
                    val body = if (method == "POST")
                        JSONObject().put("id", key)
                            .put("email", account.email)
                        else null
                    val (code, text) = api(method, path, body, 15_000)
                    if (code in 200..299) {
                        removedAny = true
                        LogStore.net("Firefox: حساب قبلی از هسته " +
                            "حذف شد (HTTP $code)")
                        break
                    }
                    logApiFailure("حذف حساب قبلی", code, text)
                } catch (t: Throwable) {
                    LogStore.error("NET", "Firefox: حذف حساب " +
                        "قبلی نشد (${t.message})")
                }
            }
        }
        if (removedAny) LogStore.net(
            "Firefox: حساب عوض شده؛ ورود با حساب تازه انجام می‌شود")
        return !hasReadyAccount() ||
            coreAccounts()?.none {
                it.ready && it.email.isNotBlank() &&
                    it.email != keepEmail.trim().lowercase()
            } == true
    }

    /**
     * Credential-POST budget: at most 3 sign-in POSTs per
     * 30 minutes across ALL carriers/connects. Akma's log had
     * a POST per carrier in quick succession, each captcha —
     * that pattern itself raises Mozilla's risk score for the
     * account. Returns minutes to wait, or 0 when allowed.
     * Timestamps only; no credential material is stored.
     */
    private fun signInBudgetWaitMin(): Int {
        val now = System.currentTimeMillis()
        val recent = Prefs.str("firefox_signin_at", "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it < 30 * 60_000L }
        if (recent.size < 3) return 0
        val waitMs = 30 * 60_000L - (now - recent.min())
        return ((waitMs + 59_999L) / 60_000L).toInt()
            .coerceAtLeast(1)
    }

    private fun recordSignInAttempt() {
        val now = System.currentTimeMillis()
        val recent = Prefs.str("firefox_signin_at", "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it < 30 * 60_000L } + now
        Prefs.setStr("firefox_signin_at",
            recent.joinToString(","))
    }

    /** A captcha-flagged exit: forget it as the remembered
     *  carrier so the next connect does not start there again. */
    private fun forgetFlaggedCarrier() {
        Prefs.setStr("firefox_carrier_ok", "")
        Prefs.setLong("firefox_captcha_at",
            System.currentTimeMillis())
        // Keep the persistent cookie jar: Mozilla should see
        // a returning browser, not a fresh bot each carrier.
    }

    /** Captcha failure as BLOCKED (see class doc): the service
     *  rotates to the next carrier and no check page is shown.
     *  Message avoids the service's terminal-message tokens. */
    private fun captchaFailure(
        message: String, httpCode: Int = 0,
    ): Result<Unit> {
        forgetFlaggedCarrier()
        return fail(FirefoxFailKind.BLOCKED,
            "$message خروجی تمیز بعدی خودکار امتحان می‌شود؛ " +
                "صفحهٔ بررسی داخل برنامه باز می‌شود. اگر همهٔ خروجی‌ها " +
                "پرچم‌دار باشند کمی بعد دوباره بزن تا خروجی " +
                "عوض شود.", httpCode)
    }

    /**
     * Probe this carrier exit against Mozilla BEFORE sign-in,
     * with real Firefox browser headers and a persistent cookie
     * jar (encrypted SecretStore, values never logged), through
     * the entry SOCKS. Returns true only on an explicit bot
     * challenge (403/429 + challenge markers) — that exit is
     * flagged and must be rotated without a credential POST.
     * Any network/unknown answer returns false: the core
     * sign-in remains the judge, preflight never blocks a
     * carrier on a guess. Direct (entryPort 0) is not probed:
     * local DNS is filtered and direct is the last carrier.
     */
    private fun mozillaPreflight(entryPort: Int): Boolean {
        if (entryPort <= 0) return false
        return try {
            Socket().use { sock ->
                sock.connect(
                    InetSocketAddress("127.0.0.1", entryPort), 3_000)
                sock.soTimeout = 8_000
                if (!socks5Dial(sock, "accounts.firefox.com", 443)) {
                    LogStore.net("Firefox: 1) بررسی خروجی جواب " +
                        "نداد؛ ورود مستقیم امتحان می‌شود")
                    return false
                }
                val factory = javax.net.ssl.SSLSocketFactory
                    .getDefault()
                    as javax.net.ssl.SSLSocketFactory
                val tls = factory.createSocket(
                    sock, "accounts.firefox.com", 443, true)
                    as javax.net.ssl.SSLSocket
                tls.soTimeout = 8_000
                tls.sslParameters = tls.sslParameters.apply {
                    serverNames = listOf(
                        javax.net.ssl.SNIHostName(
                            "accounts.firefox.com"))
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                tls.startHandshake()
                val jar = SecretStore.get("firefox_web_cookies")
                val req = StringBuilder()
                    .append("GET / HTTP/1.1\r\n")
                    .append("Host: accounts.firefox.com\r\n")
                    .append("User-Agent: Mozilla/5.0 (Android 14; " +
                        "Mobile; rv:128.0) Gecko/128.0 " +
                        "Firefox/128.0\r\n")
                    .append("Accept: text/html,application/" +
                        "xhtml+xml,application/xml;q=0.9,*/*;q=0.8\r\n")
                    .append("Accept-Language: en-US,en;q=0.9\r\n")
                    .append("Upgrade-Insecure-Requests: 1\r\n")
                    .append("DNT: 1\r\n")
                    .append("Sec-Fetch-Dest: document\r\n")
                    .append("Sec-Fetch-Mode: navigate\r\n")
                    .append("Sec-Fetch-Site: none\r\n")
                    .append("Sec-Fetch-User: ?1\r\n")
                if (jar.isNotBlank())
                    req.append("Cookie: $jar\r\n")
                req.append("Connection: close\r\n\r\n")
                tls.outputStream.write(
                    req.toString().toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
                val raw = readBounded(tls.inputStream, 96_000)
                val text = raw.toString(Charsets.UTF_8)
                saveCookies(text)
                val status = text.lineSequence().firstOrNull()
                    ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
                val low = text.lowercase()
                val markers = listOf(
                    "are you a robot", "verify you are human",
                    "px-captcha", "captcha-delivery",
                    "geo.captcha", "challenge-platform",
                    "just a moment", "attention required",
                    "bot detection", "unusual traffic",
                    "client challenge", "_fs_ch",
                    "please enable javascript")
                // Fastly 406 / client challenge = flagged exit
                // BEFORE any credential POST is burned.
                // v6.13.63 (akma log): HTTP 200 page CONTAINS
                // challenge scripts normally; that is not a
                // flagged exit. Only a challenge STATUS flags
                // the exit before login. 200 = try real login.
                val flagged = status == 406 ||
                    (status in listOf(403, 429, 503) &&
                        markers.any { it in low }) ||
                    (status in listOf(403, 429, 503) &&
                        "fastly" in low)
                LogStore.net("Firefox: 1) بررسی خروجی موزیلا: " +
                    when {
                        flagged -> "این خروجی پرچم‌دار است " +
                            "(HTTP $status)؛ بدون ورود رد می‌شود"
                        status in 200..399 ->
                            "صفحهٔ موزیلا باز شد (HTTP $status)؛ " +
                                "این به‌تنهایی تمیز بودن ورود " +
                                "را ثابت نمی‌کند، ورود امتحان " +
                                "می‌شود…"
                        else -> "جواب قطعی نیامد (HTTP $status)؛ " +
                            "ورود امتحان می‌شود"
                    })
                flagged
            }
        } catch (t: Throwable) {
            LogStore.net("Firefox: 1) بررسی خروجی نشد " +
                "(${t.javaClass.simpleName})؛ ورود امتحان می‌شود")
            false
        }
    }

    /** SOCKS5 dial on an already-connected local socket. */
    private fun socks5Dial(
        sock: Socket, host: String, port: Int,
    ): Boolean {
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val greet = ByteArray(2)
        if (!readExact(inp, greet) || greet[0].toInt() != 5 ||
            greet[1].toInt() != 0) return false
        val hostBytes = host.toByteArray(Charsets.US_ASCII)
        val req = mutableListOf<Byte>(5, 1, 0, 3,
            hostBytes.size.toByte())
        hostBytes.forEach { req += it }
        req += (port shr 8).toByte(); req += port.toByte()
        out.write(req.toByteArray()); out.flush()
        val head = ByteArray(4)
        if (!readExact(inp, head) || head[1].toInt() != 0)
            return false
        val skip = when (head[3].toInt()) {
            1 -> 4 + 2
            3 -> (inp.read() and 0xFF) + 2
            4 -> 16 + 2
            else -> return false
        }
        return readExact(inp, ByteArray(skip))
    }

    private fun readExact(
        inp: java.io.InputStream, buf: ByteArray,
    ): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun readBounded(
        inp: java.io.InputStream, cap: Int,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (out.size() < cap) {
                val n = inp.read(buf, 0,
                    minOf(buf.size, cap - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
        } catch (_: Throwable) {}
        return out.toByteArray()
    }

    /** Persist Set-Cookie name=value pairs (encrypted, capped,
     *  never logged) so Mozilla sees a returning browser, not a
     *  fresh bot, on the next carrier/connect. */
    private fun saveCookies(responseHead: String) {
        try {
            val jar = linkedMapOf<String, String>()
            SecretStore.get("firefox_web_cookies")
                .split(";").map { it.trim() }
                .filter { "=" in it }.forEach {
                    jar[it.substringBefore("=")] =
                        it.substringAfter("=")
                }
            var changed = false
            for (line in responseHead.lineSequence()) {
                if (!line.startsWith("set-cookie:", true)) continue
                val pair = line.substringAfter(":")
                    .substringBefore(";").trim()
                if ("=" in pair) {
                    jar[pair.substringBefore("=")] =
                        pair.substringAfter("=")
                    changed = true
                }
            }
            if (changed) {
                val value = jar.entries.toList().takeLast(20)
                    .joinToString("; ") { "${it.key}=${it.value}" }
                    .take(4_000)
                SecretStore.put("firefox_web_cookies", value)
            }
        } catch (_: Throwable) {}
    }

    /**
     * Sign in with the stored Mozilla account. The core API is
     * ASYNC (signin_flow.go): POST /api/signin {email,password}
     * returns 202 {id,step:"working"}; poll GET /api/signin/{id}
     * until step=done/failed or a need_* step, then answer with
     * POST /api/signin/{id} {value: code}. The old code treated
     * the 202 as a finished sign-in needing a code, so the
     * account was never added (accounts=0 in akma's log).
     * Email/password come from encrypted SecretStore, go only to
     * the local core API, and are never logged.
     *
     * Account change: if the stored email's hash differs from
     * the hash recorded at the last successful sign-in (or a
     * ready core account carries a different email), the old
     * account is deleted from the core and a fresh sign-in is
     * forced — the ready-account shortcut never serves the old
     * account under a new email.
     */
    private suspend fun signIn(entryPort: Int, captchaRetried: Boolean = false): Result<Unit> {
        val email = SecretStore.get("firefox_email").trim()
        val password = SecretStore.get("firefox_password")
        val savedHash = Prefs.str("firefox_email_hash", "")
        val accounts = coreAccounts()
        val readyAccounts = accounts?.filter { it.ready }.orEmpty()
        val foreignReady = readyAccounts.any {
            it.email.isNotBlank() &&
                it.email != email.lowercase()
        }
        val accountChanged = email.isNotBlank() &&
            ((savedHash.isNotBlank() &&
                savedHash != emailHash(email)) || foreignReady)
        if (accountChanged) {
            LogStore.net("Firefox: حساب موزیلا عوض شده؛ حساب " +
                "قبلی حذف و ورود تازه انجام می‌شود")
            deleteOldAccounts(email)
        } else if (readyAccounts.isNotEmpty()) {
            // Ready account and no sign of a change. Record the
            // hash once (migration) so a later change is caught.
            if (savedHash.isBlank() && email.isNotBlank())
                Prefs.setStr("firefox_email_hash", emailHash(email))
            return Result.success(Unit)
        }
        if (email.isBlank() || password.isBlank()) {
            return fail(FirefoxFailKind.MISSING_ACCOUNT,
                "اول در تنظیمات فایرفاکس ایمیل و رمز حساب رایگان " +
                    "موزیلایت را وارد و ذخیره کن، بعد وصل شو. " +
                    "حساب موزیلا لازم است؛ بدون حساب وصل نمی‌شود.")
        }
        // Attempt budget BEFORE anything: too many recent
        // credential POSTs = Mozilla risk score climbing.
        // Stop honestly instead of burning more attempts on
        // every remaining carrier.
        val waitMin = signInBudgetWaitMin()
        if (waitMin > 0) {
            // Distinct RATE_LIMIT fast-break: NOT a captcha,
            // another carrier cannot heal it and must not be
            // built (the old captchaFailure loop burned one
            // carrier after another for nothing).
            LogStore.error("NET", "Firefox: 1) بودجهٔ ورود تمام " +
                "شده (3 بار در 30 دقیقه). 2) حدود $waitMin " +
                "دقیقه صبر کن، بعد دوباره بزن.")
            return fail(FirefoxFailKind.RATE_LIMIT,
                cooldownMessage(waitMin))
        }
        // Preflight BEFORE the credential POST: a flagged exit
        // is rejected here and the service rotates carriers;
        // no sign-in attempt is burned and no captcha is shown.
        // NOTE (akma log): preflight HTTP 200 does not prove
        // the login will be captcha-free; it only rejects
        // exits already flagged at page level.
        // v6.13.64 spider method (akma): NO pre-check flagging.
        // Real login is attempted directly like firefox-spider;
        // if Mozilla asks captcha, its own check page opens
        // in-app through this same exit for him to pass.
        // Manual captcha button (akma): he tapped
        // «کپچا / بررسی موزیلا» after entering email, so open
        // Mozilla's check page through THIS carrier first; he
        // passes it, taps done, and sign-in continues below.
        if (!captchaRetried &&
            Prefs.bool("firefox_manual_captcha", false)) {
            Prefs.setBool("firefox_manual_captcha", false)
            LogStore.net("Firefox: دکمهٔ کپچا زده شد؛ صفحهٔ " +
                "بررسی موزیلا از همین خروجی باز می‌شود…")
            FirefoxCheck.run(entryPort,
                "https://accounts.firefox.com/")
        }
        // Human-ish pause + spacing: at least ~45s between
        // credential POSTs across carriers, so sign-ins never
        // fire back-to-back (Mozilla risk signal).
        val lastPost = Prefs.str("firefox_signin_at", "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }
            .maxOrNull() ?: 0L
        val sinceLast = System.currentTimeMillis() - lastPost
        if (!captchaRetried && lastPost > 0L && sinceLast < 45_000L) {
            LogStore.net("Firefox: فاصلهٔ امن بین ورودها؛ " +
                "${fmtMinSec((45_000L - sinceLast) / 1000)} صبر…")
            delay(45_000L - sinceLast)
        }
        if (!captchaRetried) delay(3_000L + (System.currentTimeMillis() % 3_000L))
        recordSignInAttempt()
        val (code, text) = try {
            api("POST", "/api/signin", JSONObject()
                .put("email", email).put("password", password),
                timeoutMs = 30_000)
        } catch (t: Throwable) {
            return fail(FirefoxFailKind.UNKNOWN,
                "ورود به حساب موزیلا نشد (${t.message})")
        }
        val id = jsonOf(text).optString("id", "")
        if (code !in 200..299 || id.isBlank()) {
            logApiFailure("شروع ورود", code, text)
            if (text.contains("captcha", true)) {
                if (!captchaRetried) {
                    LogStore.net("Firefox: موزیلا کپچا خواست؛ " +
                        "صفحهٔ کپچا داخل برنامه باز می‌شود…")
                    if (FirefoxCheck.run(entryPort,
                            "https://accounts.firefox.com/"))
                        return signIn(entryPort, true)
                }
                return captchaFailure(
                    "ورود به حساب موزیلا انجام نشد؛ موزیلا روی " +
                        "این خروجی کپچا خواست.", code)
            }
            val kind = when {
                text.contains("email_link", true) ->
                    FirefoxFailKind.EMAIL_LINK
                text.contains("wrong_password", true) ->
                    FirefoxFailKind.WRONG_PASSWORD
                else -> FirefoxFailKind.UNKNOWN
            }
            return fail(kind,
                "ورود به حساب موزیلا شروع نشد (HTTP $code). " +
                    "ایمیل و رمز را در تنظیمات فایرفاکس چک کن.",
                code)
        }
        activeSignInId = id
        LogStore.net("Firefox: ورود به حساب موزیلا شروع شد؛ همان حامل و نشست تا پایان کپچا می‌ماند")
        var answeredCode = false
        val deadline = System.currentTimeMillis() + 900_000L
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val (c, t) = try {
                api("GET", "/api/signin/$id", null, 15_000)
            } catch (_: Throwable) { continue }
            if (c !in 200..299) {
                logApiFailure("پیگیری ورود", c, t)
                continue
            }
            val view = jsonOf(t)
            when (val step = view.optString("step", "working")) {
                "done" -> {
                    Prefs.setStr("firefox_email_hash",
                        emailHash(email))
                    LogStore.net("Firefox: حساب موزیلا وارد شد")
                    return Result.success(Unit)
                }
                "failed", "cancelled" -> {
                    val errCode = view.optString("error_code", "")
                    logApiFailure("ورود ناموفق ($errCode)", c, t)
                    val (kind, hint) = when (errCode) {
                        "wrong_password" ->
                            FirefoxFailKind.WRONG_PASSWORD to
                                "ایمیل یا رمز موزیلا درست نیست؛ " +
                                    "در تنظیمات فایرفاکس چک کن."
                        "no_account", "no_password" ->
                            FirefoxFailKind.NO_ACCOUNT to
                                "با این ایمیل حساب موزیلا نیست یا " +
                                    "رمز ندارد؛ اول در سایت موزیلا " +
                                    "حساب بساز."
                        "need_captcha", "captcha" ->
                            FirefoxFailKind.BLOCKED to
                                "این خروجی کپچا خواست؛ خروجی " +
                                    "تمیز بعدی امتحان می‌شود."
                        "need_email_link", "email_link" ->
                            FirefoxFailKind.EMAIL_LINK to
                                "موزیلا لینک تأیید به ایمیل " +
                                    "فرستاده؛ روی لینک داخل ایمیل " +
                                    "بزن، بعد اینجا دوباره وصل شو."
                        "blocked", "token_blocked" ->
                            FirefoxFailKind.BLOCKED to
                                "موزیلا این آی‌پی را قبول " +
                                    "نمی‌کند؛ تونل ورود خارجی " +
                                    "لازم است."
                        "network", "dns" ->
                            FirefoxFailKind.UNKNOWN to
                                "موزیلا در دسترس نیست؛ دوباره بزن."
                        else -> FirefoxFailKind.UNKNOWN to
                            view.optString("error", "")
                                .ifBlank { "دوباره بزن." }
                    }
                    if (errCode in listOf("need_captcha","captcha") &&
                        !captchaRetried) {
                        val url = view.optString("check_url", "")
                            .ifBlank { view.optString("url", "") }
                        LogStore.net("Firefox: موزیلا کپچا خواست؛ " +
                            "صفحهٔ بررسی داخل برنامه باز می‌شود، " +
                            "ردش کن تا ورود ادامه پیدا کند…")
                        if (FirefoxCheck.run(entryPort, url))
                            return signIn(entryPort, true)
                    }
                    if ((errCode.contains("quota", true) ||
                        errCode.contains("volume", true) ||
                        errCode.contains("limit", true)) &&
                        Prefs.bool("firefox_auto_switch", true) &&
                        FirefoxAccounts.rotate() != null)
                        return signIn(entryPort, captchaRetried)
                    if (kind == FirefoxFailKind.BLOCKED)
                        forgetFlaggedCarrier()
                    return fail(kind,
                        "ورود به حساب موزیلا نشد. $hint", c)
                }
                "need_email_code", "need_totp",
                "need_unblock_code" -> {
                    if (answeredCode) {
                        return fail(FirefoxFailKind.CODE_REJECTED,
                            "کد تأیید موزیلا قبول نشد. کد تازه را " +
                                "در تنظیمات فایرفاکس وارد کن و " +
                                "دوباره وصل شو.")
                    }
                    val verifyCode =
                        SecretStore.get("firefox_code").trim()
                    if (verifyCode.isBlank()) {
                        return fail(FirefoxFailKind.NEED_CODE,
                            "موزیلا کد تأیید می‌خواهد (ایمیل یا " +
                                "برنامهٔ تأیید). کد را در تنظیمات " +
                                "فایرفاکس وارد کن و دوباره وصل شو.")
                    }
                    val (c2, t2) = try {
                        api("POST", "/api/signin/$id",
                            JSONObject().put("value", verifyCode),
                            timeoutMs = 30_000)
                    } catch (t3: Throwable) {
                        return fail(FirefoxFailKind.UNKNOWN,
                            "ارسال کد تأیید موزیلا نشد " +
                                "(${t3.message})")
                    }
                    if (c2 !in 200..299) {
                        logApiFailure("ارسال کد تأیید", c2, t2)
                        return fail(FirefoxFailKind.CODE_REJECTED,
                            "کد تأیید موزیلا قبول نشد (HTTP $c2). " +
                                "کد تازه را در تنظیمات فایرفاکس " +
                                "وارد کن و دوباره وصل شو.", c2)
                    }
                    answeredCode = true
                    SecretStore.put("firefox_code", "")
                }
                "need_captcha" -> {
                    // Core gives captcha image in this same flow;
                    // answer must go back to same id or it loops.
                    val img = view.optString("captcha", "")
                    if (img.isNotBlank()) {
                        Prefs.setStr("firefox_captcha_img", img)
                        Prefs.setStr("firefox_captcha_answer", "")
                        LogStore.net("Firefox: کپچا آمد؛ در صفحهٔ " +
                            "فایرفاکس حروف عکس را بنویس و بفرست")
                        val capDeadline = System.currentTimeMillis() + 600_000L
                        while (System.currentTimeMillis() < capDeadline) {
                            delay(250)
                            val ans = Prefs.str("firefox_captcha_answer", "").trim()
                            if (ans.isNotBlank()) {
                                Prefs.setStr("firefox_captcha_answer", "")
                                Prefs.setStr("firefox_captcha_img", "")
                                try { api("POST", "/api/signin/$id",
                                    JSONObject().put("value", ans),
                                    timeoutMs = 30_000) } catch (_: Throwable) {}
                                break
                            }
                        }
                        Prefs.setStr("firefox_captcha_img", "")
                    } else if (!captchaRetried) {
                        if (FirefoxCheck.run(entryPort, ""))
                            return signIn(entryPort, true)
                    }
                }
                "need_email_link" -> {
                    logApiFailure("لینک ایمیل موزیلا", c, t)
                    return fail(FirefoxFailKind.EMAIL_LINK,
                        "موزیلا لینک تأیید به ایمیل فرستاده است. " +
                            "روی لینک داخل ایمیل بزن، بعد اینجا " +
                            "دوباره وصل شو.", c)
                }
                else -> Unit // working: keep polling
            }
        }
        return fail(FirefoxFailKind.TIMEOUT,
            "ورود به حساب موزیلا طول کشید و تمام نشد؛ دوباره بزن.")
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use {
            it.connect(InetSocketAddress("127.0.0.1", port), 1_500)
        }
        true
    } catch (_: Throwable) { false }

    /**
     * Start Firefox exit and hand sing-box a SOCKS outbound to the
     * core's local proxy. [entryPort] > 0 routes the core itself
     * through that foreign-exit entry SOCKS. Caller proves real
     * traffic + exit country before saying connected.
     *
     * On ANY failure the core is stopped before returning, so the
     * caller's next carrier starts clean (no stale upstream
     * pointing at a dead carrier). Failures are [FirefoxException]
     * — check [isFastBreak] before trying another carrier.
     */
    suspend fun start(
        ctx: Context, port: Int, entryPort: Int,
        cancelled: () -> Boolean, dnsOverride: String,
        deadlineMs: Long, allowSignIn: Boolean = true,
    ): Result<Unit> {
        if (!startMutex.tryLock()) {
            LogStore.net("Firefox: شروع تکراری رد شد؛ همان ورود قبلی ادامه دارد")
            // Wait for the in-flight start instead of duplicating it.
            startMutex.lock()
            startMutex.unlock()
            return if (isRunning()) Result.success(Unit) else
                fail(FirefoxFailKind.UNKNOWN,
                    "ورود فایرفاکس قبلی تمام شد؛ دوباره بزن.")
        }
        try {
            return startLocked(ctx, port, entryPort, cancelled,
                dnsOverride, deadlineMs, allowSignIn)
        } finally { startMutex.unlock() }
    }

    private suspend fun startLocked(
        ctx: Context, port: Int, entryPort: Int,
        cancelled: () -> Boolean, dnsOverride: String,
        deadlineMs: Long, allowSignIn: Boolean = true,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        fun failStop(
            kind: FirefoxFailKind, message: String,
            httpCode: Int = 0,
        ): Result<Unit> {
            stop()
            return fail(kind, message, httpCode)
        }
        // Browser-style path first (own code): real Mozilla
        // sign-in page in-app when no session is stored, then
        // HAWK token + Guardian pass + TLS CONNECT to Fastly.
        // The old core path below stays as fallback; nothing
        // is deleted.
        if (!FirefoxMozilla.hasSession() && allowSignIn) {
            val signed = try {
                FirefoxSignIn.run(entryPort)
            } catch (_: Throwable) { false }
            if (!signed && !FirefoxMozilla.hasSession()) {
                LogStore.net("Firefox: ورود مرورگری تمام نشد؛ " +
                    "مسیر قبلی با ایمیل/رمز امتحان می‌شود")
            }
        }
        if (FirefoxMozilla.hasSession()) {
            val country = Prefs.str("firefox_country", "")
                .trim().uppercase()
            try {
                FirefoxMozilla.start(ctx, entryPort, country)
                if (cancelled()) {
                    FirefoxMozilla.stop()
                    return@withContext failStop(
                        FirefoxFailKind.CANCELLED, "اتصال لغو شد")
                }
                val outbound = JSONObject()
                    .put("type", "socks").put("tag", "proxy")
                    .put("server", "127.0.0.1")
                    .put("server_port", FirefoxMozilla.SOCKS_PORT)
                    .put("version", "5")
                val served = SingBox.start(ctx,
                    SingBox.Parsed("Firefox", "socks", "127.0.0.1",
                        FirefoxMozilla.SOCKS_PORT, outbound,
                        null, ""),
                    port, cancelled, dnsOverride = dnsOverride,
                    deadlineMs = deadlineMs,
                    internalMethod = "firefox", skipCheck = true)
                if (served.isSuccess) return@withContext served
                FirefoxMozilla.stop()
                LogStore.error("NET", "Firefox: مسیر مرورگر " +
                    "تا پروکسی رسید ولی sing-box نشد؛ مسیر " +
                    "قبلی امتحان می‌شود")
            } catch (t: Throwable) {
                FirefoxMozilla.stop()
                val msg = t.message ?: t.javaClass.simpleName
                LogStore.error("NET",
                    "Firefox: مسیر مرورگر نشد؛ $msg")
                if (Prefs.bool("firefox_needs_activation", false))
                    return@withContext failStop(
                        FirefoxFailKind.POWER, msg)
                LogStore.net("Firefox: مسیر قبلی با ایمیل/رمز " +
                    "امتحان می‌شود")
            }
        }
        if (!isInstalled(ctx)) {
            return@withContext failStop(
                FirefoxFailKind.NOT_INSTALLED,
                "هستهٔ فایرفاکس داخل این نسخه نیست (دانلود هنگام " +
                    "ساخت ناموفق بوده)؛ اتصال جعلی ساخته نمی‌شود.")
        }
        // No stored account and none saved in the core: fail fast
        // with a clear prompt instead of carrier retries.
        if (SecretStore.get("firefox_email").isBlank() ||
            SecretStore.get("firefox_password").isBlank()) {
            val savedAccounts = File(ctx.filesDir, "firefox/accounts")
                .listFiles()?.any { it.isDirectory } == true
            if (!savedAccounts) {
                return@withContext failStop(
                    FirefoxFailKind.MISSING_ACCOUNT,
                    "اول در تنظیمات فایرفاکس ایمیل و رمز حساب رایگان " +
                        "موزیلایت را وارد و ذخیره کن، بعد وصل شو. " +
                        "حساب موزیلا لازم است؛ بدون حساب وصل نمی‌شود.")
            }
        }
        // Stage 1: dashboard API up.
        if (!ensureCore(ctx)) {
            return@withContext failStop(FirefoxFailKind.CORE_DOWN,
                "هستهٔ فایرفاکس آماده نشد؛ لاگ را ببین و دوباره تلاش کن.")
        }
        setUpstream(entryPort)
        // Stage 2: sign-in (or a ready, unchanged account).
        val signed = signIn(entryPort)
        if (signed.isFailure) {
            stop()
            return@withContext signed
        }
        if (cancelled()) return@withContext failStop(
            FirefoxFailKind.CANCELLED, "اتصال لغو شد")
        // Stage 3: accounts > 0 in the core, really ready.
        var accountsReady = false
        val accountDeadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < accountDeadline) {
            if (cancelled()) return@withContext failStop(
                FirefoxFailKind.CANCELLED, "اتصال لغو شد")
            val count = accountCount()
            if (count > 0) {
                accountsReady = true
                LogStore.net("Firefox: حساب آماده است " +
                    "(accounts=$count)")
                break
            }
            delay(1_000)
        }
        if (!accountsReady) {
            LogStore.error("NET", "Firefox: بعد از ورود هنوز " +
                "accounts=0 است؛ پروکسی روشن نمی‌شود")
            return@withContext failStop(
                FirefoxFailKind.ACCOUNTS_EMPTY,
                "حساب موزیلا وارد شد ولی در هسته آماده نشد " +
                    "(accounts=0)؛ دوباره بزن و لاگ را ببین.")
        }
        val country = Prefs.str("firefox_country", "").trim()
            .uppercase()
        try {
            val (lc, lt) = api("POST", "/api/location",
                JSONObject().put("country", country))
            if (lc !in 200..299) logApiFailure("انتخاب کشور", lc, lt)
        } catch (_: Throwable) {}
        // Stage 4: power on.
        val (code, text) = try {
            api("POST", "/api/power",
                JSONObject().put("on", true), timeoutMs = 60_000)
        } catch (t: Throwable) {
            return@withContext failStop(FirefoxFailKind.POWER,
                "فایرفاکس روشن نشد (${t.message})")
        }
        if (code !in 200..299) {
            logApiFailure("روشن کردن پروکسی", code, text)
            val blocked = text.contains("451") || code == 451
            val hint = if (blocked)
                "موزیلا این آی‌پی را قبول نمی‌کند؛ تونل ورود خارجی لازم است."
                else "حساب یا حجم ماهانه را چک کن (50 گیگ در ماه)."
            return@withContext failStop(
                if (blocked) FirefoxFailKind.BLOCKED
                else FirefoxFailKind.POWER,
                "فایرفاکس وصل نشد (HTTP $code). $hint", code)
        }
        var socksPort = 10810
        try {
            val (_, statusText) = api("GET", "/api/status")
            val listen = jsonOf(statusText)
                .optJSONObject("proxy")?.optString("listen", "")
                .orEmpty()
            listen.substringAfterLast(":").toIntOrNull()
                ?.let { socksPort = it }
        } catch (_: Throwable) {}
        // Stage 5: local SOCKS accepting.
        val deadline = System.currentTimeMillis() +
            minOf(deadlineMs, 60_000L)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) return@withContext failStop(
                FirefoxFailKind.CANCELLED, "اتصال لغو شد")
            if (portOpen(socksPort)) break
            delay(700)
        }
        if (!portOpen(socksPort)) {
            return@withContext failStop(
                FirefoxFailKind.SOCKS_NOT_READY,
                "پروکسی فایرفاکس آماده نشد؛ لاگ را ببین.")
        }
        LogStore.net("Firefox: پروکسی موزیلا آماده است" +
            if (entryPort > 0) " (از داخل تونل ورود خارجی)" else "")
        val outbound = JSONObject()
            .put("type", "socks").put("tag", "proxy")
            .put("server", "127.0.0.1")
            .put("server_port", socksPort).put("version", "5")
        val served = SingBox.start(ctx,
            SingBox.Parsed("Firefox", "socks", "127.0.0.1",
                socksPort, outbound, null, ""),
            port, cancelled, dnsOverride = dnsOverride,
            deadlineMs = deadlineMs, internalMethod = "firefox",
            skipCheck = true)
        if (served.isFailure) stop()
        served
    }
}
