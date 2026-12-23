package com.kurd.vpn.core

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

/**
 * Real sing-box core (SagerNet/sing-box, GPL-3.0-or-later) run as a child
 * process from nativeLibraryDir (libsingbox.so, downloaded at build time
 * from the official GitHub release, pinned + SHA-256 verified). Same
 * contract as aether/Xray: local SOCKS5 (mixed) inbound, TUN bridged by
 * hev-socks5-tunnel. It complements Xray: TUIC, AnyTLS and full Hysteria2
 * (salamander obfs + port hopping) live here; XHTTP/mKCP stay on Xray.
 * Source of the exact binary: https://github.com/SagerNet/sing-box
 * (version pinned in app/build.gradle.kts).
 */
object SingBox {
    @Volatile private var process: Process? = null
    @Volatile var lastConfigName: String = ""
        private set

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libsingbox.so")
    fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000

    /** Protocols only sing-box can run; config methods route these here. */
    fun isSingBoxOnlyLink(text: String): Boolean {
        val t = text.trim().lowercase()
        return t.startsWith("tuic://") || t.startsWith("hysteria2://") ||
            t.startsWith("hy2://") || t.startsWith("hysteria://") ||
            t.startsWith("anytls://")
    }

    data class Parsed(
        val name: String,
        val protocol: String,
        val address: String,
        val port: Int,
        val outbound: JSONObject?,   // null for WireGuard (endpoint instead)
        val endpoint: JSONObject?,
        val link: String,
    )

    // ---------------- link parsing (our own code) ----------------

    private fun queryParams(q: String?): Map<String, String> =
        q.orEmpty().split("&").filter { it.contains("=") }.associate {
            val (k, v) = it.split("=", limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }

    private fun splitLink(link: String, scheme: String): Triple<String, String, Map<String, String>> {
        val body = link.removePrefix(scheme)
        val name = URLDecoder.decode(body.substringAfter("#", ""), "UTF-8")
        val main = body.substringBefore("#")
        val userInfo = main.substringBeforeLast("@", "")
        val hostPort = main.substringAfterLast("@").substringBefore("?")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val p = queryParams(main.substringAfter("?", ""))
        return Triple(name, userInfo, p + ("_host" to host) + ("_port" to port.toString()))
    }

    private fun tls(p: Map<String, String>, defaultOn: Boolean): JSONObject? {
        val security = p["security"]?.lowercase()
        val on = security == "tls" || security == "reality" || (security == null && defaultOn)
        if (!on) return null
        val host = p["_host"] ?: ""
        val t = JSONObject().put("enabled", true)
            .put("server_name", (p["sni"] ?: p["host"] ?: host).ifBlank { host })
        if (p["allowInsecure"] == "1" || p["insecure"] == "1") t.put("insecure", true)
        val alpn = p["alpn"]
        if (!alpn.isNullOrBlank()) t.put("alpn", JSONArray(alpn.split(",")))
        t.put("utls", JSONObject().put("enabled", true)
            .put("fingerprint", p["fp"] ?: "chrome"))
        if (security == "reality") {
            t.put("reality", JSONObject().put("enabled", true)
                .put("public_key", p["pbk"] ?: "")
                .put("short_id", p["sid"] ?: ""))
        }
        return t
    }

    private fun transport(p: Map<String, String>): JSONObject? =
        when (p["type"]?.lowercase()) {
            // sing-box has no XHTTP transport; parseAny rejects it honestly
            // instead of silently downgrading to plain TCP.
            "ws" -> JSONObject().put("type", "ws")
                .put("path", p["path"] ?: "/")
                .put("headers", JSONObject().put("Host", p["host"] ?: p["sni"] ?: ""))
            "grpc" -> JSONObject().put("type", "grpc")
                .put("service_name", p["serviceName"] ?: p["path"] ?: "")
            "httpupgrade" -> JSONObject().put("type", "httpupgrade")
                .put("path", p["path"] ?: "/").put("host", p["host"] ?: "")
            "h2", "http" -> JSONObject().put("type", "http")
                .put("path", p["path"] ?: "/")
                .put("host", JSONArray().put(p["host"] ?: p["sni"] ?: ""))
            else -> null
        }

    private fun base(type: String, host: String, port: Int): JSONObject =
        JSONObject().put("type", type).put("tag", "proxy")
            .put("server", host).put("server_port", port)

    fun parseAny(text: String): Parsed? {
        val t = text.trim()
        if (t.contains("type=xhttp") || t.contains("type=splithttp")) {
            LogStore.error("NET", "کانفیگ XHTTP با sing-box نمی‌شود؛ موتور Xray را انتخاب کن.")
            return null
        }
        return try {
            when {
                t.contains("[Interface]") -> parseWireGuardConf(t)
                t.startsWith("vless://") -> {
                    val (name, uuid, p) = splitLink(t, "vless://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("vless", host, port).put("uuid", uuid)
                    if (!p["flow"].isNullOrBlank()) ob.put("flow", p["flow"])
                    tls(p, false)?.let { ob.put("tls", it) }
                    transport(p)?.let { ob.put("transport", it) }
                    Parsed(name.ifBlank { "VLESS" }, "vless", host, port, ob, null, t)
                }
                t.startsWith("vmess://") -> {
                    val json = JSONObject(String(
                        Base64.decode(t.removePrefix("vmess://").substringBefore("#"),
                            Base64.DEFAULT)))
                    val host = json.optString("add"); val port = json.optInt("port")
                    val p = mapOf(
                        "_host" to host,
                        "type" to json.optString("net", "tcp"),
                        "security" to json.optString("tls", "none").ifBlank { "none" },
                        "host" to json.optString("host"),
                        "path" to json.optString("path"),
                        "sni" to json.optString("sni", json.optString("host")),
                    )
                    val ob = base("vmess", host, port)
                        .put("uuid", json.optString("id"))
                        .put("security", json.optString("scy", "auto"))
                        .put("alter_id", json.optInt("aid", 0))
                    tls(p, false)?.let { ob.put("tls", it) }
                    transport(p)?.let { ob.put("transport", it) }
                    Parsed(json.optString("ps", "VMess"), "vmess", host, port, ob, null, t)
                }
                t.startsWith("trojan://") -> {
                    val (name, password, p) = splitLink(t, "trojan://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("trojan", host, port)
                        .put("password", URLDecoder.decode(password, "UTF-8"))
                    tls(p, true)?.let { ob.put("tls", it) }
                    transport(p)?.let { ob.put("transport", it) }
                    Parsed(name.ifBlank { "Trojan" }, "trojan", host, port, ob, null, t)
                }
                t.startsWith("ss://") -> {
                    val x = Xray.parseLink(t) ?: return null
                    val server = x.outbound.getJSONObject("settings")
                        .getJSONArray("servers").getJSONObject(0)
                    val ob = base("shadowsocks", x.address, x.port)
                        .put("method", server.getString("method"))
                        .put("password", server.getString("password"))
                    if (x.plugin.isNotBlank()) {
                        ob.put("plugin", x.plugin)
                        if (x.pluginOpts.isNotBlank()) ob.put("plugin_opts", x.pluginOpts)
                    }
                    Parsed(x.name, "shadowsocks", x.address, x.port, ob, null, t)
                }
                t.startsWith("tuic://") -> {
                    val (name, userInfo, p) = splitLink(t, "tuic://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val uuid = userInfo.substringBefore(":")
                    val password = URLDecoder.decode(
                        userInfo.substringAfter(":", ""), "UTF-8")
                    val ob = base("tuic", host, port)
                        .put("uuid", uuid).put("password", password)
                        .put("congestion_control",
                            p["congestion_control"] ?: p["congestionControl"] ?: "bbr")
                        .put("udp_relay_mode", p["udp_relay_mode"] ?: "native")
                    val tp = p.toMutableMap()
                    if (tp["alpn"].isNullOrBlank()) tp["alpn"] = "h3"
                    tls(tp, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "TUIC" }, "tuic", host, port, ob, null, t)
                }
                t.startsWith("hysteria2://") || t.startsWith("hy2://") -> {
                    val scheme = if (t.startsWith("hy2://")) "hy2://" else "hysteria2://"
                    val (name, password, p) = splitLink(t, scheme)
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("hysteria2", host, port)
                        .put("password", URLDecoder.decode(password, "UTF-8"))
                    if (!p["obfs"].isNullOrBlank()) {
                        ob.put("obfs", JSONObject().put("type", p["obfs"])
                            .put("password", p["obfs-password"] ?: p["obfsPassword"] ?: ""))
                    }
                    val ports = p["mport"] ?: p["ports"]
                    if (!ports.isNullOrBlank()) ob.put("server_ports", JSONArray().put(ports))
                    tls(p, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "Hysteria2" }, "hysteria2", host, port, ob, null, t)
                }
                t.startsWith("hysteria://") -> {
                    val (name, auth, p) = splitLink(t, "hysteria://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("hysteria", host, port)
                        .put("up_mbps", p["upmbps"]?.toIntOrNull() ?: 100)
                        .put("down_mbps", p["downmbps"]?.toIntOrNull() ?: 100)
                    val authStr = URLDecoder.decode(
                        p["auth"] ?: auth, "UTF-8")
                    if (authStr.isNotBlank()) ob.put("auth_str", authStr)
                    if (!p["obfs"].isNullOrBlank()) ob.put("obfs", p["obfs"])
                    val tp = p.toMutableMap()
                    if (tp["alpn"].isNullOrBlank()) tp["alpn"] = "h3"
                    if (!p["peer"].isNullOrBlank()) tp["sni"] = p["peer"]!!
                    tls(tp, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "Hysteria" }, "hysteria", host, port, ob, null, t)
                }
                t.startsWith("anytls://") -> {
                    val (name, password, p) = splitLink(t, "anytls://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("anytls", host, port)
                        .put("password", URLDecoder.decode(password, "UTF-8"))
                    tls(p, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "AnyTLS" }, "anytls", host, port, ob, null, t)
                }
                else -> null
            }
        } catch (e: Exception) {
            LogStore.error("NET", "sing-box parse config: ${e.message}")
            null
        }
    }

    /** WireGuard .conf -> sing-box endpoint (Proton/Windscribe official file). */
    private fun parseWireGuardConf(conf: String): Parsed? = try {
        fun field(key: String): String =
            Regex("(?im)^\\s*$key\\s*=\\s*(.+)$").find(conf)?.groupValues?.get(1)?.trim() ?: ""
        val privateKey = field("PrivateKey")
        val address = field("Address").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val publicKey = field("PublicKey")
        val endpoint = field("Endpoint")
        val preshared = field("PresharedKey")
        if (privateKey.isBlank() || publicKey.isBlank() || endpoint.isBlank()) null
        else {
            val host = endpoint.substringBeforeLast(":").trim('[', ']')
            val port = endpoint.substringAfterLast(":").toIntOrNull() ?: 51820
            val peer = JSONObject().put("address", host).put("port", port)
                .put("public_key", publicKey)
                .put("allowed_ips", JSONArray().put("0.0.0.0/0").put("::/0"))
            if (preshared.isNotBlank()) peer.put("pre_shared_key", preshared)
            val ep = JSONObject().put("type", "wireguard").put("tag", "proxy")
                .put("address", JSONArray(address.ifEmpty { listOf("10.0.0.2/32") }))
                .put("private_key", privateKey)
                .put("peers", JSONArray().put(peer))
                .put("mtu", field("MTU").toIntOrNull() ?: 1280)
            Parsed("WireGuard", "wireguard", host, port, null, ep, conf)
        }
    } catch (e: Exception) {
        LogStore.error("NET", "sing-box wireguard conf: ${e.message}"); null
    }

    // ---------------- config + process ----------------

    private fun buildConfig(
        parsed: Parsed, port: Int, dnsOverride: String = "",
    ): JSONObject {
        val dns = if (dnsOverride.isNotBlank()) Xray.validDns(dnsOverride)
            else Xray.generalDns()
        val rules = JSONArray()
            .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
            .put(JSONObject().put("action", "sniff"))
        val route = JSONObject().put("rules", rules).put("final", "proxy")
            .put("auto_detect_interface", true)
            .put("default_domain_resolver", "dns-direct")
        // Real ad-block inside the core (rule-set from the official
        // SagerNet/sing-geosite repo, fetched through the proxy).
        if (Prefs.bool("adblock", false)) {
            route.put("rule_set", JSONArray().put(JSONObject()
                .put("type", "remote").put("tag", "ads").put("format", "binary")
                .put("url",
                    "https://raw.githubusercontent.com/SagerNet/sing-geosite/" +
                        "rule-set/geosite-category-ads-all.srs")
                .put("download_detour", "proxy")
                .put("update_interval", "15m")))
            rules.put(JSONObject().put("rule_set", JSONArray().put("ads"))
                .put("action", "reject"))
        }
        val cfg = JSONObject()
            .put("log", JSONObject().put("level", Prefs.str("log_level", "warning")))
            .put("dns", JSONObject()
                .put("servers", JSONArray()
                    // App DNS resolves through the proxy (no leak) over
                    // TCP, so it works even when the proxy's UDP relay is
                    // dead; hijack-dns above feeds app queries here. Only
                    // resolving the proxy server's own name goes direct
                    // (UDP, before the proxy exists).
                    .put(JSONObject().put("type", "tcp").put("tag", "dns")
                        .put("server", dns).put("server_port", 53)
                        .put("detour", "proxy"))
                    .put(JSONObject().put("type", "udp").put("tag", "dns-direct")
                        .put("server", dns).put("detour", "direct")))
                .put("final", "dns")
                .put("strategy", "prefer_ipv4"))
            .put("inbounds", JSONArray().put(JSONObject()
                .put("type", "mixed").put("tag", "mixed-in")
                .put("listen", if (Prefs.lanShare) "0.0.0.0" else "127.0.0.1")
                .put("listen_port", port)))
            .put("outbounds", JSONArray()
                .put(JSONObject().put("type", "direct").put("tag", "direct")))
            .put("route", route)
        if (parsed.outbound != null) {
            cfg.getJSONArray("outbounds").put(parsed.outbound)
        }
        if (parsed.endpoint != null) {
            cfg.put("endpoints", JSONArray().put(parsed.endpoint))
        }
        return cfg
    }

    suspend fun start(
        ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean = { false },
        dnsOverride: String = "", deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ sing-box داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        delay(300)
        lastConfigName = parsed.name
        val dir = File(ctx.filesDir, "singbox").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        cfg.writeText(buildConfig(parsed, port, dnsOverride).toString())
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
        // Validate before connecting so config errors are honest and early.
        try {
            val check = ProcessBuilder(binary(ctx).absolutePath, "check", "-c",
                cfg.absolutePath).directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null")).start()
            val out = check.inputStream.bufferedReader().readText()
            if (!check.waitFor(minOf(deadlineMs, 10_000L),
                    java.util.concurrent.TimeUnit.MILLISECONDS) ||
                check.exitValue() != 0) {
                LogStore.error("NET", "sing-box check: ${out.take(400)}")
                return@withContext Result.failure(IllegalStateException(
                    "کانفیگ sing-box درست نیست؛ متنش را بررسی کن. جزئیات در لاگ است."))
            }
        } catch (e: Exception) {
            LogStore.error("NET", "sing-box check failed: ${e.message}")
            return@withContext Result.failure(IllegalStateException(
                "بررسی کانفیگ sing-box انجام نشد؛ اتصال شروع نشد. جزئیات در لاگ است."))
        }
        LogStore.net("شروع هستهٔ sing-box: ${parsed.name} روی پورت $port")
        try {
            val p = ProcessBuilder(binary(ctx).absolutePath, "run", "-c",
                cfg.absolutePath).directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null")).start()
            process = p
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val lvl = if (line.contains("error", true) ||
                            line.contains("fatal", true)) "error" else "info"
                        LogStore.add("NET", line.take(300), lvl)
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + deadlineMs
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ sing-box متوقف شد (کد ${p.exitValue()}). کانفیگ را بررسی کن و لاگ را ببین."))
                }
                if (Aether.socksReady(port)) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (sing-box)")
                    return@withContext Result.success(Unit)
                }
                delay(500)
            }
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ sing-box در ${deadlineMs / 1000} ثانیه آماده نشد."))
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
