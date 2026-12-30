package com.kurd.vpn.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.NetworkInterface
import java.util.UUID

/**
 * v6.4.0 — shared settings/routing/subscription model for the two
 * config protocols akma asked to have V2RayNG-style sections:
 * «v2kurd» and «کانفیگ رایگان» (free). Scope is the method id; every
 * value is stored per scope (v2set_<scope>_<key>) so the two sections
 * never overwrite each other, with migration fallbacks to the old
 * global keys (sniffing / smart_iran / lan_share / log_level /
 * v2kurd_sort_after_ping / v2kurd_delete_invalid_after_ping).
 *
 * Honesty rule: a toggle shown in UI must change the generated core
 * config (Xray.buildConfig / SingBox.buildConfig read from here), the
 * TUN (KurdVpnService reads mtu/ipv6/dns), or the list behaviour.
 * Root mode cannot work without root and is shown disabled in UI.
 */
object V2Settings {
    fun key(scope: String, name: String) = "v2set_${scope}_$name"

    fun bool(scope: String, name: String, def: Boolean): Boolean {
        val k = key(scope, name)
        if (Prefs.all().containsKey(k)) return Prefs.bool(k, def)
        // Migration from the old global keys.
        return when (name) {
            "sniffing" -> Prefs.bool("sniffing", def)
            "lan_share" -> Prefs.bool("lan_share", def)
            "sort_after_ping" -> Prefs.bool("v2kurd_sort_after_ping", def)
            "delete_invalid_after_ping" ->
                Prefs.bool("v2kurd_delete_invalid_after_ping", def)
            else -> def
        }
    }
    fun setBool(scope: String, name: String, v: Boolean) =
        Prefs.setBool(key(scope, name), v)

    fun str(scope: String, name: String, def: String): String {
        val k = key(scope, name)
        if (Prefs.all().containsKey(k)) return Prefs.str(k, def)
        return when (name) {
            "log_level" -> Prefs.str("log_level", def)
            "engine" -> Prefs.str("engine_$scope", def)
            else -> def
        }
    }
    fun setStr(scope: String, name: String, v: String) {
        Prefs.setStr(key(scope, name), v)
        // Keep the legacy keys the rest of the app reads in sync.
        when (name) {
            "engine" -> Prefs.setStr("engine_$scope", v)
            "log_level" -> Prefs.setStr("log_level", v)
        }
    }
    fun int(scope: String, name: String, def: Int): Int =
        Prefs.int(key(scope, name), def)
    fun setInt(scope: String, name: String, v: Int) =
        Prefs.setInt(key(scope, name), v)

    /** Which scope's settings the core builders should apply. Set by
     *  the service right before starting a config core; "" = legacy
     *  global behaviour for every other method. */
    @Volatile var activeScope: String = ""

    /** dns_hosts setting ("domain:address,...") as a clean map.
     *  Address may be IPv6 (colons kept after the first colon). */
    fun dnsHostMap(scope: String): Map<String, String> {
        if (scope.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        str(scope, "dns_hosts", "").split(",")
            .map { it.trim() }.filter { it.contains(":") }
            .forEach { part ->
                val d = part.substringBefore(":").trim()
                    .removePrefix(".").lowercase()
                val a = part.substringAfter(":").trim()
                if (d.isNotBlank() && a.isNotBlank() &&
                    d.none { it.isWhitespace() }) out[d] = a
            }
        return out
    }

    /** Local-proxy credentials, only when LAN sharing is on and a
     *  username was actually set. Null = no auth (localhost-only
     *  inbound, or LAN share without credentials as before). */
    fun lanProxyAuth(scope: String): Pair<String, String>? {
        if (scope.isBlank() || !bool(scope, "lan_share", false))
            return null
        val user = str(scope, "proxy_user", "").trim()
        if (user.isBlank()) return null
        return user to str(scope, "proxy_pass", "")
    }

    /** Private IPv4 addresses of up, non-loopback interfaces
     *  (Wi-Fi / hotspot). Lets the cores bind an authenticated LAN
     *  inbound on the LAN address + same port while hev keeps using
     *  the unauthenticated 127.0.0.1 inbound on that port. */
    fun lanIpv4Addresses(): List<String> = try {
        val out = mutableListOf<String>()
        val ifaces = NetworkInterface.getNetworkInterfaces()
        while (ifaces.hasMoreElements()) {
            val ni = ifaces.nextElement()
            if (!ni.isUp || ni.isLoopback) continue
            val addrs = ni.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                val ip = a.hostAddress ?: continue
                if (a.isLoopbackAddress || ip.contains(":")) continue
                val o = ip.split(".").mapNotNull { it.toIntOrNull() }
                if (o.size != 4) continue
                val priv = o[0] == 10 ||
                    (o[0] == 172 && o[1] in 16..31) ||
                    (o[0] == 192 && o[1] == 168)
                if (priv && ip !in out) out += ip
            }
        }
        out
    } catch (_: Throwable) { emptyList() }

    // ---------------- routing rules ----------------
    data class Rule(
        val id: String, val title: String, val detail: String,
        val action: String, var enabled: Boolean,
    )

    fun defaultRules(): List<Rule> = listOf(
        Rule("bittorrent", "Bypass bittorrent", "", "direct", true),
        Rule("udp443", "Block udp443", "443", "block", true),
        Rule("ads", "Block ads", "[geosite:category-ads-all]", "block", true),
        Rule("lan_ip", "Direct LAN IP", "[geoip:private]", "direct", true),
        Rule("lan_domains", "Direct LAN domains", "[geosite:private]",
            "direct", true),
        Rule("iran_domains", "Bypass Iran domains",
            "[domain:ir, geosite:category-ir]", "direct", true),
        Rule("iran_ip", "Bypass Iran IP", "[geoip:ir]", "direct", true),
    )

    fun rules(scope: String): List<Rule> {
        val raw = Prefs.str(key(scope, "routing_rules"), "")
        val out = defaultRules()
        if (raw.isBlank()) {
            // Migration: old smart_iran on = iran rules on (they already
            // default on); off keeps defaults as the photo shows.
            return out
        }
        try {
            val arr = JSONArray(raw)
            val byId = mutableMapOf<String, JSONObject>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                byId[o.optString("id")] = o
            }
            return out.map { r ->
                val o = byId[r.id]
                if (o == null) r else r.copy(
                    title = o.optString("title", r.title),
                    detail = o.optString("detail", r.detail),
                    action = o.optString("action", r.action),
                    enabled = o.optBoolean("enabled", r.enabled))
            } + arr.let {
                // Custom rules added by the user (id not in defaults).
                val extra = mutableListOf<Rule>()
                for (i in 0 until it.length()) {
                    val o = it.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isNotBlank() && out.none { d -> d.id == id }) {
                        extra += Rule(id, o.optString("title", id),
                            o.optString("detail"), o.optString("action", "direct"),
                            o.optBoolean("enabled", true))
                    }
                }
                extra
            }
        } catch (_: Throwable) { return out }
    }

    fun saveRules(scope: String, rules: List<Rule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(JSONObject().put("id", r.id).put("title", r.title)
                .put("detail", r.detail).put("action", r.action)
                .put("enabled", r.enabled))
        }
        Prefs.setStr(key(scope, "routing_rules"), arr.toString())
    }

    fun domainStrategy(scope: String): String =
        str(scope, "domain_strategy", "AsIs")
            .takeIf { it in listOf("AsIs", "IPIfNonMatch", "IPOnDemand") }
            ?: "AsIs"

    private val privateCidrs = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8",
        "::1/128", "fc00::/7", "fe80::/10")

    /** Xray field rules for the active scope (empty when no scope). */
    fun xrayRules(): JSONArray {
        val rules = JSONArray()
        val scope = activeScope
        if (scope.isBlank()) {
            if (Prefs.bool("smart_iran", false)) {
                rules.put(field("direct").put("domain",
                    JSONArray().put("domain:ir")))
                rules.put(field("direct").put("ip",
                    JSONArray(privateCidrs.take(4))))
            }
            return rules
        }
        for (r in rules(scope)) {
            if (!r.enabled) continue
            when (r.id) {
                "bittorrent" -> rules.put(field(r.action)
                    .put("protocol", JSONArray().put("bittorrent")))
                "udp443" -> rules.put(field(r.action)
                    .put("port", "443").put("network", "udp"))
                "ads" -> rules.put(field(r.action).put("domain",
                    JSONArray().put("geosite:category-ads-all")))
                "lan_ip" -> rules.put(field(r.action).put("ip",
                    JSONArray().put("geoip:private")))
                "lan_domains" -> rules.put(field(r.action).put("domain",
                    JSONArray().put("geosite:private")))
                "iran_domains" -> rules.put(field(r.action).put("domain",
                    JSONArray().put("domain:ir")
                        .put("geosite:category-ir")))
                "iran_ip" -> rules.put(field(r.action).put("ip",
                    JSONArray().put("geoip:ir")))
                else -> customXrayRule(r)?.let { rules.put(it) }
            }
        }
        return rules
    }

    private fun field(action: String): JSONObject = JSONObject()
        .put("type", "field")
        .put("outboundTag", if (action == "block") "block" else "direct")

    /** Custom rule detail grammar: domain:xx / ip:cidr / port:443 /
     *  keyword:xx, comma separated. Anything else is ignored, never
     *  guessed into a broken core config. */
    private fun customXrayRule(r: Rule): JSONObject? {
        val domains = JSONArray(); val ips = JSONArray()
        var port = ""
        r.detail.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { part ->
                when {
                    part.startsWith("domain:") -> domains.put(part)
                    part.startsWith("keyword:") -> domains.put(part)
                    part.startsWith("geosite:") -> domains.put(part)
                    part.startsWith("ip:") -> ips.put(part.removePrefix("ip:"))
                    part.startsWith("geoip:") -> ips.put(part)
                    part.startsWith("port:") ->
                        port = part.removePrefix("port:")
                    part.contains(".") && !part.contains(" ") ->
                        domains.put("domain:$part")
                }
            }
        if (domains.length() == 0 && ips.length() == 0 && port.isBlank())
            return null
        val o = field(r.action)
        if (domains.length() > 0) o.put("domain", domains)
        if (ips.length() > 0) o.put("ip", ips)
        if (port.isNotBlank()) o.put("port", port)
        return o
    }

    /**
     * sing-box route rules. sing-box cannot read Xray .dat geo files,
     * so geo rules become honest equivalents: private CIDRs, .ir and
     * LAN suffixes, a built-in ads domain list. Iran-IP has no exact
     * equivalent without a rule-set file; it maps to the .ir domain
     * rule and the UI says so.
     */
    fun singRules(): JSONArray {
        val rules = JSONArray()
        val scope = activeScope
        if (scope.isBlank()) return rules
        fun rule(action: String): JSONObject = JSONObject().put(
            "outbound", if (action == "block") "block" else "direct")
        for (r in rules(scope)) {
            if (!r.enabled) continue
            when (r.id) {
                "bittorrent" -> rules.put(rule(r.action)
                    .put("protocol", "bittorrent"))
                "udp443" -> rules.put(rule(r.action)
                    .put("network", "udp").put("port", 443))
                "ads" -> rules.put(rule(r.action).put("domain_suffix",
                    JSONArray(listOf("doubleclick.net",
                        "googlesyndication.com", "googleadservices.com",
                        "adservice.google.com", "ads.yahoo.com",
                        "amazon-adsystem.com", "scorecardresearch.com"))))
                "lan_ip" -> rules.put(rule(r.action).put("ip_cidr",
                    JSONArray(privateCidrs)))
                "lan_domains" -> rules.put(rule(r.action)
                    .put("domain_suffix", JSONArray(listOf(
                        ".local", ".lan", ".home", ".internal",
                        ".intranet"))))
                "iran_domains", "iran_ip" -> rules.put(rule(r.action)
                    .put("domain_suffix", JSONArray().put(".ir")))
                else -> {
                    val domains = JSONArray(); val ips = JSONArray()
                    r.detail.split(",").map { it.trim() }
                        .filter { it.isNotEmpty() }.forEach { part ->
                            when {
                                part.startsWith("domain:") ->
                                    domains.put("." + part.removePrefix("domain:"))
                                part.startsWith("ip:") ->
                                    ips.put(part.removePrefix("ip:"))
                                part.contains(".") && !part.contains(" ") ->
                                    domains.put(".$part")
                            }
                        }
                    if (domains.length() > 0 || ips.length() > 0) {
                        val o = rule(r.action)
                        if (domains.length() > 0) o.put("domain_suffix", domains)
                        if (ips.length() > 0) o.put("ip_cidr", ips)
                        rules.put(o)
                    }
                }
            }
        }
        return rules
    }

    // ---------------- subscriptions ----------------
    data class Sub(
        val id: String, var name: String, var url: String,
        var enabled: Boolean = true, var updatedAt: Long = 0L,
        var usage: String = "",
    )

    fun subs(scope: String): MutableList<Sub> {
        val raw = Prefs.str(key(scope, "subs"), "")
        val out = mutableListOf<Sub>()
        if (raw.isNotBlank()) try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out += Sub(o.optString("id", UUID.randomUUID().toString()),
                    o.optString("name"), o.optString("url"),
                    o.optBoolean("enabled", true), o.optLong("updatedAt"),
                    o.optString("usage"))
            }
            // v6.13.55: names sub1/sub2/... in order; fix old
            // "self"/duplicate/blank names once.
            var renamed = false
            val used = mutableSetOf<String>()
            for (sub in out) {
                if (sub.name.isBlank() || sub.name == "self" ||
                    sub.name in used) {
                    var n = 1
                    while ("sub$n" in used ||
                        out.any { it !== sub && it.name == "sub$n" }) n++
                    sub.name = "sub$n"; renamed = true
                }
                used += sub.name
            }
            if (renamed) saveSubs(scope, out)
            return out
        } catch (_: Throwable) { }
        // Migration: v2kurd kept plain newline URLs in v2kurd_subs;
        // free kept pool_subs. Preserve them as named subscriptions.
        val legacy = when (scope) {
            "v2kurd" -> Prefs.str("v2kurd_subs", "")
            "free" -> Prefs.str("pool_subs", "")
            else -> ""
        }
        legacy.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .distinct().forEachIndexed { i, url ->
                out += Sub(UUID.randomUUID().toString(),
                    "sub${i + 1}", url)
            }
        if (out.isNotEmpty()) saveSubs(scope, out)
        return out
    }

    /** Next free subN name (max existing + 1, never duplicates). */
    fun nextSubName(scope: String): String {
        val names = subs(scope).map { it.name }.toSet()
        var n = 1
        while ("sub$n" in names) n++
        return "sub$n"
    }

    fun saveSubs(scope: String, subs: List<Sub>) {
        val arr = JSONArray()
        subs.forEach { s ->
            arr.put(JSONObject().put("id", s.id).put("name", s.name)
                .put("url", s.url).put("enabled", s.enabled)
                .put("updatedAt", s.updatedAt).put("usage", s.usage))
        }
        Prefs.setStr(key(scope, "subs"), arr.toString())
        // Keep legacy newline prefs in sync for older code paths.
        val urls = subs.filter { it.enabled }.joinToString("\n") { it.url }
        when (scope) {
            "v2kurd" -> Prefs.setStr("v2kurd_subs", urls)
            "free" -> Prefs.setStr("pool_subs", urls)
        }
    }
}

