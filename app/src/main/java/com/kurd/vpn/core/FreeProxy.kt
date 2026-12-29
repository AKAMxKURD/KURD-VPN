package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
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

    private val dohCache = mutableMapOf<String, List<String>>()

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
        dohCache[host]?.let { return it }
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
                    dohCache[host] = out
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

    private fun trustAllFactory(): javax.net.ssl.SSLSocketFactory {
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
        val ssl = factory.createSocket(raw, host, port, true)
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
    suspend fun operaServers(socksPort: Int = 0):
        List<FreeProxyServer> = withContext(Dispatchers.IO) {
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
    suspend fun veepnServers(socksPort: Int = 0):
        List<FreeProxyServer> = withContext(Dispatchers.IO) {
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
    /** TLS + CONNECT through the proxy to a real host; only a 200
     *  counts. Probes in parallel batches until one answers. */
    suspend fun pickWorking(
        servers: List<FreeProxyServer>, label: String,
        socksPort: Int = 0,
    ): FreeProxyServer = withContext(Dispatchers.IO) {
        var tried = 0
        for (batch in servers.chunked(8)) {
            val results = batch.map { s ->
                async {
                    val t0 = System.currentTimeMillis()
                    val ok = probe(s, socksPort)
                    Triple(s, ok, System.currentTimeMillis() - t0)
                }
            }.awaitAll()
            tried += batch.size
            val winner = results.filter { it.second }
                .minByOrNull { it.third }
            if (winner != null) {
                LogStore.net("$label: سرور سالم پیدا شد " +
                    "(${winner.third} ms، منطقه ${winner.first.region}" +
                    if (socksPort > 0) "، از داخل تونل ورود)" else ")")
                return@withContext winner.first
            }
            LogStore.net("$label: $tried سرور جواب ندادند؛ " +
                "بقیه امتحان می‌شوند")
        }
        throw IllegalStateException(
            "$label: هیچ‌کدام از $tried سرور جواب ندادند")
    }

    private fun probe(s: FreeProxyServer, socksPort: Int): Boolean =
        try {
            val ssl = openTls(s.host, s.port, s.sni, false, socksPort,
                connectMs = if (socksPort > 0) 8_000 else 5_000)
            ssl.soTimeout = if (socksPort > 0) 10_000 else 6_000
            val auth = Base64.getEncoder().encodeToString(
                "${s.user}:${s.pass}".toByteArray(Charsets.UTF_8))
            val req = "CONNECT connectivitycheck.gstatic.com:443 " +
                "HTTP/1.1\r\nHost: connectivitycheck.gstatic.com:443\r\n" +
                "Proxy-Authorization: Basic $auth\r\n" +
                "Proxy-Connection: close\r\n\r\n"
            ssl.outputStream.write(req.toByteArray())
            ssl.outputStream.flush()
            val input = BufferedInputStream(ssl.inputStream)
            var status = ""
            while (!status.endsWith("\r\n")) {
                val b = input.read()
                if (b < 0) break
                status += b.toChar()
                if (status.length > 200) break
            }
            ssl.close()
            status.contains(" 200")
        } catch (_: Exception) {
            false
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
