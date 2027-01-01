package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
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
 * hev-socks5-tunnel. It complements Xray: TUIC, AnyTLS, full Hysteria2
 * (salamander obfs + port hopping), ShadowTLS and NaiveProxy live here;
 * XHTTP/mKCP stay on Xray. The pinned official Android binary (1.14.10,
 * default build tags for Android incl. with_naive_outbound) carries the
 * naive + shadowtls outbounds, plus (v6.5.0, sing-box 1.15.0-beta.6)
 * the openvpn-client / sstp-client endpoints that give
 * the OpenVPN and SoftEther(SSTP) protocols a real engine;
 * `sing-box check` runs before every start,
 * so if a future pinned binary lacked one, the error is honest and early,
 * never a fake connect.
 * Source of the exact binary: https://github.com/SagerNet/sing-box
 * (version pinned in app/build.gradle.kts).
 */
object SingBox {
    @Volatile private var process: Process? = null
    @Volatile private var sidecar: Process? = null
    @Volatile private var mieruDir: File? = null
    @Volatile private var mieruBin: File? = null
    @Volatile private var bridgeActive: Boolean = false
    @Volatile var lastConfigName: String = ""
        private set
    /** Set from core log when OpenVPN server rejects credentials. */
    @Volatile var openVpnAuthFailed: Boolean = false
        private set
    /** Terminal OpenVPN endpoint error from core log: "cipher" or
     *  "auth". Proof retries stop at once instead of burning ~20s. */
    @Volatile var openVpnTerminalError: String? = null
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
            t.startsWith("anytls://") || t.startsWith("naive://") ||
            t.startsWith("naive+https://") || t.startsWith("naive+quic://") ||
            t.startsWith("shadowtls://") ||
            t.startsWith("mieru://") || t.startsWith("mierus://") ||
            t.startsWith("juicity://") || t.startsWith("shadowquic://") ||
            t.startsWith("sq://") || t.startsWith("tt://") ||
            t.startsWith("ssh://") || t.startsWith("trusttunnel://") ||
            t.startsWith("sudoku://") || t.startsWith("openconnect://") ||
            t.startsWith("anyconnect://") ||
            t.startsWith("ikev2://") || t.startsWith("l2tp://") ||
            (t.startsWith("{") && (t.contains("\"outbounds\"") ||
                t.contains("\"endpoints\""))) ||
            (t.startsWith("ss://") &&
                (t.contains("plugin=shadow-tls") ||
                    t.contains("plugin=shadowtls") ||
                    // SS-2022 (2022-blake3-*): sing-box runs it,
                    // password is a base64 key kept verbatim.
                    // Parsed (not substring) so base64-encoded
                    // userinfo is recognised too.
                    ssMethodOf(t)?.let { Xray.isSs2022Method(it) }
                        == true))
    }

    data class Parsed(
        val name: String,
        val protocol: String,
        val address: String,
        val port: Int,
        val outbound: JSONObject?,   // null for WireGuard (endpoint instead)
        val endpoint: JSONObject?,
        val link: String,
        // Extra outbounds the main one detours through (ShadowTLS carrier).
        val extra: JSONArray? = null,
    )

    // ---------------- link parsing (our own code) ----------------

    /** Method of an ss:// link via the shared Xray parser, or null. */
    private fun ssMethodOf(link: String): String? = try {
        Xray.parseLink(link)?.outbound
            ?.optJSONObject("settings")?.optString("method")
            ?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) { null }

    // Flexible Base64 / percent decoding, shared with Xray.
    private fun b64Decode(raw: String): ByteArray = Xray.b64Decode(raw)
    private fun pctDecode(raw: String): String = Xray.pctDecode(raw)

    private fun queryParams(q: String?): Map<String, String> =
        q.orEmpty().split("&").filter { it.contains("=") }.associate {
            val (k, v) = it.split("=", limit = 2)
            // pctDecode, not URLDecoder: a raw '+' in a query value
            // (base64 key/password) is a literal plus, not a space.
            k to pctDecode(v)
        }

    private fun splitLink(link: String, scheme: String): Triple<String, String, Map<String, String>> {
        val body = link.removePrefix(scheme)
        val name = URLDecoder.decode(body.substringAfter("#", ""), "UTF-8")
        val main = body.substringBefore("#")
        val userInfo = main.substringBeforeLast("@", "")
        // "host:443/?sni=..." (hysteria2 style): the slash before
        // '?' is a path separator, not part of the port. Without
        // substringBefore("/") the port parse threw NumberFormat.
        val hostPort = main.substringAfterLast("@")
            .substringBefore("?").substringBefore("/")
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
                // v6.5.0 real engines: OpenVPN .ovpn profile and
                // SoftEther(SSTP) key=value / endpoint-JSON configs.
                isOpenVpnProfile(t) -> parseOpenVpnProfile(t)
                t.startsWith("{") && t.contains("sstp-client") ->
                    parseEndpointJson(t, "sstp")
                t.startsWith("{") && t.contains("openvpn-client") ->
                    parseEndpointJson(t, "openvpn")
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
                        b64Decode(t.removePrefix("vmess://")
                            .substringBefore("#").substringBefore("?")),
                        Charsets.UTF_8))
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
                        .put("password", pctDecode(password))
                    tls(p, true)?.let { ob.put("tls", it) }
                    transport(p)?.let { ob.put("transport", it) }
                    Parsed(name.ifBlank { "Trojan" }, "trojan", host, port, ob, null, t)
                }
                t.startsWith("ss://") -> {
                    val x = Xray.parseLink(t) ?: return null
                    val server = x.outbound.getJSONObject("settings")
                    val ob = base("shadowsocks", x.address, x.port)
                        .put("method", server.getString("method"))
                        .put("password", server.getString("password"))
                    if (x.plugin in listOf("shadow-tls", "shadowtls")) {
                        // ShadowTLS: ss rides inside the TLS-camouflage
                        // carrier (detour), exactly as sing-box expects.
                        val opts = x.pluginOpts.split(";")
                            .filter { it.contains("=") }.associate {
                                val (k, v) = it.split("=", limit = 2)
                                k.trim() to v.trim()
                            }
                        val cover = opts["host"] ?: opts["sni"] ?: x.address
                        val carrier = base("shadowtls", x.address, x.port)
                            .put("tag", "shadowtls-out")
                            .put("version",
                                opts["version"]?.toIntOrNull() ?: 3)
                            .put("password", opts["password"] ?: "")
                            .put("tls", JSONObject().put("enabled", true)
                                .put("server_name", cover)
                                .put("utls", JSONObject()
                                    .put("enabled", true)
                                    .put("fingerprint", "chrome")))
                        ob.put("detour", "shadowtls-out")
                        Parsed(x.name, "shadowtls", x.address, x.port, ob,
                            null, t, JSONArray().put(carrier))
                    } else {
                        if (x.plugin.isNotBlank()) {
                            ob.put("plugin", x.plugin)
                            if (x.pluginOpts.isNotBlank())
                                ob.put("plugin_opts", x.pluginOpts)
                        }
                        Parsed(x.name, "shadowsocks", x.address, x.port,
                            ob, null, t)
                    }
                }
                t.startsWith("tuic://") -> {
                    val (name, userInfo, p) = splitLink(t, "tuic://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val uuid = userInfo.substringBefore(":")
                    val password = pctDecode(userInfo.substringAfter(":", ""))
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
                        .put("password", pctDecode(password))
                    if (!p["obfs"].isNullOrBlank()) {
                        ob.put("obfs", JSONObject().put("type", p["obfs"])
                            .put("password", p["obfs-password"] ?: p["obfsPassword"] ?: ""))
                    }
                    val ports = p["mport"] ?: p["ports"]
                    if (!ports.isNullOrBlank()) ob.put("server_ports",
                        JSONArray(ports.split(",")
                            .map { it.trim() }.filter { it.isNotEmpty() }))
                    // Port-hopping interval from the link
                    // (hop_interval=30 / 30s / 1m); invalid = omitted,
                    // sing-box then uses its own default.
                    val hop = (p["hop_interval"] ?: p["hopInterval"]
                        ?: p["hop-interval"] ?: p["hopinterval"])
                        ?.trim().orEmpty()
                    val hopNorm = when {
                        hop.matches(Regex("""^\d+$""")) -> "${hop}s"
                        hop.matches(Regex("""^\d+(ms|s|m)$""")) -> hop
                        else -> ""
                    }
                    if (hopNorm.isNotBlank())
                        ob.put("hop_interval", hopNorm)
                    tls(p, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "Hysteria2" }, "hysteria2", host, port, ob, null, t)
                }
                t.startsWith("hysteria://") -> {
                    val (name, auth, p) = splitLink(t, "hysteria://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("hysteria", host, port)
                        .put("up_mbps", p["upmbps"]?.toIntOrNull() ?: 100)
                        .put("down_mbps", p["downmbps"]?.toIntOrNull() ?: 100)
                    val authStr = pctDecode(
                        p["auth"] ?: auth)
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
                        .put("password", pctDecode(password))
                    tls(p, true)?.let { ob.put("tls", it) }
                    Parsed(name.ifBlank { "AnyTLS" }, "anytls", host, port, ob, null, t)
                }
                t.startsWith("naive://") || t.startsWith("naive+https://") ||
                    t.startsWith("naive+quic://") -> {
                    val scheme = when {
                        t.startsWith("naive+https://") -> "naive+https://"
                        t.startsWith("naive+quic://") -> "naive+quic://"
                        else -> "naive://"
                    }
                    val (name, userInfo, p) = splitLink(t, scheme)
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val ob = base("naive", host, port)
                        .put("username", pctDecode(
                            userInfo.substringBefore(":")))
                        .put("password", pctDecode(userInfo.substringAfter(":", "")))
                        .put("quic", scheme == "naive+quic://" ||
                            p["quic"] == "1" || p["quic"] == "true")
                        // Only server_name is supported in naive TLS
                        // (Cronet stack); utls/insecure would fail check.
                        .put("tls", JSONObject().put("enabled", true)
                            .put("server_name",
                                (p["sni"] ?: host).ifBlank { host }))
                    if (p["udp-over-tcp"] != "false" &&
                        p["udp_over_tcp"] != "false") {
                        ob.put("udp_over_tcp",
                            JSONObject().put("enabled", true))
                    }
                    Parsed(name.ifBlank { "NaiveProxy" }, "naive", host,
                        port, ob, null, t)
                }
                t.startsWith("shadowtls://") -> {
                    // No standard shadowtls:// scheme exists; ours is
                    // shadowtls://<outer-password>@host:port?version=3
                    // &sni=<cover>&method=<ss-method>&ss-password=<inner>
                    val (name, outer, p) = splitLink(t, "shadowtls://")
                    val host = p["_host"]!!; val port = p["_port"]!!.toInt()
                    val method = p["method"] ?: ""
                    val inner = p["ss-password"] ?: p["ss_password"] ?: ""
                    if (method.isBlank() || inner.isBlank()) {
                        LogStore.error("NET",
                            "ShadowTLS به شادوساکس داخلی نیاز دارد: در لینک " +
                                "method و ss-password را هم بده، یا لینک ss:// " +
                                "با پلاگین shadow-tls بگذار.")
                        null
                    } else {
                        val cover = p["sni"] ?: p["host"] ?: host
                        val carrier = base("shadowtls", host, port)
                            .put("tag", "shadowtls-out")
                            .put("version", p["version"]?.toIntOrNull() ?: 3)
                            .put("password",
                                pctDecode(outer))
                            .put("tls", JSONObject().put("enabled", true)
                                .put("server_name", cover)
                                .put("utls", JSONObject()
                                    .put("enabled", true)
                                    .put("fingerprint", "chrome")))
                        val ob = base("shadowsocks", host, port)
                            .put("method", method)
                            .put("password", inner)
                            .put("detour", "shadowtls-out")
                        Parsed(name.ifBlank { "ShadowTLS" }, "shadowtls",
                            host, port, ob, null, t,
                            JSONArray().put(carrier))
                    }
                }
                t.startsWith("trusttunnel://") || t.startsWith("tt://") ->
                    parseTrustTunnel(t)
                t.startsWith("mierus://") -> parseMieruSimple(t)
                t.startsWith("mieru://") -> Parsed(
                    pctDecode(t.substringAfter("#", "Mieru")).ifBlank { "Mieru" },
                    "mieru", "", 0,
                    JSONObject().put("type", "mieru"), null, t)
                t.startsWith("sudoku://") -> parseSudoku(t)
                t.startsWith("{") && t.contains("\"server_address\"") &&
                    (t.contains("\"httpmask\"") || t.contains("\"aead\"")) ->
                    Parsed("Sudoku", "sudoku", "", 0,
                        JSONObject().put("type", "sudoku"), null, t)
                t.startsWith("{") -> parseSingBoxJson(t)
                t.startsWith("ssh://") -> parseGenericLink(t, "ssh")
                t.startsWith("openconnect://") ||
                    t.startsWith("anyconnect://") -> parseOpenConnectLink(t)
                t.startsWith("ikev2://") -> parseIkeV2Link(t)
                unsupportedConfigReason(t) != null -> {
                    LogStore.error("NET", unsupportedConfigReason(t)!!)
                    null
                }
                else -> null
            }
        } catch (e: Exception) {
            LogStore.error("NET", "sing-box parse config: ${e.message}")
            null
        }
    }




    private fun parseMieruSimple(t: String): Parsed? {
        val (name, userInfo, p) = splitLink(t, "mierus://")
        val host = p["_host"]!!; val port = p["_port"]!!.toInt()
        val ob = JSONObject().put("type", "mieru")
            .put("server", host).put("server_port", port)
            .put("username", pctDecode(userInfo.substringBefore(":")))
            .put("password", pctDecode(userInfo.substringAfter(":", "")))
            .put("protocol", (p["protocol"] ?: "TCP").uppercase())
            .put("mtu", p["mtu"]?.toIntOrNull() ?: 1400)
            .put("multiplexing", p["multiplexing"] ?: "MULTIPLEXING_HIGH")
            .put("profile", p["profile"] ?: "default")
        return Parsed(name.ifBlank { "Mieru" }, "mieru", host, port, ob, null, t)
    }

    private fun parseSudoku(t: String): Parsed {
        var host = ""; var port = 0
        try {
            val payload = t.removePrefix("sudoku://").substringBefore("#")
                .substringBefore("?")
            val json = JSONObject(String(b64Decode(payload), Charsets.UTF_8))
            val addr = json.optString("server_address",
                json.optString("server", ""))
            host = addr.substringBeforeLast(":").trim('[', ']')
            port = addr.substringAfterLast(":").toIntOrNull() ?: 0
        } catch (_: Throwable) {}
        val name = pctDecode(t.substringAfter("#", "Sudoku"))
            .ifBlank { "Sudoku" }
        return Parsed(name, "sudoku", host, port,
            JSONObject().put("type", "sudoku"), null, t)
    }

    private fun pumpSidecar(p: Process, label: String) {
        Thread { try { p.inputStream.bufferedReader().forEachLine {
            LogStore.add("NET", "$label: " + it.take(280),
                if (it.contains("error", true) || it.contains("fail", true))
                    "error" else "info")
        } } catch (_: Exception) {} }.apply { isDaemon = true }.start()
    }

    private fun runShort(bin: File, dir: File, args: List<String>,
        label: String): Boolean = try {
        val p = ProcessBuilder(listOf(bin.absolutePath) + args)
            .directory(dir).redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
            .apply { environment()["HOME"] = dir.absolutePath }
            .start()
        pumpSidecar(p, label)
        p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) &&
            p.exitValue() == 0
    } catch (_: Throwable) { false }

    private suspend fun waitSidecar(p: Process?, port: Int,
        cancelled: () -> Boolean, deadlineMs: Long, label: String): Result<Unit> {
        val deadline = System.currentTimeMillis() + deadlineMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) { stop(); return Result.failure(
                IllegalStateException("اتصال لغو شد")) }
            if (p != null && !p.isAlive) return Result.failure(
                IllegalStateException(
                    "هستهٔ $label متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
            if (Aether.socksReady(port, 600)) {
                LogStore.net("SOCKS آماده شد روی پورت $port ($label)")
                return Result.success(Unit)
            }
            delay(150)
        }
        stop()
        return Result.failure(IllegalStateException(
            "$label در ${fmtMinSec(deadlineMs / 1000)} آماده نشد."))
    }

    private suspend fun startMieru(ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean, deadlineMs: Long): Result<Unit> {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libmieru.so")
        if (!bin.exists() || bin.length() < 100_000)
            return Result.failure(IllegalStateException(
                "هستهٔ Mieru داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود."))
        val dir = File(ctx.filesDir, "mieru").apply { mkdirs() }
        mieruDir = dir; mieruBin = bin
        runShort(bin, dir, listOf("stop"), "Mieru")
        val ob = parsed.outbound
        val ok = if (parsed.link.startsWith("mierus://") && ob != null) {
            val profile = JSONObject()
                .put("profileName", ob.optString("profile", "default"))
                .put("user", JSONObject()
                    .put("name", ob.optString("username"))
                    .put("password", ob.optString("password")))
                .put("servers", JSONArray().put(JSONObject()
                    .put("ipAddress", ob.optString("server"))
                    .put("portBindings", JSONArray().put(JSONObject()
                        .put("port", ob.optInt("server_port"))
                        .put("protocol", ob.optString("protocol", "TCP"))))))
                .put("mtu", ob.optInt("mtu", 1400))
                .put("multiplexing", JSONObject().put("level",
                    ob.optString("multiplexing", "MULTIPLEXING_HIGH")))
                .put("handshakeMode", "HANDSHAKE_NO_WAIT")
            val cfg = File(dir, "client.json")
            cfg.writeText(JSONObject()
                .put("profiles", JSONArray().put(profile))
                .put("activeProfile", ob.optString("profile", "default"))
                .put("rpcPort", port + 11)
                .put("socks5Port", port)
                .put("socks5ListenLAN", false)
                .put("loggingLevel", "INFO").toString())
            try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
            catch (_: Exception) {}
            runShort(bin, dir, listOf("apply", "config", cfg.absolutePath), "Mieru")
        } else {
            // Full mieru:// profile: official client imports it; its
            // local SOCKS is the profile default 1080, bridged below.
            runShort(bin, dir, listOf("import", "config", parsed.link), "Mieru")
        }
        if (!ok) return Result.failure(IllegalStateException(
            "کانفیگ Mieru خوانده نشد؛ لینک را بررسی کن."))
        LogStore.net("شروع هستهٔ Mieru روی پورت $port")
        if (!runShort(bin, dir, listOf("start"), "Mieru"))
            return Result.failure(IllegalStateException(
                "هستهٔ Mieru شروع نشد؛ لاگ را ببین."))
        val sidePort = if (parsed.link.startsWith("mierus://")) port else 1080
        val ready = waitSidecar(null, sidePort, cancelled,
            deadlineMs.coerceAtMost(45_000), "Mieru")
        if (ready.isFailure || sidePort == port) return ready
        return startBridge(ctx, sidePort, port, cancelled, deadlineMs)
    }

    private suspend fun startSudoku(ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean, deadlineMs: Long): Result<Unit> {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libsudoku.so")
        if (!bin.exists() || bin.length() < 100_000)
            return Result.failure(IllegalStateException(
                "هستهٔ Sudoku داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود."))
        val dir = File(ctx.filesDir, "sudoku").apply { mkdirs() }
        val args: List<String>
        val sidePort: Int
        if (parsed.link.trim().startsWith("{")) {
            val cfgJson = JSONObject(parsed.link)
            cfgJson.put("mode", "client")
            cfgJson.put("local_port", port)
            val cfg = File(dir, "client.json")
            cfg.writeText(cfgJson.toString())
            try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
            catch (_: Exception) {}
            args = listOf("-config", cfg.absolutePath); sidePort = port
        } else {
            args = listOf("-link", parsed.link); sidePort = 1080
        }
        LogStore.net("شروع هستهٔ Sudoku روی پورت $sidePort")
        val p = ProcessBuilder(listOf(bin.absolutePath) + args)
            .directory(dir).redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
            .apply { environment()["HOME"] = dir.absolutePath }
            .start()
        sidecar = p; CoreProcesses.protect(p); pumpSidecar(p, "Sudoku")
        val ready = waitSidecar(p, sidePort, cancelled,
            deadlineMs.coerceAtMost(45_000), "Sudoku")
        if (ready.isFailure || sidePort == port) return ready
        return startBridge(ctx, sidePort, port, cancelled, deadlineMs)
    }

    /** Local SOCKS bridge sidecarPort -> main port via sing-box. */
    suspend fun bridgeSocks(ctx: Context, sidePort: Int, port: Int,
        cancelled: () -> Boolean = { false }, deadlineMs: Long = 20_000): Result<Unit> =
        startBridge(ctx, sidePort, port, cancelled, deadlineMs)

    private suspend fun startBridge(ctx: Context, sidePort: Int, port: Int,
        cancelled: () -> Boolean, deadlineMs: Long): Result<Unit> {
        val ob = JSONObject().put("type", "socks").put("tag", "proxy")
            .put("server", "127.0.0.1").put("server_port", sidePort)
            .put("version", "5")
        val bridge = Parsed("bridge", "socks", "127.0.0.1", sidePort,
            ob, null, "")
        val dir = File(ctx.filesDir, "singbox").apply { mkdirs() }
        val cfg = File(dir, "bridge.json")
        cfg.writeText(buildConfig(bridge, port, "", "").toString())
        val p = ProcessBuilder(binary(ctx).absolutePath, "run", "-c",
            cfg.absolutePath).directory(dir).redirectErrorStream(true)
            .redirectInput(File("/dev/null")).start()
        process = p; bridgeActive = true; CoreProcesses.protect(p); pumpSidecar(p, "sing-box")
        return waitSidecar(p, port, cancelled,
            deadlineMs.coerceAtMost(20_000), "sing-box")
    }

    /** TrustTunnel real (own parser): tt://user:pass@host:port
     * ?sni=&quic=1 and official tt://?<base64url TLV> deep link.
     * Runs on libtrusttunnel.so SOCKS client, not sing-box. */
    private fun parseTrustTunnel(t: String): Parsed? {
        var host = ""; var port = 443; var user = ""; var pass = ""
        var sni = ""; var quic = false; var name = "TrustTunnel"
        if (t.startsWith("tt://?")) {
            val payload = t.removePrefix("tt://?")
                .substringBefore("#")
            val bytes = android.util.Base64.decode(payload,
                android.util.Base64.URL_SAFE or
                    android.util.Base64.NO_PADDING or
                    android.util.Base64.NO_WRAP)
            var i = 0
            fun varint(): Long {
                var v = 0L; val first = bytes[i].toInt() and 0xff
                val len = when (first shr 6) { 0 -> 1; 1 -> 2; 2 -> 4; else -> 8 }
                v = (first and 0x3f).toLong()
                for (k in 1 until len) v = (v shl 8) or
                    (bytes[i + k].toInt() and 0xff).toLong()
                i += len; return v
            }
            while (i < bytes.size) {
                val tag = varint().toInt(); val len = varint().toInt()
                if (len < 0 || i + len > bytes.size) break
                val v = bytes.copyOfRange(i, i + len); i += len
                val str = String(v, Charsets.UTF_8)
                when (tag) {
                    1 -> sni = str
                    2 -> { val a = str.substringBefore(",")
                        host = a.substringBeforeLast(":")
                        port = a.substringAfterLast(":", "443")
                            .toIntOrNull() ?: 443 }
                    5 -> user = str
                    6 -> pass = str
                    3 -> quic = str.contains("http3", true) ||
                        v.any { it.toInt() == 3 }
                    4 -> name = str.ifBlank { name }
                    7 -> sni = str.ifBlank { sni }
                }
            }
            if (host.isBlank()) host = sni
        } else {
            val scheme = if (t.startsWith("tt://")) "tt://"
                else "trusttunnel://"
            val (n, userInfo, p) = splitLink(t, scheme)
            name = n.ifBlank { name }
            host = p["_host"]!!; port = p["_port"]!!.toInt()
            user = pctDecode(userInfo.substringBefore(":"))
            pass = pctDecode(userInfo.substringAfter(":", ""))
            sni = p["sni"] ?: p["host"] ?: host
            quic = p["quic"] == "1" || p["quic"] == "true" ||
                p["alpn"] == "h3"
        }
        if (host.isBlank() || user.isBlank()) return null
        val ob = JSONObject().put("type", "trusttunnel")
            .put("server", host).put("server_port", port)
            .put("username", user).put("password", pass)
            .put("server_name", sni.ifBlank { host })
            .put("quic", quic)
        return Parsed(name, "trusttunnel", host, port, ob, null, t)
    }

    /** Config kinds the pinned upstream sing-box really cannot run
     *  (verified against sing-box 1.15.0-beta.6 docs, 2026-12-30):
     *  Mieru, TrustTunnel, Sudoku, Juicity and ShadowQUIC exist only
     *  in fork cores, and L2TP has no endpoint at all. Emitting those
     *  type names would fail `sing-box check`, so they are recognised
     *  on import and refused honestly at connect instead of faked.
     *  SSH, OpenConnect and IKEv2 below are real upstream support. */
    fun unsupportedConfigReason(text: String): String? {
        val t = text.trim().lowercase()
        val name = when {
            t.startsWith("juicity://") -> "Juicity"
            t.startsWith("shadowquic://") || t.startsWith("sq://") ->
                "ShadowQUIC"
            t.startsWith("l2tp://") -> "L2TP"
            else -> return null
        }
        return "کانفیگ $name شناخته شد ولی موتورش داخل این نسخه نیست؛ " +
            "هستهٔ رسمی sing-box این پروتکل را ندارد و اتصال جعلی " +
            "ساخته نمی‌شود. کانفیگ SSH یا OpenConnect یا IKEv2 یا " +
            "vless/tuic/hysteria2 بده."
    }

    /** openconnect://user:pass@host:443?flavor=anyconnect&auth_group=
     *  -> sing-box openconnect endpoint (real since 1.14). */
    private fun parseOpenConnectLink(t: String): Parsed? {
        val scheme = if (t.startsWith("anyconnect://"))
            "anyconnect://" else "openconnect://"
        val (name, userInfo, p) = splitLink(t, scheme)
        val host = p["_host"]!!; val port = p["_port"]!!.toInt()
        val ep = JSONObject().put("type", "openconnect")
            .put("tag", "proxy")
            .put("server", "https://$host" +
                if (port == 443) "" else ":$port")
            .put("flavor", p["flavor"] ?: "anyconnect")
            .put("username", pctDecode(
                userInfo.substringBefore(":")))
            .put("password", pctDecode(userInfo.substringAfter(":", "")))
        p["auth_group"]?.let { ep.put("auth_group", it) }
        p["cookie"]?.let { ep.put("cookie", it) }
        if (p["allowInsecure"] == "1" || p["insecure"] == "1")
            ep.put("tls", JSONObject().put("insecure", true))
        return Parsed(name.ifBlank { "OpenConnect" }, "openconnect",
            host, port, null, ep, t)
    }

    /** ikev2://user:pass@host:500?remote_id=&psk= -> sing-box
     *  ikev2-client endpoint (real since 1.15). Exactly one auth:
     *  psk, or username+password (EAP-MSCHAPv2). */
    private fun parseIkeV2Link(t: String): Parsed? {
        val (name, userInfo, p) = splitLink(t, "ikev2://")
        val host = p["_host"]!!; val port = p["_port"]!!.toInt()
        val ep = JSONObject().put("type", "ikev2-client")
            .put("tag", "proxy").put("server", host)
            .put("server_port", port)
        val psk = p["psk"] ?: p["pre_shared_key"] ?: ""
        if (psk.isNotBlank()) {
            ep.put("pre_shared_key", psk)
        } else {
            ep.put("username", pctDecode(
                userInfo.substringBefore(":")))
            ep.put("password", pctDecode(userInfo.substringAfter(":", "")))
        }
        p["remote_id"]?.let { ep.put("remote_id", it) }
        p["local_id"]?.let { ep.put("local_id", it) }
        return Parsed(name.ifBlank { "IKEv2" }, "ikev2",
            host, port, null, ep, t)
    }

    /** Full sing-box JSON config (outbounds/endpoints) from the user:
     *  first real outbound becomes proxy, rest kept as extra. */
    private fun parseSingBoxJson(t: String): Parsed? {
        val root = try { JSONObject(t) } catch (_: Throwable) { return null }
        val eps = root.optJSONArray("endpoints")
        if (eps != null && eps.length() > 0) {
            val ep = JSONObject(eps.getJSONObject(0).toString())
            val type = ep.optString("type")
            if (type.isBlank()) return null
            ep.put("tag", "proxy")
            val server = ep.optString("server",
                ep.optString("server_address", ""))
            return Parsed(type, type, server,
                ep.optInt("server_port", 0), null, ep, t)
        }
        val obs = root.optJSONArray("outbounds") ?: return null
        var main: JSONObject? = null
        val extra = JSONArray()
        for (i in 0 until obs.length()) {
            val ob = obs.getJSONObject(i)
            val type = ob.optString("type")
            if (type in listOf("direct", "block", "dns", "selector",
                    "urltest")) continue
            if (main == null) main = JSONObject(ob.toString())
            else extra.put(JSONObject(ob.toString()))
        }
        val m = main ?: return null
        val type = m.optString("type")
        m.put("tag", "proxy")
        return Parsed(m.optString("tag", type).ifBlank { type }, type,
            m.optString("server"), m.optInt("server_port", 0),
            m, null, t, if (extra.length() > 0) extra else null)
    }

    /** ssh://user:pass@host:22 -> sing-box ssh outbound (TCP only).
     *  Extra query params pass through with dashes as underscores. */
    private fun parseGenericLink(t: String, type: String): Parsed? {
        val scheme = t.substringBefore("://") + "://"
        val (name, userInfo, p) = splitLink(t, scheme)
        val host = p["_host"]!!; val port = p["_port"]!!.toInt()
        val user = pctDecode(
            userInfo.substringBefore(":"))
        val pass = pctDecode(userInfo.substringAfter(":", ""))
        val ob = base(type, host, port)
        if (user.isNotBlank()) ob.put("user", user)
        if (pass.isNotBlank()) ob.put("password", pass)
        val skip = setOf("_host", "_port", "security", "sni", "host",
            "alpn", "fp", "allowInsecure", "insecure", "type", "path",
            "payload", "remote_proxy")
        for ((k, v) in p) {
            if (k in skip || v.isBlank()) continue
            val key = k.replace("-", "_")
            when {
                v == "true" || v == "false" -> ob.put(key, v == "true")
                v.toIntOrNull() != null -> ob.put(key, v.toInt())
                else -> ob.put(key, v)
            }
        }
        return Parsed(name.ifBlank { type }, type, host, port, ob, null, t)
    }

    // ---------------- v6.5.0 endpoint engines ----------------
    // OpenVPN / SoftEther(SSTP) run on sing-box's own endpoint
    // implementations (openvpn-client since 1.14,
    // sstp-client since 1.15) — real engines, same SOCKS+hev contract
    // and traffic proof as every other method. SoftEther here is the
    // SSTP protocol SoftEther servers speak on TCP 443, not the native
    // SSL-VPN protocol/hub; the card text says so honestly.

    fun isOpenVpnProfile(t: String): Boolean =
        Regex("(?im)^\\s*remote\\s+\\S+").containsMatchIn(t) &&
            (t.contains("<ca>") || Regex("(?im)^\\s*(client|dev\\s+tun|proto\\s+)")
                .containsMatchIn(t))

    /** key=value lines (server=, username=, ...) -> map, lower-case keys. */
    fun keyValueFields(text: String): Map<String, String> =
        text.lines().map { it.trim() }
            .filter { it.contains('=') && !it.startsWith("#") }
            .associate {
                it.substringBefore('=').trim().lowercase() to
                    it.substringAfter('=').trim().trim('"', '\'')
            }.filterValues { it.isNotBlank() }

    private fun pemLines(pem: String): JSONArray {
        // Keep only PEM blocks: bag attributes / comments before
        // -----BEGIN----- in some .ovpn exports break strict parsers
        // and the client certificate then never reaches the server.
        val lines = pem.lines().map { it.trim() }
        val out = mutableListOf<String>(); var inside = false
        for (l in lines) {
            if (l.startsWith("-----BEGIN ")) inside = true
            if (inside && l.isNotEmpty()) out += l
            if (l.startsWith("-----END ")) inside = false
        }
        return JSONArray(if (out.isEmpty())
            lines.filter { it.isNotEmpty() } else out)
    }

    /** Endpoint JSON pasted directly ({"type":"openvpn-client",...}). */
    fun parseEndpointJson(text: String, protocol: String): Parsed? = try {
        val ep = JSONObject(text)
        ep.put("tag", "proxy")
        if (ep.optString("type") == "openvpn-client") {
            val existing = mutableListOf<String>()
            ep.optJSONArray("data_ciphers")?.let { arr ->
                for (i in 0 until arr.length())
                    existing += arr.optString(i)
            }
            (ep.opt("data_ciphers") as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { existing += it.split(":") }
            ep.put("data_ciphers", JSONArray(broadDataCiphers(existing)))
        }
        val host = ep.optString("server")
        val port = ep.optInt("server_port", 0)
        if (host.isBlank()) null
        else Parsed(protocol.uppercase(), protocol, host, port, null, ep, text)
    } catch (e: Exception) {
        LogStore.error("NET", "sing-box endpoint json: ${e.message}"); null
    }

    /** Credentials in a profile: inline <auth-user-pass> block first,
     *  then username= / password= lines. Never logged. */
    fun openVpnCredentials(text: String): Pair<String, String> {
        val inline = Regex("(?is)<auth-user-pass>(.*?)</auth-user-pass>")
            .find(text)?.groupValues?.get(1)?.trim()?.lines()
            ?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        fun line(key: String) = Regex("(?im)^\\s*$key\\s*=\\s*(.+)$")
            .find(text)?.groupValues?.get(1)?.trim()?.trim('"', '\'') ?: ""
        val user = inline.getOrNull(0) ?: line("username").ifBlank { line("user") }
        val pass = inline.getOrNull(1) ?: line("password").ifBlank { line("pass") }
        return user to pass
    }

    /** True when profile asks server auth but carries no credentials. */
    fun openVpnNeedsAuth(text: String): Boolean {
        val (u, p) = openVpnCredentials(text)
        if (u.isNotBlank() && p.isNotBlank()) return false
        return Regex("(?im)^\\s*auth-user-pass\\b").containsMatchIn(text) ||
            text.contains("<auth-user-pass>")
    }

    /** Broad modern data-cipher offer (sing-box data_ciphers):
     *  profiles often pin only AES-256-CBC while the server
     *  negotiates AES-256-GCM (akma's phone, v6.8.8) and the
     *  handshake dies. Profile ciphers stay included. */
    fun broadDataCiphers(profile: List<String>): List<String> {
        val modern = listOf("AES-256-GCM", "AES-128-GCM",
            "CHACHA20-POLY1305", "AES-192-GCM",
            "AES-256-CBC", "AES-128-CBC")
        val extra = profile.map { it.trim().uppercase() }
            .filter { it.isNotEmpty() && it != "NONE" }
        return (modern + extra).distinct()
    }

    /** .ovpn profile -> openvpn-client endpoint. Inline <ca>/<cert>/<key>/
     *  <tls-auth>/<tls-crypt> blocks are carried over; credentials come
     *  from <auth-user-pass> block or username= / password= lines. */
    fun parseOpenVpnProfile(text: String): Parsed? = try {
        fun block(tag: String): String =
            Regex("(?is)<$tag>(.*?)</$tag>").find(text)
                ?.groupValues?.get(1)?.trim() ?: ""
        fun directive(name: String): List<String> =
            Regex("(?im)^\\s*$name\\s+(.+)$").findAll(text)
                .map { it.groupValues[1].trim() }.toList()
        val fields = keyValueFields(text)
        val remotes = directive("remote")
        if (remotes.isEmpty()) null else {
            val defaultProto = directive("proto").firstOrNull()
                ?.lowercase()?.substringBefore('-') ?: "udp"
            val servers = JSONArray()
            var firstHost = ""; var firstPort = 1194
            for (r in remotes) {
                val parts = r.split(Regex("\\s+"))
                val host = parts[0].trim('[', ']')
                val port = parts.getOrNull(1)?.toIntOrNull() ?: 1194
                val proto = (parts.getOrNull(2) ?: defaultProto)
                    .lowercase().substringBefore('-')
                if (firstHost.isBlank()) { firstHost = host; firstPort = port }
                servers.put(JSONObject().put("server", host)
                    .put("server_port", port)
                    .put("network", if (proto == "tcp") "tcp" else "udp"))
            }
            val tlsObj = JSONObject()
            val ca = block("ca")
            if (ca.isNotBlank()) tlsObj.put("certificate", pemLines(ca))
            val cert = block("cert"); val key = block("key")
            if (cert.isNotBlank() && key.isNotBlank()) {
                tlsObj.put("client_certificate", pemLines(cert))
                tlsObj.put("client_key", pemLines(key))
            }
            val verifyName = directive("verify-x509-name").firstOrNull()
                ?.let { v ->
                    val parts = v.split(Regex("\\s+"))
                    // "name-prefix X" / "name X" / bare X forms.
                    if (parts.size > 1 && parts[0] in
                        listOf("name", "name-prefix", "subject"))
                        parts[1].trim('"') else parts[0].trim('"')
                }
            if (!verifyName.isNullOrBlank()) {
                tlsObj.put("server_name", verifyName)
                tlsObj.put("server_name_type", "name")
            }
            val wrapType = when {
                block("tls-crypt-v2").isNotBlank() -> "tls_crypt_v2" to block("tls-crypt-v2")
                block("tls-crypt").isNotBlank() -> "tls_crypt" to block("tls-crypt")
                block("tls-auth").isNotBlank() -> "tls_auth" to block("tls-auth")
                else -> "" to ""
            }
            if (wrapType.first.isNotBlank()) {
                val wrap = JSONObject().put("type", wrapType.first)
                    .put("key", pemLines(wrapType.second))
                val dir = directive("key-direction").firstOrNull()
                    ?: directive("tls-auth").firstOrNull()
                        ?.split(Regex("\\s+"))?.getOrNull(1)
                if (wrapType.first == "tls_auth" && dir == "1")
                    wrap.put("direction", "client")
                tlsObj.put("control_wrap", wrap)
            }
            val ep = JSONObject().put("type", "openvpn-client")
                .put("tag", "proxy").put("servers", servers)
                .put("network", if (defaultProto == "tcp") "tcp" else "udp")
                .put("tls", tlsObj)
                .put("redirect_gateway", true)
            val (username, password) = openVpnCredentials(text)
            if (username.isNotBlank()) ep.put("username", username)
            if (password.isNotBlank()) ep.put("password", password)
            val profileCipher = directive("cipher").firstOrNull()
                ?.trim()?.uppercase()
            val profileDataCiphers = directive("data-ciphers")
                .firstOrNull()?.split(":")?.map { it.trim() }
                ?.filter { it.isNotEmpty() } ?: emptyList()
            val dataCiphers = broadDataCiphers(
                profileDataCiphers + listOfNotNull(profileCipher))
            ep.put("data_ciphers", JSONArray(dataCiphers))
            val fallback = directive("data-ciphers-fallback")
                .firstOrNull()?.trim()?.uppercase() ?: profileCipher
            if (!fallback.isNullOrBlank() && fallback != "NONE")
                ep.put("data_ciphers_fallback", fallback)
            directive("auth").firstOrNull()?.let { ep.put("auth", it) }
            directive("tls-cipher").firstOrNull()?.let {
                tlsObj.put("cipher", it) }
            directive("tls-version-min").firstOrNull()?.let {
                tlsObj.put("version_min", it) }
            directive("keepalive").firstOrNull()?.split(Regex("\\s+"))
                ?.let { ka ->
                    ka.getOrNull(0)?.toIntOrNull()?.let {
                        ep.put("ping_interval", "${it}s") }
                    ka.getOrNull(1)?.toIntOrNull()?.let {
                        ep.put("ping_restart", "${it}s") }
                }
            directive("tun-mtu").firstOrNull()?.toIntOrNull()
                ?.let { ep.put("mtu", it) }
            LogStore.net("OpenVPN profile: ca=${ca.isNotBlank()} " +
                "cert=${cert.isNotBlank()} key=${key.isNotBlank()} " +
                "wrap=${wrapType.first.ifBlank { "none" }} " +
                "authUserPass=" + Regex("(?im)^\\s*auth-user-pass\\b")
                    .containsMatchIn(text) +
                " creds=${username.isNotBlank()} proto=$defaultProto " +
                "cipher=${profileCipher ?: "none"} " +
                "dataCiphers=${dataCiphers.joinToString(":")}")
            Parsed("OpenVPN", "openvpn", firstHost, firstPort, null, ep, text)
        }
    } catch (e: Exception) {
        LogStore.error("NET", "sing-box openvpn profile: ${e.message}"); null
    }

    /** SoftEther(SSTP) key=value config -> sstp-client endpoint. */
    fun parseSstpConfig(text: String): Parsed? = try {
        val f = keyValueFields(text)
        val host = f["server"] ?: f["host"] ?: ""
        if (host.isBlank()) null else {
            val port = (f["port"] ?: f["server_port"])?.toIntOrNull() ?: 443
            val tlsObj = JSONObject().put("enabled", true)
                .put("server_name", f["sni"] ?: f["server_name"] ?: host)
            // VPN Gate relays usually present self-signed certs; only
            // skip verification when the user explicitly wrote it.
            if (f["insecure"] == "1" || f["insecure"] == "true")
                tlsObj.put("insecure", true)
            val ep = JSONObject().put("type", "sstp-client")
                .put("tag", "proxy").put("server", host)
                .put("server_port", port).put("tls", tlsObj)
                .put("username", f["username"] ?: f["user"] ?: "vpn")
                .put("password", f["password"] ?: f["pass"] ?: "vpn")
            Parsed("SoftEther (SSTP)", "sstp", host, port, null, ep, text)
        }
    } catch (e: Exception) {
        LogStore.error("NET", "sing-box sstp config: ${e.message}"); null
    }

    /** WireGuard .conf -> sing-box endpoint (official account file). */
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
            val allowed = field("AllowedIPs").split(",")
                .map { it.trim() }.filter { it.isNotEmpty() }
            val peer = JSONObject().put("address", host).put("port", port)
                .put("public_key", publicKey)
                .put("allowed_ips", JSONArray(
                    allowed.ifEmpty { listOf("0.0.0.0/0", "::/0") }))
            if (preshared.isNotBlank()) peer.put("pre_shared_key", preshared)
            field("PersistentKeepalive").toIntOrNull()?.let {
                if (it > 0) peer.put("persistent_keepalive_interval", it)
            }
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

    /**
     * DNS server object from a user spec: "https://host/path",
     * "tls://host", "quic://host", "tcp://ip", "udp://ip",
     * "localhost", a plain IP (TCP, never poisonable plain UDP)
     * or a plain hostname (DoH host). [viaProxy] adds the proxy
     * detour; dns-direct must NOT detour (it resolves the proxy
     * server itself) and must never detour to the empty direct
     * outbound (fatal in sing-box 1.15, v6.8.7 log).
     */
    private fun dnsServer(
        tag: String, raw: String, viaProxy: Boolean,
    ): JSONObject? {
        val spec = raw.trim()
        if (spec.isBlank()) return null
        if (spec.equals("localhost", true))
            return JSONObject().put("type", "local").put("tag", tag)
        fun done(o: JSONObject): JSONObject =
            if (viaProxy) o.put("detour", "proxy") else o
        if (spec.contains("://")) {
            val scheme = spec.substringBefore("://").lowercase()
            val rest = spec.substringAfter("://")
            val hostPort = rest.substringBefore("/")
            val path = "/" + rest.substringAfter("/", "")
            val host = if (hostPort.startsWith("["))
                hostPort.substringBefore("]").trim('[', ']')
            else hostPort.substringBeforeLast(":").trim('[', ']')
            val port = hostPort.substringAfterLast(":")
                .toIntOrNull()
            if (host.isBlank()) return null
            return when (scheme) {
                "https", "h3" -> done(JSONObject()
                    .put("type", scheme).put("tag", tag)
                    .put("server", host)
                    .put("server_port", port ?: 443)
                    .put("path", path.ifBlank { "/dns-query" }
                        .takeIf { it != "/" } ?: "/dns-query"))
                "tls", "dot" -> done(JSONObject()
                    .put("type", "tls").put("tag", tag)
                    .put("server", host)
                    .put("server_port", port ?: 853))
                "quic", "doq" -> done(JSONObject()
                    .put("type", "quic").put("tag", tag)
                    .put("server", host)
                    .put("server_port", port ?: 853))
                "tcp", "udp" -> done(JSONObject()
                    .put("type", scheme).put("tag", tag)
                    .put("server", host)
                    .put("server_port", port ?: 53))
                else -> null
            }
        }
        // Plain IPv4 -> TCP DNS; plain hostname -> DoH host.
        // Optional ":port" suffix on either.
        val plainHost = spec.substringBeforeLast(":")
        val plainPort = spec.substringAfterLast(":").toIntOrNull()
            ?.takeIf { spec.count { c -> c == ':' } == 1 }
        val hostOnly = if (plainPort != null) plainHost else spec
        return if (Xray.validDns(hostOnly) == hostOnly)
            done(JSONObject().put("type", "tcp").put("tag", tag)
                .put("server", hostOnly)
                .put("server_port", plainPort ?: 53))
        else done(JSONObject().put("type", "https").put("tag", tag)
            .put("server", hostOnly)
            .put("server_port", plainPort ?: 443)
            .put("path", "/dns-query"))
    }

    private fun buildConfig(
        parsed: Parsed, port: Int, dnsOverride: String = "",
        internalMethod: String = "",
    ): JSONObject {
        val scope = V2Settings.activeScope
        val dns = if (dnsOverride.isNotBlank()) Xray.validDns(dnsOverride)
            else Xray.generalDns()
        val sniffing = scope.isBlank() ||
            V2Settings.bool(scope, "sniffing", true)
        val rules = JSONArray()
            .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        if (sniffing) rules.put(JSONObject().put("action", "sniff"))
        // Opera/VeePN internal HTTP-proxy configs only: block
        // UDP/443 (QUIC) so apps fall back to TCP through the
        // proxy instead of leaking/failing UDP. Never for user
        // configs, which may carry UDP fine. Caller passes
        // internalMethod = def.id ("opera" / "veepn").
        // v6.13.44 (akma): Gemini/YouTube no-hang — configs whose
        // protocol has no real UDP get UDP/443 (QUIC) rejected
        // FAST so apps fall back to TCP at once instead of
        // hanging on a dead QUIC path. UDP-native protocols
        // (Hysteria2/TUIC/WireGuard/OpenVPN) are never touched.
        val udpNative = parsed.protocol.lowercase() in listOf(
            "hysteria2", "hy2", "hysteria", "tuic", "wireguard",
            "openvpn", "amneziawg")
        if (internalMethod in listOf("opera", "veepn", "outline") ||
            (!udpNative && (scope.isBlank() || V2Settings.bool(scope, "quic_reject", true)) &&
                (scope.isNotBlank() ||
                    internalMethod in listOf("revive", "v2kurd",
                        "free", "warp_country")))) {
            rules.put(JSONObject().put("network", "udp")
                .put("port", 443).put("action", "reject"))
        }
        // socks_udp off (v2kurd/free): mixed inbound has no UDP
        // toggle in sing-box, so block UDP at routing (DNS hijack
        // above still answers). Mirrors Xray socks udp=false.
        if (scope.isNotBlank() &&
            !V2Settings.bool(scope, "socks_udp", true)) {
            rules.put(JSONObject().put("network", "udp")
                .put("outbound", "block"))
        }
        val extra = V2Settings.singRules()
        for (i in 0 until extra.length()) rules.put(extra.getJSONObject(i))
        if (scope.isBlank() && Prefs.bool("smart_iran", false)) {
            rules.put(JSONObject().put("domain_suffix",
                JSONArray().put(".ir")).put("outbound", "direct"))
        }
        // v6.8.4 root cause (akma's phone, Riseup/OpenVPN):
        // auto_detect_interface makes the sing-box CLI create a
        // netlink network monitor, which Android bans for normal
        // apps -> core died before any network try. KURD already
        // does TUN via hev and excludes its own uid, so sing-box
        // only needs SOCKS-in -> outbound, no interface monitor.
        val route = JSONObject().put("rules", rules).put("final", "proxy")
            .put("auto_detect_interface", false)
            .put("default_domain_resolver", "dns-direct")
        val lan = if (scope.isBlank()) Prefs.lanShare
            else V2Settings.bool(scope, "lan_share", false)
        val logLevel = if (scope.isBlank())
            Prefs.str("log_level", "warning")
            else V2Settings.str(scope, "log_level", "warning")

        // ---- DNS ----
        // Remote (through proxy): explicit override, else the
        // scope remote_dns spec, else global DoH, else vpn_dns,
        // else general DNS over TCP through the proxy.
        val remoteDnsRaw = if (scope.isBlank()) ""
            else V2Settings.str(scope, "remote_dns", "").trim()
        val vpnDns = if (scope.isBlank()) ""
            else V2Settings.str(scope, "vpn_dns", "").trim()
                .takeIf { Xray.validDns(it) == it } ?: ""
        val outlineMode = internalMethod in listOf("outline", "opera", "veepn")
        val remoteServer = when {
            outlineMode -> JSONObject().put("type", "https")
                .put("tag", "dns").put("server", "1.1.1.1")
                .put("server_port", 443).put("path", "/dns-query")
                .put("detour", "proxy")
            dnsOverride.isNotBlank() ->
                dnsServer("dns", dns, viaProxy = true)
            remoteDnsRaw.isNotBlank() ->
                dnsServer("dns", remoteDnsRaw, viaProxy = true)
            Prefs.bool("doh_enabled", false) -> dnsServer("dns",
                Prefs.str("doh_server", "dns.google")
                    .ifBlank { "dns.google" }, viaProxy = true)
            vpnDns.isNotBlank() ->
                dnsServer("dns", vpnDns, viaProxy = true)
            else -> dnsServer("dns", dns, viaProxy = true)
        } ?: dnsServer("dns", "1.1.1.1", viaProxy = true)!!
        // Direct (no detour; resolves the proxy server hostname):
        // scope direct_dns when set, else DoH to 1.1.1.1 by IP --
        // never plain UDP, which filtered networks poison with
        // fake answers. DNS-only override keeps its chosen server
        // (over TCP) so sanction/changer DNS is not bypassed.
        val directDnsRaw = if (scope.isBlank()) ""
            else V2Settings.str(scope, "direct_dns", "").trim()
        val directServer = when {
            directDnsRaw.isNotBlank() ->
                dnsServer("dns-direct", directDnsRaw, viaProxy = false)
            dnsOverride.isNotBlank() ->
                dnsServer("dns-direct", dns, viaProxy = false)
            else -> JSONObject().put("type", "https")
                .put("tag", "dns-direct").put("server", "1.1.1.1")
                .put("server_port", 443).put("path", "/dns-query")
        } ?: JSONObject().put("type", "https").put("tag", "dns-direct")
            .put("server", "1.1.1.1").put("server_port", 443)
            .put("path", "/dns-query")
        val dnsServers = JSONArray().put(remoteServer).put(directServer)
        val dnsRules = JSONArray()
        // dns_hosts: hosts-type DNS server + exact-domain rule.
        val hostMap = if (outlineMode ||
            dnsOverride.isNotBlank()) emptyMap()
            else V2Settings.dnsHostMap(scope)
        if (hostMap.isNotEmpty()) {
            val predefined = JSONObject()
            hostMap.forEach { (d, a) ->
                predefined.put(d, JSONArray().put(a))
            }
            dnsServers.put(JSONObject().put("type", "hosts")
                .put("tag", "dns-hosts").put("predefined", predefined))
            dnsRules.put(JSONObject()
                .put("domain", JSONArray(hostMap.keys.toList()))
                .put("server", "dns-hosts"))
        }
        // fakedns: fakeip server for A/AAAA; other types keep the
        // remote server as final. Default ON (2027-01-02): apps
        // never hold a real IP, so poisoned DNS has nothing to
        // poison; user can switch it off in v2kurd settings.
        if (!outlineMode && scope.isNotBlank() &&
            dnsOverride.isBlank() &&
            V2Settings.bool(scope, "fakedns", true)) {
            dnsServers.put(JSONObject().put("type", "fakeip")
                .put("tag", "dns-fake")
                .put("inet4_range", "198.18.0.0/15")
                .put("inet6_range", "fc00::/18"))
            dnsRules.put(JSONObject()
                .put("query_type", JSONArray().put("A").put("AAAA"))
                .put("server", "dns-fake"))
        }
        val dnsObj = JSONObject().put("servers", dnsServers)
            .put("final", "dns")
            .put("strategy",
                if (!outlineMode && scope.isNotBlank() &&
                    V2Settings.bool(scope, "prefer_ipv6", false))
                    "prefer_ipv6" else "prefer_ipv4")
        if (dnsRules.length() > 0) dnsObj.put("rules", dnsRules)

        // ---- inbounds (LAN auth split, same as Xray) ----
        val lanAuth = V2Settings.lanProxyAuth(scope)
        val lanIps = if (lanAuth != null)
            V2Settings.lanIpv4Addresses() else emptyList()
        if (lanAuth != null && lanIps.isEmpty())
            LogStore.error("NET",
                "اشتراک LAN با رمز: آدرس خصوصی LAN پیدا نشد؛ " +
                    "پروکسی فقط روی خود گوشی (127.0.0.1) ماند.")
        fun mixedInbound(tag: String, listen: String,
                         auth: Pair<String, String>?): JSONObject {
            val o = JSONObject().put("type", "mixed").put("tag", tag)
                .put("listen", listen).put("listen_port", port)
            if (auth != null) o.put("users", JSONArray().put(
                JSONObject().put("username", auth.first)
                    .put("password", auth.second)))
            return o
        }
        val inbounds = JSONArray().apply {
            when {
                lanAuth != null && lanIps.isNotEmpty() -> {
                    put(mixedInbound("mixed-in", "127.0.0.1", null))
                    lanIps.forEachIndexed { i, ip ->
                        put(mixedInbound("lan-in-$i", ip, lanAuth))
                    }
                }
                lan && lanAuth == null ->
                    put(mixedInbound("mixed-in", "0.0.0.0", null))
                else -> put(mixedInbound("mixed-in", "127.0.0.1", null))
            }
        }

        val cfg = JSONObject()
            .put("log", JSONObject().put("level", logLevel))
            .put("dns", dnsObj)
            .put("inbounds", inbounds)
            .put("outbounds", JSONArray()
                .put(JSONObject().put("type", "direct").put("tag", "direct"))
                .put(JSONObject().put("type", "block").put("tag", "block")))
            .put("route", route)
        if (parsed.outbound != null) {
            val ob = JSONObject(parsed.outbound.toString())
            // mux_enabled: sing-box multiplex (smux). mux_xudp /
            // mux_quic are Xray-mux concepts with no sing-box
            // equivalent and are honestly not applied here.
            if (scope.isNotBlank() &&
                V2Settings.bool(scope, "mux_enabled", false) &&
                ob.optString("type") in listOf("vless", "vmess", "trojan",
                    "shadowsocks")) {
                ob.put("multiplex", JSONObject().put("enabled", true)
                    .put("protocol", "smux")
                    .put("max_connections",
                        V2Settings.int(scope, "mux_tcp", 8).coerceIn(1, 1024)))
            }
            cfg.getJSONArray("outbounds").put(ob)
        }
        if (parsed.extra != null) {
            for (i in 0 until parsed.extra.length()) {
                cfg.getJSONArray("outbounds").put(parsed.extra.getJSONObject(i))
            }
        }
        if (parsed.endpoint != null) {
            cfg.put("endpoints", JSONArray().put(parsed.endpoint))
        }
        return cfg
    }

    /**
     * [internalMethod]: "opera" / "veepn" for the app's own
     * internal HTTP-proxy configs (blocks UDP/443 QUIC, see
     * buildConfig); "" for every user config.
     * [skipCheck]: skip `sing-box check` for internal configs the
     * app generated itself; user configs keep the honest check.
     */

    private suspend fun startTrustTunnel(
        ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean, deadlineMs: Long,
    ): Result<Unit> {
        val bin = File(ctx.applicationInfo.nativeLibraryDir,
            "libtrusttunnel.so")
        if (!bin.exists() || bin.length() < 100_000)
            return Result.failure(IllegalStateException(
                "هستهٔ TrustTunnel داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود."))
        val ob = parsed.outbound ?: return Result.failure(
            IllegalStateException("کانفیگ TrustTunnel خوانده نشد."))
        val dir = File(ctx.filesDir, "trusttunnel").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        cfg.writeText(JSONObject()
            .put("server", ob.optString("server"))
            .put("serverPort", ob.optInt("server_port", 443))
            .put("username", ob.optString("username"))
            .put("password", ob.optString("password"))
            .put("serverName", ob.optString("server_name"))
            .put("allowInsecure", false)
            .put("healthCheck", true)
            .put("quic", ob.optBoolean("quic"))
            .put("listen", "127.0.0.1")
            .put("listenPort", port).toString())
        LogStore.net("شروع هستهٔ TrustTunnel روی پورت $port")
        val p = ProcessBuilder(bin.absolutePath, "-c",
            cfg.absolutePath, "client").directory(dir)
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null")).start()
        process = p; CoreProcesses.protect(p)
        Thread { try { p.inputStream.bufferedReader()
            .forEachLine { LogStore.add("NET", it.take(300),
                if (it.contains("error", true)) "error" else "info") }
        } catch (_: Exception) {} }.apply { isDaemon = true }.start()
        val deadline = System.currentTimeMillis() + deadlineMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) { stop(); return Result.failure(
                IllegalStateException("اتصال لغو شد")) }
            if (!p.isAlive) return Result.failure(
                IllegalStateException(
                    "هستهٔ TrustTunnel متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
            if (Aether.socksReady(port, 600)) {
                LogStore.net("SOCKS آماده شد روی پورت $port (TrustTunnel)")
                return Result.success(Unit)
            }
            delay(150)
        }
        stop()
        return Result.failure(IllegalStateException(
            "TrustTunnel در ${fmtMinSec(deadlineMs / 1000)} آماده نشد."))
    }

    suspend fun start(
        ctx: Context, parsed: Parsed, port: Int,
        cancelled: () -> Boolean = { false },
        dnsOverride: String = "", deadlineMs: Long = 30_000,
        internalMethod: String = "", skipCheck: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ sing-box داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        openVpnAuthFailed = false
        openVpnTerminalError = null
        delay(60)
        lastConfigName = parsed.name
        if (parsed.protocol == "trusttunnel")
            return@withContext startTrustTunnel(ctx, parsed, port,
                cancelled, deadlineMs)
        if (parsed.protocol == "mieru")
            return@withContext startMieru(ctx, parsed, port,
                cancelled, deadlineMs)
        if (parsed.protocol == "sudoku")
            return@withContext startSudoku(ctx, parsed, port,
                cancelled, deadlineMs)
        // v6.13.44 faster connect for user configs only; proven
        // internal paths (Opera/VeePN/VPN Gate/Firefox/WARP
        // country) keep their exact dial behaviour.
        val effParsed = if (internalMethod.isBlank() &&
            parsed.outbound != null) {
            try {
                val ip = FastConnect.fastestIp(
                    parsed.address, parsed.port)
                if (ip != null) {
                    val ob = JSONObject(parsed.outbound.toString())
                    FastConnect.swapAddress(ob, parsed.address, ip)
                    parsed.copy(outbound = ob)
                } else parsed
            } catch (_: Throwable) { parsed }
        } else parsed
        // SSH Payload: local payload proxy + detour, only for
        // ssh configs with a template (link or v2kurd settings).
        val payloadParsed = if (effParsed.protocol == "ssh") {
            val spec = SshPayload.specFor(effParsed.link)
            if (spec == null) effParsed else {
                val lp = SshPayload.start(spec)
                if (lp <= 0) return@withContext Result.failure(
                    IllegalStateException(
                        "SSH Payload شروع نشد؛ قالب و پروکسی راه دور را چک کن."))
                val ob = JSONObject(effParsed.outbound.toString())
                    .put("detour", "ssh-payload")
                val extra = JSONArray()
                    .put(JSONObject().put("type", "http")
                        .put("tag", "ssh-payload")
                        .put("server", "127.0.0.1")
                        .put("server_port", lp))
                effParsed.copy(outbound = ob, extra = extra)
            }
        } else effParsed
        val dir = File(ctx.filesDir, "singbox").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        cfg.writeText(buildConfig(payloadParsed, port, dnsOverride,
            internalMethod).toString())
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
        // Validate before connecting so config errors are honest and early.
        // Output goes to a file and the wait is sliced from the start
        // deadline: readText() before waitFor could block past a test cap.
        // Internal generated configs may skip it (skipCheck).
        if (!skipCheck) try {
            val checkOut = File(dir, "check.log")
            val check = ProcessBuilder(binary(ctx).absolutePath, "check", "-c",
                cfg.absolutePath).directory(dir).redirectErrorStream(true)
                .redirectOutput(checkOut)
                .redirectInput(File("/dev/null")).start()
            val finished = check.waitFor(
                (deadlineMs / 3).coerceIn(1L, 10_000L),
                java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) CoreProcesses.killTree(check)
            val out = try { checkOut.readText().take(400) }
                catch (_: Throwable) { "" }
            if (!finished || check.exitValue() != 0) {
                LogStore.error("NET", "sing-box check: $out")
                return@withContext Result.failure(IllegalStateException(
                    if (out.contains("netlink", true))
                        "هستهٔ sing-box روی اندروید شروع نشد (محدودیت " +
                            "netlink اندروید)؛ مشکل از کانفیگ تو نیست. " +
                            "جزئیات در لاگ است."
                    else "کانفیگ sing-box درست نیست؛ متنش را بررسی کن. جزئیات در لاگ است."))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            LogStore.error("NET", "sing-box check failed: ${t.message}")
            return@withContext Result.failure(IllegalStateException(
                "بررسی کانفیگ sing-box انجام نشد؛ اتصال شروع نشد. جزئیات در لاگ است."))
        }
        LogStore.net("شروع هستهٔ sing-box: ${Xray.safeName(parsed.name)} روی پورت $port")
        try {
            val p = ProcessBuilder(binary(ctx).absolutePath, "run", "-c",
                cfg.absolutePath).directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null")).start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (line.contains("authentication failed", true)) {
                            openVpnAuthFailed = true
                            openVpnTerminalError = "auth"
                        }
                        if (line.contains("cipher negotiation failed", true) ||
                            (line.contains("client terminated", true) &&
                                line.contains("cipher", true)))
                            openVpnTerminalError = "cipher"
                        if (line.contains("openvpn", true) &&
                            (line.contains("tls", true) ||
                             line.contains("handshake", true) ||
                             line.contains("connection refused", true) ||
                             line.contains("i/o timeout", true) ||
                             line.contains("auth_failed", true)))
                            LogStore.error("NET",
                                "OpenVPN handshake: " +
                                    line.take(240))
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
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (sing-box)")
                    return@withContext Result.success(Unit)
                }
                delay(minOf(120L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ sing-box در ${fmtMinSec(deadlineMs / 1000)} آماده نشد."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ sing-box خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ sing-box خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }

    /**
     * Load balance (own code, 2027-01-02): several user configs
     * in one sing-box urltest group. The core really probes each
     * member through its own tunnel and routes new connections
     * to the lowest-latency healthy one, failing over when it
     * dies. Members with endpoints/extras (WireGuard, ShadowTLS
     * carrier, sidecar protocols) are skipped honestly.
     */
    suspend fun startLoadBalance(
        ctx: Context, texts: List<String>, port: Int,
        cancelled: () -> Boolean = { false },
        dnsOverride: String = "", deadlineMs: Long = 30_000,
    ): Result<Unit> {
        val members = mutableListOf<Parsed>()
        for (t in texts.distinct()) {
            if (ConfigValidator.validate(t) != null) continue
            val p = parseAny(t) ?: continue
            if (p.outbound == null || p.extra != null) continue
            if (p.protocol in listOf("mieru", "sudoku",
                    "trusttunnel", "wireguard", "openvpn")) continue
            members += p
            if (members.size >= 8) break
        }
        if (members.size < 2) return Result.failure(
            IllegalStateException(
                "تعادل بار دست‌کم ۲ کانفیگ سالمِ قابل اجرا می‌خواهد؛ " +
                    "اول پینگ بزن تا سالم‌ها معلوم شوند."))
        val extra = JSONArray()
        val tags = JSONArray()
        members.forEachIndexed { i, p ->
            val ob = JSONObject(p.outbound.toString())
                .put("tag", "lb-$i")
            extra.put(ob); tags.put("lb-$i")
        }
        val group = JSONObject().put("type", "urltest")
            .put("tag", "proxy").put("outbounds", tags)
            .put("url", "https://www.gstatic.com/generate_204")
            .put("interval", "1m").put("tolerance", 50)
            .put("idle_timeout", "10m")
        val synthetic = Parsed(
            "تعادل بار (${members.size} کانفیگ)", "loadbalance",
            members.first().address, members.first().port,
            group, null, members.first().link, extra)
        LogStore.net("تعادل بار: ${members.size} کانفیگ سالم در یک " +
            "گروه؛ کم‌تأخیرترین سالم خودکار انتخاب می‌شود.")
        return start(ctx, synthetic, port, cancelled,
            dnsOverride = dnsOverride, deadlineMs = deadlineMs)
    }

    /** Synchronous stop: descendants first, then destroy/escalate.
     *  The reference is kept until the core is really dead. Call off
     *  the UI thread. */
    fun stop() {
        SshPayload.stop()
        mieruDir?.let { dir ->
            try {
                val pb = ProcessBuilder(
                    mieruBin?.absolutePath ?: "libmieru.so", "stop")
                    .directory(dir).redirectErrorStream(true)
                    .redirectInput(File("/dev/null"))
                pb.environment()["HOME"] = dir.absolutePath
                val q = pb.start()
                q.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: Throwable) {}
            mieruDir = null; mieruBin = null
        }
        sidecar?.let { if (CoreProcesses.killTree(it) && sidecar === it) sidecar = null }
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) {
            process = null; bridgeActive = false
        }
    }

    fun stopBridge() { if (bridgeActive) stop() }
    fun isRunning(): Boolean = process?.isAlive == true ||
        sidecar?.isAlive == true
}

