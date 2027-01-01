package com.kurd.vpn.core

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * VPN Gate: free volunteer OpenVPN servers, official list from
 * vpngate.net. No account, no card. Servers are run by
 * volunteers: the exit country is the real server's country,
 * proven after connect by the shared traffic/exit check; never
 * fake. Do not use for sensitive work — the volunteer operator
 * can see the traffic metadata. See [VOLUNTEER_WARNING_FA].
 *
 * List sources, in order (first valid list wins):
 *  1. jsDelivr HTTPS mirrors of the official CSV
 *     (GeorgeXie2333/vpngate-list-mirror data/vpngate.csv on the
 *     cdn/fastly/gcore endpoints, then AbolDev/vpngate-mirror);
 *  2. official HTTPS https://www.vpngate.net/api/iphone/;
 *  3. official plain HTTP (raw socket; Android cleartext policy
 *     only governs HttpURLConnection) — the list is public data
 *     and each server config still carries its own CA;
 *  4. the last good list cached on disk, with its date exposed
 *     via [cachedListDate]/[cachedListDateText] for UI/log.
 *
 * Every fetch forces IPv4 (his network's IPv6 path times out)
 * and resolves the host through DoH by IP first, so filtered
 * local DNS (fake 10.10.x.x answers) cannot poison it; system
 * DNS is only a fallback and fake/private answers are rejected.
 * The list is validated (real IPv4, 2-letter country, decodable
 * config with <ca> + remote) and de-duplicated before use.
 *
 * Country: [start] takes `country` as a 2-letter code ("JP") or
 * "" for any; when set, ONLY servers of that country are tried
 * and the caller still proves the measured exit country.
 */
object VpnGateEngine {
    data class Server(
        val host: String, val ip: String, val score: Long,
        val pingMs: Long, val countryLong: String,
        val countryShort: String, val config: String,
    )

    /** Volunteer warning for log/help text (Persian, plain). */
    const val VOLUNTEER_WARNING_FA: String =
        "هشدار: سرورهای VPN Gate را داوطلب‌ها (آدم‌های معمولی) " +
            "می‌چرخانند؛ صاحب سرور می‌تواند ترافیک را ببیند. " +
            "برای کار حساس (بانک، رمز، حساب مهم) از VPN Gate " +
            "استفاده نکن."

    /** When the list currently in use was fetched (epoch ms, 0 =
     *  none yet this process). For UI/log. */
    @Volatile var lastListAt: Long = 0L
        private set
    /** Source label of the list currently in use. */
    @Volatile var lastListSource: String = ""
        private set

    private const val MAX_LIST_BYTES = 8_000_000

    private val MIRROR_URLS = listOf(
        "https://cdn.jsdelivr.net/gh/GeorgeXie2333/" +
            "vpngate-list-mirror@latest/data/vpngate.csv",
        "https://fastly.jsdelivr.net/gh/GeorgeXie2333/" +
            "vpngate-list-mirror@latest/data/vpngate.csv",
        "https://gcore.jsdelivr.net/gh/GeorgeXie2333/" +
            "vpngate-list-mirror@latest/data/vpngate.csv",
        // AbolDev mirror: path not independently verified; a 404
        // or invalid body is rejected by validation and the next
        // source is tried, so a wrong path costs one request.
        "https://cdn.jsdelivr.net/gh/AbolDev/vpngate-mirror" +
            "@main/data/vpngate.csv",
        "https://cdn.jsdelivr.net/gh/AbolDev/vpngate-mirror" +
            "@main/vpngate.csv",
    )
    private const val OFFICIAL_HTTPS =
        "https://www.vpngate.net/api/iphone/"
    private const val OFFICIAL_HTTP =
        "http://www.vpngate.net/api/iphone/"

    // ---------------- cache with date ----------------
    private fun cacheFile(ctx: Context): File =
        File(ctx.filesDir, "vpngate").apply { mkdirs() }
            .let { File(it, "list.csv") }

    private fun cacheMetaFile(ctx: Context): File =
        File(ctx.filesDir, "vpngate").apply { mkdirs() }
            .let { File(it, "list.meta") }

    /** Epoch ms of the cached list on disk, 0 when none. */
    fun cachedListDate(ctx: Context): Long = try {
        val meta = cacheMetaFile(ctx)
        if (meta.isFile) meta.readText().trim()
            .substringBefore("\n").toLongOrNull() ?: 0L
        else cacheFile(ctx).takeIf { it.isFile }
            ?.lastModified() ?: 0L
    } catch (_: Throwable) { 0L }

    /** Cached-list date as "yyyy-MM-dd HH:mm" (English digits),
     *  "" when there is no cached list. For UI/log. */
    fun cachedListDateText(ctx: Context): String {
        val at = cachedListDate(ctx)
        if (at <= 0L) return ""
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(at))
    }

    private fun saveCache(ctx: Context, csv: String, source: String) {
        try {
            cacheFile(ctx).writeText(csv, Charsets.UTF_8)
            val now = System.currentTimeMillis()
            cacheMetaFile(ctx).writeText("$now\n$source",
                Charsets.UTF_8)
            lastListAt = now
            lastListSource = source
        } catch (_: Throwable) {}
    }

    private fun loadCache(ctx: Context): Pair<List<Server>, Long>? {
        return try {
            val f = cacheFile(ctx)
            if (!f.isFile || f.length() == 0L) return null
            val servers = parseList(f.readText(Charsets.UTF_8))
            if (servers.isEmpty()) null
            else servers to cachedListDate(ctx)
        } catch (_: Throwable) { null }
    }

    // ---------------- IPv4 + DoH transport ----------------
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

    /** DoH by IP (dns.google / cloudflare-dns), A records only,
     *  fake/private answers rejected. */
    private fun dohResolveIpv4(host: String): List<String> {
        val endpoints = listOf(
            Triple("8.8.8.8", "dns.google",
                "/resolve?name=$host&type=A"),
            Triple("1.1.1.1", "cloudflare-dns.com",
                "/dns-query?name=$host&type=A"),
        )
        for ((ip, sni, path) in endpoints) {
            try {
                val body = httpsGetRaw(ip, sni, path,
                    connectMs = 4_000, readMs = 5_000) ?: continue
                val answers = JSONObject(body)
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

    /** Real IPv4 addresses for [host]: DoH first, then system
     *  DNS filtered to IPv4 and non-fake answers only. */
    private fun resolveIpv4(host: String): List<String> {
        if (isIpv4(host)) return listOf(host)
        val doh = dohResolveIpv4(host)
        if (doh.isNotEmpty()) return doh
        return try {
            InetAddress.getAllByName(host)
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .filter { isIpv4(it) && !isFakeIp(it) }
                .distinct()
        } catch (_: Throwable) { emptyList() }
    }

    /** One HTTPS GET to a numeric IPv4 with SNI + hostname
     *  verification for [sni]. Returns body text or null. */
    private fun httpsGetRaw(
        ip: String, sni: String, path: String,
        connectMs: Int = 8_000, readMs: Int = 15_000,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String? {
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
                .append("User-Agent: KURD-VPN\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
            for ((k, v) in extraHeaders)
                head.append("$k: $v\r\n")
            head.append("\r\n")
            ssl.outputStream.write(
                head.toString().toByteArray(Charsets.US_ASCII))
            ssl.outputStream.flush()
            val resp = readHttpResponse(ssl.inputStream)
            ssl.close()
            return resp
        } catch (_: Throwable) {
            try { raw.close() } catch (_: Throwable) {}
            return null
        }
    }

    /** Read an HTTP response (bytes), dechunk, return body text
     *  on 2xx, else null. Size-capped. */
    private fun readHttpResponse(
        input: java.io.InputStream,
    ): String? {
        val buf = ByteArrayOutputStream()
        val chunk = ByteArray(16_384)
        while (buf.size() <= MAX_LIST_BYTES) {
            val n = input.read(chunk)
            if (n < 0) break
            buf.write(chunk, 0, n)
        }
        val raw = buf.toByteArray()
        var headEnd = -1
        var i = 0
        while (i + 3 < raw.size) {
            if (raw[i] == '\r'.code.toByte() &&
                raw[i + 1] == '\n'.code.toByte() &&
                raw[i + 2] == '\r'.code.toByte() &&
                raw[i + 3] == '\n'.code.toByte()) {
                headEnd = i; break
            }
            i++
        }
        if (headEnd < 0) return null
        val headText = String(raw, 0, headEnd, Charsets.US_ASCII)
        val code = headText.lineSequence().firstOrNull()
            ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
        if (code !in 200..299) return null
        var body = raw.copyOfRange(headEnd + 4, raw.size)
        if (headText.lowercase()
                .contains("transfer-encoding: chunked"))
            body = dechunk(body)
        return body.toString(Charsets.UTF_8)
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

    /** Fetch [url] over forced IPv4 (DoH-resolved). HTTPS is
     *  verified; plain HTTP is only used for the official list. */
    private fun fetchUrl(url: String): String? {
        val u = try { URL(url) } catch (_: Throwable) { return null }
        val host = u.host ?: return null
        val path = (u.path.ifBlank { "/" }) +
            if (u.query.isNullOrBlank()) "" else "?" + u.query
        val ips = resolveIpv4(host)
        if (ips.isEmpty()) return null
        for (ip in ips.take(4)) {
            val body = if (u.protocol == "https") {
                httpsGetRaw(ip, host, path,
                    extraHeaders = mapOf(
                        "Accept" to "text/csv, text/plain, */*"))
            } else try {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(ip, 80), 10_000)
                    sock.soTimeout = 20_000
                    sock.getOutputStream().write(
                        ("GET $path HTTP/1.1\r\n" +
                            "Host: $host\r\n" +
                            "User-Agent: KURD-VPN\r\n" +
                            "Accept-Encoding: identity\r\n" +
                            "Connection: close\r\n\r\n")
                            .toByteArray(Charsets.US_ASCII))
                    readHttpResponse(sock.getInputStream())
                }
            } catch (_: Throwable) { null }
            if (!body.isNullOrBlank()) return body
        }
        return null
    }

    // ---------------- parse + validate + dedupe ----------------
    /**
     * Parse the official CSV (mirror copies are the same bytes).
     * Column positions come from the header line when present.
     * A row is kept only when: real public IPv4, 2-letter country,
     * numeric score, and a base64 config that decodes to an
     * OpenVPN profile with <ca> and a remote line. Duplicates
     * (same IP + same config) collapse to the highest score.
     */
    private fun parseList(csv: String): List<Server> {
        var idxHost = 0
        var idxIp = 1
        var idxScore = 2
        var idxPing = 3
        var idxCountryLong = 5
        var idxCountryShort = 6
        var idxConfig = 14
        val byKey = LinkedHashMap<String, Server>()
        for (rawLine in csv.lineSequence()) {
            val line = rawLine.trim()
            if (line.isBlank() || line.startsWith("*")) continue
            if (line.startsWith("#") ||
                line.startsWith("HostName", ignoreCase = true)) {
                val cols = line.removePrefix("#").split(",")
                    .map { it.trim().lowercase() }
                fun col(name: String, fallback: Int): Int =
                    cols.indexOf(name).takeIf { it >= 0 } ?: fallback
                idxHost = col("hostname", idxHost)
                idxIp = col("ip", idxIp)
                idxScore = col("score", idxScore)
                idxPing = col("ping", idxPing)
                idxCountryLong = col("countrylong", idxCountryLong)
                idxCountryShort = col("countryshort", idxCountryShort)
                idxConfig = col("openvpn_configdata_base64", idxConfig)
                continue
            }
            val f = line.split(",")
            val need = maxOf(idxHost, idxIp, idxScore, idxPing,
                idxCountryLong, idxCountryShort, idxConfig)
            if (f.size <= need) continue
            val ip = f[idxIp].trim()
            if (!isIpv4(ip) || isFakeIp(ip)) continue
            val countryShort = f[idxCountryShort].trim().uppercase()
            if (!countryShort.matches(Regex("^[A-Z]{2}$"))) continue
            val score = f[idxScore].trim().toLongOrNull() ?: continue
            val cfgB64 = f[idxConfig].trim()
            if (cfgB64.length > 200_000) continue
            val cfg = try {
                String(Base64.decode(cfgB64, Base64.DEFAULT),
                    Charsets.UTF_8)
            } catch (_: Throwable) { continue }
            if (!cfg.contains("<ca>") ||
                !cfg.lineSequence().any {
                    it.trim().startsWith("remote ") }) continue
            val server = Server(
                host = f[idxHost].trim(), ip = ip,
                score = score,
                pingMs = f[idxPing].trim().toLongOrNull() ?: -1,
                countryLong = f[idxCountryLong].trim(),
                countryShort = countryShort,
                config = cfg)
            val key = ip + "|" + cfg.hashCode()
            val old = byKey[key]
            if (old == null || server.score > old.score)
                byKey[key] = server
        }
        return byKey.values.toList()
    }

    /** Fetch from mirrors -> official HTTPS -> official HTTP ->
     *  disk cache. Returns (servers, sourceLabel). */
    private fun fetchList(ctx: Context): Pair<List<Server>, String> {
        val sources = MIRROR_URLS.map { it to "آینهٔ jsDelivr" } +
            listOf(OFFICIAL_HTTPS to "سایت رسمی (HTTPS)",
                OFFICIAL_HTTP to "سایت رسمی (HTTP)")
        for ((url, label) in sources) {
            val body = try { fetchUrl(url) }
                catch (_: Throwable) { null }
            if (body.isNullOrBlank()) {
                LogStore.net("VPN Gate: $label جواب نداد؛ " +
                    "منبع بعدی…")
                continue
            }
            val servers = parseList(body)
            if (servers.isEmpty()) {
                LogStore.net("VPN Gate: لیست $label معتبر نبود؛ " +
                    "منبع بعدی…")
                continue
            }
            saveCache(ctx, body, label)
            LogStore.net("VPN Gate: لیست از $label گرفته شد " +
                "(${servers.size} سرور معتبر)")
            return servers to label
        }
        val cached = loadCache(ctx)
        if (cached != null) {
            val (servers, at) = cached
            lastListAt = at
            lastListSource = "لیست ذخیره‌شده"
            val dateText = cachedListDateText(ctx)
            val ageHours = if (at > 0)
                (System.currentTimeMillis() - at) / 3600_000L else -1
            LogStore.error("NET", "VPN Gate: هیچ منبعی جواب " +
                "نداد؛ از لیست ذخیره‌شدهٔ $dateText استفاده " +
                "می‌شود" +
                if (ageHours > 24)
                    " (قدیمی است؛ بعضی سرورها ممکن است خاموش باشند)"
                else "")
            return servers to "لیست ذخیره‌شدهٔ $dateText"
        }
        return emptyList<Server>() to ""
    }

    /** Remote host/port/proto from an OpenVPN config, for the
     *  TCP pretest. Null when unreadable. */
    private fun remoteOf(config: String): Triple<String, Int, String>? {
        var proto = "udp"
        var remote: Pair<String, Int>? = null
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("proto ") ->
                    proto = line.substringAfter(" ").trim()
                        .lowercase()
                line.startsWith("remote ") && remote == null -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val port = parts[2].toIntOrNull()
                        if (port != null && port in 1..65535)
                            remote = parts[1] to port
                    }
                }
            }
        }
        val r = remote ?: return null
        return Triple(r.first, r.second, proto)
    }

    /**
     * Parallel TCP pretest of the top candidates: reachable TCP
     * remotes rank by measured connect ms, then score. UDP
     * remotes cannot be TCP-tested honestly, so they keep score
     * order after reachable TCP ones and before dead TCP ones —
     * the real connect still decides.
     */
    private suspend fun pretestRank(
        pool: List<Server>,
    ): List<Server> = coroutineScope {
        // Round-robin by country first: top-by-score is often
        // all JP, and one filtered country burned every try.
        val byCountry = pool.groupBy { it.countryShort }
            .values.map { it.toMutableList() }
        val diverse = mutableListOf<Server>()
        var round = 0
        while (diverse.size < minOf(24, pool.size)) {
            var added = false
            for (list in byCountry) if (round < list.size) {
                diverse += list[round]; added = true
                if (diverse.size >= 24) break
            }
            if (!added) break
            round++
        }
        val top = diverse
        val rest = pool.filter { it !in diverse }
        val measured = top.map { server ->
            async(Dispatchers.IO) {
                val remote = remoteOf(server.config)
                val ms: Long = when {
                    remote == null -> -2L
                    !remote.third.startsWith("tcp") -> -3L // UDP
                    else -> try {
                        val t0 = System.currentTimeMillis()
                        Socket().use {
                            it.connect(InetSocketAddress(
                                remote.first, remote.second), 3_000)
                        }
                        System.currentTimeMillis() - t0
                    } catch (_: Throwable) { -1L }
                }
                server to ms
            }
        }.awaitAll()
        val reachable = measured.filter { it.second >= 0 }
            .sortedWith(compareBy({ it.second },
                { -it.first.score }))
        val udp = measured.filter { it.second == -3L }
            .sortedByDescending { it.first.score }
        val dead = measured.filter {
            it.second == -1L || it.second == -2L }
            .sortedByDescending { it.first.score }
        if (reachable.isNotEmpty())
            LogStore.net("VPN Gate: تست سریع TCP: " +
                "${reachable.size} سرور از ${top.size} جواب دادند؛ " +
                "سریع‌ترین اول امتحان می‌شود")
        (reachable + udp + dead).map { it.first } + rest
    }

    /**
     * Fetch the list (mirrors/official/cache), then try the best
     * servers through the real OpenVPN endpoint in sing-box.
     * [country] is a 2-letter code or "" for any; when set, only
     * that country's servers are tried. Caller proves traffic +
     * measured exit country before saying connected.
     */
    fun freeConfigs(ctx: Context, limit: Int): List<Triple<String,String,String>> =
        fetchList(ctx).first.sortedByDescending { it.score }.take(limit)
            .map { Triple(it.config, it.countryShort, it.countryLong) }
    suspend fun start(
        ctx: Context, port: Int, country: String,
        cancelled: () -> Boolean, dnsOverride: String,
        deadlineMs: Long, fallbackCountry: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        LogStore.net(VOLUNTEER_WARNING_FA)
        val (servers, source) = fetchList(ctx)
        if (servers.isEmpty()) {
            return@withContext Result.failure(IllegalStateException(
                "لیست سرورهای VPN Gate گرفته نشد؛ آینه‌ها و سایت " +
                    "رسمی جواب ندادند و لیست ذخیره‌شده‌ای هم " +
                    "نیست. اینترنت را چک کن و دوباره بزن."))
        }
        val want = country.trim().uppercase()
            .takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: ""
        var effectiveWant = want
        var pool = servers
            .filter { want.isBlank() || it.countryShort == want }
            .sortedByDescending { it.score }
        if (pool.isEmpty() && fallbackCountry && want.isNotBlank()) {
            LogStore.net("Gate Pro: کشور $want الان سرور ندارد؛ کشور موجود دیگری خودش امتحان می‌شود")
            pool = servers.sortedByDescending { it.score }
            effectiveWant = ""
        }
        if (pool.isEmpty()) {
            val have = servers.map { it.countryShort }.distinct()
                .sorted().joinToString("، ")
            return@withContext Result.failure(IllegalStateException(
                "سرور VPN Gate برای کشور انتخابی نیست؛ " +
                    "کشورهای موجود الان: $have"))
        }
        LogStore.net("VPN Gate: ${servers.size} سرور در لیست " +
            "($source)؛ بهترین‌ها امتحان می‌شوند" +
            if (effectiveWant.isNotBlank()) " (کشور $effectiveWant)" else " (کشورهای مختلف)")
        val rankedAll = pretestRank(pool)
        // Diverse order for auto: best server of each country
        // first, so one dead country cannot burn every try.
        val ranked = if (effectiveWant.isNotBlank()) rankedAll else {
            val seen = mutableSetOf<String>()
            rankedAll.filter { seen.add(it.countryShort) } +
                rankedAll.filter { it.countryShort in seen }
        }
        var lastError = ""
        var tried = 0
        // Race order (sequential engine, parallel pretest above):
        // UDP OpenVPN on diverse servers first (VPN Gate standard
        // UDP 1194), then TCP configs from other countries.
        val attempts = mutableListOf<Pair<Server,String>>()
        for (server in ranked.take(4)) {
            val udpCfg = server.config.lineSequence().map { line ->
                val t = line.trim()
                when {
                    t.startsWith("proto ") -> "proto udp"
                    t.startsWith("remote ") ->
                        "remote ${server.ip} 1194 udp"
                    else -> line
                }
            }.joinToString("\n")
            attempts += server to udpCfg
        }
        for (server in ranked.take(8)) attempts += server to server.config
        for ((server, attemptConfig) in attempts) {
            if (tried >= 8) break
            if (cancelled()) return@withContext Result.failure(
                IllegalStateException("اتصال لغو شد"))
            tried++
            LogStore.net("VPN Gate: تلاش $tried از 8: " +
                "${server.countryLong} (${server.countryShort}) " +
                "${server.ip} امتحان می‌شود…")
            val withCreds = if (attemptConfig.contains(
                    "<auth-user-pass>")) attemptConfig else
                attemptConfig + "\n<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>\n"
            val parsed = SingBox.parseAny(withCreds)
                ?.takeIf { it.protocol == "openvpn" }
            if (parsed == null) {
                lastError = "کانفیگ سرور ${server.ip} خوانده نشد"
                continue
            }
            // VPN Gate servers demand the public username/password
            // vpn/vpn even though the profile carries no
            // auth-user-pass line (akma log 2026-12-30: creds=false
            // and the endpoint stayed "not ready" forever).
            parsed.endpoint?.let { ep ->
                if (ep.optString("username").isBlank())
                    ep.put("username", "vpn")
                if (ep.optString("password").isBlank())
                    ep.put("password", "vpn")
            }
            val r = SingBox.start(ctx, parsed, port, cancelled,
                dnsOverride = dnsOverride, deadlineMs = deadlineMs,
                internalMethod = "vpngate", skipCheck = true)
            if (r.isFailure) {
                lastError = r.exceptionOrNull()?.message ?: ""
                LogStore.error("NET",
                    "VPN Gate: سرور ${server.ip} شروع نشد؛ بعدی…")
                SingBox.stop()
                continue
            }
            // SOCKS up is NOT connected: the OpenVPN endpoint
            // still handshakes/auths. Prove real traffic + exit
            // country HERE, up to ~30s, terminal error = next
            // server at once. Only a proven server returns.
            val proofDeadline = System.currentTimeMillis() + 9_000L
            var proven = false
            var exitLoc = ""
            while (System.currentTimeMillis() < proofDeadline) {
                if (cancelled()) {
                    SingBox.stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (SingBox.openVpnTerminalError != null) break
                val ping = NetTools.pingThroughSocks(port,
                    timeoutMs = 4_000)
                if (ping >= 0) {
                    val exit = NetTools.exitInfoFull(port, 6_000)
                    exitLoc = exit?.loc?.uppercase().orEmpty()
                    if (exitLoc.isNotBlank() &&
                        exitLoc != server.countryShort &&
                        effectiveWant.isNotBlank()) break
                    proven = true
                    break
                }
                kotlinx.coroutines.delay(1_500)
            }
            if (proven) {
                LogStore.net("VPN Gate: سرور ${server.countryLong} " +
                    "وصل شد و ترافیک اثبات شد" +
                    if (exitLoc.isNotBlank())
                        " (خروجی واقعی: $exitLoc)" else "")
                return@withContext r
            }
            lastError = when (SingBox.openVpnTerminalError) {
                "cipher" -> "رمزگذاری سرور ${server.ip} توافق نشد"
                "auth" -> "سرور ${server.ip} ورود را قبول نکرد"
                else -> "سرور ${server.ip} در 9 ثانیه آماده نشد"
            }
            LogStore.error("NET",
                "VPN Gate: $lastError؛ سرور بعدی…")
            SingBox.stop()
        }
        // v6.13.44 (akma): SoftEther second path — ONLY here,
        // after every OpenVPN server failed. Real native engine,
        // same traffic + country proof; never a fake connect.
        if (!cancelled() && SoftEtherEngine.isInstalled(ctx)) {
            LogStore.net("VPN Gate: راه OpenVPN نشد؛ راه دوم " +
                "SoftEther روی همان سرورها امتحان می‌شود…")
            var seTried = 0
            for (sePort in listOf(443, 992, 5555)) {
                for (server in ranked.take(6)) {
                    if (cancelled() || seTried >= 6) break
                    seTried++
                    LogStore.net("VPN Gate/SoftEther: " +
                        "${server.countryLong} (${server.countryShort}) " +
                        "${server.ip}:$sePort امتحان می‌شود…")
                    val r = SoftEtherEngine.start(ctx, server.ip,
                        sePort, port, cancelled, waitMs = 8_000)
                    if (r.isFailure) {
                        lastError = r.exceptionOrNull()?.message ?: ""
                        SoftEtherEngine.stop()
                        continue
                    }
                    val proofDeadline =
                        System.currentTimeMillis() + 10_000L
                    var proven = false
                    var exitLoc = ""
                    while (System.currentTimeMillis() < proofDeadline) {
                        if (cancelled()) break
                        val ping = NetTools.pingThroughSocks(port,
                            timeoutMs = 4_000)
                        if (ping >= 0) {
                            val exit = NetTools.exitInfoFull(port, 6_000)
                            exitLoc = exit?.loc?.uppercase().orEmpty()
                            if (exitLoc.isNotBlank() &&
                                exitLoc != server.countryShort &&
                                effectiveWant.isNotBlank()) break
                            proven = true
                            break
                        }
                        kotlinx.coroutines.delay(1_500)
                    }
                    if (proven) {
                        LogStore.net("VPN Gate/SoftEther: سرور " +
                            "${server.countryLong} وصل شد و ترافیک " +
                            "اثبات شد" +
                            if (exitLoc.isNotBlank())
                                " (خروجی واقعی: $exitLoc)" else "")
                        return@withContext Result.success(Unit)
                    }
                    lastError = "SoftEther سرور ${server.ip} " +
                        "ترافیک نداد"
                    LogStore.error("NET",
                        "VPN Gate/SoftEther: $lastError؛ بعدی…")
                    SoftEtherEngine.stop()
                }
            }
        }
        Result.failure(IllegalStateException(
            "VPN Gate وصل نشد؛ $tried سرور OpenVPN و راه دوم " +
                "SoftEther امتحان شدند و هیچ‌کدام ترافیک ندادند. " +
                lastError.take(160)))
    }
}
