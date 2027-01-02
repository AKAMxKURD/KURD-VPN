package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Unified engine layer (v4), our own design inspired by the multi-engine
 * idea: every core is an "engine" behind one contract — start, stop,
 * running, installed — and every engine hands the shared tunnel the same
 * thing: a local SOCKS5 on the chosen port. The VpnService + hev bridge,
 * traffic proof, ping and exit-IP probes stay engine-agnostic on that port.
 *
 * Engines: aether (WARP family), Xray (configs), sing-box (TUIC/AnyTLS/
 * full Hysteria2 + rule-set routing), plus the v6.2 generic binary
 * engines brook / chisel (official upstream binary run as a
 * process from nativeLibraryDir with the user's saved config_<id> args,
 * exposing a local SOCKS5; see GenericBinaryEngine for the config
 * contract). No engine code is copied from any other app.
 */
/** Test-all depth (v6.1): hard per-protocol cap, same connect+proof path
 *  as a manual connect, only deadlines/attempts scaled to the cap.
 *  FAST = 15s/protocol, DEEP = 30s/protocol (manual scan + one recovery
 *  attempt inside the budget). UI sends it as the "test_depth" extra
 *  ("fast"/"deep") on KurdVpnService.ACTION_START; the legacy boolean
 *  "test_mode" extra still works and means FAST. The whole test doStart
 *  runs under withTimeout(capMs) in the service (v6.2) — the cap is a
 *  hard ceiling, not a target with floors above it. */
enum class TestDepth(val capMs: Long) { FAST(15_000L), DEEP(30_000L) }

enum class EngineId(val fa: String, val libName: String) {
    AETHER("aether", "libaether.so"),
    XRAY("Xray", "libxray.so"),
    SINGBOX("sing-box", "libsingbox.so"),
    BROOK("Brook", "libbrook.so"),
    CHISEL("Chisel", "libchisel.so"),
    // v6.5.0: wireproxy-awg (ISC) on amneziawg-go (MIT) — real
    // AmneziaWG userspace client exposing SOCKS5.
    AWG("AmneziaWG", "libawg.so"),
    // v6.6.0: geph5-client (MPL-2.0) + Lantern Radiance (GPL-3.0).
    GEPH("Geph", "libgeph.so"),
    LANTERN("Lantern", "liblanternd.so"),
    // v6.11.0: classic tor (Guardian Project tor-android) for real
    // ExitNodes exit-country selection; see TorClassic.
    TOR("Tor", "libtor.so"),
    // v6.13.37: Arman core (GPL-3.0) unmodified, Mozilla account.
    FIREFOX("Firefox", "libfox.so"),
    // v6.13.44: native SoftEther, VPN Gate second path only.
    SOFTETHER("SoftEther", "libsoftether.so"),
    // v6.14.36: dnscrypt-proxy (ISC) + i2pd (BSD-3), official
    // arm64 binaries fetched pinned in build.gradle.kts.
    DNSCRYPT("DNSCrypt", "libdnscrypt.so"),
    I2P("I2P", "libi2pd.so"),
    // v6.14.75: CottenDNS DNS-tunnel client (MIT), own key.
    COTTEN("CottenDNS", "libcotten.so"),
    // v6.7.0: native SoftEther (govpn) + TrustTunnel (sing-trusttunnel).
}

interface Engine {
    val id: EngineId
    fun isInstalled(ctx: Context): Boolean
    fun isRunning(): Boolean
    fun stop()
    /** Size of the core binary inside the APK, 0 when absent (store UI). */
    fun coreBytes(ctx: Context): Long =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
            .let { if (it.exists()) it.length() else 0L }
}

object AetherEngine : Engine {
    override val id = EngineId.AETHER
    override fun isInstalled(ctx: Context) = Aether.isInstalled(ctx)
    override fun isRunning() = Aether.isRunning()
    override fun stop() = Aether.stop()
}

object XrayEngine : Engine {
    override val id = EngineId.XRAY
    override fun isInstalled(ctx: Context) = Xray.isInstalled(ctx)
    override fun isRunning() = Xray.isRunning()
    override fun stop() = Xray.stop()
}

object SingBoxEngine : Engine {
    override val id = EngineId.SINGBOX
    override fun isInstalled(ctx: Context) = SingBox.isInstalled(ctx)
    override fun isRunning() = SingBox.isRunning()
    override fun stop() = SingBox.stop()
}

/**
 * v6.2 orphan-core reaping. A core process from a previous connect/test
 * (or a previous app process) can outlive its Process reference and keep
 * the SOCKS port bound, which made the next protocol fail with "port
 * busy" or, worse, proof traffic go through a stale core. Before every
 * port check the service sweeps /proc for OUR core binaries (argv[0]
 * basename in [coreLibs]) running under OUR uid and kills them; other
 * apps' processes are never touched (uid check + exact lib names).
 * stop() paths use [killTree]: descendants (Psiphon/Tor helpers the
 * aether core spawned) are killed first, then the parent, and the
 * caller keeps its Process reference until the process is really dead.
 */
object CoreProcesses {
    val coreLibs = setOf(
        "libaether.so", "libxray.so", "libsingbox.so",
        "libpsiphon-tunnel-core.so", "liblyrebird.so", "liblyrebird2.so",
        "libbrook.so", "libawg.so", "libchisel.so",
        "libtrusttunnel.so", "libmieru.so", "libsudoku.so",
        "libconjure.so",
        "libgeph.so", "liblanternd.so", "libtor.so", "libfox.so",
        "libsoftether.so", "libdnstt.so", "libconjure.so",
        "libdnscrypt.so", "libi2pd.so", "libcotten.so",
    )

    /** v6.8.5 root cause (KURD BRIDGE, akma's phone): killOrphans killed
     *  EVERY core binary of this app, including the LIVE KURD BRIDGE entry
     *  (libaether) while the exit was being tested on the probe port.
     *  The final chained Xray then dialed a dead entry SOCKS and every
     *  websocket dial died on a closed pipe. Engines now register
     *  their live process here; the orphan sweep never touches a
     *  registered pid or its descendants (Psiphon/Tor helpers). */
    private val protectedPids =
        java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val liveProcs: MutableSet<Process> =
        java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(
                java.util.WeakHashMap<Process, Boolean>()))

    fun protect(p: Process?) {
        if (p == null) return
        synchronized(liveProcs) { liveProcs += p }
        val pid = pidOf(p)
        if (pid > 0) protectedPids += pid
    }

    fun unprotect(p: Process?) {
        if (p == null) return
        synchronized(liveProcs) { liveProcs -= p }
        val pid = pidOf(p)
        if (pid > 0) protectedPids -= pid
    }

    private fun procPids(): List<Int> = try {
        File("/proc").listFiles()
            ?.mapNotNull { it.name.toIntOrNull() } ?: emptyList()
    } catch (_: Throwable) { emptyList() }

    /** argv[0] basename from /proc/<pid>/cmdline, "" when unreadable. */
    private fun argv0Base(pid: Int): String = try {
        val bytes = File("/proc/$pid/cmdline").readBytes()
        val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
        if (end <= 0) "" else String(bytes, 0, end, Charsets.UTF_8)
            .substringAfterLast('/')
    } catch (_: Throwable) { "" }

    /** Real uid of pid from /proc/<pid>/status, -1 when unreadable. */
    private fun uidOf(pid: Int): Int = try {
        File("/proc/$pid/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Uid:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toIntOrNull() ?: -1
        }
    } catch (_: Throwable) { -1 }

    private fun ppidOf(pid: Int): Int = try {
        // stat: pid (comm) state ppid ... — comm may contain spaces or
        // parens, so parse after the LAST ") ".
        val stat = File("/proc/$pid/stat").readText()
        stat.substringAfterLast(") ").split(" ").getOrNull(1)
            ?.toIntOrNull() ?: -1
    } catch (_: Throwable) { -1 }

    /** pid of a child Process (UNIXProcess.pid field; Process.pid()
     *  does not exist on Android). -1 when unknown. */
    fun pidOf(p: Process): Int = try {
        val f = p.javaClass.getDeclaredField("pid")
        f.isAccessible = true
        f.getInt(p)
    } catch (_: Throwable) {
        Regex("pid=([0-9]+)").find(p.toString())?.groupValues?.get(1)?.toIntOrNull() ?: -1
    }

    /** All descendant pids of [rootPid], deepest first. */
    private fun descendants(rootPid: Int): List<Int> {
        if (rootPid <= 0) return emptyList()
        val children = HashMap<Int, MutableList<Int>>()
        for (pid in procPids()) {
            if (pid == rootPid) continue
            val ppid = ppidOf(pid)
            if (ppid > 0) children.getOrPut(ppid) { mutableListOf() } += pid
        }
        val out = mutableListOf<Pair<Int, Int>>() // pid to depth
        fun walk(pid: Int, depth: Int) {
            for (c in children[pid].orEmpty()) {
                out += c to depth
                walk(c, depth + 1)
            }
        }
        walk(rootPid, 1)
        return out.sortedByDescending { it.second }.map { it.first }
    }

    private fun killPid(pid: Int) {
        if (pid <= 0 || pid == android.os.Process.myPid()) return
        try { android.os.Process.killProcess(pid) } catch (_: Throwable) {}
    }

    /**
     * Kill [p] and its whole tree: descendants first (SIGKILL — helpers
     * like Psiphon/Tor have no graceful shutdown we depend on), then
     * destroy() the parent, escalate to destroyForcibly(), and re-kill
     * any captured descendant that survived reparenting. Bounded
     * (~1.5s worst case) so a test cap is not eaten by stop waits.
     * Returns true when the parent is really dead.
     */
    fun killTree(p: Process): Boolean {
        unprotect(p)
        val pid = pidOf(p)
        val kids = descendants(pid)
        kids.forEach { killPid(it) }
        try { p.destroy() } catch (_: Throwable) {}
        var dead = try { p.waitFor(700, TimeUnit.MILLISECONDS) }
            catch (_: Throwable) { !p.isAlive }
        if (!dead) {
            try { p.destroyForcibly() } catch (_: Throwable) {}
            dead = try { p.waitFor(800, TimeUnit.MILLISECONDS) }
                catch (_: Throwable) { !p.isAlive }
        }
        // Descendants captured before the parent died may have been
        // reparented and survived; they are ours (same uid), kill again.
        val myUid = android.os.Process.myUid()
        for (kid in kids) {
            if (File("/proc/$kid").exists() && uidOf(kid) == myUid) {
                killPid(kid)
            }
        }
        if (!dead) {
            LogStore.error("NET",
                "هسته (pid=$pid) هنوز نمرده است؛ رفرنسش نگه داشته می‌شود تا توقف بعدی دوباره بکشدش.")
        }
        return dead || !p.isAlive
    }

    /**
     * Kill every orphan core of this app (same uid, argv[0] is one of
     * [coreLibs], not our own process). Called by the service before
     * each port check, after the tracked engines were stopped — so
     * anything still matching is by definition an orphan. Returns how
     * many were killed. Bounded wait (~600ms) for them to disappear.
     */
    fun killOrphans(): Int {
        // If a live core's pid cannot be read, the sweep cannot tell
        // it from an orphan; skip the sweep rather than kill it.
        val unknown = synchronized(liveProcs) {
            liveProcs.count { it.isAlive && pidOf(it) <= 0 }
        }
        if (unknown > 0) {
            LogStore.error("NET",
                "pid هسته زنده خوانده نشد؛ جاروب هسته‌های یتیم رد شد تا هسته زنده کشته نشود")
            return 0
        }
        val myUid = android.os.Process.myUid()
        val myPid = android.os.Process.myPid()
        // Prune registrations whose process is gone (pid reuse guard:
        // a live registration must still be one of our core binaries).
        protectedPids.removeAll { pid ->
            !File("/proc/$pid").exists() || argv0Base(pid) !in coreLibs
        }
        val keep = HashSet<Int>()
        for (pid in protectedPids) {
            keep += pid
            keep += descendants(pid)
        }
        val victims = procPids().filter { pid ->
            pid != myPid && pid !in keep &&
                argv0Base(pid) in coreLibs && uidOf(pid) == myUid
        }
        if (victims.isEmpty()) return 0
        LogStore.error("NET",
            "هستهٔ یتیم اجرای قبلی پیدا و کشته شد: pid=${victims.joinToString(",")}")
        victims.forEach { killPid(it) }
        val deadline = System.currentTimeMillis() + 600
        while (System.currentTimeMillis() < deadline &&
            victims.any { File("/proc/$it").exists() }) {
            try { Thread.sleep(50) } catch (_: InterruptedException) { break }
        }
        return victims.size
    }
}

/**
 * v6.2 generic binary engines: brook / chisel.
 *
 * The official upstream binary ships in nativeLibraryDir as
 * libbrook.so / libchisel.so (build-time download, like
 * the other cores) and is run as a child process that must expose a
 * local SOCKS5 on the service port; hev + traffic proof then work
 * exactly like every other engine. If the binary is absent the connect
 * fails with an honest Persian error — never a fake connection.
 *
 * Saved config contract (config_<methodId>, written by the UI):
 *  1. Free-form args, e.g. brook:
 *       client --server 1.2.3.4:9999 --password secret
 *     Placeholders {port} / {socks} (= 127.0.0.1:<port>) / {listen}
 *     are substituted. A leading binary name token is stripped. When
 *     no placeholder/listen is present the engine appends the listen
 *     argument in that core's own syntax (brook: --socks5 127.0.0.1:P; chisel: <port>:socks).
 *  2. key=value lines (one per line), built into real args:
 *       brook:     server= / wsserver= / wssserver= / quicserver=,
 *                  password=, type=client|wsclient|wssclient|quicclient
 *  3. JSON object with an "args" array, or the same fields as (2).
 */
class GenericBinaryEngine(override val id: EngineId) : Engine {
    @Volatile private var process: Process? = null

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)

    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 100_000

    override fun isRunning(): Boolean = process?.isAlive == true

    override fun stop() {
        val p = process ?: return
        // Keep the reference until the process is really dead, so a
        // later stop retries instead of losing track of a live core.
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    private fun label(): String = when (id) {
        EngineId.BROOK -> "Brook"
        EngineId.CHISEL -> "Chisel"
        else -> id.fa
    }

    /** Build argv (without argv[0]) from the saved config text. */
    fun buildArgs(configText: String, port: Int): List<String>? {
        val socks = "127.0.0.1:$port"
        fun subst(tokens: List<String>): List<String> = tokens.map {
            it.replace("{socks}", socks).replace("{listen}", socks)
                .replace("{port}", port.toString())
        }
        val text = configText.trim()
        if (text.isBlank()) return null
        // Brook share link: brook://host:port?password=x (or a
        // ws:// / wss:// server inside), as the UI guide promises.
        if (id == EngineId.BROOK && text.startsWith("brook://")) {
            val rest = text.removePrefix("brook://").trim()
            val serverPart = rest.substringBefore('?').trim()
            val query = rest.substringAfter('?', "")
            val password = query.split('&').firstNotNullOfOrNull { kv ->
                val k = kv.substringBefore('=')
                if (k == "password") try {
                    java.net.URLDecoder.decode(
                        kv.substringAfter('=', ""), "UTF-8")
                } catch (_: Throwable) { kv.substringAfter('=', "") }
                else null
            }.orEmpty()
            if (serverPart.isBlank()) return null
            val fields = mutableMapOf("password" to password)
            when {
                serverPart.startsWith("wss://") ->
                    fields["wssserver"] = serverPart
                serverPart.startsWith("ws://") ->
                    fields["wsserver"] = serverPart
                else -> fields["server"] = serverPart
            }
            return argsFromFields(fields, port)
        }
        // JSON form.
        if (text.startsWith("{")) {
            val json = try { JSONObject(text) } catch (_: Throwable) { null }
            if (json != null) {
                val arr = json.optJSONArray("args")
                if (arr != null && arr.length() > 0) {
                    return finishArgs(subst((0 until arr.length())
                        .map { arr.optString(it) }.filter { it.isNotBlank() }), port)
                }
                val fields = json.keys().asSequence()
                    .associateWith { json.optString(it) }
                    .filterValues { it.isNotBlank() }
                if (fields.isNotEmpty()) return argsFromFields(fields, port)
                return null
            }
        }
        // key=value lines form (every non-blank line has key=value with
        // a known key; free-form args never look like that).
        // key=value or TOML-ish lines (section headers/comments are
        // skipped, values may be quoted, common key aliases mapped).
        val aliases = mapOf(
            "server_address" to "server",
            "address" to "server", "passwd" to "password",
        )
        val knownKeys = setOf("server", "wsserver", "wssserver", "quicserver",
            "password", "type", "username", "user") + aliases.keys
        val lines = text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("[") &&
                !it.startsWith("#") }
        if (lines.isNotEmpty() && lines.all { line ->
                val k = line.substringBefore('=').trim().lowercase()
                '=' in line && k in knownKeys
            }) {
            val fields = lines.associate {
                val k = it.substringBefore('=').trim().lowercase()
                (aliases[k] ?: k) to it.substringAfter('=').trim()
                    .trim('"', '\'').substringBefore(',').trim()
            }.filterValues { it.isNotBlank() }
            // A resolver list (TOML array / comma list): first wins.
            return argsFromFields(fields, port)
        }
        // Free-form args.
        var tokens = Aether.tokenize(text.replace('\n', ' '))
        if (tokens.isNotEmpty() && tokens.first().substringAfterLast('/')
                .lowercase() in listOf("brook", "chisel", id.libName)) {
            tokens = tokens.drop(1)
        }
        if (tokens.isEmpty()) return null
        // Brook shorthand "host:port password".
        if (id == EngineId.BROOK && tokens.size == 2 &&
            !tokens[0].startsWith("-") && ':' in tokens[0] &&
            !tokens[1].startsWith("-")) {
            return argsFromFields(mapOf(
                "server" to tokens[0], "password" to tokens[1]), port)
        }
        return finishArgs(subst(tokens), port)
    }

    /** Append the SOCKS listen argument when the user args do not
     *  already carry one (placeholder or explicit listen). */
    private fun finishArgs(tokens: List<String>, port: Int): List<String> {
        val socks = "127.0.0.1:$port"
        val hasListen = tokens.any {
            it.contains("127.0.0.1:") || it.contains("0.0.0.0:") ||
                it == "--socks5" || it == "-listen" || it == "--listen" ||
                it.startsWith("--socks5=") || it.startsWith("-listen=") ||
                it.startsWith("--listen=")
        }
        if (hasListen) return tokens
        return when (id) {
            EngineId.BROOK -> tokens + listOf("--socks5", socks)
            else -> tokens + listOf("-listen", socks)
        }
    }

    private fun argsFromFields(f: Map<String, String>, port: Int): List<String>? {
        val socks = "127.0.0.1:$port"
        return when (id) {
            EngineId.BROOK -> {
                val password = f["password"].orEmpty()
                val (type, serverFlag, server) = when {
                    !f["wsserver"].isNullOrBlank() ->
                        Triple("wsclient", "--wsserver", f["wsserver"]!!)
                    !f["wssserver"].isNullOrBlank() ->
                        Triple("wssclient", "--wssserver", f["wssserver"]!!)
                    !f["quicserver"].isNullOrBlank() ->
                        Triple("quicclient", "--quicserver", f["quicserver"]!!)
                    !f["server"].isNullOrBlank() ->
                        Triple(f["type"]?.lowercase()
                            ?.takeIf { it in listOf("client", "wsclient",
                                "wssclient", "quicclient") } ?: "client",
                            "--server", f["server"]!!)
                    else -> return null
                }
                val args = mutableListOf(type, serverFlag, server)
                if (password.isNotBlank()) args += listOf("--password", password)
                args += listOf("--socks5", socks)
                args
            }
            EngineId.CHISEL -> {
                val server = f["server"].orEmpty()
                if (server.isBlank()) return null
                val args = mutableListOf("client")
                val user = f["username"] ?: f["user"].orEmpty()
                val pass = f["password"].orEmpty()
                if (user.isNotBlank())
                    args += listOf("--auth", "$user:$pass")
                args += listOf(server, "socks")
                // chisel socks listens on 1080 by default; bind ours:
                args[args.lastIndex] = "$port:socks"
                args
            }
            else -> null
        }
    }

    suspend fun start(
        ctx: Context, methodId: String, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ ${label()} داخل برنامه نیست (${id.libName} در این نسخه " +
                    "نیست)؛ اتصال برقرار نشد و اتصال جعلی ساخته نمی‌شود."))
        }
        val configText = Prefs.str("config_$methodId", "")
        if (configText.isBlank()) {
            return@withContext Result.failure(IllegalStateException(
                "اول کانفیگ ${label()} را در همین صفحه وارد کن، بعد اتصال را بزن."))
        }
        val userArgs = buildArgs(configText, port)
            ?: return@withContext Result.failure(IllegalStateException(
                "کانفیگ ${label()} خوانده نشد؛ آرگومان‌های هسته یا فیلدهای " +
                    "سرور/دامنه و کلید را درست وارد کن."))
        stop()
        val dir = File(ctx.filesDir, id.name.lowercase()).apply { mkdirs() }
        val realArgs = userArgs
        val args = listOf(binary(ctx).absolutePath) + realArgs
        // Never log the raw config (it can hold a password/key).
        LogStore.net("شروع هستهٔ ${label()}: ${id.libName} " +
            userArgs.mapIndexed { i, a ->
                val prev = userArgs.getOrNull(i - 1)
                when {
                    prev in listOf("--password", "-pubkey", "--pubkey") -> "•••"
                    a.length > 24 -> a.take(8) + "…"
                    else -> a
                }
            }.joinToString(" "))
        try {
            val pb = ProcessBuilder(args)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            pb.environment()["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val lvl = if (line.contains("error", true) ||
                            line.contains("fail", true) ||
                            line.contains("fatal", true)) "error" else "info"
                        LogStore.add("NET", "${label()}: ${line.take(300)}", lvl)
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
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ ${label()} متوقف شد (کد ${p.exitValue()}). " +
                            "کانفیگ را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (${label()})")
                    return@withContext Result.success(Unit)
                }
                delay(minOf(400L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ ${label()} در ${fmtMinSec(deadlineMs / 1000)} آماده نشد؛ " +
                    "سرور/دامنهٔ کانفیگ را بررسی کن و لاگ را ببین."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ ${label()} خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}

object BrookEngine : Engine {
    val impl = GenericBinaryEngine(EngineId.BROOK)
    override val id = EngineId.BROOK
    override fun isInstalled(ctx: Context) = impl.isInstalled(ctx)
    override fun isRunning() = impl.isRunning()
    override fun stop() = impl.stop()
    suspend fun start(ctx: Context, methodId: String, port: Int,
        cancelled: () -> Boolean = { false }, deadlineMs: Long = 30_000) =
        impl.start(ctx, methodId, port, cancelled, deadlineMs)
}

object ChiselEngine : Engine {
    val impl = GenericBinaryEngine(EngineId.CHISEL)
    override val id = EngineId.CHISEL
    override fun isInstalled(ctx: Context) = impl.isInstalled(ctx)
    override fun isRunning() = impl.isRunning()
    override fun stop() = impl.stop()
    suspend fun start(ctx: Context, methodId: String, port: Int,
        cancelled: () -> Boolean = { false }, deadlineMs: Long = 30_000) =
        impl.start(ctx, methodId, port, cancelled, deadlineMs)
}

/**
 * v6.5.0 AmneziaWG engine: wireproxy-awg binary (libawg.so, built from
 * pinned source at build time) run with a config file built from the
 * user's saved awg-quick .conf (config_amneziawg) plus a [Socks5]
 * section on the service port. Same contract as every engine: local
 * SOCKS5, hev TUN bridge, real traffic proof before «connected».
 * If the binary is absent from the APK the error is honest.
 */
object AwgEngine : Engine {
    override val id = EngineId.AWG
    @Volatile private var process: Process? = null

    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 100_000
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    /** User .conf + forced [Socks5] bind on our port. Any existing
     *  [Socks5]/[http] sections are dropped so the port is ours. */
    fun buildConfig(userConf: String, port: Int): String {
        val kept = mutableListOf<String>()
        var section = ""
        for (raw in userConf.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                if (section in listOf("[socks5]", "[http]")) continue
            }
            if (section in listOf("[socks5]", "[http]")) continue
            kept += raw
        }
        var conf = kept.joinToString("\n").trim()
        // v6.8.7 (akma's phone: handshake OK, zero traffic, same
        // config works in the official app): S4/header-protection/
        // content padding grow every transport packet, so a config
        // MTU of 1420 makes data packets exceed the path MTU and
        // they are silently dropped while the small handshake
        // succeeds. Clamp AWG MTU to AT MOST 1280 (Amnezia
        // value); a smaller config MTU (free variants descend
        // to 1216) is real and must survive, never forced up.
        val mtuIn = Regex("(?im)^\\s*MTU\\s*=\\s*(\\d+)")
            .find(conf)?.groupValues?.get(1)?.toIntOrNull()
        conf = if (mtuIn != null && mtuIn in 576..1280) {
            conf
        } else if (mtuIn != null) {
            conf.replace(Regex("(?im)^\\s*MTU\\s*=\\s*\\d+\\s*$"),
                "MTU = 1280")
        } else {
            conf.replaceFirst(
                Regex("(?im)^(\\[Interface\\]\\s*)$"), "$1\nMTU = 1280")
        }
        // No DNS line = wireproxy resolves via the system resolver
        // OUTSIDE the tunnel (filtered in Iran -> dials die). Give
        // it an in-tunnel resolver when the config has none.
        if (!Regex("(?im)^\\s*DNS\\s*=").containsMatchIn(conf)) {
            conf = conf.replaceFirst(
                Regex("(?im)^(\\[Interface\\]\\s*)$"),
                "$1\nDNS = 1.1.1.1")
        }
        return conf + "\n\n[Socks5]\nBindAddress = 127.0.0.1:$port\n"
    }

    /** v6.13.58 (akma log: handshake initiation repeated, no
     *  answer, forever on one dead endpoint): with no override,
     *  rotate the user's OWN saved AWG configs. SOCKS-ready is
     *  NOT proof (wireproxy listens before any handshake), so
     *  each config must pass a real traffic probe through its
     *  SOCKS; dead endpoint -> next config, numbered log.
     *  Winner is persisted as the selected config. An explicit
     *  override (chained paths) keeps the old single-try path. */
    suspend fun start(
        ctx: Context, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
        configOverride: String = "",
    ): Result<Unit> {
        if (configOverride.isNotBlank())
            return startOne(ctx, port, cancelled, deadlineMs,
                configOverride)
        var saved = FreeExtras.awgSavedConfigs()
        if (saved.isEmpty()) {
            // Free servers INSIDE AmneziaWG (akma order): with
            // no config at all, build the free WARP-AWG set
            // automatically and rotate it below. Never touches
            // a user's own config (this runs only when none).
            LogStore.net("AmneziaWG: کانفیگی نیست؛ کانفیگ‌های " +
                "رایگان WARP-AWG خودکار ساخته می‌شوند…")
            try {
                FreeExtras.fetchAmneziaFree()
                saved = FreeExtras.awgSavedConfigs()
            } catch (e: CancellationException) { throw e }
            catch (t: Throwable) {
                LogStore.error("NET", "AmneziaWG: ساخت کانفیگ " +
                    "رایگان نشد (${t.message})")
            }
        }
        if (saved.size <= 1) {
            val r = startOne(ctx, port, cancelled, deadlineMs, "")
            if (r.isFailure) return r
            val ms = NetTools.pingThroughSocks(port,
                timeoutMs = 12_000)
            if (ms >= 0) {
                LogStore.net("AmneziaWG: ترافیک واقعی رد شد " +
                    "(${ms}ms)؛ هندشیک سرور جواب داده است.")
                return r
            }
            stop()
            return Result.failure(IllegalStateException(
                "1. سرور AmneziaWG به هندشیک جواب نداد (ترافیک رد نشد). " +
                    "2. در صفحهٔ AmneziaWG دکمهٔ «گرفتن Amnezia " +
                    "رایگان» را بزن تا کانفیگ‌های تازهٔ WARP-AWG " +
                    "ساخته شوند، یا کانفیگ .conf خودت را ثبت کن."))
        }
        var lastErr = ""
        for ((i, pair) in saved.withIndex()) {
            if (cancelled()) {
                stop()
                return Result.failure(
                    IllegalStateException("اتصال لغو شد"))
            }
            val (name, conf) = pair
            val ep = FreeExtras.awgEndpointOf(conf)
            LogStore.net("AmneziaWG: ${i + 1}. سرور «$name»" +
                (if (ep.isNotBlank()) " ($ep)" else "") +
                " امتحان می‌شود…")
            val r = startOne(ctx, port, cancelled,
                minOf(deadlineMs, 25_000L), conf)
            if (r.isSuccess) {
                val ms = NetTools.pingThroughSocks(port,
                    timeoutMs = 12_000)
                if (ms >= 0) {
                    Prefs.setStr("config_amneziawg", conf)
                    Prefs.setStr(
                        "config_amneziawg_selected_name", name)
                    LogStore.net("AmneziaWG: ${i + 1}. «$name» " +
                        "وصل شد و ترافیک واقعی رد شد (${ms}ms).")
                    return r
                }
                lastErr = "هندشیک «$name» جواب نداد"
            } else {
                lastErr = r.exceptionOrNull()?.message ?: ""
            }
            LogStore.error("NET", "AmneziaWG: ${i + 1}. «$name» " +
                "نشد؛ سرور بعدی…")
            stop()
        }
        return Result.failure(IllegalStateException(
            "1. هیچ‌کدام از ${saved.size} کانفیگ AmneziaWG ذخیره‌شده " +
                "به هندشیک جواب ندادند (یکی‌یکی با ترافیک واقعی " +
                "تست شدند). 2. در صفحهٔ AmneziaWG «گرفتن " +
                "Amnezia رایگان» را بزن تا مجموعهٔ تازه ساخته " +
                "شود، یا کانفیگ .conf خودت را ثبت کن. $lastErr"))
    }

    private suspend fun startOne(
        ctx: Context, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
        configOverride: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ AmneziaWG داخل برنامه نیست (libawg.so در این نسخه " +
                    "نیست)؛ اتصال برقرار نشد و اتصال جعلی ساخته نمی‌شود."))
        }
        val userConf = configOverride.ifBlank {
            Prefs.str("config_amneziawg", "") }
            // Stored free configs carry engage.cloudflareclient.com;
            // core DNS lookup hits [::1]:53 refused (akma log).
            // Numeric WARP endpoint, same port, no DNS needed.
            .replace("engage.cloudflareclient.com", "162.159.192.1")
        if (userConf.isBlank() || !userConf.contains("[Interface]")) {
            return@withContext Result.failure(IllegalStateException(
                "1. کانفیگ AmneziaWG نیست و ساخت خودکار رایگان هم " +
                    "نشد (اینترنت را چک کن). 2. در صفحهٔ " +
                    "AmneziaWG «گرفتن Amnezia رایگان» را بزن یا " +
                    "کانفیگ .conf خودت را ثبت کن."))
        }
        stop()
        val dir = File(ctx.filesDir, "awg").apply { mkdirs() }
        val cfg = File(dir, "wireproxy.conf")
        cfg.writeText(buildConfig(userConf, port))
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
        LogStore.net("شروع هستهٔ AmneziaWG: libawg.so روی پورت $port")
        // Diagnostic summary only (no keys): which AWG params the
        // config carries, so a handshake-ok/no-traffic log is
        // diagnosable from akma's screenshot alone.
        val params = listOf("Jc", "Jmin", "Jmax", "S1", "S2", "S3",
            "S4", "H1", "H2", "H3", "H4", "I1", "HeaderProtectionKey",
            "ContentPaddingAddition", "RandomTrailers",
            "PersistentKeepalive", "AllowedIPs", "Address", "DNS")
            .filter { Regex("(?im)^\\s*$it\\s*=").containsMatchIn(userConf) }
        val effMtu = Regex("(?im)^\\s*MTU\\s*=\\s*(\\d+)")
            .find(buildConfig(userConf, port))?.groupValues
            ?.get(1)?.toIntOrNull() ?: 1280
        LogStore.net("AmneziaWG: MTU=$effMtu · پارامترهای کانفیگ: " +
            params.joinToString("،"))
        try {
            val pb = ProcessBuilder(binary(ctx).absolutePath, "-c",
                cfg.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val lvl = if (line.contains("error", true) ||
                            line.contains("fail", true)) "error" else "info"
                        LogStore.add("NET", "AmneziaWG: ${line.take(300)}", lvl)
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
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ AmneziaWG متوقف شد (کد ${p.exitValue()}). " +
                            "کانفیگ را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (AmneziaWG)")
                    return@withContext Result.success(Unit)
                }
                delay(minOf(300L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ AmneziaWG در ${fmtMinSec(deadlineMs / 1000)} آماده نشد؛ " +
                    "سرور کانفیگ را بررسی کن و لاگ را ببین."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ AmneziaWG خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}

/**
 * v6.6.0 Geph engine: official geph5-client (MPL-2.0) built from pinned
 * source at build time (libgeph.so), run with a YAML config carrying the
 * user's OWN account secret (config_geph, pasted by the user; no shared
 * account, no automated registration — Geph rules forbid it) and the
 * official broker sources/keys from geph5's default-config.yaml.
 * Exposes SOCKS5 on the service port; hev + traffic proof as usual.
 */
object GephEngine : Engine {
    override val id = EngineId.GEPH
    @Volatile private var process: Process? = null
    // v6.13.61: ONE shared lock for register/query/start.
    // Two geph processes on one cache db = "database is
    // locked"; they must never overlap. The lock is held
    // only while a helper runs / the main core starts up,
    // never for the whole connected session. The account
    // cache (cache/db-<acctTag>) is NEVER deleted here.
    private val gephMutex = Mutex()
    @Volatile private var lastLogLocked: Boolean = false

    /** Kill [p] (tree) and really wait for its death. */
    private suspend fun killAndWait(p: Process?): Boolean {
        if (p == null) return true
        var dead = try { CoreProcesses.killTree(p) }
            catch (_: Throwable) { !p.isAlive }
        var waited = 0L
        while (!dead && p.isAlive && waited < 3_000L) {
            delay(150); waited += 150
            dead = try { CoreProcesses.killTree(p) }
                catch (_: Throwable) { !p.isAlive }
        }
        return dead || !p.isAlive
    }
    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    fun buildConfig(secret: String, port: Int, cacheFile: String,
                    country: String, dryRun: Boolean = false,
                    controlUnix: String = ""): String {
        val esc = secret.trim().replace("\\", "\\\\").replace("\"", "\\\"")
        val exit = if (country.length == 2 &&
            country.all { it.isLetter() })
            "{country: ${country.uppercase()}}" else "auto"
        return """
socks5_listen: ${if (dryRun) "null" else "127.0.0.1:$port"}
http_proxy_listen: null
pac_listen: null
control_listen: null
control_listen_unix: ${if (controlUnix.isBlank()) "null" else controlUnix}
exit_constraint: $exit
allow_direct: ${Prefs.bool("geph_allow_direct", false)}
allow_lan: false
cache: $cacheFile
broker:
  priority_race:
    1500:
      aws_lambda:
        function_name: geph-lambda-bouncer
        region: us-east-1
        obfs_key: "855MJGAMB58MCPJBB97NADJ36D64WM2T:C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37"
    1000:
      fronted: {front: "https://gcore.com/", host: broker-gcore.geph.io}
    500:
      fronted: {front: "https://www.cdn77.com/", host: 1826209743.rsc.cdn77.org}
    0:
      fronted: {front: "https://fonts.bunny.net/", host: geph-broker-d5ff98b7.b-cdn.net}
tunneled_broker:
  direct: https://broker.geph.io
broker_keys:
  master: 88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954
  mizaru_free: 0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754
  mizaru_plus: cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b
  mizaru_bw: 3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001
port_forward: []
spoof_dns: false
passthrough_china: false
dry_run: $dryRun
credentials:
  secret: "$esc"
sess_metadata: {}
task_limit: null
""".trimIndent() + "\n"
    }


    /**
     * v6.8.0: one free account for THIS user, created only when he taps
     * the button (same proof-of-work flow as the official Geph app:
     * start_registration / poll_registration on the engine control RPC).
     * No mass/automated registration, no shared account. The account
     * code is stored encrypted (SecretStore) and never logged.
     */
    suspend fun registerFreeAccount(
        ctx: Context,
        onProgress: (Int) -> Unit = {},
    ): Result<Unit> = gephMutex.withLock {
        registerFreeAccountLocked(ctx, onProgress)
    }

    private suspend fun registerFreeAccountLocked(
        ctx: Context,
        onProgress: (Int) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) return@withContext Result.failure(
            IllegalStateException("هستهٔ گف داخل برنامه نیست."))
        if (SecretStore.get("config_geph").isNotBlank())
            return@withContext Result.success(Unit)
        val dir = File(ctx.filesDir, "geph").apply { mkdirs() }
        File(dir, "cache").mkdirs()
        val cacheFile = File(dir, "cache/register-db")
        val sockFile = File(dir, "query.sock").apply { delete() }
        val cfg = File(dir, "geph-register.yaml")
        cfg.writeText(buildConfig("", 0, cacheFile.absolutePath, "",
            dryRun = true, controlUnix = sockFile.absolutePath))
        LogStore.net("ساخت حساب رایگان گف: شروع (ممکن است چند دقیقه طول بکشد)")
        var proc: Process? = null
        try {
            proc = ProcessBuilder(binary(ctx).absolutePath,
                "--config", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true).start()
            // Protect from the orphan reaper, same as the main
            // Geph process: registration/query can run for
            // minutes and killOrphans must never kill them.
            // killTree in the finally below unprotects.
            CoreProcesses.protect(proc)
            Thread {
                try { proc.inputStream
                    .bufferedReader(Charsets.UTF_8).forEachLine {
                    LogStore.net("گف: $it") } } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
            fun rpc(method: String, params: String): org.json.JSONObject? {
                android.net.LocalSocket().use { sock ->
                    sock.connect(android.net.LocalSocketAddress(
                        sockFile.absolutePath,
                        android.net.LocalSocketAddress.Namespace.FILESYSTEM))
                    sock.soTimeout = 60000
                    val req = "{\"jsonrpc\":\"2.0\",\"id\":1," +
                        "\"method\":\"$method\",\"params\":$params}\n"
                    sock.getOutputStream().write(
                        req.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                    val line = sock.getInputStream().bufferedReader()
                        .readLine() ?: return null
                    return org.json.JSONObject(line)
                }
            }
            fun unwrap(o: org.json.JSONObject?): Any? {
                if (o == null) return null
                if (o.has("error") && !o.isNull("error"))
                    throw IllegalStateException(
                        "سرور گف جواب نداد: ${o.opt("error")}")
                var r: Any? = o.opt("result")
                if (r is org.json.JSONObject) {
                    if (r.has("Err")) throw IllegalStateException(
                        "ساخت حساب گف نشد: ${r.optString("Err")}")
                    if (r.has("Ok")) r = r.opt("Ok")
                }
                return r
            }
            var idx: Int? = null
            val startDeadline = System.currentTimeMillis() + 60_000
            while (idx == null &&
                System.currentTimeMillis() < startDeadline) {
                try {
                    val r = unwrap(rpc("start_registration", "[]"))
                    idx = (r as? Number)?.toInt()
                } catch (e: IllegalStateException) { throw e }
                catch (_: Exception) { delay(2000) }
            }
            val regIdx = idx ?: throw IllegalStateException(
                "موتور گف برای ساخت حساب آماده نشد؛ لاگ را ببین.")
            val deadline = System.currentTimeMillis() + 15 * 60_000
            while (System.currentTimeMillis() < deadline) {
                delay(3000)
                val r = unwrap(rpc("poll_registration", "[$regIdx]"))
                    as? org.json.JSONObject ?: continue
                val pct = (r.optDouble("progress", 0.0) * 100)
                    .toInt().coerceIn(0, 100)
                onProgress(pct)
                val secret = r.optString("secret", "")
                if (secret.isNotBlank() &&
                    secret.matches(Regex("^[A-Za-z0-9+/=_-]{20,}$"))) {
                    Prefs.setLong("geph_key_saved_at",
                        System.currentTimeMillis())
                    if (!SecretStore.put("config_geph", secret))
                        throw IllegalStateException(
                            "حساب ساخته شد ولی ذخیرهٔ امن کد نشد.")
                    LogStore.net("حساب رایگان گف ساخته و امن ذخیره شد ✅")
                    return@withContext Result.success(Unit)
                }
            }
            Result.failure(IllegalStateException(
                "ساخت حساب گف در 15 دقیقه تمام نشد؛ اینترنت را عوض کن " +
                    "و دوباره بزن، یا کلید حساب خودت را بچسبان."))
        } catch (e: CancellationException) { throw e }
        catch (t: Throwable) {
            Result.failure(IllegalStateException(
                t.message ?: "ساخت حساب گف نشد."))
        } finally {
            try { killAndWait(proc) } catch (_: Exception) {}
            try { sockFile.delete() } catch (_: Exception) {}
        }
    }

    /** Free-exit countries from cache (comma list), empty if unknown. */
    fun cachedFreeCountries(): List<String> =
        Prefs.str("geph_free_countries", "").split(",")
            .map { it.trim().uppercase() }
            .filter { it.matches(Regex("^[A-Z]{2}$")) }

    /**
     * v6.8.3: ask the broker which exits a FREE account may use,
     * via the engine control RPC `net_status` on a secret-less
     * dry-run query engine (same shape as registration; official
     * app does exactly this). Caches free countries in prefs.
     * Phone proof: US is NOT free (broker: no exits match), LT is.
     */
    suspend fun queryFreeCountries(
        ctx: Context,
    ): Result<List<String>> = gephMutex.withLock {
        queryFreeCountriesLocked(ctx)
    }

    private suspend fun queryFreeCountriesLocked(
        ctx: Context,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) return@withContext Result.failure(
            IllegalStateException("هستهٔ گف داخل برنامه نیست."))
        val dir = File(ctx.filesDir, "geph").apply { mkdirs() }
        File(dir, "cache").mkdirs()
        val cacheFile = File(dir, "cache/query-db")
        val sockFile = File(dir, "exits.sock").apply { delete() }
        val cfg = File(dir, "geph-query.yaml")
        cfg.writeText(buildConfig("", 0, cacheFile.absolutePath, "",
            dryRun = true, controlUnix = sockFile.absolutePath))
        var proc: Process? = null
        try {
            proc = ProcessBuilder(binary(ctx).absolutePath,
                "--config", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true).start()
            // Protect from the orphan reaper, same as the main
            // Geph process: registration/query can run for
            // minutes and killOrphans must never kill them.
            // killTree in the finally below unprotects.
            CoreProcesses.protect(proc)
            Thread {
                try { proc.inputStream
                    .bufferedReader(Charsets.UTF_8).forEachLine {
                    LogStore.net("گف: $it") } } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
            fun rpcOnce(): org.json.JSONObject? {
                android.net.LocalSocket().use { sock ->
                    sock.connect(android.net.LocalSocketAddress(
                        sockFile.absolutePath,
                        android.net.LocalSocketAddress.Namespace.FILESYSTEM))
                    sock.soTimeout = 60000
                    val req = "{\"jsonrpc\":\"2.0\",\"id\":1," +
                        "\"method\":\"net_status\",\"params\":[]}\n"
                    sock.getOutputStream().write(
                        req.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                    val line = sock.getInputStream().bufferedReader()
                        .readLine() ?: return null
                    return org.json.JSONObject(line)
                }
            }
            var result: org.json.JSONObject? = null
            val deadline = System.currentTimeMillis() + 90_000
            while (result == null &&
                System.currentTimeMillis() < deadline) {
                try {
                    val o = rpcOnce()
                    if (o != null) {
                        if (o.has("error") && !o.isNull("error"))
                            throw IllegalStateException(
                                "سرور گف جواب نداد: ${o.opt("error")}")
                        var r: Any? = o.opt("result")
                        if (r is org.json.JSONObject) {
                            if (r.has("Err")) throw IllegalStateException(
                                "لیست خروجی گف گرفته نشد: ${r.optString("Err")}")
                            if (r.has("Ok")) r = r.opt("Ok")
                        }
                        result = r as? org.json.JSONObject
                    }
                } catch (e: IllegalStateException) { throw e }
                catch (_: Exception) { delay(2000) }
            }
            val exits = result?.optJSONObject("exits")
                ?: throw IllegalStateException(
                    "لیست خروجی‌های گف در زمان مقرر گرفته نشد.")
            val free = sortedSetOf<String>()
            val keys = exits.keys()
            while (keys.hasNext()) {
                val arr = exits.optJSONArray(keys.next()) ?: continue
                if (arr.length() < 3) continue
                val desc = arr.optJSONObject(1) ?: continue
                val meta = arr.optJSONObject(2) ?: continue
                val levels = meta.optJSONArray("allowed_levels")
                    ?: continue
                var isFree = false
                for (i in 0 until levels.length()) {
                    if (levels.optString(i) == "Free") isFree = true
                }
                val cc = desc.optString("country").uppercase()
                if (isFree && cc.matches(Regex("^[A-Z]{2}$"))) free += cc
            }
            if (free.isEmpty()) throw IllegalStateException(
                "در لیست گف خروجی رایگانی پیدا نشد.")
            Prefs.setStr("geph_free_countries", free.joinToString(","))
            Prefs.setLong("geph_free_at", System.currentTimeMillis())
            LogStore.net("گف: کشورهای رایگان واقعی: " +
                free.joinToString("، "))
            Result.success(free.toList())
        } catch (e: CancellationException) { throw e }
        catch (t: Throwable) {
            Result.failure(IllegalStateException(
                t.message ?: "لیست خروجی‌های گف گرفته نشد."))
        } finally {
            try { killAndWait(proc) } catch (_: Exception) {}
            try { sockFile.delete() } catch (_: Exception) {}
        }
    }

    suspend fun start(
        ctx: Context, port: Int, country: String,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = gephMutex.withLock {
        lastLogLocked = false
        val first = startOnce(ctx, port, country, cancelled,
            deadlineMs)
        // Database-locked death with NO live geph left: one
        // clean retry (old process really dead first). A
        // live process is never double-started.
        if (first.isFailure && lastLogLocked &&
            process?.isAlive != true && !cancelled()) {
            LogStore.error("NET", "گف: دیتابیس قفل بود و هستهٔ " +
                "زنده‌ای نمانده؛ یک بار تمیز دوباره شروع می‌شود…")
            delay(800)
            lastLogLocked = false
            startOnce(ctx, port, country, cancelled, deadlineMs)
        } else first
    }

    private suspend fun startOnce(
        ctx: Context, port: Int, country: String,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ گف داخل برنامه نیست (libgeph.so در این نسخه نیست)؛ " +
                    "اتصال جعلی ساخته نمی‌شود."))
        }
        val secret = SecretStore.get("config_geph").trim()
        if (secret.isNotBlank() &&
            !secret.matches(Regex("^[A-Za-z0-9+/=_-]{20,}$"))) {
            return@withContext Result.failure(IllegalStateException(
                "کلید حساب گف درست نیست؛ کلید را کامل و بدون فاصله " +
                    "از برنامهٔ رسمی گف کپی کن."))
        }
        if (secret.isBlank()) {
            return@withContext Result.failure(IllegalStateException(
                "اول دکمهٔ «ساخت حساب رایگان گف» را در صفحهٔ گف بزن " +
                    "یا کلید حساب خودت را بچسبان، بعد اتصال را بزن."))
        }
        // Old geph must be REALLY dead before the new one
        // opens the same cache db (locked-database root
        // cause). killTree result is checked, death awaited,
        // orphans swept; db-<acctTag> is never deleted.
        val oldProc = process
        if (oldProc != null && !killAndWait(oldProc)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ قبلی گف هنوز نمرده است؛ برای قفل نشدن " +
                    "دیتابیس، اتصال تازه شروع نمی‌شود. برنامه را " +
                    "کامل ببند و دوباره باز کن."))
        }
        if (process === oldProc) process = null
        try { CoreProcesses.killOrphans() } catch (_: Throwable) {}
        delay(300)
        val dir = File(ctx.filesDir, "geph").apply { mkdirs() }
        File(dir, "cache").mkdirs()
        val acctTag = java.security.MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).joinToString(""){"%02x".format(it)}.take(32)
        val cacheFile = File(dir, "cache/db-$acctTag")
        val cfg = File(dir, "geph.yaml")
        cfg.writeText(buildConfig(secret, port, cacheFile.absolutePath, country))
        try { cfg.setReadable(false, false); cfg.setReadable(true, true) }
        catch (_: Exception) {}
        LogStore.net("شروع هستهٔ گف: libgeph.so روی پورت $port" +
            if (country.isNotBlank()) " کشور خروجی=$country" else " خروجی خودکار")
        try {
            val pb = ProcessBuilder(binary(ctx).absolutePath,
                "--config", cfg.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (line.contains("database is locked", true) ||
                            line.contains("database locked", true) ||
                            line.contains("locked", true) &&
                            line.contains("db", true))
                            lastLogLocked = true
                        val lvl = if (line.contains("error", true) ||
                            line.contains("fail", true)) "error" else "info"
                        LogStore.add("NET", "Geph: ${line.take(300)}", lvl)
                    }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true }.start()
            // Geph session setup (broker+bridge) can take a while on a
            // censored network; manual connect gets a long window.
            val deadline = System.currentTimeMillis() +
                maxOf(deadlineMs, 90_000L)
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    if (process === p) process = null
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ گف متوقف شد (کد ${p.exitValue()}). کلید " +
                            "حساب را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port (Geph)")
                    return@withContext Result.success(Unit)
                }
                delay(400L)
            }
            stop()
            Result.failure(IllegalStateException(
                "گف در زمان مقرر وصل نشد؛ کلید حساب و اینترنت را " +
                    "بررسی کن و لاگ را ببین."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ گف خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}

/**
 * v6.6.0 Lantern engine: official Radiance daemon (GPL-3.0) built from
 * pinned source with the novpn tag (liblanternd.so), run as a process
 * with a mixed SOCKS/HTTP inbound on the service port. No account: the
 * daemon creates its own anonymous free user in its data dir. Connect
 * is driven over its IPC unix socket (<data>/lantern.sock):
 * POST /vpn/connect {"tag":"auto"}, GET /vpn/status. Free tier picks
 * the exit itself; no country promise. stdin must stay open (the
 * daemon shuts down when stdin closes) and stop kills the whole tree
 * (supervisor would otherwise restart the child).
 */
object LanternEngine : Engine {
    override val id = EngineId.LANTERN
    @Volatile private var process: Process? = null
    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 5_000_000
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    /** Keep server reason visible: body= segment first, no 300 cut. */
    private fun lanternLogLine(line: String): String {
        val body = line.substringAfter("body=", "")
        return if (body.isNotBlank())
            line.take(180) + " body=" + body.take(400)
        else line.take(600)
    }

    /** One raw HTTP/1.1 request over the daemon IPC unix socket.
     *  Returns (HTTP status, body); only 200 is success (v6.7.0: a
     *  non-200 reply used to count as "connect sent"). */
    private fun ipc(dataDir: File, method: String, path: String,
                    body: String?, timeoutMs: Int = 5_000,
    ): Pair<Int, String>? {
        val sock = android.net.LocalSocket()
        return try {
            sock.connect(android.net.LocalSocketAddress(
                File(dataDir, "lantern.sock").absolutePath,
                android.net.LocalSocketAddress.Namespace.FILESYSTEM))
            sock.soTimeout = timeoutMs
            val payload = body ?: ""
            val payloadBytes = payload.toByteArray(Charsets.UTF_8)
            val head = "$method $path HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${payloadBytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            sock.outputStream.write(
                head.toByteArray(Charsets.US_ASCII))
            sock.outputStream.write(payloadBytes)
            sock.outputStream.flush()
            val resp = sock.inputStream.readBytes()
                .toString(Charsets.UTF_8)
            val code = resp.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
            code to resp.substringAfter("\r\n\r\n", "")
        } catch (_: Throwable) { null }
        finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    suspend fun start(
        ctx: Context, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ لنترن داخل برنامه نیست (liblanternd.so در این " +
                    "نسخه نیست)؛ اتصال جعلی ساخته نمی‌شود."))
        }
        stop()
        // Identity scheme v2 (Aimobix/official lesson): stable
        // ANDROID_ID device id + one-time wipe of stale anonymous
        // identity bound to old UUID/version (deterministic 400).
        if (Prefs.str("lantern_identity_v", "") != "2") {
            File(ctx.filesDir, "lantern").deleteRecursively()
            File(ctx.filesDir, "lantern-logs").deleteRecursively()
            Prefs.setStr("lantern_identity_v", "2")
            LogStore.net("لنترن: هویت قدیمی پاک شد؛ هویت تازه ساخته می‌شود")
        }
        val dir = File(ctx.filesDir, "lantern").apply { mkdirs() }
        val logs = File(ctx.filesDir, "lantern-logs").apply { mkdirs() }
        val deviceId = android.provider.Settings.Secure.getString(
            ctx.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID)
            ?.takeIf { it.isNotBlank() }
            ?: Prefs.str("lantern_device_id", "").ifBlank {
                java.util.UUID.randomUUID().toString().also {
                    Prefs.setStr("lantern_device_id", it) } }
        LogStore.net("شروع هستهٔ لنترن: liblanternd.so روی پورت $port")
        try {
            val pb = ProcessBuilder(binary(ctx).absolutePath, "run",
                "--data-path", dir.absolutePath,
                "--log-path", logs.absolutePath)
                .directory(dir).redirectErrorStream(true)
            // stdin stays open: daemon exits when stdin closes.
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            pb.environment()["RADIANCE_SOCKS_ADDRESS"] = "127.0.0.1:$port"
            pb.environment()["RADIANCE_LOG_LEVEL"] = "info"
            // Bypass the babysit supervisor (it restarted a dying
            // child forever and hid the real error); log to stdout
            // so LogStore sees it. The socket fix itself is in
            // build-lantern.sh (IPC order + data path).
            pb.environment()["_LANTERND_CHILD"] = "1"
            pb.environment()["RADIANCE_LOG_TO_STDOUT"] = "true"
            pb.environment()["KURD_DEVICE_ID"] = deviceId
            // v6.7.1: config-new rejects a non-semver app version
            // with HTTP 400 (upstream Makefile documents this exact
            // failure). Stamp our own parseable version, honestly.
            pb.environment()["RADIANCE_VERSION"] = "9.1.1" // upstream radiance app version, not KURD version
            val p = pb.start()
            process = p; CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader(Charsets.UTF_8)
                        .forEachLine { line ->
                        val lvl = if (line.contains("error", true) ||
                            line.contains("fail", true)) "error" else "info"
                        LogStore.add("NET", "Lantern: ${lanternLogLine(line)}", lvl)
                    }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true }.start()
            // Tail lantern-logs/lantern.log into LogStore too: the
            // daemon's real error often lands only in that file.
            Thread {
                var offset = 0L
                while (p.isAlive) {
                    try {
                        val f = File(logs, "lantern.log")
                        if (f.exists() && f.length() > offset) {
                            // Read BYTES and decode UTF-8:
                            // RandomAccessFile.readLine() mangles
                            // multi-byte text. A trailing partial
                            // line (no newline yet) is held back
                            // for the next pass. Closed in
                            // finally even on error.
                            var raf: java.io.RandomAccessFile? = null
                            try {
                                raf = java.io.RandomAccessFile(f, "r")
                                raf.seek(offset)
                                val avail = (raf.length() - offset)
                                    .coerceIn(0L, 262_144L).toInt()
                                val bytes = ByteArray(avail)
                                raf.readFully(bytes)
                                val lastNl = bytes.lastIndexOf(
                                    '\n'.code.toByte())
                                if (lastNl >= 0) {
                                    val text = String(bytes, 0,
                                        lastNl + 1, Charsets.UTF_8)
                                    offset += lastNl + 1
                                    for (line in text.lineSequence()) {
                                        if (line.isBlank()) continue
                                        val lvl =
                                            if (line.contains("error", true) ||
                                                line.contains("fail", true))
                                                "error" else "info"
                                        LogStore.add("NET",
                                            "Lantern(file): " +
                                                lanternLogLine(line),
                                            lvl)
                                    }
                                }
                            } finally {
                                try { raf?.close() }
                                catch (_: Throwable) {}
                            }
                        }
                        Thread.sleep(2_000)
                    } catch (_: Throwable) {
                        try { Thread.sleep(2_000) } catch (_: Throwable) {}
                    }
                }
            }.apply { isDaemon = true }.start()
            // v6.8.3 root causes (radiance source, pinned commit):
            // (1) IPC server was h2c-only vs our HTTP/1.1 client —
            // fixed in build-lantern.sh (SetHTTP1). (2) The single
            // connect POST fired before the socket existed, failed
            // silently and was never retried. Now: wait for IPC
            // readiness, POST with logging, poll status, re-POST on
            // failure while disconnected. POST blocks until the
            // tunnel is up (200) or errors (500); status polling
            // concurrently is safe upstream.
            val deadline = System.currentTimeMillis() +
                maxOf(deadlineMs, 180_000L)
            var ipcReady = false
            val connectInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
            var connectAttempts = 0
            var lastStatus = ""
            val lastConnectError = java.util.concurrent.atomic.AtomicReference("")
            var nextPostAt = 0L
            LogStore.net("لنترن: مرحله 1 — صبر برای آماده شدن هسته و کانفیگ…")
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    if (process === p) process = null
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ لنترن متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
                }
                val status = ipc(dir, "GET", "/vpn/status", null, 5_000)
                val exact = status?.second?.trim()?.trim('"')
                    ?.lowercase() ?: ""
                if (status != null && status.first == 200) {
                    if (!ipcReady) {
                        ipcReady = true
                        LogStore.net("لنترن: مرحله 2 — هسته آماده شد " +
                            "(وضعیت: $exact)؛ دستور اتصال فرستاده می‌شود")
                    }
                    if (exact != lastStatus) {
                        lastStatus = exact
                        LogStore.net("لنترن: وضعیت هسته = $exact")
                    }
                    if (exact == "connected" &&
                        Aether.socksReady(port, 800)) {
                        LogStore.net("SOCKS آماده شد روی پورت $port (Lantern)")
                        return@withContext Result.success(Unit)
                    }
                } else if (status != null && status.first == 503) {
                    // Socket up, backend not ready yet; keep waiting.
                    if (lastStatus != "503") {
                        lastStatus = "503"
                        LogStore.net("لنترن: هسته هنوز در حال آماده‌شدن است…")
                    }
                }
                // v6.8.4: deterministic core error (netlink ban)
                // will fail identically every retry; fail fast with
                // the real reason instead of 6 tries over ~3 min.
                if (lastConnectError.get().contains("netlink", true)) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "لنترن وصل نشد؛ هسته‌اش روی اندروید شروع " +
                                "نشد (محدودیت netlink اندروید). مشکل از " +
                                "اینترنت یا حساب تو نیست. لاگ را ببین."))
                }
                val now = System.currentTimeMillis()
                if (ipcReady && !connectInFlight.get() &&
                    exact != "connected" && exact != "connecting" &&
                    now >= nextPostAt && connectAttempts < 6) {
                    connectInFlight.set(true)
                    connectAttempts++
                    val attemptNo = connectAttempts
                    LogStore.net("لنترن: مرحله 3 — دستور اتصال " +
                        "(تلاش $attemptNo)…")
                    Thread {
                        val r = ipc(dir, "POST", "/vpn/connect",
                            "{\"tag\":\"auto\"}", 180_000)
                        if (r == null) {
                            lastConnectError.set("جوابی از هسته نیامد")
                            LogStore.error("NET",
                                "لنترن: دستور اتصال جواب نگرفت (تلاش $attemptNo)")
                        } else {
                            LogStore.net("لنترن: جواب دستور اتصال " +
                                "HTTP ${r.first} " + r.second.take(200))
                            if (r.first != 200) lastConnectError.set(
                                "HTTP ${r.first}: " + r.second.take(160))
                        }
                        connectInFlight.set(false)
                    }.apply { isDaemon = true }.start()
                    nextPostAt = now + 20_000L
                }
                delay(1_500L)
            }
            stop()
            Result.failure(IllegalStateException(when {
                !ipcReady ->
                    "لنترن وصل نشد؛ هسته‌اش آماده نشد (کانفیگ یا " +
                        "سوکت داخلی). لاگ را ببین و دوباره تلاش کن."
                lastConnectError.get().isNotBlank() ->
                    "لنترن وصل نشد؛ هسته دستور اتصال را قبول نکرد " +
                        "(${lastConnectError.get()}). لاگ را ببین."
                else ->
                    "لنترن در زمان مقرر وصل نشد؛ وضعیت آخر هسته: " +
                        "${lastStatus.ifBlank { "نامشخص" }}. " +
                        "اینترنت را عوض کن و دوباره تلاش کن."
            }))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ لنترن خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}

object Engines {
    val all: List<Engine> = listOf(
        AetherEngine, XrayEngine, SingBoxEngine,
        BrookEngine, AwgEngine, ChiselEngine,
        GephEngine, LanternEngine, TorClassic, FirefoxEngine,
        SoftEtherEngine, DnscryptEngine, I2pEngine, CottenEngine,
            )
    fun byId(id: EngineId): Engine = all.first { it.id == id }

    /** Generic binary engine for an engine string / method id, if any
     *  (v6.2 brook/chisel methods, whatever kind they carry). */
    fun genericFor(def: MethodDef): GenericBinaryEngine? = when {
        def.engine == "brook" || def.id == "brook" -> BrookEngine.impl
        def.engine == "chisel" || def.id == "chisel" -> ChiselEngine.impl
        else -> null
    }

    /** Which engine a method runs on (explicit field wins, else by kind). */
    fun forMethod(def: MethodDef): EngineId = when {
        // v6 method ids route by id first, whatever kind the catalog uses.
        def.id in listOf("hysteria2", "tuic", "shadowtls", "naiveproxy") -> EngineId.SINGBOX
        def.id == "aethon_config" -> EngineId.AETHER
        def.id == "dns_changer" -> EngineId.XRAY
        def.id == "dnscrypt" -> EngineId.DNSCRYPT
        def.id == "i2p" -> EngineId.I2P
        def.id == "cotten_dns" -> EngineId.COTTEN
        def.engine == "brook" || def.id == "brook" -> EngineId.BROOK
        def.engine == "chisel" || def.id == "chisel" -> EngineId.CHISEL
        def.engine == "awg" || def.id == "amneziawg" -> EngineId.AWG
        def.engine == "geph" || def.id == "geph" -> EngineId.GEPH
        def.engine == "lantern" || def.id == "lantern" -> EngineId.LANTERN
        def.engine == "firefox" || def.id == "firefox" -> EngineId.FIREFOX
        def.id in listOf("tor", "tor_wg", "tor_masque",
            "tor_snowflake") &&
            Prefs.str("tor_country", "").isNotBlank() -> EngineId.TOR
        def.engine == "singbox" -> EngineId.SINGBOX
        def.engine == "xray" -> EngineId.XRAY
        def.engine == "aether" -> EngineId.AETHER
        else -> when (def.kind) {
            Kind.AETHER, Kind.AI, Kind.GAME -> EngineId.AETHER
            else -> EngineId.XRAY
        }
    }

    /**
     * AmneziaWG config detection: its obfuscation parameters (Jc/Jmin/
     * Jmax, S1-S4, H1-H4, I1-I5) need the AmneziaWG core (libawg.so,
     * v6.5.0). Outside the AmneziaWG protocol such a config must fail
     * honestly instead of being run as plain WireGuard.
     */
    fun isAmneziaConfig(text: String): Boolean =
        Regex("""(?im)^\s*(Jc|Jmin|Jmax|S[1-4]|H[1-4]|I[1-5])\s*=""")
            .containsMatchIn(text)

    /**
     * Engine for a user config: TUIC/AnyTLS/Hysteria links only sing-box
     * understands; the user's per-method choice (engine_<id>) wins when set.
     */
    fun forConfig(methodId: String, configText: String): EngineId {
        if (SingBox.isSingBoxOnlyLink(configText)) return EngineId.SINGBOX
        // XHTTP only exists on Xray; ss plugins only on sing-box.
        if (configText.contains("type=xhttp") ||
            configText.contains("type=splithttp")) return EngineId.XRAY
        if (configText.trim().startsWith("ss://") &&
            configText.contains("plugin=")) return EngineId.SINGBOX
        return when (Prefs.str("engine_$methodId", "")) {
            "singbox" -> EngineId.SINGBOX
            "xray" -> EngineId.XRAY
            else -> EngineId.XRAY
        }
    }

    fun stopAll(stillCurrent: () -> Boolean = { true }) {
        // One engine failing to stop must not leave the others running.
        // v6.11.3: generation guard before EVERY engine, so a stale
        // async stop can never kill a newer connect's core.
        for (e in all) {
            if (!stillCurrent()) return
            try { e.stop() } catch (_: Throwable) {}
        }
        if (!stillCurrent()) return
        try { Xray.stopExitHop() } catch (_: Throwable) {}
        // Firefox clean-exit bridge (Opera/VeePN as local SOCKS):
        // never leave it listening after disconnect/cleanup.
        try { FreeProxy.stopSocksBridge() } catch (_: Throwable) {}
        // v6.11.1 isolation: reap any helper that survived its parent
        // (classic tor / lyrebird / psiphon helpers). A leftover tor
        // kept eating bandwidth/CPU and holding ports, so every next
        // protocol connected weak or not at all. stopAll is only
        // called on cleanup/stop, never while a chain must stay live;
        // killOrphans still respects protected live pids.
        try { CoreProcesses.killOrphans() } catch (_: Throwable) {}
    }
    fun anyRunning(): Boolean = all.any { it.isRunning() }
    fun running(): Engine? = all.firstOrNull { it.isRunning() }
}
