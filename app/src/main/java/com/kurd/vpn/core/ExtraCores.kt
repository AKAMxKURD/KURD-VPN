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
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                if (line.isNotBlank()) {
                    onLine(line)
                    LogStore.net("$tag: ${line.take(280)}")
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
        val deadline = System.currentTimeMillis() + deadlineMs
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

    override fun isInstalled(ctx: Context): Boolean =
        extraBinary(ctx, id.libName).let { it.isFile && it.length() > 1_000_000 }
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        stopProc(process); process = null; routerReady = false
    }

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
            [limits]
            transittunnels = 0
            [persist]
            profiles = true
            """.trimIndent())
        LogStore.net("I2P (آزمایشی): شروع روتر i2pd · SOCKS روی " +
            "127.0.0.1:$socksPort · پروکسی وب ‎.i2p‎ روی 4444 · " +
            "خروجی اینترنت عادی خاموش است؛ خیلی کند و بیشتر داخلی")
        routerReady = false
        val p = try {
            startLogged(listOf(bin.absolutePath,
                "--conf=${conf.absolutePath}",
                "--datadir=${dir.absolutePath}"), dir, "i2p") { line ->
                if (line.contains("tunnels", true) ||
                    line.contains("RouterInfo", true) ||
                    line.contains("integrated", true))
                    routerReady = true
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "موتور I2P شروع نشد: ${t.message}"))
        }
        process = p
        val deadline = System.currentTimeMillis() + deadlineMs
        try {
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) throw CancellationException()
                if (!p.isAlive) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "روتر I2P بسته شد؛ علت در لاگ همین کارت است."))
                }
                val socksUp = try {
                    Socket().use { s ->
                        s.connect(java.net.InetSocketAddress(
                            "127.0.0.1", socksPort), 1_000); true
                    }
                } catch (_: Throwable) { false }
                if (socksUp) {
                    LogStore.net("I2P: SOCKS روتر بالا آمد؛ " +
                        "حالا رسیدن واقعی به شبکهٔ ‎.i2p‎ تست می‌شود…")
                    return@withContext Result.success(Unit)
                }
                delay(1_500)
            }
            stop()
            Result.failure(IllegalStateException(
                "روتر I2P در وقت مقرر بالا نیامد؛ روی این اینترنت " +
                    "reseed/اتصال به شبکهٔ I2P نرسید."))
        } catch (e: CancellationException) {
            stop(); throw e
        }
    }
}
