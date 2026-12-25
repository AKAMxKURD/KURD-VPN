package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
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

    private fun postEmpty(url: String, timeoutMs: Int): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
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
        candidate: Int = 0,
    ): String? = withContext(Dispatchers.IO) {
        val timeout = deadlineMs.coerceIn(5_000L, 20_000L).toInt()
        // Gateway list: fresh first, cached fallback.
        var eip = postEmpty("$API/3/config/eip-service.json", timeout)
        if (eip != null && eip.contains("\"gateways\"")) {
            Prefs.setStr("riseup_eip", eip)
            Prefs.setLong("riseup_eip_at", System.currentTimeMillis())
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
            val fresh = postEmpty("$API/3/cert", timeout)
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
        Prefs.setStr(prefKey, "enc1:$blob")
        true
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
