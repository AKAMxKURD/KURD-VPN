package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Automatic Tor bridge acquisition via Tor's Moat circumvention
 * settings API (the same captcha-free route Tor Browser Connection
 * Assist and Orbot use). Asks only for transports this app runs,
 * only when the user connects/tests or taps fetch — no polling, no
 * enumeration. Fetched bridge lines stay on-device, are never
 * logged, and are never baked into releases.
 *
 * Reachability: bridges.torproject.org is reported blocked in
 * Iran, so after a short direct attempt the request goes through
 * domain-fronted meek (lyrebird meek_lite as a managed PT), with
 * end-to-end TLS to bridges.torproject.org inside. The request
 * itself does not go through Tor: Tor/CDN infrastructure can see
 * the client IP (disclosed in the WebTunnel settings panel).
 */
object Moat {
    private const val HOST = "bridges.torproject.org"
    private const val SETTINGS_PATH = "/moat/circumvention/settings"
    private const val DEFAULTS_PATH = "/moat/circumvention/defaults"

    // Tor Browser bridgedb_targets (2026): reflector + fronts.
    private const val REFLECTOR = "https://1723079976.rsc.cdn77.org/"
    // www.cdn77.com works on akma's internet, cdn.zk.mk always
    // timed out 30s there (logs 2027-01-01) — working front
    // first, and the front that worked is cached for next time.
    private val FRONTS = listOf("www.cdn77.com", "cdn.zk.mk")
    private fun frontsOrdered(): List<String> {
        val cached = Prefs.str("moat_front", "")
        return if (cached in FRONTS)
            listOf(cached) + FRONTS.filter { it != cached }
        else FRONTS
    }

    // Brief failure cache: when Moat is blocked on this network,
    // repeating direct+meek fronts burns ~1-2 minutes per connect
    // for the same answer. 10 minutes, then it tries again for real.
    private val failCache = mutableMapOf<String, Long>()
    private fun checkFailCache(type: String) {
        val at = failCache[type] ?: return
        val ageMin = (System.currentTimeMillis() - at) / 60_000
        if (ageMin < 10) throw IllegalStateException(
            "گرفتن خودکار پل $type روی این اینترنت بسته است " +
                "($ageMin دقیقه پیش هم نشد)؛ دوباره همان راه " +
                "تکرار نمی‌شود. راه دستی: @GetBridgesBot در " +
                "تلگرام یا لینک رسمی پل در تنظیمات همین کارت.")
    }
    private fun markFail(type: String) {
        failCache[type] = System.currentTimeMillis()
    }
    private fun clearFail(type: String) { failCache.remove(type) }

    data class Result(
        val webtunnel: List<String>,
        val otherTypes: List<String>,
        val via: String,
    )

    private fun settingsBody(): String =
        """{"transports":["webtunnel","obfs4","snowflake"],"country":"ir"}"""

    private fun defaultsBody(): String =
        """{"transports":["webtunnel","obfs4","snowflake"]}"""

    private fun transportBody(type: String): String =
        "{\"transports\":[\"$type\"],\"country\":\"ir\"}"

    private fun parseType(json: String, type: String): List<String> {
        val root = JSONObject(json)
        val out = mutableListOf<String>()
        val settings = root.optJSONArray("settings")
        if (settings != null) {
            for (i in 0 until settings.length()) {
                val bridges = settings.optJSONObject(i)
                    ?.optJSONObject("bridges") ?: continue
                if (bridges.optString("type") != type) continue
                val strings = bridges.optJSONArray("bridge_strings")
                    ?: continue
                for (j in 0 until strings.length()) {
                    val line = strings.optString(j).trim()
                    if (line.startsWith("$type ")) out += line
                }
            }
        }
        // Builtin endpoint shape: {"obfs4":[...], ...}
        val arr = root.optJSONArray(type)
        if (arr != null) {
            for (j in 0 until arr.length()) {
                val line = arr.optString(j).trim()
                if (line.startsWith("$type ")) out += line
            }
        }
        return out.distinct()
    }

    /** Auto-fetch bridges of one transport (obfs4 / meek_lite):
     *  direct settings, meek settings, then builtin once. */
    suspend fun fetchTransport(ctx: Context, type: String,
        log: (String) -> Unit): List<String> =
        withContext(Dispatchers.IO) {
            checkFailCache(type)
            try {
                val lines = parseType(directPost(SETTINGS_PATH,
                    transportBody(type)), type)
                log("Moat مستقیم: ${lines.size} پل $type")
                if (lines.isNotEmpty()) return@withContext lines
            } catch (e: Throwable) {
                log("Moat مستقیم نشد (${e.message})؛ راه meek")
            }
            val viaMeek = try {
                parseType(meekPost(ctx, SETTINGS_PATH,
                    transportBody(type), log), type)
            } catch (e: Throwable) {
                markFail(type); throw e
            }
            log("Moat از راه meek: ${viaMeek.size} پل $type")
            if (viaMeek.isNotEmpty()) {
                clearFail(type); return@withContext viaMeek
            }
            val builtin = try {
                parseType(meekPost(ctx,
                    "/moat/circumvention/builtin",
                    "{\"transports\":[\"$type\"]}", log), type)
            } catch (e: Throwable) {
                markFail(type); throw e
            }
            log("Moat داخلی: ${builtin.size} پل $type")
            if (builtin.isEmpty()) markFail(type) else clearFail(type)
            builtin
        }

    private fun parse(json: String, via: String): Result {
        val root = JSONObject(json)
        val web = mutableListOf<String>()
        val other = mutableListOf<String>()
        val settings = root.optJSONArray("settings")
            ?: return Result(emptyList(), emptyList(), via)
        for (i in 0 until settings.length()) {
            val bridges = settings.optJSONObject(i)
                ?.optJSONObject("bridges") ?: continue
            val type = bridges.optString("type")
            val strings = bridges.optJSONArray("bridge_strings")
            val lines = mutableListOf<String>()
            if (strings != null) {
                for (j in 0 until strings.length()) {
                    val line = strings.optString(j).trim()
                    if (line.startsWith("$type ")) lines += line
                }
            }
            if (type == "webtunnel") web += lines
            else if (type.isNotBlank()) other += type
        }
        return Result(web.distinct(), other.distinct(), via)
    }

    private fun directPost(path: String, body: String): String {
        val conn = URL("https://$HOST$path")
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 8_000
        conn.readTimeout = 12_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type",
            "application/vnd.api+json")
        conn.setRequestProperty("User-Agent", "KURD-VPN")
        conn.outputStream.use { it.write(body.toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream
            else conn.errorStream
        val text = stream?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw IllegalStateException(
            "Moat HTTP $code")
        return text
    }

    /** Escape PT per-connection argument values (pt-spec). */
    private fun ptEscape(v: String): String = v
        .replace("\\", "\\\\").replace("=", "\\=")
        .replace(";", "\\;")

    /** SOCKS5 CONNECT through lyrebird meek_lite with PT args in
     *  the RFC1929 username field (password = single NUL). */
    private fun meekSocket(ptPort: Int, front: String): Socket {
        val args = "url=${ptEscape(REFLECTOR)};" +
            "front=${ptEscape(front)};utls=HelloRandomizedALPN"
        val argBytes = args.toByteArray(Charsets.UTF_8)
        require(argBytes.size <= 255) { "PT args too long" }
        val sock = Socket()
        sock.connect(java.net.InetSocketAddress("127.0.0.1", ptPort),
            10_000)
        sock.soTimeout = 12_000
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()
        // Greeting: offer username/password auth only.
        out.write(byteArrayOf(5, 1, 2)); out.flush()
        val g = ByteArray(2); readFully(inp, g)
        check(g[0].toInt() == 5 && g[1].toInt() == 2) {
            "meek SOCKS auth refused" }
        // RFC1929: args in UNAME, PASSWD single NUL byte.
        out.write(1); out.write(argBytes.size); out.write(argBytes)
        out.write(1); out.write(0); out.flush()
        val a = ByteArray(2); readFully(inp, a)
        check(a[1].toInt() == 0) { "meek SOCKS args refused" }
        // CONNECT bridges.torproject.org:443 by domain name.
        val host = HOST.toByteArray(Charsets.UTF_8)
        out.write(byteArrayOf(5, 1, 0, 3, host.size.toByte()))
        out.write(host); out.write(byteArrayOf(1, 0xBB.toByte()))
        out.flush()
        val head = ByteArray(4); readFully(inp, head)
        check(head[1].toInt() == 0) {
            "meek CONNECT failed (${head[1]})" }
        val addrLen = when (head[3].toInt()) {
            1 -> 4; 4 -> 16
            3 -> { val l = inp.read(); check(l > 0); l }
            else -> throw IllegalStateException("bad SOCKS reply")
        }
        readFully(inp, ByteArray(addrLen + 2))
        return sock
    }

    private fun readFully(inp: java.io.InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) throw IllegalStateException("connection closed")
            off += n
        }
    }

    private fun meekPost(ctx: Context, path: String,
        body: String, log: (String) -> Unit): String {
        val pt2 = File(ctx.applicationInfo.nativeLibraryDir,
            "liblyrebird2.so")
        val pt = if (pt2.exists() && pt2.length() > 500_000) pt2
            else File(ctx.applicationInfo.nativeLibraryDir,
                "liblyrebird.so")
        if (!pt.exists()) throw IllegalStateException(
            "موتور lyrebird داخل برنامه نیست")
        val stateDir = File(ctx.filesDir, "moat-pt")
            .apply { mkdirs() }
        val pb = ProcessBuilder(pt.absolutePath)
            .directory(stateDir).redirectErrorStream(true)
        pb.environment()["GODEBUG"] = "netdns=go"
        pb.environment()["TOR_PT_MANAGED_TRANSPORT_VER"] = "1"
        pb.environment()["TOR_PT_CLIENT_TRANSPORTS"] = "meek_lite"
        pb.environment()["TOR_PT_STATE_LOCATION"] =
            stateDir.absolutePath
        pb.environment()["TOR_PT_EXIT_ON_STDIN_CLOSE"] = "1"
        val proc = pb.start()
        CoreProcesses.protect(proc)
        try {
            val reader = BufferedReader(
                InputStreamReader(proc.inputStream))
            var ptPort = 0
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                val line = reader.readLine()
                    ?: throw IllegalStateException(
                        "lyrebird meek شروع نشد")
                if (line.startsWith("CMETHOD meek_lite socks5 ")) {
                    ptPort = line.substringAfterLast(':')
                        .trim().toIntOrNull() ?: 0
                }
                if (line.startsWith("CMETHODS DONE")) break
                if (line.contains("ERROR")) throw IllegalStateException(
                    "lyrebird meek: $line")
            }
            check(ptPort > 0) { "meek port unknown" }
            var lastError: Throwable? = null
            for (front in frontsOrdered()) {
                try {
                    log("Moat: گرفتن پل از راه meek (front=$front)")
                    val raw = meekSocket(ptPort, front)
                    val ssl = (SSLSocketFactory.getDefault()
                        as SSLSocketFactory)
                        .createSocket(raw, HOST, 443, true)
                        as SSLSocket
                    ssl.sslParameters = ssl.sslParameters.apply {
                        endpointIdentificationAlgorithm = "HTTPS"
                        serverNames = listOf(
                            javax.net.ssl.SNIHostName(HOST))
                    }
                    ssl.soTimeout = 12_000
                    ssl.startHandshake()
                    val req = "POST $path HTTP/1.1\r\n" +
                        "Host: $HOST\r\n" +
                        "Content-Type: application/vnd.api+json\r\n" +
                        "User-Agent: KURD-VPN\r\n" +
                        "Content-Length: ${body.toByteArray().size}\r\n" +
                        "Connection: close\r\n\r\n" + body
                    ssl.outputStream.write(req.toByteArray())
                    ssl.outputStream.flush()
                    val resp = ssl.inputStream.bufferedReader()
                        .readText()
                    ssl.close()
                    val status = resp.lineSequence().firstOrNull()
                        ?: ""
                    if (!status.contains(" 200")) {
                        throw IllegalStateException(
                            "Moat پاسخ نداد: $status")
                    }
                    val jsonStart = resp.indexOf("\r\n\r\n")
                    check(jsonStart > 0) { "Moat پاسخ خالی" }
                    var payload = resp.substring(jsonStart + 4)
                    if (resp.lowercase().contains(
                            "transfer-encoding: chunked")) {
                        payload = dechunk(payload)
                    }
                    Prefs.setStr("moat_front", front)
                    return payload
                } catch (e: Throwable) {
                    lastError = e
                    log("Moat meek ($front) نشد: ${e.message}")
                }
            }
            throw IllegalStateException(
                "گرفتن خودکار پل نشد: ${lastError?.message}")
        } finally {
            CoreProcesses.unprotect(proc)
            CoreProcesses.killTree(proc)
        }
    }

    private fun dechunk(s: String): String {
        val out = StringBuilder()
        var rest = s
        while (true) {
            val nl = rest.indexOf("\r\n")
            if (nl < 0) break
            val size = rest.substring(0, nl).trim()
                .toIntOrNull(16) ?: break
            if (size == 0) break
            val start = nl + 2
            out.append(rest.substring(start,
                minOf(start + size, rest.length)))
            rest = rest.substring(minOf(start + size + 2,
                rest.length))
        }
        return out.toString()
    }

    /**
     * Fetch WebTunnel bridges for Iran: direct first (short), then
     * meek-fronted; settings first, defaults once as fallback.
     * Never logs bridge lines; only counts/types.
     */
    suspend fun fetchWebTunnel(ctx: Context,
        log: (String) -> Unit): Result = withContext(Dispatchers.IO) {
        checkFailCache("webtunnel")
        // 1) Direct settings.
        try {
            val r = parse(directPost(SETTINGS_PATH, settingsBody()),
                "direct")
            log("Moat مستقیم: ${r.webtunnel.size} پل WebTunnel" +
                if (r.otherTypes.isNotEmpty())
                    " · بقیه: ${r.otherTypes.joinToString()}" else "")
            if (r.webtunnel.isNotEmpty()) {
                clearFail("webtunnel"); return@withContext r
            }
        } catch (e: Throwable) {
            log("Moat مستقیم نشد (${e.message})؛ راه meek امتحان می‌شود")
        }
        // 2) Meek-fronted settings.
        val viaMeek = try {
            parse(meekPost(ctx, SETTINGS_PATH, settingsBody(), log),
                "meek")
        } catch (e: Throwable) {
            markFail("webtunnel"); throw e
        }
        log("Moat از راه meek: ${viaMeek.webtunnel.size} پل WebTunnel" +
            if (viaMeek.otherTypes.isNotEmpty())
                " · بقیه: ${viaMeek.otherTypes.joinToString()}" else "")
        if (viaMeek.webtunnel.isNotEmpty()) {
            clearFail("webtunnel"); return@withContext viaMeek
        }
        // 3) Defaults once.
        val defaults = try {
            parse(meekPost(ctx, DEFAULTS_PATH, defaultsBody(), log),
                "meek-defaults")
        } catch (e: Throwable) {
            markFail("webtunnel"); throw e
        }
        log("Moat پیش‌فرض: ${defaults.webtunnel.size} پل WebTunnel")
        if (defaults.webtunnel.isEmpty()) markFail("webtunnel")
        else clearFail("webtunnel")
        defaults
    }
}
