package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Opera + VeePN free protocols.
 *
 * Mechanism learned from Bridge-app (m4hdisa/Bridge-app, GPL-3.0,
 * native/free/opera.go + veepn.go) and the projects it credits
 * (opera-proxy MIT, VPeeN MIT) — reimplemented here in our own
 * Kotlin; no code copied. Both are unofficial use of the free
 * browser-extension/browser VPN networks: no account, no card, a
 * guest identity is created automatically and kept encrypted
 * (SecretStore), and the service may close this path at any time.
 * Credentials/tokens are never logged.
 *
 * v6.13.11 (akma's phone, MCI): direct entry failed — filtered DNS
 * answered api2.sec-tunnel.com with a fake 10.10.x.x address and
 * VeePN's nl servers never answered. Entry is now layered:
 *  1. real IPs from DoH (queried by IP, so filtered DNS cannot
 *     poison it), fake/private answers rejected;
 *  2. TLS with real SNI, then no SNI, then a clean SNI;
 *  3. ALL free locations/regions are tried, not one;
 *  4. if direct entry is still blocked, the caller starts a
 *     proven WARP entry (WireGuard/MASQUE) and every API call and
 *     proxy probe goes through that entry tunnel (socksPort > 0),
 *     and sing-box detours the exit proxy through the entry.
 * Both networks hand out HTTPS (CONNECT) proxies with basic auth,
 * run by the bundled sing-box http outbound; the caller proves
 * real traffic + measured exit country before saying connected.
 */
data class FreeProxyServer(
    val host: String, val port: Int, val sni: String,
    val user: String, val pass: String, val region: String,
)

object FreeProxy {
    private val rng = SecureRandom()

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes); rng.nextBytes(b)
        return b.joinToString("") { "%02X".format(it) }
    }

    private fun sha1Upper(s: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    // ---------------- transport: DoH + real IP + SOCKS entry ----
    private class HttpResult(
        val code: Int,
        val headers: Map<String, List<String>>,
        val body: String,
    )

    /** DoH answers with timestamp; entries expire after
     *  [DOH_TTL_MS] and the whole cache is cleared on a network
     *  change (see [onNetworkChanged] / [noteNetworkKey]). */
    private val dohCache =
        ConcurrentHashMap<String, Pair<Long, List<String>>>()
    private const val DOH_TTL_MS = 10L * 60_000

    @Volatile private var lastNetworkKey: String = ""

    /** Call from the service network watcher when the default
     *  network changes: stale DoH answers and fast-proxy ranks
     *  from the old network must not steer the new one. */
    fun onNetworkChanged() {
        dohCache.clear()
        proxyRankCache.clear()
    }

    /** Record the caller's network key (wifi/cell/...); a change
     *  clears the DoH + proxy-rank caches. Callers that pass no
     *  key keep the old behaviour. */
    fun noteNetworkKey(networkKey: String) {
        if (networkKey.isBlank()) return
        if (lastNetworkKey.isNotBlank() &&
            lastNetworkKey != networkKey) onNetworkChanged()
        lastNetworkKey = networkKey
    }

    // Last carrier that really worked, per method. The carrier
    // LOOP lives in KurdVpnService, not here: the service should
    // order its carriers with [carriersInOrder] and call
    // [rememberCarrier] after a proven connect, so the last
    // working carrier is tried first next time.
    fun rememberCarrier(methodId: String, carrier: String) {
        if (methodId.isNotBlank() && carrier.isNotBlank())
            Prefs.setStr("freeproxy_last_carrier_$methodId", carrier)
    }

    fun lastCarrier(methodId: String): String =
        Prefs.str("freeproxy_last_carrier_$methodId", "")

    /** [carriers] with the last proven one first (when present). */
    fun carriersInOrder(
        methodId: String, carriers: List<String>,
    ): List<String> {
        val last = lastCarrier(methodId)
        return if (last in carriers)
            (listOf(last) + carriers).distinct() else carriers
    }

    /** Identity + rank of a proven-fast proxy. Credentials are
     *  deliberately NOT cached: Opera/VeePN rotate them on each
     *  fetch, so the cache only re-orders the fresh server list
     *  and fresh credentials are always used. */
    private data class ProxyRank(
        val host: String, val port: Int, val region: String,
        val rankMs: Long, val at: Long,
    )
    private class ProxyRankEntry(
        val at: Long, val ranks: List<ProxyRank>,
    )
    private val proxyRankCache =
        ConcurrentHashMap<String, ProxyRankEntry>()
    private const val PROXY_CACHE_TTL_MS = 15L * 60_000

    private fun proxyCacheKey(
        label: String, networkKey: String, socksPort: Int,
    ): String = label + "|" +
        networkKey.ifBlank { lastNetworkKey } + "|" +
        if (socksPort > 0) "entry" else "direct"

    /** Filtered DNS on his network answers blocked names with
     *  10.10.x.x; any private/reserved answer is fake here. */
    private fun isFakeIp(ip: String): Boolean {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return true
        return p[0] == 10 || p[0] == 127 || p[0] == 0 ||
            (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 192 && p[1] == 168) ||
            (p[0] == 169 && p[1] == 254) ||
            (p[0] == 100 && p[1] in 64..127) ||
            p[0] >= 224
    }

    private fun isIpLiteral(host: String): Boolean =
        host.split(".").let { it.size == 4 &&
            it.all { s -> s.toIntOrNull() in 0..255 } }

    /** DoH by IP (dns.google / cloudflare-dns / alidns), so the
     *  filtered local resolver never gets a say. */
    private fun dohResolve(host: String): List<String> {
        dohCache[host]?.let { (at, ips) ->
            if (System.currentTimeMillis() - at < DOH_TTL_MS)
                return ips
            dohCache.remove(host)
        }
        val endpoints = listOf(
            Triple("8.8.8.8", "dns.google",
                "/resolve?name=$host&type=A"),
            Triple("1.1.1.1", "cloudflare-dns.com",
                "/dns-query?name=$host&type=A"),
            Triple("223.5.5.5", "dns.alidns.com",
                "/resolve?name=$host&type=A"),
        )
        for ((ip, sni, path) in endpoints) {
            try {
                val r = httpsRaw(ip, 443, sni, true, 0, "GET", path,
                    mapOf("Accept" to "application/dns-json"), null,
                    connectMs = 4_000, readMs = 5_000)
                if (r.code !in 200..299) continue
                val answers = JSONObject(r.body)
                    .optJSONArray("Answer") ?: continue
                val ips = mutableListOf<String>()
                for (i in 0 until answers.length()) {
                    val a = answers.optJSONObject(i) ?: continue
                    if (a.optInt("type") == 1) {
                        val data = a.optString("data")
                        if (isIpLiteral(data) && !isFakeIp(data))
                            ips += data
                    }
                }
                if (ips.isNotEmpty()) {
                    val out = ips.distinct()
                    dohCache[host] =
                        System.currentTimeMillis() to out
                    return out
                }
            } catch (_: Exception) { }
        }
        return emptyList()
    }

    /** Real addresses for a name: DoH first, system DNS only as
     *  fallback and only when its answer is not a fake private IP. */
    private fun resolveReal(host: String): List<String> {
        if (isIpLiteral(host)) return listOf(host)
        val doh = dohResolve(host)
        if (doh.isNotEmpty()) return doh
        return try {
            InetAddress.getAllByName(host)
                .mapNotNull { it.hostAddress }
                .filter { isIpLiteral(it) && !isFakeIp(it) }
                .distinct()
        } catch (_: Exception) { emptyList() }
    }

    private fun socksConnect(
        socksPort: Int, host: String, port: Int, timeoutMs: Int,
    ): Socket {
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
        s.soTimeout = timeoutMs
        val out = s.outputStream
        val input = s.inputStream
        out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
        val hello = ByteArray(2)
        readFully(input, hello)
        if (hello[0].toInt() != 0x05 || hello[1].toInt() != 0x00)
            throw IllegalStateException("تونل ورود جواب نداد")
        val req = ByteArrayOutputStream()
        req.write(byteArrayOf(0x05, 0x01, 0x00))
        if (isIpLiteral(host)) {
            req.write(0x01)
            host.split(".").forEach { req.write(it.toInt()) }
        } else {
            val name = host.toByteArray(Charsets.UTF_8)
            req.write(0x03); req.write(name.size); req.write(name)
        }
        req.write(port shr 8); req.write(port and 0xFF)
        out.write(req.toByteArray()); out.flush()
        val head = ByteArray(4)
        readFully(input, head)
        if (head[1].toInt() != 0x00)
            throw IllegalStateException(
                "از داخل تونل ورود به سرور نرسید (کد ${head[1].toInt()})")
        val skip = when (head[3].toInt()) {
            0x01 -> 4
            0x03 -> { val n = input.read(); if (n < 0)
                throw IllegalStateException("پاسخ تونل ورود ناقص بود"); n }
            0x04 -> 16
            else -> throw IllegalStateException("پاسخ تونل ورود خراب بود")
        }
        readFully(input, ByteArray(skip + 2))
        return s
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IllegalStateException("اتصال وسط راه قطع شد")
            off += n
        }
    }

    /** Opera/VeePN guest path only: their proxy certificates do
     *  not verify against the dialed name, so this path keeps a
     *  trust-all factory WITH a loud warning in the log. Every
     *  other TLS in the app verifies normally. */
    private fun trustAllFactory(): javax.net.ssl.SSLSocketFactory {
        LogStore.error("TLS",
            "هشدار: این مسیر (اپرا/VeePN مهمان) گواهی سرور را " +
                "بررسی نمی‌کند؛ برای کار حساس از این پروتکل استفاده نکن.")
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(
                c: Array<java.security.cert.X509Certificate>, a: String) {}
            override fun checkServerTrusted(
                c: Array<java.security.cert.X509Certificate>, a: String) {}
            override fun getAcceptedIssuers() =
                emptyArray<java.security.cert.X509Certificate>()
        })
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustAll, rng)
        return ctx.socketFactory
    }

    /** TLS socket to host:port. socksPort > 0 dials through the
     *  proven entry tunnel; direct dials a DoH real IP. sni "" =
     *  no SNI (filtered-name bypass for guest sign-in only). */
    private fun openTls(
        host: String, port: Int, sni: String, verify: Boolean,
        socksPort: Int, connectMs: Int = 6_000,
    ): SSLSocket {
        val raw: Socket = if (socksPort > 0) {
            socksConnect(socksPort, host, port, connectMs + 4_000)
        } else {
            val ips = resolveReal(host)
            if (ips.isEmpty()) throw IllegalStateException(
                "آدرس واقعی $host پیدا نشد (DNS فیلتر شده است)")
            var last: Exception? = null
            var connected: Socket? = null
            for (ip in ips.take(4)) {
                try {
                    val s = Socket()
                    s.connect(InetSocketAddress(ip, port), connectMs)
                    connected = s; break
                } catch (e: Exception) { last = e }
            }
            connected ?: throw (last
                ?: IllegalStateException("به $host وصل نشد"))
        }
        raw.soTimeout = 12_000
        val factory = if (verify)
            SSLContext.getDefault().socketFactory
            else trustAllFactory()
        val peerHost = if (verify && sni.isNotBlank()) sni else host
        val ssl = factory.createSocket(raw, peerHost, port, true)
            as SSLSocket
        ssl.sslParameters = ssl.sslParameters.apply {
            serverNames = if (sni.isEmpty()) emptyList<SNIHostName>()
                else listOf(SNIHostName(sni))
            if (verify && sni.isNotEmpty())
                endpointIdentificationAlgorithm = "HTTPS"
        }
        ssl.startHandshake()
        return ssl
    }

    private fun readHttp(input: BufferedInputStream): HttpResult {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) break
            head.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (head.size() > 65_536) break
        }
        val headText = head.toString(Charsets.UTF_8.name())
        val lines = headText.split("\r\n")
        val code = lines.firstOrNull()
            ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
        val headers = mutableMapOf<String, MutableList<String>>()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i > 0) headers.getOrPut(
                line.substring(0, i).trim().lowercase()
            ) { mutableListOf() } += line.substring(i + 1).trim()
        }
        val body = ByteArrayOutputStream()
        val chunked = headers["transfer-encoding"]
            ?.any { it.contains("chunked", true) } == true
        if (chunked) {
            while (true) {
                var sizeLine = ""
                while (!sizeLine.endsWith("\r\n")) {
                    val b = input.read()
                    if (b < 0) break
                    sizeLine += b.toChar()
                    if (sizeLine.length > 32) break
                }
                val size = sizeLine.trim().substringBefore(";")
                    .toIntOrNull(16) ?: 0
                if (size <= 0) {
                    // trailer lines until empty line (best effort)
                    break
                }
                val chunk = ByteArray(size)
                readFully(input, chunk)
                body.write(chunk)
                readFully(input, ByteArray(2)) // CRLF
                if (body.size() > 4_000_000) break
            }
        } else {
            val len = headers["content-length"]
                ?.firstOrNull()?.toIntOrNull() ?: -1
            if (len >= 0) {
                val buf = ByteArray(minOf(len, 4_000_000))
                var off = 0
                while (off < buf.size) {
                    val n = input.read(buf, off, buf.size - off)
                    if (n < 0) break
                    off += n
                }
                body.write(buf, 0, off)
            } else {
                val buf = ByteArray(16_384)
                while (body.size() <= 4_000_000) {
                    val n = input.read(buf)
                    if (n < 0) break
                    body.write(buf, 0, n)
                }
            }
        }
        return HttpResult(code, headers,
            body.toString(Charsets.UTF_8.name()))
    }

    /** One HTTPS request over openTls. host may be an IP (DoH
     *  endpoints) — then sni carries the real name. */
    private fun httpsRaw(
        host: String, port: Int, sni: String, verify: Boolean,
        socksPort: Int, method: String, path: String,
        headers: Map<String, String>, body: String?,
        connectMs: Int = 6_000, readMs: Int = 12_000,
    ): HttpResult {
        val ssl = openTls(host, port, sni, verify, socksPort, connectMs)
        try {
            ssl.soTimeout = readMs
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\n")
            sb.append("Host: ${if (sni.isNotEmpty()) sni else host}\r\n")
            sb.append("Connection: close\r\n")
            for ((k, v) in headers) sb.append("$k: $v\r\n")
            val bodyBytes = body?.toByteArray(Charsets.UTF_8)
            if (bodyBytes != null)
                sb.append("Content-Length: ${bodyBytes.size}\r\n")
            sb.append("\r\n")
            ssl.outputStream.write(sb.toString().toByteArray())
            if (bodyBytes != null) ssl.outputStream.write(bodyBytes)
            ssl.outputStream.flush()
            return readHttp(BufferedInputStream(ssl.inputStream))
        } finally {
            try { ssl.close() } catch (_: Exception) { }
        }
    }

    // ---------------- Opera (SurfEasy sec-tunnel) ----------------
    // Same public client identity every Opera browser ships with;
    // not a person's credential.
    private const val OPERA_HOST = "api2.sec-tunnel.com"
    private const val OPERA_CLIENT = "se0316"
    private const val OPERA_KEY =
        "SILrMEPBmJuhomxWkfm3JalqHX2Eheg1YhlEZiMh8II"
    private const val OPERA_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36 OPR/114.0.0.0"

    private class OperaGuest(
        var email: String = "", var password: String = "",
        var hash: String = "", var deviceId: String = "",
        var devicePassword: String = "",
    ) {
        fun save() = SecretStore.put("opera_guest",
            listOf(email, password, hash, deviceId, devicePassword)
                .joinToString("|"))
        companion object {
            fun load(): OperaGuest {
                val p = SecretStore.get("opera_guest").split("|")
                return if (p.size == 5) OperaGuest(p[0], p[1], p[2], p[3], p[4])
                else OperaGuest()
            }
        }
    }

    private class ApiRefused(msg: String) : Exception(msg)

    /** One Opera API call: form POST + HTTP Digest + cookies.
     *  Direct: real SNI on a DoH IP, then no SNI, then clean SNI.
     *  Through the entry tunnel: real SNI, verified. */
    private fun operaCall(
        cookies: MutableMap<String, String>, method: String,
        params: Map<String, String>, socksPort: Int,
    ): JSONObject {
        val modes = if (socksPort > 0) listOf(OPERA_HOST to true)
            else listOf(OPERA_HOST to true, "" to false,
                "www.google.com" to false)
        var lastErr: Exception? = null
        for ((index, mode) in modes.withIndex()) {
            try {
                return operaCallOnce(cookies, method, params,
                    mode.first, mode.second, socksPort)
            } catch (e: ApiRefused) {
                throw e
            } catch (e: Exception) {
                lastErr = e
                if (index < modes.size - 1) LogStore.net(
                    "اپرا: ورود مستقیم جواب نداد؛ راه بعدی امتحان می‌شود")
            }
        }
        throw lastErr ?: IllegalStateException("اپرا: ورود انجام نشد")
    }

    private fun operaCallOnce(
        cookies: MutableMap<String, String>, method: String,
        params: Map<String, String>, sni: String, verify: Boolean,
        socksPort: Int,
    ): JSONObject {
        val body = params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" +
                URLEncoder.encode(it.value, "UTF-8")
        }
        var auth = ""
        repeat(2) {
            val headers = mutableMapOf(
                "SE-Client-Version" to "Stable 114.0.5282.21",
                "SE-Operating-System" to "Windows",
                "User-Agent" to OPERA_UA,
                "Content-Type" to "application/x-www-form-urlencoded",
                "Accept" to "application/json",
            )
            if (auth.isNotEmpty()) headers["Authorization"] = auth
            if (cookies.isNotEmpty()) headers["Cookie"] =
                cookies.entries.joinToString("; ") {
                    "${it.key}=${it.value}" }
            val r = httpsRaw(OPERA_HOST, 443, sni, verify, socksPort,
                "POST", "/v4/$method", headers, body)
            r.headers["set-cookie"]?.forEach { h ->
                val pair = h.substringBefore(";")
                val eq = pair.indexOf('=')
                if (eq > 0) cookies[pair.substring(0, eq).trim()] =
                    pair.substring(eq + 1).trim()
            }
            if (r.code == 401 && auth.isEmpty()) {
                val challenge = r.headers["www-authenticate"]
                    ?.firstOrNull()
                    ?: throw IllegalStateException("اپرا: چالش ورود نیامد")
                auth = digestAnswer(challenge, "POST", "/v4/$method")
                return@repeat
            }
            if (r.code !in 200..299)
                throw IllegalStateException(
                    "اپرا: سرور ورود HTTP ${r.code} داد")
            val answer = JSONObject(r.body)
            val status = answer.optJSONObject("return_code")
            if (status != null) {
                val keys = status.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k != "0") throw ApiRefused(
                        "اپرا: ${status.optString(k)} ($k)")
                }
            }
            return answer.optJSONObject("data") ?: JSONObject()
        }
        throw IllegalStateException("اپرا: ورود انجام نشد")
    }

    /** RFC 2617 digest answer, MD5, qop=auth or plain. */
    private fun digestAnswer(
        challenge: String, method: String, uri: String,
    ): String {
        val fields = Regex("""(\w+)=(?:"([^"]*)"|([^,\s]+))""")
            .findAll(challenge).associate {
                it.groupValues[1].lowercase() to
                    (it.groupValues[2] + it.groupValues[3])
            }
        val realm = fields["realm"].orEmpty()
        val nonce = fields["nonce"].orEmpty()
        val ha1 = md5Hex("$OPERA_CLIENT:$realm:$OPERA_KEY")
        val ha2 = md5Hex("$method:$uri")
        val head = StringBuilder(
            "Digest username=\"$OPERA_CLIENT\", realm=\"$realm\", " +
                "nonce=\"$nonce\", uri=\"$uri\"")
        if (fields["qop"]?.contains("auth") == true) {
            val cnonce = randomHex(8).lowercase()
            val resp = md5Hex(
                "$ha1:$nonce:00000001:$cnonce:auth:$ha2")
            head.append(", qop=auth, nc=00000001, " +
                "cnonce=\"$cnonce\", response=\"$resp\"")
        } else {
            head.append(", response=\"${md5Hex("$ha1:$nonce:$ha2")}\"")
        }
        fields["opaque"]?.takeIf { it.isNotEmpty() }?.let {
            head.append(", opaque=\"$it\"")
        }
        return head.toString()
    }

    private fun operaLogin(
        cookies: MutableMap<String, String>, guest: OperaGuest,
        socksPort: Int,
    ) {
        if (guest.deviceId.isNotEmpty()) {
            try {
                operaCall(cookies, "subscriber_login", mapOf(
                    "login" to guest.email,
                    "password" to guest.password,
                    "client_type" to OPERA_CLIENT), socksPort)
                val renewed = operaCall(cookies,
                    "device_generate_password",
                    mapOf("device_id" to guest.deviceId), socksPort)
                guest.devicePassword =
                    renewed.optString("device_password")
                guest.save()
                LogStore.net("اپرا: ورود مهمان قبلی تازه شد")
                return
            } catch (e: ApiRefused) {
                LogStore.net("اپرا: مهمان قبلی قبول نشد؛ مهمان تازه ساخته می‌شود")
            }
        }
        val fresh = OperaGuest(hash = guest.hash)
        val raw = ByteArray(32); rng.nextBytes(raw)
        fresh.email = Base64.getEncoder().encodeToString(raw) +
            "@$OPERA_CLIENT.best.vpn"
        fresh.password = sha1Upper(fresh.email)
        if (fresh.hash.isEmpty()) fresh.hash = randomHex(20)
        cookies.clear()
        operaCall(cookies, "register_subscriber", mapOf(
            "email" to fresh.email, "password" to fresh.password),
            socksPort)
        val device = operaCall(cookies, "register_device", mapOf(
            "client_type" to OPERA_CLIENT,
            "device_hash" to fresh.hash,
            "device_name" to "Opera-Browser-Client"), socksPort)
        fresh.deviceId = device.optString("device_id")
        fresh.devicePassword = device.optString("device_password")
        if (fresh.deviceId.isEmpty() || fresh.devicePassword.isEmpty())
            throw IllegalStateException("اپرا: دستگاه مهمان ساخته نشد")
        guest.email = fresh.email; guest.password = fresh.password
        guest.hash = fresh.hash; guest.deviceId = fresh.deviceId
        guest.devicePassword = fresh.devicePassword
        guest.save()
        LogStore.net("اپرا: مهمان رایگان تازه ساخته شد (بدون حساب)")
    }

    /** Opera servers from ALL regions (chosen first), so one dead
     *  region never ends the connect. socksPort > 0 = through the
     *  proven entry tunnel. */
    suspend fun operaServers(
        socksPort: Int = 0, networkKey: String = "",
    ): List<FreeProxyServer> = withContext(Dispatchers.IO) {
        noteNetworkKey(networkKey)
        try {
                operaServersOnce(socksPort)
            } catch (e: Exception) {
                // v6.13.26 (his log): HTTP 401 after digest = the
                // saved guest/session is stale. Throw it away,
                // make a fresh guest and retry ONCE.
                if (e.message?.contains("401") != true) throw e
                LogStore.net("اپرا: ورود مهمان قبلی رد شد (401)؛ " +
                    "مهمان تازه ساخته و دوباره تلاش می‌شود")
                SecretStore.put("opera_guest", "")
                operaServersOnce(socksPort)
            }
        }

    private fun operaServersOnce(socksPort: Int):
        List<FreeProxyServer> {
            val cookies = mutableMapOf<String, String>()
            val guest = OperaGuest.load()
            operaLogin(cookies, guest, socksPort)
            val chosen = Prefs.str("opera_region", "").trim().uppercase()
            val order = (listOf(chosen) + listOf("EU", "AM", "AS"))
                .filter { it in listOf("EU", "AM", "AS") }.distinct()
            val serial = sha1Upper(guest.deviceId)
            val servers = mutableListOf<FreeProxyServer>()
            for (region in order) {
                try {
                    val data = operaCall(cookies, "discover", mapOf(
                        "serial_no" to serial,
                        // The quotes are part of the format.
                        "requested_geo" to "\"$region\""), socksPort)
                    val ips = data.optJSONArray("ips") ?: JSONArray()
                    var added = 0
                    for (i in 0 until ips.length()) {
                        val e = ips.optJSONObject(i) ?: continue
                        val ip = e.optString("ip")
                        if (ip.isBlank()) continue
                        val ports = e.optJSONArray("ports")
                        val portList = mutableListOf<Int>()
                        if (ports != null) for (j in 0 until ports.length())
                            ports.optInt(j, 0).takeIf { it > 0 }
                                ?.let { portList += it }
                        if (portList.isEmpty()) portList += 443
                        for (port in portList.distinct().take(3)) {
                            servers += FreeProxyServer(
                                host = ip, port = port,
                                sni = region.lowercase() +
                                    "0.sec-tunnel.com",
                                user = serial,
                                pass = guest.devicePassword,
                                region = region)
                            added++
                        }
                    }
                    LogStore.net("اپرا: منطقهٔ $region، $added سرور")
                } catch (e: Exception) {
                    LogStore.net("اپرا: منطقهٔ $region جواب نداد " +
                        "(${e.message})")
                }
                if (servers.size >= 40) break
            }
            if (servers.isEmpty()) throw IllegalStateException(
                "اپرا برای این خروجی هیچ سرور رایگانی نداد " +
                    "(No Available Proxies 801)")
            return servers.take(40)
        }

    // ---------------- VeePN (free extension network) ----------------
    private val VEEPN_HOSTS = listOf(
        "antpeak.com", "hibchr.com", "hisball.com", "bitphox.com",
        "freloop.com", "tronlit.com", "tronyza.com")
    private const val VEEPN_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val VEEPN_TOKEN_LIFE_MS = 7L * 24 * 3600_000

    private class VeepnGuest(
        var device: String = "", var token: String = "",
        var tokenAt: Long = 0,
    ) {
        fun save() = SecretStore.put("veepn_guest",
            listOf(device, token, tokenAt.toString()).joinToString("|"))
        companion object {
            fun load(): VeepnGuest {
                val p = SecretStore.get("veepn_guest").split("|")
                return if (p.size == 3)
                    VeepnGuest(p[0], p[1], p[2].toLongOrNull() ?: 0)
                else VeepnGuest()
            }
        }
    }

    private class HttpRefused(val code: Int, msg: String) :
        Exception(msg)

    /** One VeePN API request, rotating the extension's API names
     *  over DoH real IPs (or through the entry tunnel); a 4xx
     *  answer is final, 5xx/network moves to the next name. */
    private fun veepnAsk(
        method: String, path: String, body: JSONObject?,
        token: String, socksPort: Int,
    ): String {
        var last: Exception? = null
        for (host in VEEPN_HOSTS) {
            try {
                val headers = mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json",
                    "User-Agent" to VEEPN_UA,
                )
                if (token.isNotEmpty())
                    headers["Authorization"] = "Bearer $token"
                val r = httpsRaw(host, 443, host, true, socksPort,
                    method, path, headers, body?.toString(),
                    connectMs = 6_000, readMs = 12_000)
                if (r.code in 200..299) return r.body
                val refused = HttpRefused(r.code,
                    "VeePN: سرور HTTP ${r.code} داد")
                if (r.code < 500) throw refused
                last = refused
            } catch (e: HttpRefused) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("VeePN: سرور ورود جواب نداد")
    }

    private fun veepnLaunch(guest: VeepnGuest, socksPort: Int) {
        if (guest.device.isEmpty())
            guest.device = UUID.randomUUID().toString()
        val body = JSONObject()
            .put("udid", guest.device)
            .put("appVersion", "5.0.2")
            .put("platform", "chrome")
            .put("platformVersion", VEEPN_UA)
            .put("timeZone", "UTC")
            .put("deviceName", "Chrome 130")
        val answer = JSONObject(
            veepnAsk("POST", "/v3/launch/", body, "", socksPort))
        guest.token = answer.optString("access")
        if (guest.token.isEmpty()) throw IllegalStateException(
            "VeePN: ورود مهمان توکن نداد")
        guest.tokenAt = System.currentTimeMillis()
        guest.save()
        LogStore.net("VeePN: ورود مهمان رایگان انجام شد (بدون حساب)")
    }

    private fun veepnCall(
        guest: VeepnGuest, method: String, path: String,
        body: JSONObject?, socksPort: Int,
    ): String {
        if (guest.token.isEmpty() ||
            System.currentTimeMillis() - guest.tokenAt >
                VEEPN_TOKEN_LIFE_MS) veepnLaunch(guest, socksPort)
        return try {
            veepnAsk(method, path, body, guest.token, socksPort)
        } catch (e: HttpRefused) {
            if (e.code == 401 || e.code == 403) {
                veepnLaunch(guest, socksPort)
                veepnAsk(method, path, body, guest.token, socksPort)
            } else throw e
        }
    }

    /** VeePN servers from ALL free locations (chosen/optimal
     *  first), so one dead location never ends the connect. */
    suspend fun veepnServers(
        socksPort: Int = 0, networkKey: String = "",
    ): List<FreeProxyServer> = withContext(Dispatchers.IO) {
        noteNetworkKey(networkKey)
        val guest = VeepnGuest.load()
            val locations = JSONObject(veepnCall(
                guest, "GET", "/v3/location/extension/", null,
                socksPort)).optJSONArray("locations") ?: JSONArray()
            val free = mutableListOf<Pair<String, String>>()
            for (i in 0 until locations.length()) {
                val l = locations.optJSONObject(i) ?: continue
                // proxyType 0 is free; the rest is premium.
                if (l.optInt("proxyType", -1) == 0 &&
                    l.optString("region").isNotBlank())
                    free += l.optString("region") to
                        l.optString("countryCode").uppercase()
            }
            if (free.isEmpty()) throw IllegalStateException(
                "VeePN الان هیچ مکان رایگانی نداد؛ کمی بعد دوباره بزن")
            Prefs.setStr("veepn_free_regions",
                free.joinToString(",") { "${it.first}=${it.second}" })
            var first = Prefs.str("veepn_region", "").trim()
            if (first.isBlank() || free.none { it.first == first }) {
                first = try {
                    JSONObject(veepnCall(guest, "GET",
                        "/v3/location/optimal/", null, socksPort))
                        .optString("region")
                        .takeIf { r -> free.any { it.first == r } }
                        ?: free.first().first
                } catch (_: Exception) { free.first().first }
            }
            val order = (listOf(first) + free.map { it.first })
                .distinct()
            val servers = mutableListOf<FreeProxyServer>()
            for (region in order) {
                try {
                    val body = JSONObject().put("protocol", "https")
                        .put("region", region).put("type", 0)
                    val list = JSONArray(veepnCall(
                        guest, "POST", "/v3/server/list/", body,
                        socksPort))
                    var added = 0
                    for (i in 0 until list.length()) {
                        val e = list.optJSONObject(i) ?: continue
                        val user = e.optString("username")
                        val pass = e.optString("password")
                        val port = e.optInt("port", 443)
                        val addresses = e.optJSONArray("addresses")
                            ?: continue
                        for (j in 0 until addresses.length()) {
                            val a = addresses.optString(j)
                            if (a.isBlank()) continue
                            servers += FreeProxyServer(
                                host = a,
                                port = if (port > 0) port else 443,
                                sni = a, user = user, pass = pass,
                                region = region)
                            added++
                        }
                    }
                    LogStore.net("VeePN: مکان $region، $added سرور")
                } catch (e: Exception) {
                    LogStore.net("VeePN: مکان $region جواب نداد " +
                        "(${e.message})")
                }
                if (servers.size >= 48) break
            }
            if (servers.isEmpty()) throw IllegalStateException(
                "VeePN هیچ سروری نداد؛ کمی بعد دوباره بزن")
            LogStore.net("VeePN: جمعاً ${servers.size} سرور از " +
                "${free.size} مکان رایگان گرفته شد")
            servers.take(48)
        }

    // ---------------- real upstream probe ----------------
    /**
     * TLS + CONNECT through the proxy to a real host; only a 200
     * counts. The TLS to the proxy itself is VERIFIED against
     * the same server_name sing-box will verify, and the proxy
     * credentials are sent only after that verified handshake —
     * the old trust-all probe could leak the guest credentials
     * to an impostor and "prove" a proxy sing-box then rejects.
     *
     * The 3 fastest proven proxies are cached (identity + rank,
     * [PROXY_CACHE_TTL_MS], keyed by label + networkKey + direct
     * vs entry) and re-order the next fresh list; ranking uses
     * probe RTT, refined by a small download through the proxy
     * (skipped in data-saver mode). Fresh credentials from the
     * new fetch are always used.
     */
    suspend fun pickWorking(
        servers: List<FreeProxyServer>, label: String,
        socksPort: Int = 0, networkKey: String = "",
        excludeHosts: Set<String> = emptySet(),
    ): FreeProxyServer = withContext(Dispatchers.IO) {
        noteNetworkKey(networkKey)
        val cacheKey = proxyCacheKey(label, networkKey, socksPort)
        // Firefox flagged-exit cache: never re-pick a server
        // whose host/exit Mozilla already captcha-flagged
        // (unless that would leave nothing at all).
        val pool = if (excludeHosts.isEmpty()) servers else
            servers.filter { it.host !in excludeHosts }
                .ifEmpty { servers }
        if (pool.size < servers.size) LogStore.net(
            "$label: ${servers.size - pool.size} سرور پرچم‌دار " +
                "موزیلا کنار گذاشته شد؛ سرور دیگری انتخاب می‌شود")
        val ordered = orderByCachedRanks(pool, cacheKey)
        var tried = 0
        for (batch in ordered.chunked(8)) {
            val results = batch.map { s ->
                async {
                    val ms = probe(s, socksPort)
                    s to ms
                }
            }.awaitAll()
            tried += batch.size
            val working = results.filter { it.second >= 0 }
                .sortedBy { it.second }
            if (working.isNotEmpty()) {
                val ranked = rankBySmallDownload(
                    working.take(3), label, socksPort)
                cacheRanks(cacheKey, ranked)
                val winner = ranked.first()
                LogStore.net("$label: سرور سالم پیدا شد " +
                    "(${winner.second} ms، منطقه " +
                    winner.first.region +
                    if (socksPort > 0) "، از داخل تونل ورود)"
                    else ")")
                return@withContext winner.first
            }
            LogStore.net("$label: $tried سرور جواب ندادند؛ " +
                "بقیه امتحان می‌شوند")
        }
        throw IllegalStateException(
            "$label: هیچ‌کدام از $tried سرور جواب ندادند")
    }

    /** Fresh list re-ordered so cached fast proxies come first
     *  (matched by host+port+region, fresh credentials kept). */
    private fun orderByCachedRanks(
        servers: List<FreeProxyServer>, cacheKey: String,
    ): List<FreeProxyServer> {
        val entry = proxyRankCache[cacheKey] ?: return servers
        if (System.currentTimeMillis() - entry.at >
            PROXY_CACHE_TTL_MS) {
            proxyRankCache.remove(cacheKey)
            return servers
        }
        val rankIndex = entry.ranks.withIndex().associate {
            Triple(it.value.host, it.value.port,
                it.value.region) to it.index
        }
        val (cached, rest) = servers.partition {
            Triple(it.host, it.port, it.region) in rankIndex
        }
        if (cached.isEmpty()) return servers
        LogStore.net("پروکسی سریع قبلی اول امتحان می‌شود " +
            "(${cached.size} سرور ذخیره‌شده)")
        return cached.sortedBy {
            rankIndex[Triple(it.host, it.port, it.region)] ?: 99
        } + rest
    }

    private fun cacheRanks(
        cacheKey: String,
        ranked: List<Pair<FreeProxyServer, Long>>,
    ) {
        val now = System.currentTimeMillis()
        proxyRankCache[cacheKey] = ProxyRankEntry(now,
            ranked.take(3).map { (server, ms) ->
                ProxyRank(server.host, server.port,
                    server.region, ms, now)
            })
    }

    /**
     * Refine the RTT order of the top candidates with a small
     * real download through each proxy (32 KB). A candidate
     * whose download fails ranks after those that moved data;
     * if all fail, the RTT order stands. Data-saver: RTT only.
     */
    private suspend fun rankBySmallDownload(
        candidates: List<Pair<FreeProxyServer, Long>>,
        label: String, socksPort: Int,
    ): List<Pair<FreeProxyServer, Long>> {
        if (candidates.size < 2) return candidates
        val measured = coroutineScope {
            candidates.map { (server, rtt) ->
                async(Dispatchers.IO) {
                    val dl = probe(server, socksPort,
                        downloadBytes = 32_768)
                    Triple(server, rtt, dl)
                }
            }.awaitAll()
        }
        if (measured.none { it.third >= 0 }) return candidates
        val ranked = measured.sortedWith(
            compareBy<Triple<FreeProxyServer, Long, Long>> {
                if (it.third >= 0) 0 else 1
            }.thenBy { if (it.third >= 0) it.third else it.second })
        LogStore.net("$label: رتبه‌بندی با دانلود کوچک انجام شد؛ " +
            "سریع‌ترین سرور انتخاب شد")
        return ranked.map { it.first to it.second }
    }

    /**
     * One real probe: verified TLS to the proxy, CONNECT to a
     * real host, optional small download through the tunnel.
     * Returns elapsed ms, or -1. Credentials are sent only
     * inside the verified TLS to the proxy.
     */
    private fun probe(
        s: FreeProxyServer, socksPort: Int,
        downloadBytes: Int = 0,
    ): Long {
        val t0 = System.currentTimeMillis()
        return try {
            val ssl = openTls(s.host, s.port, s.sni, true,
                socksPort,
                connectMs = if (socksPort > 0) 8_000 else 5_000)
            ssl.soTimeout = if (socksPort > 0) 10_000 else 6_000
            try {
                val target = if (downloadBytes > 0)
                    "speed.cloudflare.com"
                    else "connectivitycheck.gstatic.com"
                val auth = Base64.getEncoder().encodeToString(
                    "${s.user}:${s.pass}"
                        .toByteArray(Charsets.UTF_8))
                val req = "CONNECT $target:443 HTTP/1.1\r\n" +
                    "Host: $target:443\r\n" +
                    "Proxy-Authorization: Basic $auth\r\n" +
                    "Proxy-Connection: close\r\n\r\n"
                ssl.outputStream.write(req.toByteArray())
                ssl.outputStream.flush()
                // Unbuffered: buffered bytes past the CONNECT
                // headers would be lost to the inner TLS.
                val input = ssl.inputStream
                var status = ""
                while (!status.endsWith("\r\n")) {
                    val b = input.read()
                    if (b < 0) break
                    status += b.toChar()
                    if (status.length > 200) break
                }
                if (!status.contains(" 200")) return -1L
                // Drain CONNECT response headers line by line
                // until the empty line; the tunnel bytes follow.
                var headerBytes = 0
                while (true) {
                    var line = ""
                    while (!line.endsWith("\r\n")) {
                        val b = input.read()
                        if (b < 0) break
                        line += b.toChar()
                        if (line.length > 8_192) break
                    }
                    headerBytes += line.length
                    if (line == "\r\n" || line.isEmpty() ||
                        headerBytes > 16_384) break
                }
                if (downloadBytes > 0) {
                    val moved = smallDownload(ssl, target,
                        downloadBytes)
                    if (moved < 8_192) return -1L
                }
                System.currentTimeMillis() - t0
            } finally {
                try { ssl.close() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            -1L
        }
    }

    /** TLS to [target] inside the CONNECT tunnel + a capped
     *  GET; returns bytes moved (headers + body). */
    private fun smallDownload(
        tunnel: SSLSocket, target: String, bytes: Int,
    ): Long {
        val inner = SSLContext.getDefault().socketFactory
            .createSocket(tunnel, target, 443, false) as SSLSocket
        inner.sslParameters = inner.sslParameters.apply {
            serverNames = listOf(SNIHostName(target))
            endpointIdentificationAlgorithm = "HTTPS"
        }
        inner.soTimeout = 8_000
        inner.startHandshake()
        val req = "GET /__down?bytes=$bytes HTTP/1.1\r\n" +
            "Host: $target\r\n" +
            "User-Agent: KURD-VPN\r\n" +
            "Accept-Encoding: identity\r\n" +
            "Connection: close\r\n\r\n"
        inner.outputStream.write(req.toByteArray())
        inner.outputStream.flush()
        var moved = 0L
        val buf = ByteArray(16_384)
        val deadline = System.currentTimeMillis() + 8_000
        while (moved < bytes + 8_192 &&
            System.currentTimeMillis() < deadline) {
            val n = inner.inputStream.read(buf)
            if (n < 0) break
            moved += n
        }
        return moved
    }

    // ---------------- SOCKS5 -> HTTPS CONNECT bridge ----------------
    // Firefox sign-in needs a local SOCKS entry, but Opera/VeePN
    // are HTTPS CONNECT proxies and sing-box is a singleton the
    // Firefox exit itself needs. This tiny bridge exposes one
    // proven Opera/VeePN server as a local SOCKS5 on listenPort,
    // so Mozilla sees the clean Opera/VeePN exit. The proxy host
    // may itself be dialled through an upstream SOCKS bootstrap
    // (Opera refuses an Iranian exit, so its list/proxy dial goes
    // through Psiphon; Mozilla still only sees Opera).
    // Credentials are used for CONNECT auth only, never logged.
    @Volatile private var bridgeSocket: ServerSocket? = null
    private val bridgeClients =
        java.util.Collections.synchronizedSet(mutableSetOf<Socket>())

    fun bridgeRunning(): Boolean = bridgeSocket?.isClosed == false

    fun stopSocksBridge() {
        val ss = bridgeSocket ?: return
        bridgeSocket = null
        try { ss.close() } catch (_: Throwable) {}
        synchronized(bridgeClients) {
            bridgeClients.toList().forEach {
                try { it.close() } catch (_: Throwable) {}
            }
            bridgeClients.clear()
        }
    }

    /** Start the bridge; true when listening. Blocking bind only,
     *  connections are served on daemon threads. */
    fun startSocksBridge(
        server: FreeProxyServer, listenPort: Int,
        upstreamSocksPort: Int = 0,
    ): Boolean {
        stopSocksBridge()
        val ss = try {
            ServerSocket(listenPort, 50,
                InetAddress.getByName("127.0.0.1"))
        } catch (t: Throwable) {
            LogStore.error("NET", "پل خروجی تمیز روی پورت " +
                "$listenPort باز نشد (${t.message})")
            return false
        }
        bridgeSocket = ss
        Thread {
            while (!ss.isClosed) {
                val client = try { ss.accept() }
                    catch (_: Throwable) { break }
                bridgeClients += client
                Thread {
                    try {
                        serveBridgeClient(client, server,
                            upstreamSocksPort)
                    } catch (_: Throwable) {
                    } finally {
                        bridgeClients -= client
                        try { client.close() } catch (_: Throwable) {}
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return true
    }

    private fun serveBridgeClient(
        client: Socket, server: FreeProxyServer,
        upstreamSocksPort: Int,
    ) {
        client.soTimeout = 30_000
        val inp = client.getInputStream()
        val out = client.getOutputStream()
        // SOCKS5 greeting (no-auth only; local caller is our core).
        val greet = ByteArray(2); readFully(inp, greet)
        if (greet[0].toInt() != 5) return
        readFully(inp, ByteArray(greet[1].toInt() and 0xFF))
        out.write(byteArrayOf(5, 0)); out.flush()
        val head = ByteArray(4); readFully(inp, head)
        if (head[0].toInt() != 5 || head[1].toInt() != 1) {
            out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0))
            out.flush(); return
        }
        val target = when (head[3].toInt()) {
            1 -> { val b = ByteArray(4); readFully(inp, b)
                b.joinToString(".") { (it.toInt() and 0xFF).toString() } }
            3 -> { val n = inp.read()
                if (n <= 0) return
                val b = ByteArray(n); readFully(inp, b)
                String(b, Charsets.UTF_8) }
            4 -> { val b = ByteArray(16); readFully(inp, b)
                InetAddress.getByAddress(b).hostAddress ?: return }
            else -> return
        }
        val pb = ByteArray(2); readFully(inp, pb)
        val targetPort = ((pb[0].toInt() and 0xFF) shl 8) or
            (pb[1].toInt() and 0xFF)
        val hostForConnect = if (target.contains(":"))
            "[$target]" else target
        val ssl = openTls(server.host, server.port, server.sni,
            true, upstreamSocksPort, connectMs = 8_000)
        bridgeClients += ssl
        try {
            ssl.soTimeout = 30_000
            val auth = Base64.getEncoder().encodeToString(
                "${server.user}:${server.pass}"
                    .toByteArray(Charsets.UTF_8))
            val req = "CONNECT $hostForConnect:$targetPort " +
                "HTTP/1.1\r\nHost: $hostForConnect:$targetPort\r\n" +
                "Proxy-Authorization: Basic $auth\r\n" +
                "Proxy-Connection: keep-alive\r\n\r\n"
            ssl.outputStream.write(req.toByteArray(Charsets.US_ASCII))
            ssl.outputStream.flush()
            // Unbuffered header drain: bytes after the empty line
            // are tunnel bytes and must not be swallowed.
            val sin = ssl.inputStream
            var status = ""
            var headerBytes = 0
            var line = ""
            while (true) {
                val b = sin.read()
                if (b < 0) return
                headerBytes++
                if (headerBytes > 16_384) return
                line += b.toChar()
                if (line.endsWith("\r\n")) {
                    if (status.isEmpty()) status = line
                    if (line == "\r\n") break
                    line = ""
                }
            }
            if (!status.contains(" 200")) {
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                out.flush(); return
            }
            out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            out.flush()
            client.soTimeout = 180_000
            ssl.soTimeout = 180_000
            val up = Thread {
                try {
                    val buf = ByteArray(16_384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        ssl.outputStream.write(buf, 0, n)
                        ssl.outputStream.flush()
                    }
                } catch (_: Throwable) {}
                try { ssl.close() } catch (_: Throwable) {}
            }.apply { isDaemon = true }
            up.start()
            val buf = ByteArray(16_384)
            while (true) {
                val n = sin.read(buf)
                if (n < 0) break
                out.write(buf, 0, n); out.flush()
            }
        } finally {
            bridgeClients -= ssl
            try { ssl.close() } catch (_: Throwable) {}
        }
    }

    /** sing-box http outbound for one proven proxy server.
     *  entryPort > 0 detours it through the WARP entry tunnel. */
    fun singBoxParsed(
        label: String, s: FreeProxyServer, entryPort: Int = 0,
    ): SingBox.Parsed {
        val outbound = JSONObject()
            .put("type", "http").put("tag", "proxy")
            .put("server", s.host).put("server_port", s.port)
            .put("username", s.user).put("password", s.pass)
            .put("tls", JSONObject().put("enabled", true)
                .put("server_name", s.sni))
        var extra: JSONArray? = null
        if (entryPort > 0) {
            outbound.put("detour", "entry")
            extra = JSONArray().put(JSONObject()
                .put("type", "socks").put("tag", "entry")
                .put("server", "127.0.0.1")
                .put("server_port", entryPort)
                .put("version", "5"))
        }
        return SingBox.Parsed(label, "http", s.host, s.port,
            outbound, null, "", extra)
    }
}
