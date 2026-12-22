package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Runs the real aether core (CluvexStudio/Aether, AGPL-3.0, pinned v2.5.0)
 * as a child process. The binary ships inside the APK as libaether.so
 * (downloaded at build time by Gradle from the official GitHub release) so
 * Android allows executing it from nativeLibraryDir. It exposes a local
 * SOCKS5 proxy; the VpnService TUN is bridged to it by hev-socks5-tunnel.
 *
 * v3 argument fixes (official documented flag form):
 *  - protocol is --masque/--wg/--gool/--mim and IP version is -4/-6
 *    (v2 sent --protocol/--ip, which the pinned core does not accept here)
 *  - no --exit-loc for WARP hops: the WARP exit country is not the user's
 *    to choose and forcing it wedged connections; country is only sent as
 *    --psiphon-region for Psiphon. The old "!IR" default is gone.
 *  - --no-quick-reconnect always (quick-reconnect hung reconnects)
 *  - Tor: --tor-bind on the main port and --bind on port+1, so hev really
 *    talks to Tor's SOCKS; Psiphon: explicit --psiphon-bind on the main port
 *  - --fragment only together with --h2; scan/ip values whitelisted
 *  - stdin of every child process is /dev/null (no interactive prompts)
 */
object Aether {
    @Volatile private var process: Process? = null
    @Volatile var lastCommand: String = ""
        private set

    fun binary(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libaether.so")
    fun isInstalled(ctx: Context): Boolean = binary(ctx).exists() && binary(ctx).length() > 100_000

    private fun workDir(ctx: Context): File {
        val dir = File(ctx.filesDir, "aether").apply { mkdirs() }
        // aether looks for its pt/ helpers (Psiphon client, Tor transports) beside the binary.
        // They ship as lib*.so in nativeLibraryDir; link them into <workdir>/pt.
        try {
            val pt = File(dir, "pt").apply { mkdirs() }
            File(ctx.applicationInfo.nativeLibraryDir).listFiles()
                ?.filter { it.name.startsWith("libpt_") && it.name.endsWith(".so") }
                ?.forEach { lib ->
                    val name = lib.name.removePrefix("libpt_").removeSuffix(".so")
                    val link = File(pt, name)
                    val stale = try {
                        java.nio.file.Files.isSymbolicLink(link.toPath()) &&
                            java.nio.file.Files.readSymbolicLink(link.toPath()) != lib.toPath()
                    } catch (_: Exception) { false }
                    if (stale) link.delete()
                    if (!link.exists()) {
                        try { java.nio.file.Files.createSymbolicLink(link.toPath(), lib.toPath()) }
                        catch (_: Exception) { lib.copyTo(link, overwrite = true); link.setExecutable(true) }
                    }
                }
        } catch (e: Exception) { LogStore.error("NET", "pt link: ${e.message}") }
        return dir
    }

    private fun hostLike(v: String): Boolean =
        v.matches(Regex("""^[A-Za-z0-9._\-]{1,253}$"""))

    /** API/obfuscation flags shared by connect, manual scan and --register. */
    private fun apiArgs(): List<String> {
        val args = mutableListOf<String>()
        val apiAddress = Prefs.str("aether_api_address", "").trim()
        if (apiAddress.isNotEmpty() && hostLike(apiAddress)) {
            args += listOf("--api-address", apiAddress)
        }
        val apiSni = Prefs.str("aether_api_sni", "").trim()
        if (apiSni.isNotEmpty() && hostLike(apiSni)) args += listOf("--api-sni", apiSni)
        val apiHost = Prefs.str("aether_api_host", "api.devices.cloudflare.com")
            .trim().ifBlank { "api.devices.cloudflare.com" }
        if (hostLike(apiHost)) args += listOf("--api-host", apiHost)
        if (Prefs.bool("aether_ech", false)) args += "--ech"
        return args
    }

    /**
     * Build the real aether command line from current settings.
     * [country] is only used as Psiphon region; WARP hops get no --exit-loc.
     */
    fun buildArgs(
        ctx: Context, method: Method, country: String, port: Int,
        aiMode: Boolean = false, gameMode: Boolean = false,
    ): List<String> {
        val args = mutableListOf(binary(ctx).absolutePath)
        val bindHost = if (Prefs.lanShare) "0.0.0.0" else "127.0.0.1"
        val protocol = when (method.protocol) {
            "masque", "wg", "gool", "mim" -> method.protocol
            else -> "masque"
        }
        args += "--$protocol"
        val scan = when {
            gameMode -> "turbo"
            Prefs.scanMode in listOf("balanced", "turbo") -> Prefs.scanMode
            else -> "balanced"
        }
        args += listOf("--scan", scan)
        args += if (Prefs.str("ip_version", "v4") == "v6") "-6" else "-4"
        args += "--no-quick-reconnect"
        val noize = Prefs.str("aether_noize", "auto")
        if (noize in listOf("firewall", "gfw")) args += listOf("--noize", noize)
        if (protocol in listOf("masque", "mim", "gool")) {
            if (Prefs.bool("masque_h2", false)) {
                args += "--h2"
                // --fragment is only valid on the HTTP/2 carrier.
                if (Prefs.bool("fragment_hello", false)) args += "--fragment"
            }
        }
        when {
            method.tor -> {
                // hev must reach Tor's SOCKS on the main port; the WARP hop
                // listener moves to port+1 so the two never collide.
                args += "--tor"
                args += listOf("--tor-bind", "127.0.0.1:$port")
                args += listOf("--bind", "$bindHost:${port + 1}")
                if (method.psiphon) {
                    args += "--psiphon"
                    args += listOf("--psiphon-bind", "127.0.0.1:${port + 2}")
                }
            }
            method.psiphon -> {
                args += "--psiphon"
                args += listOf("--psiphon-bind", "$bindHost:$port")
                args += listOf("--bind", "$bindHost:$port")
                val region = if (aiMode) "US" else country.uppercase()
                if (region.matches(Regex("^[A-Z]{2}$"))) {
                    args += listOf("--psiphon-region", region)
                }
                val transport = Prefs.str("psiphon_transport", "auto")
                if (transport in listOf("cdn", "direct")) {
                    args += listOf("--psiphon-mode", transport)
                }
            }
            else -> args += listOf("--bind", "$bindHost:$port")
        }
        val peer = Prefs.str("aether_peer", "").trim()
        if (peer.isNotEmpty()) {
            if (peer.matches(Regex("""^[A-Za-z0-9.\-:\[\]]{3,80}$"""))) {
                args += listOf("--peer", peer)
            } else {
                LogStore.error("NET", "نشانی سرور (peer) درست نیست و فرستاده نشد: $peer")
            }
        }
        args += apiArgs()
        return args
    }

    /** Manual PattNG-style config (Settings > Aether) as a Method + args. */
    fun manualMethod(): Method {
        val proto = when (Prefs.str("aether_manual_proto", "masque")) {
            "wg", "gool", "mim" -> Prefs.str("aether_manual_proto", "masque")
            else -> "masque"
        }
        return Method(
            "manual", "Aether دستی", proto,
            psiphon = Prefs.bool("aether_manual_psiphon", false),
            tor = Prefs.bool("aether_manual_tor", false),
        )
    }

    fun manualArgs(ctx: Context): List<String> =
        buildArgs(ctx, manualMethod(), Prefs.country, Prefs.localPort)

    fun displayCommand(ctx: Context, args: List<String>): String =
        args.joinToString(" ").replace(binary(ctx).absolutePath, "aether")

    /** --register argument for each WARP-keys choice in the manual screen. */
    fun registerArgs(choice: String): List<String> {
        val value = when (choice) {
            "wg", "masque", "mim", "gool" -> choice
            "wiw" -> "gool-classic" // WARP-in-WARP (classic WireGuard hops)
            else -> "all"
        }
        val args = mutableListOf("--register", value)
        args += apiArgs()
        // --fragment also splits the WARP API ClientHello (core >= 2.4).
        if (Prefs.bool("fragment_hello", false)) args += "--fragment"
        return args
    }

    private fun spawn(ctx: Context, args: List<String>): Process {
        val pb = ProcessBuilder(args)
            .directory(workDir(ctx))
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
        pb.environment()["HOME"] = workDir(ctx).absolutePath
        return pb.start()
    }

    private fun pumpLog(p: Process) {
        Thread {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    val lvl = if (line.contains("error", true) ||
                        line.contains("fail", true)) "error" else "info"
                    LogStore.add("NET", line, lvl)
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true }.start()
    }

    suspend fun start(
        ctx: Context, method: Method, country: String, port: Int,
        aiMode: Boolean = false, gameMode: Boolean = false,
        cancelled: () -> Boolean = { false },
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ aether داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        val args = buildArgs(ctx, method, country, port, aiMode, gameMode)
        lastCommand = displayCommand(ctx, args)
        LogStore.net("شروع هستهٔ aether: $lastCommand")
        try {
            val p = spawn(ctx, args)
            process = p
            pumpLog(p)
            // Wait until the SOCKS5 port answers (scan + handshake can take a while).
            val deadline = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ aether متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
                }
                if (socksReady(port)) {
                    LogStore.net("SOCKS آماده شد روی پورت $port")
                    return@withContext Result.success(Unit)
                }
                delay(1000)
            }
            stop()
            Result.failure(IllegalStateException("هسته در ۳ دقیقه وصل نشد. روش یا شبکه را عوض کن."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Synchronous stop: destroy, wait, force-kill, wait. Call off the UI thread. */
    fun stop() {
        val p = process ?: return
        process = null
        try { p.destroy() } catch (_: Exception) {}
        try {
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(2, TimeUnit.SECONDS)
            }
        } catch (_: Exception) {}
    }

    fun isRunning(): Boolean = process?.isAlive == true

    fun socksReady(port: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 800)
            s.soTimeout = 800
            // SOCKS5 greeting: ver=5, 1 method, no-auth
            s.getOutputStream().write(byteArrayOf(5, 1, 0)); s.getOutputStream().flush()
            val r = ByteArray(2)
            var n = 0
            while (n < 2) {
                val read = s.getInputStream().read(r, n, 2 - n)
                if (read < 0) break
                n += read
            }
            n == 2 && r[0].toInt() == 5 && r[1].toInt() == 0
        }
    } catch (_: Exception) { false }

    /** One-shot aether run (register keys) with output streamed to the log. */
    suspend fun oneShot(
        ctx: Context, extraArgs: List<String>, timeoutMs: Long = 180_000,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(
                IllegalStateException("هستهٔ aether داخل برنامه نیست"))
        }
        val args = listOf(binary(ctx).absolutePath) + extraArgs
        lastCommand = displayCommand(ctx, args)
        LogStore.net("aether: $lastCommand")
        try {
            val p = spawn(ctx, args)
            val out = StringBuilder()
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine {
                        LogStore.net(it); synchronized(out) { out.appendLine(it) }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly()
                return@withContext Result.failure(IllegalStateException("زمان تمام شد"))
            }
            reader.join(2000)
            if (p.exitValue() == 0) Result.success(out.toString())
            else Result.failure(IllegalStateException("aether با کد ${p.exitValue()} تمام شد"))
        } catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Manual "scan server": start the core with the manual args, wait until
     * its SOCKS answers (proof a server was found), then stop it cleanly.
     */
    suspend fun scanOnce(ctx: Context, timeoutMs: Long = 90_000): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!isInstalled(ctx)) {
                return@withContext Result.failure(
                    IllegalStateException("هستهٔ aether داخل برنامه نیست"))
            }
            if (isRunning()) {
                return@withContext Result.failure(IllegalStateException(
                    "اول اتصال فعلی را قطع کن، بعد اسکن بزن."))
            }
            val args = manualArgs(ctx)
            lastCommand = displayCommand(ctx, args)
            LogStore.net("اسکن سرور aether: $lastCommand")
            try {
                val p = spawn(ctx, args)
                pumpLog(p)
                val deadline = System.currentTimeMillis() + timeoutMs
                var result: Result<Unit> =
                    Result.failure(IllegalStateException("سروری پیدا نشد (زمان اسکن تمام شد)."))
                while (System.currentTimeMillis() < deadline) {
                    if (!p.isAlive) {
                        result = Result.failure(IllegalStateException(
                            "هسته هنگام اسکن متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
                        break
                    }
                    if (socksReady(Prefs.localPort)) {
                        LogStore.net("اسکن موفق: سرور پیدا شد و SOCKS جواب داد ✅")
                        result = Result.success(Unit)
                        break
                    }
                    delay(1000)
                }
                try { p.destroy() } catch (_: Exception) {}
                try {
                    if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
                } catch (_: Exception) {}
                result
            } catch (e: Exception) { Result.failure(e) }
        }
}

object NetTools {
    /** Real delay test through the local SOCKS5 proxy. Returns ms or -1. */
    suspend fun pingThroughSocks(port: Int, url: String = "https://www.gstatic.com/generate_204"): Long =
        withContext(Dispatchers.IO) {
            try {
                val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
                val t0 = System.currentTimeMillis()
                val conn = URL(url).openConnection(proxy) as HttpsURLConnection
                conn.connectTimeout = 10000; conn.readTimeout = 10000
                conn.requestMethod = "HEAD"; conn.instanceFollowRedirects = false
                conn.connect(); conn.responseCode; conn.disconnect()
                System.currentTimeMillis() - t0
            } catch (_: Exception) { -1L }
        }

    /** Exit IP + country through the tunnel (real check, no fake values). */
    suspend fun exitInfo(port: Int): String = withContext(Dispatchers.IO) {
        try {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
            val conn = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection(proxy) as HttpsURLConnection
            conn.connectTimeout = 10000; conn.readTimeout = 10000
            val body = conn.inputStream.bufferedReader().readText(); conn.disconnect()
            val ip = body.lineSequence().firstOrNull { it.startsWith("ip=") }?.substringAfter("=") ?: ""
            val loc = body.lineSequence().firstOrNull { it.startsWith("loc=") }?.substringAfter("=") ?: ""
            if (ip.isBlank()) "" else "$ip · $loc"
        } catch (_: Exception) { "" }
    }

    suspend fun dnsTest(server: String): Long = withContext(Dispatchers.IO) {
        try {
            val t0 = System.currentTimeMillis()
            java.net.DatagramSocket().use { s ->
                s.soTimeout = 4000
                // minimal DNS query for example.com A
                val q = byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0,
                    7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
                    'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
                    3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0, 0, 1, 0, 1)
                s.send(java.net.DatagramPacket(q, q.size, InetSocketAddress(server, 53)))
                val buf = ByteArray(512); s.receive(java.net.DatagramPacket(buf, buf.size))
            }
            System.currentTimeMillis() - t0
        } catch (_: Exception) { -1L }
    }
}
