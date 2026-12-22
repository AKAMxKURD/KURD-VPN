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
import javax.net.ssl.HttpsURLConnection

/**
 * Runs the real aether core (CluvexStudio/Aether, AGPL-3.0) as a child process.
 * The binary ships inside the APK as libaether.so (downloaded at build time by Gradle
 * from the official GitHub release) so Android allows executing it from nativeLibraryDir.
 * It exposes a local SOCKS5 proxy; the VpnService TUN is bridged to it by hev-socks5-tunnel.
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

    /** Build the real aether command line from current settings. */
    fun buildArgs(ctx: Context, method: Method, country: String, port: Int, aiMode: Boolean = false, gameMode: Boolean = false): List<String> {
        val args = mutableListOf(binary(ctx).absolutePath)
        val bindHost = if (Prefs.lanShare) "0.0.0.0" else "127.0.0.1"
        args += listOf("--bind", "$bindHost:$port")
        args += listOf("--protocol", method.protocol)
        args += listOf("--scan", if (gameMode) "turbo" else Prefs.scanMode)
        args += listOf("--ip", Prefs.str("ip_version", "v4").ifBlank { "v4" })
        if (Prefs.bool("quick_reconnect", true)) args += "--quick-reconnect"
        if (method.protocol == "masque" || method.protocol == "mim" || method.protocol == "gool") {
            if (Prefs.bool("masque_h2", false)) args += "--h2"
            if (Prefs.bool("fragment_hello", false)) args += "--fragment"
        }
        if (method.psiphon) {
            args += "--psiphon"
            val region = if (aiMode) "US" else country
            if (region.isNotBlank()) args += listOf("--psiphon-region", region)
            val transport = Prefs.str("psiphon_transport", "auto")
            if (transport == "cdn" || transport == "direct") args += listOf("--psiphon-mode", transport)
        }
        if (method.tor) args += "--tor"
        // Real exit-country enforcement for the WARP hop: aether refuses tunnels whose
        // exit country does not match and rescans. AI mode always exits from the US.
        val exitLoc = when {
            aiMode -> "US"
            country.isNotBlank() && !method.psiphon -> country
            country.isNotBlank() && method.psiphon -> country
            Prefs.bool("gemini_fix", true) -> "!IR"
            else -> ""
        }
        if (exitLoc.isNotBlank()) args += listOf("--exit-loc", exitLoc)
        val peer = Prefs.str("aether_peer", "").trim()
        if (peer.isNotBlank()) args += listOf("--peer", peer)
        return args
    }

    suspend fun start(ctx: Context, method: Method, country: String, port: Int, aiMode: Boolean = false, gameMode: Boolean = false): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!isInstalled(ctx)) {
                return@withContext Result.failure(IllegalStateException(
                    "هستهٔ aether داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
            }
            stop()
            val args = buildArgs(ctx, method, country, port, aiMode, gameMode)
            lastCommand = args.joinToString(" ").replace(binary(ctx).absolutePath, "aether")
            LogStore.net("aether: $lastCommand")
            try {
                val pb = ProcessBuilder(args)
                    .directory(workDir(ctx))
                    .redirectErrorStream(true)
                pb.environment()["HOME"] = workDir(ctx).absolutePath
                val p = pb.start()
                process = p
                Thread {
                    try {
                        p.inputStream.bufferedReader().forEachLine { line ->
                            val lvl = if (line.contains("error", true) || line.contains("fail", true)) "error" else "info"
                            LogStore.add("NET", line, lvl)
                        }
                    } catch (_: Exception) {}
                }.apply { isDaemon = true }.start()
                // Wait until the SOCKS5 port answers (scan + handshake can take a while).
                val deadline = System.currentTimeMillis() + 180_000
                while (System.currentTimeMillis() < deadline) {
                    if (!p.isAlive) {
                        return@withContext Result.failure(IllegalStateException(
                            "هستهٔ aether متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
                    }
                    if (socksReady(port)) {
                        LogStore.net("SOCKS5 روی پورت $port آماده است")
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

    fun stop() {
        process?.let { p ->
            try { p.destroy() } catch (_: Exception) {}
            Thread { try { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly() } catch (_: Exception) {} }
                .apply { isDaemon = true }.start()
        }
        process = null
    }

    fun isRunning(): Boolean = process?.isAlive == true

    fun socksReady(port: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 800)
            s.soTimeout = 800
            // SOCKS5 greeting: ver=5, 1 method, no-auth
            s.getOutputStream().write(byteArrayOf(5, 1, 0)); s.getOutputStream().flush()
            val r = ByteArray(2); val n = s.getInputStream().read(r)
            n == 2 && r[0].toInt() == 5
        }
    } catch (_: Exception) { false }

    /** One-shot aether run (register keys / scan) with output streamed to the log. */
    suspend fun oneShot(ctx: Context, extraArgs: List<String>, timeoutMs: Long = 180_000): Result<String> =
        withContext(Dispatchers.IO) {
            if (!isInstalled(ctx)) return@withContext Result.failure(IllegalStateException("هستهٔ aether داخل برنامه نیست"))
            val args = listOf(binary(ctx).absolutePath) + extraArgs
            lastCommand = args.joinToString(" ").replace(binary(ctx).absolutePath, "aether")
            LogStore.net("aether: $lastCommand")
            try {
                val p = ProcessBuilder(args).directory(workDir(ctx)).redirectErrorStream(true).start()
                val out = StringBuilder()
                val reader = Thread {
                    try { p.inputStream.bufferedReader().forEachLine { LogStore.net(it); synchronized(out) { out.appendLine(it) } } }
                    catch (_: Exception) {}
                }.apply { isDaemon = true; start() }
                if (!p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly(); return@withContext Result.failure(IllegalStateException("زمان تمام شد"))
                }
                reader.join(2000)
                if (p.exitValue() == 0) Result.success(out.toString())
                else Result.failure(IllegalStateException("aether با کد ${p.exitValue()} تمام شد"))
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
