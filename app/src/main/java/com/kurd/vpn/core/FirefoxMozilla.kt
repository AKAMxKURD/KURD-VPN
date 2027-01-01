package com.kurd.vpn.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Firefox / Mozilla VPN, browser-style path (own code).
 *
 * Method learned from the ArchaVPN review (REPORT_FA.md):
 * sign-in happens on Mozilla's real page inside the app
 * (FirefoxSignInActivity, desktop-Firefox presentation,
 * WebChannel service=vpn) and Mozilla itself hands back a
 * sessionToken — the password is never seen, stored or
 * logged by this code. From the session we mint the same
 * one-day VPN OAuth token Firefox mints (HAWK-signed
 * fxa-credentials grant), take a signed proxy pass from
 * Mozilla Guardian, read the official server list (cached),
 * and dial the Fastly proxy with TLS + HTTP CONNECT carrying
 * the pass. A local SOCKS5 on 127.0.0.1:10810 feeds sing-box,
 * exactly where the old core's SOCKS sat, so the shared
 * traffic/exit proof decides success unchanged.
 *
 * Session and token live only in SecretStore (encrypted),
 * never in logs. Control requests go through the foreign-exit
 * carrier SOCKS when one is given (Mozilla refuses Iranian
 * addresses), direct otherwise; the Fastly data dial tries
 * direct first, then the carrier.
 */
object FirefoxMozilla {
    private const val CLIENT_ID = "5882386c6d801776"
    private const val FXA_HOST = "api.accounts.firefox.com"
    private const val GUARDIAN_HOST = "vpn.mozilla.org"
    private const val SETTINGS_HOST =
        "firefox.settings.services.mozilla.com"
    const val SOCKS_PORT = 10810

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var passToken: String = ""
    @Volatile private var passExpiresAt: Long = 0L
    @Volatile private var accessToken: String = ""
    @Volatile private var entryPort: Int = 0
    @Volatile private var proxyHost: String = ""
    @Volatile private var proxyPort: Int = 443

    fun hasSession(): Boolean =
        SecretStore.get("firefox_session").isNotBlank()

    fun isRunning(): Boolean = running &&
        serverSocket?.isClosed == false

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        passToken = ""; passExpiresAt = 0L; accessToken = ""
    }

    // ---------- crypto helpers (own code) ----------

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF-SHA256, empty salt (FxA onepw session derivation). */
    private fun hkdf(ikm: ByteArray, info: String, len: Int): ByteArray {
        val prk = hmac(ByteArray(32), ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < len) {
            t = hmac(prk, t + info.toByteArray(Charsets.UTF_8) +
                byteArrayOf(counter.toByte()))
            out.write(t); counter++
        }
        return out.toByteArray().copyOf(len)
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** HAWK Authorization header for an FxA request. */
    private fun hawkHeader(
        method: String, host: String, path: String,
        body: String?, sessionToken: String,
    ): String {
        val derived = hkdf(unhex(sessionToken),
            "identity.mozilla.com/picl/v1/sessionToken", 64)
        val id = hex(derived.copyOfRange(0, 32))
        val key = derived.copyOfRange(32, 64)
        val ts = System.currentTimeMillis() / 1000
        val nonceBytes = ByteArray(6)
        SecureRandom().nextBytes(nonceBytes)
        val nonce = android.util.Base64.encodeToString(
            nonceBytes, android.util.Base64.NO_WRAP)
        val hash = if (body == null) "" else
            android.util.Base64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(
                    "hawk.1.payload\napplication/json\n$body\n"
                        .toByteArray(Charsets.UTF_8)),
                android.util.Base64.NO_WRAP)
        val normalized = "hawk.1.header\n$ts\n$nonce\n$method\n" +
            "$path\n$host\n443\n$hash\n\n"
        val mac = android.util.Base64.encodeToString(
            hmac(key, normalized.toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP)
        return "Hawk id=\"$id\", ts=\"$ts\", nonce=\"$nonce\"" +
            (if (hash.isNotBlank()) ", hash=\"$hash\"" else "") +
            ", mac=\"$mac\""
    }

    // ---------- tiny HTTPS client (direct or via carrier) ----------

    private data class Resp(
        val status: Int, val headers: Map<String, String>,
        val body: String,
    )

    private fun socks5Dial(sock: Socket, host: String, port: Int): Boolean {
        val out = sock.getOutputStream(); val inp = sock.getInputStream()
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val greet = ByteArray(2)
        if (!readExact(inp, greet) || greet[1].toInt() != 0) return false
        val hb = host.toByteArray(Charsets.US_ASCII)
        val req = mutableListOf<Byte>(5, 1, 0, 3, hb.size.toByte())
        hb.forEach { req += it }
        req += (port shr 8).toByte(); req += port.toByte()
        out.write(req.toByteArray()); out.flush()
        val head = ByteArray(4)
        if (!readExact(inp, head) || head[1].toInt() != 0) return false
        val skip = when (head[3].toInt()) {
            1 -> 6
            3 -> (inp.read() and 0xFF) + 2
            4 -> 18
            else -> return false
        }
        return readExact(inp, ByteArray(skip))
    }

    private fun readExact(inp: java.io.InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    /** TLS socket to host:port, via carrier SOCKS when given. */
    private fun tlsDial(
        host: String, port: Int, viaEntry: Int, timeoutMs: Int,
    ): SSLSocket {
        val plain = Socket()
        if (viaEntry > 0) {
            plain.connect(InetSocketAddress("127.0.0.1", viaEntry),
                timeoutMs)
            plain.soTimeout = timeoutMs
            if (!socks5Dial(plain, host, port)) {
                plain.close()
                throw IllegalStateException("carrier dial failed")
            }
        } else {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
        }
        plain.soTimeout = timeoutMs
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(plain, host, port, true) as SSLSocket
        tls.soTimeout = timeoutMs
        tls.sslParameters = tls.sslParameters.apply {
            serverNames = listOf(SNIHostName(host))
            endpointIdentificationAlgorithm = "HTTPS"
        }
        tls.startHandshake()
        return tls
    }

    private fun https(
        method: String, host: String, path: String,
        body: String? = null, headers: Map<String, String> = emptyMap(),
        viaEntry: Int = entryPort, timeoutMs: Int = 20_000,
    ): Resp {
        // Carrier first when present (Mozilla refuses IR exits);
        // direct as the second route, never the reverse order
        // for control calls.
        // Fail-closed: with a carrier, never fall back to a
        // direct Iranian-address request to Mozilla.
        val routes = if (viaEntry > 0) listOf(viaEntry)
            else listOf(0)
        var lastError: Throwable? = null
        for (route in routes) {
            try {
                tlsDial(host, 443, route, timeoutMs).use { tls ->
                    val req = StringBuilder()
                        .append("$method $path HTTP/1.1\r\n")
                        .append("Host: $host\r\n")
                        .append("User-Agent: Mozilla/5.0 (Windows NT " +
                            "10.0; Win64; x64; rv:140.0) " +
                            "Gecko/20100101 Firefox/140.0\r\n")
                        .append("Accept: application/json\r\n")
                    headers.forEach { (k, v) ->
                        req.append("$k: $v\r\n") }
                    if (body != null) {
                        req.append("Content-Type: " +
                            "application/json\r\n")
                        req.append("Content-Length: " +
                            "${body.toByteArray(Charsets.UTF_8).size}\r\n")
                    }
                    req.append("Connection: close\r\n\r\n")
                    if (body != null) req.append(body)
                    tls.outputStream.write(
                        req.toString().toByteArray(Charsets.UTF_8))
                    tls.outputStream.flush()
                    val raw = tls.inputStream.readBytes()
                    val headEnd = indexOfHeaderEnd(raw)
                    val headText = if (headEnd >= 0)
                        String(raw, 0, headEnd, Charsets.US_ASCII)
                        else ""
                    val status = headText.lineSequence().firstOrNull()
                        ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
                    val hdrs = mutableMapOf<String, String>()
                    headText.lineSequence().drop(1).forEach { line ->
                        val i = line.indexOf(':')
                        if (i > 0) hdrs[line.substring(0, i)
                            .trim().lowercase()] =
                            line.substring(i + 1).trim()
                    }
                    var bodyBytes = if (headEnd >= 0)
                        raw.copyOfRange(headEnd + 4, raw.size)
                        else ByteArray(0)
                    if (hdrs["transfer-encoding"]
                            ?.contains("chunked") == true)
                        bodyBytes = dechunk(bodyBytes)
                    return Resp(status, hdrs,
                        bodyBytes.toString(Charsets.UTF_8))
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("https failed")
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

    private fun dechunk(raw: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pos < raw.size) {
            var eol = -1; var i = pos
            while (i + 1 < raw.size) {
                if (raw[i] == '\r'.code.toByte() &&
                    raw[i + 1] == '\n'.code.toByte()) { eol = i; break }
                i++
            }
            if (eol < 0) break
            val size = String(raw, pos, eol - pos, Charsets.US_ASCII)
                .trim().substringBefore(";").toIntOrNull(16) ?: break
            if (size <= 0) break
            val start = eol + 2
            val end = minOf(start + size, raw.size)
            if (end <= start) break
            out.write(raw, start, end - start)
            pos = end
            if (pos + 1 < raw.size &&
                raw[pos] == '\r'.code.toByte() &&
                raw[pos + 1] == '\n'.code.toByte()) pos += 2
        }
        return out.toByteArray()
    }

    // ---------- session -> token -> pass ----------

    /** True when Mozilla says this session is verified. */
    fun sessionVerified(): Boolean {
        val session = SecretStore.get("firefox_session")
        if (session.isBlank()) return false
        return try {
            val path = "/v1/session/status"
            val resp = https("GET", FXA_HOST, path, null,
                mapOf("Authorization" to hawkHeader(
                    "GET", FXA_HOST, path, null, session)))
            if (resp.status !in 200..299) return false
            val json = JSONObject(resp.body)
            val details = json.optJSONObject("details")
            json.optString("state") == "verified" &&
                (details == null ||
                    details.optBoolean("accountEmailVerified", true)) &&
                (details == null || details.optBoolean(
                    "sessionVerificationMeetsMinimumAAL", true))
        } catch (_: Throwable) { false }
    }

    private fun mintAccessToken(): String {
        val cached = SecretStore.get("firefox_vpn_token")
        val cachedExp = Prefs.long("firefox_vpn_token_exp", 0L)
        if (cached.isNotBlank() &&
            cachedExp > System.currentTimeMillis() + 300_000L) {
            LogStore.net("Firefox: توکن VPN ذخیره‌شده هنوز معتبر است")
            return cached
        }
        val session = SecretStore.get("firefox_session")
        if (session.isBlank())
            throw IllegalStateException("نشست موزیلا نیست")
        val path = "/v1/oauth/token"
        val body = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("grant_type", "fxa-credentials")
            .put("scope",
                "profile https://identity.mozilla.com/apps/vpn")
            .put("ttl", 86400)
            .toString()
        val resp = https("POST", FXA_HOST, path, body,
            mapOf("Authorization" to hawkHeader(
                "POST", FXA_HOST, path, body, session)))
        val json = try { JSONObject(resp.body) }
            catch (_: Throwable) { JSONObject() }
        val token = json.optString("access_token", "")
        if (resp.status !in 200..299 || token.isBlank()) {
            val errno = json.optInt("errno", 0)
            if (errno == 110) {
                SecretStore.put("firefox_session", "")
                throw IllegalStateException(
                    "نشست موزیلا تمام شده؛ دوباره با دکمهٔ " +
                        "«کپچا / بررسی موزیلا» وارد شو.")
            }
            throw IllegalStateException(
                "توکن VPN موزیلا داده نشد (HTTP ${resp.status})")
        }
        val expiresIn = json.optLong("expires_in", 86400L)
        SecretStore.put("firefox_vpn_token", token)
        Prefs.setLong("firefox_vpn_token_exp",
            System.currentTimeMillis() + expiresIn * 1000L)
        LogStore.net("Firefox: توکن VPN یک‌روزه از موزیلا گرفته شد")
        return token
    }

    private fun saveUsage(headers: Map<String, String>) {
        try {
            if (headers["x-quota-unlimited"] == "true") {
                Prefs.setLong("firefox_quota_remaining", -2L)
                return
            }
            val remaining = headers["x-quota-remaining"]
                ?.toLongOrNull()
            val limit = headers["x-quota-limit"]?.toLongOrNull()
            if (remaining != null) {
                Prefs.setLong("firefox_quota_remaining", remaining)
                if (limit != null)
                    Prefs.setLong("firefox_quota_limit", limit)
                LogStore.net("Firefox: حجم ماندهٔ این ماه: " +
                    "${"%.1f".format(java.util.Locale.US,
                        remaining / 1e9)} GB")
            }
        } catch (_: Throwable) {}
    }

    /** Fresh Guardian proxy pass (JWT, ~10 min) + usage. */
    private fun fetchPass() {
        val resp = https("GET", GUARDIAN_HOST, "/api/v1/fpn/token",
            null, mapOf("Authorization" to "Bearer $accessToken"))
        saveUsage(resp.headers)
        if (resp.status == 403) {
            Prefs.setBool("firefox_needs_activation", true)
            throw IllegalStateException(
                "حساب موزیلا تازه است و VPN رویش فعال نشده " +
                    "(403). راه فعال‌سازی در تنظیمات فایرفاکس " +
                    "نوشته شده؛ انجامش بده و دوباره وصل شو.")
        }
        if (resp.status == 429)
            throw IllegalStateException(
                "حجم ماهانهٔ فایرفاکس تمام شده (429).")
        if (resp.status == 451)
            throw IllegalStateException(
                "موزیلا این آی‌پی را قبول نمی‌کند (451)؛ " +
                    "تونل ورود خارجی لازم است.")
        val token = try {
            JSONObject(resp.body).optString("token", "")
        } catch (_: Throwable) { "" }
        if (resp.status !in 200..299 || token.isBlank())
            throw IllegalStateException(
                "مجوز اتصال موزیلا داده نشد (HTTP ${resp.status})")
        Prefs.setBool("firefox_needs_activation", false)
        // Lifetime from the JWT itself, counted from now so a
        // skewed phone clock cannot keep a dead pass.
        var lifeSec = 600L
        try {
            val payload = token.split(".").getOrNull(1) ?: ""
            val padded = payload +
                "=".repeat((4 - payload.length % 4) % 4)
            val claims = JSONObject(String(
                android.util.Base64.decode(padded,
                    android.util.Base64.URL_SAFE),
                Charsets.UTF_8))
            val nbf = claims.optLong("nbf", 0L)
            val exp = claims.optLong("exp", 0L)
            if (exp > nbf) lifeSec = exp - nbf
        } catch (_: Throwable) {}
        passToken = token
        passExpiresAt = System.currentTimeMillis() + lifeSec * 1000L
        LogStore.net("Firefox: مجوز اتصال موزیلا گرفته شد")
    }

    private fun ensurePass() {
        if (passToken.isBlank() ||
            System.currentTimeMillis() > passExpiresAt - 90_000L)
            fetchPass()
    }

    // ---------- official server list (cached) ----------

    private data class FfServer(val host: String, val port: Int)

    private fun serverList(ctx: Context): JSONObject {
        val cache = File(ctx.filesDir, "firefox-servers.json")
        try {
            val resp = https("GET", SETTINGS_HOST,
                "/v1/buckets/main/collections/" +
                    "vpn-serverlist/records")
            if (resp.status in 200..299 &&
                resp.body.contains("\"data\"")) {
                cache.writeText(resp.body)
                LogStore.net("Firefox: فهرست رسمی سرورهای " +
                    "موزیلا گرفته شد")
                return JSONObject(resp.body)
            }
        } catch (t: Throwable) {
            LogStore.net("Firefox: فهرست سرور مستقیم نیامد " +
                "(${t.javaClass.simpleName})؛ نسخهٔ ذخیره‌شده " +
                "امتحان می‌شود")
        }
        if (cache.isFile) {
            LogStore.net("Firefox: فهرست سرور ذخیره‌شده استفاده شد")
            return JSONObject(cache.readText())
        }
        throw IllegalStateException(
            "فهرست سرورهای موزیلا نیامد و نسخهٔ ذخیره‌شده هم نیست")
    }

    private fun pickServer(ctx: Context, country: String): FfServer {
        val data = serverList(ctx).optJSONArray("data")
            ?: throw IllegalStateException("فهرست سرور موزیلا خالی است")
        var recommended: FfServer? = null
        val wanted = country.trim().uppercase()
        for (i in 0 until data.length()) {
            val rec = data.optJSONObject(i) ?: continue
            val code = rec.optString("code", "").uppercase()
            val servers = mutableListOf<FfServer>()
            val cities = rec.optJSONArray("cities")
            if (cities != null) for (c in 0 until cities.length()) {
                val list = cities.optJSONObject(c)
                    ?.optJSONArray("servers") ?: continue
                for (s in 0 until list.length()) {
                    val srv = list.optJSONObject(s) ?: continue
                    if (srv.optBoolean("quarantined", false)) continue
                    val host = srv.optString("hostname", "")
                    if (host.isNotBlank())
                        servers += FfServer(host,
                            srv.optInt("port", 443))
                }
            }
            if (servers.isEmpty()) continue
            if (code == "REC" && recommended == null)
                recommended = servers.first()
            if (wanted.isNotBlank() && code == wanted) {
                val pick = servers.random()
                LogStore.net("Firefox: سرور کشور $wanted " +
                    "از فهرست رسمی موزیلا انتخاب شد")
                return pick
            }
        }
        if (wanted.isNotBlank())
            throw IllegalStateException(
                "موزیلا در کشور $wanted سرور VPN ندارد؛ " +
                    "کشور دیگری انتخاب کن یا خودکار بگذار.")
        return recommended ?: FfServer("p.m1.fastly-masque.net", 2499)
    }

    // ---------- local SOCKS5 -> TLS CONNECT ----------

    private fun dialProxy(): SSLSocket {
        // Direct first (the browser dials Fastly directly),
        // carrier second when the direct route is filtered.
        val routes = if (entryPort > 0) listOf(0, entryPort)
            else listOf(0)
        var last: Throwable? = null
        for (route in routes) {
            try {
                return tlsDial(proxyHost, proxyPort, route, 12_000)
            } catch (t: Throwable) { last = t }
        }
        throw last ?: IllegalStateException("proxy dial failed")
    }

    private fun connectThroughProxy(
        targetHost: String, targetPort: Int,
    ): SSLSocket {
        var refreshed = false
        while (true) {
            ensurePass()
            val tls = dialProxy()
            val hostHeader = if (targetHost.contains(":"))
                "[$targetHost]" else targetHost
            val req = "CONNECT $hostHeader:$targetPort HTTP/1.1\r\n" +
                "Host: $hostHeader:$targetPort\r\n" +
                "Proxy-Authorization: Bearer $passToken\r\n\r\n"
            tls.outputStream.write(req.toByteArray(Charsets.US_ASCII))
            tls.outputStream.flush()
            // Read response head byte-wise so tunnel bytes that
            // arrive in the same packet are not swallowed.
            val head = StringBuilder()
            val inp = tls.inputStream
            var state = 0
            while (state < 4) {
                val b = inp.read()
                if (b < 0) break
                head.append(b.toChar())
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> 4
                    else -> 0
                }
                if (head.length > 8192) break
            }
            val status = head.toString().lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            if (status in 200..299) return tls
            try { tls.close() } catch (_: Throwable) {}
            if (status == 401 && !refreshed) {
                // Pass refused/expired on the server's clock:
                // one fresh pass, one retry.
                refreshed = true
                passToken = ""; passExpiresAt = 0L
                continue
            }
            throw IllegalStateException(
                "سرور موزیلا اتصال را قبول نکرد (HTTP $status)")
        }
    }

    private fun relay(a: Socket, b: Socket) {
        val t = Thread {
            try {
                val buf = ByteArray(16384)
                while (true) {
                    val n = a.inputStream.read(buf)
                    if (n < 0) break
                    b.outputStream.write(buf, 0, n)
                    b.outputStream.flush()
                }
            } catch (_: Throwable) {}
            try { b.shutdownOutput() } catch (_: Throwable) {}
        }.apply { isDaemon = true }
        t.start()
        try {
            val buf = ByteArray(16384)
            while (true) {
                val n = b.inputStream.read(buf)
                if (n < 0) break
                a.outputStream.write(buf, 0, n)
                a.outputStream.flush()
            }
        } catch (_: Throwable) {}
        try { a.shutdownOutput() } catch (_: Throwable) {}
        try { a.close() } catch (_: Throwable) {}
        try { b.close() } catch (_: Throwable) {}
    }

    private fun handleSocks(client: Socket) {
        try {
            client.soTimeout = 30_000
            val inp = client.inputStream
            val out = client.outputStream
            val greet = ByteArray(2)
            if (!readExact(inp, greet) || greet[0].toInt() != 5) {
                client.close(); return
            }
            val methods = ByteArray(greet[1].toInt() and 0xFF)
            if (!readExact(inp, methods)) { client.close(); return }
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = ByteArray(4)
            if (!readExact(inp, head) || head[0].toInt() != 5) {
                client.close(); return
            }
            val cmd = head[1].toInt()
            val host: String = when (head[3].toInt()) {
                1 -> {
                    val ip = ByteArray(4)
                    if (!readExact(inp, ip)) { client.close(); return }
                    ip.joinToString(".") { (it.toInt() and 0xFF).toString() }
                }
                3 -> {
                    val len = inp.read()
                    if (len <= 0) { client.close(); return }
                    val hb = ByteArray(len)
                    if (!readExact(inp, hb)) { client.close(); return }
                    String(hb, Charsets.US_ASCII)
                }
                4 -> {
                    val ip = ByteArray(16)
                    if (!readExact(inp, ip)) { client.close(); return }
                    java.net.InetAddress.getByAddress(ip).hostAddress
                        ?: "::"
                }
                else -> {
                    out.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0))
                    out.flush(); client.close(); return
                }
            }
            val portBytes = ByteArray(2)
            if (!readExact(inp, portBytes)) { client.close(); return }
            val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            if (cmd != 1) {
                // UDP ASSOCIATE: this path carries TCP; app DNS
                // rides DNS-over-TCP (hev udp:tcp), proven in
                // the shared proof. Refuse honestly, never fake.
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0))
                out.flush(); client.close(); return
            }
            val upstream = try {
                connectThroughProxy(host, targetPort)
            } catch (t: Throwable) {
                LogStore.error("NET", "Firefox: اتصال از سرور " +
                    "موزیلا نشد (${t.message})")
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                out.flush(); client.close(); return
            }
            client.soTimeout = 0
            upstream.soTimeout = 0
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                (SOCKS_PORT shr 8).toByte(), SOCKS_PORT.toByte()))
            out.flush()
            relay(client, upstream)
        } catch (_: Throwable) {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Start the browser-style path: token -> pass -> server ->
     * local SOCKS. Throws with a Persian reason on any stage;
     * the caller may fall back to the old core path.
     */
    fun start(ctx: Context, entry: Int, country: String) {
        stop()
        entryPort = entry
        accessToken = mintAccessToken()
        fetchPass()
        val server = pickServer(ctx, country)
        proxyHost = server.host
        proxyPort = server.port
        // Prove the proxy really accepts a CONNECT before the
        // tunnel is declared up (light endpoint, real traffic).
        connectThroughProxy("www.gstatic.com", 443).use { tls ->
            tls.soTimeout = 15_000
            tls.outputStream.write(
                ("GET /generate_204 HTTP/1.1\r\n" +
                    "Host: www.gstatic.com\r\n" +
                    "Connection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII))
            tls.outputStream.flush()
            val buf = ByteArray(256)
            val n = tls.inputStream.read(buf)
            val head = if (n > 0) String(buf, 0, n,
                Charsets.US_ASCII) else ""
            val status = head.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            if (status != 204 && status !in 200..399)
                throw IllegalStateException(
                    "سرور موزیلا ترافیک رد نکرد (HTTP $status)")
            LogStore.net("Firefox: سرور موزیلا ترافیک واقعی " +
                "رد کرد (تست سبک $status)")
        }
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("127.0.0.1", SOCKS_PORT))
        serverSocket = ss
        running = true
        Thread {
            while (running) {
                try {
                    val client = ss.accept()
                    Thread { handleSocks(client) }
                        .apply { isDaemon = true }.start()
                } catch (_: Throwable) {
                    if (running) Thread.sleep(200)
                }
            }
        }.apply { isDaemon = true }.start()
        // Pass keeper: rotate before expiry while connected.
        Thread {
            while (running) {
                Thread.sleep(60_000)
                if (!running) break
                try { ensurePass() } catch (t: Throwable) {
                    LogStore.error("NET", "Firefox: تازه‌کردن " +
                        "مجوز اتصال نشد (${t.message})")
                }
            }
        }.apply { isDaemon = true }.start()
        LogStore.net("Firefox: پروکسی موزیلا آماده است " +
            "(روش مرورگر، بدون هستهٔ جدا)")
    }
}
