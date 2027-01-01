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

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libtor.so")

    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000

    override fun isRunning(): Boolean = process?.isAlive == true

    override fun stop() {
        bootstrapped = false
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
        val bridges = bridgeLines.map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.removePrefix("Bridge ").removePrefix("bridge ") }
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
                val pt = File(ctx.applicationInfo.nativeLibraryDir,
                    "liblyrebird.so")
                appendLine("UseBridges 1")
                appendLine("ClientTransportPlugin " +
                    "meek_lite,obfs4,snowflake,webtunnel exec " +
                    pt.absolutePath)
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
                " با ${bridges.size} خط پل" else "") +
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
                            LogStore.error("NET",
                                "تور: ${line.take(300)}")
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
