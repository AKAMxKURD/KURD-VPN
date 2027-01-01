package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket

/**
 * v6.13.44 (akma chose MLM-inspired items 1,2,3,4,5,11; method
 * learned, own code, no MLM code/names/lists):
 *  - free Outline keys: public tested-key API fetch + real test
 *  - free AmneziaWG: there is NO public free AWG server list
 *    (self-hosted protocol; Amnezia's free key is official-app
 *    only). The real free route is a fresh WARP device as AWG
 *    .conf variants (WarpAwg), saved inside AmneziaWG and
 *    traffic-tested one by one at connect. Hysteria2 is a
 *    different protocol and is never stuffed into
 *    config_amneziawg again (akma 2026-12-31).
 *  - WARP chosen country: free proxy chained AFTER WARP, country
 *    proven by a real trace request through the whole chain
 *  - Psiphon throughput measure for slow-server switching
 *  - Tor bridge fetch/test helpers
 * Volunteer/unknown-owner servers everywhere: warned in UI, never
 * for sensitive use. Keys/configs are never logged.
 */
object FreeExtras {

    data class FreeKey(
        val link: String, val country: String, val label: String,
        val lastChecked: String, var delayMs: Long = -1,
    )

    private fun httpGet(url: String, timeoutMs: Int = 20_000): String? =
        try {
            val conn = URL(url).openConnection() as HttpsURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "KURD-VPN")
            if (conn.responseCode != 200) {
                conn.disconnect(); null
            } else {
                val cap = 3_000_000
                val out = StringBuilder()
                conn.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(8192)
                    while (out.length < cap) {
                        val n = r.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, minOf(n, cap - out.length))
                    }
                }
                conn.disconnect()
                out.toString()
            }
        } catch (_: Throwable) { null }

    // ---------------- 4) free Outline keys ----------------

    /** Tested free ss:// keys from the public Shadowmere API
     *  (is_active + country + last_checked come from the source;
     *  our own real-delay test decides what is offered).
     *  Pages fetched in parallel with a short timeout so the
     *  Outline panel does not serialise 4 x 20s on a bad line. */
    suspend fun fetchOutlineKeys(limit: Int = 100): List<FreeKey> =
        withContext(Dispatchers.IO) {
            val bodies = withTimeoutOrNull(12_000L) {
                coroutineScope {
                    (1..4).map { page ->
                        async(Dispatchers.IO) {
                            httpGet(
                                "https://shadowmere.xyz/api/proxies/" +
                                    "?format=json&page_size=25" +
                                    "&page=$page", 8_000)
                        }
                    }.awaitAll()
                }
            } ?: emptyList()
            val out = mutableListOf<FreeKey>()
            val seen = mutableSetOf<String>()
            for (body in bodies) {
                if (body == null) continue
                val results = try {
                    JSONObject(body).optJSONArray("results")
                } catch (_: Throwable) { null } ?: continue
                for (i in 0 until results.length()) {
                    val o = results.optJSONObject(i) ?: continue
                    if (!o.optBoolean("is_active", false)) continue
                    val link = o.optString("url", "").trim()
                    if (!link.startsWith("ss://") ||
                        !seen.add(link)) continue
                    val cc = o.optString("location_country_code", "")
                        .trim().uppercase()
                    val loc = o.optString("location", "").trim()
                    out += FreeKey(
                        link = link, country = cc,
                        label = loc.ifBlank { cc },
                        lastChecked = o.optString("last_checked", "")
                            .take(16).replace("T", " "),
                    )
                    if (out.size >= limit) break
                }
                if (out.size >= limit) break
            }
            LogStore.net("Outline اوتلاین رایگان: 1) ${out.size} " +
                "کلید تست‌شده از منبع عمومی گرفته شد. " +
                "2) حالا با ترافیک واقعی تست می‌شوند…")
            out
        }

    suspend fun fetchWireGuardFree(limit: Int = 60): List<FreeKey> =
        withContext(Dispatchers.IO) {
            val body = httpGet("https://raw.githubusercontent.com/wiki/gfpcom/free-proxy-list/lists/wireguard.txt", 15_000) ?: return@withContext emptyList()
            body.lines().map { it.trim() }.filter { it.startsWith("wireguard://") }
                .distinct().take(limit).map { FreeKey(it, "", "WireGuard رایگان", "") }
        }
    suspend fun fetchOpenVpnFree(ctx: Context, limit: Int = 30): List<FreeKey> =
        withContext(Dispatchers.IO) {
            VpnGateEngine.freeConfigs(ctx, limit).map {
                FreeKey(it.first, it.second, it.third, "") }
        }
    // ---- Outline persisted proven keys (v6.13.61) ----
    // saved_configs_outline: [{name,text,delay,country,
    // lastChecked,source,fetchedAt}]. Free fetch replaces
    // free-source entries only; the user's own (manual)
    // keys survive every fetch. ss links are never logged
    // or shown in list rows (name/country/delay only).
    data class OutlineKey(
        val name: String, val text: String, val delayMs: Long,
        val country: String, val lastChecked: String,
        val source: String, val fetchedAt: Long,
    )

    private fun readOutlineStore(): MutableList<OutlineKey> {
        val out = mutableListOf<OutlineKey>()
        try {
            val arr = org.json.JSONArray(
                Prefs.str("saved_configs_outline", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("text").trim()
                if (!text.startsWith("ss://")) continue
                if (out.any { it.text == text }) continue
                out += OutlineKey(
                    name = o.optString("name")
                        .ifBlank { "Outline" },
                    text = text,
                    delayMs = o.optLong("delay", -1L),
                    country = o.optString("country")
                        .trim().uppercase(),
                    lastChecked = o.optString("lastChecked"),
                    source = o.optString("source")
                        .ifBlank { "free" },
                    fetchedAt = o.optLong("fetchedAt", 0L))
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun writeOutlineStore(keys: List<OutlineKey>) {
        val arr = org.json.JSONArray()
        keys.forEach { k ->
            arr.put(org.json.JSONObject()
                .put("name", k.name).put("text", k.text)
                .put("delay", k.delayMs)
                .put("country", k.country)
                .put("lastChecked", k.lastChecked)
                .put("source", k.source)
                .put("fetchedAt", k.fetchedAt))
        }
        Prefs.setStr("saved_configs_outline", arr.toString())
    }

    /** Saved Outline keys, selected first, then proven
     *  fastest. A legacy/manual config_outline that is not
     *  in the store joins as a manual key (and persists). */
    fun outlineSavedKeys(): List<OutlineKey> {
        val store = readOutlineStore()
        val selected = Prefs.str("config_outline", "").trim()
        if (selected.startsWith("ss://") &&
            store.none { it.text == selected }) {
            store.add(0, OutlineKey(
                name = Prefs.str(
                    "config_outline_selected_name", "")
                    .ifBlank { "کلید من" },
                text = selected, delayMs = -1L, country = "",
                lastChecked = "", source = "manual",
                fetchedAt = System.currentTimeMillis()))
            writeOutlineStore(store)
        }
        return store.sortedWith(
            compareByDescending<OutlineKey> { it.text == selected }
                .thenBy { if (it.delayMs > 0) 0 else 1 }
                .thenBy { if (it.delayMs > 0) it.delayMs
                    else Long.MAX_VALUE })
    }

    /** Persist proven free keys; manual keys survive. */
    fun saveOutlineKeys(proven: List<FreeKey>) {
        val selected = Prefs.str("config_outline", "").trim()
        val manual = readOutlineStore().filter {
            it.source == "manual" || it.text == selected }
        val now = System.currentTimeMillis()
        val free = proven.filter {
            it.link.startsWith("ss://") &&
                manual.none { m -> m.text == it.link }
        }.map {
            OutlineKey(
                name = "Outline " + it.label
                    .ifBlank { it.country }.ifBlank { "رایگان" },
                text = it.link, delayMs = it.delayMs,
                country = it.country,
                lastChecked = it.lastChecked,
                source = "free", fetchedAt = now)
        }
        writeOutlineStore((manual + free).take(32))
        LogStore.net("Outline: ${free.size} کلید سالم ذخیره شد" +
            if (manual.isNotEmpty())
                " (کلید خودت هم ماند)" else "")
    }

    /** The user's own ss key joins the saved list. */
    fun addManualOutlineKey(text: String, name: String = "") {
        val key = text.trim()
        if (!key.startsWith("ss://")) return
        val store = readOutlineStore()
        val nm = name.trim().ifBlank { "کلید من" }
        val idx = store.indexOfFirst { it.text == key }
        val entry = OutlineKey(nm, key,
            if (idx >= 0) store[idx].delayMs else -1L,
            if (idx >= 0) store[idx].country else "",
            if (idx >= 0) store[idx].lastChecked else "",
            "manual", System.currentTimeMillis())
        if (idx >= 0) store[idx] = entry else store.add(0, entry)
        writeOutlineStore(store.take(32))
        Prefs.setStr("config_outline", key)
        Prefs.setStr("config_outline_selected_name", nm)
    }

    fun selectOutlineKey(key: OutlineKey) {
        Prefs.setStr("config_outline", key.text)
        Prefs.setStr("config_outline_selected_name", key.name)
        Prefs.setSelectedMethod("outline")
    }

    /** Winner of a connect rotation: persist selection +
     *  real delay/country measured on this line. */
    fun updateOutlineWinner(
        text: String, name: String, delayMs: Long,
        country: String,
    ) {
        val store = readOutlineStore()
        val idx = store.indexOfFirst { it.text == text }
        val now = System.currentTimeMillis()
        val stamp = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date(now))
        if (idx >= 0) {
            val old = store[idx]
            store[idx] = old.copy(
                delayMs = if (delayMs > 0) delayMs
                    else old.delayMs,
                country = country.trim().uppercase()
                    .ifBlank { old.country },
                lastChecked = stamp)
            writeOutlineStore(store)
        }
        Prefs.setStr("config_outline", text)
        Prefs.setStr("config_outline_selected_name", name)
    }

    // ---------------- 5) free Amnezia-family servers ----------------

    /**
     * Free AmneziaWG, honestly: no public free AWG server list
     * exists (checked again 2026-12-31 — AWG is self-hosted;
     * Amnezia's free key works only in its official app, not
     * as a .conf; the old Hysteria2 fetch was a different
     * protocol in the AWG slot and stays deleted). The real
     * free route is [WarpAwg.createConfigs]: a fresh free
     * Cloudflare WARP device as AWG .conf variants (junk
     * packets only), saved inside AmneziaWG and tried one by
     * one at connect with a real traffic probe (AwgEngine).
     * The user's own configs are kept; only previous
     * auto-free entries are replaced. Country is measured
     * after connect, never promised.
     */
    suspend fun fetchAmneziaFree(limit: Int = 80): List<FreeKey> {
        LogStore.net("AmneziaWG رایگان: 1) سرور رایگان عمومی " +
            "AmneziaWG در دنیا نیست (خودمیزبان است). " +
            "2) راه رایگان واقعی: کانفیگ خودکار WARP با " +
            "مبهم‌سازی AmneziaWG ساخته می‌شود…")
        val configs = WarpAwg.createConfigs()
        // Persist inside AmneziaWG: keep own configs, replace
        // only old auto-free ones.
        try {
            val kept = mutableListOf<Pair<String, String>>()
            val arr = org.json.JSONArray(
                Prefs.str("saved_configs_amneziawg", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val n = o.optString("name")
                val c = o.optString("text")
                if (n.isNotBlank() && isAwgConf(c) &&
                    !n.startsWith("رایگان WARP-AWG"))
                    kept += n to c
            }
            val merged = kept + configs
            val outArr = org.json.JSONArray()
            merged.forEach { (n, c) ->
                outArr.put(org.json.JSONObject()
                    .put("name", n).put("text", c))
            }
            Prefs.setStr("saved_configs_amneziawg",
                outArr.toString())
            // Select the first free one only when nothing real
            // is selected; never override the user's own pick.
            if (!isAwgConf(Prefs.str("config_amneziawg", "")) &&
                configs.isNotEmpty()) {
                Prefs.setStr("config_amneziawg", configs[0].second)
                Prefs.setStr("config_amneziawg_selected_name",
                    configs[0].first)
            }
        } catch (t: Throwable) {
            LogStore.error("NET", "AmneziaWG رایگان: ذخیرهٔ " +
                "کانفیگ‌ها نشد (${t.message})")
        }
        return configs.map { (name, conf) ->
            FreeKey(link = conf, country = "", label = name,
                lastChecked = "")
        }
    }

    /** True only for a real AWG/WireGuard .conf: [Interface] with
     *  a private key and [Peer] with a public key + endpoint.
     *  A hysteria2:// (or any link) is false. Keys are only
     *  checked for presence, never logged or returned. */
    fun isAwgConf(text: String): Boolean {
        val t = text.trim()
        if (!t.contains("[Interface]", true) ||
            !t.contains("[Peer]", true)) return false
        fun has(key: String) =
            Regex("(?im)^\\s*$key\\s*=\\s*\\S+").containsMatchIn(t)
        return has("PrivateKey") && has("PublicKey") &&
            has("Endpoint") && has("Address")
    }

    /** Endpoint host:port of an AWG .conf ("" when absent or
     *  malformed). Host/port only — never any key material. */
    fun awgEndpointOf(text: String): String {
        val raw = Regex("(?im)^\\s*Endpoint\\s*=\\s*(\\S+)")
            .find(text)?.groupValues?.get(1).orEmpty()
        val host = raw.substringBeforeLast(":", "")
            .trim('[', ']')
        val port = raw.substringAfterLast(":", "")
            .toIntOrNull() ?: return ""
        return if (host.isNotBlank() && port in 1..65535)
            "$host:$port" else ""
    }

    /**
     * The user's own saved AWG configs (selected first), for a
     * connect loop that tries each with a handshake timeout and
     * moves to the next instead of repeating one dead endpoint
     * forever. Coordinator: AwgEngine.start (Engine.kt) /
     * KurdVpnService "amneziawg" branch must iterate this list
     * with configOverride, ~25s each, numbered log per server,
     * and persist the winner as config_amneziawg. Only real
     * .conf entries are returned (a stray hysteria2:// saved by
     * the old free panel is dropped here, never dialled as AWG).
     */
    fun awgSavedConfigs(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val selected = Prefs.str("config_amneziawg", "")
        val selectedName =
            Prefs.str("config_amneziawg_selected_name", "")
        if (isAwgConf(selected))
            out += selectedName.ifBlank { "انتخاب‌شده" } to selected
        try {
            val arr = org.json.JSONArray(
                Prefs.str("saved_configs_amneziawg", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name")
                val conf = o.optString("text")
                if (name.isNotBlank() && isAwgConf(conf) &&
                    out.none { it.second == conf })
                    out += name to conf
            }
        } catch (_: Throwable) {}
        return out
    }

    /** Real-delay test a batch of config links through the real
     *  cores (RealDelay); returns only keys that carried traffic,
     *  fastest first. */
    suspend fun testKeys(
        ctx: Context, keys: List<FreeKey>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<FreeKey> {
        if (keys.isEmpty()) return emptyList()
        val fast = keys.all { it.link.startsWith("ss://") }
        val delays = RealDelay.testAll(
            ctx, keys.map { it.link }, onProgress,
            scope = "v2kurd", fast = fast)
        keys.forEach { it.delayMs = delays[it.link] ?: 0L }
        return keys.filter { it.delayMs > 0 }
            .sortedBy { it.delayMs }
    }

    /** Real upload through SOCKS (Outline pre-connect test). */
    suspend fun measureUpBps(socksPort: Int): Long =
        withContext(Dispatchers.IO) {
            try {
                val payload = ByteArray(32_000) { 65 }
                val moved = java.util.concurrent.atomic.AtomicLong(0)
                val t0 = System.currentTimeMillis()
                val threads = (1..2).map {
                    Thread {
                        try {
                            val proxy = Proxy(Proxy.Type.SOCKS,
                                InetSocketAddress("127.0.0.1", socksPort))
                            val conn = URL(
                                "https://speed.cloudflare.com/__up")
                                .openConnection(proxy)
                                as HttpsURLConnection
                            conn.requestMethod = "POST"
                            conn.doOutput = true
                            conn.connectTimeout = 6_000
                            conn.readTimeout = 9_000
                            conn.setRequestProperty(
                                "User-Agent", "KURD-VPN")
                            conn.outputStream.use { out ->
                                repeat(2) {
                                    if (System.currentTimeMillis() - t0
                                        >= 8_000) return@repeat
                                    out.write(payload)
                                    moved.addAndGet(
                                        payload.size.toLong())
                                }
                            }
                            conn.inputStream.use { it.readBytes() }
                            conn.disconnect()
                        } catch (_: Throwable) {}
                    }.apply { isDaemon = true; start() }
                }
                threads.forEach { it.join(10_000) }
                val ms = (System.currentTimeMillis() - t0)
                    .coerceAtLeast(1)
                if (moved.get() < 32_000) -1L
                else moved.get() * 8 * 1000 / ms
            } catch (_: Throwable) { -1L }
        }

    // ---------------- 3) Psiphon throughput ----------------

    /** Small real download through a local SOCKS; bits/sec, -1 on
     *  failure. Capped bytes + time so connect is not delayed. */
    suspend fun measureBps(socksPort: Int): Long =
        withContext(Dispatchers.IO) {
            // Multi-stream (single stream lies on Psiphon):
            // 4 parallel downloads, ~1MB total cap, 10s ceiling.
            try {
                val moved = java.util.concurrent.atomic.AtomicLong(0)
                val t0 = System.currentTimeMillis()
                val threads = (1..4).map {
                    Thread {
                        try {
                            val proxy = Proxy(Proxy.Type.SOCKS,
                                InetSocketAddress("127.0.0.1", socksPort))
                            val conn = URL(
                                "https://speed.cloudflare.com/" +
                                    "__down?bytes=400000")
                                .openConnection(proxy)
                                as HttpsURLConnection
                            conn.connectTimeout = 6_000
                            conn.readTimeout = 9_000
                            conn.setRequestProperty(
                                "User-Agent", "KURD-VPN")
                            conn.inputStream.use { input ->
                                val buf = ByteArray(32768)
                                while (System.currentTimeMillis() - t0
                                    < 10_000) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    moved.addAndGet(n.toLong())
                                }
                            }
                            conn.disconnect()
                        } catch (_: Throwable) {}
                    }.apply { isDaemon = true; start() }
                }
                threads.forEach { it.join(11_000) }
                val ms = (System.currentTimeMillis() - t0)
                    .coerceAtLeast(1)
                if (moved.get() < 50_000) -1L
                else moved.get() * 8 * 1000 / ms
            } catch (_: Throwable) { -1L }
        }

    // ---------------- 2) Tor bridges ----------------

    /** Try the official bridges site; it normally answers with a
     *  captcha page and no lines — then we honestly return empty
     *  and the UI tells the user the Telegram bot route. Any real
     *  bridge lines in the answer are parsed. */
    suspend fun fetchTorBridges(): List<String> =
        withContext(Dispatchers.IO) {
            val body = httpGet(
                "https://bridges.torproject.org/bridges" +
                    "?transport=obfs4", 15_000) ?: return@withContext emptyList<String>()
            val found = Regex(
                """(obfs4|webtunnel|snowflake)\s+\S+:\d+\s+[0-9A-Fa-f]{40}[^<\n]*""")
                .findAll(body).map { it.value.trim() }
                .distinct().take(8).toList()
            LogStore.net("پل تور: از سایت رسمی ${found.size} خط " +
                "پل گرفته شد" +
                if (found.isEmpty()) " (سایت بررسی انسانی می‌خواهد)"
                else "")
            found
        }

    // ---------------- 11) WARP chosen country proxy chain ----------------

    data class ChainProxy(
        val scheme: String, val host: String, val port: Int,
        var exitIp: String = "", var exitCountry: String = "",
        var ms: Long = -1,
    )

    /**
     * Free proxies for one country (akma 2026-12-31: DE, 220
     * proxies, 192 tested in ~62s, none proved DE). Root causes
     * fixed here: sources were fetched SEQUENTIALLY (12 URLs x
     * up to 15s) and the worldwide lists filled the 220 cap with
     * mostly non-DE proxies that then burned the test budget.
     * Now: all sources fetched in PARALLEL with short timeouts,
     * assembly is country-first by source priority (cached
     * proven, then country-filtered, then a capped worldwide
     * tail), and the real loc is still proven through WARP for
     * every candidate — country is never taken from a list.
     */
    suspend fun fetchCountryProxies(
        country: String, limit: Int = 220,
    ): List<ChainProxy> = withContext(Dispatchers.IO) {
        val cc = country.trim().uppercase()
        val t0 = System.currentTimeMillis()
        // priority 0 = cached proven, 1 = country-filtered
        // source, 2 = worldwide list (capped tail).
        data class Src(val url: String, val priority: Int)
        val sources = listOf(
            Src("https://api.proxyscrape.com/v4/free-proxy-list/get" +
                "?request=display_proxies&proxy_format=protocolipport" +
                "&format=text&country=$cc&protocol=socks5" +
                "&timeout=5000", 1),
            Src("https://api.proxyscrape.com/v4/free-proxy-list/get" +
                "?request=display_proxies&proxy_format=protocolipport" +
                "&format=text&country=$cc&protocol=http" +
                "&timeout=5000", 1),
            Src("https://api.proxyscrape.com/v2/?request=" +
                "displayproxies&protocol=socks5&timeout=5000" +
                "&country=$cc&ssl=all&anonymity=all", 1),
            Src("https://api.proxyscrape.com/v2/?request=" +
                "displayproxies&protocol=http&timeout=5000" +
                "&country=$cc&ssl=all&anonymity=all", 1),
            Src("https://www.proxy-list.download/api/v1/get" +
                "?type=socks5&country=$cc", 1),
            Src("https://www.proxy-list.download/api/v1/get" +
                "?type=http&country=$cc", 1),
            Src("https://cdn.jsdelivr.net/gh/proxifly/" +
                "free-proxy-list@main/proxies/countries/$cc/data.txt", 1),
            Src("https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/socks5/data.txt", 2),
            Src("https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/http/data.txt", 2),
            Src("https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/socks5.txt", 2),
            Src("https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt", 2),
            Src("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/socks5.txt", 2),
            Src("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt", 2),
            Src("https://raw.githubusercontent.com/hookzof/socks5_list/master/proxy.txt", 2),
        )
        // Parallel fetch, 6s per source, ~10s total budget: one
        // dead source no longer serialises the whole connect.
        val bodies = withTimeoutOrNull(10_000L) {
            coroutineScope {
                sources.map { src ->
                    async(Dispatchers.IO) {
                        src to httpGet(src.url, 6_000)
                    }
                }.awaitAll()
            }
        } ?: emptyList()
        val tagged = mutableListOf<Triple<Int, Int, ChainProxy>>()
        val seen = mutableSetOf<String>()
        fun add(priority: Int, order: Int, scheme: String,
                host: String, port: Int) {
            val k = "$scheme://$host:$port"
            if (host.isNotBlank() && port in 1..65535 &&
                host.all { it.isLetterOrDigit() || it in ".-" } &&
                seen.add(k))
                tagged += Triple(priority, order,
                    ChainProxy(scheme, host, port))
        }
        Prefs.str("warp_country_cache_$cc", "")
            .split(",").forEachIndexed { i, item ->
                val m = Regex("""(socks5|http)://([^:/]+):(\d+)""")
                    .matchEntire(item.trim()) ?: return@forEachIndexed
                add(0, i, m.groupValues[1], m.groupValues[2],
                    m.groupValues[3].toIntOrNull()
                        ?: return@forEachIndexed)
            }
        for ((src, body) in bodies) {
            if (body == null) continue
            val order = sources.indexOf(src)
            for (line in body.lineSequence()) {
                val t = line.trim()
                val m1 = Regex("""(socks5|http)://([^:/\s]+):(\d+)""")
                    .find(t)
                if (m1 != null) {
                    add(src.priority, order, m1.groupValues[1],
                        m1.groupValues[2],
                        m1.groupValues[3].toIntOrNull() ?: continue)
                } else {
                    val m2 = Regex("""^([0-9.]+):(\d+)$""")
                        .matchEntire(t) ?: continue
                    val scheme =
                        if ("http" in src.url) "http" else "socks5"
                    add(src.priority, order, scheme,
                        m2.groupValues[1],
                        m2.groupValues[2].toIntOrNull() ?: continue)
                }
            }
        }
        val sorted = tagged.sortedWith(
            compareBy<Triple<Int, Int, ChainProxy>> { it.first }
                .thenBy { it.second })
        // Country-filtered first; worldwide tail capped at 60 so
        // it cannot crowd out real $cc candidates again.
        val countryFirst = sorted.filter { it.first < 2 }
            .map { it.third }
        val worldwide = sorted.filter { it.first == 2 }
            .map { it.third }.take(60)
        val out = (countryFirst + worldwide).take(limit)
        LogStore.net("کشور دلخواه وارپ: 1) ${out.size} پروکسی " +
            "برای $cc در ${fmtMinSec((System.currentTimeMillis() - t0) / 1000)} " +
            "گرفته شد (${countryFirst.size} از منبع " +
            "کشوری، ${worldwide.size} از فهرست جهانی). " +
            "2) حالا از داخل وارپ تست و کشورشان اثبات می‌شود…")
        out
    }

    /** Drop cached proxies that just failed proof, so a dead
     *  cache entry is not tried first on every connect. */
    fun pruneProvenCache(country: String, dead: List<ChainProxy>) {
        if (dead.isEmpty()) return
        val cc = country.trim().uppercase()
        val key = "warp_country_cache_$cc"
        val deadKeys = dead.map {
            "${it.scheme}://${it.host}:${it.port}" }.toSet()
        val kept = Prefs.str(key, "").split(",")
            .filter { it.isNotBlank() && it.trim() !in deadKeys }
        Prefs.setStr(key, kept.joinToString(","))
    }

    fun cacheProvenProxy(country: String, p: ChainProxy) {
        val cc = country.trim().uppercase()
        val key = "warp_country_cache_$cc"
        val old = Prefs.str(key, "").split(",")
            .filter { it.isNotBlank() }
        val item = "${p.scheme}://${p.host}:${p.port}"
        Prefs.setStr(key,
            (listOf(item) + old.filter { it != item })
                .take(12).joinToString(","))
    }

    private fun socks5Connect(
        sock: Socket, host: String, port: Int,
    ): Boolean {
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val greet = ByteArray(2)
        // Exact reads: a 1-byte TCP segment must not fail a
        // healthy proxy (partial-read false negatives).
        if (!readExact(inp, greet) || greet[0].toInt() != 5 ||
            greet[1].toInt() != 0) return false
        val hostBytes = host.toByteArray(Charsets.US_ASCII)
        val req = mutableListOf<Byte>(5, 1, 0, 3,
            hostBytes.size.toByte())
        hostBytes.forEach { req += it }
        req += (port shr 8).toByte(); req += port.toByte()
        out.write(req.toByteArray()); out.flush()
        val head = ByteArray(4)
        if (!readExact(inp, head) || head[1].toInt() != 0)
            return false
        val skip = when (head[3].toInt()) {
            1 -> 4 + 2
            3 -> (inp.read() and 0xFF) + 2
            4 -> 16 + 2
            else -> return false
        }
        return readExact(inp, ByteArray(skip))
    }

    private fun readExact(
        inp: java.io.InputStream, buf: ByteArray,
    ): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    /** Prove one proxy through the WARP entry: entry SOCKS ->
     *  free proxy -> TLS trace request; loc must equal [country]. */
    fun proveProxyThroughWarp(
        entryPort: Int, proxy: ChainProxy, country: String,
        timeoutMs: Int = 4_000,
    ): Boolean {
        val t0 = System.currentTimeMillis()
        return try {
            Socket().use { sock ->
                sock.connect(
                    InetSocketAddress("127.0.0.1", entryPort), 2_000)
                sock.soTimeout = timeoutMs
                if (!socks5Connect(sock, proxy.host, proxy.port))
                    return false
                if (proxy.scheme == "socks5") {
                    if (!socks5Connect(sock, "cloudflare.com", 443))
                        return false
                } else {
                    val out = sock.getOutputStream()
                    out.write(("CONNECT cloudflare.com:443 " +
                        "HTTP/1.1\r\nHost: cloudflare.com:443\r\n" +
                        "Proxy-Connection: close\r\n\r\n")
                        .toByteArray(Charsets.US_ASCII))
                    out.flush()
                    val reader = BufferedInputStream(
                        sock.getInputStream())
                    val status = reader.readLineAscii()
                    if (!status.contains(" 200")) return false
                    var line = reader.readLineAscii()
                    while (line.isNotEmpty())
                        line = reader.readLineAscii()
                }
                val factory = javax.net.ssl.SSLSocketFactory
                    .getDefault() as javax.net.ssl.SSLSocketFactory
                val tls = factory.createSocket(
                    sock, "cloudflare.com", 443, true) as SSLSocket
                tls.soTimeout = timeoutMs
                val params = tls.sslParameters
                params.serverNames =
                    listOf(SNIHostName("cloudflare.com"))
                tls.sslParameters = params
                tls.startHandshake()
                val out = tls.outputStream
                out.write(("GET /cdn-cgi/trace HTTP/1.1\r\n" +
                    "Host: cloudflare.com\r\n" +
                    "Connection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII))
                out.flush()
                // Bounded read: stop as soon as loc+ip arrived;
                // a proxy that holds the socket open after the
                // trace body must not burn the whole timeout or
                // turn a proven exit into a false negative.
                val body = readTraceBody(tls)
                val loc = Regex("""(?m)^loc=([A-Z]{2})""")
                    .find(body)?.groupValues?.get(1).orEmpty()
                val ip = Regex("""(?m)^ip=(\S+)""")
                    .find(body)?.groupValues?.get(1).orEmpty()
                proxy.exitCountry = loc
                proxy.exitIp = ip
                proxy.ms = System.currentTimeMillis() - t0
                loc == country.trim().uppercase() && ip.isNotBlank()
            }
        } catch (_: Throwable) { false }
    }

    private fun readTraceBody(tls: SSLSocket): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            while (out.size() < 16_384) {
                val n = tls.inputStream.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                val text = out.toString(Charsets.UTF_8.name())
                if (text.contains("\nloc=") &&
                    text.contains("\nip=")) break
            }
        } catch (_: Throwable) {
            // Timeout/reset after partial body: parse what came.
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun BufferedInputStream.readLineAscii(): String {
        val sb = StringBuilder()
        while (true) {
            val b = read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 512) break
        }
        return sb.toString()
    }

    /**
     * Test proxies through WARP: bounded parallelism (48
     * sockets), STREAMING completion — the first proxy whose
     * real exit loc equals [country] wins immediately, instead
     * of awaiting a whole batch of dead proxies (akma
     * 2026-12-31: 192 tested, ~62s, none proved DE). Per-proxy
     * timeout 3.5s, total budget 45s. Order is the caller's
     * country-first order, so the likeliest candidates start
     * first. Wrong-country exits are counted and rejected,
     * never relabelled. Dead cached proxies are pruned.
     */
    suspend fun pickProvenProxy(
        entryPort: Int, proxies: List<ChainProxy>, country: String,
        cancelled: () -> Boolean,
    ): ChainProxy? {
        val cc = country.trim().uppercase()
        val budgetMs = 45_000L
        val t0 = System.currentTimeMillis()
        val tested = java.util.concurrent.atomic.AtomicInteger(0)
        val wrongCountry =
            java.util.concurrent.atomic.AtomicInteger(0)
        val deadCached = java.util.Collections
            .synchronizedList(mutableListOf<ChainProxy>())
        val cachedKeys = Prefs.str("warp_country_cache_$cc", "")
            .split(",").map { it.trim() }.toSet()
        val winner = CompletableDeferred<ChainProxy?>()
        val semaphore = Semaphore(48)
        // Detached scope: a blocking socket probe cannot be
        // coroutine-cancelled, so returning the winner must not
        // wait for in-flight dead probes (they die on their own
        // 3.5s socket timeout and check the winner flag first).
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val jobs = proxies.map { proxy ->
            scope.async {
                semaphore.withPermit {
                    if (winner.isCompleted || cancelled() ||
                        System.currentTimeMillis() - t0 > budgetMs)
                        return@withPermit
                    val ok = proveProxyThroughWarp(
                        entryPort, proxy, cc, timeoutMs = 3_500)
                    val n = tested.incrementAndGet()
                    if (ok) {
                        winner.complete(proxy)
                    } else {
                        if (proxy.exitCountry.isNotBlank() &&
                            proxy.exitCountry != cc)
                            wrongCountry.incrementAndGet()
                        if ("${proxy.scheme}://${proxy.host}:" +
                            "${proxy.port}" in cachedKeys)
                            deadCached += proxy
                        if (n % 48 == 0 && !winner.isCompleted)
                            LogStore.net("کشور دلخواه وارپ: " +
                                "2) $n پروکسی تست شد " +
                                "(${wrongCountry.get()} خروجی " +
                                "کشور دیگر بود و رد شد)، هنوز " +
                                "خروجی $cc اثبات نشده؛ ادامه…")
                    }
                }
            }
        }
        scope.async {
            jobs.awaitAll()
            winner.complete(null)
        }
        // Poll in slices so a user cancel returns at once
        // instead of waiting out the budget.
        var result: ChainProxy? = null
        var finished = false
        while (!finished &&
            System.currentTimeMillis() - t0 < budgetMs + 5_000L) {
            if (cancelled()) break
            val slice = withTimeoutOrNull(500L) { winner.await() }
            if (slice != null) { result = slice; finished = true }
            else if (winner.isCompleted) finished = true
        }
        jobs.forEach { it.cancel() }
        pruneProvenCache(cc, deadCached.toList())
        if (result != null) {
            cacheProvenProxy(cc, result)
            LogStore.net("کشور دلخواه وارپ: 3) پروکسی سالم پیدا " +
                "شد؛ خروجی واقعی ${result.exitCountry} اثبات شد " +
                "(${result.ms} ms، بعد از تست ${tested.get()} " +
                "پروکسی در ${fmtMinSec((System.currentTimeMillis() - t0) / 1000)})")
        } else if (!cancelled()) {
            LogStore.error("NET", "کشور دلخواه وارپ: 3) از " +
                "${tested.get()} پروکسی هیچ‌کدام خروجی $cc را " +
                "اثبات نکرد (${wrongCountry.get()} خروجی کشور " +
                "دیگر بود)؛ کشور جعل نمی‌شود. دوباره بزن تا " +
                "فهرست تازه بیاید یا کشور دیگری انتخاب کن.")
        }
        return result
    }
}
