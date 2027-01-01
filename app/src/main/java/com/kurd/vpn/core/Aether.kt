package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Runs the real aether core (CluvexStudio/Aether, AGPL-3.0, pinned v2.5.0)
 * as a child process from nativeLibraryDir (libaether.so, downloaded at
 * build time from the official GitHub release). It exposes a local SOCKS5;
 * the VpnService TUN is bridged to it by hev-socks5-tunnel.
 *
 * v5 fixes (see ROOT_CAUSE_FA.md):
 *  - Psiphon/Tor helpers ship as libpsiphon-tunnel-core.so / liblyrebird.so
 *    and their absolute paths are handed to the core via
 *    AETHER_PSIPHON_BIN / AETHER_TOR_PT / AETHER_NATIVE_LIB_DIR. No symlink
 *    in filesDir (aether never looked there; W^X forbids exec from there).
 *  - Psiphon chain binds the main port, the WARP hop moves to port+1
 *    (v4 bound both on the main port and the second listener died).
 *  - --ech takes a value: --ech auto with --ech-dns/--ech-domain.
 *    --api-host is only sent when the user explicitly set it, so the
 *    core's own API fallback chain stays alive.
 *  - Naming: --gool is WireGuard-over-MASQUE; classic WARP-in-WARP is
 *    --gool-classic. Register uses the same mapping.
 *  - Manual config is real: exit-node/finalMask/dialMode run through an
 *    Xray secondary-socks hop on port+3 (--upstream), scan parses the
 *    found endpoint into the address/port fields, register runs in a
 *    separate folder and only replaces keys atomically on success.
 */
object Aether {
    /** Current official Snowflake builtin bridge lines (Tor snowflake
     *  client example, updated 2026-12-16; the old netlify/vuejs broker
     *  front stopped answering on akma's phone, v6.11.7 log). Both lines
     *  are passed; a custom line in settings overrides them. */
    val SNOWFLAKE_BRIDGES = listOf(
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,cdn.kde.org,www.phpmyadmin.net ice=stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302,stun:stun.nextcloud.com:443,stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 utls-imitate=hellorandomizedalpn",
        "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,cdn.kde.org,www.phpmyadmin.net ice=stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302,stun:stun.nextcloud.com:443,stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 utls-imitate=hellorandomizedalpn",
    )
    const val SNOWFLAKE_BRIDGE =
        "snowflake 192.0.2.3:80 " +
        "2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
        "fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
        "url=https://1098762253.rsc.cdn77.org/ " +
        "fronts=app.datapacket.com,cdn.kde.org,www.phpmyadmin.net " +
        "ice=stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302,stun:stun.nextcloud.com:443,stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478," +
        "stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478," +
        "stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478," +
        "stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 " +
        "utls-imitate=hellorandomizedalpn"

    @Volatile private var process: Process? = null
    @Volatile private var beastLosers: List<Process> = emptyList()
    @Volatile private var scanProcess: Process? = null
    @Volatile private var registerProcess: Process? = null
    @Volatile private var scanCancelled = false
    @Volatile private var psiphonReady = false
    @Volatile var lastCommand: String = ""
        private set

    fun binary(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libaether.so")
    fun psiphonBin(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libpsiphon-tunnel-core.so")
    fun torPt(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "liblyrebird.so")
    fun isInstalled(ctx: Context): Boolean = binary(ctx).exists() && binary(ctx).length() > 100_000
    fun isRunning(): Boolean = process?.isAlive == true
    fun isBusy(): Boolean = isRunning() || scanProcess?.isAlive == true ||
        registerProcess?.isAlive == true

    private fun workDir(ctx: Context): File = File(ctx.filesDir, "aether").apply { mkdirs() }
    private fun renewalDir(ctx: Context): File =
        File(ctx.filesDir, "aether-renewal").apply { mkdirs() }

    /** Key status lines (never the private key): device id head + IPs. */
    fun keyStatusLines(ctx: Context): List<String> {
        val files = listOf(
            "WireGuard" to "aether-wg.toml",
            "WireGuard داخلی" to "aether-wg-secondary.toml",
            "MASQUE" to "aether-masque.toml",
            "MASQUE داخلی" to "aether-masque-secondary.toml",
            "WireGuard روی MASQUE" to "aether-masque-gool.toml")
        return files.map { (label, name) ->
            val f = File(workDir(ctx), name)
            if (!f.exists()) "$label: کلیدی نیست؛ در اولین اسکن یا اتصال ثبت می‌شود"
            else {
                val text = try { f.readText() } catch (_: Exception) { "" }
                fun field(k: String): String =
                    Regex("""(?m)^$k\s*=\s*"?([^"\n]+)"?""")
                        .find(text)?.groupValues?.get(1)?.trim() ?: ""
                val id = field("device_id").take(8)
                val v4 = field("ipv4").ifBlank { field("address") }
                val v6 = field("ipv6")
                "$label: کلید هست" +
                    (if (id.isNotBlank()) " · $id" else "") +
                    (if (v4.isNotBlank()) " · $v4" else "") +
                    (if (v6.isNotBlank()) " · $v6" else "")
            }
        }
    }

    fun hasKeyFor(ctx: Context, proto: String): Boolean {
        val names = when (proto) {
            "wg" -> listOf("aether-wg.toml")
            "wiw" -> listOf("aether-wg.toml", "aether-wg-secondary.toml")
            "mim" -> listOf("aether-masque.toml", "aether-masque-secondary.toml")
            "wgmasque", "gool" ->
                listOf("aether-masque.toml", "aether-masque-gool.toml")
            else -> listOf("aether-masque.toml")
        }
        return names.all { File(workDir(ctx), it).exists() }
    }

    /** Clear Psiphon cached data (not WARP identities). */
    fun clearPsiphonData(ctx: Context): Boolean {
        if (isBusy()) return false
        var removed = false
        workDir(ctx).walkTopDown().forEach { f ->
            if (f.isFile && f.name.contains("psiphon", true)) {
                if (f.delete()) removed = true
            }
        }
        LogStore.net(if (removed) "دادهٔ سایفون پاک شد ✅"
            else "دادهٔ ذخیره‌شدهٔ سایفون پیدا نشد")
        return true
    }

    /** wifi / cell / other — same key the service uses for mae_best. */
    fun networkKey(ctx: Context): String = try {
        val cm = ctx.getSystemService(
            android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "none"
            caps.hasTransport(
                android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(
                android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            else -> "other"
        }
    } catch (_: Throwable) { "other" }

    @Volatile private var spawnNetworkKey: String = "other"

    /**
     * v6.11.12 gateway cache: the last gateway/endpoint the core
     * itself selected on this network type, saved from its log lines
     * in pumpLog. Manual connect tries it first with a short deadline
     * (--peer); on failure the cache is cleared and the full balanced
     * scan runs as attempt 2, so a dead cached gateway (they died
     * quickly on akma's network) costs ~25s, never the whole connect.
     * kind = "masque" or "wg". Fresh for 12h.
     */
    /** Generic endpoint cache key: "<prefix>_<kind>_<net>". */
    fun endpointCacheKey(prefix: String, kind: String, net: String):
        String = "${prefix}_${kind}_$net"

    /** Generic cached endpoint (ip:port) for [prefix]/[kind] on
     *  network [net], fresh for [ttlMs]; null when absent, stale
     *  or not a real ip:port. Other engines can reuse this with
     *  their own prefix instead of inventing new pref keys. */
    fun cachedEndpoint(
        prefix: String, kind: String, net: String,
        ttlMs: Long = 12L * 3600_000L,
    ): String? {
        val key = endpointCacheKey(prefix, kind, net)
        val ep = Prefs.str(key, "").trim()
        val age = System.currentTimeMillis() -
            Prefs.long("${key}_at", 0L)
        return if (ep.isNotBlank() && ipPort(ep) &&
            age in 0L..ttlMs) ep else null
    }

    fun clearCachedEndpoint(prefix: String, kind: String,
                            net: String) {
        val key = endpointCacheKey(prefix, kind, net)
        Prefs.setStr(key, "")
        Prefs.setLong("${key}_at", 0L)
    }

    /** Save a proven endpoint; invalid values are ignored. */
    fun saveCachedEndpoint(
        prefix: String, kind: String, net: String, ep: String,
    ) {
        if (!ipPort(ep)) return
        val key = endpointCacheKey(prefix, kind, net)
        Prefs.setStr(key, ep)
        Prefs.setLong("${key}_at", System.currentTimeMillis())
    }

    fun cachedGateway(kind: String, net: String): String? =
        cachedEndpoint("last_gw", kind, net)

    fun clearCachedGateway(kind: String, net: String) =
        clearCachedEndpoint("last_gw", kind, net)

    /** Public save for the gateway cache (same keys as before). */
    fun saveCachedGateway(kind: String, net: String, ep: String) =
        saveCachedEndpoint("last_gw", kind, net, ep)

    private fun saveGateway(kind: String, ep: String) {
        if (!ipPort(ep)) return
        val net = spawnNetworkKey
        if (Prefs.str("last_gw_${kind}_$net", "") != ep) {
            LogStore.net("دروازهٔ سالم برای اتصال سریع بعدی ذخیره شد ($kind/$net): $ep")
        }
        saveCachedGateway(kind, net, ep)
        // v6.13.62 endpoint history (last 8, newest first) for the
        // Aether panel + one-tap fast reconnect from history.
        val hk = "gw_history_${kind}_$net"
        val old = Prefs.str(hk, "").split(",").filter { it.isNotBlank() }
        Prefs.setStr(hk, (listOf(ep) + old.filter { it != ep })
            .take(8).joinToString(","))
    }

    fun gatewayHistory(kind: String, net: String): List<String> =
        Prefs.str("gw_history_${kind}_$net", "").split(",")
            .filter { it.isNotBlank() }

    /** Log helper presence so a missing helper is visible, not guessed. */
    fun logHelpers(ctx: Context) {
        for (f in listOf(binary(ctx), psiphonBin(ctx), torPt(ctx))) {
            LogStore.net("هسته/کمکی: ${f.name} " +
                if (f.exists()) "${f.length() / 1024}KB" else "نیست ❌")
        }
    }

    private fun hostLike(v: String): Boolean =
        v.matches(Regex("""^[A-Za-z0-9._\-]{1,253}$"""))

    private fun ipPort(v: String): Boolean {
        val host = v.substringBeforeLast(":").trim('[', ']')
        val port = v.substringAfterLast(":").toIntOrNull() ?: return false
        if (port !in 1..65535) return false
        return host.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) ||
            host.contains(":")
    }

    private fun hostPort(v: String): Boolean {
        val host = v.substringBeforeLast(":").trim('[', ']')
        val port = v.substringAfterLast(":").toIntOrNull() ?: return false
        return port in 1..65535 && (hostLike(host) || host.contains(":"))
    }

    /** TLS fingerprint -> real core TLS flags (our own values). */
    fun fingerprintArgs(fpIn: String): List<String> {
        val shuffle = fpIn.endsWith("_shuffle")
        val fp = fpIn.removeSuffix("_shuffle")
        val base = when (fp) {
        "chrome120" -> listOf(
            "--tls-groups", "X25519:P-256:P-384",
            "--tls-cert-compression", "brotli", "--tls-alps", "old",
            "--enable-grease-sigalgs")
        "firefox" -> listOf(
            "--tls-groups", "X25519:P-256:P-384:P-521",
            "--tls-cert-compression", "zlib:brotli:zstd",
            "--enable-ech-grease")
        "python" -> listOf(
            "--tls-groups", "X25519:P-256:P-384",
            "--disable-ocsp-stapling",
            "--disable-sct", "--disable-session-ticket")
        "go" -> listOf(
            "--tls-groups", "X25519:P-256:P-384:P-521")
        else -> listOf(
            "--tls-groups", "X25519MLKEM768:X25519:P-256:P-384",
            "--tls-cert-compression", "brotli", "--tls-alps", "new",
            "--enable-grease-sigalgs", "--enable-ech-grease")
        }
        // PattNG 2026-12-23: normal fingerprints keep extension order
        // (SNI first, some firewalls need it); *_shuffle permutes.
        return if (shuffle) base
            else base + "--disable-extension-permutation"
    }

    private fun echArgs(prefix: String): List<String> {
        if (!Prefs.bool("${prefix}ech", false)) return emptyList()
        val dns = Prefs.str("${prefix}ech_dns", "udp://1.1.1.1").trim()
            .ifBlank { "udp://1.1.1.1" }
        val domain = Prefs.str("${prefix}ech_domain", "cloudflare-ech.com").trim()
            .ifBlank { "cloudflare-ech.com" }
        val args = mutableListOf("--ech", "auto")
        if (dns.matches(Regex("""^(udp|tcp|https)://[A-Za-z0-9._\-:/]+$"""))) {
            args += listOf("--ech-dns", dns)
        }
        if (hostLike(domain)) args += listOf("--ech-domain", domain)
        return args
    }

    private fun fragmentArgs(
        prefix: String, defaultOn: Boolean = false,
        exact: Boolean = false,
    ): List<String> {
        // v6.11.8: MASQUE/H2 fragments by default (akma's v6.11.7 logs:
        // every MASQUE gateway scan died with the whole ClientHello and
        // www.cloudflare.com SNI in cleartext). An explicit user switch
        // (either key ever written) still wins over the default.
        val explicit = Prefs.has("${prefix}fragment") ||
            Prefs.has("fragment_hello")
        val on = if (exact) Prefs.bool("${prefix}fragment", false)
            else if (explicit)
            Prefs.bool("${prefix}fragment", Prefs.bool("fragment_hello", false))
        else defaultOn
        if (!on) return emptyList()
        val args = mutableListOf("--fragment")
        val size = if (!exact && Prefs.bool("masque_v2", false)) "5-10"
            else Prefs.str("${prefix}fragment_size", "").trim()
            .ifBlank { if (exact) "" else "8-16" }
        val delayV = if (!exact && Prefs.bool("masque_v2", false)) "5-15"
            else Prefs.str("${prefix}fragment_delay", "").trim()
            .ifBlank { if (!exact && defaultOn) "2-10" else "" }
        fun rangeOk(v: String, lo: Int, hi: Int): Boolean {
            if (!v.matches(Regex("""^\d+(-\d+)?$"""))) return false
            val a = v.substringBefore("-").toIntOrNull() ?: return false
            val b = v.substringAfter("-", v).toIntOrNull() ?: return false
            return a in lo..hi && b in lo..hi && a <= b
        }
        if (rangeOk(size, 1, 4096)) args += listOf("--fragment-size", size)
        if (rangeOk(delayV, 0, 1000)) args += listOf("--fragment-delay", delayV)
        return args
    }

    /** API flags. Blank = send nothing, the core falls back by itself. */
    private fun apiArgs(prefix: String = "aether_"): List<String> {
        val args = mutableListOf<String>()
        val apiAddress = Prefs.str("${prefix}api_address", "").trim()
        if (apiAddress.isNotEmpty() && (hostLike(apiAddress) || ipPort(apiAddress))) {
            args += listOf("--api-address", apiAddress)
        }
        val apiSni = Prefs.str("${prefix}api_sni", "").trim()
        if (apiSni.isNotEmpty() && hostLike(apiSni)) args += listOf("--api-sni", apiSni)
        val apiHost = Prefs.str("${prefix}api_host", "").trim()
        if (apiHost.isNotEmpty() && apiHost != "api.devices.cloudflare.com" &&
            hostLike(apiHost)) {
            args += listOf("--api-host", apiHost)
        }
        return args
    }

    private fun coreProtocol(protocol: String): Pair<String, Boolean> = when (protocol) {
        "wg" -> "wg" to false
        "mim" -> "mim" to false
        "wiw" -> "gool" to true
        "wgmasque", "gool" -> "gool" to false
        else -> "masque" to false
    }

    private fun masqueFamily(protocol: String): Boolean =
        protocol in listOf("masque", "mim", "wgmasque", "gool")

    /**
     * Build the real aether command line.
     * Port map (P = main, hev-facing): chain exit (Psiphon/Tor) takes P,
     * the WARP hop P+1, a second chain P+2, P+3 is the manual exit hop.
     * ONLY modes are the opposite (akma's v6.11.7 logs): the core's
     * --bind is the main SOCKS ("127.0.0.1:10809 leaves through
     * psiphon/tor"); --psiphon-bind/--tor-bind belong to chain/reverse
     * only and are omitted entirely in only mode, --bind takes P.
     * No two listeners ever share a port.
     */
    fun buildArgs(
        ctx: Context, method: Method, country: String, port: Int,
        aiMode: Boolean = false, gameMode: Boolean = false,
        manual: Boolean = false, forceH2: Boolean? = null,
        scanVariant: Boolean = false,
        scanOverride: String? = null,
        psiphonTransportOverride: String? = null,
        psiphonModeOverride: String? = null,
        torModeOverride: String? = null,
        peerOverride: String? = null,
        torBridgeLines: List<String> = emptyList(),
        handshakeVia: String? = null,
        exitLocOverride: String? = null,
        wayoutProfile: Boolean = false,
    ): List<String> {
        val args = mutableListOf(binary(ctx).absolutePath)
        val bindHost = if (Prefs.lanShare && !scanVariant) "0.0.0.0" else "127.0.0.1"
        val (coreProto, classic) = coreProtocol(method.protocol)
        args += listOf("--protocol", coreProto)
        if (classic) args += "--gool-classic"
        val scanModes = listOf("turbo", "balanced", "thorough", "verified", "ironclad")
        val scan = when {
            // v6.7.1 game: balanced keeps the lowest-RTT gateway;
            // turbo took the first answer and hurt ping.
            handshakeVia != null -> "balanced"
            gameMode -> "balanced"
            scanOverride in scanModes -> scanOverride!!
            // v6.11.8: turbo MASQUE scan = 2100 candidates x 7 ports in
            // 45s (v6.11.7 log) and found no gateway on akma's network;
            // that burst itself looks like scanning to the filter. Cap
            // the MASQUE family at balanced on the first attempt (the
            // recovery attempt already retries thorough). Manual mode
            // and an explicit scanOverride keep the user's choice.
            masqueFamily(method.protocol) && !manual &&
                Prefs.scanMode == "turbo" -> "balanced"
            Prefs.scanMode in scanModes -> Prefs.scanMode
            else -> "balanced"
        }
        args += listOf("--scan", scan) // scan_mode=${Prefs.scanMode} applied
        // v6.8.3: KURD BRIDGE entry uses v4 like the proven cards; forcing
        // "both" doubled the scan pool with dead v6 candidates.
        args += listOf("--ip", when (Prefs.str("ip_version", "v4")) {
            "v6" -> "v6"; "both" -> "both"; else -> "v4"
        })
        args += if (scanVariant || handshakeVia != null || gameMode)
            "--no-quick-reconnect" else "--quick-reconnect"
        // Handshake-via is HTTP/3 only (official aether v2.5.0).
        val exitHop = manual && Prefs.str("aether_exit_node", "").isNotBlank()
        val h2 = if (exitHop) true else if (handshakeVia != null) false else forceH2 ?: if (manual) {
            Prefs.str("aether_manual_transport",
                if (Prefs.bool("masque_h2", true)) "h2" else "h3") == "h2"
        } else Prefs.bool("masque_h2", true)
        val noize = Prefs.str("aether_noize", "auto")
        // v5.1: normal methods stay minimal like the proven wg+psiphon path;
        // extra TLS/noize/SNI flags only in manual mode (they broke MASQUE).
        if (manual && !masqueFamily(method.protocol) &&
            noize in listOf("off", "light", "firewall", "balanced", "gfw", "aggressive")) {
            args += listOf("--noize", noize)
        }
        if (masqueFamily(method.protocol)) {
            val sni = Prefs.str("aether_masque_sni",
                "www.chess.com,chatgpt.com").trim()
                .ifBlank { "www.chess.com,chatgpt.com" }
            val names = sni.split(",").map { it.trim() }
                .filter { hostLike(it) && !it.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) }
                .distinct()
            if (manual && sni.equals("auto", true)) {
                // auto = core's own Cloudflare names: send no flag.
            } else if (manual && names.isNotEmpty()) {
                args += listOf("--masque-sni", names.joinToString(","))
            } else if (wayoutProfile) {
                // KURD BRIDGE entry profile unchanged (proven): rotating
                // Cloudflare SNI pool, never www.cloudflare.com first.
                val idx = (System.currentTimeMillis() / 60000 % 4).toInt()
                val pool = listOf("cdn.cloudflare.com","cloudflare-ech.com",
                    "www.cloudflare.net","one.one.one.one")
                args += listOf("--masque-sni",
                    (pool.drop(idx)+pool.take(idx)).joinToString(","))
                args += fingerprintArgs("chrome120")
            } else {
                // v6.11.9: non-Cloudflare SNI list. The core's auto
                // list (www.cloudflare.com first, all Cloudflare
                // names) found no gateway in every v6.11.7 scan;
                // chatgpt.com is the documented manual-config default
                // in our own reference notes; on akma's phone the
                // gateway that answered used www.chess.com, so chess
                // goes first (v6.11.10), chatgpt.com second. A
                // custom manual SNI above still wins. ECH stays off:
                // the MASQUE endpoint does not accept it.
                // v6.13.6 (akma): clean-SNI rotation learned from
                // Bridge — chess stays first unless recently cut,
                // then finder-clean names follow (MasqueSni).
                args += listOf("--masque-sni", MasqueSni.orderArg())
                // Manual mode adds its own chosen fingerprint below;
                // sending both would duplicate the TLS flags.
                if (!manual) args += fingerprintArgs("chrome120")
            }
            if (!wayoutProfile && handshakeVia == null) {
                // v6.11.9: default firewall noize already failed on
                // akma's network; gfw is the documented next step, on
                // both the H2 first attempt and the H3 retry. A manual
                // explicit noize choice still wins.
                if (manual) {
                    if (!h2 && noize in listOf("off", "light", "firewall",
                            "balanced", "gfw", "aggressive"))
                        args += listOf("--noize", noize)
                } else args += listOf("--noize", "gfw")
            }
            if (h2) {
                args += "--h2"
                if (!wayoutProfile) args += fragmentArgs("aether_",
                    defaultOn = true, exact = false)
            } else if (wayoutProfile) {
                // Real STUN opener on the MASQUE flow itself (aether
                // --opener), not a side socket. No --h3 flag: H3 is
                // the default carrier in the proven profile.
                args += listOf("--opener", "stun")
            } else {
                args += "--h3"
                // v6.11.8: H3 retry gets the STUN opener by default
                // (same proven KURD BRIDGE entry trick); an explicit user
                // opener choice (stun/quic-v2/off) is respected.
                // Handshake-via game path is left exactly as it was.
                val opener = Prefs.str("aether_opener", "auto")
                when {
                    opener in listOf("stun", "quic-v2", "off") ->
                        args += listOf("--opener", opener)
                    !manual && handshakeVia == null ->
                        args += listOf("--opener", "stun")
                }
            }
            if (manual) {
                args += echArgs("aether_")
                args += fingerprintArgs(Prefs.str("aether_fingerprint", "chrome120"))
            }
        }
        if (manual) {
            val dns = Prefs.str("aether_dns", "").trim()
            if (dns.isNotEmpty() && dns.matches(Regex("""^[A-Za-z0-9._\-:/]+$"""))) {
                args += listOf("--dns", dns)
            }
            val exitLoc = Prefs.str("aether_exit_loc", "").trim().uppercase()
            if (exitLoc.matches(Regex("""^!?[A-Z]{2}(,!?[A-Z]{2})*$"""))) {
                args += listOf("--exit-loc", exitLoc)
            }
        }
        when (method.protocol) {
            "wiw" -> {
                val outer = Prefs.str("aether_outer", "").trim()
                val inner = Prefs.str("aether_inner", "").trim()
                if (!scanVariant && hostPort(outer) && hostPort(inner) &&
                    outer.substringBeforeLast(":") != inner.substringBeforeLast(":")) {
                    args += listOf("--wiw-outer", outer, "--wiw-inner", inner)
                } else args += "--wiw-scan"
            }
            "mim" -> {
                val outer = Prefs.str("aether_outer", "").trim()
                val inner = Prefs.str("aether_inner", "").trim()
                if (!scanVariant && hostPort(outer) && hostPort(inner) &&
                    outer.substringBeforeLast(":") != inner.substringBeforeLast(":")) {
                    args += listOf("--mim-outer", outer, "--mim-inner", inner)
                } else args += "--mim-scan"
            }
            "wgmasque", "gool" -> {
                val inner = Prefs.str("aether_gool_peer", "").trim()
                if (hostPort(inner)) args += listOf("--gool-peer", inner)
                val nat64 = Prefs.str("aether_nat64", "").trim()
                val natOk = nat64.equals("off", true) ||
                    nat64.split(",").all { part ->
                        val t = part.trim().uppercase()
                        t in listOf("NL", "GB", "FI", "US") ||
                            part.trim().matches(Regex("""^[0-9A-Fa-f:]+/96$"""))
                    }
                if (nat64.isNotEmpty() && natOk)
                    args += listOf("--nat64", nat64.lowercase())
            }
        }
        // v5.1: scanned peer belongs to the manual config only; applying a
        // stale WireGuard endpoint to MASQUE/other methods broke them.
        if (!peerOverride.isNullOrBlank() && !scanVariant &&
            method.protocol !in listOf("wiw", "mim")) {
            // Explicit peer for this connection only (clean_ip scan):
            // never written over the user's manual peer fields here.
            if (ipPort(peerOverride)) args += listOf("--peer", peerOverride)
            else LogStore.error("NET",
                "نشانی سرور (peer) درست نیست و فرستاده نشد: $peerOverride")
        } else if (manual && !scanVariant && method.protocol !in listOf("wiw", "mim")) {
            val peer = peerFromPrefs()
            if (peer.isNotEmpty()) {
                if (ipPort(peer)) args += listOf("--peer", peer)
                else LogStore.error("NET",
                    "نشانی سرور (peer) باید آی‌پی:پورت باشد و فرستاده نشد: $peer")
            }
        }
        var psiMode = if (method.psiphon) "chain" else "off"
        var torMode = if (method.tor) "chain" else "off"
        if (manual) {
            psiMode = manualMode("aether_manual_psiphon")
            torMode = manualMode("aether_manual_tor")
        }
        // Aethon-style explicit Psiphon mode (chain/only/reverse/off).
        if (psiphonModeOverride in listOf("off", "chain", "only", "reverse")) {
            psiMode = psiphonModeOverride!!
        }
        if (torModeOverride in listOf("off", "chain", "only", "reverse")) {
            torMode = torModeOverride!!
        }
        if (scanVariant) {
            if (psiMode in listOf("chain", "only")) psiMode = "off"
            if (torMode in listOf("chain", "only")) torMode = "off"
        }
        var next = port + 1
        var psiPort = -1
        var torPort = -1
        var mainTaken = false
        // Chain (phone-proven, unchanged): chain exit on P, WARP hop
        // next. Only: core --bind is the main SOCKS on P and no
        // psiphon/tor bind flag is sent at all.
        if (psiMode == "chain") { psiPort = port; mainTaken = true }
        if (torMode == "chain") {
            if (!mainTaken) { torPort = port; mainTaken = true }
            else torPort = next++
        }
        val corePort = if (mainTaken) next++ else port
        if (psiMode == "reverse") psiPort = 0
        if (torMode == "reverse") torPort = if (scanVariant) freePort() else next++
        if (scanVariant) {
            args += listOf("--bind", "127.0.0.1:0")
        } else {
            val coreHost = if (corePort == port) bindHost else "127.0.0.1"
            args += listOf("--bind", "$coreHost:$corePort")
        }
        // Manual handshake-via Psiphon country (PattNG): MASQUE H3
        // only, neither Psiphon nor Tor in only mode.
        val manualHandshake = if (manual && handshakeVia == null &&
            masqueFamily(method.protocol) && !h2 &&
            psiMode != "only" && torMode != "only")
            Prefs.str("aether_handshake_via", "").trim().uppercase()
                .takeIf { it in Catalog.psiphonRegions } else null
        if (psiMode != "off" || manualHandshake != null) {
            if (psiMode != "off") args += when (psiMode) {
                "reverse" -> "--psiphon-reverse"
                "only" -> "--psiphon-only"
                else -> "--psiphon"
            }
            if (psiMode != "off" && psiMode != "only") {
                val psiHost = if (psiPort == port) bindHost else "127.0.0.1"
                args += listOf("--psiphon-bind", "$psiHost:$psiPort")
            }
            // Country selection is real only here, and only for regions
            // Psiphon actually offers; anything else is not sent (the
            // service rejects it honestly before connecting).
            val region = if (aiMode) "US" else country.uppercase()
            if (psiMode != "off" && region in Catalog.psiphonRegions) {
                args += listOf("--psiphon-region", region)
            } else if (psiMode != "off" && region.isNotBlank()) {
                LogStore.error("NET",
                    "کشور $region در سایفون نیست و فرستاده نشد؛ کشور دیگری انتخاب کن.")
            }
            val transport = psiphonTransportOverride?.takeIf {
                it in listOf("auto", "cdn", "direct")
            } ?: Prefs.str("psiphon_transport", "auto")
            if (transport in listOf("auto", "cdn", "direct")) {
                args += listOf("--psiphon-mode", transport)
            }
            // Fresh shipped server entries on every Psiphon run,
            // not only manual/CDN: stale entries meek-timeout.
            args += listOf("--psiphon-server-entries", "shipped-list")
            if (manual || transport == "cdn") {
                val cdnIps = Prefs.str("aether_psiphon_cdn_ips", "").trim()
                if (cdnIps.isNotEmpty()) args += listOf("--psiphon-cdn-ips", cdnIps)
                val cdnSni = Prefs.str("aether_psiphon_cdn_sni", "").trim()
                if (cdnIps.isNotEmpty() && cdnSni.isNotEmpty() &&
                    cdnSni.split(",").all { hostLike(it.trim()) }) {
                    args += listOf("--psiphon-cdn-sni", cdnSni)
                }
                val cdnSets = Prefs.str("aether_psiphon_cdn_sets", "").trim()
                if (cdnSets.isNotEmpty() && transport != "direct")
                    args += listOf("--psiphon-cdn-sets", cdnSets)
                when (Prefs.str("aether_psiphon_tactics", "auto")) {
                    "off" -> args += listOf("--psiphon-tactics", "0")
                    "on" -> args += listOf("--psiphon-tactics", "1")
                }
            }
        }
        if (manualHandshake != null)
            args += listOf("--handshake-via", manualHandshake)
        if (torMode != "off") {
            args += when (torMode) {
                "reverse" -> "--tor-reverse"
                "only" -> "--tor-only"
                else -> "--tor"
            }
            if (torMode != "only") {
                args += listOf("--tor-bind", "127.0.0.1:$torPort")
            }
            if (torBridgeLines.isNotEmpty()) {
                // Tor+Snowflake / Tor+WebTunnel cards (v6.7.0): the
                // exact bridge line(s) for that transport.
                args += "--tor-bridges"
                torBridgeLines.forEach { args += listOf("--tor-bridge", it) }
            } else if (manual) {
                when (Prefs.str("aether_tor_bridges_mode", "auto")) {
                    "on" -> {
                        args += "--tor-bridges"
                        when (Prefs.str("aether_tor_bridge_source", "both")) {
                            "relays" -> args += "--tor-relays"
                        }
                    }
                    "off" -> args += "--no-tor-bridges"
                    "own" -> {
                        args += "--tor-bridges"
                        Prefs.str("aether_tor_bridge_lines", "").lines()
                            .map { it.trim().removePrefix("Bridge ").trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .take(6)
                            .forEach { args += listOf("--tor-bridge", it) }
                    }
                    else -> when (Prefs.str("aether_tor_bridge_source", "both")) {
                        "relays" -> args += "--tor-relays"
                    }
                }
            }
        }
        if (!exitLocOverride.isNullOrBlank() &&
            exitLocOverride.matches(Regex("""^!?[A-Z]{2}(,!?[A-Z]{2})*$"""))) {
            args += listOf("--exit-loc", exitLocOverride)
        }
        if (handshakeVia != null &&
            handshakeVia.startsWith("socks5://127.0.0.1:")) {
            // Handshake through a saved WireGuard config (helper SOCKS):
            // WARP exit takes that config's country, then direct.
            args += listOf("--handshake-via", handshakeVia)
        } else if (handshakeVia != null &&
            handshakeVia.uppercase() in Catalog.psiphonRegions) {
            // Start via Psiphon in that country, then QUIC migrates to
            // the direct line: exit stays that country, game UDP is
            // direct datagram, not Psiphon TCP chain.
            args += listOf("--handshake-via", handshakeVia.uppercase())
        }
        args += apiArgs()
        return args
    }

    private fun manualMode(key: String): String {
        val mode = Prefs.str("${key}_mode", "")
        if (mode in listOf("off", "chain", "reverse", "only")) return mode
        return if (Prefs.bool(key, false)) "chain" else "off"
    }

    private fun peerFromPrefs(): String {
        val addr = Prefs.str("aether_peer_addr", "").trim()
        val port = Prefs.str("aether_peer_port", "").trim()
        // Both fields or nothing: a stale aether_peer from another
        // config must never leak into a config with no address.
        return if (addr.isNotEmpty() && port.isNotEmpty())
            "$addr:$port" else ""
    }

    private fun freePort(): Int = try {
        ServerSocket(0).use { it.localPort }
    } catch (_: Exception) { 0 }

    fun manualMethod(): Method {
        val proto = when (Prefs.str("aether_manual_proto", "masque")) {
            "wg", "wiw", "mim", "wgmasque" -> Prefs.str("aether_manual_proto", "masque")
            "gool" -> "wgmasque"
            else -> "masque"
        }
        return Method(
            "manual", "Aether دستی", proto,
            psiphon = manualMode("aether_manual_psiphon") in listOf("chain", "only"),
            tor = manualMode("aether_manual_tor") in listOf("chain", "only"),
            udpFriendly = manualMode("aether_manual_psiphon") == "off" &&
                manualMode("aether_manual_tor") == "off",
        )
    }

    fun manualArgs(ctx: Context, scanVariant: Boolean = false): List<String> {
        val custom = Prefs.str("aether_custom_command", "").trim()
        if (custom.isNotEmpty() && !scanVariant) {
            val tokens = tokenize(custom)
            if (tokens.isNotEmpty()) {
                val rest = if (tokens.first() == "aether") tokens.drop(1) else tokens
                return listOf(binary(ctx).absolutePath) + rest
            }
        }
        return buildArgs(ctx, manualMethod(), Prefs.country, Prefs.localPort,
            manual = true, scanVariant = scanVariant)
    }

    fun tokenize(s: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (c in s) {
            when {
                quote != null -> if (c == quote) quote = null else cur.append(c)
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> if (cur.isNotEmpty()) {
                    out += cur.toString(); cur.clear()
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    fun displayCommand(ctx: Context, args: List<String>): String =
        args.joinToString(" ").replace(binary(ctx).absolutePath, "aether")

    fun registerValue(choice: String): String = when (choice) {
        "wg", "masque", "mim", "gool" -> choice
        "wiw", "gool-classic" -> "gool-classic"
        else -> "all"
    }

    fun registerArgs(choice: String): List<String> {
        val args = mutableListOf("--register", registerValue(choice))
        args += apiArgs("reg_")
        args += fragmentArgs("reg_", exact = true)
        args += echArgs("reg_")
        args += fingerprintArgs(Prefs.str("reg_fingerprint", "chrome"))
        return args
    }

    private fun spawn(ctx: Context, args: List<String>, dir: File = workDir(ctx)): Process {
        val pb = ProcessBuilder(args)
            .directory(dir)
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
        val env = pb.environment()
        env["HOME"] = dir.absolutePath
        env["TMPDIR"] = ctx.cacheDir.absolutePath
        env["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
        env["AETHER_NATIVE_LIB_DIR"] = ctx.applicationInfo.nativeLibraryDir
        env["AETHER_PSIPHON_BIN"] = psiphonBin(ctx).absolutePath
        env["AETHER_TOR_PT"] = torPt(ctx).absolutePath
        // v6.11.12: persistent arti (Tor) cache/data so bootstrap
        // does not restart from zero on every connect. Never wiped.
        val artiCache = File(dir, "arti-cache").apply { mkdirs() }
        val artiData = File(dir, "arti-data").apply { mkdirs() }
        env["XDG_CACHE_HOME"] = artiCache.absolutePath
        env["XDG_DATA_HOME"] = artiData.absolutePath
        spawnNetworkKey = networkKey(ctx)
        env["AETHER_CONFIG"] = File(dir, "aether.toml").absolutePath
        env["AETHER_WG_CONFIG"] = File(dir, "aether-wg.toml").absolutePath
        env["AETHER_MASQUE_CONFIG"] = File(dir, "aether-masque.toml").absolutePath
        return pb.start()
    }

    private fun pumpLog(p: Process, collect: MutableList<String>? = null) {
        Thread {
            // Snowflake broker spam (v6.11.7 log: hundreds of identical
            // offer/broker-failure lines) is collapsed in the visible
            // log: first line, then a count every 25. The collected
            // lines (scan/register parsing) stay complete.
            val spamCounts = mutableMapOf<String, Int>()
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (line.contains("psiphon is ready", true)) psiphonReady = true
                    // v6.11.12: remember the gateway the core selected
                    // (exact log formats parseScanLine already uses).
                    Regex("""selected MASQUE gateway\s+(\S+)""")
                        .find(line)?.let { saveGateway("masque", it.groupValues[1]) }
                    Regex("""gool ready: masque\s+(\S+) carries wireguard""")
                        .find(line)?.let { saveGateway("masque", it.groupValues[1]) }
                    Regex("""selected WireGuard endpoint\s+(\S+)""")
                        .find(line)?.let { saveGateway("wg", it.groupValues[1]) }
                    collect?.let { synchronized(it) {
                        it += line
                        while (it.size > 2_000) it.removeAt(0)
                    } }
                    val spamKey = when {
                        line.contains("[pt liblyrebird.so] broker failure") ->
                            "broker"
                        line.contains("[pt liblyrebird.so] offer created") ->
                            "offer"
                        else -> null
                    }
                    if (spamKey != null) {
                        val n = (spamCounts[spamKey] ?: 0) + 1
                        spamCounts[spamKey] = n
                        if (n > 1 && n % 25 != 0) return@forEachLine
                        if (n > 1) {
                            LogStore.add("NET",
                                "… snowflake $spamKey ×$n (خط‌های تکراری خلاصه شدند)",
                                "info")
                            return@forEachLine
                        }
                    }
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
        manual: Boolean = false, forceH2: Boolean? = null,
        deadlineMs: Long = 180_000,
        cancelled: () -> Boolean = { false },
        scanOverride: String? = null,
        psiphonTransportOverride: String? = null,
        psiphonModeOverride: String? = null,
        torModeOverride: String? = null,
        peerOverride: String? = null,
        torBridgeLines: List<String> = emptyList(),
        handshakeVia: String? = null,
        exitLocOverride: String? = null,
        wayoutProfile: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "هستهٔ aether داخل برنامه نیست (دانلود هنگام ساخت ناموفق بوده). اتصال برقرار نشد."))
        }
        stop()
        logHelpers(ctx)
        var args = if (manual) manualArgs(ctx) else
            buildArgs(ctx, method, country, port, aiMode, gameMode,
                forceH2 = forceH2, scanOverride = scanOverride,
                psiphonTransportOverride = psiphonTransportOverride,
                psiphonModeOverride = psiphonModeOverride,
                torModeOverride = torModeOverride,
                peerOverride = peerOverride,
                torBridgeLines = torBridgeLines,
                handshakeVia = handshakeVia,
                exitLocOverride = exitLocOverride,
                wayoutProfile = wayoutProfile)
        val manualHandshake = manual &&
            Prefs.str("aether_handshake_via", "").isNotBlank() &&
            Prefs.str("aether_exit_node", "").isBlank() &&
            Prefs.str("aether_final_mask", "").isBlank() &&
            Prefs.str("aether_dial_mode", "").isBlank()
        if (manual && "--upstream" !in args && !manualHandshake) {
            // Hop wait is sliced from this start's deadline (test cap):
            // never a fixed 15s on top of a 15s protocol budget.
            val hop = Xray.startExitHop(ctx, port + 3,
                Prefs.str("aether_exit_node", ""),
                Prefs.str("aether_final_mask", ""),
                Prefs.str("aether_dial_mode", ""),
                tcpUserTimeout = Prefs.str("aether_tcp_user_timeout", ""),
                targetStrategy = Prefs.str("aether_target_strategy", ""),
                deadlineMs = (deadlineMs / 3).coerceAtMost(15_000L))
            if (hop.isFailure) return@withContext hop
            args = args + listOf("--upstream", "socks5://127.0.0.1:${port + 3}")
        }
        lastCommand = displayCommand(ctx, args)
        LogStore.net("شروع هستهٔ aether: $lastCommand")
        val needPsiphon = method.psiphon ||
            psiphonModeOverride in listOf("chain", "only", "reverse") ||
            (manual && manualMode("aether_manual_psiphon") in listOf("chain", "only"))
        psiphonReady = false
        try {
            val p = spawn(ctx, args)
            process = p; CoreProcesses.protect(p)
            pumpLog(p)
            val deadline = System.currentTimeMillis() + deadlineMs
            var lastLog = 0L
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    return@withContext Result.failure(IllegalStateException(
                        "هستهٔ aether متوقف شد (کد ${p.exitValue()}). لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (socksReady(port, remainMs.coerceIn(50, 800).toInt()) &&
                    (!needPsiphon || psiphonReady)) {
                    LogStore.net("SOCKS آماده شد روی پورت $port" +
                        if (needPsiphon) " و سایفون آماده است" else "")
                    return@withContext Result.success(Unit)
                }
                if (needPsiphon &&
                    System.currentTimeMillis() - lastLog > 15_000) {
                    lastLog = System.currentTimeMillis()
                    LogStore.net("منتظر آماده‌شدن سایفون…")
                }
                delay(minOf(500L,
                    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
            }
            stop()
            Result.failure(IllegalStateException(
                if (needPsiphon && !psiphonReady)
                    "سایفون در این زمان آماده نشد. کشور یا حمل‌ونقل سایفون را عوض کن و لاگ را ببین."
                else "هسته در این زمان وصل نشد. روش یا شبکه را عوض کن."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "هستهٔ aether خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }


    /** Beast Mode (own code): CDN + direct + auto Psiphon-only
     *  attempts race in parallel; first with REAL traffic through
     *  its SOCKS wins, losers are killed. No fake ready. */
    suspend fun startBeast(
        ctx: Context, country: String, port: Int,
        deadlineMs: Long = 180_000,
        cancelled: () -> Boolean = { false },
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) return@withContext Result.failure(
            IllegalStateException("هستهٔ aether داخل برنامه نیست."))
        stop(); logHelpers(ctx)
        val parallel = Prefs.str("psiphon_beast_parallel", "3")
            .toIntOrNull()?.coerceIn(1, 6) ?: 3
        // Carrier underneath Psiphon (MASQUE H2 / WG WARP chain),
        // every shape distinct: no same retry in one run. Direct
        // Psiphon-only meek timed out on his line, so it is gone.
        val shapes = listOf(
            Triple("psiphon_masque", "cdn", 0),
            Triple("psiphon_wg", "direct", 20),
            Triple("psiphon_masque", "auto", 40),
            Triple("psiphon_wg", "cdn", 60),
            Triple("psiphon_masque", "direct", 80),
            Triple("psiphon_wg", "auto", 100),
        ).take(parallel)
        val racers = mutableListOf<Triple<String, Int, Process>>()
        try {
            for ((methodId, transport, off) in shapes) {
                val method = Catalog.method(methodId)
                val args = buildArgs(ctx, method, country, port + off,
                    psiphonTransportOverride = transport,
                    psiphonModeOverride = "chain")
                LogStore.net("Beast: تلاش $methodId/$transport " +
                    "(حامل زیر سایفون، سرور تازه) روی پورت ${port + off}")
                val dir = File(ctx.filesDir, "aether-beast-$off").apply { mkdirs() }
                // Fresh Psiphon datastore per racer: stale entries
                // and shared DB locks caused meek timeouts.
                dir.walkTopDown().filter {
                    it.name.contains("psiphon", true) ||
                    it.name.contains("datastore", true)
                }.sortedByDescending { it.path.length }
                    .forEach { it.deleteRecursively() }
                workDir(ctx).listFiles()?.filter { it.name.endsWith(".toml") }
                    ?.forEach { it.copyTo(File(dir, it.name), overwrite = true) }
                val proc = spawn(ctx, args, dir)
                CoreProcesses.protect(proc); pumpLog(proc)
                racers += Triple("$methodId/$transport", port + off, proc)
            }
            val deadline = System.currentTimeMillis() + deadlineMs
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) { racers.forEach {
                    CoreProcesses.killTree(it.third) }
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد")) }
                for ((transport, rPort, proc) in racers) {
                    if (!proc.isAlive) continue
                    if (!socksReady(rPort, 300)) continue
                    val ms = try {
                        NetTools.pingThroughSocks(rPort, timeoutMs = 5_000)
                    } catch (_: Throwable) { -1L }
                    if (ms > 0) {
                        LogStore.net("Beast: راه $transport برنده شد " +
                            "(ترافیک واقعی ${ms}ms)")
                        process = proc
                        beastLosers = racers.map { it.third }
                            .filter { it !== proc }
                        beastLosers.forEach { CoreProcesses.killTree(it) }
                        beastLosers = emptyList()
                        if (rPort == port)
                            return@withContext Result.success(Unit)
                        val bridged = SingBox.bridgeSocks(ctx, rPort, port,
                            cancelled, 20_000)
                        if (bridged.isFailure) stop()
                        return@withContext bridged
                    }
                }
                if (racers.none { it.third.isAlive }) break
                delay(400)
            }
            racers.forEach { CoreProcesses.killTree(it.third) }
            Result.failure(IllegalStateException(
                "Beast: هیچ راه سایفون در این زمان ترافیک واقعی نداد."))
        } catch (e: CancellationException) {
            racers.forEach { CoreProcesses.killTree(it.third) }; throw e
        } catch (t: Throwable) {
            racers.forEach { CoreProcesses.killTree(it.third) }
            Result.failure(IllegalStateException(
                "Beast خطای داخلی داد (${t.javaClass.simpleName}: ${t.message})"))
        }
    }

    fun stop() {
        beastLosers.forEach { CoreProcesses.killTree(it) }
        beastLosers = emptyList()
        try { SingBox.stopBridge() } catch (_: Throwable) {}
        val p = process
        if (p != null) {
            // Descendants (Psiphon/Tor helpers) first; the reference is
            // kept until the core is really dead so a later stop (or the
            // orphan sweep) can still kill it — never lose a live core.
            if (CoreProcesses.killTree(p) && process === p) process = null
        }
        try { Xray.stopExitHop() } catch (_: Throwable) {}
    }

    fun socksReady(port: Int, timeoutMs: Int = 800): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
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

    private fun liveConnection(): Boolean =
        isBusy() || VpnState.state.value in
            listOf(ConnState.CONNECTED, ConnState.CONNECTING, ConnState.PROXY)

    private suspend fun registerKeysOnce(ctx: Context, choice: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (!isInstalled(ctx)) return@withContext Result.failure(
                IllegalStateException("هستهٔ aether داخل برنامه نیست"))
            if (liveConnection()) return@withContext Result.failure(
                IllegalStateException("اول اتصال فعلی را قطع کن، بعد کلید تازه بگیر."))
            registerCancelled = false
            val port = Prefs.localPort
            val hop = Xray.startExitHop(ctx, port + 3,
                Prefs.str("reg_exit_node", ""),
                Prefs.str("reg_final_mask", ""),
                Prefs.str("reg_dial_mode", ""))
            if (hop.isFailure) return@withContext Result.failure(
                hop.exceptionOrNull() ?: IllegalStateException("هاپ خروجی شروع نشد"))
            try {
                val dir = renewalDir(ctx)
                dir.listFiles()?.forEach { it.delete() }
                val custom = Prefs.str("reg_custom_command", "").trim()
                var args = if (custom.isNotEmpty()) {
                    val tokens = tokenize(custom)
                    val rest = if (tokens.firstOrNull() == "aether")
                        tokens.drop(1) else tokens
                    listOf(binary(ctx).absolutePath) + rest
                } else listOf(binary(ctx).absolutePath) +
                    registerArgs(choice)
                if ("--log-level" !in args)
                    args = args + listOf("--log-level", "info")
                if ("--upstream" !in args) {
                    args = args + listOf("--upstream", "socks5://127.0.0.1:${port + 3}")
                }
                lastCommand = displayCommand(ctx, args)
                LogStore.net("گرفتن کلید تازهٔ WARP: $lastCommand")
                val lines = mutableListOf<String>()
                val p = spawn(ctx, args, dir)
                registerProcess = p; CoreProcesses.protect(p)
                pumpLog(p, lines)
                val carrier = args.any { it in listOf(
                    "--tor-reverse", "--psiphon-reverse") }
                val finished = p.waitFor(
                    if (carrier) 600 else 240, TimeUnit.SECONDS)
                if (!finished) {
                    CoreProcesses.killTree(p)
                    registerProcess = null
                    return@withContext Result.failure(IllegalStateException(
                        "گرفتن کلید در 4 دقیقه تمام نشد؛ کلید قبلی سالم ماند."))
                }
                registerProcess = null
                val ready = synchronized(lines) {
                    lines.any { it.contains("identities ready", true) }
                }
                if (registerCancelled && !ready) {
                    return@withContext Result.failure(IllegalStateException(
                        "گرفتن کلید لغو شد؛ کلید قبلی سالم ماند."))
                }
                if ((p.exitValue() != 0 && !registerCancelled) || !ready) {
                    return@withContext Result.failure(IllegalStateException(
                        "کلید تازه ساخته نشد (کد ${p.exitValue()})؛ کلید قبلی سالم ماند. لاگ را ببین."))
                }
                val files = when (registerValue(choice)) {
                    "wg" -> listOf("aether-wg.toml")
                    "masque" -> listOf("aether-masque.toml")
                    "gool-classic" -> listOf("aether-wg.toml", "aether-wg-secondary.toml")
                    "mim" -> listOf("aether-masque.toml", "aether-masque-secondary.toml")
                    "gool" -> listOf("aether-masque.toml", "aether-masque-gool.toml")
                    else -> listOf("aether-wg.toml", "aether-wg-secondary.toml",
                        "aether-masque.toml", "aether-masque-secondary.toml",
                        "aether-masque-gool.toml")
                }
                for (name in files) {
                    val f = File(dir, name)
                    if (!f.exists() || !f.readText().contains("device_id")) {
                        return@withContext Result.failure(IllegalStateException(
                            "کلید تازه کامل نیست ($name)؛ کلید قبلی سالم ماند."))
                    }
                }
                val work = workDir(ctx)
                for (name in files) {
                    val tmp = File(work, ".tmp-$name")
                    File(dir, name).copyTo(tmp, overwrite = true)
                    if (!tmp.renameTo(File(work, name))) {
                        tmp.copyTo(File(work, name), overwrite = true)
                        tmp.delete()
                    }
                }
                LogStore.net("کلید تازهٔ WARP ساخته و جایگزین شد ✅")
                Result.success("کلید تازه ساخته شد ✅")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(IllegalStateException(
                    "گرفتن کلید خطای داخلی داد (${t.javaClass.simpleName})؛ کلید قبلی سالم ماند."))
            } finally {
                registerProcess = null
                Xray.stopExitHop()
            }
        }

    /**
     * v6.13.44 (akma): WARP account-creation fallback. If making a
     * fresh WARP identity fails one way, try the next way by
     * itself: 1) current settings 2) small ClientHello fragments
     * 3) fragments + clean api SNI/host. User prefs are restored
     * afterwards; the old identity is never touched on failure
     * (registerKeysOnce only replaces on full success).
     */
    suspend fun registerKeys(ctx: Context, choice: String): Result<String> {
        val saved = listOf(
            "reg_fragment", "reg_fragment_size", "reg_fragment_delay",
            "reg_api_sni", "reg_api_host", "fragment_hello",
            "reg_fingerprint",
        ).associateWith { Prefs.str(it, "") }
        val savedBool = Prefs.bool("fragment_hello", false)
        val savedRegFragment = Prefs.bool("reg_fragment", false)
        val strategies: List<Pair<String, () -> Unit>> = listOf(
            "تنظیم فعلی" to {},
            "تکه‌تکه کوچک" to {
                Prefs.setBool("reg_fragment", true)
                Prefs.setStr("reg_fragment_size", "8-16")
                Prefs.setStr("reg_fragment_delay", "2-10")
            },
            "تکه‌تکه + SNI تمیز" to {
                Prefs.setBool("reg_fragment", true)
                Prefs.setStr("reg_fragment_size", "5-10")
                Prefs.setStr("reg_fragment_delay", "5-15")
                Prefs.setStr("reg_api_sni", "api.cloudflareclient.com")
                Prefs.setStr("reg_api_host", "api.cloudflareclient.com")
            },
            // v6.13.62: rotate TLS fingerprint when registration
            // is fingerprinted/blocked (NajiOne trick, own code).
            "چرخش اثر انگشت TLS" to {
                val cur = Prefs.str("reg_fingerprint", "chrome")
                Prefs.setStr("reg_fingerprint",
                    if (cur == "chrome120") "firefox" else "chrome120")
                Prefs.setBool("reg_fragment", true)
            },
        )
        var last: Result<String>? = null
        try {
            for ((i, strat) in strategies.withIndex()) {
                if (i > 0) LogStore.net(
                    "ساخت حساب WARP: راه ${i + 1} (${strat.first}) " +
                        "خودش امتحان می‌شود…")
                strat.second()
                val r = registerKeysOnce(ctx, choice)
                if (r.isSuccess) return r
                last = r
                val msg = r.exceptionOrNull()?.message ?: ""
                // Live connection / missing core: retrying other
                // strategies cannot help; stop honestly.
                if (msg.contains("قطع کن") || msg.contains("داخل برنامه نیست") ||
                    msg.contains("لغو شد"))
                    return r
            }
            return last ?: Result.failure(
                IllegalStateException("کلید تازه ساخته نشد"))
        } finally {
            saved.forEach { (k, v) ->
                if (k != "fragment_hello" && k != "reg_fragment")
                    Prefs.setStr(k, v)
            }
            Prefs.setBool("fragment_hello", savedBool)
            Prefs.setBool("reg_fragment", savedRegFragment)
        }
    }

    @Volatile private var registerCancelled = false
    fun cancelRegister() {
        registerCancelled = true
        val p = registerProcess
        if (p != null) Thread { CoreProcesses.killTree(p) }
            .apply { isDaemon = true }.start()
    }

    fun cancelScan() {
        scanCancelled = true
        // Tree-kill off the caller's thread (UI): descendants first.
        val p = scanProcess
        if (p != null) Thread { CoreProcesses.killTree(p) }
            .apply { isDaemon = true }.start()
    }

    suspend fun scanOnce(ctx: Context, timeoutMs: Long = 480_000): Result<String> =
        withContext(Dispatchers.IO) {
            if (!isInstalled(ctx)) return@withContext Result.failure(
                IllegalStateException("هستهٔ aether داخل برنامه نیست"))
            if (liveConnection()) return@withContext Result.failure(
                IllegalStateException("اول اتصال فعلی را قطع کن، بعد اسکن بزن."))
            val port = Prefs.localPort
            val hop = Xray.startExitHop(ctx, port + 3,
                Prefs.str("aether_exit_node", ""),
                Prefs.str("aether_final_mask", ""),
                Prefs.str("aether_dial_mode", ""),
                tcpUserTimeout = Prefs.str("aether_tcp_user_timeout", ""),
                targetStrategy = Prefs.str("aether_target_strategy", ""))
            if (hop.isFailure) return@withContext Result.failure(
                hop.exceptionOrNull() ?: IllegalStateException("هاپ خروجی شروع نشد"))
            try {
                scanCancelled = false
                var args = manualArgs(ctx, scanVariant = true) +
                    listOf("--log-level", "info")
                if ("--upstream" !in args) {
                    args = args + listOf("--upstream", "socks5://127.0.0.1:${port + 3}")
                }
                lastCommand = displayCommand(ctx, args)
                LogStore.net("اسکن سرور aether: $lastCommand")
                val lines = mutableListOf<String>()
                val p = spawn(ctx, args)
                scanProcess = p; CoreProcesses.protect(p)
                pumpLog(p, lines)
                val needAccept = Prefs.str("aether_exit_loc", "").isNotBlank()
                var pending: String? = null
                var found: String? = null
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline && found == null) {
                    if (scanCancelled) break
                    // Incremental: drain only NEW lines each poll.
                    // Re-scanning the whole collected log every
                    // 700ms was O(n^2) regex work on a weak phone.
                    // pumpLog appends under the same lock, so the
                    // drain loses nothing.
                    val snapshot = synchronized(lines) {
                        val fresh = lines.toList()
                        lines.clear()
                        fresh
                    }
                    for (line in snapshot) {
                        parseScanLine(line)?.let { ep ->
                            if (needAccept) pending = ep else found = ep
                        }
                        if (line.contains("exit location", true) &&
                            line.contains("accepted", true)) found = pending
                        if (line.contains("exit location", true) &&
                            line.contains("rejected", true)) pending = null
                        Regex("""server name\s+([A-Za-z0-9.\-]+\.[A-Za-z]{2,})""")
                            .find(line)?.let { m ->
                                if (line.contains("switching", true)) {
                                    Prefs.setStr("aether_masque_sni", m.groupValues[1])
                                    LogStore.net("نام سرور ماسک به ${m.groupValues[1]} عوض شد")
                                }
                            }
                    }
                    if (found != null) break
                    if (!p.isAlive) break
                    delay(700)
                }
                CoreProcesses.killTree(p)
                scanProcess = null
                val ep = found
                when {
                    scanCancelled -> Result.failure(IllegalStateException("اسکن لغو شد"))
                    ep == null -> Result.failure(IllegalStateException(
                        "سروری پیدا نشد. لاگ اسکن را ببین و دوباره امتحان کن."))
                    else -> {
                        writeScannedEndpoint(ep)
                        LogStore.net("اسکن موفق: $ep در فیلد نشانی/پورت نوشته شد ✅")
                        Result.success(ep)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(IllegalStateException(
                    "اسکن خطای داخلی داد (${t.javaClass.simpleName})"))
            } finally {
                scanProcess = null
                Xray.stopExitHop()
            }
        }

    private fun parseScanLine(line: String): String? {
        Regex("""selected MASQUE gateway\s+(\S+)""").find(line)
            ?.let { return it.groupValues[1] }
        Regex("""selected WireGuard endpoint\s+(\S+)""").find(line)
            ?.let { return it.groupValues[1] }
        Regex("""using cloudflare edge\s+(\S+)\s+\(outer\) and\s+(\S+)\s+\(inner\)""")
            .find(line)?.let { return "${it.groupValues[1]}|${it.groupValues[2]}" }
        Regex("""masque-in-masque ready:\s+(\S+)\s+\(outer\) and\s+(\S+)\s+\(inner\)""")
            .find(line)?.let { return "${it.groupValues[1]}|${it.groupValues[2]}" }
        Regex("""gool ready: masque\s+(\S+) carries wireguard""").find(line)
            ?.let { return it.groupValues[1] }
        return null
    }

    private fun writeScannedEndpoint(ep: String) {
        if (ep.contains("|")) {
            val (outer, inner) = ep.split("|", limit = 2)
            Prefs.setStr("aether_outer", outer)
            Prefs.setStr("aether_inner", inner)
        } else {
            Prefs.setStr("aether_peer_addr", ep.substringBeforeLast(":").trim('[', ']'))
            Prefs.setStr("aether_peer_port", ep.substringAfterLast(":"))
            Prefs.setStr("aether_peer", ep)
        }
    }

    suspend fun oneShot(
        ctx: Context, extraArgs: List<String>, timeoutMs: Long = 180_000,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) return@withContext Result.failure(
            IllegalStateException("هستهٔ aether داخل برنامه نیست"))
        if (liveConnection()) return@withContext Result.failure(
            IllegalStateException("اول اتصال فعلی را قطع کن."))
        val args = listOf(binary(ctx).absolutePath) + extraArgs
        lastCommand = displayCommand(ctx, args)
        LogStore.net("aether: $lastCommand")
        try {
            val p = spawn(ctx, args)
            val lines = mutableListOf<String>()
            pumpLog(p, lines)
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                CoreProcesses.killTree(p)
                return@withContext Result.failure(IllegalStateException("زمان تمام شد"))
            }
            if (p.exitValue() == 0) {
                Result.success(synchronized(lines) { lines.joinToString("\n") })
            } else Result.failure(
                IllegalStateException("aether با کد ${p.exitValue()} تمام شد"))
        } catch (e: CancellationException) { throw e
            } catch (t: Throwable) {
                Result.failure(IllegalStateException(
                    "aether خطای داخلی داد (${t.javaClass.simpleName})"))
            }
    }
}

object NetTools {
    data class ExitInfo(val ip: String, val loc: String, val warp: String)

    /** port > 0 = through the core SOCKS; port = 0 = direct connection. */
    private fun proxyFor(port: Int): Proxy =
        if (port > 0) Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        else Proxy.NO_PROXY

    /** One HTTPS probe; -1 when it does not answer in time. */
    private fun pingOne(port: Int, url: String, timeoutMs: Int): Long = try {
        val t0 = System.currentTimeMillis()
        if (port > 0) {
            val body = Pool.httpGetViaSocks(url, timeoutMs, port,
                probe = true)
            if (body != null) System.currentTimeMillis() - t0 else -1L
        } else {
        val conn = URL(url).openConnection(proxyFor(port)) as HttpsURLConnection
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.requestMethod = "HEAD"; conn.instanceFollowRedirects = false
        conn.connect()
        val code = conn.responseCode
        conn.disconnect()
        val ok = if (url.contains("generate_204")) code == 204 || code == 200
            else code in 200..399
        if (ok) System.currentTimeMillis() - t0 else -1L
        }
    } catch (_: Exception) { -1L }

    /**
     * Real ping through the tunnel (v6.3.0 fix): the old probe raced
     * THREE different endpoints in parallel and took the median, so the
     * number mixed three different servers/distances and the parallel
     * TLS handshakes slowed each other on a weak phone — half the card
     * pings looked wrong to akma. Now ONE endpoint is probed three
     * times in a row; the first sample (DNS + SOCKS + TLS warm-up) is
     * discarded when later samples answer, and the median of the warm
     * samples is the ping. If that endpoint never answers, the other
     * endpoints are tried once each. -1 only when NONE answer.
     * An explicit [url] still probes exactly that URL (warm-up + median).
     */
    /** ONE generate_204 probe through the SOCKS, no warm-up
     *  samples, no retry (fast Outline key test profile). */
    suspend fun probeOnce(
        port: Int, timeoutMs: Int = 4_000,
    ): Long = withContext(Dispatchers.IO) {
        pingOne(port, "https://www.gstatic.com/generate_204",
            timeoutMs.coerceIn(500, 10_000))
    }

    /** ONE probe of ONE url through SOCKS (Tor proof rotates
     *  light endpoints itself instead of 3 sequential 10s
     *  timeouts inside one attempt). */
    suspend fun probeUrl(
        port: Int, url: String, timeoutMs: Int = 15_000,
    ): Long = withContext(Dispatchers.IO) {
        pingOne(port, url, timeoutMs.coerceIn(800, 30_000))
    }

    suspend fun pingThroughSocks(
        port: Int, url: String = "https://www.gstatic.com/generate_204",
        timeoutMs: Int = 10_000,
    ): Long = withContext(Dispatchers.IO) {
        val perSample = timeoutMs.coerceIn(800, 25_000)
        val primary = pingOne(port, url, perSample)
        if (primary < 0) {
            if (url != "https://www.gstatic.com/generate_204")
                return@withContext -1L
            for (ep in listOf(
                "https://cp.cloudflare.com/generate_204",
                "https://www.google.com/generate_204",
            )) {
                val ms = pingOne(port, ep, perSample)
                if (ms >= 0) return@withContext ms
            }
            return@withContext -1L
        }
        // Warm median: the first sample paid DNS + SOCKS + TLS
        // warm-up, so take up to two more samples on the SAME
        // endpoint and return their median (mean of two). The
        // extra budget is bounded so proof paths are not slowed
        // much; if warm samples fail, the primary still counts
        // as proof. A very slow primary (Tor) skips warm samples
        // instead of doubling an already long wait.
        if (primary > 4_000) return@withContext primary
        val warm = mutableListOf<Long>()
        val extraDeadline = System.currentTimeMillis() +
            (timeoutMs / 2).coerceIn(1_200, 5_000)
        while (warm.size < 2) {
            val remain = (extraDeadline -
                System.currentTimeMillis()).toInt()
            if (remain < 400) break
            val cap = minOf(perSample, remain,
                (primary * 3 + 500).toInt().coerceAtLeast(800))
            val ms = pingOne(port, url, cap)
            if (ms < 0) break
            warm += ms
        }
        when (warm.size) {
            0 -> primary
            1 -> warm[0]
            else -> (warm[0] + warm[1]) / 2
        }
    }

    /** Raw ping samples on one endpoint (for jitter): first
     *  sample is warm-up and included; callers drop it. */
    suspend fun pingSamples(
        port: Int, count: Int = 4, timeoutMs: Int = 5_000,
        url: String = "https://www.gstatic.com/generate_204",
    ): List<Long> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Long>()
        repeat(count.coerceIn(1, 8)) {
            val ms = pingOne(port, url,
                timeoutMs.coerceIn(800, 10_000))
            if (ms >= 0) out += ms
        }
        out
    }

    /** Jitter = mean absolute difference of consecutive warm
     *  samples; -1 when fewer than two warm samples answered. */
    fun jitterMs(samples: List<Long>): Long {
        val warm = if (samples.size > 2) samples.drop(1)
            else samples
        if (warm.size < 2) return -1L
        var sum = 0L
        for (i in 1 until warm.size)
            sum += kotlin.math.abs(warm[i] - warm[i - 1])
        return sum / (warm.size - 1)
    }

    suspend fun exitInfoFull(
        port: Int, timeoutMs: Int = 10_000,
    ): ExitInfo? = withContext(Dispatchers.IO) {
        // v6.12.0: through the tunnel with REMOTE DNS (SOCKS5h).
        // The old Java Proxy(SOCKS) path resolved cloudflare.com
        // with the LOCAL resolver, which is poisoned/filtered on
        // akma's network, so Tor connected but the country stayed
        // «نامشخص». Retry once: Tor circuits are slow to warm up.
        repeat(2) { attempt ->
            try {
                val body = if (port > 0) Pool.httpGetViaSocks(
                    "https://www.cloudflare.com/cdn-cgi/trace",
                    timeoutMs, port, probe = true)
                else {
                    val conn = URL(
                        "https://www.cloudflare.com/cdn-cgi/trace")
                        .openConnection() as HttpsURLConnection
                    conn.connectTimeout = timeoutMs
                    conn.readTimeout = timeoutMs
                    if (conn.responseCode != 200) {
                        conn.disconnect(); null
                    } else {
                        val b = conn.inputStream.bufferedReader()
                            .readText()
                        conn.disconnect(); b
                    }
                }
                if (!body.isNullOrBlank()) {
                    fun field(k: String) = body.lineSequence()
                        .firstOrNull { it.startsWith("$k=") }
                        ?.substringAfter("=")?.trim() ?: ""
                    val ip = field("ip")
                    if (ip.isNotBlank()) return@withContext ExitInfo(
                        ip, field("loc").uppercase(), field("warp"))
                }
            } catch (_: Exception) { }
            if (attempt == 0) Thread.sleep(600)
        }
        null
    }

    /**
     * Second-source exit (country, city) through the tunnel with
     * remote DNS. Pure: writes NOTHING to VpnState — the caller
     * decides what to show (service should call
     * VpnState.setExitCity(city) itself when it accepts the
     * result). Country is "" when unknown; city may be "" even
     * when the country is known.
     *
     * API: prefer this Pair version. [exitCountrySecond] below
     * is the compat wrapper for existing callers and drops the
     * city; migrate service callers to this and delete it later.
     */
    suspend fun exitCountryCitySecond(
        port: Int, timeoutMs: Int = 10_000,
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        // Second + third sources, both through the tunnel with
        // remote DNS (same local-DNS poison bug as above).
        var cityOnly = ""
        for (url in listOf("https://ipapi.co/json/",
            "https://ipwho.is/")) {
            try {
                val body = if (port > 0) Pool.httpGetViaSocks(
                    url, timeoutMs, port, probe = true)
                else {
                    val conn = URL(url).openConnection()
                        as HttpsURLConnection
                    conn.connectTimeout = timeoutMs
                    conn.readTimeout = timeoutMs
                    conn.setRequestProperty("User-Agent", "KURD-VPN")
                    if (conn.responseCode != 200) {
                        conn.disconnect(); null
                    } else {
                        val b = conn.inputStream.bufferedReader()
                            .readText()
                        conn.disconnect(); b
                    }
                }
                if (!body.isNullOrBlank()) {
                    val jo = JSONObject(body)
                    val city = jo.optString("city", "").trim()
                    if (city.isNotBlank() && cityOnly.isBlank())
                        cityOnly = city
                    val cc = jo
                        .optString("country_code", "").trim()
                        .uppercase()
                    if (cc.matches(Regex("^[A-Z]{2}$")))
                        return@withContext cc to city
                }
            } catch (_: Exception) { }
        }
        "" to cityOnly
    }

    /** Compat wrapper: country only, no VpnState write.
     *  Existing callers keep compiling; new code should use
     *  [exitCountryCitySecond] and set the city itself. */
    suspend fun exitCountrySecond(
        port: Int, timeoutMs: Int = 10_000,
    ): String = exitCountryCitySecond(port, timeoutMs).first

    suspend fun exitInfo(port: Int): String {
        val e = exitInfoFull(port) ?: return ""
        return if (e.loc.isBlank()) e.ip else "${e.ip} · ${e.loc}"
    }

    /** Real A-record query for [domain] (proof uses a real domain, and
     *  the exact DNS server the tunnel will hand to apps). */
    internal fun dnsQuery(domain: String = "example.com"): ByteArray {
        val out = mutableListOf<Byte>(
            0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0)
        for (label in domain.trim().trimEnd('.').split(".")) {
            if (label.isEmpty() || label.length > 63) continue
            out += label.length.toByte()
            label.forEach { out += it.code.toByte() }
        }
        out += listOf<Byte>(0, 0, 1, 0, 1)
        return out.toByteArray()
    }

    private fun dnsAnswerOk(buf: ByteArray, len: Int, offset: Int): Boolean {
        if (len < offset + 12) return false
        val txidOk = buf[offset].toInt() == 0x12 && buf[offset + 1].toInt() == 0x34
        val isResponse = (buf[offset + 2].toInt() and 0x80) != 0
        val answers = ((buf[offset + 6].toInt() and 0xFF) shl 8) or
            (buf[offset + 7].toInt() and 0xFF)
        return txidOk && isResponse && answers > 0
    }

    suspend fun dnsThroughSocks(
        port: Int, server: String = "1.1.1.1", udpOnly: Boolean = false,
        domain: String = "example.com", timeoutMs: Int = 5_000,
    ): Long =
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            if (dnsUdpAssociate(port, server, domain, timeoutMs)) {
                return@withContext System.currentTimeMillis() - t0
            }
            if (udpOnly) return@withContext -1L
            if (dnsTcpThroughSocks(port, server, domain, timeoutMs)) {
                System.currentTimeMillis() - t0
            } else -1L
        }

    /** Real UDP DNS through the SOCKS UDP ASSOCIATE (the exact path app
     *  DNS takes with hev udp:udp). -1 when UDP does not answer. */
    suspend fun dnsUdpThroughSocks(
        port: Int, server: String = "1.1.1.1",
        domain: String = "example.com", timeoutMs: Int = 5_000,
    ): Long = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        if (dnsUdpAssociate(port, server, domain, timeoutMs))
            System.currentTimeMillis() - t0 else -1L
    }

    /** DNS-over-TCP through the SOCKS (the path app DNS takes with hev
     *  udp:tcp: UDP query encapsulated to a TCP connect to server:53).
     *  Proving this proves app DNS works on TCP-only chains
     *  (Psiphon/Tor) even when UDP ASSOCIATE is dead. */
    suspend fun dnsTcpThroughSocksMs(
        port: Int, server: String = "1.1.1.1",
        domain: String = "example.com", timeoutMs: Int = 6_000,
    ): Long = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        if (dnsTcpThroughSocks(port, server, domain, timeoutMs))
            System.currentTimeMillis() - t0 else -1L
    }

    private fun dnsUdpAssociate(
        port: Int, server: String, domain: String = "example.com",
        timeoutMs: Int = 5_000,
    ): Boolean = try {
        if (port <= 0) {
            // Direct UDP DNS (no SOCKS): same query, straight to server.
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                val q = dnsQuery(domain)
                udp.send(DatagramPacket(q, q.size, InetSocketAddress(server, 53)))
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                udp.receive(resp)
                return dnsAnswerOk(buf, resp.length, 0)
            }
        }
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
            val out = s.getOutputStream(); val inp = s.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = ByteArray(2); inp.read(greet)
            if (greet[0].toInt() != 5) return false
            out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            val head = ByteArray(4)
            var n = 0
            while (n < 4) { val r = inp.read(head, n, 4 - n); if (r < 0) return false; n += r }
            if (head[1].toInt() != 0) return false
            val addrLen = when (head[3].toInt()) {
                1 -> 4; 3 -> inp.read(); 4 -> 16; else -> return false
            }
            val rest = ByteArray(addrLen + 2)
            n = 0
            while (n < rest.size) {
                val r = inp.read(rest, n, rest.size - n); if (r < 0) return false; n += r
            }
            val relayPort = ((rest[addrLen].toInt() and 0xFF) shl 8) or
                (rest[addrLen + 1].toInt() and 0xFF)
            val relayHost = if (head[3].toInt() == 1) {
                InetAddress.getByAddress(rest.copyOf(4)).hostAddress?.takeIf { it != "0.0.0.0" } ?: "127.0.0.1"
            } else "127.0.0.1"
            val query = dnsQuery(domain)
            val serverBytes = InetAddress.getByName(server).address
            val headerLen = if (serverBytes.size == 16) 22 else 10
            val packet = ByteArray(headerLen + query.size)
            packet[3] = (if (serverBytes.size == 16) 4 else 1).toByte()
            serverBytes.copyInto(packet, 4)
            packet[headerLen - 2] = 0; packet[headerLen - 1] = 53
            query.copyInto(packet, headerLen)
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                udp.send(DatagramPacket(packet, packet.size,
                    InetSocketAddress(relayHost, relayPort)))
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                udp.receive(resp)
                val off = when (buf[3].toInt()) {
                    1 -> 10; 3 -> 7 + (buf[4].toInt() and 0xFF); 4 -> 22; else -> -1
                }
                off > 0 && dnsAnswerOk(buf, resp.length, off)
            }
        }
    } catch (_: Exception) { false }

    private fun dnsTcpThroughSocks(
        port: Int, server: String, domain: String = "example.com",
        timeoutMs: Int = 6_000,
    ): Boolean = try {
        Socket(proxyFor(port)).use { s ->
            s.connect(InetSocketAddress(server, 53), timeoutMs)
            s.soTimeout = timeoutMs
            val q = dnsQuery(domain)
            val out = s.getOutputStream()
            out.write(byteArrayOf(0, q.size.toByte())); out.write(q); out.flush()
            val inp = s.getInputStream()
            val lenBuf = ByteArray(2)
            var n = 0
            while (n < 2) { val r = inp.read(lenBuf, n, 2 - n); if (r < 0) return false; n += r }
            val len = ((lenBuf[0].toInt() and 0xFF) shl 8) or (lenBuf[1].toInt() and 0xFF)
            val buf = ByteArray(len)
            n = 0
            while (n < len) { val r = inp.read(buf, n, len - n); if (r < 0) return false; n += r }
            dnsAnswerOk(buf, len, 0)
        }
    } catch (_: Exception) { false }


    /** First A record in a DNS response at [offset], "" when none. */
    private fun parseFirstA(buf: ByteArray, len: Int, offset: Int): String {
        try {
            if (len < offset + 12) return ""
            val qd = ((buf[offset + 4].toInt() and 0xFF) shl 8) or
                (buf[offset + 5].toInt() and 0xFF)
            val an = ((buf[offset + 6].toInt() and 0xFF) shl 8) or
                (buf[offset + 7].toInt() and 0xFF)
            var i = offset + 12
            fun skipName(): Boolean {
                while (i < len) {
                    val l = buf[i].toInt() and 0xFF
                    if (l == 0) { i++; return true }
                    if (l and 0xC0 == 0xC0) { i += 2; return true }
                    i += 1 + l
                }
                return false
            }
            repeat(qd) { if (!skipName()) return ""; i += 4 }
            repeat(an) {
                if (!skipName() || i + 10 > len) return ""
                val type = ((buf[i].toInt() and 0xFF) shl 8) or
                    (buf[i + 1].toInt() and 0xFF)
                val rdlen = ((buf[i + 8].toInt() and 0xFF) shl 8) or
                    (buf[i + 9].toInt() and 0xFF)
                i += 10
                if (type == 1 && rdlen == 4 && i + 4 <= len) {
                    return (0..3).joinToString(".") {
                        (buf[i + it].toInt() and 0xFF).toString()
                    }
                }
                i += rdlen
            }
        } catch (_: Exception) {}
        return ""
    }

    /** All A records in a DNS response (Riseup DoH answers). */
    internal fun parseAllA(buf: ByteArray, len: Int): List<String> {
        val out = mutableListOf<String>()
        try {
            if (len < 12) return out
            val qd = ((buf[4].toInt() and 0xFF) shl 8) or
                (buf[5].toInt() and 0xFF)
            val an = ((buf[6].toInt() and 0xFF) shl 8) or
                (buf[7].toInt() and 0xFF)
            var i = 12
            fun skipName(): Boolean {
                while (i < len) {
                    val l = buf[i].toInt() and 0xFF
                    if (l == 0) { i++; return true }
                    if (l and 0xC0 == 0xC0) { i += 2; return true }
                    i += 1 + l
                }
                return false
            }
            repeat(qd) { if (!skipName()) return out; i += 4 }
            repeat(an) {
                if (!skipName() || i + 10 > len) return out
                val type = ((buf[i].toInt() and 0xFF) shl 8) or
                    (buf[i + 1].toInt() and 0xFF)
                val rdlen = ((buf[i + 8].toInt() and 0xFF) shl 8) or
                    (buf[i + 9].toInt() and 0xFF)
                i += 10
                if (type == 1 && rdlen == 4 && i + 4 <= len) {
                    out += (0..3).joinToString(".") {
                        (buf[i + it].toInt() and 0xFF).toString()
                    }
                }
                i += rdlen
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * Resolve [domain] through the tunnel DNS exactly as apps will
     * (UDP ASSOCIATE first, DNS-over-TCP fallback) and return the first
     * A record, "" on failure. AI proof uses this to catch filtered DNS
     * answers (10.x) that a plain "answers > 0" check would pass.
     */
    suspend fun dnsResolveThroughSocks(
        port: Int, server: String, domain: String, timeoutMs: Int = 5_000,
    ): String = withContext(Dispatchers.IO) {
        // UDP path: reuse the associate exchange, parse the answer.
        try {
            val udp = dnsUdpRaw(port, server, domain, timeoutMs)
            if (udp != null) {
                val ip = parseFirstA(udp.first, udp.second, udp.third)
                if (ip.isNotBlank()) return@withContext ip
            }
        } catch (_: Exception) {}
        // TCP path.
        try {
            Socket(proxyFor(port)).use { s ->
                s.connect(InetSocketAddress(server, 53), timeoutMs)
                s.soTimeout = timeoutMs
                val q = dnsQuery(domain)
                val out = s.getOutputStream()
                out.write(byteArrayOf(0, q.size.toByte())); out.write(q)
                out.flush()
                val inp = s.getInputStream()
                val lenBuf = ByteArray(2)
                var n = 0
                while (n < 2) {
                    val r = inp.read(lenBuf, n, 2 - n)
                    if (r < 0) return@withContext ""
                    n += r
                }
                val len = ((lenBuf[0].toInt() and 0xFF) shl 8) or
                    (lenBuf[1].toInt() and 0xFF)
                if (len <= 0 || len > 4096) return@withContext ""
                val buf = ByteArray(len)
                n = 0
                while (n < len) {
                    val r = inp.read(buf, n, len - n)
                    if (r < 0) return@withContext ""
                    n += r
                }
                return@withContext parseFirstA(buf, len, 0)
            }
        } catch (_: Exception) { "" }
    }

    /** Raw UDP DNS answer via SOCKS UDP ASSOCIATE: (packet, length,
     *  DNS offset inside packet), null on failure. */
    private fun dnsUdpRaw(
        port: Int, server: String, domain: String, timeoutMs: Int,
    ): Triple<ByteArray, Int, Int>? = try {
        if (port <= 0) {
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                val q = dnsQuery(domain)
                udp.send(DatagramPacket(q, q.size, InetSocketAddress(server, 53)))
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                udp.receive(resp)
                Triple(buf, resp.length, 0)
            }
        } else Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
            val out = s.getOutputStream(); val inp = s.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = ByteArray(2); inp.read(greet)
            if (greet[0].toInt() != 5) return null
            out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            val head = ByteArray(4)
            var n = 0
            while (n < 4) {
                val r = inp.read(head, n, 4 - n)
                if (r < 0) return null
                n += r
            }
            if (head[1].toInt() != 0) return null
            val addrLen = when (head[3].toInt()) {
                1 -> 4; 3 -> inp.read(); 4 -> 16; else -> return null
            }
            val rest = ByteArray(addrLen + 2)
            n = 0
            while (n < rest.size) {
                val r = inp.read(rest, n, rest.size - n)
                if (r < 0) return null
                n += r
            }
            val relayPort = ((rest[addrLen].toInt() and 0xFF) shl 8) or
                (rest[addrLen + 1].toInt() and 0xFF)
            val relayHost = if (head[3].toInt() == 1) {
                InetAddress.getByAddress(rest.copyOf(4)).hostAddress ?: "127.0.0.1"
            } else "127.0.0.1"
            val query = dnsQuery(domain)
            val serverBytes = InetAddress.getByName(server).address
            val headerLen = if (serverBytes.size == 16) 22 else 10
            val packet = ByteArray(headerLen + query.size)
            packet[3] = (if (serverBytes.size == 16) 4 else 1).toByte()
            serverBytes.copyInto(packet, 4)
            packet[headerLen - 2] = 0; packet[headerLen - 1] = 53
            query.copyInto(packet, headerLen)
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                udp.send(DatagramPacket(packet, packet.size,
                    InetSocketAddress(relayHost, relayPort)))
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                udp.receive(resp)
                val off = when (buf[3].toInt()) {
                    1 -> 10; 3 -> 7 + (buf[4].toInt() and 0xFF); 4 -> 22
                    else -> -1
                }
                if (off <= 0) null else Triple(buf, resp.length, off)
            }
        }
    } catch (_: Exception) { null }

    /**
     * Real AI reachability from inside the tunnel: HTTPS to
     * gemini.google.com and generativelanguage.googleapis.com through
     * the core SOCKS. Any HTTP answer counts as reachable EXCEPT
     * region-block markers in the body ("not available in your
     * country", "User location is not supported", ...), which Google
     * serves with HTTP 200/403 to unsupported exits — exactly the
     * "connected but Gemini does not open" case. Returns (ok, detail).
     */
    suspend fun aiReachability(
        port: Int, timeoutMs: Int = 10_000,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val markers = listOf(
            "not available in your country",
            "isn't currently supported in your country",
            "not supported in your country",
            "user location is not supported",
            "gemini isn't available",
        )
        fun blockedIn(body: String): Boolean {
            val lower = body.lowercase()
            return markers.any { lower.contains(it) }
        }
        if (port > 0) {
            // Remote DNS inside the tunnel via Pool's SOCKS5h
            // fetch: the old Java Proxy(SOCKS) path resolved
            // gemini.google.com with the LOCAL (poisoned)
            // resolver, so AI proof could fail on DNS alone.
            // Pool.httpGetViaSocks returns the body on HTTP 200
            // (following redirects) and null otherwise, so the
            // Gemini page is the decisive probe; the API root
            // answers 404 to a bare GET even when reachable, so
            // it is reported in the detail but never vetoes a
            // Gemini page that really opened. A region-block
            // marker in either body still fails the check.
            val geminiBody = try {
                Pool.httpGetViaSocks("https://gemini.google.com/",
                    timeoutMs, port, probe = true)
            } catch (_: Exception) { null }
            if (geminiBody != null && blockedIn(geminiBody))
                return@withContext false to
                    "gemini.google.com مسدود منطقه‌ای"
            val apiBody = try {
                Pool.httpGetViaSocks(
                    "https://generativelanguage.googleapis.com/",
                    timeoutMs, port, probe = true)
            } catch (_: Exception) { null }
            if (apiBody != null && blockedIn(apiBody))
                return@withContext false to
                    "generativelanguage.googleapis.com مسدود منطقه‌ای"
            return@withContext if (geminiBody != null)
                true to "gemini.google.com از داخل تونل باز شد" +
                    if (apiBody != null) " · API هم جواب داد"
                    else " · API جواب قطعی نداد"
            else
                false to "gemini.google.com از داخل تونل جواب نداد"
        }
        // Direct (no tunnel): plain HTTPS, any HTTP answer counts
        // except region-block markers.
        fun probe(url: String): Pair<Boolean, String> = try {
            val conn = URL(url).openConnection()
                as HttpsURLConnection
            conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
            val code = conn.responseCode
            val body = try {
                val stream = if (code in 200..399) conn.inputStream
                    else conn.errorStream
                stream?.bufferedReader()?.use { r ->
                    val buf = CharArray(8192)
                    val n = r.read(buf)
                    if (n > 0) String(buf, 0, n) else ""
                } ?: ""
            } catch (_: Exception) { "" }
            conn.disconnect()
            when {
                blockedIn(body) ->
                    false to "$url مسدود منطقه‌ای (HTTP $code)"
                code in 200..499 -> true to "$url HTTP $code"
                else -> false to "$url HTTP $code"
            }
        } catch (e: Exception) {
            false to "$url ${e.javaClass.simpleName}"
        }
        val gemini = probe("https://gemini.google.com/")
        if (!gemini.first) return@withContext gemini
        val api = probe("https://generativelanguage.googleapis.com/")
        if (!api.first) return@withContext api
        true to "${gemini.second} · ${api.second}"
    }

    /**
     * v6.11.12 honest country ping: the old version TCP-pinged
     * www.google.<cc> — Google anycast answers from the nearest edge,
     * so the number was NOT that country's ping (Gemini review, right).
     * Now the only country ping shown is the real tunnel ping measured
     * after an actual connect whose proven exit was that country
     * (stored by KurdVpnService.verifyTraffic as country_real_ping_<cc>).
     * No measurement yet = -1, and the UI shows —, never a fake number.
     */
    suspend fun countryPingMs(code: String, timeoutMs: Int = 3_000): Long =
        withContext(Dispatchers.IO) {
            if (code.isBlank()) -1L
            else {
                val ms = Prefs.long("country_real_ping_${code.uppercase()}", -1L)
                val age = System.currentTimeMillis() -
                    Prefs.long("country_real_ping_at_${code.uppercase()}", 0L)
                if (ms > 0 && age in 0L..(7L * 24 * 3600_000L)) ms else -1L
            }
        }

    /** Stored real country pings (see above); -1 = never measured. */
    suspend fun countryPings(
        codes: List<String>, timeoutMs: Int = 3_000,
    ): Map<String, Long> = coroutineScope {
        codes.filter { it.isNotBlank() }.map { code ->
            async(Dispatchers.IO) { code to countryPingMs(code, timeoutMs) }
        }.awaitAll().toMap()
    }

    /** Detailed speed result. [jitterMs]/[pingMs] are -1 when
     *  the ping samples did not answer. */
    data class SpeedResult(
        val downloadBps: Long,
        val uploadBps: Long,
        val jitterMs: Long = -1L,
        val pingMs: Long = -1L,
    )

    /**
     * Real speed test through the core SOCKS (port > 0) or direct
     * (port = 0): capped download from the Cloudflare speed CDN
     * and a capped upload POST to the same CDN.
     *
     * - Parallel streams: 4 (2 in data-saver mode) for both legs,
     *   sharing the same total byte cap as before.
     * - Per-leg timeouts: each leg is capped on its own
     *   (download 15s, upload 15s) inside the 40s whole-test cap.
     * - Partial results are kept: a leg that moved enough data
     *   before its timeout still reports its measured speed, and
     *   a finished download is never lost because upload timed
     *   out (the old whole-test timeout returned 0/0).
     * - Upload clock starts AFTER the TLS handshake, so connect
     *   time is not counted as upload time.
     * - [speedTestDetailed] also measures ping + jitter;
     *   [speedTest] keeps the old Pair API for existing callers.
     */
    suspend fun speedTest(
        port: Int,
        onLive: ((downBps: Long, upBps: Long) -> Unit)? = null,
    ): Pair<Long, Long> {
        val r = speedTestDetailed(port, onLive, measurePing = false)
        return r.downloadBps to r.uploadBps
    }

    suspend fun speedTestDetailed(
        port: Int,
        onLive: ((downBps: Long, upBps: Long) -> Unit)? = null,
        measurePing: Boolean = true,
    ): SpeedResult {
        var down = 0L
        var up = 0L
        var jitter = -1L
        var ping = -1L
        try {
            withTimeoutOrNull(40_000L) {
                withContext(Dispatchers.IO) {
                    if (measurePing) {
                        val samples = pingSamples(port, count = 4,
                            timeoutMs = 4_000)
                        jitter = jitterMs(samples)
                        val warm = if (samples.size > 2)
                            samples.drop(1) else samples
                        if (warm.isNotEmpty())
                            ping = warm.sorted()[warm.size / 2]
                    }
                    down = withTimeoutOrNull(16_000L) {
                        speedDownload(port, onLive = onLive)
                    } ?: down
                    if (down <= 0L) down = withTimeoutOrNull(16_000L) {
                        speedDownload(port, fallback = true,
                            onLive = onLive)
                    } ?: down
                    if (down <= 0L) down = withTimeoutOrNull(16_000L) {
                        speedDownload(port, small = true,
                            onLive = onLive)
                    } ?: down
                    up = withTimeoutOrNull(16_000L) {
                        speedUpload(port, onLive)
                    } ?: up
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Keep whatever legs already finished (partial result).
        }
        try {
            LogStore.net("تست سرعت: دانلود ${down / 1000} kbps · " +
                "آپلود ${up / 1000} kbps" +
                if (jitter >= 0) " · jitter $jitter ms" else "" +
                if (port > 0) " (از داخل اتصال)" else " (مستقیم)")
        } catch (_: Throwable) {}
        return SpeedResult(down, up, jitter, ping)
    }

    private fun speedStreams(): Int =
        4

    /** Live-rate reporter shared by parallel streams. */
    private class LiveReporter(
        private val onLive: ((Long, Long) -> Unit)?,
        private val upload: Boolean,
    ) {
        private val total = java.util.concurrent.atomic.AtomicLong(0)
        @Volatile private var winStart = System.currentTimeMillis()
        @Volatile private var winBytes = 0L
        fun add(n: Long) {
            total.addAndGet(n)
            if (onLive == null) return
            synchronized(this) {
                winBytes += n
                val now = System.currentTimeMillis()
                if (now - winStart >= 250) {
                    val bps = winBytes * 8 * 1000 /
                        (now - winStart).coerceAtLeast(1)
                    winBytes = 0L
                    winStart = now
                    if (upload) onLive(0L, bps) else onLive(bps, 0L)
                }
            }
        }
        fun total(): Long = total.get()
    }

    private suspend fun speedDownload(
        port: Int, fallback: Boolean = false, small: Boolean = false,
        onLive: ((Long, Long) -> Unit)? = null,
    ): Long = coroutineScope {
        val capBytes = when {
            small -> 2_000_000L
            else -> 10_000_000L
        }
        // Parallel streams only on the primary CDN (it accepts
        // ranged-size downloads per stream); fallback/small stay
        // single-stream as before.
        val streams = if (fallback || small) 1 else speedStreams()
        val perStream = capBytes / streams
        val reporter = LiveReporter(onLive, upload = false)
        // Clock starts at the first byte received on any stream,
        // so parallel handshakes are not counted as download time.
        val firstByteAt =
            java.util.concurrent.atomic.AtomicLong(0L)
        val jobs = (0 until streams).map {
            async(Dispatchers.IO) {
                downloadStream(port, fallback, perStream, reporter,
                    firstByteAt)
            }
        }
        // Per-leg deadline: streams are socket-timeout bounded;
        // unfinished ones are dropped, partial bytes still count.
        val finished = withTimeoutOrNull(14_000L) {
            jobs.awaitAll()
        }
        if (finished == null) jobs.forEach { it.cancel() }
        val total = reporter.total()
        val t0 = firstByteAt.get()
        val elapsed = if (t0 > 0L)
            (System.currentTimeMillis() - t0).coerceAtLeast(1)
            else 1L
        if (total < 32_768) {
            LogStore.error("NET",
                "تست سرعت دانلود: فقط $total بایت آمد")
            0L
        } else total * 8 * 1000 / elapsed
    }

    /** One download stream; reports bytes into [reporter] as
     *  they arrive so a timed-out leg keeps its partial result. */
    private suspend fun downloadStream(
        port: Int, fallback: Boolean, capBytes: Long,
        reporter: LiveReporter,
        firstByteAt: java.util.concurrent.atomic.AtomicLong,
    ) {
        var conn: HttpsURLConnection? = null
        val cancelHook = currentCoroutineContext()[
            kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException)
                try { conn?.disconnect() } catch (_: Throwable) {}
        }
        try {
            val url = if (fallback)
                "https://cachefly.cachefly.net/10mb.test"
            else "https://speed.cloudflare.com/__down?bytes=$capBytes"
            val c = URL(url)
                .openConnection(proxyFor(port)) as HttpsURLConnection
            conn = c
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept-Encoding", "identity")
            if (c.responseCode != 200) {
                LogStore.error("NET",
                    "تست سرعت دانلود: جواب HTTP ${c.responseCode}")
                return
            }
            var total = 0L
            val buf = ByteArray(32_768)
            val t0 = System.currentTimeMillis()
            c.inputStream.use { inp ->
                while (total < capBytes &&
                    System.currentTimeMillis() - t0 < 12_000) {
                    currentCoroutineContext().ensureActive()
                    val want = minOf(buf.size.toLong(),
                        capBytes - total).toInt()
                    val r = inp.read(buf, 0, want)
                    if (r < 0) break
                    firstByteAt.compareAndSet(0L,
                        System.currentTimeMillis())
                    total += r
                    reporter.add(r.toLong())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LogStore.error("NET", "تست سرعت دانلود نشد: " +
                "${e.javaClass.simpleName} ${e.message ?: ""}")
        } finally {
            cancelHook?.dispose()
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private suspend fun speedUpload(
        port: Int, onLive: ((Long, Long) -> Unit)? = null,
    ): Long = coroutineScope {
        val size = 2_000_000L
        val streams = speedStreams()
        val perStream = (size / streams).toInt()
        val reporter = LiveReporter(onLive, upload = true)
        // t0 is set by the first stream AFTER its handshake (see
        // uploadStream); elapsed is measured from the earliest
        // post-handshake start, never from connect time.
        val startAt = java.util.concurrent.atomic.AtomicLong(0L)
        val jobs = (0 until streams).map {
            async(Dispatchers.IO) {
                uploadStream(port, perStream, reporter, startAt)
            }
        }
        val finished = withTimeoutOrNull(14_000L) {
            jobs.awaitAll()
        }
        if (finished == null) jobs.forEach { it.cancel() }
        val sent = reporter.total()
        val t0 = startAt.get()
        if (sent < 65_536 || t0 <= 0L) 0L
        else {
            val elapsed = (System.currentTimeMillis() - t0)
                .coerceAtLeast(1)
            sent * 8 * 1000 / elapsed
        }
    }

    /** One upload stream. The clock ([startAt]) starts after
     *  connect()/handshake, right before the first byte is
     *  written. Partial bytes are reported as they are written. */
    private suspend fun uploadStream(
        port: Int, size: Int, reporter: LiveReporter,
        startAt: java.util.concurrent.atomic.AtomicLong,
    ) {
        var conn: HttpsURLConnection? = null
        val cancelHook = currentCoroutineContext()[
            kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException)
                try { conn?.disconnect() } catch (_: Throwable) {}
        }
        try {
            val c = URL("https://speed.cloudflare.com/__up")
                .openConnection(proxyFor(port)) as HttpsURLConnection
            conn = c
            c.connectTimeout = 8_000; c.readTimeout = 5_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("User-Agent", "KURD-VPN")
            c.setRequestProperty("Content-Type",
                "application/octet-stream")
            c.setFixedLengthStreamingMode(size)
            // Handshake first; only then start the upload clock.
            c.connect()
            startAt.compareAndSet(0L, System.currentTimeMillis())
            val chunk = ByteArray(32_768)
            var sentBytes = 0
            val t0 = System.currentTimeMillis()
            try {
                c.outputStream.use { out ->
                    while (sentBytes < size) {
                        currentCoroutineContext().ensureActive()
                        if (System.currentTimeMillis() - t0 >=
                            12_000) break
                        val n = minOf(chunk.size, size - sentBytes)
                        out.write(chunk, 0, n)
                        sentBytes += n
                        reporter.add(n.toLong())
                    }
                    out.flush()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) { }
            if (sentBytes >= size) {
                // Bounded response read (never unbounded).
                try {
                    val code = c.responseCode
                    if (code in 200..399) {
                        c.inputStream.use { inp ->
                            val buf = ByteArray(8_192)
                            var readTotal = 0
                            while (readTotal < 65_536) {
                                val r = inp.read(buf, 0,
                                    minOf(buf.size,
                                        65_536 - readTotal))
                                if (r < 0) break
                                readTotal += r
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        } finally {
            cancelHook?.dispose()
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    suspend fun dnsTest(server: String): Long = withContext(Dispatchers.IO) {
        try {
            val t0 = System.currentTimeMillis()
            DatagramSocket().use { s ->
                s.soTimeout = 4000
                val q = dnsQuery()
                s.send(DatagramPacket(q, q.size, InetSocketAddress(server, 53)))
                val buf = ByteArray(512)
                val resp = DatagramPacket(buf, buf.size)
                s.receive(resp)
                if (!dnsAnswerOk(buf, resp.length, 0)) return@withContext -1L
            }
            System.currentTimeMillis() - t0
        } catch (_: Exception) { -1L }
    }
}
