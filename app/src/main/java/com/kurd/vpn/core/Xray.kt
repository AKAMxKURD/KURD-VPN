package com.kurd.vpn.core

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import javax.net.ssl.HttpsURLConnection

/**
 * Real Xray-core (XTLS/Xray-core, MPL-2.0) run as a child process from
 * nativeLibraryDir (libxray.so, downloaded at build time from the official
 * GitHub release). It exposes a local SOCKS5 inbound; the TUN is bridged to
 * it by hev-socks5-tunnel exactly like aether. Configs come from share links
 * (vless/vmess/trojan/ss), WireGuard .conf files (Proton/Windscribe) or the
 * free-config pool. Nothing here fakes a connection: "connected" needs the
 * SOCKS port answering, and the service then verifies real traffic.
 */
object Xray {
    @Volatile private var process: Process? = null
    @Volatile var lastConfigName: String = ""
        private set

    fun binary(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libxray.so")
    fun isInstalled(ctx: Context): Boolean = binary(ctx).exists() && binary(ctx).length() > 1_000_000

    data class Parsed(
        val name: String,
        val protocol: String,
        val address: String,
        val port: Int,
        val outbound: JSONObject,
        val link: String,
    )

    // ---------------- link parsing ----------------

    fun parseLink(raw: String): Parsed? {
        val link = raw.trim()
        return try {
            when {
                link.startsWith("vless://") -> parseVless(link)
                link.startsWith("vmess://") -> parseVmess(link)
                link.startsWith("trojan://") -> parseTrojan(link)
                link.startsWith("ss://") -> parseShadowsocks(link)
                else -> null
            }
        } catch (e: Exception) {
            LogStore.error("NET", "parse config: ${e.message}")
            null
        }
    }

    private fun queryParams(q: String?): Map<String, String> =
        q.orEmpty().split("&").filter { it.contains("=") }.associate {
            val (k, v) = it.split("=", limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }

    private fun streamSettings(p: Map<String, String>, defaultSecurity: String): JSONObject {
        val net = when (p["type"]?.lowercase()) {
            "ws" -> "ws"; "grpc" -> "grpc"; "xhttp", "splithttp" -> "xhttp"
            "httpupgrade" -> "httpupgrade"; "h2", "http" -> "h2"; else -> "tcp"
        }
        val security = p["security"]?.lowercase() ?: defaultSecurity
        val ss = JSONObject().put("network", net).put("security", security)
        when (net) {
            "ws" -> ss.put("wsSettings", JSONObject()
                .put("path", p["path"] ?: "/")
                .put("headers", JSONObject().put("Host", p["host"] ?: p["sni"] ?: "")))
            "grpc" -> ss.put("grpcSettings", JSONObject()
                .put("serviceName", p["serviceName"] ?: p["path"] ?: ""))
            "xhttp" -> ss.put("xhttpSettings", JSONObject()
                .put("path", p["path"] ?: "/").put("host", p["host"] ?: ""))
            "httpupgrade" -> ss.put("httpupgradeSettings", JSONObject()
                .put("path", p["path"] ?: "/").put("host", p["host"] ?: ""))
        }
        when (security) {
            "tls" -> ss.put("tlsSettings", JSONObject()
                .put("serverName", p["sni"] ?: p["host"] ?: "")
                .put("fingerprint", p["fp"] ?: "chrome")
                .put("allowInsecure", p["allowInsecure"] == "1"))
            "reality" -> ss.put("realitySettings", JSONObject()
                .put("serverName", p["sni"] ?: "")
                .put("fingerprint", p["fp"] ?: "chrome")
                .put("publicKey", p["pbk"] ?: "")
                .put("shortId", p["sid"] ?: ""))
        }
        return ss
    }

    private fun parseVless(link: String): Parsed {
        val body = link.removePrefix("vless://")
        val name = URLDecoder.decode(body.substringAfter("#", "VLESS"), "UTF-8")
        val main = body.substringBefore("#")
        val uuid = main.substringBefore("@")
        val hostPort = main.substringAfter("@").substringBefore("?")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val p = queryParams(main.substringAfter("?", ""))
        val user = JSONObject().put("id", uuid).put("encryption", p["encryption"] ?: "none")
        if (!p["flow"].isNullOrBlank()) user.put("flow", p["flow"])
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", JSONArray().put(
                JSONObject().put("address", host).put("port", port)
                    .put("users", JSONArray().put(user)))))
            .put("streamSettings", streamSettings(p, "none"))
        return Parsed(name, "vless", host, port, outbound, link)
    }

    private fun parseVmess(link: String): Parsed {
        val b64 = link.removePrefix("vmess://").substringBefore("#")
        val json = JSONObject(String(Base64.decode(b64, Base64.DEFAULT)))
        val host = json.optString("add"); val port = json.optInt("port")
        val p = mapOf(
            "type" to json.optString("net", "tcp"), "security" to json.optString("tls", "none"),
            "host" to json.optString("host"), "path" to json.optString("path"),
            "sni" to json.optString("sni", json.optString("host")),
        )
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "vmess")
            .put("settings", JSONObject().put("vnext", JSONArray().put(
                JSONObject().put("address", host).put("port", port)
                    .put("users", JSONArray().put(JSONObject()
                        .put("id", json.optString("id"))
                        .put("alterId", json.optInt("aid", 0))
                        .put("security", json.optString("scy", "auto")))))))
            .put("streamSettings", streamSettings(p, "none"))
        return Parsed(json.optString("ps", "VMess"), "vmess", host, port, outbound, link)
    }

    private fun parseTrojan(link: String): Parsed {
        val body = link.removePrefix("trojan://")
        val name = URLDecoder.decode(body.substringAfter("#", "Trojan"), "UTF-8")
        val main = body.substringBefore("#")
        val password = URLDecoder.decode(main.substringBefore("@"), "UTF-8")
        val hostPort = main.substringAfter("@").substringBefore("?")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val p = queryParams(main.substringAfter("?", ""))
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", host).put("port", port).put("password", password))))
            .put("streamSettings", streamSettings(p, "tls"))
        return Parsed(name, "trojan", host, port, outbound, link)
    }

    private fun parseShadowsocks(link: String): Parsed {
        val body = link.removePrefix("ss://")
        val name = URLDecoder.decode(body.substringAfter("#", "Shadowsocks"), "UTF-8")
        val main = body.substringBefore("#").substringBefore("?")
        val (method, password, host, port) = if (main.contains("@")) {
            val userInfo = main.substringBeforeLast("@")
            val hostPort = main.substringAfterLast("@")
            val decoded = try {
                String(Base64.decode(userInfo, Base64.DEFAULT or Base64.NO_WRAP))
            } catch (_: Exception) { URLDecoder.decode(userInfo, "UTF-8") }
            listOf(decoded.substringBefore(":"), decoded.substringAfter(":"),
                hostPort.substringBeforeLast(":").trim('[', ']'),
                hostPort.substringAfterLast(":"))
        } else {
            val decoded = String(Base64.decode(main, Base64.DEFAULT or Base64.NO_WRAP))
            val cred = decoded.substringBeforeLast("@")
            val hostPort = decoded.substringAfterLast("@")
            listOf(cred.substringBefore(":"), cred.substringAfter(":"),
                hostPort.substringBeforeLast(":").trim('[', ']'),
                hostPort.substringAfterLast(":"))
        }
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", host).put("port", port.toInt())
                    .put("method", method).put("password", password))))
        return Parsed(name, "shadowsocks", host, port.toInt(), outbound, link)
    }

    /** WireGuard .conf (Proton / Windscribe / Mullvad official file) -> Xray outbound. */
    fun parseWireGuardConf(conf: String, name: String = "WireGuard"): Parsed? {
        return try {
            fun field(key: String): String =
                Regex("(?im)^\\s*$key\\s*=\\s*(.+)$").find(conf)?.groupValues?.get(1)?.trim() ?: ""
            val privateKey = field("PrivateKey")
            val address = field("Address").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val publicKey = field("PublicKey")
            val endpoint = field("Endpoint")
            val preshared = field("PresharedKey")
            if (privateKey.isBlank() || publicKey.isBlank() || endpoint.isBlank()) return null
            val host = endpoint.substringBeforeLast(":").trim('[', ']')
            val port = endpoint.substringAfterLast(":").toIntOrNull() ?: 51820
            val peer = JSONObject().put("publicKey", publicKey).put("endpoint", endpoint)
                .put("allowedIPs", JSONArray().put("0.0.0.0/0").put("::/0"))
            if (preshared.isNotBlank()) peer.put("preSharedKey", preshared)
            val outbound = JSONObject().put("tag", "proxy").put("protocol", "wireguard")
                .put("settings", JSONObject()
                    .put("secretKey", privateKey)
                    .put("address", JSONArray(address.ifEmpty { listOf("10.0.0.2/32") }))
                    .put("peers", JSONArray().put(peer))
                    .put("mtu", field("MTU").toIntOrNull() ?: 1280))
            Parsed(name, "wireguard", host, port, outbound, conf)
        } catch (e: Exception) {
            LogStore.error("NET", "wireguard conf: ${e.message}"); null
        }
    }

    fun parseAny(text: String): Parsed? {
        val t = text.trim()
        return if (t.contains("[Interface]")) parseWireGuardConf(t) else parseLink(t)
    }

    // ---------------- process ----------------

    fun validDns(v: String): String =
        if (v.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) &&
            v.split(".").all { (it.toIntOrNull() ?: 999) in 0..255 }) v else "1.1.1.1"

    private fun buildConfig(
        outbound: JSONObject, port: Int, dnsOverride: String = "",
    ): JSONObject {
        val sniffing = Prefs.bool("sniffing", true)
        val dns = validDns(dnsOverride.ifBlank { Prefs.dnsServer })
        return JSONObject()
            .put("log", JSONObject().put("loglevel", Prefs.str("log_level", "warning")))
            .put("inbounds", JSONArray().put(JSONObject()
                .put("tag", "socks-in")
                .put("listen", if (Prefs.lanShare) "0.0.0.0" else "127.0.0.1")
                .put("port", port)
                .put("protocol", "socks")
                .put("settings", JSONObject().put("udp", true))
                .put("sniffing", JSONObject().put("enabled", sniffing)
                    .put("destOverride", JSONArray().put("http").put("tls")))))
            .put("outbounds", JSONArray().put(outbound)
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom")))
            .put("dns", JSONObject().put("servers", JSONArray()
                .put(dns).put("1.1.1.1")))
    }

    suspend fun start(
        ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean = { false },
    ): Result<Unit> = startWithOutbound(ctx, parsed.outbound, port, parsed.name, "", cancelled)

    /**
     * Direct / anti-SNI / anti-sanction DNS: freedom outbound, no server.
     * IP stays Iranian — said honestly in UI. For DNS mode the TUN is a full
     * tunnel and [dnsOverride] (the anti-sanction server) is the tunnel DNS,
     * so DNS really resolves there while traffic itself goes direct.
     */
    suspend fun startDirect(
        ctx: Context, port: Int, dnsOverride: String = "",
        cancelled: () -> Boolean = { false },
    ): Result<Unit> =
        startWithOutbound(ctx, JSONObject().put("tag", "proxy").put("protocol", "freedom")
            .put("settings", JSONObject().put("domainStrategy", "UseIP")),
            port, "direct", dnsOverride, cancelled)

    private suspend fun startWithOutbound(
        ctx: Context, outbound: JSONObject, port: Int, name: String,
        dnsOverride: String = "", cancelled: () -> Boolean = { false },
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ Xray داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        delay(300)
        lastConfigName = name
        val dir = File(ctx.filesDir, "xray").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        cfg.writeText(buildConfig(outbound, port, dnsOverride).toString())
        LogStore.net("شروع هستهٔ Xray: $name روی پورت $port")
        try {
            val pb = ProcessBuilder(binary(ctx).absolutePath, "run", "-c", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
            val p = pb.start()
            process = p
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val lvl = if (line.contains("error", true) || line.contains("fail", true))
                            "error" else "info"
                        LogStore.add("NET", line.take(300), lvl)
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ Xray متوقف شد (کد ${p.exitValue()}). کانفیگ را بررسی کن و لاگ را ببین."))
                }
                if (Aether.socksReady(port)) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (Xray)")
                    return@withContext Result.success(Unit)
                }
                delay(500)
            }
            stop()
            Result.failure(IllegalStateException("هستهٔ Xray در ۳۰ ثانیه آماده نشد."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Synchronous stop: destroy, wait, force-kill, wait. Call off the UI thread. */
    fun stop() {
        val p = process ?: return
        process = null
        try { p.destroy() } catch (_: Exception) {}
        try {
            if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        } catch (_: Exception) {}
    }

    fun isRunning(): Boolean = process?.isAlive == true
}

/**
 * Free-config pool: fetches public subscription files, parses links, and
 * real-tests them (TCP connect to the server). Only a config that answered
 * is offered for connection; the final proof is traffic through the tunnel.
 */
object Pool {
    data class Entry(val parsed: Xray.Parsed, var pingMs: Long = -1)

    @Volatile var entries: List<Entry> = emptyList()
        private set
    @Volatile var lastFetch: Long = 0
        private set

    /** User-editable subscription URLs (one per line). Defaults are public aggregators. */
    fun subscriptionUrls(): List<String> {
        val custom = Prefs.str("pool_subs", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return custom.ifEmpty {
            listOf(
                "https://raw.githubusercontent.com/Alirewa/V2ray-Configs/main/sub.txt",
                "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/sub.txt",
            )
        }
    }

    suspend fun fetch(): Result<Int> = withContext(Dispatchers.IO) {
        val links = LinkedHashSet<String>()
        var ok = 0
        for (url in subscriptionUrls()) {
            try {
                val body = httpGet(url) ?: continue
                ok++
                val text = if (body.contains("://")) body else try {
                    String(Base64.decode(body.replace("\\s".toRegex(), ""), Base64.DEFAULT))
                } catch (_: Exception) { body }
                text.lineSequence().map { it.trim() }
                    .filter { it.startsWith("vless://") || it.startsWith("vmess://") ||
                        it.startsWith("trojan://") || it.startsWith("ss://") }
                    .take(400).forEach { links.add(it) }
            } catch (e: Exception) {
                LogStore.error("NET", "pool fetch $url: ${e.message}")
            }
        }
        if (ok == 0) return@withContext Result.failure(
            IllegalStateException("هیچ اشتراکی دانلود نشد. اینترنت یا آدرس اشتراک را بررسی کن."))
        val parsed = links.mapNotNull { Xray.parseLink(it) }.take(300)
        entries = parsed.map { Entry(it) }
        lastFetch = System.currentTimeMillis()
        LogStore.net("استخر کانفیگ: ${entries.size} کانفیگ گرفته شد")
        Result.success(entries.size)
    }

    /** Real TCP test of the fastest-looking entries; returns sorted alive list. */
    suspend fun test(limit: Int = 60): List<Entry> = coroutineScope {
        val sample = entries.shuffled().take(limit)
        sample.map { e ->
            async(Dispatchers.IO) {
                e.pingMs = tcpPing(e.parsed.address, e.parsed.port)
                e
            }
        }.awaitAll().filter { it.pingMs >= 0 }.sortedBy { it.pingMs }
    }

    fun tcpPing(host: String, port: Int, timeoutMs: Int = 4000): Long = try {
        val t0 = System.currentTimeMillis()
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        System.currentTimeMillis() - t0
    } catch (_: Exception) { -1L }

    private fun httpGet(url: String): String? {
        val conn = URL(url).openConnection() as HttpsURLConnection
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", "KURD-VPN")
        if (conn.responseCode != 200) { conn.disconnect(); return null }
        val body = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        return body
    }
}
