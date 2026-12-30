package com.kurd.vpn.core

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * FreeSocks — free anti-censorship service by the Unredacted
 * non-profit. Free account needs no email/password/card; the
 * official site does a human check and issues a 32-digit
 * account number plus a key/subscription with VLESS+REALITY and
 * VLESS-WS configs (~50 GB/month, free exit in the USA, key
 * about 90 days). The human check is NOT automated or faked
 * here: the user does it on the official site, then pastes the
 * account number and key/subscription URL into the app.
 *
 * Account number, key, subscription URL AND the selected config
 * (`config_freesocks`) are stored encrypted (SecretStore) and
 * are never logged. A plain-text `config_freesocks` left by an
 * older version is migrated to encrypted storage on first read
 * ([migratePlainConfig]).
 *
 * API CHANGE for other workers: read the selected config via
 * [FreeSocks.config] (or SecretStore.get("config_freesocks")),
 * NOT Prefs.str("config_freesocks") — the raw pref now holds an
 * "enc1:..." blob. KurdVpnService's generic config_<id> read
 * and any UI "has config" check must special-case freesocks.
 */
object FreeSocks {
    const val SIGNUP_URL = "https://freesocks.org/"
    private const val ACCOUNT_KEY = "freesocks_account"
    private const val SUB_KEY = "freesocks_sub"
    private const val LINKS_KEY = "freesocks_links"
    private const val CONFIG_KEY = "config_freesocks"

    fun accountNumber(): String = SecretStore.get(ACCOUNT_KEY)
    fun subscription(): String = SecretStore.get(SUB_KEY)
    fun hasAccount(): Boolean = accountNumber().isNotBlank()

    /** Selected config link, decrypted. Migrates a plain-text
     *  value from older versions to encrypted storage first. */
    fun config(): String {
        migratePlainConfig()
        return SecretStore.get(CONFIG_KEY)
    }

    fun hasConfig(): Boolean = config().isNotBlank()

    /** Encrypt a plain-text config_freesocks in place. No-op
     *  when already encrypted or absent. */
    fun migratePlainConfig() {
        val raw = Prefs.str(CONFIG_KEY, "")
        if (raw.isNotBlank() && !raw.startsWith("enc1:")) {
            if (SecretStore.put(CONFIG_KEY, raw))
                LogStore.net("FreeSocks: کانفیگ ذخیره‌شده " +
                    "رمزنگاری شد ✅")
        }
    }

    /** Stable hashed device id for the one-device free key
     *  (x-hwid); random once, stored encrypted, never logged. */
    private fun hwid(): String {
        val saved = SecretStore.get("freesocks_hwid")
        if (saved.isNotBlank()) return saved
        val v = java.util.UUID.randomUUID().toString()
            .replace("-", "")
        SecretStore.put("freesocks_hwid", v)
        return v
    }

    /** Days of the 90-day idle window left; -1 unknown. An
     *  actively used key does not expire. */
    fun daysLeft(): Long {
        val at = Prefs.long("freesocks_saved_at", 0L)
        if (at <= 0L) return -1L
        val left = at + 90L * 24 * 3600_000L -
            System.currentTimeMillis()
        return if (left <= 0L) 0L else left / (24 * 3600_000L)
    }

    fun saveAccount(number: String): Boolean {
        val v = number.trim().replace(" ", "").replace("-", "")
        if (!v.matches(Regex("""\d{16,40}"""))) return false
        return SecretStore.put(ACCOUNT_KEY, v)
    }

    private fun linksFrom(text: String): List<String> {
        val body = if (text.contains("://")) text else try {
            String(Base64.decode(
                text.replace("\\s".toRegex(), ""), Base64.DEFAULT))
        } catch (_: Throwable) { text }
        return body.lineSequence().map { it.trim() }
            .filter {
                it.startsWith("vless://") || it.startsWith("vmess://") ||
                    it.startsWith("trojan://") || it.startsWith("ss://")
            }
            .distinct().take(50).toList()
    }

    // ---------------- DoH fallback fetch ----------------
    // Filtered local DNS can kill the plain subscription fetch
    // (fake 10.10.x.x answers). Fallback: resolve the host via
    // DoH by IP, then HTTPS to that IPv4 with SNI + hostname
    // verification. Headers (incl. x-hwid) go only to the
    // subscription host itself and are never logged; redirects
    // to another host drop the device headers.
    private fun isFakeIp(ip: String): Boolean {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || p.any { it !in 0..255 }) return true
        return p[0] == 10 || p[0] == 127 || p[0] == 0 ||
            (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 192 && p[1] == 168) ||
            (p[0] == 169 && p[1] == 254) ||
            (p[0] == 100 && p[1] in 64..127) ||
            p[0] >= 224
    }

    private fun isIpv4(host: String): Boolean =
        host.split(".").let { it.size == 4 &&
            it.all { s -> s.toIntOrNull() in 0..255 } }

    private fun httpsGetRaw(
        ip: String, sni: String, path: String,
        headers: Map<String, String>,
        connectMs: Int = 8_000, readMs: Int = 20_000,
    ): Pair<Int, Pair<String?, String>>? {
        // Returns (code, location to body).
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(ip, 443), connectMs)
            raw.soTimeout = readMs
            val ssl = SSLContext.getDefault().socketFactory
                .createSocket(raw, sni, 443, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                serverNames = listOf(SNIHostName(sni))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.startHandshake()
            val head = StringBuilder()
                .append("GET $path HTTP/1.1\r\n")
                .append("Host: $sni\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
            for ((k, v) in headers)
                head.append("$k: $v\r\n")
            head.append("\r\n")
            ssl.outputStream.write(
                head.toString().toByteArray(Charsets.US_ASCII))
            ssl.outputStream.flush()
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            val input = ssl.inputStream
            while (buf.size() <= 2_000_000) {
                val n = input.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
            }
            ssl.close()
            val bytes = buf.toByteArray()
            var headEnd = -1
            var i = 0
            while (i + 3 < bytes.size) {
                if (bytes[i] == '\r'.code.toByte() &&
                    bytes[i + 1] == '\n'.code.toByte() &&
                    bytes[i + 2] == '\r'.code.toByte() &&
                    bytes[i + 3] == '\n'.code.toByte()) {
                    headEnd = i; break
                }
                i++
            }
            if (headEnd < 0) return null
            val headText = String(bytes, 0, headEnd,
                Charsets.US_ASCII)
            val code = headText.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            val location = headText.lineSequence()
                .firstOrNull {
                    it.startsWith("location:", ignoreCase = true)
                }?.substringAfter(":")?.trim()
            var body = bytes.copyOfRange(headEnd + 4, bytes.size)
            if (headText.lowercase()
                    .contains("transfer-encoding: chunked"))
                body = dechunk(body)
            return code to (location to
                body.toString(Charsets.UTF_8))
        } catch (_: Throwable) {
            try { raw.close() } catch (_: Throwable) {}
            return null
        }
    }

    private fun dechunk(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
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
            val size = String(raw, pos, eol - pos,
                Charsets.US_ASCII).trim().substringBefore(";")
                .toIntOrNull(16) ?: break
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

    private fun dohResolveIpv4(host: String): List<String> {
        val endpoints = listOf(
            Triple("8.8.8.8", "dns.google",
                "/resolve?name=$host&type=A"),
            Triple("1.1.1.1", "cloudflare-dns.com",
                "/dns-query?name=$host&type=A"),
        )
        for ((ip, sni, path) in endpoints) {
            try {
                val r = httpsGetRaw(ip, sni, path,
                    mapOf("Accept" to "application/dns-json"),
                    connectMs = 4_000, readMs = 5_000) ?: continue
                if (r.first !in 200..299) continue
                val answers = JSONObject(r.second.second)
                    .optJSONArray("Answer") ?: continue
                val ips = mutableListOf<String>()
                for (i in 0 until answers.length()) {
                    val a = answers.optJSONObject(i) ?: continue
                    if (a.optInt("type") == 1) {
                        val data = a.optString("data")
                        if (isIpv4(data) && !isFakeIp(data))
                            ips += data
                    }
                }
                if (ips.isNotEmpty()) return ips.distinct()
            } catch (_: Throwable) {}
        }
        return emptyList()
    }

    /** Subscription fetch via DoH-resolved IPv4. Follows up to
     *  3 redirects; device headers only to the original host. */
    private fun fetchViaDoh(
        url: String, headers: Map<String, String>, depth: Int = 0,
    ): String? {
        val u = try { URL(url) } catch (_: Throwable) { return null }
        if (u.protocol != "https") return null
        val host = u.host ?: return null
        val path = (u.path.ifBlank { "/" }) +
            if (u.query.isNullOrBlank()) "" else "?" + u.query
        var ips = dohResolveIpv4(host)
        if (ips.isEmpty()) {
            ips = try {
                InetAddress.getAllByName(host)
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                    .filter { isIpv4(it) && !isFakeIp(it) }
                    .distinct()
            } catch (_: Throwable) { emptyList() }
        }
        for (ip in ips.take(4)) {
            val r = httpsGetRaw(ip, host, path, headers)
                ?: continue
            val (code, locBody) = r
            val (location, body) = locBody
            if (code in listOf(301, 302, 303, 307, 308) &&
                location != null && depth < 3) {
                val next = try { URL(u, location) }
                    catch (_: Throwable) { return null }
                val nextHeaders = if (next.host == host) headers
                    else headers.filterKeys {
                        it.equals("User-Agent", true) }
                return fetchViaDoh(next.toString(), nextHeaders,
                    depth + 1)
            }
            if (code in 200..299 && body.isNotBlank()) return body
        }
        return null
    }

    /**
     * Accept a pasted subscription URL, a pasted key/config link, or
     * a whole pasted subscription body. Fetches the URL when given
     * (plain fetch first, DoH-resolved IPv4 fallback when local
     * DNS is poisoned), stores the configs encrypted, selects the
     * first VLESS config for Home connect (encrypted, see
     * [config]). Returns config count or throws Persian.
     */
    suspend fun importKey(input: String): Int =
        withContext(Dispatchers.IO) {
            migratePlainConfig()
            val raw = input.trim()
            if (raw.isBlank()) throw IllegalStateException(
                "کلید یا لینک اشتراک FreeSocks را بچسبان")
            val links = when {
                raw.startsWith("http://") ||
                    raw.startsWith("https://") -> {
                    val url = raw.lineSequence().first().trim()
                    // Xray-family UA gets the base64 vless list;
                    // x-hwid satisfies the one-device free key.
                    val headers = mapOf(
                        "User-Agent" to "v2rayNG/1.10.0",
                        "x-hwid" to hwid(),
                        "x-device-os" to "Android",
                    )
                    var body = Pool.fetchText(url, 25_000, headers)
                    if (body.isNullOrBlank()) {
                        LogStore.net("FreeSocks: گرفتن مستقیم " +
                            "لینک اشتراک نشد؛ با آدرس واقعی " +
                            "(DoH) دوباره امتحان می‌شود")
                        body = fetchViaDoh(url, headers)
                    }
                    if (body.isNullOrBlank())
                        throw IllegalStateException(
                            "لینک اشتراک FreeSocks گرفته نشد؛ " +
                                "اینترنت را چک کن و دوباره بزن")
                    if (!SecretStore.put(SUB_KEY, url))
                        throw IllegalStateException(
                            "ذخیرهٔ امن لینک اشتراک نشد؛ دوباره بزن")
                    linksFrom(body)
                }
                else -> linksFrom(raw)
            }
            val usable = links.filter { Xray.parseLink(it) != null }
            if (usable.isEmpty()) throw IllegalStateException(
                "توی این متن کانفیگ VLESS پیدا نشد؛ کلید یا لینک " +
                    "اشتراک را کامل از سایت رسمی کپی کن")
            if (!SecretStore.put(LINKS_KEY, usable.joinToString("\n")))
                throw IllegalStateException(
                    "ذخیرهٔ امن کانفیگ‌ها نشد؛ دوباره بزن")
            // Prefer VLESS+REALITY, then VLESS-WS, then any.
            val best = usable.firstOrNull {
                it.contains("security=reality", ignoreCase = true)
            } ?: usable.firstOrNull {
                it.contains("type=ws", ignoreCase = true)
            } ?: usable.first()
            if (!SecretStore.put(CONFIG_KEY, best))
                throw IllegalStateException(
                    "ذخیرهٔ امن کانفیگ انتخابی نشد؛ دوباره بزن")
            Prefs.setLong("freesocks_saved_at",
                System.currentTimeMillis())
            Prefs.setInt("freesocks_count", usable.size)
            LogStore.net(
                "FreeSocks: ${usable.size} کانفیگ گرفته و ذخیره شد ✅")
            usable.size
        }

    /** Re-fetch configs from the saved subscription URL. */
    suspend fun refresh(): Int {
        val sub = subscription()
        if (sub.isBlank()) throw IllegalStateException(
            "لینک اشتراکی ذخیره نشده؛ اول کلید را وارد کن")
        return importKey(sub)
    }
}
