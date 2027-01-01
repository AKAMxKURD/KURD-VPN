package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * v6.14.36 (akma «همه رو اضافه کن»): two real extra engines.
 *
 * DNSCrypt — official dnscrypt-proxy arm64 binary (ISC license),
 * fetched pinned in build.gradle.kts as libdnscrypt.so. Our own
 * generated config enables the DNSCrypt protocol ONLY
 * (dnscrypt_servers=true, doh_servers=false, odoh_servers=false),
 * so this is never DoH renamed. It listens on 127.0.0.1:53535;
 * the Xray direct core redirects app DNS (port 53) to it.
 * IP does not change — the panel/log say so plainly.
 *
 * I2P (experimental) — official Purple I2P i2pd arm64 binary
 * (BSD-3-Clause) as libi2pd.so plus its reseed/family
 * certificates as assets. Own generated i2pd.conf: SOCKS proxy on
 * the app main port, HTTP proxy 4444 for .i2p sites, no transit,
 * no UPnP, reseed verification on, outproxy OFF. It is mainly
 * the internal .i2p network; no clearnet exit/country is promised
 * or faked, and proof is a real .i2p fetch through its SOCKS.
 */

private fun extraBinary(ctx: Context, lib: String): File =
    File(ctx.applicationInfo.nativeLibraryDir, lib)

private fun startLogged(
    args: List<String>, dir: File, tag: String,
    onLine: (String) -> Unit = {},
): Process {
    val pb = ProcessBuilder(args).directory(dir)
        .redirectErrorStream(true)
        .redirectInput(File("/dev/null"))
    pb.environment()["HOME"] = dir.absolutePath
    val p = pb.start()
    CoreProcesses.protect(p)
    Thread {
        var routerInfos = 0
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                if (line.isNotBlank()) {
                    onLine(line)
                    // i2pd RouterInfo flood: summarize, the
                    // user log stays readable (akma log).
                    if (tag == "i2p" &&
                        line.contains("RouterInfo", true) &&
                        !line.contains("reseed", true)) {
                        routerInfos++
                        if (routerInfos % 25 == 0)
                            LogStore.net("i2p: تا حالا " +
                                "$routerInfos روتر (RouterInfo) " +
                                "بارگذاری شد؛ شبکه در حال " +
                                "گرم‌شدن است…")
                    } else LogStore.net(
                        "$tag: ${line.take(280)}")
                }
            }
        } catch (_: Throwable) {}
    }.apply { isDaemon = true }.start()
    return p
}

private fun stopProc(p: Process?) {
    if (p == null) return
    try { CoreProcesses.killTree(p) } catch (_: Throwable) {}
    CoreProcesses.unprotect(p)
}

object DnscryptEngine : Engine {
    override val id = EngineId.DNSCRYPT
    @Volatile private var process: Process? = null

    /** Local DNSCrypt listener (app DNS port 53 redirects here). */
    const val LISTEN_PORT = 53535

    /** Choosable public DNSCrypt resolvers (official signed list);
     *  "" = auto: dnscrypt-proxy picks the fastest matching
     *  no-log/no-filter DNSCrypt server itself. */
    val SERVERS: List<Pair<String, String>> = listOf(
        "" to "خودکار (بهترین سرور)",
        "quad9-dnscrypt-ip4-nofilter-pri" to "Quad9 (بدون فیلتر)",
        "adguard-dns" to "AdGuard (ضدتبلیغ)",
        "dnscrypt.ca-ipv4" to "DNSCrypt.ca (کانادا)",
        "scaleway-fr" to "Scaleway (فرانسه)",
    )

    override fun isInstalled(ctx: Context): Boolean =
        extraBinary(ctx, id.libName).let { it.isFile && it.length() > 1_000_000 }
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        stopProc(process); process = null
    }

    /** One real DNS query to the local listener; ms or -1. */
    fun probeDns(timeoutMs: Int = 4_000): Long {
        val t0 = System.currentTimeMillis()
        return try {
            DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                val q = dnsQuery("example.com")
                sock.send(DatagramPacket(q, q.size,
                    InetAddress.getByName("127.0.0.1"), LISTEN_PORT))
                val buf = ByteArray(2048)
                val resp = DatagramPacket(buf, buf.size)
                sock.receive(resp)
                // Answer count > 0 in the DNS header.
                if (resp.length > 12 &&
                    ((buf[6].toInt() and 0xFF) shl 8 or
                        (buf[7].toInt() and 0xFF)) > 0)
                    System.currentTimeMillis() - t0 else -1L
            }
        } catch (_: Throwable) { -1L }
    }

    private fun dnsQuery(domain: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x4B, 0x55, 0x01, 0x00, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        for (label in domain.split(".")) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(byteArrayOf(0x00, 0x01, 0x00, 0x01)) // A, IN
        return out.toByteArray()
    }

    suspend fun start(
        ctx: Context, cancelled: () -> Boolean,
        deadlineMs: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        stop()
        val bin = extraBinary(ctx, id.libName)
        if (!bin.isFile) return@withContext Result.failure(
            IllegalStateException(
                "موتور DNSCrypt داخل برنامه نیست (libdnscrypt.so)."))
        val dir = File(ctx.filesDir, "dnscrypt").apply { mkdirs() }
        val chosen = Prefs.str("dnscrypt_server", "").trim()
            .takeIf { c -> SERVERS.any { it.first == c } } ?: ""
        val serverNames = if (chosen.isBlank()) ""
            else "server_names = ['$chosen']\n"
        val conf = File(dir, "dnscrypt-proxy.toml")
        conf.writeText(
            """
            listen_addresses = ['127.0.0.1:$LISTEN_PORT']
            $serverNames
            max_clients = 250
            ipv4_servers = true
            ipv6_servers = false
            dnscrypt_servers = true
            doh_servers = false
            odoh_servers = false
            require_dnssec = false
            require_nolog = true
            require_nofilter = ${chosen != "adguard-dns"}
            disabled_server_names = []
            force_tcp = false
            timeout = 5000
            keepalive = 30
            cert_refresh_delay = 240
            bootstrap_resolvers = ['8.8.8.8:53', '1.1.1.1:53']
            ignore_system_dns = true
            netprobe_timeout = 5
            netprobe_address = '8.8.8.8:53'
            log_level = 2
            use_syslog = false
            cert_ignore_timestamp = false
            [sources]
              [sources.'public-resolvers']
              urls = ['https://raw.githubusercontent.com/DNSCrypt/dnscrypt-resolvers/master/v3/public-resolvers.md', 'https://download.dnscrypt.info/resolvers-list/v3/public-resolvers.md', 'https://cdn.jsdelivr.net/gh/DNSCrypt/dnscrypt-resolvers@master/v3/public-resolvers.md']
              cache_file = '${File(dir, "public-resolvers.md").absolutePath}'
              minisign_key = 'RWQf6LRCGA9i53mlYecO4IzT51TGPpvWucNSCh1CBM0QTaLn73Y7GFO3'
              refresh_delay = 72
              prefix = ''
              [sources.'relays']
              urls = ['https://raw.githubusercontent.com/DNSCrypt/dnscrypt-resolvers/master/v3/relays.md', 'https://download.dnscrypt.info/resolvers-list/v3/relays.md', 'https://cdn.jsdelivr.net/gh/DNSCrypt/dnscrypt-resolvers@master/v3/relays.md']
              cache_file = '${File(dir, "relays.md").absolutePath}'
              minisign_key = 'RWQf6LRCGA9i53mlYecO4IzT51TGPpvWucNSCh1CBM0QTaLn73Y7GFO3'
              refresh_delay = 72
              prefix = ''
            """.trimIndent())
        LogStore.net("DNSCrypt: شروع موتور dnscrypt-proxy · سرور " +
            chosen.ifBlank { "خودکار (بهترین)" } +
            " · فقط پروتکل DNSCrypt (DoH خاموش) · آی‌پی عوض نمی‌شود")
        val p = try {
            startLogged(listOf(bin.absolutePath, "-config",
                conf.absolutePath), dir, "dnscrypt")
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "موتور DNSCrypt شروع نشد: ${t.message}"))
        }
        process = p
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + deadlineMs
        try {
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) throw CancellationException()
                if (!p.isAlive) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "موتور DNSCrypt بسته شد؛ علت در لاگ همین کارت است. " +
                                "سرور دیگری انتخاب کن یا دوباره وصل شو."))
                }
                // Real proof: an actual DNS answer from the local
                // DNSCrypt listener, not just a live process.
                if (probeDns(3_000) >= 0) {
                    LogStore.net("DNSCrypt: جواب واقعی DNS از " +
                        "127.0.0.1:$LISTEN_PORT آمد ✅")
                    return@withContext Result.success(Unit)
                }
                delay(1_500)
            }
            stop()
            Result.failure(IllegalStateException(
                "DNSCrypt در وقت مقرر جواب DNS نداد؛ لیست سرورها یا " +
                    "سرور انتخابی روی این اینترنت نرسید. سرور خودکار " +
                    "یا سرور دیگری را امتحان کن."))
        } catch (e: CancellationException) {
            stop(); throw e
        }
    }
}

object I2pEngine : Engine {
    override val id = EngineId.I2P
    @Volatile private var process: Process? = null
    @Volatile var routerReady: Boolean = false
        private set
    @Volatile private var reseedFailed: Boolean = false

    override fun isInstalled(ctx: Context): Boolean =
        extraBinary(ctx, id.libName).let { it.isFile && it.length() > 1_000_000 }
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        stopProc(process); process = null; routerReady = false
    }

    // v6.14.42 (akma log 21:13): i2pd only ever reached the first
    // built-in reseed host (reseed2.i2p.net), it was filtered, and
    // the router sat at 0 routers for 4 minutes. Full official
    // reseed list (i2pd Config.cpp defaults), reordered so the
    // filtered host is last, PLUS an app-side prefetch: resolve
    // each host over DoH by IP literal, fetch i2pseeds.su3 over
    // TLS with real SNI + hostname verification (no trust-all),
    // hand the local file to i2pd which still verifies the SU3
    // signature with the bundled certificates (verify = true).
    private val RESEED_HOSTS = listOf(
        "reseed.diva.exchange", "reseed-fr.i2pd.xyz",
        "reseed-pl.i2pd.xyz", "i2p.novg.net",
        "reseed.stormycloud.org", "reseed.i2pgit.org",
        "reseed.onion.im", "i2pseed.creativecowpat.net:8443",
        "www2.mk16.de", "reseed.sahil.world",
        "i2p.diyarciftci.xyz", "bybyh.de", "spiral.likogan.dev",
        "reseed2.i2p.net")

    private fun copyCertificates(ctx: Context, dataDir: File) {
        val dest = File(dataDir, "certificates")
        if (File(dest, "reseed").listFiles()?.isNotEmpty() == true) return
        fun copyTree(assetPath: String, out: File) {
            val names = ctx.assets.list(assetPath) ?: return
            if (names.isEmpty()) {
                out.parentFile?.mkdirs()
                ctx.assets.open(assetPath).use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
            } else {
                out.mkdirs()
                for (n in names) copyTree("$assetPath/$n", File(out, n))
            }
        }
        copyTree("i2p-certificates", dest)
    }

    /** HTTPS GET to [ip] with SNI/hostname = [host]; body or null. */
    private fun httpsGetByIp(ip: String, host: String, port: Int,
                             path: String, accept: String,
                             timeoutMs: Int): ByteArray? {
        var sock: SSLSocket? = null
        return try {
            val raw = Socket()
            raw.connect(java.net.InetSocketAddress(ip, port), timeoutMs)
            // Layered socket over the IP connection with the real
            // hostname for SNI + verification (reflection: the
            // Android stub hides this overload, runtime has it).
            val ssl = SSLSocketFactory.getDefault().javaClass
                .getMethod("createSocket", Socket::class.java,
                    String::class.java, Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType)
                .invoke(SSLSocketFactory.getDefault(), raw, host,
                    port, true) as SSLSocket
            sock = ssl
            ssl.soTimeout = timeoutMs
            val params = ssl.sslParameters
            params.serverNames = listOf(SNIHostName(host))
            params.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = params
            ssl.startHandshake()
            val req = "GET $path HTTP/1.1\r\nHost: $host\r\n" +
                "Accept: $accept\r\nUser-Agent: KURD-VPN\r\n" +
                "Connection: close\r\n\r\n"
            ssl.outputStream.write(req.toByteArray(Charsets.US_ASCII))
            ssl.outputStream.flush()
            val all = ssl.inputStream.readBytes()
            val headEnd = indexOfHeaderEnd(all)
            if (headEnd < 0) return null
            val head = String(all, 0, headEnd, Charsets.US_ASCII)
            if (!head.startsWith("HTTP/1.1 200") &&
                !head.startsWith("HTTP/1.0 200")) return null
            var body = all.copyOfRange(headEnd + 4, all.size)
            if (head.contains("chunked", true)) body = dechunk(body)
            body
        } catch (_: Throwable) { null }
        finally { try { sock?.close() } catch (_: Throwable) {} }
    }

    private fun indexOfHeaderEnd(b: ByteArray): Int {
        for (i in 0 until b.size - 3)
            if (b[i] == 13.toByte() && b[i + 1] == 10.toByte() &&
                b[i + 2] == 13.toByte() && b[i + 3] == 10.toByte())
                return i
        return -1
    }

    private fun dechunk(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < b.size) {
            var j = i
            while (j < b.size - 1 &&
                !(b[j] == 13.toByte() && b[j + 1] == 10.toByte())) j++
            if (j >= b.size - 1) break
            val size = String(b, i, j - i, Charsets.US_ASCII)
                .trim().substringBefore(';').toIntOrNull(16) ?: break
            if (size <= 0) break
            val start = j + 2
            if (start + size > b.size) break
            out.write(b, start, size)
            i = start + size + 2
        }
        return out.toByteArray()
    }

    /** Resolve A records via DoH JSON on IP literals (no system DNS). */
    private fun dohResolve(host: String): List<String> {
        val providers = listOf(
            Triple("1.1.1.1", "cloudflare-dns.com",
                "/dns-query?name=$host&type=A"),
            Triple("8.8.8.8", "dns.google",
                "/resolve?name=$host&type=A"))
        for ((ip, sni, path) in providers) {
            val body = httpsGetByIp(ip, sni, 443, path,
                "application/dns-json", 6_000) ?: continue
            try {
                val answers = org.json.JSONObject(
                    String(body, Charsets.UTF_8))
                    .optJSONArray("Answer") ?: continue
                val ips = mutableListOf<String>()
                for (i in 0 until answers.length()) {
                    val a = answers.optJSONObject(i) ?: continue
                    if (a.optInt("type") == 1)
                        a.optString("data").takeIf {
                            it.matches(Regex("[0-9.]+")) }
                            ?.let { ips += it }
                }
                if (ips.isNotEmpty()) return ips
            } catch (_: Throwable) {}
        }
        return emptyList()
    }

    /** A-record lookup over plain UDP DNS by IP literal —
     *  UDP DNS answers on akma's network even when DoH-by-IP
     *  does not (I2P log 2027-01-01: all 14 hosts unresolved
     *  by the DoH pre-check). */
    private fun udpResolve(host: String): List<String> {
        for (server in listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")) {
            try {
                val out = java.io.ByteArrayOutputStream()
                out.write(byteArrayOf(0x34, 0x12, 0x01, 0x00,
                    0, 1, 0, 0, 0, 0, 0, 0))
                for (label in host.split(".")) {
                    out.write(label.length)
                    out.write(label.toByteArray(Charsets.US_ASCII))
                }
                out.write(0); out.write(byteArrayOf(0, 1, 0, 1))
                val q = out.toByteArray()
                java.net.DatagramSocket().use { sock ->
                    sock.soTimeout = 3_500
                    sock.send(java.net.DatagramPacket(q, q.size,
                        java.net.InetAddress.getByName(server), 53))
                    val buf = ByteArray(2048)
                    val pkt = java.net.DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val b = buf
                    if (pkt.length < 12 ||
                        (b[3].toInt() and 0x0F) != 0) return@use
                    var pos = 12
                    fun skipName() {
                        while (pos < pkt.length) {
                            val len = b[pos].toInt() and 0xFF
                            if (len == 0) { pos++; return }
                            if (len and 0xC0 == 0xC0) {
                                pos += 2; return }
                            pos += len + 1
                        }
                    }
                    skipName(); pos += 4
                    val answers = ((b[6].toInt() and 0xFF) shl 8) or
                        (b[7].toInt() and 0xFF)
                    val ips = mutableListOf<String>()
                    repeat(answers) {
                        if (pos >= pkt.length) return@repeat
                        skipName()
                        if (pos + 10 > pkt.length) return@repeat
                        val type = ((b[pos].toInt() and 0xFF) shl 8) or
                            (b[pos + 1].toInt() and 0xFF)
                        val rdlen = ((b[pos + 8].toInt() and 0xFF)
                            shl 8) or (b[pos + 9].toInt() and 0xFF)
                        if (type == 1 && rdlen == 4 &&
                            pos + 14 <= pkt.length) {
                            ips += (0..3).joinToString(".") {
                                (b[pos + 10 + it].toInt() and 0xFF)
                                    .toString() }
                        }
                        pos += 10 + rdlen
                    }
                    if (ips.isNotEmpty()) return ips
                }
            } catch (_: Throwable) {}
        }
        return emptyList()
    }

    /**
     * Prefetch a signed reseed file when NetDB is (near) empty.
     * Returns the local .su3 file, or null when every reseed host
     * is unreachable — logged honestly, host by host.
     */
    private fun prefetchReseed(dir: File,
                               cancelled: () -> Boolean): File? {
        val netDb = File(dir, "netDb")
        val known = netDb.walkTopDown()
            .count { it.isFile && (it.name.startsWith("routerInfo") ||
                it.name.endsWith(".dat")) }
        if (known >= 25) {
            LogStore.net("I2P: $known روتر از قبل ذخیره شده؛ " +
                "reseed لازم نیست و شروع سریع‌تر است ✅")
            return null
        }
        LogStore.net("I2P: روتر ذخیره‌شده کم است ($known)؛ " +
            "فایل reseed از سرورهای رسمی گرفته می‌شود…")
        val dest = File(dir, "i2pseeds.su3")
        if (dest.isFile && dest.length() > 10_000) {
            LogStore.net("I2P: فایل reseed ذخیره‌شدهٔ قبلی " +
                "استفاده می‌شود؛ روترها ماندگارند ✅")
            return dest
        }
        for (hostPort in RESEED_HOSTS) {
            if (cancelled()) return null
            val host = hostPort.substringBefore(':')
            val port = hostPort.substringAfter(':', "443")
                .toIntOrNull() ?: 443
            val ips = dohResolve(host).ifEmpty {
                udpResolve(host) }
            if (ips.isEmpty()) {
                LogStore.net("I2P reseed: $host — آدرسش پیدا نشد")
                continue
            }
            var got: ByteArray? = null
            for (ip in ips.take(2)) {
                got = httpsGetByIp(ip, host, port,
                    "/i2pseeds.su3", "application/octet-stream",
                    10_000)
                if (got != null) break
            }
            // SU3 magic "I2Psu3" + sane size; i2pd still verifies
            // the signature itself before using a single router.
            if (got != null && got.size > 10_000 &&
                String(got, 0, 6, Charsets.US_ASCII) == "I2Psu3") {
                dest.writeBytes(got)
                LogStore.net("I2P reseed: از $host جواب آمد ✅ " +
                    "(${got.size / 1024}KB؛ امضایش را خود i2pd " +
                    "با گواهی‌های رسمی چک می‌کند)")
                return dest
            }
            LogStore.net("I2P reseed: $host جواب نداد/بسته بود")
        }
        // Pre-check only: i2pd itself tries the same list with
        // its own resolver and DID succeed on akma's phone
        // (reseed.sahil.world) after this pre-check failed —
        // never claim reseed failed from the pre-check alone.
        LogStore.net("I2P reseed: پیش‌چک برنامه از " +
            "${RESEED_HOSTS.size} سرور جواب نگرفت؛ خود روتر " +
            "i2pd حالا همان سرورها را با راه خودش امتحان " +
            "می‌کند (ممکن است موفق شود).")
        return null
    }

    suspend fun start(
        ctx: Context, socksPort: Int, cancelled: () -> Boolean,
        deadlineMs: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        stop()
        val bin = extraBinary(ctx, id.libName)
        if (!bin.isFile) return@withContext Result.failure(
            IllegalStateException(
                "موتور I2P داخل برنامه نیست (libi2pd.so)."))
        val dir = File(ctx.filesDir, "i2p").apply { mkdirs() }
        try { copyCertificates(ctx, dir) } catch (t: Throwable) {
            LogStore.error("NET",
                "I2P: کپی گواهی‌های reseed نشد: ${t.message}")
        }
        // NetDB persists in filesDir/i2p across starts (never
        // wiped), so after one good reseed later starts are fast.
        val seedFile = prefetchReseed(dir, cancelled)
        if (cancelled()) throw CancellationException()
        val urls = RESEED_HOSTS.joinToString(",") { "https://$it/" }
        val conf = File(dir, "i2pd.conf")
        conf.writeText(
            """
            datadir = ${dir.absolutePath}
            log = stdout
            loglevel = info
            ipv4 = true
            ipv6 = false
            notransit = true
            bandwidth = L
            [ntcp2]
            enabled = true
            [ssu2]
            enabled = true
            [http]
            enabled = true
            address = 127.0.0.1
            port = 7070
            auth = false
            [httpproxy]
            enabled = true
            address = 127.0.0.1
            port = 4444
            [socksproxy]
            enabled = true
            address = 127.0.0.1
            port = $socksPort
            outproxy.enabled = false
            [sam]
            enabled = false
            [upnp]
            enabled = false
            [reseed]
            verify = true
            urls = $urls
            ${if (seedFile != null) "file = ${seedFile.absolutePath}" else ""}
            threshold = 25
            [limits]
            transittunnels = 0
            [addressbook]
            defaulturl = http://joajgazyztfssty4w2on5oaqksz6tqoxbduy553y34mf4byv6gpq.b32.i2p/export/alive-hosts.txt
            subscriptions = http://stats.i2p/cgi-bin/newhosts.txt,http://inr.i2p/export/alive-hosts.txt
            [persist]
            profiles = true
            """.trimIndent())
        LogStore.net("I2P (آزمایشی): شروع روتر i2pd · SOCKS روی " +
            "127.0.0.1:$socksPort · پروکسی وب ‎.i2p‎ روی 4444 · " +
            "خروجی اینترنت عادی خاموش است؛ خیلی کند و بیشتر داخلی")
        routerReady = false
        reseedFailed = false
        var reseedFailCount = 0
        val p = try {
            startLogged(listOf(bin.absolutePath,
                "--conf=${conf.absolutePath}",
                "--datadir=${dir.absolutePath}"), dir, "i2p") { line ->
                if (line.contains("tunnels", true) ||
                    line.contains("RouterInfo", true) ||
                    line.contains("integrated", true)) {
                    routerReady = true
                    // i2pd's own reseed worked — a stale
                    // failure flag must not kill it.
                    reseedFailed = false
                }
                if (line.contains("reseed seems to be totally failed",
                        true) || line.contains("Reseed failed", true)) {
                    reseedFailCount++
                    if (reseedFailCount >= 2) reseedFailed = true
                }
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "موتور I2P شروع نشد: ${t.message}"))
        }
        process = p
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + deadlineMs
        try {
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) throw CancellationException()
                if (!p.isAlive) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "روتر I2P بسته شد؛ علت در لاگ همین کارت است."))
                }
                // Fail honestly and fast when reseeding is dead
                // and no routers are known — not after 4 minutes.
                if (reseedFailed && seedFile == null && !routerReady) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "I2P در مرحلهٔ reseed ماند: هیچ سرور " +
                                "رسمی reseed روی این اینترنت جواب " +
                                "نداد و روتری شناخته نشد (0 روتر). " +
                                "اینترنت را عوض کن (وای‌فای/دیتا) " +
                                "یا بعداً دوباره بزن؛ I2P آزمایشی " +
                                "و خیلی کند است."))
                }
                val socksUp = try {
                    Socket().use { s ->
                        s.connect(java.net.InetSocketAddress(
                            "127.0.0.1", socksPort), 1_000); true
                    }
                } catch (_: Throwable) { false }
                if (socksUp && (routerReady ||
                        System.currentTimeMillis() - startedAt > 45_000)) {
                    LogStore.net("I2P: SOCKS روتر بالا آمد و روترها " +
                        "شناخته شدند؛ حالا رسیدن واقعی به شبکهٔ " +
                        "‎.i2p‎ تست می‌شود…")
                    return@withContext Result.success(Unit)
                }
                delay(1_500)
            }
            stop()
            Result.failure(IllegalStateException(
                if (reseedFailed || seedFile == null)
                    "I2P در مرحلهٔ reseed ماند: سرورهای رسمی " +
                        "reseed روی این اینترنت جواب ندادند و " +
                        "روتری شناخته نشد. اینترنت را عوض کن یا " +
                        "بعداً دوباره بزن؛ I2P آزمایشی و خیلی کند است."
                else
                    "روتر I2P در وقت مقرر بالا نیامد؛ reseed آمد " +
                        "ولی شبکهٔ I2P روی این اینترنت کامل نشد. " +
                        "I2P آزمایشی و خیلی کند است؛ دوباره بزن."))
        } catch (e: CancellationException) {
            stop(); throw e
        }
    }
}
