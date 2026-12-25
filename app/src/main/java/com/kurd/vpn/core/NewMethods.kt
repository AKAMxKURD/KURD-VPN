package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.random.Random

/**
 * v6.8.0 new methods, own code:
 *  - RiseupVPN: free, no account, no key. The LEAP/Riseup API hands
 *    out a shared anonymous certificate (POST /3/cert, no CSR, no
 *    auth) and the gateway list (POST /3/config/eip-service.json).
 *    We build an .ovpn profile and run it on the sing-box
 *    openvpn-client engine already in the app. The LEAP Root CA is
 *    pinned below (rotated 2026-11-03, valid to 2031); the API itself
 *    is reached over normal system TLS. Cached list+cert are reused
 *    when the API is unreachable (vital on a censored network).
 *    Direct OpenVPN is fingerprintable and gateway IPs are public,
 *    so from Iran it may be blocked — the log and the traffic proof
 *    say so honestly; obfs4 bridges need a separate engine (later).
 *  - WayOut STUN opener: two ICE-style STUN binding requests before
 *    the MASQUE HTTP/3 handshake so a firewall that drops an unknown
 *    UDP flow after a few packets lets the flow through.
 */
object Riseup {
    private const val API = "https://api.black.riseup.net"
    private const val CA_PEM = """-----BEGIN CERTIFICATE-----
MIIBYjCCAQigAwIBAgIBATAKBggqhkjOPQQDAjAXMRUwEwYDVQQDEwxMRUFQIFJv
b3QgQ0EwHhcNMjYxMTAzMTkwNDQ4WhcNMzExMTAzMTkwOTQ4WjAXMRUwEwYDVQQD
EwxMRUFQIFJvb3QgQ0EwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQxOXBGu+gf
pjHzVteGTWL6XnFxtEnKMFpKaJkA/VOHmESzoLsZRQxt88GssxaqC01J17idQiqv
zgNpedmtvFtyo0UwQzAOBgNVHQ8BAf8EBAMCAqQwEgYDVR0TAQH/BAgwBgEB/wIB
ATAdBgNVHQ4EFgQUZdoUlJrCIUNFrpffAq+LQjnwEz4wCgYIKoZIzj0EAwIDSAAw
RQIgAQj003fHNaIWVth97ldbW7RFHIlPBMOpzlnIAXGRGqsCIQDM0Jup2mwcolhm
4tgylCf58Z5pmt7bXAn6fBtoFbwjmA==
-----END CERTIFICATE-----"""

    private const val API_HOST = "api.black.riseup.net"

    /** Direct (or via local SOCKS [proxyPort]) empty POST. */
    private fun postEmpty(url: String, timeoutMs: Int,
                          proxyPort: Int = 0): String? = try {
        val conn = (if (proxyPort > 0) URL(url).openConnection(
            Proxy(Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", proxyPort)))
            else URL(url).openConnection()) as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", "KURD-VPN")
        conn.outputStream.use { it.write(ByteArray(0)) }
        if (conn.responseCode != 200) {
            LogStore.error("NET", "Riseup API $url -> ${conn.responseCode}")
            conn.disconnect(); null
        } else {
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect(); body
        }
    } catch (t: Throwable) {
        LogStore.error("NET", "Riseup API $url: ${t.message}")
        null
    }

    /** Reject poisoned/filter answers (10.10.34.35 pattern) and any
     *  non-public address. */
    private fun isPublicIp(ip: String): Boolean {
        val parts = ip.split(".").map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        val (a, b) = parts[0] to parts[1]
        return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127))
    }

    /** POST to a resolved [ip] with SNI + hostname verification for
     *  the real API host (verification fully on, never trust-all). */
    private fun postViaIp(path: String, ip: String,
                          timeoutMs: Int): String? = try {
        Socket().use { plain ->
            plain.connect(InetSocketAddress(ip, 443), timeoutMs)
            plain.soTimeout = timeoutMs
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(plain, API_HOST, 443, true)
                as SSLSocket).use { ssl ->
                ssl.soTimeout = timeoutMs
                val params = ssl.sslParameters
                params.serverNames = listOf<javax.net.ssl.SNIServerName>(
                    SNIHostName(API_HOST))
                params.endpointIdentificationAlgorithm = "HTTPS"
                ssl.sslParameters = params
                ssl.startHandshake()
                val req = "POST $path HTTP/1.1\r\nHost: $API_HOST\r\n" +
                    "User-Agent: KURD-VPN\r\nContent-Length: 0\r\n" +
                    "Accept-Encoding: identity\r\n" +
                    "Connection: close\r\n\r\n"
                ssl.outputStream.write(req.toByteArray())
                ssl.outputStream.flush()
                readHttpBody(ssl.inputStream)
            }
        }
    } catch (t: Throwable) {
        LogStore.error("NET", "Riseup API via $ip$path: ${t.message}")
        null
    }

    /** Minimal HTTP/1.1 response reader: status 200 only, chunked
     *  and Content-Length bodies, hard size cap. */
    private fun readHttpBody(
        input: java.io.InputStream,
    ): String? {
        val raw = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (raw.size() <= 600_000) {
            val n = input.read(buf)
            if (n < 0) break
            raw.write(buf, 0, n)
        }
        val bytes = raw.toByteArray()
        val headEnd = String(bytes, Charsets.ISO_8859_1)
            .indexOf("\r\n\r\n")
        if (headEnd < 0) return null
        val head = String(bytes, 0, headEnd, Charsets.ISO_8859_1)
        val status = head.lineSequence().firstOrNull()
            ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
        if (status != 200) {
            LogStore.error("NET", "Riseup API via IP -> $status")
            return null
        }
        var body = bytes.copyOfRange(headEnd + 4, bytes.size)
        if (head.contains("transfer-encoding: chunked", true)) {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < body.size) {
                var j = i
                while (j + 1 < body.size &&
                    !(body[j] == '\r'.code.toByte() &&
                        body[j + 1] == '\n'.code.toByte())) j++
                if (j + 1 >= body.size) break
                val size = String(body, i, j - i, Charsets.ISO_8859_1)
                    .trim().substringBefore(";").toIntOrNull(16) ?: break
                if (size <= 0) break
                val from = j + 2
                val to = minOf(from + size, body.size)
                out.write(body, from, to - from)
                i = to + 2
            }
            body = out.toByteArray()
        }
        return String(body, Charsets.UTF_8)
    }

    /** Resolve API host without poisoned system DNS: plain DNS to
     *  public resolvers, then DoH (RFC8484 wireformat) race. */
    private fun resolveApiIps(timeoutMs: Int): List<String> {
        val found = linkedSetOf<String>()
        // Cached IPs from a previous successful resolve.
        val cachedAt = Prefs.long("riseup_api_ips_at", 0)
        if (System.currentTimeMillis() - cachedAt < 24L * 3600_000) {
            Prefs.str("riseup_api_ips", "").split(",")
                .map { it.trim() }.filter { isPublicIp(it) }
                .forEach { found += it }
            if (found.isNotEmpty()) return found.toList()
        }
        for (server in listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")) {
            try {
                DatagramSocket().use { udp ->
                    udp.soTimeout = 2_000
                    val q = NetTools.dnsQuery(API_HOST)
                    udp.send(DatagramPacket(q, q.size,
                        InetSocketAddress(server, 53)))
                    val buf = ByteArray(2048)
                    val resp = DatagramPacket(buf, buf.size)
                    udp.receive(resp)
                    NetTools.parseAllA(buf, resp.length)
                        .filter { isPublicIp(it) }
                        .forEach { found += it }
                }
            } catch (_: Throwable) {}
            if (found.isNotEmpty()) break
        }
        if (found.isEmpty()) {
            // DoH endpoints: IP-literal first (no bootstrap DNS),
            // then hostname ones with less-known SNI.
            val endpoints = listOf(
                "https://1.1.1.1/dns-query",
                "https://8.8.8.8/dns-query",
                "https://223.5.5.5/dns-query",
                "https://doh.mullvad.net/dns-query",
                "https://unfiltered.adguard-dns.com/dns-query",
                "https://dns.quad9.net/dns-query",
            )
            for (ep in endpoints) {
                try {
                    val conn = URL(ep).openConnection()
                        as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 5_000; conn.readTimeout = 5_000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type",
                        "application/dns-message")
                    conn.setRequestProperty("Accept",
                        "application/dns-message")
                    conn.outputStream.use {
                        it.write(NetTools.dnsQuery(API_HOST)) }
                    if (conn.responseCode == 200) {
                        val body = conn.inputStream.readBytes()
                        val ips = NetTools.parseAllA(body, body.size)
                            .filter { isPublicIp(it) }
                        if (ips.isNotEmpty()) {
                            LogStore.net("Riseup: نشانی سرور از DNS امن " +
                                "گرفته شد ($ep)")
                            ips.forEach { found += it }
                            conn.disconnect()
                            break
                        }
                    }
                    conn.disconnect()
                } catch (_: Throwable) {}
            }
        }
        if (found.isNotEmpty()) {
            Prefs.setStr("riseup_api_ips", found.joinToString(","))
            Prefs.setLong("riseup_api_ips_at", System.currentTimeMillis())
        }
        return found.toList()
    }

    /**
     * Fetch one API [path] despite poisoned DNS (v6.8.3): direct,
     * then resolved-IP with real SNI/verification, then through a
     * proven local SOCKS entry when [proxyPort] > 0.
     */
    private fun fetchApi(path: String, timeoutMs: Int,
                         proxyPort: Int = 0): String? {
        if (proxyPort > 0) {
            postEmpty("$API$path", timeoutMs, proxyPort)
                ?.let { return it }
        }
        postEmpty("$API$path", minOf(timeoutMs, 8_000))?.let { return it }
        LogStore.net("Riseup: نشانی مستقیم فیلتر است؛ راه DNS امن امتحان می‌شود")
        for (ip in resolveApiIps(timeoutMs).take(3)) {
            postViaIp(path, ip, minOf(timeoutMs, 10_000))
                ?.let { return it }
        }
        return null
    }

    private fun certExpiryMs(pem: String): Long = try {
        val block = Regex("(?s)-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----")
            .find(pem)?.value ?: return 0L
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(
            ByteArrayInputStream(block.toByteArray())) as X509Certificate
        cert.notAfter.time
    } catch (_: Throwable) { 0L }

    /** Build the .ovpn profile text, or null with an honest log line.
     *  [forceFreshCert] re-fetches the anonymous cert (expiry/reject). */
    suspend fun profileText(
        deadlineMs: Long, forceFreshCert: Boolean = false,
        candidate: Int = 0, proxyPort: Int = 0,
    ): String? = withContext(Dispatchers.IO) {
        val timeout = deadlineMs.coerceIn(5_000L, 25_000L).toInt()
        // Cache-first (v6.8.3): a good cached list (<7d) must not
        // stall on a poisoned network; refresh only when stale.
        val cachedEip = Prefs.str("riseup_eip", "")
        val eipFresh = cachedEip.contains("\"gateways\"") &&
            System.currentTimeMillis() -
                Prefs.long("riseup_eip_at", 0) < 7L * 24 * 3600_000
        var eip = if (eipFresh && !forceFreshCert) cachedEip
            else fetchApi("/3/config/eip-service.json", timeout,
                proxyPort)
        if (eip != null && eip.contains("\"gateways\"")) {
            if (eip != cachedEip) {
                Prefs.setStr("riseup_eip", eip)
                Prefs.setLong("riseup_eip_at", System.currentTimeMillis())
            }
        } else {
            eip = Prefs.str("riseup_eip", "").ifBlank { null }
            if (eip != null) LogStore.net(
                "Riseup: لیست سرور تازه گرفته نشد؛ از لیست ذخیره‌شده استفاده می‌شود")
        }
        if (eip == null) {
            LogStore.error("NET",
                "Riseup: لیست سرور گرفته نشد (api.black.riseup.net در دسترس نیست)")
            return@withContext null
        }
        // Anonymous cert: reuse until 7 days before expiry.
        var cert = Prefs.str("riseup_cert", "")
        val expiry = certExpiryMs(cert)
        if (forceFreshCert || cert.isBlank() ||
            expiry < System.currentTimeMillis() + 7L * 24 * 3600_000) {
            LogStore.net("Riseup: گرفتن گواهی ناشناس (بدون حساب و کلید)…")
            val fresh = fetchApi("/3/cert", timeout, proxyPort)
            if (fresh != null && fresh.contains("BEGIN CERTIFICATE")) {
                cert = fresh
                Prefs.setStr("riseup_cert", cert)
            } else if (cert.isBlank()) {
                LogStore.error("NET",
                    "Riseup: گواهی ناشناس گرفته نشد؛ سرورش در دسترس نیست")
                return@withContext null
            } else LogStore.net(
                "Riseup: گواهی تازه گرفته نشد؛ از گواهی ذخیره‌شده استفاده می‌شود")
        }
        val certBlock = Regex(
            "(?s)-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----")
            .find(cert)?.value ?: return@withContext null
        val keyBlock = Regex(
            "(?s)-----BEGIN (?:[A-Z ]*)PRIVATE KEY-----.*?-----END (?:[A-Z ]*)PRIVATE KEY-----")
            .find(cert)?.value ?: return@withContext null
        // Gateways, optionally filtered to the chosen country.
        val root = try { JSONObject(eip) } catch (_: Throwable) { null }
            ?: return@withContext null
        val locations = root.optJSONObject("locations")
        val wantCountry = Prefs.str("riseup_country", "").trim().uppercase()
        data class Gw(val ip: String, val host: String, val loc: String,
                      val cc: String)
        val gateways = mutableListOf<Gw>()
        val arr = root.optJSONArray("gateways")
        if (arr != null) for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val ip = g.optString("ip_address")
            val loc = g.optString("location")
            val cc = locations?.optJSONObject(loc)
                ?.optString("country_code")?.uppercase() ?: ""
            if (ip.isNotBlank()) gateways += Gw(
                ip, g.optString("host"), loc, cc)
        }
        if (gateways.isEmpty()) {
            LogStore.error("NET", "Riseup: در لیست سرور، گیت‌وی نیست")
            return@withContext null
        }
        val chosen = gateways.filter {
            wantCountry.isBlank() || it.cc == wantCountry
        }.ifEmpty {
            LogStore.error("NET",
                "Riseup: کشور $wantCountry گیت‌وی ندارد؛ خودکار انتخاب می‌شود")
            gateways
        }
        // One gateway per attempt (LEAP-like): rotate deterministically
        // so retries really try another gateway/transport.
        val pool = chosen.sortedBy { it.host }
        val chosenOne = listOf(pool[candidate.mod(pool.size)])
        val protoPref = Prefs.str("riseup_proto", "auto")
        val remotes = StringBuilder()
        for (g in chosenOne) {
            LogStore.net("Riseup: گیت‌وی ${g.host} (${g.loc} ${g.cc})")
            when (protoPref) {
                // Iran order: TCP/80 and UDP/53 first, 1194 last
                // (fingerprintable/filtered). One remote per profile
                // chosen by candidate rotation across attempts.
                "udp" -> remotes.append("remote ${g.ip} 53 udp\n")
                "tcp" -> remotes.append("remote ${g.ip} 80 tcp\n")
                else -> remotes.append(when (candidate.mod(4)) {
                    0 -> "remote ${g.ip} 80 tcp\n"
                    1 -> "remote ${g.ip} 53 udp\n"
                    2 -> "remote ${g.ip} 53 tcp\n"
                    else -> "remote ${g.ip} 1194 tcp\n"
                })
            }
        }
        val ovpnCfg = root.optJSONObject("openvpn_configuration")
        val cipher = ovpnCfg?.optString("data-ciphers")?.ifBlank { null }
            ?: ovpnCfg?.optString("cipher")?.ifBlank { null }
            ?: "AES-256-GCM"
        val auth = ovpnCfg?.optString("auth")?.ifBlank { null } ?: "SHA512"
        """
client
dev tun
proto udp
${remotes}data-ciphers $cipher
auth $auth
tls-cipher TLS-ECDHE-ECDSA-WITH-AES-256-GCM-SHA384
tls-version-min 1.2
keepalive 10 30
verify-x509-name ${chosenOne.first().host} name
<ca>
$CA_PEM
</ca>
<cert>
$certBlock
</cert>
<key>
$keyBlock
</key>
""".trimIndent() + "\n"
    }
}

/** WayOut STUN opener (own code): two STUN binding requests over UDP
 *  before the QUIC/MASQUE handshake. Best-effort; failure is logged,
 *  never faked as success. */
object StunOpener {
    fun open() {
        try {
            val addr = InetAddress.getByName("stun.cloudflare.com")
            DatagramSocket().use { sock ->
                sock.soTimeout = 1_500
                repeat(2) {
                    val req = ByteArray(20)
                    req[0] = 0; req[1] = 1 // binding request
                    req[4] = 0x21; req[5] = 0x12; req[6] = 0xA4.toByte()
                    req[7] = 0x42 // magic cookie
                    Random.nextBytes(req, 8, 20)
                    sock.send(DatagramPacket(req, req.size, addr, 3478))
                    try {
                        val buf = ByteArray(512)
                        sock.receive(DatagramPacket(buf, buf.size))
                    } catch (_: Throwable) { /* opener only */ }
                }
            }
            LogStore.net("WayOut: STUN opener فرستاده شد (قبل از ماسک HTTP/3)")
        } catch (t: Throwable) {
            LogStore.error("NET", "WayOut: STUN opener نشد: ${t.message}")
        }
    }
}

/**
 * Encrypted on-device secret storage (Android Keystore AES-GCM).
 * Used for the Geph account code created in-app: the code never sits
 * in plain prefs and is never logged.
 */
object SecretStore {
    private const val ALIAS = "kurd_vpn_secret"

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        (ks.getEntry(ALIAS, null) as?
            java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder(
            ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(
                android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(
                android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gen.generateKey()
    }

    fun put(prefKey: String, value: String): Boolean = try {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = android.util.Base64.encodeToString(
            iv + ct, android.util.Base64.NO_WRAP)
        // v6.8.4: commit() + readback, so a created Geph account
        // is really on disk before we tell the user it is saved.
        Prefs.setStrSync(prefKey, "enc1:$blob") &&
            get(prefKey) == value
    } catch (t: Throwable) {
        LogStore.error("NET", "ذخیرهٔ رمزنگاری‌شده نشد: ${t.message}")
        false
    }

    fun get(prefKey: String): String {
        val raw = Prefs.str(prefKey, "")
        if (!raw.startsWith("enc1:")) return raw
        return try {
            val blob = android.util.Base64.decode(
                raw.removePrefix("enc1:"), android.util.Base64.NO_WRAP)
            val iv = blob.copyOfRange(0, 12)
            val ct = blob.copyOfRange(12, blob.size)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(),
                javax.crypto.spec.GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (t: Throwable) {
            LogStore.error("NET", "خواندن راز ذخیره‌شده نشد: ${t.message}")
            ""
        }
    }
}
