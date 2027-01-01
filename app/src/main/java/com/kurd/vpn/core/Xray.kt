package com.kurd.vpn.core

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
import java.net.Proxy
import java.net.URLDecoder
import javax.net.ssl.HttpsURLConnection

/**
 * Real Xray-core (XTLS/Xray-core, MPL-2.0) run as a child process from
 * nativeLibraryDir (libxray.so, downloaded at build time from the official
 * GitHub release). It exposes a local SOCKS5 inbound; the TUN is bridged to
 * it by hev-socks5-tunnel exactly like aether. Configs come from share links
 * (vless/vmess/trojan/ss), WireGuard .conf files (official WireGuard files) or the
 * free-config pool. Nothing here fakes a connection: "connected" needs the
 * SOCKS port answering, and the service then verifies real traffic.
 */
object Xray {
    @Volatile private var process: Process? = null
    @Volatile private var hopProcess: Process? = null
    @Volatile var lastConfigName: String = ""
        private set

    /** v6.12.0 (akma): config display name without the source
     *  channel/handle it was found from (e.g. @Raydikalx). */
    fun safeName(name: String): String {
        val cleaned = name.replace(Regex("@[A-Za-z0-9_]+"), "")
            .replace(Regex("\\s*\\|\\s*"), " · ")
            .replace(Regex("\\s+"), " ").trim()
            .trim('·', ' ', '-')
        return cleaned.ifBlank { "کانفیگ" }
    }

    fun binary(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libxray.so")
    fun isInstalled(ctx: Context): Boolean = binary(ctx).exists() && binary(ctx).length() > 1_000_000

    /** Copy geoip.dat/geosite.dat from assets next to the config so
     *  geoip:/geosite: routing rules really resolve (v6.4.0). */
    fun ensureGeoAssets(ctx: Context, dir: File) {
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val dest = File(dir, name)
            if (dest.exists() && dest.length() > 10_000) continue
            try {
                ctx.assets.open(name).use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
            } catch (t: Throwable) {
                LogStore.error("NET", "فایل $name داخل برنامه نیست: ${t.message}")
            }
        }
    }

    data class Parsed(
        val name: String,
        val protocol: String,
        val address: String,
        val port: Int,
        val outbound: JSONObject,
        val link: String,
        val plugin: String = "",
        val pluginOpts: String = "",
    )

    // ---------------- link parsing ----------------

    /** Flexible Base64: URL-safe alphabet, missing/excess padding,
     *  whitespace and percent-encoding all accepted. Throws on
     *  genuinely invalid input; callers already catch. */
    internal fun b64Decode(raw: String): ByteArray {
        var t = pctDecode(raw.trim())
            .replace(Regex("\\s"), "")
            .replace('-', '+').replace('_', '/')
            .trimEnd('=')
        if (t.length % 4 == 1) throw IllegalArgumentException("base64")
        while (t.length % 4 != 0) t += "="
        return Base64.decode(t, Base64.DEFAULT)
    }

    /** Percent-decode only: a raw '+' in a URI userinfo/query is a
     *  literal plus (e.g. inside a base64 key), not a space. */
    internal fun pctDecode(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            val hex = if (c == '%' && i + 2 < raw.length)
                raw.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { out.write(hex); i += 3 }
            else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Shadowsocks 2022 methods (2022-blake3-*): sing-box runs
     *  them; Xray parsing only extracts method/password as-is. */
    fun isSs2022Method(method: String): Boolean =
        method.trim().lowercase().startsWith("2022-")

    fun parseLink(raw: String): Parsed? {
        val link = raw.trim()
        return try {
            when {
                link.startsWith("vless://") -> parseVless(link)
                link.startsWith("vmess://") -> parseVmess(link)
                link.startsWith("trojan://") -> parseTrojan(link)
                link.startsWith("ss://") -> parseShadowsocks(link)
                link.startsWith("socks://") || link.startsWith("socks5://") ->
                    parseProxyLink(link, "socks")
                link.startsWith("http://") || link.startsWith("https://") ->
                    parseProxyLink(link, "http")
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
            k to pctDecode(v)
        }

    private fun streamSettings(
        p: Map<String, String>, defaultSecurity: String, host: String = "",
    ): JSONObject {
        val net = when (p["type"]?.lowercase()) {
            "ws" -> "ws"; "grpc" -> "grpc"; "xhttp", "splithttp" -> "xhttp"
            "httpupgrade" -> "httpupgrade"; "h2", "http" -> "h2"; else -> "tcp"
        }
        val security = p["security"]?.lowercase()?.ifBlank { "none" } ?: defaultSecurity
        val ss = JSONObject().put("network", net).put("security", security)
        when (net) {
            "ws" -> {
                val wsHost = (p["host"] ?: p["sni"] ?: host).ifBlank { host }
                ss.put("wsSettings", JSONObject()
                    .put("path", p["path"] ?: "/")
                    .put("host", wsHost)
                    // v6.11.3: send both forms; some servers/cores
                    // only honour headers.Host.
                    .put("headers", JSONObject().put("Host", wsHost)))
            }
            "grpc" -> {
                val g = JSONObject()
                    .put("serviceName", p["serviceName"] ?: p["path"] ?: "")
                if (!p["authority"].isNullOrBlank()) g.put("authority", p["authority"])
                if (p["multiMode"] == "true") g.put("multiMode", true)
                ss.put("grpcSettings", g)
            }
            "xhttp" -> {
                val x = JSONObject().put("path", p["path"] ?: "/")
                    .put("host", (p["host"] ?: "").ifBlank { host })
                if (!p["mode"].isNullOrBlank()) x.put("mode", p["mode"])
                if (!p["extra"].isNullOrBlank()) {
                    try { x.put("extra", JSONObject(p["extra"])) }
                    catch (_: Exception) {
                        LogStore.error("NET", "xhttp extra خوانده نشد و حذف شد")
                    }
                }
                ss.put("xhttpSettings", x)
            }
            "httpupgrade" -> ss.put("httpupgradeSettings", JSONObject()
                .put("path", p["path"] ?: "/")
                .put("host", (p["host"] ?: "").ifBlank { host }))
            "h2" -> ss.put("httpSettings", JSONObject()
                .put("path", p["path"] ?: "/")
                .put("host", JSONArray().put((p["host"] ?: p["sni"] ?: host).ifBlank { host })))
        }
        when (security) {
            "tls" -> {
                val t = JSONObject()
                    .put("serverName", (p["sni"] ?: p["host"] ?: host).ifBlank { host })
                    .put("fingerprint", fpOf(p))
                    .put("allowInsecure", p["allowInsecure"] == "1" || p["insecure"] == "1")
                if (!p["alpn"].isNullOrBlank()) {
                    t.put("alpn", JSONArray(p["alpn"]!!.split(",")))
                } else if (net == "ws" && (!p["dialMode"].isNullOrBlank() ||
                        p["frag"] in listOf("1", "2") || p["ech"] == "1")) {
                    // Forced ALPN only for panel-style methods,
                    // not every ws config (v6.11.3).
                    t.put("alpn", JSONArray().put("http/1.1"))
                }
                // ECH: format verified against Xray docs for
                // v26.11.9: "<domain>+<DoH URL>" is correct.
                // Phone log 2026-12-26: the DoH itself was
                // unreachable, so Xray got no ECHConfig and
                // failed with "malformed ECHConfigList".
                // The caller pre-checks the DoH and skips ECH
                // methods fast when it does not answer.
                if (p["ech"] == "1") t.put("echConfigList",
                    "cloudflare-ech.com+" + Prefs.str(
                        "kt_ech_doh",
                        "https://dns.alidns.com/dns-query"))
                ss.put("tlsSettings", t)
            }
            "reality" -> {
                val r = JSONObject()
                    .put("serverName", (p["sni"] ?: host).ifBlank { host })
                    .put("fingerprint", fpOf(p))
                    .put("publicKey", p["pbk"] ?: "")
                    .put("shortId", p["sid"] ?: "")
                if (!p["spx"].isNullOrBlank()) r.put("spiderX", p["spx"])
                ss.put("realitySettings", r)
            }
        }
        // Fragment (v6.9.9): split the TLS ClientHello so DPI
        // cannot read the SNI. frag=1 tlshello, frag=2 packets 1-1.
        // dialMode (v6.10.0): was present in the link but never
        // applied here, so the Unsafe/dialMode method did nothing.
        // Reference panels enable dialMode by default on pages.dev;
        // apply it in sockopt, merged with fragment when both set.
        val sockopt = JSONObject()
        when (p["frag"]) {
            "1", "2" -> sockopt.put("dialerProxy",
                if (p["frag"] == "2") "fragment2" else "fragment")
                .put("tcpNoDelay", true)
        }
        if (!p["dialMode"].isNullOrBlank())
            sockopt.put("dialMode", p["dialMode"])
        if (sockopt.length() > 0) ss.put("sockopt", sockopt)
        // finalMask from link (merge): JSON object param.
        val fm = p["fm"] ?: p["finalMask"] ?: p["finalmask"]
        // F&F auto (Patt idea, own code): Irancell-style firewall
        // profile = tlshello fragment finalMask + restricted
        // cipher suites, only when user enabled it and the link
        // carries no finalMask of its own.
        if (fm.isNullOrBlank() && security == "tls" &&
            Prefs.bool("ff_auto", false)) {
            ss.put("finalmask", JSONObject().put("tcp",
                JSONArray().put(JSONObject()
                    .put("type", "fragment")
                    .put("settings", JSONObject()
                        .put("packets", "tlshello")
                        .put("length", "1-3")
                        .put("delay", "0")))))
            ss.optJSONObject("tlsSettings")?.put("cipherSuites",
                "TLS_AES_128_GCM_SHA256:" +
                "TLS_CHACHA20_POLY1305_SHA256:" +
                "TLS_AES_256_GCM_SHA384")
        }
        if (!fm.isNullOrBlank()) {
            try { ss.put("finalmask", JSONObject(
                java.net.URLDecoder.decode(fm, "UTF-8"))) }
            catch (_: Exception) {
                LogStore.error("NET", "finalMask کانفیگ خوانده نشد")
            }
        }
        return ss
    }


    /** Fingerprint shuffle (Omni idea): fp=random/shuffle picks
     * a real uTLS fingerprint per connect; explicit fp kept. */
    private fun fpOf(p: Map<String, String>): String {
        val fp = p["fp"]?.lowercase().orEmpty()
        return if (fp in listOf("", "random", "shuffle", "randomized"))
            listOf("chrome", "firefox", "safari", "edge", "ios")
                .random()
        else fp
    }

    /** Fragment freedom outbounds (finalmask, same format as the
     *  proven Iran-config fragmentation). Added to every Xray
     *  config so frag=1/2 links really fragment. */
    /** True only when this outbound really dials via fragment. */
    fun needsFragment(ob: JSONObject): Boolean =
        ob.optJSONObject("streamSettings")?.optJSONObject("sockopt")
            ?.optString("dialerProxy") in listOf("fragment", "fragment2")

    fun fragmentOutbounds(): JSONArray {
        fun frag(tag: String, packets: String, length: String,
                 delayV: String) = JSONObject()
            .put("tag", tag).put("protocol", "freedom")
            .put("streamSettings", JSONObject()
                .put("finalmask", JSONObject().put("tcp",
                    JSONArray().put(JSONObject()
                        .put("type", "fragment")
                        .put("settings", JSONObject()
                            .put("packets", packets)
                            .put("length", length)
                            .put("delay", delayV)))))
                .put("sockopt", JSONObject()
                    .put("tcpNoDelay", true)
                    .put("domainStrategy", "UseIP")))
        return JSONArray()
            .put(frag("fragment", "tlshello", "10-20", "10-20"))
            .put(frag("fragment2", "1-1", "10-30", "5-15"))
    }

    /** socks://[user:pass@]host:port#name and http(s):// proxy links
     *  (v2rayNG supports SOCKS/HTTP configs; Xray runs both). */
    private fun parseProxyLink(link: String, protocol: String): Parsed {
        val body = link.substringAfter("://")
        val name = URLDecoder.decode(body.substringAfter("#", protocol), "UTF-8")
        val main = body.substringBefore("#").substringBefore("?")
            .substringBefore("/")
        val userInfo = main.substringBeforeLast("@", "")
        val hostPort = main.substringAfterLast("@")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val server = JSONObject().put("address", host).put("port", port)
        if (userInfo.isNotBlank()) {
            // Plain user:pass (a colon cannot be base64) or base64.
            val cred = if (userInfo.contains(":"))
                pctDecode(userInfo)
            else try {
                String(b64Decode(userInfo), Charsets.UTF_8)
            } catch (_: Exception) { pctDecode(userInfo) }
            if (":" in cred) server.put("users", JSONArray().put(
                JSONObject().put("user", cred.substringBefore(":"))
                    .put("pass", cred.substringAfter(":"))))
        }
        val settings = JSONObject().put("address", host).put("port", port)
        server.optJSONArray("users")?.let { settings.put("users", it) }
        val outbound = JSONObject().put("tag", "proxy")
            .put("protocol", protocol).put("settings", settings)
        return Parsed(name.ifBlank { protocol }, protocol, host, port,
            outbound, link)
    }

    private fun parseVless(link: String): Parsed {
        val body = link.removePrefix("vless://")
        val name = URLDecoder.decode(body.substringAfter("#", "VLESS"), "UTF-8")
        val main = body.substringBefore("#")
        val uuid = main.substringBefore("@")
        val hostPort = main.substringAfter("@").substringBefore("?")
            .substringBefore("/")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val p = queryParams(main.substringAfter("?", ""))
        val user = JSONObject().put("id", uuid).put("encryption", p["encryption"] ?: "none")
        if (!p["flow"].isNullOrBlank()) user.put("flow", p["flow"])
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", JSONObject().put("address", host)
                .put("port", port).put("id", uuid)
                .put("encryption", p["encryption"] ?: "none")
                .apply { if (!p["flow"].isNullOrBlank()) put("flow", p["flow"]) })
            .put("streamSettings", streamSettings(p, "none", host))
        return Parsed(name, "vless", host, port, outbound, link)
    }

    private fun parseVmess(link: String): Parsed {
        val b64 = link.removePrefix("vmess://").substringBefore("#")
            .substringBefore("?")
        val json = JSONObject(String(b64Decode(b64), Charsets.UTF_8))
        val host = json.optString("add"); val port = json.optInt("port")
        val p = mapOf(
            "type" to json.optString("net", "tcp"),
            "security" to json.optString("tls", "none").ifBlank { "none" },
            "host" to json.optString("host"), "path" to json.optString("path"),
            "sni" to json.optString("sni", json.optString("host")),
            "fp" to json.optString("fp", "chrome"),
            "alpn" to json.optString("alpn"),
            "serviceName" to json.optString("path"),
        )
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "vmess")
            .put("settings", JSONObject().put("address", host)
                .put("port", port).put("id", json.optString("id"))
                .put("alterId", json.optInt("aid", 0))
                .put("security", json.optString("scy", "auto")))
            .put("streamSettings", streamSettings(p, "none", host))
        return Parsed(json.optString("ps", "VMess"), "vmess", host, port, outbound, link)
    }

    private fun parseTrojan(link: String): Parsed {
        val body = link.removePrefix("trojan://")
        val name = URLDecoder.decode(body.substringAfter("#", "Trojan"), "UTF-8")
        val main = body.substringBefore("#")
        val password = pctDecode(main.substringBefore("@"))
        val hostPort = main.substringAfter("@").substringBefore("?")
            .substringBefore("/")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toInt()
        val p = queryParams(main.substringAfter("?", ""))
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "trojan")
            .put("settings", JSONObject().put("address", host)
                .put("port", port).put("password", password))
            .put("streamSettings", streamSettings(p, "tls", host))
        return Parsed(name, "trojan", host, port, outbound, link)
    }

    private fun parseShadowsocks(link: String): Parsed {
        val body = link.removePrefix("ss://")
        val name = URLDecoder.decode(body.substringAfter("#", "Shadowsocks"), "UTF-8")
        val main = body.substringBefore("#").substringBefore("?")
            .substringBefore("/")
        val query = queryParams(body.substringBefore("#").substringAfter("?", ""))
        val pluginRaw = query["plugin"] ?: ""
        val plugin = pluginRaw.substringBefore(";")
        val pluginOpts = pluginRaw.substringAfter(";", "")
        val (method, password, host, port) = if (main.contains("@")) {
            val userInfo = main.substringBeforeLast("@")
            val hostPort = main.substringAfterLast("@")
            // SIP002 plain method:password (incl. SS-2022, whose
            // password is a base64 key kept verbatim) or base64
            // method:password. A colon cannot occur in base64.
            val decoded = if (userInfo.contains(":"))
                pctDecode(userInfo)
            else try {
                String(b64Decode(userInfo), Charsets.UTF_8)
            } catch (_: Exception) { pctDecode(userInfo) }
            listOf(decoded.substringBefore(":"), decoded.substringAfter(":"),
                hostPort.substringBeforeLast(":").trim('[', ']'),
                hostPort.substringAfterLast(":"))
        } else {
            val decoded = String(b64Decode(main), Charsets.UTF_8)
            val cred = decoded.substringBeforeLast("@")
            val hostPort = decoded.substringAfterLast("@")
            listOf(cred.substringBefore(":"), cred.substringAfter(":"),
                hostPort.substringBeforeLast(":").trim('[', ']'),
                hostPort.substringAfterLast(":"))
        }
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("address", host)
                .put("port", port.toInt())
                .put("method", method.trim().lowercase())
                .put("password", password))
        return Parsed(name, "shadowsocks", host, port.toInt(), outbound, link, plugin, pluginOpts)
    }

    /** WireGuard .conf (official account file) -> Xray outbound. */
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

    /** General tunnel DNS, un-polluted: if dns_server was overwritten by
     *  the sanction-DNS screen (equal to dns_sanction_server), fall back
     *  to 1.1.1.1 instead of silently using Shecan for everything. */
    fun generalDns(): String {
        val dns = validDns(Prefs.dnsServer)
        return if (dns == Prefs.dnsSanctionServer) "1.1.1.1" else dns
    }

    private fun buildConfig(
        outbound: JSONObject, port: Int, dnsOverride: String = "",
        entryPort: Int = 0, outlineMode: Boolean = false,
        torRelayMode: Boolean = false,
    ): JSONObject {
        // Tor relay must be ISOLATED from v2kurd scope settings:
        // a leftover active scope leaked sniffing/rules/mux into
        // the relay, and IPIfNonMatch made Xray resolve every
        // domain itself over DNS-through-Tor before dialing —
        // akma obfs4 log 2027-01-01: Tor 100%, relay up, proof
        // hosts accepted but never answered. Relay = plain
        // pass-through: domain names go to Tor SOCKS untouched
        // (remote DNS by Tor, socks5h), no sniffing, no rules.
        val scope = if (torRelayMode) "" else V2Settings.activeScope
        val sniffing = if (torRelayMode) false
            else if (scope.isBlank()) Prefs.bool("sniffing", true)
            else V2Settings.bool(scope, "sniffing", true)
        val routeOnly = scope.isNotBlank() &&
            V2Settings.bool(scope, "route_only", false)
        val dnsOnly = dnsOverride.isNotBlank()
        // vpn_dns (v2kurd/free): the core resolves through the same
        // server the TUN hands to apps, when a valid IPv4 was set.
        val vpnDns = if (scope.isBlank() || dnsOnly) ""
            else V2Settings.str(scope, "vpn_dns", "").trim()
                .takeIf { validDns(it) == it } ?: ""
        // v6.14.36 DNSCrypt: dnsOverride may be host:port
        // (127.0.0.1:53535, the local dnscrypt-proxy listener).
        // Xray's own DNS uses that exact port and app DNS on
        // port 53 is redirected to it below; plain-IP overrides
        // keep the proven port-53 path unchanged.
        val dnsHostPort = dnsOverride.trim().let { v ->
            val i = v.lastIndexOf(':')
            if (dnsOnly && i > 0) {
                val h = validDns(v.substring(0, i))
                val p = v.substring(i + 1).toIntOrNull()
                if (p != null && p in 1..65535 && h == v.substring(0, i))
                    h to p else null
            } else null
        }
        val dns = when {
            dnsHostPort != null -> dnsHostPort.first
            dnsOnly -> validDns(dnsOverride)
            vpnDns.isNotBlank() -> vpnDns
            else -> generalDns()
        }
        val dnsPort = dnsHostPort?.second ?: 53
        val rules = JSONArray()
        val fakeDnsEarly = !outlineMode && scope.isNotBlank() && !dnsOnly &&
            V2Settings.bool(scope, "fakedns", false)
        if (fakeDnsEarly) {
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp,tcp").put("port", "53")
                .put("outboundTag", "dns-out"))
        }
        if (torRelayMode) {
            // Tor relay: Tor has no UDP at all. App DNS (UDP/53)
            // is answered by DNS-over-TCP through Tor (dns-out
            // below); every other UDP packet is dropped here
            // cleanly so it never reaches Tor's SOCKS as a
            // malformed request. TCP goes to Tor untouched.
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp").put("port", "53")
                .put("outboundTag", "dns-out"))
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp")
                .put("outboundTag", "block"))
        }
        if (outlineMode) {
            // Outline ONLY: app DNS (UDP/53) goes to the DNS
            // outbound FIRST (answered by DoH below, never
            // plain/poisoned), QUIC UDP/443 is blocked so
            // apps fall back to TCP through the ss tunnel.
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp").put("port", "53")
                .put("outboundTag", "dns-out"))
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp").put("port", "443")
                .put("outboundTag", "block"))
        }
        if (dnsPort != 53) {
            // App DNS (UDP/TCP 53) -> local DNSCrypt listener.
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp,tcp").put("port", "53")
                .put("outboundTag", "dns-redirect"))
        }
        rules.put(JSONObject().put("type", "field")
            .put("inboundTag", JSONArray().put("dns-in"))
            .put("outboundTag", "proxy"))
        // v6.13.44 (akma): Gemini/YouTube no-hang — reject QUIC
        // (UDP/443) fast in config scopes so apps fall back to
        // TCP immediately instead of hanging. Toggle in v2kurd
        // settings (quic_reject, default on).
        if (scope.isNotBlank() && (scope.isBlank() || V2Settings.bool(scope, "quic_reject", true))) {
            rules.put(JSONObject().put("type", "field")
                .put("network", "udp").put("port", "443")
                .put("outboundTag", "block"))
        }
        val extra = V2Settings.xrayRules()
        for (i in 0 until extra.length()) rules.put(extra.getJSONObject(i))
        // Mux (v6.4.0 settings): real mux block on the proxy outbound.
        val ob = JSONObject(outbound.toString())
        // KURD BRIDGE chain (v6.8.0, own code): the exit config is never
        // dialed directly; Xray dials it through the WARP MASQUE entry
        // SOCKS via dialerProxy.
        if (entryPort > 0) {
            val stream = ob.optJSONObject("streamSettings") ?: JSONObject()
            val sockopt = stream.optJSONObject("sockopt") ?: JSONObject()
            sockopt.put("dialerProxy", "wayout-entry")
            stream.put("sockopt", sockopt)
            ob.put("streamSettings", stream)
        }
        if (scope.isNotBlank() && V2Settings.bool(scope, "mux_enabled", false)) {
            ob.put("mux", JSONObject().put("enabled", true)
                .put("concurrency",
                    V2Settings.int(scope, "mux_tcp", 8).coerceIn(-1, 1024))
                .put("xudpConcurrency",
                    V2Settings.int(scope, "mux_xudp", 8).coerceIn(-1, 1024))
                .put("xudpProxyUDP443",
                    V2Settings.str(scope, "mux_quic", "reject")))
        }
        val socksUdp = scope.isBlank() ||
            V2Settings.bool(scope, "socks_udp", true)
        val lan = if (scope.isBlank()) Prefs.lanShare
            else V2Settings.bool(scope, "lan_share", false)
        // proxy_user/proxy_pass protect only the LAN exposure.
        // Auth on the single 0.0.0.0 inbound also locked out hev
        // (it connects to 127.0.0.1 without credentials), so with
        // credentials set the authenticated inbound binds the LAN
        // address(es) on the same port and 127.0.0.1 stays open
        // for hev. No private LAN address = nothing to expose;
        // keep localhost-only and say so in the log.
        val lanAuth = V2Settings.lanProxyAuth(scope)
        val lanIps = if (lanAuth != null)
            V2Settings.lanIpv4Addresses() else emptyList()
        if (lanAuth != null && lanIps.isEmpty())
            LogStore.error("NET",
                "اشتراک LAN با رمز: آدرس خصوصی LAN پیدا نشد؛ " +
                    "پروکسی فقط روی خود گوشی (127.0.0.1) ماند.")
        val fakeDns = !outlineMode && scope.isNotBlank() && !dnsOnly &&
            V2Settings.bool(scope, "fakedns", false)
        fun socksInbound(tag: String, listen: String,
                         auth: Pair<String, String>?): JSONObject {
            val settings = JSONObject().put("udp", socksUdp)
            if (auth != null) settings.put("auth", "password")
                .put("accounts", JSONArray().put(JSONObject()
                    .put("user", auth.first).put("pass", auth.second)))
            return JSONObject().put("tag", tag).put("listen", listen)
                .put("port", port).put("protocol", "socks")
                .put("settings", settings)
                .put("sniffing", JSONObject()
                    .put("enabled", sniffing)
                    .put("destOverride", JSONArray().put("http")
                        .put("tls").put("quic")
                        .apply { if (fakeDns) put("fakedns") })
                    .put("routeOnly", routeOnly))
        }
        val logLevel = if (scope.isBlank())
            Prefs.str("log_level", "warning")
            else V2Settings.str(scope, "log_level", "warning")
        val strategy = if (torRelayMode) "AsIs"
            else if (scope.isBlank()) "IPIfNonMatch"
            else V2Settings.domainStrategy(scope)
        // Remote DNS from settings (DoH URL or plain IP) when set.
        val remoteDns = if (scope.isBlank()) ""
            else V2Settings.str(scope, "remote_dns", "")
        val dnsServers = JSONArray()
        if (outlineMode || torRelayMode) {
            // Plain DNS over TCP through the tunnel.
            // DoH timed out on slow free keys (akma log
            // 2026-12-31); TCP DNS is lighter and still
            // inside the tunnel, never local/poisoned.
            dnsServers.put("tcp://1.1.1.1")
            dnsServers.put("tcp://9.9.9.9")
        }
        if (!outlineMode && !dnsOnly && remoteDns.isNotBlank()) {
            dnsServers.put(JSONObject().put("address", remoteDns)
                .put("domains", JSONArray().put("geosite:geolocation-!cn")))
        }
        if (!outlineMode && !torRelayMode) {
            dnsServers.put(JSONObject().put("address", dns)
                .put("port", dnsPort))
            if (!dnsOnly && dns != "1.1.1.1")
                dnsServers.put("1.1.1.1")
        }
        // v6.11.16: direct DNS + host mappings + FakeDNS really wired
        // (were dead switches). All default off/empty = proven path.
        val directDns = if (scope.isBlank() || dnsOnly) ""
            else V2Settings.str(scope, "direct_dns", "").trim()
        if (!outlineMode && directDns.isNotBlank() &&
            directDns != "localhost") {
            dnsServers.put(JSONObject().put("address", directDns)
                .put("domains", JSONArray().put("domain:ir")
                    .put("geosite:category-ir")))
        }
        val dnsHosts = JSONObject()
        if (!outlineMode && !dnsOnly) V2Settings.dnsHostMap(scope)
            .forEach { (d, a) -> dnsHosts.put(d, a) }
        return JSONObject()
            .put("log", JSONObject().put("loglevel", logLevel))
            .put("inbounds", JSONArray().apply {
                when {
                    lanAuth != null && lanIps.isNotEmpty() -> {
                        put(socksInbound("socks-in", "127.0.0.1", null))
                        lanIps.forEachIndexed { i, ip ->
                            put(socksInbound("lan-in-$i", ip, lanAuth))
                        }
                    }
                    lan && lanAuth == null ->
                        put(socksInbound("socks-in", "0.0.0.0", null))
                    else ->
                        put(socksInbound("socks-in", "127.0.0.1", null))
                }
            })
            .put("outbounds", JSONArray().put(ob)
                .apply {
                    if (entryPort > 0) put(JSONObject()
                        .put("tag", "wayout-entry").put("protocol", "socks")
                        .put("settings", JSONObject()
                            .put("address", "127.0.0.1")
                            .put("port", entryPort)))
                }
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom")
                    .put("streamSettings", JSONObject().put("sockopt",
                        JSONObject().put("domainStrategy", "UseIP"))))
                .apply {
                    // v6.11.3: fragment outbounds only when the
                    // config actually fragments; adding finalmask
                    // outbounds to every config risked the whole
                    // Xray family if the format was rejected.
                    if (needsFragment(ob)) {
                        val f = fragmentOutbounds()
                        for (i in 0 until f.length()) put(f.getJSONObject(i))
                    }
                }
                .apply {
                    if (dnsPort != 53) put(JSONObject()
                        .put("tag", "dns-redirect")
                        .put("protocol", "freedom")
                        .put("settings", JSONObject()
                            .put("redirect", "$dns:$dnsPort")))
                }
                .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
                .put(JSONObject().put("tag", "block").put("protocol", "blackhole")))
            .put("routing", JSONObject().put("domainStrategy", strategy)
                .put("rules", rules))
            .put("dns", JSONObject().put("tag", "dns-in")
                .put("servers", dnsServers)
                .apply {
                    if (dnsHosts.length() > 0) put("hosts", dnsHosts)
                    if (fakeDns) put("fakedns", JSONArray().put(
                        JSONObject().put("ipPool", "198.18.0.0/15")
                            .put("poolSize", 10000)))
                }
                .put("queryStrategy",
                    if (!outlineMode && scope.isNotBlank() &&
                        V2Settings.bool(scope, "prefer_ipv6", false))
                        "UseIPv6" else "UseIPv4"))
    }

    /** Real ClientHello fragmentation on a freedom outbound (finalmask). */
    private fun freedomOutbound(fragment: Boolean): JSONObject {
        val ob = JSONObject().put("tag", "proxy").put("protocol", "freedom")
            .put("streamSettings", JSONObject().put("sockopt",
                JSONObject().put("domainStrategy", "UseIP")))
        if (fragment) {
            val length = Prefs.str("sni_fragment_length", "100-200").trim()
            val delayV = Prefs.str("sni_fragment_delay", "10-20").trim()
            ob.getJSONObject("streamSettings")
                .put("finalmask", JSONObject()
                .put("tcp", JSONArray().put(JSONObject()
                    .put("type", "fragment")
                    .put("settings", JSONObject()
                        .put("packets", "tlshello")
                        .put("length",
                            if (length.matches(Regex("""^\d+(-\d+)?$"""))) length else "100-200")
                        .put("delay",
                            if (delayV.matches(Regex("""^\d+(-\d+)?$"""))) delayV else "10-20")))))
        }
        return ob
    }

    suspend fun start(
        ctx: Context, parsed: Xray.Parsed, port: Int,
        cancelled: () -> Boolean = { false },
        dnsOverride: String = "", deadlineMs: Long = 30_000,
        outlineMode: Boolean = false,
    ): Result<Unit> {
        // v6.13.44 faster connect: race the host's IPs, dial the
        // fastest (SNI untouched). Failure keeps the domain.
        // Outline skips the IP swap: ss servers are dialed by
        // their real host exactly as the key says.
        val ob = JSONObject(parsed.outbound.toString())
        if (!outlineMode) try {
            val ip = FastConnect.fastestIp(parsed.address, parsed.port)
            if (ip != null) FastConnect.swapAddress(
                ob, parsed.address, ip)
        } catch (_: Throwable) {}
        return startWithOutbound(ctx, ob, port, parsed.name,
            dnsOverride, cancelled, deadlineMs,
            outlineMode = outlineMode)
    }

    /**
     * Tor relay: Xray owns the main SOCKS port, Tor listens on
     * [torPort]. TCP -> Tor SOCKS; DNS UDP/53 -> DNS-over-TCP
     * through Tor; other UDP -> blackhole (Tor has no UDP, and
     * hev udp:tcp straight into Tor flooded its log with
     * "socks5: parsing failed").
     */
    suspend fun startTorRelay(
        ctx: Context, port: Int, torPort: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 20_000,
    ): Result<Unit> {
        val ob = JSONObject().put("tag", "proxy")
            .put("protocol", "socks")
            .put("settings", JSONObject()
                .put("address", "127.0.0.1")
                .put("port", torPort))
        return startWithOutbound(ctx, ob, port, "Tor relay",
            "", cancelled, deadlineMs, torRelayMode = true)
    }

    /** KURD BRIDGE exit: [parsed] chained behind the entry SOCKS on
     *  [entryPort]; the exit server is never dialed directly. */
    suspend fun startChained(
        ctx: Context, parsed: Xray.Parsed, port: Int, entryPort: Int,
        cancelled: () -> Boolean = { false },
        dnsOverride: String = "", deadlineMs: Long = 30_000,
    ): Result<Unit> = startWithOutbound(ctx, parsed.outbound, port,
        "KURD BRIDGE · " + safeName(parsed.name), dnsOverride, cancelled, deadlineMs,
        entryPort = entryPort)

    /**
     * Direct family, three honestly different things, no server, IP stays
     * Iranian: "direct" plain freedom; "sni" freedom + real ClientHello
     * fragmentation; "iran" fragmentation + anti-sanction DNS.
     * DNS mode: freedom + sanction DNS as tunnel DNS.
     */
    suspend fun startDirect(
        ctx: Context, port: Int, dnsOverride: String = "",
        cancelled: () -> Boolean = { false }, mode: String = "direct",
        deadlineMs: Long = 30_000,
    ): Result<Unit> {
        val fragment = mode == "iran" &&
            Prefs.bool("sni_fragment", true)
        LogStore.net(when (mode) {
            "iran" -> "کانفیگ ایران: تکه‌تکه‌کردن ClientHello + DNS ضدتحریم؛ آی‌پی ایران می‌ماند"
            "dns" -> "DNS تحریم: فقط DNS عوض می‌شود ($dnsOverride)؛ ترافیک مستقیم و آی‌پی ایران می‌ماند"
            "dns_changer" -> "DNS چنجر: فقط DNS عوض می‌شود ($dnsOverride)؛ ترافیک مستقیم و آی‌پی عوض نمی‌شود"
            "dnscrypt" -> "DNSCrypt: فقط DNS رمزنگاری می‌شود ($dnsOverride)؛ ترافیک مستقیم و آی‌پی عوض نمی‌شود"
            else -> "اتصال مستقیم داخلی: بدون سرور؛ آی‌پی عوض نمی‌شود"
        })
        return startWithOutbound(ctx, freedomOutbound(fragment),
            port, mode, dnsOverride, cancelled, deadlineMs)
    }

    private suspend fun startWithOutbound(
        ctx: Context, outbound: JSONObject, port: Int, name: String,
        dnsOverride: String = "", cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000, entryPort: Int = 0,
        outlineMode: Boolean = false, torRelayMode: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ Xray داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        delay(60)
        lastConfigName = name
        val dir = File(ctx.filesDir, "xray").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        ensureGeoAssets(ctx, dir)
        cfg.writeText(buildConfig(outbound, port, dnsOverride,
            entryPort, outlineMode, torRelayMode).toString())
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
        LogStore.net("شروع هستهٔ Xray: $name روی پورت $port")
            val pb = ProcessBuilder(binary(ctx).absolutePath, "run", "-c", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val lvl = if (line.contains("error", true) || line.contains("fail", true))
                            "error" else "info"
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
                        "هستهٔ Xray متوقف شد (کد ${p.exitValue()}). کانفیگ را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (Xray)")
                    return@withContext Result.success(Unit)
                }
                delay(minOf(120L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ Xray در ${fmtMinSec(deadlineMs / 1000)} آماده نشد."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ Xray خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }

    /**
     * Manual-Aether exit hop: a second Xray with a secondary SOCKS inbound
     * on [port] (main+3). The aether core dials out through it
     * (--upstream), so exit-node/finalMask/dialMode really apply to the
     * core's own traffic. Exit-node is a saved profile name (config_<id>
     * whose parsed name matches) or empty for freedom+finalMask/dialMode.
     */
    /** Names usable as exit-node: saved non-Aether config profiles. */
    fun exitNodeNames(): List<String> {
        val names = mutableListOf<String>()
        for ((k, v) in Prefs.all()) {
            if (!k.startsWith("config_") || k.endsWith("_selected_name") ||
                v !is String || v.isBlank()) continue
            parseAny(v)?.name?.takeIf { it.isNotBlank() }
                ?.let { if (it !in names) names += it }
        }
        return names.sorted()
    }

    suspend fun startExitHop(
        ctx: Context, port: Int, exitNode: String,
        finalMask: String, dialMode: String,
        deadlineMs: Long = 15_000,
        tcpUserTimeout: String = "", targetStrategy: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (deadlineMs <= 0) return@withContext Result.failure(
            IllegalStateException("برای هاپ خروجی در سقف زمانی تست وقتی نماند."))
        if (!isInstalled(ctx)) return@withContext Result.failure(
            IllegalStateException("هستهٔ Xray داخل برنامه نیست؛ هاپ خروجی ساخته نشد."))
        stopExitHop()
        val exitOutbound: JSONObject
        val name = exitNode.trim()
        if (name.isEmpty() || name.equals("freedom", true)) {
            exitOutbound = JSONObject().put("tag", "exit-node")
                .put("protocol", "freedom")
            val fm = finalMask.trim()
            val stream = JSONObject().put("sockopt",
                JSONObject().put("domainStrategy", "UseIP"))
            if (fm.isNotEmpty()) {
                val parsedFm = try { JSONObject(fm) } catch (_: Exception) { null }
                    ?: return@withContext Result.failure(IllegalStateException(
                        "finalMask باید یک آبجکت JSON درست باشد."))
                stream.put("finalmask", parsedFm)
            }
            if (dialMode.isNotBlank()) {
                stream.getJSONObject("sockopt")
                    .put("dialMode", dialMode)
            }
            tcpUserTimeout.trim().toIntOrNull()?.takeIf { it > 0 }?.let {
                stream.getJSONObject("sockopt").put("tcpUserTimeout", it)
            }
            if (targetStrategy.isNotBlank())
                stream.getJSONObject("sockopt")
                    .put("domainStrategy", targetStrategy)
            if (stream.length() > 0) exitOutbound.put("streamSettings", stream)
        } else {
            var found: Parsed? = null
            var matches = 0
            for ((k, v) in Prefs.all()) {
                if (!k.startsWith("config_") || k.endsWith("_selected_name") ||
                    v !is String || v.isBlank()) continue
                val parsed = parseAny(v) ?: continue
                if (parsed.name == name || k.removePrefix("config_") == name) {
                    found = parsed; matches++
                }
            }
            if (matches > 1) return@withContext Result.failure(
                IllegalStateException(
                    "exit-node «$name» تکراری است؛ اسم کانفیگ‌ها را جدا کن. هسته اجرا نشد."))
            val parsed = found ?: return@withContext Result.failure(
                IllegalStateException(
                    "exit-node «$name» پیدا نشد؛ اول آن کانفیگ را ذخیره کن. هسته اجرا نشد تا ترافیک از کنارش رد نشود."))
            exitOutbound = JSONObject(parsed.outbound.toString()).put("tag", "exit-node")
            LogStore.net("exit-node: ${safeName(parsed.name)} (${parsed.protocol})")
        }
        val cfgJson = JSONObject()
            .put("log", JSONObject().put("loglevel", Prefs.str("log_level", "warning")))
            .put("inbounds", JSONArray().put(JSONObject()
                .put("tag", "secondary-socks")
                .put("listen", "127.0.0.1").put("port", port)
                .put("protocol", "socks")
                .put("settings", JSONObject().put("udp", true))))
            .put("outbounds", JSONArray().put(exitOutbound)
                .apply {
                    if (needsFragment(exitOutbound)) {
                        val f = fragmentOutbounds()
                        for (i in 0 until f.length()) put(f.getJSONObject(i))
                    }
                }
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom")))
            .put("routing", JSONObject().put("rules", JSONArray().put(
                JSONObject().put("type", "field")
                    .put("inboundTag", JSONArray().put("secondary-socks"))
                    .put("outboundTag", "exit-node"))))
        val dir = File(ctx.filesDir, "xray").apply { mkdirs() }
        val cfg = File(dir, "exit-hop.json")
        try {
        cfg.writeText(cfgJson.toString())
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
            val pb = ProcessBuilder(binary(ctx).absolutePath, "run", "-c", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
            val p = pb.start()
            hopProcess = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        LogStore.add("NET", "exit-hop: ${line.take(250)}",
                            if (line.contains("error", true)) "error" else "info")
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + deadlineMs
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive) {
                    if (hopProcess === p) hopProcess = null
                    return@withContext Result.failure(
                        IllegalStateException(
                            "هاپ خروجی Xray متوقف شد (کد ${p.exitValue()}). finalMask/dialMode را بررسی کن."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("هاپ خروجی آماده شد روی پورت $port")
                    return@withContext Result.success(Unit)
                }
                delay(minOf(120L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stopExitHop()
            Result.failure(IllegalStateException(
                "هاپ خروجی در ${fmtMinSec(deadlineMs / 1000)} آماده نشد."))
        } catch (e: CancellationException) { stopExitHop(); throw e
        } catch (t: Throwable) {
            stopExitHop()
            Result.failure(IllegalStateException(
                "هاپ خروجی خطای داخلی داد (${t.javaClass.simpleName})"))
        }
    }

    fun stopExitHop() {
        val p = hopProcess ?: return
        // Descendants first; keep the reference until really dead.
        if (CoreProcesses.killTree(p) && hopProcess === p) hopProcess = null
    }

    fun isHopRunning(): Boolean = hopProcess?.isAlive == true

    /** Synchronous stop: descendants first, then destroy/escalate.
     *  The reference is kept until the core is really dead. Call off
     *  the UI thread. */
    fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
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
    /** Raw links incl. sing-box-only protocols (hysteria2/tuic),
     *  for the game booster TR/DE hunt (v6.8.6). */
    @Volatile var rawLinks: List<String> = emptyList()
        private set
    @Volatile var lastFetch: Long = 0
        private set

    /** User-editable subscription URLs (one per line). Defaults are public aggregators. */
    fun subscriptionUrls(): List<String> {
        val custom = Prefs.str("pool_subs", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return custom.ifEmpty {
            listOf(
                // Same proven feed the free-config section uses.
                "https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt",
                "https://cdn.jsdelivr.net/gh/patterniha/Free-Configs@main/configs.txt",
                "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/top100.txt",
            )
        }
    }

    suspend fun fetch(timeoutMs: Int = 20_000, proxyPort: Int = 0,
                      extraUrls: List<String> = emptyList(),
                      onlyUrls: List<String> = emptyList()): Result<Int> = withContext(Dispatchers.IO) {
        val links = LinkedHashSet<String>()
        var ok = 0
        // timeoutMs is the whole fetch budget (test cap): four URLs at
        // timeoutMs each used to blow a 15s protocol cap on its own.
        val fetchDeadline = System.currentTimeMillis() + timeoutMs
        for (url in (if (onlyUrls.isNotEmpty()) onlyUrls else extraUrls + subscriptionUrls()).distinct()) {
            if (links.size >= 80) break // enough exits; save time
            val remainMs = (fetchDeadline - System.currentTimeMillis()).toInt()
            if (remainMs <= 0) break
            val host = try { URL(url).host } catch (_: Throwable) { "?" }
            try {
                val body = httpGet(url, minOf(remainMs, 20_000),
                    proxyPort)
                if (body == null) {
                    LogStore.error("NET",
                        "لیست کانفیگ از $host گرفته نشد" +
                            if (proxyPort > 0) " (از داخل تونل)" else "")
                    continue
                }
                ok++
                LogStore.net("لیست کانفیگ از $host گرفته شد")
                val text = if (body.contains("://")) body else try {
                    String(Xray.b64Decode(body), Charsets.UTF_8)
                } catch (_: Exception) { body }
                text.lineSequence().map { it.trim() }
                    .filter { it.startsWith("vless://") || it.startsWith("vmess://") ||
                        it.startsWith("trojan://") || it.startsWith("ss://") ||
                        it.startsWith("hysteria2://") || it.startsWith("hy2://") ||
                        it.startsWith("tuic://") }
                    .take(250).forEach { links.add(it) }
            } catch (e: CancellationException) { throw e
            } catch (t: Throwable) {
                LogStore.error("NET",
                    "لیست کانفیگ از $host نشد: " +
                        "${t.javaClass.simpleName} ${t.message ?: ""}")
            }
        }
        if (ok == 0 || links.isEmpty()) {
            // v6.8.4: last good list survives as fallback, so one
            // failed fetch (KURD BRIDGE on akma's phone) is not fatal.
            val saved = Prefs.str("pool_last_links", "").lines()
                .map { it.trim() }.filter { it.contains("://") }
            if (saved.isNotEmpty()) rawLinks = saved
            if (saved.isNotEmpty() && entries.isEmpty()) {
                entries = saved.mapNotNull { Xray.parseLink(it) }
                    .take(200).map { Entry(it) }
                LogStore.net("از لیست ذخیره‌شدهٔ قبلی استفاده شد " +
                    "(${entries.size} کانفیگ)")
                if (entries.isNotEmpty())
                    return@withContext Result.success(entries.size)
            }
            if (entries.isNotEmpty())
                return@withContext Result.success(entries.size)
            return@withContext Result.failure(
                IllegalStateException("هیچ اشتراکی دانلود نشد. اینترنت یا آدرس اشتراک را بررسی کن."))
        }
        rawLinks = links.toList()
        val parsed = links.mapNotNull { Xray.parseLink(it) }.take(200)
        entries = parsed.map { Entry(it) }
        lastFetch = System.currentTimeMillis()
        Prefs.setStr("pool_last_links",
            links.take(150).joinToString("\n"))
        LogStore.net("استخر کانفیگ: ${entries.size} کانفیگ گرفته شد")
        Result.success(entries.size)
    }

    /**
     * Real test: TCP connect, plus a TLS handshake with the config's SNI
     * when the config uses TLS/REALITY (where filtering usually hits).
     * The final proof is still traffic through the started core.
     */
    suspend fun test(
        limit: Int = 60, timeoutMs: Int = 4_000,
        overallMs: Long = Long.MAX_VALUE,
    ): List<Entry> {
        val sample = entries.shuffled().take(limit)
        // Bounded: 60-120 simultaneous sockets+TLS handshakes was an
        // OOM/FD-exhaustion crash path during test-all on weak phones.
        val sem = Semaphore(4)
        // Detached scope: coroutineScope would wait for every blocking
        // socket probe even after the overall cap, blowing the test
        // budget. Probes are socket-timeout bounded and end on their own.
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val jobs = sample.map { e ->
            scope.async {
                sem.withPermit {
                    try {
                        e.pingMs = tcpPing(e.parsed.address, e.parsed.port,
                            timeoutMs)
                        if (e.pingMs >= 0 && needsTls(e.parsed)) {
                            val tls = tlsPing(e.parsed, timeoutMs)
                            e.pingMs = if (tls >= 0) e.pingMs + tls else -1
                        }
                    } catch (_: Throwable) { e.pingMs = -1 }
                    e
                }
            }
        }
        // Overall cap (test budget): entries not finished in time are
        // dropped, never waited on past the cap.
        val done = if (overallMs == Long.MAX_VALUE) jobs.awaitAll()
            else kotlinx.coroutines.withTimeoutOrNull(overallMs) {
                jobs.awaitAll()
            } ?: jobs.filter { it.isCompleted }
                .mapNotNull { try { it.await() } catch (_: Throwable) { null } }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        return done.filter { it.pingMs >= 0 }.sortedBy { it.pingMs }
    }

    private fun needsTls(parsed: Xray.Parsed): Boolean {
        val ss = parsed.outbound.optJSONObject("streamSettings") ?: return false
        if (ss.optString("security") != "tls") return false
        return ss.optJSONObject("tlsSettings")?.optBoolean("allowInsecure") != true
    }

    private fun tlsPing(parsed: Xray.Parsed, timeoutMs: Int = 5_000): Long = try {
        val ss = parsed.outbound.optJSONObject("streamSettings")
        val sni = ss?.optJSONObject("tlsSettings")?.optString("serverName")
            ?.ifBlank { null }
            ?: ss?.optJSONObject("realitySettings")?.optString("serverName")
                ?.ifBlank { null }
            ?: parsed.address
        val t0 = System.currentTimeMillis()
        val factory = javax.net.ssl.SSLSocketFactory.getDefault()
            as javax.net.ssl.SSLSocketFactory
        val socket = factory.createSocket() as javax.net.ssl.SSLSocket
        socket.use { s ->
            s.connect(InetSocketAddress(parsed.address, parsed.port), timeoutMs)
            s.soTimeout = timeoutMs
            val params = s.sslParameters
            params.serverNames = listOf(javax.net.ssl.SNIHostName(sni))
            s.sslParameters = params
            s.startHandshake()
        }
        System.currentTimeMillis() - t0
    } catch (_: Exception) { -1L }

    fun tcpPing(host: String, port: Int, timeoutMs: Int = 4000): Long = try {
        val t0 = System.currentTimeMillis()
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        System.currentTimeMillis() - t0
    } catch (_: Exception) { -1L }

    /** Public text fetch for FreeSocks subscription import. */
    fun fetchText(url: String, timeoutMs: Int = 20_000,
                  headers: Map<String, String> = emptyMap()): String? =
        try { httpGet(url, timeoutMs, 0, headers) }
        catch (_: Throwable) { null }

    private fun httpGet(url: String, timeoutMs: Int = 20_000,
                        proxyPort: Int = 0,
                        headers: Map<String, String> = emptyMap()): String? {
        if (timeoutMs <= 0) return null
        // v6.8.4 root cause (KURD BRIDGE, akma's phone): Java SOCKS proxy
        // resolves the target host LOCALLY, so filtered/poisoned DNS
        // killed the fetch in ~3s even though the entry tunnel was
        // up. Manual SOCKS5 with domain address = remote DNS inside
        // the tunnel, then TLS with SNI + hostname verification.
        if (proxyPort > 0) return httpGetViaSocks(url, timeoutMs, proxyPort)
        val conn = URL(url).openConnection() as HttpsURLConnection
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        val deadline = System.currentTimeMillis() + timeoutMs
        conn.setRequestProperty("User-Agent",
            headers["User-Agent"] ?: "KURD-VPN")
        headers.forEach { (k, v) ->
            if (k != "User-Agent") conn.setRequestProperty(k, v)
        }
        if (conn.responseCode != 200) { conn.disconnect(); return null }
        // Capped read: a huge/hostile subscription body must not OOM
        // the app during test-all (unbounded readText did exactly that).
        val cap = 2_000_000
        val out = StringBuilder()
        conn.inputStream.bufferedReader().use { r ->
            val buf = CharArray(8192)
            while (out.length < cap &&
                System.currentTimeMillis() < deadline) {
                val n = r.read(buf)
                if (n < 0) break
                out.append(buf, 0, minOf(n, cap - out.length))
            }
        }
        conn.disconnect()
        return out.toString()
    }

    /** HTTPS GET through a local SOCKS5 with remote DNS (domain
     *  address type), SNI and hostname verification. Follows up to
     *  3 redirects; body capped at 2 MB. Own implementation. */
    fun httpGetViaSocks(url: String, timeoutMs: Int,
                                proxyPort: Int, depth: Int = 0,
                                probe: Boolean = false): String? {
        val u = URL(url)
        val host = u.host
        val port = if (u.port > 0) u.port else 443
        val path = (u.path.ifBlank { "/" }) +
            if (u.query.isNullOrBlank()) "" else "?" + u.query
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remain(): Int =
            (deadline - System.currentTimeMillis()).toInt()
                .coerceAtLeast(1)
        Socket().use { raw ->
            raw.connect(InetSocketAddress("127.0.0.1", proxyPort),
                remain())
            raw.soTimeout = remain()
            val out = raw.getOutputStream()
            val inp = raw.getInputStream()
            // SOCKS5 greeting: no auth.
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = ByteArray(2)
            if (inp.read(greet) != 2 || greet[0].toInt() != 5 ||
                greet[1].toInt() != 0) return null
            // CONNECT with domain name (remote DNS in the tunnel).
            val hb = host.toByteArray(Charsets.UTF_8)
            out.write(byteArrayOf(5, 1, 0, 3, hb.size.toByte()) + hb +
                byteArrayOf((port shr 8).toByte(), port.toByte()))
            out.flush()
            val head = ByteArray(4)
            var got = 0
            while (got < 4) {
                val n = inp.read(head, got, 4 - got)
                if (n < 0) return null
                got += n
            }
            if (head[1].toInt() != 0) return null
            val addrLen = when (head[3].toInt()) {
                1 -> 4; 4 -> 16
                3 -> inp.read().also { if (it < 0) return null }
                else -> return null
            }
            var skip = addrLen + 2
            val buf = ByteArray(256)
            while (skip > 0) {
                val n = inp.read(buf, 0, minOf(skip, buf.size))
                if (n < 0) return null
                skip -= n
            }
            val factory = javax.net.ssl.SSLSocketFactory.getDefault()
                as javax.net.ssl.SSLSocketFactory
            val tls = factory.createSocket(raw, host, port, false)
                as javax.net.ssl.SSLSocket
            tls.soTimeout = remain()
            val params = tls.sslParameters
            params.serverNames =
                listOf(javax.net.ssl.SNIHostName(host))
            params.endpointIdentificationAlgorithm = "HTTPS"
            tls.sslParameters = params
            tls.startHandshake()
            val req = "GET $path HTTP/1.1\r\nHost: $host\r\n" +
                "User-Agent: KURD-VPN\r\nAccept-Encoding: identity\r\n" +
                "Connection: close\r\n\r\n"
            tls.outputStream.write(req.toByteArray(Charsets.UTF_8))
            tls.outputStream.flush()
            val tin = tls.inputStream.buffered()
            // Status line + headers.
            fun readLine(): String? {
                val sb = StringBuilder()
                while (true) {
                    val c = tin.read()
                    if (c < 0) return if (sb.isEmpty()) null
                        else sb.toString()
                    if (c == '\n'.code) break
                    if (c != '\r'.code) sb.append(c.toChar())
                    if (sb.length > 8192) break
                }
                return sb.toString()
            }
            val status = readLine() ?: return null
            val code = status.split(" ").getOrNull(1)?.toIntOrNull()
                ?: return null
            var chunked = false
            var location: String? = null
            while (true) {
                val line = readLine() ?: break
                if (line.isEmpty()) break
                val lower = line.lowercase()
                if (lower.startsWith("transfer-encoding:") &&
                    lower.contains("chunked")) chunked = true
                if (lower.startsWith("location:"))
                    location = line.substringAfter(":").trim()
            }
            if (code in listOf(301, 302, 303, 307, 308) &&
                location != null && depth < 3) {
                val next = URL(u, location).toString()
                return httpGetViaSocks(next, remain(), proxyPort,
                    depth + 1, probe)
            }
            // v6.11.7 root cause (akma's phone log, v6.11.6):
            // WireGuard was up (exit IR/GYD) but every traffic
            // probe was rejected because generate_204 answers
            // HTTP 204 by design and only 200 counted as success.
            // 204 = success with an empty body, for probes and
            // fetches alike. A 403 from one probe endpoint (e.g.
            // cp.cloudflare.com) fails only that endpoint;
            // pingThroughSocks still tries the others, so it is
            // not a full traffic-test failure when they answer.
            if (code == 204) return ""
            if (code != 200) {
                LogStore.error("NET", if (probe)
                    "تست ترافیک از داخل تونل به $host: جواب HTTP $code"
                    else "لیست کانفیگ از $host: جواب HTTP $code")
                return null
            }
            val cap = 2_000_000
            val body = StringBuilder()
            if (chunked) {
                while (body.length < cap &&
                    System.currentTimeMillis() < deadline) {
                    val sizeLine = readLine() ?: break
                    val size = sizeLine.trim()
                        .substringBefore(";").toIntOrNull(16) ?: break
                    if (size <= 0) break
                    var left = size
                    val chunk = ByteArray(8192)
                    while (left > 0) {
                        val n = tin.read(chunk, 0,
                            minOf(left, chunk.size))
                        if (n < 0) break
                        body.append(String(chunk, 0, n,
                            Charsets.UTF_8))
                        left -= n
                    }
                    readLine() // trailing CRLF
                }
            } else {
                val chunk = ByteArray(8192)
                while (body.length < cap &&
                    System.currentTimeMillis() < deadline) {
                    val n = tin.read(chunk)
                    if (n < 0) break
                    body.append(String(chunk, 0, n, Charsets.UTF_8))
                }
            }
            return body.toString()
        }
    }
}

