package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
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
 * v6.13.6 (akma): Opera + VeePN free protocols.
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

    // ---------------- Opera (SurfEasy sec-tunnel) ----------------
    // Same public client identity every Opera browser ships with;
    // not a person's credential.
    private const val OPERA_API = "https://api2.sec-tunnel.com/v4/"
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

    /** One Opera API call: form POST + HTTP Digest answer + cookies.
     *  Normal verified TLS first; if the name itself is filtered,
     *  one retry without SNI (guest sign-in only, like Bridge) —
     *  the proxies it names are still TLS-verified by sing-box. */
    private fun operaCall(
        cookies: MutableMap<String, String>, method: String,
        params: Map<String, String>,
    ): JSONObject {
        var lastErr: Exception? = null
        for (noSni in listOf(false, true)) {
            try {
                return operaCallOnce(cookies, method, params, noSni)
            } catch (e: ApiRefused) {
                throw e
            } catch (e: Exception) {
                lastErr = e
                if (!noSni) LogStore.net(
                    "اپرا: نام سرور ورود جواب نداد؛ بدون نام دوباره تلاش می‌شود")
            }
        }
        throw lastErr ?: IllegalStateException("اپرا: ورود انجام نشد")
    }

    private fun operaCallOnce(
        cookies: MutableMap<String, String>, method: String,
        params: Map<String, String>, noSni: Boolean,
    ): JSONObject {
        val body = params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" +
                URLEncoder.encode(it.value, "UTF-8")
        }
        var auth = ""
        repeat(2) {
            val conn = URL(OPERA_API + method)
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 12_000
            conn.readTimeout = 12_000
            conn.doOutput = true
            if (noSni && conn is javax.net.ssl.HttpsURLConnection) {
                conn.sslSocketFactory = noSniFactory()
                conn.hostnameVerifier =
                    javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            conn.setRequestProperty("SE-Client-Version",
                "Stable 114.0.5282.21")
            conn.setRequestProperty("SE-Operating-System", "Windows")
            conn.setRequestProperty("User-Agent", OPERA_UA)
            conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded")
            conn.setRequestProperty("Accept", "application/json")
            if (auth.isNotEmpty())
                conn.setRequestProperty("Authorization", auth)
            if (cookies.isNotEmpty()) conn.setRequestProperty("Cookie",
                cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            conn.outputStream.use { it.write(body.toByteArray()) }
            conn.headerFields["Set-Cookie"]?.forEach { h ->
                val pair = h.substringBefore(";")
                val eq = pair.indexOf('=')
                if (eq > 0) cookies[pair.substring(0, eq).trim()] =
                    pair.substring(eq + 1).trim()
            }
            val code = conn.responseCode
            if (code == 401 && auth.isEmpty()) {
                val challenge = conn.getHeaderField("WWW-Authenticate")
                    ?: throw IllegalStateException("اپرا: چالش ورود نیامد")
                auth = digestAnswer(challenge, "POST",
                    "/v4/$method")
                conn.disconnect()
                return@repeat
            }
            val text = (if (code in 200..299) conn.inputStream
                else conn.errorStream)?.bufferedReader()?.readText()
                .orEmpty()
            conn.disconnect()
            if (code !in 200..299)
                throw IllegalStateException("اپرا: سرور ورود HTTP $code داد")
            val answer = JSONObject(text)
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

    private fun noSniFactory(): javax.net.ssl.SSLSocketFactory {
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
        val base = ctx.socketFactory
        return object : javax.net.ssl.SSLSocketFactory() {
            override fun getDefaultCipherSuites() = base.defaultCipherSuites
            override fun getSupportedCipherSuites() =
                base.supportedCipherSuites
            override fun createSocket(): Socket {
                val s = base.createSocket() as SSLSocket
                s.sslParameters = s.sslParameters.apply {
                    serverNames = emptyList<SNIHostName>()
                }
                return s
            }
            override fun createSocket(host: String, port: Int): Socket =
                createSocket().apply {
                    connect(InetSocketAddress(host, port), 12_000) }
            override fun createSocket(
                host: java.net.InetAddress, port: Int): Socket =
                createSocket().apply {
                    connect(InetSocketAddress(host, port), 12_000) }
            override fun createSocket(
                host: String, port: Int,
                local: java.net.InetAddress, localPort: Int): Socket =
                createSocket(host, port)
            override fun createSocket(
                host: java.net.InetAddress, port: Int,
                local: java.net.InetAddress, localPort: Int): Socket =
                createSocket(host, port)
            override fun createSocket(
                s: Socket, host: String, port: Int,
                autoClose: Boolean): Socket {
                val ssl = base.createSocket(s, host, port, autoClose)
                    as SSLSocket
                ssl.sslParameters = ssl.sslParameters.apply {
                    serverNames = emptyList<SNIHostName>()
                }
                return ssl
            }
        }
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
    ) {
        if (guest.deviceId.isNotEmpty()) {
            try {
                operaCall(cookies, "subscriber_login", mapOf(
                    "login" to guest.email,
                    "password" to guest.password,
                    "client_type" to OPERA_CLIENT))
                val renewed = operaCall(cookies,
                    "device_generate_password",
                    mapOf("device_id" to guest.deviceId))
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
            "email" to fresh.email, "password" to fresh.password))
        val device = operaCall(cookies, "register_device", mapOf(
            "client_type" to OPERA_CLIENT,
            "device_hash" to fresh.hash,
            "device_name" to "Opera-Browser-Client"))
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

    /** Opera servers for the chosen region (EU/AM/AS; "" = EU first,
     *  then the others if a region momentarily has no free server). */
    suspend fun operaServers(): List<FreeProxyServer> =
        withContext(Dispatchers.IO) {
            val cookies = mutableMapOf<String, String>()
            val guest = OperaGuest.load()
            operaLogin(cookies, guest)
            val chosen = Prefs.str("opera_region", "").trim().uppercase()
            val order = (listOf(chosen) + listOf("EU", "AM", "AS"))
                .filter { it in listOf("EU", "AM", "AS") }.distinct()
            val serial = sha1Upper(guest.deviceId)
            for (region in order) {
                val data = operaCall(cookies, "discover", mapOf(
                    "serial_no" to serial,
                    // The quotes are part of the format.
                    "requested_geo" to "\"$region\""))
                val ips = data.optJSONArray("ips") ?: JSONArray()
                val servers = mutableListOf<FreeProxyServer>()
                for (i in 0 until ips.length()) {
                    val e = ips.optJSONObject(i) ?: continue
                    val ip = e.optString("ip")
                    if (ip.isBlank()) continue
                    val port = e.optJSONArray("ports")
                        ?.optInt(0, 443) ?: 443
                    servers += FreeProxyServer(
                        host = ip, port = if (port > 0) port else 443,
                        sni = region.lowercase() + "0.sec-tunnel.com",
                        user = serial, pass = guest.devicePassword,
                        region = region)
                }
                if (servers.isNotEmpty()) {
                    LogStore.net("اپرا: ${servers.size} سرور منطقهٔ " +
                        "$region گرفته شد")
                    return@withContext servers
                }
                LogStore.net("اپرا: منطقهٔ $region الان سرور رایگان ندارد")
            }
            throw IllegalStateException(
                "اپرا الان هیچ سرور رایگانی نداد؛ کمی بعد دوباره بزن")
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

    /** One VeePN API request, rotating the extension's API names;
     *  a 4xx answer is final, 5xx/network moves to the next name. */
    private fun veepnAsk(
        method: String, path: String, body: JSONObject?,
        token: String,
    ): String {
        var last: Exception? = null
        for (host in VEEPN_HOSTS) {
            try {
                val conn = URL("https://$host$path")
                    .openConnection() as HttpURLConnection
                conn.requestMethod = method
                conn.connectTimeout = 10_000
                conn.readTimeout = 12_000
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Content-Type",
                    "application/json")
                conn.setRequestProperty("User-Agent", VEEPN_UA)
                if (token.isNotEmpty()) conn.setRequestProperty(
                    "Authorization", "Bearer $token")
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use {
                        it.write(body.toString().toByteArray()) }
                }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream
                    else conn.errorStream)?.bufferedReader()
                    ?.readText().orEmpty()
                conn.disconnect()
                if (code in 200..299) return text
                val refused = HttpRefused(code,
                    "VeePN: سرور HTTP $code داد")
                if (code < 500) throw refused
                last = refused
            } catch (e: HttpRefused) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("VeePN: سرور ورود جواب نداد")
    }

    private fun veepnLaunch(guest: VeepnGuest) {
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
            veepnAsk("POST", "/v3/launch/", body, ""))
        guest.token = answer.optString("access")
        if (guest.token.isEmpty()) throw IllegalStateException(
            "VeePN: ورود مهمان توکن نداد")
        guest.tokenAt = System.currentTimeMillis()
        guest.save()
        LogStore.net("VeePN: ورود مهمان رایگان انجام شد (بدون حساب)")
    }

    private fun veepnCall(
        guest: VeepnGuest, method: String, path: String,
        body: JSONObject?,
    ): String {
        if (guest.token.isEmpty() ||
            System.currentTimeMillis() - guest.tokenAt >
                VEEPN_TOKEN_LIFE_MS) veepnLaunch(guest)
        return try {
            veepnAsk(method, path, body, guest.token)
        } catch (e: HttpRefused) {
            if (e.code == 401 || e.code == 403) {
                veepnLaunch(guest)
                veepnAsk(method, path, body, guest.token)
            } else throw e
        }
    }

    /** VeePN free locations + servers. Region pref "" = the
     *  network's own optimal free location. */
    suspend fun veepnServers(): List<FreeProxyServer> =
        withContext(Dispatchers.IO) {
            val guest = VeepnGuest.load()
            val locations = JSONObject(veepnCall(
                guest, "GET", "/v3/location/extension/", null))
                .optJSONArray("locations") ?: JSONArray()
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
            var region = Prefs.str("veepn_region", "").trim()
            if (region.isBlank() || free.none { it.first == region }) {
                region = try {
                    JSONObject(veepnCall(guest, "GET",
                        "/v3/location/optimal/", null))
                        .optString("region")
                        .takeIf { r -> free.any { it.first == r } }
                        ?: free.first().first
                } catch (_: Exception) { free.first().first }
            }
            val body = JSONObject().put("protocol", "https")
                .put("region", region).put("type", 0)
            val list = JSONArray(veepnCall(
                guest, "POST", "/v3/server/list/", body))
            val servers = mutableListOf<FreeProxyServer>()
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
                        host = a, port = if (port > 0) port else 443,
                        sni = a, user = user, pass = pass,
                        region = region)
                }
            }
            if (servers.isEmpty()) throw IllegalStateException(
                "VeePN برای این مکان سروری نداد؛ مکان را عوض کن")
            LogStore.net("VeePN: ${servers.size} سرور مکان $region " +
                "گرفته شد (رایگان‌ها: ${free.size} مکان)")
            servers
        }

    // ---------------- real upstream probe ----------------
    /** TLS + CONNECT through the proxy to a real host; only a 200
     *  counts. Races the first few, returns the fastest working. */
    suspend fun pickWorking(
        servers: List<FreeProxyServer>, label: String,
    ): FreeProxyServer = withContext(Dispatchers.IO) {
        val candidates = servers.take(8)
        val results = candidates.map { s ->
            async {
                val t0 = System.currentTimeMillis()
                val ok = probe(s)
                Triple(s, ok, System.currentTimeMillis() - t0)
            }
        }.awaitAll()
        val winner = results.filter { it.second }
            .minByOrNull { it.third }
        if (winner == null) throw IllegalStateException(
            "$label: هیچ‌کدام از ${candidates.size} سرور جواب ندادند؛ " +
                "دوباره بزن یا روش دیگری را امتحان کن")
        LogStore.net("$label: سرور سالم پیدا شد " +
            "(${winner.third} ms، منطقه ${winner.first.region})")
        winner.first
    }

    private fun probe(s: FreeProxyServer): Boolean = try {
        val raw = Socket()
        raw.connect(InetSocketAddress(s.host, s.port), 6_000)
        raw.soTimeout = 6_000
        val factory = SSLContext.getDefault().socketFactory
        val ssl = factory.createSocket(raw, s.sni, s.port, true)
            as SSLSocket
        ssl.sslParameters = ssl.sslParameters.apply {
            serverNames = listOf(SNIHostName(s.sni))
        }
        ssl.startHandshake()
        val auth = Base64.getEncoder().encodeToString(
            "${s.user}:${s.pass}".toByteArray(Charsets.UTF_8))
        val req = "CONNECT connectivitycheck.gstatic.com:443 " +
            "HTTP/1.1\r\nHost: connectivitycheck.gstatic.com:443\r\n" +
            "Proxy-Authorization: Basic $auth\r\n" +
            "Proxy-Connection: close\r\n\r\n"
        ssl.outputStream.write(req.toByteArray())
        ssl.outputStream.flush()
        val reader = BufferedReader(
            InputStreamReader(ssl.inputStream))
        val status = reader.readLine().orEmpty()
        ssl.close()
        status.contains(" 200")
    } catch (_: Exception) {
        false
    }

    /** sing-box http outbound for one proven proxy server. */
    fun singBoxParsed(label: String, s: FreeProxyServer): SingBox.Parsed {
        val outbound = JSONObject()
            .put("type", "http").put("tag", "proxy")
            .put("server", s.host).put("server_port", s.port)
            .put("username", s.user).put("password", s.pass)
            .put("tls", JSONObject().put("enabled", true)
                .put("server_name", s.sni))
        return SingBox.Parsed(label, "http", s.host, s.port,
            outbound, null, "")
    }
}
