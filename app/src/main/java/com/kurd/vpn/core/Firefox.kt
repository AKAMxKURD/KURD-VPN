package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Firefox / Mozilla free VPN (v6.13.37, akma's order).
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
 */
object FirefoxEngine : Engine {
    override val id = EngineId.FIREFOX
    @Volatile private var proc: Process? = null
    @Volatile private var stdinPipe: java.io.OutputStream? = null
    @Volatile private var token: String = ""

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libfox.so")
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000
    override fun isRunning(): Boolean = proc?.isAlive == true

    override fun stop() {
        try { stdinPipe?.close() } catch (_: Throwable) {}
        stdinPipe = null
        val p = proc ?: return
        proc = null
        token = ""
        try { CoreProcesses.killTree(p) } catch (_: Throwable) {}
    }

    private fun api(
        method: String, path: String, body: JSONObject? = null,
        timeoutMs: Int = 30_000,
    ): Pair<Int, String> {
        val conn = URL("http://127.0.0.1:10820$path")
            .openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 5_000
        conn.readTimeout = timeoutMs
        if (token.isNotBlank())
            conn.setRequestProperty("X-Local-Token", token)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write(body.toString().toByteArray(Charsets.UTF_8))
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream
            else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }
            .orEmpty()
        conn.disconnect()
        return code to text
    }

    private fun jsonOf(text: String): JSONObject =
        try { JSONObject(text) } catch (_: Throwable) { JSONObject() }


    /** Redact anything credential-shaped from a core log line. */
    private fun redact(line: String): String = line
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+"), "<mail>")
        .replace(Regex("(?i)(password|token|secret|authorization)[=:]\\S+"),
            "$1=<hidden>")
        .take(300)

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
        if (isRunning() && token.isNotBlank()) {
            val ok = try { api("GET", "/api/status", null, 4_000).first }
                catch (_: Throwable) { 0 }
            if (ok in 200..299) return true
            stop()
        }
        if (!isInstalled(ctx)) return false
        val dir = File(ctx.filesDir, "firefox").apply { mkdirs() }
        // A token left by a dead instance must not be trusted:
        // only the token THIS instance writes counts.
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
                p.inputStream.bufferedReader().forEachLine { line ->
                    // Core logs may echo account mail; keep only
                    // short status-ish lines, never credentials.
                    if (line.isNotBlank())
                        LogStore.net("Firefox core: " + redact(line))
                }
            } catch (_: Throwable) {}
        }.apply { isDaemon = true }.start()
        val tokenFile = File(dir, "local-api.token")
        repeat(60) {
            if (!p.isAlive) {
                val code = try { p.exitValue() }
                    catch (_: Throwable) { -1 }
                LogStore.error("NET",
                    "Firefox core exited early (code $code)")
                dumpCoreLog(dir, "exit $code")
                return false
            }
            if (tokenFile.isFile) {
                token = tokenFile.readText().trim()
                if (token.isNotBlank()) {
                    val ok = try {
                        api("GET", "/api/status", null, 4_000).first
                    } catch (_: Throwable) { 0 }
                    if (ok in 200..299) return true
                }
            }
            delay(500)
        }
        LogStore.error("NET",
            "Firefox core alive but API/token never appeared " +
                "(30s); token file=" +
                File(dir, "local-api.token").exists())
        dumpCoreLog(dir, "api timeout")
        return false
    }

    /** Point everything the core dials through the entry tunnel
     *  (entryPort > 0) or direct (0). Preserves other settings. */
    private fun setUpstream(entryPort: Int) {
        try {
            val (code, text) = api("GET", "/api/settings")
            val root = if (code in 200..299) jsonOf(text)
                else JSONObject()
            val net = root.optJSONObject("network") ?: JSONObject()
            net.put("upstream_proxy_enabled", entryPort > 0)
            if (entryPort > 0)
                net.put("upstream_proxy", "127.0.0.1:$entryPort")
            root.put("network", net)
            api("PUT", "/api/settings", root)
        } catch (t: Throwable) {
            LogStore.error("NET",
                "Firefox: تنظیم تونل ورود نشد (${t.message})")
        }
    }

    private fun hasReadyAccount(): Boolean = try {
        val (code, text) = api("GET", "/api/accounts")
        code in 200..299 && text.contains("usage")
    } catch (_: Throwable) { false }

    /** Sign in with the stored Mozilla account. A verification
     *  step (email/TOTP code) uses the stored code; without one
     *  it fails honestly telling the user where to enter it. */
    private fun signIn(): Result<Unit> {
        if (hasReadyAccount()) return Result.success(Unit)
        val email = SecretStore.get("firefox_email").trim()
        val password = SecretStore.get("firefox_password")
        if (email.isBlank() || password.isBlank()) {
            return Result.failure(IllegalStateException(
                "اول در تنظیمات فایرفاکس ایمیل و رمز حساب رایگان " +
                    "موزیلایت را وارد و ذخیره کن، بعد وصل شو. " +
                    "حساب موزیلا لازم است؛ بدون حساب وصل نمی‌شود."))
        }
        val (code, text) = try {
            api("POST", "/api/signin", JSONObject()
                .put("email", email).put("password", password),
                timeoutMs = 90_000)
        } catch (t: Throwable) {
            return Result.failure(IllegalStateException(
                "ورود به حساب موزیلا نشد (${t.message})"))
        }
        val root = jsonOf(text)
        val signinId = root.optString("id",
            root.optString("signin_id", ""))
        val needsCode = text.lowercase().let {
            it.contains("code") || it.contains("captcha") ||
                it.contains("totp") || it.contains("verify")
        }
        if (code in 200..299 && signinId.isBlank() && !needsCode)
            return Result.success(Unit)
        if (signinId.isNotBlank() || needsCode) {
            val verifyCode = SecretStore.get("firefox_code").trim()
            if (verifyCode.isBlank() || signinId.isBlank()) {
                return Result.failure(IllegalStateException(
                    "موزیلا کد تأیید می‌خواهد (ایمیل یا برنامهٔ " +
                        "تأیید). کد را در تنظیمات فایرفاکس وارد کن " +
                        "و دوباره وصل شو."))
            }
            val (c2, t2) = try {
                api("POST", "/api/signin/$signinId", JSONObject()
                    .put("code", verifyCode), timeoutMs = 90_000)
            } catch (t: Throwable) {
                return Result.failure(IllegalStateException(
                    "کد تأیید موزیلا قبول نشد (${t.message})"))
            }
            if (c2 in 200..299) {
                SecretStore.put("firefox_code", "")
                return Result.success(Unit)
            }
            return Result.failure(IllegalStateException(
                "کد تأیید موزیلا قبول نشد (HTTP $c2). کد تازه " +
                    "را در تنظیمات فایرفاکس وارد کن و دوباره وصل شو."))
        }
        return Result.failure(IllegalStateException(
            "ورود به حساب موزیلا نشد (HTTP $code). ایمیل و رمز " +
                "را در تنظیمات فایرفاکس چک کن."))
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
     */
    suspend fun start(
        ctx: Context, port: Int, entryPort: Int,
        cancelled: () -> Boolean, dnsOverride: String,
        deadlineMs: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ فایرفاکس داخل این نسخه نیست (دانلود هنگام " +
                    "ساخت ناموفق بوده)؛ اتصال جعلی ساخته نمی‌شود."))
        }
        // No stored account and none saved in the core: fail fast
        // with a clear prompt instead of carrier retries.
        if (SecretStore.get("firefox_email").isBlank() ||
            SecretStore.get("firefox_password").isBlank()) {
            val savedAccounts = File(ctx.filesDir, "firefox/accounts")
                .listFiles()?.any { it.isDirectory } == true
            if (!savedAccounts) {
                return@withContext Result.failure(IllegalStateException(
                    "اول در تنظیمات فایرفاکس ایمیل و رمز حساب رایگان " +
                        "موزیلایت را وارد و ذخیره کن، بعد وصل شو. " +
                        "حساب موزیلا لازم است؛ بدون حساب وصل نمی‌شود."))
            }
            if (!ensureCore(ctx)) {
                stop()
                return@withContext Result.failure(IllegalStateException(
                    "هستهٔ فایرفاکس آماده نشد؛ لاگ را ببین و دوباره تلاش کن."))
            }
            if (!hasReadyAccount()) {
                return@withContext Result.failure(IllegalStateException(
                    "اول در تنظیمات فایرفاکس ایمیل و رمز حساب رایگان " +
                        "موزیلایت را وارد و ذخیره کن، بعد وصل شو. " +
                        "حساب موزیلا لازم است؛ بدون حساب وصل نمی‌شود."))
            }
        }
        if (!ensureCore(ctx)) {
            stop()
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ فایرفاکس آماده نشد؛ لاگ را ببین و دوباره تلاش کن."))
        }
        setUpstream(entryPort)
        val signed = signIn()
        if (signed.isFailure) return@withContext signed
        if (cancelled()) return@withContext Result.failure(
            IllegalStateException("اتصال لغو شد"))
        val country = Prefs.str("firefox_country", "").trim()
            .uppercase()
        try {
            api("POST", "/api/location",
                JSONObject().put("country", country))
        } catch (_: Throwable) {}
        val (code, text) = try {
            api("POST", "/api/power",
                JSONObject().put("on", true), timeoutMs = 60_000)
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "فایرفاکس روشن نشد (${t.message})"))
        }
        if (code !in 200..299) {
            val hint = if (text.contains("451"))
                "موزیلا این آی‌پی را قبول نمی‌کند؛ تونل ورود خارجی لازم است."
                else "حساب یا حجم ماهانه را چک کن (50 گیگ در ماه)."
            return@withContext Result.failure(IllegalStateException(
                "فایرفاکس وصل نشد (HTTP $code). $hint"))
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
        val deadline = System.currentTimeMillis() +
            minOf(deadlineMs, 60_000L)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) return@withContext Result.failure(
                IllegalStateException("اتصال لغو شد"))
            if (portOpen(socksPort)) break
            delay(700)
        }
        if (!portOpen(socksPort)) {
            return@withContext Result.failure(IllegalStateException(
                "پروکسی فایرفاکس آماده نشد؛ لاگ را ببین."))
        }
        LogStore.net("Firefox: پروکسی موزیلا آماده است" +
            if (entryPort > 0) " (از داخل تونل ورود خارجی)" else "")
        val outbound = JSONObject()
            .put("type", "socks").put("tag", "proxy")
            .put("server", "127.0.0.1")
            .put("server_port", socksPort).put("version", "5")
        SingBox.start(ctx,
            SingBox.Parsed("Firefox", "socks", "127.0.0.1",
                socksPort, outbound, null, ""),
            port, cancelled, dnsOverride = dnsOverride,
            deadlineMs = deadlineMs)
    }
}
