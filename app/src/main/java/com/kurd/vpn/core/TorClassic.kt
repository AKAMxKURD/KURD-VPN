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
        "google" to "Google DoH (dns.google)",
        "cloudflare" to "Cloudflare DoH (1.1.1.1)",
        "quad9" to "Quad9 DoH (9.9.9.9)",
        "dot_google" to "Google DoT (dns.google:853)",
        "dot_cloudflare" to "Cloudflare DoT (1.1.1.1:853)",
        "udp_google" to "UDP 8.8.8.8",
        "udp_cloudflare" to "UDP 1.1.1.1",
    )

    private fun dnsttResolverArgs(choice: String): List<String> =
        when (choice) {
            "cloudflare" -> listOf("-doh",
                "https://cloudflare-dns.com/dns-query")
            "quad9" -> listOf("-doh", "https://dns.quad9.net/dns-query")
            "dot_google" -> listOf("-dot", "dns.google:853")
            "dot_cloudflare" -> listOf("-dot", "1.1.1.1:853")
            "udp_google" -> listOf("-udp", "8.8.8.8:53")
            "udp_cloudflare" -> listOf("-udp", "1.1.1.1:53")
            else -> listOf("-doh", "https://dns.google/dns-query")
        }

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

    /** Start one dnstt-client per public bridge; returns classic
     *  Tor bridge lines pointing at the local ends. Honest failure
     *  when the engine binary is missing or dies at startup. */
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
        val procs = mutableListOf<Process>()
        val lines = mutableListOf<String>()
        try {
            for ((i, b) in DNSTT_BRIDGES.withIndex()) {
                val pub = File(dir, "bridge$i.pub")
                pub.writeText(b.pubkey + "\n")
                val localPort = java.net.ServerSocket(0).use {
                    it.localPort }
                val args = mutableListOf(bin.absolutePath)
                args += dnsttResolverArgs(resolverChoice)
                args += listOf("-pubkey-file", pub.absolutePath,
                    b.domain, "127.0.0.1:$localPort")
                val proc = ProcessBuilder(args)
                    .directory(dir).redirectErrorStream(true).start()
                CoreProcesses.protect(proc)
                procs += proc
                Thread {
                    try {
                        proc.inputStream.bufferedReader().forEachLine {
                            if (it.isNotBlank()) log("dnstt: $it")
                        }
                    } catch (_: Throwable) {}
                }.apply { isDaemon = true }.start()
                lines += "127.0.0.1:$localPort ${b.fingerprint}"
                log("dnstt: پل ${b.domain} با resolver " +
                    "$resolverChoice روی درگاه محلی $localPort")
            }
            Thread.sleep(800)
            val alive = procs.count { it.isAlive }
            if (alive == 0) {
                dnsttProcesses = procs
                stopDnstt()
                return Result.failure(IllegalStateException(
                    "موتور dnstt همان اول بسته شد؛ resolver انتخابی " +
                    "($resolverChoice) شاید بسته است. در تنظیمات " +
                    "همین کارت resolver دیگری انتخاب کن."))
            }
            dnsttProcesses = procs
            return Result.success(lines)
        } catch (e: Throwable) {
            dnsttProcesses = procs
            stopDnstt()
            return Result.failure(IllegalStateException(
                "شروع dnstt نشد: ${e.message}"))
        }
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
        // address host:port and 40-hex fingerprint
        if (!tokens[1].contains(":")) return null
        if (!tokens[2].matches(Regex("^[0-9A-Fa-f]{40}$")))
            return null
        val args = tokens.drop(3).filter {
            it.matches(Regex("^[A-Za-z0-9_\\-]+=.+")) }
        if (transport == "webtunnel" &&
            args.none { it.startsWith("url=https://") }) return null
        if (transport == "obfs4" &&
            args.none { it.startsWith("cert=") }) return null
        return (listOf(transport, tokens[1], tokens[2]) + args)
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

    override fun stop() {
        bootstrapped = false
        stopDnstt()
        val p = process ?: return
        // v6.11.1: classic tor must never outlive its own connect —
        // a surviving tor (plus its lyrebird helper) starves every
        // other protocol. Unprotect first so the orphan sweep in
        // Engines.stopAll can reap it even if killTree struggles.
        CoreProcesses.unprotect(p)
        if (CoreProcesses.killTree(p) && process === p) process = null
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
        stop()
        bootstrapped = false
        lastBootstrapPct = 0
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
            appendLine("ControlPort 0")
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
                if (bridges.any { !it.startsWith("conjure ") }) {
                    val pt = File(ctx.applicationInfo
                        .nativeLibraryDir, "liblyrebird.so")
                    appendLine("ClientTransportPlugin " +
                        "meek_lite,obfs4,snowflake,webtunnel exec " +
                        pt.absolutePath)
                }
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
                        } else if (line.contains("[warn]", true) ||
                            line.contains("[err]", true)) {
                            // Dedupe floods (socks5 parsing /
                            // private-address rejects came dozens
                            // per second): first of each kind,
                            // then a count summary every minute.
                            val kind = when {
                                "socks5: parsing failed" in line ->
                                    "socks-parse"
                                "private" in line.lowercase() ->
                                    "private-addr"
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
            val deadline = System.currentTimeMillis() + deadlineMs
            while (System.currentTimeMillis() < deadline) {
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
}
