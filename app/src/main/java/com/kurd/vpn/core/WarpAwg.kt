package com.kurd.vpn.core

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
                throw IllegalStateException(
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
}
