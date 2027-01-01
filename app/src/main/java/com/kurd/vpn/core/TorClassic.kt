package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * v6.11.0 classic Tor engine (little-t tor, libtor.so from the
 * Guardian Project tor-android build, BSD-3-Clause) — used ONLY when
 * the user picks a Tor exit country. The aether core's built-in Tor
 * (arti) has no exit-country option at all, so a chosen country runs
 * on real tor with a real torrc:
 *   ExitNodes {cc} + StrictNodes 1 + GeoIPFile/GeoIPv6File
 * so circuits can only exit in that country; if no exit there is
 * usable, tor simply does not bootstrap and the connect fails
 * honestly — the country is never faked. With no country chosen the
 * proven aether Tor path is used unchanged.
 *
 * Optional upstream SOCKS5 (Socks5Proxy) carries tor inside the
 * WARP WireGuard/MASQUE carrier for tor_wg / tor_masque and for the
 * tor-alone recovery attempt, exactly like the aether chain.
 * Bridge lines (snowflake/webtunnel/obfs4/meek_lite) run through the
 * bundled lyrebird helper, the same binary aether uses.
 */
object TorClassic : Engine {
    override val id = EngineId.TOR
    @Volatile private var process: Process? = null
    @Volatile private var bootstrapped = false
    @Volatile private var lastBootstrapPct = 0
    @Volatile private var dnsttProcesses: List<Process> = emptyList()
    @Volatile var lastTorPort: Int = 0
        private set
    @Volatile private var controlPort: Int = 0
    @Volatile private var dataDirPath: String = ""
    @Volatile private var frontFailures = 0
    private val warnGate = mutableMapOf<String, Pair<Long, Int>>()

    /** Public Tor-over-DNSTT bridges published by the Tor Project
     *  forum for users in Iran (April 2026 guide, for Orbot custom
     *  bridges). DNSTT carries Tor's bridge connection inside DNS;
     *  the exit is a normal Tor exit. Emergency/slow only. */
    data class DnsttBridge(val domain: String, val pubkey: String,
        val fingerprint: String)
    val DNSTT_BRIDGES = listOf(
        DnsttBridge("t.ruhnama.net",
            "241169008830694749fe96bb070c4855c5bb5b9c47b3833ed7d88521ba30a43f",
            "A998F319ADB60EE344540EC4B21524CC484F96BE"),
        DnsttBridge("t2.bypasscensorship.org",
            "a2fb71077eeaa54a02cda7a90be306af5d299ab21822a8b277d4eacbc9168631",
            "80EEFA4F4875ED2B7B5A86DF2D7588AD32E29F15"),
        DnsttBridge("t.arkadag.org",
            "c596c458fc3453dc40903ab235f5854a2609831075640c4c5584f76de05b8271",
            "74D409BED3E2F881F365543A72C8F079CB84FFEB"),
    )

    /** Resolver choices for DNSTT, in settings order. */
    val DNSTT_RESOLVERS = listOf(
        "auto" to "خودکار (برنامه خودش همه را تست می‌کند)",
        "google" to "Google DoH (dns.google)",
        "cloudflare" to "Cloudflare DoH (1.1.1.1)",
        "quad9" to "Quad9 DoH (9.9.9.9)",
        "dot_google" to "Google DoT (dns.google:853)",
        "dot_cloudflare" to "Cloudflare DoT (1.1.1.1:853)",
        "udp_google" to "UDP 8.8.8.8",
        "udp_cloudflare" to "UDP 1.1.1.1",
    )

    // Resolver candidates by IP literal ONLY. Hostname DoH
    // (dns.google) needs system DNS to resolve first, and on
    // akma's phone that was [::1]:53 connection refused — DNSTT
    // died in the first second without sending one query
    // (log 2027-01-01). Google/Cloudflare DoH certs carry IP
    // SANs, so https://8.8.8.8/dns-query verifies fine.
    data class DnsttResolver(val name: String, val args: List<String>,
        val dohUrl: String = "", val udpAddr: String = "")
    private fun dnsttCandidates(choice: String): List<DnsttResolver> {
        val all = listOf(
            DnsttResolver("Google DoH 8.8.8.8",
                listOf("-doh", "https://8.8.8.8/dns-query"),
                dohUrl = "https://8.8.8.8/dns-query"),
            DnsttResolver("Google DoH 8.8.4.4",
                listOf("-doh", "https://8.8.4.4/dns-query"),
                dohUrl = "https://8.8.4.4/dns-query"),
            DnsttResolver("Cloudflare DoH 1.1.1.1",
                listOf("-doh", "https://1.1.1.1/dns-query"),
                dohUrl = "https://1.1.1.1/dns-query"),
            DnsttResolver("Cloudflare DoH 1.0.0.1",
                listOf("-doh", "https://1.0.0.1/dns-query"),
                dohUrl = "https://1.0.0.1/dns-query"),
            DnsttResolver("UDP 8.8.8.8",
                listOf("-udp", "8.8.8.8:53"), udpAddr = "8.8.8.8"),
            DnsttResolver("UDP 1.1.1.1",
                listOf("-udp", "1.1.1.1:53"), udpAddr = "1.1.1.1"),
            DnsttResolver("UDP 9.9.9.9",
                listOf("-udp", "9.9.9.9:53"), udpAddr = "9.9.9.9"),
            DnsttResolver("Google DoT 8.8.8.8",
                listOf("-dot", "8.8.8.8:853")),
            DnsttResolver("Cloudflare DoT 1.1.1.1",
                listOf("-dot", "1.1.1.1:853")),
        )
        // "auto" (default): the app tests every resolver itself —
        // the user never has to try them one by one. A manual
        // choice only moves that resolver to the front; the rest
        // are still tried automatically if it carries no stream.
        val autoOrder = listOf(2, 5, 4, 6, 0, 1, 3, 8, 7)
        val first = when (choice) {
            "cloudflare" -> 2
            "dot_cloudflare" -> 8
            "udp_cloudflare" -> 5
            "quad9" -> 6
            "udp_google" -> 4
            "dot_google" -> 7
            "google" -> 0
            else -> -1
        }
        val order = if (first >= 0)
            listOf(first) + autoOrder.filter { it != first }
        else autoOrder
        return order.map { all[it] }
    }

    /** Minimal DNS wire query: TXT for a probe label under the
     *  bridge domain — proves the resolver really recurses to the
     *  bridge's authoritative server, which is what DNSTT needs. */
    private fun dnsTxtQuery(domain: String): ByteArray {
        val qname = "probe" + (System.nanoTime() % 100000) + "." + domain
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0,
            0, 0, 0, 0))
        for (label in qname.split(".")) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(byteArrayOf(0, 16, 0, 1)) // TXT, IN
        return out.toByteArray()
    }

    private fun probeResolver(r: DnsttResolver,
        domain: String): Boolean = try {
        val query = dnsTxtQuery(domain)
        when {
            r.dohUrl.isNotBlank() -> {
                val conn = java.net.URL(r.dohUrl).openConnection()
                    as javax.net.ssl.HttpsURLConnection
                conn.connectTimeout = 4_000
                conn.readTimeout = 4_000
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type",
                    "application/dns-message")
                conn.setRequestProperty("Accept",
                    "application/dns-message")
                conn.outputStream.use { it.write(query) }
                val body = conn.inputStream.readBytes()
                // RCODE must be NOERROR: a dead bridge
                // delegation answers SERVFAIL/NXDOMAIN, which
                // previously counted as "resolver answered".
                val ok = conn.responseCode == 200 &&
                    body.size >= 12 && (body[3].toInt() and 0x0F) == 0
                conn.disconnect(); ok
            }
            r.udpAddr.isNotBlank() -> {
                val sock = java.net.DatagramSocket()
                try {
                    sock.soTimeout = 3_500
                    sock.send(java.net.DatagramPacket(query,
                        query.size,
                        java.net.InetAddress.getByName(r.udpAddr), 53))
                    val buf = ByteArray(2048)
                    val pkt = java.net.DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    pkt.length >= 12 &&
                        (buf[3].toInt() and 0x0F) == 0
                } finally { sock.close() }
            }
            else -> false // DoT: no cheap probe, tried last
        }
    } catch (_: Throwable) { false }

    fun dnsttBinary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libdnstt.so")

    fun stopDnstt() {
        val ps = dnsttProcesses
        dnsttProcesses = emptyList()
        for (p in ps) {
            CoreProcesses.unprotect(p)
            CoreProcesses.killTree(p)
        }
    }

    /** Prove a dnstt local end really carries traffic: TLS
     *  handshake through the tunnel to the Tor bridge relay.
     *  The relay's certificate is self-signed, so handshake
     *  failure AFTER receiving it still proves bytes flowed
     *  both ways; timeout/reset/EOF proves they did not. */
    private fun testDnsttStream(port: Int,
        timeoutMs: Int): Boolean {
        var sock: javax.net.ssl.SSLSocket? = null
        return try {
            val factory = javax.net.ssl.SSLSocketFactory
                .getDefault() as javax.net.ssl.SSLSocketFactory
            sock = factory.createSocket() as
                javax.net.ssl.SSLSocket
            // Wait for the dnstt listener to exist first: the
            // DoH rounds raced it and failed in the same second
            // (akma log 2027-01-01), which proved nothing.
            val waitDeadline = System.currentTimeMillis() + 15_000
            while (true) {
                try {
                    java.net.Socket().use {
                        it.connect(java.net.InetSocketAddress(
                            "127.0.0.1", port), 1_000)
                    }
                    break
                } catch (_: Throwable) {
                    if (System.currentTimeMillis() > waitDeadline)
                        return false
                    Thread.sleep(500)
                }
            }
            sock.connect(java.net.InetSocketAddress(
                "127.0.0.1", port), 3_000)
            sock.soTimeout = timeoutMs
            sock.startHandshake()
            true // verified cert: definitely traffic
        } catch (e: javax.net.ssl.SSLHandshakeException) {
            // Relay answered with its self-signed cert.
            val m = (e.message ?: "").lowercase()
            "certificate" in m || "trust" in m ||
                "path" in m || "pkix" in m
        } catch (_: Throwable) {
            false
        } finally {
            try { sock?.close() } catch (_: Throwable) {}
        }
    }

    /** Start dnstt-clients for the public bridges. Resolvers are
     *  probed in parallel first (IP-literal only); Tor is started
     *  by the caller ONLY with bridge lines whose local listener
     *  really accepts. All resolvers blocked = honest failure in
     *  seconds, never a 5-minute bootstrap against dead ports. */
    fun startDnsttClients(ctx: Context, resolverChoice: String,
        log: (String) -> Unit): Result<List<String>> {
        val bin = dnsttBinary(ctx)
        if (!bin.exists() || bin.length() < 500_000) {
            return Result.failure(IllegalStateException(
                "موتور dnstt داخل این نسخه نیست (libdnstt.so)؛ " +
                "این روش در این ساخت قابل وصل‌شدن نیست."))
        }
        stopDnstt()
        val dir = File(ctx.filesDir, "tor-dnstt").apply { mkdirs() }
        val candidates = dnsttCandidates(resolverChoice)
        // Probe all resolvers in parallel against bridge 1 domain.
        val probeDomain = DNSTT_BRIDGES[0].domain
        val results = java.util.concurrent.ConcurrentHashMap<
            String, Boolean>()
        val threads = candidates.map { r ->
            Thread { results[r.name] = probeResolver(r, probeDomain) }
                .apply { isDaemon = true; start() }
        }
        val probeDeadline = System.currentTimeMillis() + 6_000
        for (t in threads) {
            val remain = probeDeadline - System.currentTimeMillis()
            if (remain > 0) t.join(remain)
        }
        val working = candidates.filter { results[it.name] == true }
        log("dnstt: تست resolverها: " + candidates.joinToString("، ") {
            "${it.name}=" + when (results[it.name]) {
                true -> "جواب داد"; false -> "بسته"
                else -> "بی‌جواب/تست‌نشدنی"
            }
        })
        // Try every answering resolver (DoH and UDP), then the
        // unprobeable DoT ones, until one really carries a
        // stream — the user never tests resolvers by hand.
        val rounds = (working + candidates.filter {
            it.dohUrl.isBlank() && it.udpAddr.isBlank()
        }).distinctBy { it.name }.take(4)
        if (rounds.isEmpty()) {
            return Result.failure(IllegalStateException(
                "همهٔ resolverهای DNSTT روی این اینترنت بسته‌اند " +
                "(DoH و UDP با آی‌پی مستقیم تست شدند و هیچ‌کدام " +
                "جواب ندادند)؛ DNSTT اینجا وصل نمی‌شود. " +
                "روش دیگری مثل WebTunnel یا Snowflake را بزن."))
        }
        for (resolver in rounds) {
            val procs = mutableListOf<Process>()
            val lines = mutableListOf<String>()
            val ports = mutableListOf<Int>()
            try {
                for ((i, b) in DNSTT_BRIDGES.withIndex()) {
                    val pub = File(dir, "bridge$i.pub")
                    pub.writeText(b.pubkey + "\n")
                    val localPort = java.net.ServerSocket(0).use {
                        it.localPort }
                    val args = mutableListOf(bin.absolutePath)
                    args += resolver.args
                    args += listOf("-pubkey-file", pub.absolutePath,
                        b.domain, "127.0.0.1:$localPort")
                    val proc = ProcessBuilder(args)
                        .directory(dir).redirectErrorStream(true)
                        .start()
                    CoreProcesses.protect(proc)
                    procs += proc; ports += localPort
                    Thread {
                        try {
                            proc.inputStream.bufferedReader()
                                .forEachLine {
                                    if (it.isNotBlank())
                                        log("dnstt: $it")
                                }
                        } catch (_: Throwable) {}
                        log("dnstt: کلاینت پل ${b.domain} " +
                            "بسته شد (کد " +
                            (try { proc.exitValue() }
                             catch (_: Throwable) { -1 }) + ")")
                    }.apply { isDaemon = true }.start()
                    lines += "127.0.0.1:$localPort ${b.fingerprint}"
                }
                // A listening local port proves NOTHING: the
                // kernel accepts into the backlog even while the
                // Noise/smux handshake with the bridge is still
                // dead (akma log 2027-01-01: "ready", then Tor
                // refused on every local port). Prove a real
                // stream per bridge: TLS handshake through the
                // tunnel to the Tor relay — the relay answers
                // with its (self-signed) certificate, so a cert
                // error here is proof traffic really flowed.
                log("dnstt: با resolver «${resolver.name}» " +
                    "جریان واقعی هر پل تست می‌شود " +
                    "(تا حدود یک دقیقه طول می‌کشد)…")
                val proven = java.util.concurrent
                    .ConcurrentHashMap<Int, Boolean>()
                val testers = ports.indices.map { idx ->
                    Thread {
                        proven[idx] = procs[idx].isAlive &&
                            testDnsttStream(ports[idx], 35_000)
                    }.apply { isDaemon = true; start() }
                }
                val testDeadline =
                    System.currentTimeMillis() + 55_000
                for (t in testers) {
                    val remain = testDeadline -
                        System.currentTimeMillis()
                    if (remain > 0) t.join(remain)
                }
                val good = ports.indices.filter {
                    proven[it] == true && procs[it].isAlive }
                log("dnstt: نتیجهٔ جریان با «${resolver.name}»: " +
                    ports.indices.joinToString("، ") {
                        DNSTT_BRIDGES[it].domain + "=" +
                            if (it in good) "ترافیک رد شد ✓"
                            else "ترافیک رد نشد"
                    })
                if (good.isNotEmpty()) {
                    // Keep only proven bridges; kill the rest so
                    // Tor never wastes minutes on dead ports.
                    ports.indices.filter { it !in good }
                        .forEach {
                            CoreProcesses.unprotect(procs[it])
                            CoreProcesses.killTree(procs[it])
                        }
                    dnsttProcesses = good.map { procs[it] }
                    log("dnstt: resolver «${resolver.name}» و " +
                        "${good.size} پل ثابت شد؛ حالا تور " +
                        "شروع می‌شود")
                    return Result.success(good.map { lines[it] })
                }
                log("dnstt: با «${resolver.name}» هیچ پلی " +
                    "ترافیک رد نکرد؛ resolver بعدی خودکار " +
                    "امتحان می‌شود")
                dnsttProcesses = procs; stopDnstt()
            } catch (e: Throwable) {
                dnsttProcesses = procs; stopDnstt()
                log("dnstt: شروع با «${resolver.name}» نشد: " +
                    "${e.message}")
            }
        }
        return Result.failure(IllegalStateException(
            "DNSTT وصل نشد: پل‌های عمومی DNSTT الان جواب " +
            "نمی‌دهند (سرورهای DNS خود پل‌ها از بیرون هم " +
            "پاسخ نمی‌دهند؛ 2027-01-01 چک شد) و هیچ " +
            "resolverی ترافیک رد نکرد. این خرابی برنامه یا " +
            "اینترنت تو نیست؛ پل‌ها خاموش‌اند. WebTunnel " +
            "را بزن که روی گوشی تو وصل شده."))
    }

    private val PT_TRANSPORTS = listOf(
        "webtunnel", "obfs4", "snowflake", "meek_lite", "conjure")

    /** Clean one pasted bridge line: strip labels/Persian text
     *  before the transport name, drop trailing junk tokens that
     *  are not key=value. Returns null when not a valid line. */
    fun sanitizeBridgeLine(raw: String): String? {
        var line = raw.trim()
            .removePrefix("Bridge ").removePrefix("bridge ")
            .trim()
        // Plain bridge (DNSTT local end): host:port FINGERPRINT
        val plain = line.split(Regex("\\s+"))
        if (plain.size >= 2 && plain[0].contains(":") &&
            plain[1].matches(Regex("^[0-9A-Fa-f]{40}$"))) {
            return plain.take(2).joinToString(" ")
        }
        val start = PT_TRANSPORTS.map { t ->
            line.indexOf("$t ") }.filter { it >= 0 }.minOrNull()
            ?: return null
        line = line.substring(start).trim()
        val tokens = line.split(Regex("\\s+"))
        if (tokens.size < 3) return null
        val transport = tokens[0]
        if (transport !in PT_TRANSPORTS) return null
        // address host:port and 40-hex fingerprint — except
        // meek_lite/snowflake default bridges, which may carry
        // no fingerprint (url=/front= start right away).
        if (!tokens[1].contains(":")) return null
        val hasFp = tokens[2].matches(Regex("^[0-9A-Fa-f]{40}$"))
        if (!hasFp && transport !in listOf("meek_lite", "snowflake"))
            return null
        val args = tokens.drop(if (hasFp) 3 else 2).filter {
            it.matches(Regex("^[A-Za-z0-9_\\-]+=.+")) }
        if (transport == "webtunnel" &&
            args.none { it.startsWith("url=https://") }) return null
        if (transport == "obfs4" &&
            args.none { it.startsWith("cert=") }) return null
        return ((if (hasFp) listOf(transport, tokens[1], tokens[2])
            else listOf(transport, tokens[1])) + args)
            .joinToString(" ")
    }

    fun sanitizeBridgeLines(lines: List<String>,
        onlyTransport: String = ""): List<String> =
        lines.mapNotNull { sanitizeBridgeLine(it) }
            .filter { onlyTransport.isBlank() ||
                it.startsWith("$onlyTransport ") }
            .distinct()

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libtor.so")

    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000

    override fun isRunning(): Boolean = process?.isAlive == true

    /** Stop tor only, keeping dnstt clients (they are started
     *  BEFORE tor and tor connects through them). */
    private fun stopTorOnly() {
        bootstrapped = false
        val p = process ?: return
        // v6.11.1: classic tor must never outlive its own connect —
        // a surviving tor (plus its lyrebird helper) starves every
        // other protocol. Unprotect first so the orphan sweep in
        // Engines.stopAll can reap it even if killTree struggles.
        CoreProcesses.unprotect(p)
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    override fun stop() {
        stopTorOnly()
        stopDnstt()
    }

    /** Copy the bundled geoip databases next to the torrc once
     *  (country codes in ExitNodes need them; without geoip tor
     *  cannot resolve {de} to real exits). */
    private fun ensureGeoip(ctx: Context, dir: File): Pair<File, File> {
        val out = mutableListOf<File>()
        for ((asset, name) in listOf(
            "tor-geoip" to "geoip", "tor-geoip6" to "geoip6")) {
            val dest = File(dir, name)
            val assetSize = try {
                ctx.assets.openFd(asset).use { it.length }
            } catch (_: Throwable) { -1L }
            if (!dest.exists() || (assetSize > 0 &&
                    dest.length() != assetSize)) {
                ctx.assets.open(asset).use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
            }
            out += dest
        }
        return out[0] to out[1]
    }

    suspend fun start(
        ctx: Context, port: Int, country: String,
        bridgeLines: List<String> = emptyList(),
        upstreamSocksPort: Int = 0,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 180_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ تور کلاسیک داخل برنامه نیست (libtor.so در این نسخه " +
                    "نیست)؛ کشور خروج تور انتخاب‌پذیر نیست و اتصال جعلی " +
                    "ساخته نمی‌شود."))
        }
        val cc = country.trim().lowercase()
        if (cc.isNotBlank() && cc.uppercase() !in Catalog.torExitRegions) {
            return@withContext Result.failure(IllegalStateException(
                "کشور ${cc.uppercase()} خروجی واقعی تور ندارد و وعده " +
                    "داده نمی‌شود؛ کشور دیگری از لیست تور انتخاب کن."))
        }
        // ROOT CAUSE of akma's 2027-01-01 DNSTT log: this used
        // to call stop(), which also killed the dnstt clients
        // started seconds earlier — Tor then hit refused local
        // ports for minutes. Plain bridge lines ARE the dnstt
        // local ends: keep those clients alive.
        val earlyBridges = sanitizeBridgeLines(bridgeLines)
        stopTorOnly()
        if (earlyBridges.isEmpty() ||
            earlyBridges.any { !it.first().isDigit() }) {
            stopDnstt()
        }
        bootstrapped = false
        lastBootstrapPct = 0
        synchronized(warnGate) { warnGate.clear() }
        frontFailures = 0
        val dir = File(ctx.filesDir, "tor-classic").apply { mkdirs() }
        val dataDir = File(dir, "data").apply { mkdirs() }
        val (geoip, geoip6) = try {
            ensureGeoip(ctx, dir)
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "فایل کشورهای تور کپی نشد (${t.message})؛ انتخاب کشور " +
                    "تور بدون آن ممکن نیست."))
        }
        val bridges = sanitizeBridgeLines(bridgeLines)
        if (bridgeLines.any { it.isNotBlank() } && bridges.isEmpty()) {
            return@withContext Result.failure(IllegalStateException(
                "خط پل درست نیست؛ خط کامل پل را بدون متن اضافه " +
                "بچسبان (مثلاً با webtunnel یا obfs4 شروع شود و " +
                "url= یا cert= داشته باشد)."))
        }
        val torrc = buildString {
            appendLine("DataDirectory ${dataDir.absolutePath}")
            appendLine("SocksPort 127.0.0.1:$port")
            // Control port (cookie auth, localhost only) so a
            // dead exit circuit can be replaced (NEWNYM)
            // instead of wasting identical proof rounds.
            appendLine("ControlPort 127.0.0.1:${port + 1}")
            appendLine("CookieAuthentication 1")
            appendLine("ClientOnly 1")
            appendLine("Log notice stdout")
            appendLine("GeoIPFile ${geoip.absolutePath}")
            appendLine("GeoIPv6File ${geoip6.absolutePath}")
            if (cc.isNotBlank()) {
                // Real exit-country restriction: only exits in this
                // country, strictly — no silent fallback elsewhere.
                appendLine("ExitNodes {$cc}")
                appendLine("StrictNodes 1")
            }
            if (upstreamSocksPort > 0) {
                appendLine("Socks5Proxy 127.0.0.1:$upstreamSocksPort")
            }
            if (bridges.isNotEmpty()) {
                appendLine("UseBridges 1")
                // REGRESSION GUARD (akma 2027-01-02): the new
                // DNS-patched lyrebird2 broke proven WebTunnel
                // (tls verify unknown authority, CurvePreferences
                // unsupported; it connected in 42+48 on the old
                // helper). WebTunnel/obfs4/snowflake use the
                // previous proven liblyrebird.so EXACTLY; the
                // new engine serves meek_lite only.
                val provenPt = File(ctx.applicationInfo
                    .nativeLibraryDir, "liblyrebird.so")
                val meekPt2 = File(ctx.applicationInfo
                    .nativeLibraryDir, "liblyrebird2.so")
                val meekPt = if (meekPt2.exists() &&
                    meekPt2.length() > 500_000) meekPt2 else provenPt
                if (bridges.any {
                        it.startsWith("obfs4 ") ||
                        it.startsWith("webtunnel ") ||
                        it.startsWith("snowflake ") })
                    appendLine("ClientTransportPlugin " +
                        "obfs4,snowflake,webtunnel exec " +
                        provenPt.absolutePath)
                if (bridges.any { it.startsWith("meek_lite ") })
                    appendLine("ClientTransportPlugin " +
                        "meek_lite exec " + meekPt.absolutePath)
                if (bridges.any { it.startsWith("conjure ") }) {
                    val cj = File(ctx.applicationInfo
                        .nativeLibraryDir, "libconjure.so")
                    appendLine("ClientTransportPlugin conjure exec " +
                        cj.absolutePath + " -log " +
                        File(dir, "conjure.log").absolutePath)
                }
                bridges.forEach { appendLine("Bridge $it") }
            }
        }
        lastTorPort = port
        controlPort = port + 1
        dataDirPath = dataDir.absolutePath
        val torrcFile = File(dir, "torrc")
        torrcFile.writeText(torrc)
        LogStore.net("تور کلاسیک: کشور خروج=" +
            (cc.uppercase().ifBlank { "خودکار" }) +
            (if (upstreamSocksPort > 0)
                " از داخل حامل وارپ (پورت $upstreamSocksPort)" else "") +
            (if (bridges.isNotEmpty())
                " با ${bridges.size} خط پل (انتقال: " +
                    bridges.groupingBy {
                        it.substringBefore(' ')
                    }.eachCount().entries.joinToString("، ") {
                        "${it.key} ×${it.value}"
                    } + "؛ lyrebird همان انتقال را ثبت کرد)"
                else "") +
            " · ExitNodes واقعی + StrictNodes")
        try {
            val pb = ProcessBuilder(
                listOf(binary(ctx).absolutePath, "-f",
                    torrcFile.absolutePath))
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            // Go PTs (conjure/lyrebird) must use the pure Go
            // resolver patched at build time, never Android's
            // refused system DNS ([::1]:53, akma logs).
            pb.environment()["GODEBUG"] = "netdns=go"
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val pct = Regex("""Bootstrapped (\d+)%""")
                            .find(line)?.groupValues?.get(1)?.toIntOrNull()
                        if (pct != null) {
                            lastBootstrapPct = pct
                            if (pct >= 100) bootstrapped = true
                            LogStore.net("تور: آماده‌سازی $pct٪")
                        } else if ((line.contains("502") ||
                            line.contains("abort", true)) &&
                            (line.contains("meek", true) ||
                                line.contains("front", true) ||
                                line.contains("lyrebird", true) ||
                                line.contains("cdn", true) ||
                                line.contains("azure", true))) {
                            // meek front dying repeatedly
                            // (akma log 2027-01-01: cdn77 front
                            // 502, azure front abort, stuck 10%
                            // for 3 minutes).
                            frontFailures++
                            if (frontFailures <= 3)
                                LogStore.net(
                                    "تور: ${line.take(300)}")
                        } else if (line.contains("conjure", true) ||
                            line.contains("transport", true) &&
                            line.contains("plugin", true)) {
                            // PT registration/stage lines must be
                            // visible, not silent stuck bootstrap.
                            LogStore.net("تور: ${line.take(300)}")
                        } else if (line.contains("[warn]", true) ||
                            line.contains("[err]", true)) {
                            // Dedupe floods (socks5 parsing /
                            // private-address rejects came dozens
                            // per second): first of each kind,
                            // then a count summary every minute.
                            val kind = when {
                                "socks5: parsing failed" in line ->
                                    "socks-parse"
                                "Connection refused" in line ||
                                    "CONNECTREFUSED" in line ->
                                    "connect-refused"
                                "private" in line.lowercase() ->
                                    "private-addr"
                                "connections have failed" in line ||
                                    "died in state" in line ->
                                    "conn-failed"
                                else -> line.take(60)
                            }
                            val nowMs = System.currentTimeMillis()
                            synchronized(warnGate) {
                                val (lastAt, count) =
                                    warnGate[kind] ?: (0L to 0)
                                when {
                                    count == 0 -> {
                                        warnGate[kind] = nowMs to 1
                                        LogStore.error("NET",
                                            "تور: ${line.take(300)}")
                                    }
                                    nowMs - lastAt >= 60_000 -> {
                                        warnGate[kind] = nowMs to 1
                                        LogStore.error("NET",
                                            "تور: همان هشدار " +
                                                "($kind) در یک دقیقهٔ " +
                                                "گذشته $count بار " +
                                                "تکرار شد؛ خلاصه شد " +
                                                "تا لاگ پر نشود")
                                    }
                                    else -> warnGate[kind] =
                                        lastAt to count + 1
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true }.start()
            if (bridges.any { it.startsWith("conjure ") }) {
                // Conjure client writes its own log (registration,
                // station, phantom) — surface it live so the
                // failure stage is visible instead of silent 10%.
                val clog = File(dir, "conjure.log")
                // Only THIS run's log: old runs replayed huge
                // stale conjure logs at start (akma 2027-01-01).
                try { if (clog.exists()) clog.writeText("") }
                catch (_: Throwable) {}
                val conjureKinds = mutableMapOf<String, Int>()
                Thread {
                    var pos = 0L
                    try {
                        while (p.isAlive) {
                            if (clog.exists() &&
                                clog.length() > pos) {
                                val raf = java.io.RandomAccessFile(
                                    clog, "r")
                                raf.seek(pos)
                                var l = raf.readLine()
                                while (l != null) {
                                    if (l.isNotBlank()) {
                                        // Dedupe registration
                                        // flood: same failure
                                        // kind summarized.
                                        val kind = when {
                                            "registration" in
                                                l.lowercase() &&
                                                ("fail" in
                                                    l.lowercase() ||
                                                    "error" in
                                                        l.lowercase())
                                                -> "reg-fail"
                                            "lookup" in
                                                l.lowercase() ||
                                                "no such host" in
                                                    l.lowercase()
                                                -> "dns-fail"
                                            else -> ""
                                        }
                                        if (kind.isEmpty()) {
                                            LogStore.net("conjure: " +
                                                l.take(300))
                                        } else {
                                            val n = (conjureKinds[
                                                kind] ?: 0) + 1
                                            conjureKinds[kind] = n
                                            if (n <= 2)
                                                LogStore.net(
                                                    "conjure: " +
                                                        l.take(300))
                                            else if (n % 10 == 0)
                                                LogStore.net(
                                                    "conjure: همان " +
                                                        "خطای $kind " +
                                                        "$n بار " +
                                                        "تکرار شد؛ " +
                                                        "خلاصه شد")
                                        }
                                    }
                                    l = raf.readLine()
                                }
                                pos = raf.filePointer
                                raf.close()
                            }
                            Thread.sleep(1_500)
                        }
                    } catch (_: Throwable) {}
                }.apply { isDaemon = true }.start()
                LogStore.net("تور + Conjure (آزمایشی): موتور جدا " +
                    "libconjure ثبت می‌شود (lyrebird نیست)؛ " +
                    "ثبت‌نام Conjure از راه front انجام می‌شود " +
                    "و مرحله‌اش در لاگ می‌آید. ظرفیت این شبکه " +
                    "کم است و ممکن است روی این اینترنت وصل نشود.")
            }
            val deadline = System.currentTimeMillis() + deadlineMs
            val plainBridges = bridges.isNotEmpty() &&
                bridges.all { it.first().isDigit() }
            val startAt = System.currentTimeMillis()
            while (System.currentTimeMillis() < deadline) {
                // DNSTT local ends: if bootstrap is still under
                // 10% after 90s the DNS tunnel is not carrying
                // Tor — fail honestly instead of 5 stuck minutes.
                // A working-but-slow DNSTT passes 10% and keeps
                // its full long budget.
                val conjureBridges = bridges.any {
                    it.startsWith("conjure ") }
                val meekBridges = bridges.any {
                    it.startsWith("meek_lite ") }
                if (meekBridges && lastBootstrapPct <= 10 &&
                    ((frontFailures >= 4 &&
                        System.currentTimeMillis() - startAt >
                            60_000) ||
                        System.currentTimeMillis() - startAt >
                            120_000)) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "تور + meek جلو نرفت (آماده‌سازی در " +
                                "$lastBootstrapPct٪ ماند)؛ " +
                                "جبهه‌های meek (CDN77 و Azure) " +
                                "روی این اینترنت جواب ندادند " +
                                "(502/abort). پل‌های پیش‌فرض " +
                                "رسمی مرورگر تور امتحان شدند. " +
                                "راه دستی: @GetBridgesBot در " +
                                "تلگرام /meek بگیر و در تنظیمات " +
                                "همین کارت بچسبان، یا WebTunnel " +
                                "را بزن."))
                }
                if ((plainBridges || conjureBridges) &&
                    lastBootstrapPct <= 10 &&
                    System.currentTimeMillis() - startAt >
                        if (conjureBridges) 150_000 else 90_000) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            if (conjureBridges)
                                "Conjure (آزمایشی) جلو نرفت " +
                                    "(آماده‌سازی در " +
                                    "$lastBootstrapPct٪ ماند)؛ " +
                                    "ثبت‌نام/ایستگاه Conjure روی " +
                                    "این اینترنت جواب نداد یا " +
                                    "ظرفیتش پر است. این روش هنوز " +
                                    "آزمایشی است؛ WebTunnel یا " +
                                    "Snowflake را بزن."
                            else
                                "تور از راه DNSTT جلو نرفت " +
                                    "(آماده‌سازی در " +
                                    "$lastBootstrapPct٪ ماند)؛ " +
                                    "تونل DNS روی این اینترنت " +
                                    "ترافیک تور را رد نمی‌کند."))
                }
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    if (process === p) process = null
                    return@withContext Result.failure(
                        IllegalStateException(
                            "هستهٔ تور متوقف شد (کد ${p.exitValue()}). " +
                                "لاگ را ببین."))
                }
                if (bootstrapped && Aether.socksReady(port, 800)) {
                    LogStore.net("تور آماده شد؛ خروجی فقط از کشور " +
                        "${cc.uppercase().ifBlank { "خودکار" }} " +
                        "(اثبات با آی‌پی واقعی بعد از این)")
                    return@withContext Result.success(Unit)
                }
                delay(500)
            }
            stop()
            Result.failure(IllegalStateException(
                "تور در ${fmtMinSec(deadlineMs / 1000)} آماده نشد " +
                    "(آماده‌سازی تا $lastBootstrapPct٪ رسید)" +
                    (if (cc.isNotBlank())
                        "؛ شاید الان خروجی سالمی در کشور " +
                            "${cc.uppercase()} نیست یا تور روی این " +
                            "اینترنت بسته است. کشور دیگری را امتحان کن " +
                            "یا کشور را «خودکار» بگذار."
                    else "؛ تور روی این اینترنت بسته است یا پل لازم دارد.")))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ تور خطای داخلی داد " +
                    "(${t.javaClass.simpleName}: ${t.message})"))
        }
    }

    /** Ask Tor for fresh circuits (SIGNAL NEWNYM) via the
     *  cookie-authenticated control port. True when Tor
     *  accepted; caller waits a few seconds for new circuits. */
    fun newIdentity(log: (String) -> Unit): Boolean = try {
        val cookie = File(dataDirPath, "control_auth_cookie")
            .readBytes()
        java.net.Socket().use { sock ->
            sock.connect(java.net.InetSocketAddress(
                "127.0.0.1", controlPort), 3_000)
            sock.soTimeout = 5_000
            val hex = cookie.joinToString("") {
                "%02x".format(it) }
            val out = sock.getOutputStream()
            out.write(("AUTHENTICATE $hex\r\n" +
                "SIGNAL NEWNYM\r\nQUIT\r\n")
                .toByteArray(Charsets.US_ASCII))
            out.flush()
            val resp = sock.getInputStream()
                .bufferedReader().readText()
            val ok = resp.contains("250 OK")
            log("تور: مدار تازه خواسته شد (NEWNYM)" +
                if (ok) " و تور قبول کرد؛ چند ثانیه صبر " +
                    "می‌شود تا مدار جدید ساخته شود"
                else " ولی تور قبول نکرد")
            ok
        }
    } catch (t: Throwable) {
        log("تور: مدار تازه نشد (${t.message})")
        false
    }
}

