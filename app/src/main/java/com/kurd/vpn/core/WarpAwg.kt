package com.kurd.vpn.core

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import java.security.KeyPairGenerator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * v6.11.18 (akma): «ساخت کانفیگ خودکار» for AmneziaWG, like the
 * Amnezia config-generator sites. Registers a FRESH Cloudflare WARP
 * device through the official WARP client API with our own code and
 * builds an AmneziaWG .conf from the answer. Only client-side junk
 * params that need no server support are used (Jc/Jmin/Jmax; S1-S4=0,
 * H1-H4=1-4 = plain WireGuard headers), so the config talks to the
 * standard WARP peer. Private keys are never logged.
 *
 * Registration POST goes to the official Cloudflare client API.
 * When local DNS is poisoned/filtered (fake 10.10.x.x answers)
 * and the plain request cannot even connect, it is retried to a
 * DoH-resolved IPv4 with SNI + hostname verification.
 */
object WarpAwg {

    private fun keyPair(): Pair<String, String>? = try {
        val kp = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val priv = kp.private.encoded.takeLast(32).toByteArray()
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = (priv[31].toInt() and 127).toByte()
        priv[31] = (priv[31].toInt() or 64).toByte()
        val pub = kp.public.encoded.takeLast(32).toByteArray()
        Base64.encodeToString(priv, Base64.NO_WRAP) to
            Base64.encodeToString(pub, Base64.NO_WRAP)
    } catch (_: Throwable) { null }


    // ---------------- DoH fallback ----------------
    private fun isFakeIp(ip: String): Boolean {
        val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 })
            return true
        return parts[0] == 10 || parts[0] == 127 || parts[0] == 0 ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 169 && parts[1] == 254) ||
            (parts[0] == 100 && parts[1] in 64..127) ||
            parts[0] >= 224
    }

    private fun isIpv4(host: String): Boolean =
        host.split(".").let { it.size == 4 &&
            it.all { s -> s.toIntOrNull() in 0..255 } }

    /** One HTTPS request to a numeric IPv4 with SNI + hostname
     *  verification. Returns (code, body) or null. */
    private fun httpsRaw(
        ip: String, sni: String, method: String, path: String,
        headers: Map<String, String>, body: String?,
        connectMs: Int = 8_000, readMs: Int = 20_000,
    ): Pair<Int, String>? {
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
            val payload = body?.toByteArray(Charsets.UTF_8)
            val head = StringBuilder()
                .append("$method $path HTTP/1.1\r\n")
                .append("Host: $sni\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
            for ((k, v) in headers)
                head.append("$k: $v\r\n")
            if (payload != null)
                head.append("Content-Length: ${payload.size}\r\n")
            head.append("\r\n")
            ssl.outputStream.write(
                head.toString().toByteArray(Charsets.US_ASCII))
            if (payload != null) ssl.outputStream.write(payload)
            ssl.outputStream.flush()
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            val input = ssl.inputStream
            while (buf.size() <= 1_000_000) {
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
            var respBody = bytes.copyOfRange(
                headEnd + 4, bytes.size)
            if (headText.lowercase()
                    .contains("transfer-encoding: chunked"))
                respBody = dechunk(respBody)
            return code to respBody.toString(Charsets.UTF_8)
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
                val r = httpsRaw(ip, sni, "GET", path,
                    mapOf("Accept" to "application/dns-json"),
                    null, connectMs = 4_000, readMs = 5_000)
                    ?: continue
                if (r.first !in 200..299) continue
                val answers = JSONObject(r.second)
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

    /** Registration POST via DoH-resolved IPv4 (fallback when
     *  the plain request cannot connect at all). The body holds
     *  only the fresh public key; nothing here is logged. */
    private fun registerViaDoh(body: String): String? {
        val host = "api.cloudflareclient.com"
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
            val r = httpsRaw(ip, host, "POST", "/v0a2158/reg",
                mapOf(
                    "Content-Type" to "application/json",
                    "User-Agent" to "okhttp/3.12.1",
                    "CF-Client-Version" to "a-6.33-3596",
                ), body) ?: continue
            if (r.first in 200..299 && r.second.isNotBlank())
                return r.second
            LogStore.error("NET", "ساخت کانفیگ WARP: کلادفلر " +
                "با آدرس واقعی هم جواب نداد (کد ${r.first})")
        }
        return null
    }

    /** Returns (name, configText) or throws with a Persian message. */
    suspend fun createConfig(): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val (priv, pub) = keyPair() ?: throw IllegalStateException(
                "ساخت کلید روی این گوشی نشد")
            val tos = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())
            val body = JSONObject()
                .put("key", pub)
                .put("install_id", "")
                .put("fcm_token", "")
                .put("tos", tos)
                .put("model", "Android")
                .put("serial_number", "")
                .put("locale", "en_US")
                .put("type", "Android")
                .toString()
            val conn = (URL(
                "https://api.cloudflareclient.com/v0a2158/reg")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "okhttp/3.12.1")
                setRequestProperty("CF-Client-Version", "a-6.33-3596")
            }
            val text = try {
                conn.outputStream.use { it.write(body.toByteArray()) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream
                    else conn.errorStream
                val resp = stream?.bufferedReader()?.readText() ?: ""
                if (code !in 200..299) throw IllegalStateException(
                    "کلادفلر جواب نداد (کد $code)؛ اینترنت را چک کن و دوباره بزن")
                resp
            } catch (e: IllegalStateException) {
                throw e
            } catch (t: Throwable) {
                // Plain request could not even connect: local
                // DNS may be poisoned. Retry to a DoH-resolved
                // IPv4 with verified TLS before giving up.
                LogStore.net("ساخت کانفیگ WARP: اتصال مستقیم " +
                    "به کلادفلر نشد؛ با آدرس واقعی (DoH) " +
                    "دوباره امتحان می‌شود")
                registerViaDoh(body) ?: throw IllegalStateException(
                    "به کلادفلر وصل نشد؛ اینترنت را چک کن و دوباره بزن")
            } finally {
                conn.disconnect()
            }
            // v6.12.0: the API answer shape varies (result.config
            // vs config vs top-level fields); akma's phone created
            // a working config yet saw «جواب کلادفلر کامل نبود».
            // Accept every real shape; fail only when the fields
            // a config truly needs are absent.
            val root = try { JSONObject(text) } catch (_: Throwable) {
                throw IllegalStateException(
                    "جواب کلادفلر خوانده نشد؛ دوباره بزن")
            }
            val cfg = root.optJSONObject("result")
                ?.optJSONObject("config")
                ?: root.optJSONObject("config")
                ?: root.optJSONObject("result")
                ?: root
            val addresses = cfg.optJSONObject("interface")
                ?.optJSONObject("addresses")
            val v4 = addresses?.optString("v4")?.trim()
                ?.substringBefore('/')?.trim().orEmpty()
            val v6 = addresses?.optString("v6")?.trim()
                ?.substringBefore('/')?.trim().orEmpty()
            val peer = cfg.optJSONArray("peers")?.optJSONObject(0)
            val peerPub = peer?.optString("public_key")?.trim()
                .orEmpty()
            val endpointObj = peer?.optJSONObject("endpoint")
            val host = endpointObj?.optString("host")?.trim()
                .orEmpty()
            val epV4 = endpointObj?.optString("v4")?.trim()
                .orEmpty()
            if (v4.isBlank() || peerPub.isBlank()) {
                throw IllegalStateException(
                    "جواب کلادفلر کامل نبود؛ دوباره بزن")
            }
            // Prefer the numeric endpoint (no DNS lookup outside the
            // tunnel); the API sometimes returns port 0 there, so take
            // the real port from the host field.
            val port = host.substringAfterLast(':', "2408")
                .toIntOrNull()?.takeIf { it in 1..65535 } ?: 2408
            val epIp = epV4.substringBeforeLast(':')
                .takeIf { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) }
            val endpoint = if (epIp != null) "$epIp:$port"
                else host.ifBlank { "engage.cloudflareclient.com:2408" }
            val addr = if (v6.isNotBlank()) "$v4/32, $v6/128"
                else "$v4/32"
            val conf = buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = $priv")
                appendLine("Address = $addr")
                appendLine("DNS = 1.1.1.1, 1.0.0.1")
                appendLine("MTU = 1280")
                appendLine("Jc = 4")
                appendLine("Jmin = 40")
                appendLine("Jmax = 70")
                appendLine("S1 = 0")
                appendLine("S2 = 0")
                appendLine("S3 = 0")
                appendLine("S4 = 0")
                appendLine("H1 = 1")
                appendLine("H2 = 2")
                appendLine("H3 = 3")
                appendLine("H4 = 4")
                appendLine()
                appendLine("[Peer]")
                appendLine("PublicKey = $peerPub")
                appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
                appendLine("Endpoint = $endpoint")
                append("PersistentKeepalive = 25")
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(Date())
            LogStore.net("کانفیگ خودکار WARP برای AmneziaWG ساخته شد ✅")
            "خودکار WARP $stamp" to conf
        }

    /**
     * The free AmneziaWG set (akma ordered free servers INSIDE
     * AmneziaWG). Research 2026-12-31: no public free AWG
     * server list exists anywhere — AWG is self-hosted, and
     * Amnezia's own free key works only in the official
     * AmneziaVPN app, not as an AWG .conf. The one real free
     * route every generator uses is a fresh Cloudflare WARP
     * device packed as an AWG .conf (junk packets only;
     * S/H stay plain-WireGuard values because Cloudflare is a
     * standard WireGuard peer). One registration, several
     * endpoint/port + junk variants, so connect can try them
     * one by one when one endpoint is filtered. Same key and
     * address in all variants: only one runs at a time.
     * Country is whatever WARP really exits as, measured
     * after connect — never promised here.
     */
    suspend fun createConfigs(): List<Pair<String, String>> {
        val (_, base) = createConfig()
        val origEndpoint = Regex("(?im)^\\s*Endpoint\\s*=\\s*(\\S+)")
            .find(base)?.groupValues?.get(1).orEmpty()
        // v6.13.61: variants truly differ (endpoint IP:port,
        // junk, MTU descending <=1280, DNS, keepalive).
        // Variant 1 is the proven base config UNCHANGED
        // (API endpoint, 4/40/70, 1280, 1.1.1.1+1.0.0.1, 25);
        // S1-S4=0 / H1-H4=1-4 stay in every variant.
        data class Variant(
            val endpoint: String, val jc: Int, val jmin: Int,
            val jmax: Int, val mtu: Int, val dns: String,
            val keepalive: Int)
        val variants = listOf(
            Variant(origEndpoint, 4, 40, 70, 1280,
                "1.1.1.1, 1.0.0.1", 25),
            Variant("162.159.193.1:500", 8, 55, 140, 1264,
                "1.0.0.1, 1.1.1.1", 20),
            Variant("188.114.96.1:1701", 6, 30, 90, 1248,
                "1.1.1.1", 30),
            Variant("188.114.97.1:4500", 10, 40, 120, 1232,
                "1.0.0.1", 15),
            Variant("162.159.192.1:4443", 5, 50, 100, 1216,
                "1.1.1.1, 9.9.9.9", 35),
        )
        fun setLine(conf: String, key: String, value: String): String =
            if (Regex("(?im)^\\s*$key\\s*=").containsMatchIn(conf))
                conf.replace(Regex("(?im)^\\s*$key\\s*=.*$"),
                    "$key = $value")
            else conf + "\n$key = $value"
        val out = variants.mapIndexed { i, v ->
            var conf = base
            if (i > 0) {
                conf = setLine(conf, "Endpoint", v.endpoint)
                conf = setLine(conf, "Jc", v.jc.toString())
                conf = setLine(conf, "Jmin", v.jmin.toString())
                conf = setLine(conf, "Jmax", v.jmax.toString())
                conf = setLine(conf, "MTU", v.mtu.toString())
                conf = setLine(conf, "DNS", v.dns)
                conf = setLine(conf, "PersistentKeepalive",
                    v.keepalive.toString())
            }
            val name = "رایگان WARP-AWG ${i + 1}" +
                if (v.endpoint.isNotBlank())
                    " (${v.endpoint})" else ""
            name to conf
        }
        LogStore.net("AmneziaWG رایگان: ${out.size} کانفیگ " +
            "خودکار WARP ساخته شد؛ هنگام اتصال یکی‌یکی با " +
            "ترافیک واقعی تست می‌شوند.")
        return out
    }

}
