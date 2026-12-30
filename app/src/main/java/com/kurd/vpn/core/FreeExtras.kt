package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
 *  - free Amnezia-family servers: public Hysteria2 lists + real test
 *    (public wireguard:// links carry no peer key/address, so they
 *    are honestly skipped, never faked)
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
     *  our own real-delay test decides what is offered). */
    suspend fun fetchOutlineKeys(limit: Int = 60): List<FreeKey> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<FreeKey>()
            var page = 1
            while (out.size < limit && page <= 4) {
                val body = httpGet(
                    "https://shadowmere.xyz/api/proxies/" +
                        "?format=json&page_size=50&page=$page")
                    ?: break
                val results = try {
                    JSONObject(body).optJSONArray("results")
                } catch (_: Throwable) { null } ?: break
                if (results.length() == 0) break
                for (i in 0 until results.length()) {
                    val o = results.optJSONObject(i) ?: continue
                    if (!o.optBoolean("is_active", false)) continue
                    val link = o.optString("url", "").trim()
                    if (!link.startsWith("ss://")) continue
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
                page++
            }
            LogStore.net("اوتلاین رایگان: ${out.size} کلید تست‌شده " +
                "از منبع عمومی گرفته شد")
            out
        }

    // ---------------- 5) free Amnezia-family servers ----------------

    /** Public Hysteria2 free servers (Amnezia family). Country is
     *  only a label hint from the link name; the real country is
     *  proven after connect from the exit, never promised here. */
    suspend fun fetchAmneziaFree(limit: Int = 80): List<FreeKey> =
        withContext(Dispatchers.IO) {
            val urls = listOf(
                "https://raw.githubusercontent.com/wiki/gfpcom/" +
                    "free-proxy-list/lists/hy2.txt",
                "https://cdn.jsdelivr.net/gh/wiki/gfpcom/" +
                    "free-proxy-list@main/lists/hy2.txt",
            )
            val links = LinkedHashSet<String>()
            for (url in urls) {
                val body = httpGet(url) ?: continue
                body.lineSequence().map { it.trim() }
                    .filter {
                        it.startsWith("hysteria2://") ||
                            it.startsWith("hy2://")
                    }
                    .take(400).forEach { links.add(it) }
                if (links.size >= 200) break
            }
            // Spread the sample so one dead source cluster does not
            // fill the whole test batch.
            val sample = links.shuffled().take(limit)
            LogStore.net("Amnezia رایگان: ${sample.size} سرور " +
                "Hysteria2 از فهرست عمومی گرفته شد")
            sample.map { link ->
                val name = try {
                    java.net.URLDecoder.decode(
                        link.substringAfter("#", ""), "UTF-8")
                } catch (_: Throwable) { "" }
                FreeKey(link, "", name.take(40), "")
            }
        }

    /** Real-delay test a batch of config links through the real
     *  cores (RealDelay); returns only keys that carried traffic,
     *  fastest first. */
    suspend fun testKeys(
        ctx: Context, keys: List<FreeKey>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<FreeKey> {
        if (keys.isEmpty()) return emptyList()
        val delays = RealDelay.testAll(
            ctx, keys.map { it.link }, onProgress, scope = "v2kurd")
        keys.forEach { it.delayMs = delays[it.link] ?: 0L }
        return keys.filter { it.delayMs > 0 }
            .sortedBy { it.delayMs }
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

    /** Free proxies for one country, many public sources.
     *  v6.13.47: one source + 36 tested found nothing for US on
     *  Akam's phone. Now: cached proven first, then ProxyScrape
     *  (country-filtered), Proxifly, monosans, TheSpeedX, hookzof
     *  (unfiltered; real loc is proven through WARP anyway). */
    suspend fun fetchCountryProxies(
        country: String, limit: Int = 220,
    ): List<ChainProxy> = withContext(Dispatchers.IO) {
        val cc = country.trim().uppercase()
        val out = mutableListOf<ChainProxy>()
        val seen = mutableSetOf<String>()
        fun add(scheme: String, host: String, port: Int) {
            val k = "$scheme://$host:$port"
            if (host.isNotBlank() && port in 1..65535 && seen.add(k))
                out += ChainProxy(scheme, host, port)
        }
        // Cached proven proxies for this country first.
        Prefs.str("warp_country_cache_$cc", "")
            .split(",").forEach { item ->
                val m = Regex("""(socks5|http)://([^:/]+):(\d+)""")
                    .matchEntire(item.trim()) ?: return@forEach
                add(m.groupValues[1], m.groupValues[2],
                    m.groupValues[3].toIntOrNull() ?: return@forEach)
            }
        val sources = listOf(
            "https://api.proxyscrape.com/v4/free-proxy-list/get" +
                "?request=display_proxies&proxy_format=protocolipport" +
                "&format=text&country=$cc&protocol=socks5" +
                "&timeout=5000",
            "https://api.proxyscrape.com/v4/free-proxy-list/get" +
                "?request=display_proxies&proxy_format=protocolipport" +
                "&format=text&country=$cc&protocol=http" +
                "&timeout=5000",
            "https://www.proxy-list.download/api/v1/get" +
                "?type=socks5&country=$cc",
            "https://www.proxy-list.download/api/v1/get" +
                "?type=http&country=$cc",
            "https://api.proxyscrape.com/v4/free-proxy-list/get" +
                "?request=display_proxies&proxy_format=protocolipport" +
                "&format=text&country=$cc&protocol=socks5,http" +
                "&timeout=8000",
            "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/socks5/data.txt",
            "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/http/data.txt",
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/socks5.txt",
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/socks5.txt",
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt",
            "https://raw.githubusercontent.com/hookzof/socks5_list/master/proxy.txt",
        )
        for (url in sources) {
            if (out.size >= limit) break
            val body = httpGet(url, 15_000) ?: continue
            for (line in body.lineSequence()) {
                val t = line.trim()
                val m1 = Regex("""(socks5|http)://([^:/\s]+):(\d+)""")
                    .find(t)
                if (m1 != null) {
                    add(m1.groupValues[1], m1.groupValues[2],
                        m1.groupValues[3].toIntOrNull() ?: continue)
                } else {
                    val m2 = Regex("""^([0-9.]+):(\d+)$""")
                        .matchEntire(t) ?: continue
                    val scheme = if ("http" in url) "http" else "socks5"
                    add(scheme, m2.groupValues[1],
                        m2.groupValues[2].toIntOrNull() ?: continue)
                }
                if (out.size >= limit) break
            }
        }
        LogStore.net("کشور دلخواه وارپ: ${out.size} پروکسی رایگان " +
            "برای $cc از چند منبع گرفته شد؛ حالا از داخل وارپ " +
            "تست و کشورشان اثبات می‌شود")
        // Country-filtered sources were fetched first; keep that
        // order (worldwide lists last), cached proven first.
        val cache = Prefs.str("warp_country_cache_$cc", "")
        out.sortedBy {
            if (cache.contains(
                    "${it.scheme}://${it.host}:${it.port}")) 0 else 1
        }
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
        if (inp.read(greet) < 2 || greet[0].toInt() != 5 ||
            greet[1].toInt() != 0) return false
        val hostBytes = host.toByteArray(Charsets.US_ASCII)
        val req = mutableListOf<Byte>(5, 1, 0, 3,
            hostBytes.size.toByte())
        hostBytes.forEach { req += it }
        req += (port shr 8).toByte(); req += port.toByte()
        out.write(req.toByteArray()); out.flush()
        val head = ByteArray(4)
        if (inp.read(head) < 4 || head[1].toInt() != 0) return false
        val skip = when (head[3].toInt()) {
            1 -> 4 + 2
            3 -> (inp.read() and 0xFF) + 2
            4 -> 16 + 2
            else -> return false
        }
        var left = skip
        val buf = ByteArray(64)
        while (left > 0) {
            val n = inp.read(buf, 0, minOf(left, buf.size))
            if (n < 0) return false
            left -= n
        }
        return true
    }

    /** Prove one proxy through the WARP entry: entry SOCKS ->
     *  free proxy -> TLS trace request; loc must equal [country]. */
    fun proveProxyThroughWarp(
        entryPort: Int, proxy: ChainProxy, country: String,
        timeoutMs: Int = 9_000,
    ): Boolean {
        val t0 = System.currentTimeMillis()
        return try {
            Socket().use { sock ->
                sock.connect(
                    InetSocketAddress("127.0.0.1", entryPort), 4_000)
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
                val body = tls.inputStream.readBytes()
                    .toString(Charsets.UTF_8)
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

    /** Test proxies through WARP in parallel (bounded); first
     *  proven-country proxy wins, dead ones are skipped. */
    suspend fun pickProvenProxy(
        entryPort: Int, proxies: List<ChainProxy>, country: String,
        cancelled: () -> Boolean,
    ): ChainProxy? {
        // v6.13.55: batches of 24 in parallel, 5s each, stop at
        // first proven batch (was: 90 max, 10 parallel, 9s, and
        // awaitAll waited for every dead proxy). Total cap 55s.
        val deadline = System.currentTimeMillis() + 55_000L
        var tested = 0
        for (batch in proxies.chunked(24)) {
            if (cancelled() ||
                System.currentTimeMillis() > deadline) break
            tested += batch.size
            val proven = coroutineScope {
                batch.map { p ->
                    async(Dispatchers.IO) {
                        if (cancelled()) null
                        else if (proveProxyThroughWarp(
                                entryPort, p, country,
                                timeoutMs = 5_000)) p else null
                    }
                }.awaitAll().filterNotNull().sortedBy { it.ms }
            }
            val winner = proven.firstOrNull()
            if (winner != null) {
                cacheProvenProxy(country, winner)
                LogStore.net("کشور دلخواه وارپ: پروکسی سالم پیدا " +
                    "شد؛ خروجی واقعی ${winner.exitCountry} اثبات " +
                    "شد (${winner.ms} ms، بعد از تست $tested پروکسی)")
                return winner
            }
            LogStore.net("کشور دلخواه وارپ: $tested پروکسی تست " +
                "شد، هنوز خروجی $country اثبات نشده؛ ادامه…")
        }
        return null
    }
}
