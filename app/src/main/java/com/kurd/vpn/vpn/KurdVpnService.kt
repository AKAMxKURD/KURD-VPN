package com.kurd.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import com.kurd.vpn.MainActivity
import com.kurd.vpn.R
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.EngineId
import com.kurd.vpn.core.Engines
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Method
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.TestDepth
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Xray
import hev.htproxy.TProxyService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real tunnel for every method kind:
 *  - core (aether/Xray/sing-box) -> local SOCKS5 -> hev tun2socks -> TUN
 *  - anti-sanction / changer DNS -> freedom exit + chosen DNS in the TUN
 *
 * Connection proof (ROOT_CAUSE_FA.md + v6): CONNECTED is only set for a
 * full device tunnel (VPN key) after the core SOCKS answers, real HTTPS
 * with checked status code, exit IP/country from inside the core proxy
 * matching the method (Psiphon chosen country, AI = US always), and a
 * real DNS query to the exact DNS server apps will get, for a real
 * domain. DNS is proven over real UDP first; when UDP does not answer
 * (Psiphon/Tor are TCP-only) DNS-over-TCP through the SOCKS is proven
 * instead and hev carries app DNS with udp:tcp to that same server, so
 * app DNS really works — otherwise the connection is refused honestly.
 * Proof runs BEFORE the TUN is built, so the hev UDP mode and TUN DNS
 * are chosen from measured facts, and a failed attempt never blackholes
 * the phone. Proxy mode is a separate PROXY state, never "connected".
 *
 * Kill switch (kill_switch): an unexpected drop of a proven connection
 * keeps the TUN open with no core behind it (blackhole) until the user
 * manually disconnects or reconnects. Manual stop always releases it.
 */
class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var pingJob: Job? = null
    private var watchJob: Job? = null
    private val generation = AtomicInteger(0)
    @Volatile private var failClosedHold = false
    /** Serializes every native hev call (start/stop/isRunning/stats).
     *  v6.1 crash fix: the stats/watch loops were only cancelled, not
     *  joined, so TProxyGetStats could run concurrently with
     *  TProxyStopService + TUN close + the next test's start — a native
     *  use-after-free that killed the process during test-all. */
    private val hevLock = Any()
    /** Depth of the live/last start (null = manual); test connects and
     *  test stops never vibrate. */
    @Volatile private var activeDepth: TestDepth? = null
    @Volatile private var activeMethodFa: String = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Never throw out of onStartCommand: during test-all a crash here
        // killed the whole app (and Android showed the clear-cache dialog).
        try {
            Prefs.init(this)
            when (intent?.action) {
                ACTION_STOP -> requestStop()
                ACTION_START -> {
                    val methodId = intent.getStringExtra(EXTRA_METHOD)
                        ?: Prefs.selectedMethod
                    val country = intent.getStringExtra(EXTRA_COUNTRY)
                        ?: Prefs.country
                    val depth = when (intent.getStringExtra(EXTRA_TEST_DEPTH)
                        ?.lowercase()) {
                        "fast" -> TestDepth.FAST
                        "deep" -> TestDepth.DEEP
                        else -> if (intent.getBooleanExtra(EXTRA_TEST_MODE, false))
                            TestDepth.FAST else null
                    }
                    // v6.1 crash root cause: every test start is a
                    // startForegroundService, but startForeground used to
                    // happen only after cleanupLocked()+waitPortsFree
                    // inside the mutex — queued behind the previous
                    // protocol's stop (core destroy waits alone can take
                    // >10s) it missed Android's FGS deadline and the
                    // system killed the process
                    // (ForegroundServiceDidNotStartInTimeException).
                    // Go foreground immediately, before queueing.
                    startForegroundCompat(buildNotification(
                        "در حال اتصال · ${defFor(methodId).fa}"))
                    requestStart(methodId, country, depth)
                }
                else -> { /* system restart: stay down, user decides */ }
            }
        } catch (t: Throwable) {
            try {
                LogStore.error("VPN", "شروع سرویس خطا داد: " +
                    "${t.javaClass.simpleName}: ${t.message}")
                VpnState.set(ConnState.ERROR,
                    "شروع اتصال خطا داد؛ دوباره تلاش کن. جزئیات در لاگ است.")
            } catch (_: Throwable) {}
        }
        return START_NOT_STICKY
    }

    private fun requestStart(methodId: String, country: String, depth: TestDepth?) {
        val gen = generation.incrementAndGet()
        activeDepth = depth
        try {
            val def = defFor(methodId)
            activeMethodFa = def.fa
            if (def.kind != Kind.INFO && def.kind != Kind.TOOL) {
                VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
                VpnState.setActiveMethod(methodId)
            }
        } catch (_: Throwable) {}
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                // A test (or any connect) must NEVER crash the app: any
                // Throwable becomes an honest ERROR on the card instead.
                // SupervisorJob alone does not do this — an uncaught
                // exception in a launch still reaches the process handler.
                try {
                    doStart(gen, methodId, country, depth)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    LogStore.error("VPN", "اتصال خطای داخلی داد: " +
                        "${t.javaClass.simpleName}: ${t.message}")
                    failLocked(gen,
                        "اتصال خطای داخلی داد (${t.javaClass.simpleName})؛ " +
                            "برنامه بسته نمی‌شود، دوباره تلاش کن یا لاگ را ببین.")
                }
            }
        }
    }

    private fun requestStop() {
        val gen = generation.incrementAndGet()
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                try {
                    doStop(gen)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    LogStore.error("VPN", "قطع اتصال خطا داد: " +
                        "${t.javaClass.simpleName}: ${t.message}")
                    try { cleanupLocked() } catch (_: Throwable) {}
                    VpnState.set(ConnState.IDLE, "")
                    try { stopForeground(STOP_FOREGROUND_REMOVE) }
                    catch (_: Throwable) {}
                    maybeStopSelf(gen)
                }
            }
        }
    }

    /** Method definition, with v6 ids synthesized if the catalog has not
     *  caught up yet (never silently fall back to another method). */
    private fun defFor(methodId: String): MethodDef =
        Methods.all.firstOrNull { it.id == methodId } ?: when (methodId) {
            "dns_changer" -> MethodDef("dns_changer", "DNS چنجر", "DNS Changer",
                "D", 0xFF26A69A, Kind.DNS,
                "فقط DNS گوشی عوض می‌شود؛ آی‌پی عوض نمی‌شود و فیلترشکن نیست.", "dns")
            "aethon_config" -> MethodDef("aethon_config", "کانفیگ Aethon",
                "Aethon Config", "Æ", 0xFFFFB300, Kind.AETHER,
                "اتصال با پروتکل/حالت/کشور/اسکن انتخاب‌شده در بخش Aethon.", "cloudflare")
            "hysteria2" -> MethodDef("hysteria2", "Hysteria2", "Hysteria2",
                "H2", 0xFF00897B, Kind.XRAY,
                "کانفیگ Hysteria2 با هستهٔ sing-box وصل می‌شود.", "xray",
                engine = "singbox")
            "tuic" -> MethodDef("tuic", "TUIC", "TUIC",
                "T", 0xFF00897B, Kind.XRAY,
                "کانفیگ TUIC با هستهٔ sing-box وصل می‌شود.", "xray",
                engine = "singbox")
            "shadowtls" -> MethodDef("shadowtls", "ShadowTLS", "ShadowTLS",
                "ST", 0xFF546E7A, Kind.XRAY,
                "کانفیگ ShadowTLS با هستهٔ sing-box وصل می‌شود.", "singbox",
                engine = "singbox", group = "singbox", hasConfig = true,
                countries = true)
            "naiveproxy" -> MethodDef("naiveproxy", "NaiveProxy", "NaiveProxy",
                "N", 0xFF00897B, Kind.XRAY,
                "کانفیگ NaiveProxy با هستهٔ sing-box وصل می‌شود.", "singbox",
                engine = "singbox", group = "singbox", hasConfig = true,
                countries = true)
            // v6.1 removed tiles: honest error, never silently connect
            // something else (Methods.byId would fall back to quick).
            "openvpn", "geph", "urnetwork", "lantern", "softether",
            "zerotrust", "npv", "fenix", "mozilla", "whitedns",
            "cottendns", "slipnet", "github_tunnel", "gscript",
            "fronting", "store", "tools", "telegram", "widget" ->
                MethodDef(methodId, methodId, methodId, "!", 0xFF9E9E9E,
                    Kind.INFO,
                    "این روش در نسخهٔ ۶.۱ حذف شده چون موتور واقعی قابل اتصال " +
                        "نداشت؛ اتصال جعلی ساخته نمی‌شود.", "removed")
            "amneziawg" -> MethodDef("amneziawg", "AmneziaWG", "AmneziaWG",
                "A", 0xFFE53935, Kind.XRAY,
                "هستهٔ AmneziaWG داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود.", "xray")
            else -> Methods.byId(methodId)
        }

    private data class Opts(
        val depth: TestDepth? = null,
        val proxyOnlyTemp: Boolean = false,
        val aetherMethod: Method? = null,
        val scanOverride: String? = null,
        val psiphonTransport: String? = null,
        val psiphonMode: String? = null,
        val isPsiphon: Boolean = false,
        val isTor: Boolean = false,
        // Test budget (epoch ms end of the per-protocol cap; MAX = manual)
        // and attempt position, set by doStart before startCore.
        var budgetEndMs: Long = Long.MAX_VALUE,
        var attempt: Int = 1,
        var maxAttempts: Int = 1,
    ) {
        val testMode: Boolean get() = depth != null
        fun remainingMs(): Long =
            if (budgetEndMs == Long.MAX_VALUE) Long.MAX_VALUE
            else budgetEndMs - System.currentTimeMillis()
    }

    private data class Proof(
        val ping: Long, val exit: NetTools.ExitInfo?,
        val hevUdpTcp: Boolean, val dnsMs: Long,
    )

    private fun catalogMethodOr(id: String, fallback: String): Method =
        Catalog.methods.firstOrNull { it.id == id } ?: Catalog.method(fallback)

    private fun psiphonVariant(protocol: String): Method = when (protocol) {
        "wg" -> Catalog.method("psiphon_wg")
        "masque" -> Catalog.method("psiphon_masque")
        "wiw" -> Catalog.method("psiphon_wiw")
        "wgmasque", "gool" -> Catalog.method("psiphon_wgmasque")
        "mim" -> Method("psiphon_mim", "Psiphon + MIM", "mim",
            psiphon = true, udpFriendly = false)
        else -> Catalog.method("psiphon_wg")
    }

    private fun torVariant(protocol: String): Method = when (protocol) {
        "wg" -> Catalog.method("tor_wg")
        "masque" -> Catalog.method("tor_masque")
        "wiw" -> Catalog.method("tor_wiw")
        "wgmasque", "gool" -> Catalog.method("tor_wgmasque")
        "mim" -> Method("tor_mim", "Tor + MIM", "mim",
            tor = true, udpFriendly = false)
        else -> Catalog.method("tor_wg")
    }

    /** Resolve per-connection options; returns opts + effective country. */
    private fun resolveOpts(
        def: MethodDef, country: String, depth: TestDepth?,
    ): Pair<Opts, String> {
        if (def.id == "aethon_config") {
            val protoRaw = Prefs.aethonProtocol.lowercase().trim()
            val modeRaw = Prefs.aethonMode.lowercase().trim()
            val transport = Prefs.aethonPsiphonTransport.lowercase().trim()
                .takeIf { it in listOf("auto", "cdn", "direct") }
            val psiMode = modeRaw.takeIf { it in listOf("chain", "only", "reverse") }
            var method = when {
                Catalog.methods.any { it.id == protoRaw } -> Catalog.method(protoRaw)
                protoRaw == "psiphon" -> Catalog.method("psiphon_wg")
                protoRaw == "tor" -> Catalog.method("tor_wg")
                protoRaw in listOf("masque", "wg", "wiw", "mim", "wgmasque", "gool") ->
                    if (transport != null || psiMode != null) psiphonVariant(protoRaw)
                    else catalogMethodOr(protoRaw, "masque")
                protoRaw.isBlank() -> Catalog.method("masque")
                else -> {
                    LogStore.error("VPN",
                        "پروتکل Aethon ناشناخته است ($protoRaw)؛ ماسک استفاده می‌شود.")
                    Catalog.method("masque")
                }
            }
            if (psiMode != null && !method.psiphon) {
                method = psiphonVariant(method.protocol)
            }
            val countryEff = Prefs.aethonCountry.ifBlank { country }.uppercase()
            val scan = Prefs.aethonScan.lowercase().trim()
                .takeIf { it in listOf("turbo", "balanced", "thorough", "verified", "ironclad") }
            LogStore.vpn("Aethon: پروتکل=${method.id} حالت=${modeRaw.ifBlank { "vpn" }}" +
                " کشور=${countryEff.ifBlank { "auto" }} اسکن=${scan ?: "پیش‌فرض"}" +
                " حمل‌ونقل سایفون=${transport ?: "auto"}")
            return Opts(
                depth = depth,
                // Proxy mode here is temporary for this connection only;
                // the global proxy_only setting is never touched.
                proxyOnlyTemp = modeRaw in listOf("proxy", "proxy_only", "socks"),
                aetherMethod = method,
                scanOverride = scan ?: if (depth == TestDepth.FAST) "turbo" else null,
                psiphonTransport = transport,
                psiphonMode = psiMode,
                isPsiphon = method.psiphon || psiMode != null,
                isTor = method.tor,
            ) to countryEff
        }
        val base: Method? = when (def.kind) {
            Kind.AI -> catalogMethodOr(Prefs.str("ai_method", "psiphon_wg"), "psiphon_wg")
            Kind.GAME -> catalogMethodOr(Prefs.str("game_method", "wg"), "wg")
            Kind.AETHER -> when {
                def.id == "aether_manual" ||
                    Prefs.bool("aether_manual_once", false) -> Aether.manualMethod()
                def.id == "smart" -> null
                else -> catalogMethodOr(def.aetherId, "masque")
            }
            else -> null
        }
        return Opts(
            depth = depth,
            // FAST forces turbo scan to fit 15s; DEEP keeps the user's
            // manual scan mode, so a protocol that connects manually is
            // not failed by a different (weaker) scan in the test.
            scanOverride = if (depth == TestDepth.FAST && isAetherFamily(def))
                "turbo" else null,
            isPsiphon = base?.psiphon == true,
            isTor = base?.tor == true,
        ) to country.uppercase()
    }

    private fun isDnsOnlyMethod(def: MethodDef): Boolean =
        def.id in listOf("dns_changer", "dns_sanction", "iran_config") ||
            def.kind == Kind.DNS

    private fun validIp(s: String): Boolean =
        s.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) &&
            s.split(".").all { (it.toIntOrNull() ?: 999) in 0..255 }

    private fun validIpAny(s: String): Boolean {
        if (validIp(s)) return true
        // IPv6 literal only (hex, colons, dots) — never a hostname lookup.
        if (!s.contains(":") || !s.matches(Regex("""^[0-9A-Fa-f:.]+$"""))) return false
        return try {
            InetAddress.getByName(s).address.size == 16
        } catch (_: Exception) { false }
    }

    /** DNS servers handed to apps in the TUN, per method. AI always gets
     *  1.1.1.1 inside the tunnel, never the (possibly Shecan-polluted)
     *  general dns_server. Sanction/changer get ONLY the chosen server. */
    private fun dnsServersFor(def: MethodDef): List<String> = when {
        def.kind == Kind.AI -> listOf("1.1.1.1")
        def.id == "dns_changer" -> {
            val primary = Prefs.dnsChangerPrimary.trim()
            val secondary = Prefs.dnsChangerSecondary.trim()
            val list = mutableListOf<String>()
            if (primary.isNotBlank() && validIpAny(primary)) list += primary
            if (secondary.isNotBlank() && validIpAny(secondary) &&
                secondary !in list) list += secondary
            if (list.isEmpty()) listOf("1.1.1.1", "1.0.0.1") else list
        }
        isDnsOnlyMethod(def) ->
            listOf(Prefs.dnsSanctionServer.takeIf { validIp(it) } ?: "178.22.122.100")
        else -> listOf(Xray.generalDns())
    }

    private fun proofDomainFor(def: MethodDef): String = when {
        def.kind == Kind.AI -> "gemini.google.com"
        def.id == "dns_sanction" || def.id == "iran_config" ||
            def.kind == Kind.DNS -> "dl.google.com"
        else -> "www.google.com"
    }

    /** Android Private DNS (DoT) bypasses the TUN DNS servers; warn
     *  honestly instead of pretending the chosen DNS is in effect. */
    private fun privateDnsWarning(): String? = try {
        val mode = Settings.Global.getString(contentResolver, "private_dns_mode")
        val spec = Settings.Global.getString(contentResolver, "private_dns_specifier")
        if (mode == "hostname" || (mode == "opportunistic" && !spec.isNullOrBlank())) {
            "Private DNS گوشی روشن است${if (!spec.isNullOrBlank()) " ($spec)" else ""}؛ " +
                "DNS اپ‌ها از سرور انتخاب‌شده رد نمی‌شود. برای اثر کامل، Private DNS را " +
                "در تنظیمات گوشی (شبکه ← Private DNS) خاموش کن."
        } else null
    } catch (_: Exception) { null }

    private suspend fun doStart(
        gen: Int, methodId: String, country: String, depth: TestDepth?,
    ) {
        val testMode = depth != null
        val def = defFor(methodId)
        val (opts, countryEff) = resolveOpts(def, country, depth)
        // Hard per-protocol test cap: FAST 15s, DEEP 30s, counted from
        // here (cleanup + core + proof + TUN all inside the budget).
        if (depth != null) {
            opts.budgetEndMs = System.currentTimeMillis() + depth.capMs
        }
        // Honest early failures (before touching any live tunnel/hold).
        if (def.id == "amneziawg" || def.id == "amnezia") {
            failEarlyLocked(gen,
                "هستهٔ AmneziaWG داخل برنامه نیست و کانفیگش با وایرگارد معمولی وصل نمی‌شود؛ " +
                    "اتصال جعلی ساخته نمی‌شود. کانفیگ وایرگارد معمولی را در کانفیگ استدیو بگذار.")
            return
        }
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            failEarlyLocked(gen, def.descFa)
            return
        }
        if (opts.isPsiphon && opts.psiphonMode != "reverse" &&
            countryEff.isNotBlank() && countryEff !in Catalog.psiphonRegions) {
            failEarlyLocked(gen,
                "کشور $countryEff در سایفون نیست؛ کشور دیگری انتخاب کن. " +
                    "کشور فقط برای سایفون قابل انتخاب است.")
            return
        }
        if (def.id == "dns_changer") {
            val primary = Prefs.dnsChangerPrimary.trim()
            if (primary.isNotBlank() && !validIpAny(primary)) {
                failEarlyLocked(gen,
                    "DNS اول چنجر درست نیست ($primary)؛ یک آی‌پی DNS درست وارد کن.")
                return
            }
            val secondary = Prefs.dnsChangerSecondary.trim()
            if (secondary.isNotBlank() && !validIpAny(secondary)) {
                LogStore.error("VPN",
                    "DNS دوم چنجر درست نیست ($secondary) و استفاده نمی‌شود.")
            }
        }
        VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
        VpnState.setActiveMethod(methodId)
        if (!testMode) Prefs.setSelectedMethod(methodId)
        val port = Prefs.localPort
        val proxyOnly = Prefs.proxyOnly || opts.proxyOnlyTemp
        val dnsServers = dnsServersFor(def)
        val privateDnsWarn = privateDnsWarning()
        if (privateDnsWarn != null && (isDnsOnlyMethod(def) || def.kind == Kind.AI)) {
            LogStore.error("VPN", "هشدار: $privateDnsWarn")
        }
        LogStore.vpn("شروع اتصال: ${def.fa}" +
            (if (opts.isPsiphon && countryEff.isNotBlank())
                " کشور=$countryEff" else "") +
            " پورت=$port DNS=${dnsServers.joinToString(",")}" +
            (if (depth == TestDepth.FAST) " (تست سریع: حداکثر ۱۵ ثانیه)"
                else if (depth == TestDepth.DEEP) " (تست عمیق: حداکثر ۳۰ ثانیه)"
                else "") +
            if (proxyOnly) " (حالت پروکسی: بدون کلید VPN)" else " (تونل کامل)")
        if (failClosedHold) {
            LogStore.vpn("وصل دستی: تونل مسدود kill switch آزاد و اتصال تازه شروع می‌شود.")
        }
        cleanupLocked()
        if (!startForegroundCompat(buildNotification("در حال اتصال · ${def.fa}"))) {
            failLocked(gen, "اعلان اتصال شروع نشد؛ اتصال انجام نشد. لاگ را ببین.")
            return
        }
        if (!waitPortsFree(port, if (testMode) 2_500L else 5_000L)) {
            failLocked(gen, "پورت $port آزاد نشد؛ یک برنامهٔ دیگر یا اتصال قبلی آن را گرفته است.")
            return
        }
        // Attempt 1, then one recovery attempt for aether-family methods
        // (manual and DEEP test; FAST test is a single attempt).
        var forceH2: Boolean? = null
        var lastError = "اتصال برقرار نشد. لاگ را ببین."
        val maxAttempts = if (depth == TestDepth.FAST) 1 else 2
        opts.maxAttempts = maxAttempts
        for (attempt in 1..maxAttempts) {
            opts.attempt = attempt
            if (testMode && opts.remainingMs() < 2_500L) {
                lastError = "در سقف زمانی تست (${depth!!.capMs / 1000} ثانیه) وصل نشد."
                break
            }
            if (gen != generation.get()) { cleanupLocked(); return }
            LogStore.vpn("مرحله ۱: شروع هسته…" +
                if (attempt == 2) " (تلاش دوم)" else "")
            val core = startCore(def, countryEff, port, gen, forceH2, opts, dnsServers)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (core.isFailure) {
                lastError = core.exceptionOrNull()?.message ?: "هسته خطا داد"
                if (attempt == 1 && canRecover(def, opts)) {
                    forceH2 = recoveryH2(def, opts, forceH2)
                    LogStore.error("VPN", "$lastError — تلاش دوم: ${recoveryNote(forceH2)}")
                    cleanupLocked()
                    if (!waitPortsFree(port, if (testMode) 2_000L else 5_000L)) break
                    continue
                }
                break
            }
            LogStore.vpn("مرحله ۲: SOCKS آماده شد")
            // Proof BEFORE the TUN: hev UDP mode + TUN DNS come from
            // measured facts, and failure never blackholes the phone.
            val proof = verifyTraffic(def, opts, countryEff, port, gen, dnsServers)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (proof == null) {
                lastError = "ترافیک، خروجی یا DNS از اتصال اثبات نشد؛ «متصل» اعلام نمی‌شود. لاگ را ببین."
                if (attempt == 1 && canRecover(def, opts)) {
                    forceH2 = recoveryH2(def, opts, forceH2)
                    LogStore.error("VPN", "تلاش دوم: ${recoveryNote(forceH2)}")
                    cleanupLocked()
                    if (!waitPortsFree(port, if (testMode) 2_000L else 5_000L)) break
                    continue
                }
                break
            }
            val detail = detailFor(def, dnsServers, proof, privateDnsWarn)
            if (proxyOnly) {
                LogStore.vpn("حالت پروکسی: تونل دستگاه ساخته نمی‌شود و کلید VPN نمی‌آید")
                connectedLocked(gen, def, port,
                    "پروکسی محلی فعال — بدون VPN دستگاه · 127.0.0.1:$port",
                    "پروکسی فعال · پورت $port (بدون کلید VPN)", proof,
                    proxy = true, depth = depth)
                return
            }
            if (!TProxyService.loaded) {
                LogStore.error("VPN", "پل تونل (hev) لود نشد: ${TProxyService.loadError}")
                failLocked(gen, "پل تونل (hev) داخل برنامه لود نشد. علت در لاگ است.")
                return
            }
            LogStore.vpn("مرحله ۳: ساخت تونل…")
            val game = def.kind == Kind.GAME
            val allowIpv6Dns = !isDnsOnlyMethod(def) && def.kind != Kind.AI
            val fd = establishTun(game, dnsServers, allowIpv6Dns)
            if (gen != generation.get()) { fd?.close(); cleanupLocked(); return }
            if (fd == null) {
                failLocked(gen, "ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)")
                return
            }
            tun = fd
            val conf = writeHevConfig(port, game, proof.hevUdpTcp)
            val started = try {
                synchronized(hevLock) {
                    TProxyService.TProxyStartService(conf.absolutePath, fd.fd)
                }
            } catch (t: Throwable) {
                LogStore.error("VPN",
                    "شروع پل تونل (hev) خطا داد: ${t.javaClass.simpleName}: ${t.message}")
                false
            }
            var running = false
            if (started) {
                for (i in 0 until 15) {
                    running = try {
                        synchronized(hevLock) { TProxyService.TProxyIsRunning() }
                    } catch (_: Throwable) { false }
                    if (running) break
                    delay(200)
                }
            }
            if (!started || !running) {
                LogStore.error("VPN", "پل تونل (hev) روشن نشد: start=$started running=$running")
                failLocked(gen, "پل تونل شروع نشد؛ اتصال برقرار نشد. علت در لاگ است.")
                return
            }
            LogStore.vpn("پل تونل روشن شد؛ کلید VPN باید بالای گوشی بیاید")
            connectedLocked(gen, def, port, detail,
                "متصل · ${def.fa}", proof, proxy = false, depth = depth)
            return
        }
        failLocked(gen, lastError)
    }

    private fun detailFor(
        def: MethodDef, dnsServers: List<String>, proof: Proof,
        privateDnsWarn: String?,
    ): String {
        val base = when {
            def.id == "dns_changer" ->
                "DNS چنجر · ${dnsServers.joinToString(" / ")} (فقط DNS عوض می‌شود، آی‌پی عوض نمی‌شود)"
            def.id == "dns_sanction" || def.kind == Kind.DNS ->
                "DNS تحریم · ${dnsServers.first()} (فقط DNS عوض می‌شود، آی‌پی ایران می‌ماند)"
            def.kind == Kind.AI ->
                "مخصوص AI · خروجی آمریکا و رسیدن به Gemini اثبات شد · DNS داخل تونل 1.1.1.1"
            isWarpMethod(def) && proof.exit?.loc == "IR" ->
                "${def.fa} · خروجی ایران (برای کشور دیگر: سایفون)"
            else -> def.fa
        }
        return if (privateDnsWarn != null &&
            (isDnsOnlyMethod(def) || def.kind == Kind.AI))
            "$base · ⚠ Private DNS روشن است" else base
    }

    private fun isAetherFamily(def: MethodDef): Boolean =
        def.id == "aethon_config" ||
            def.kind in listOf(Kind.AETHER, Kind.AI, Kind.GAME)

    private fun isMasqueFamily(def: MethodDef, opts: Opts): Boolean {
        if (!isAetherFamily(def)) return false
        val proto = opts.aetherMethod?.protocol ?: when (def.kind) {
            Kind.AI -> catalogMethodOr(Prefs.str("ai_method", "psiphon_wg"),
                "psiphon_wg").protocol
            Kind.GAME -> catalogMethodOr(Prefs.str("game_method", "wg"), "wg").protocol
            else -> catalogMethodOr(def.aetherId, "masque").protocol
        }
        return proto in listOf("masque", "mim", "wgmasque")
    }

    private fun canRecover(def: MethodDef, opts: Opts): Boolean =
        opts.depth != TestDepth.FAST && isAetherFamily(def) && def.id != "smart" &&
            (!opts.testMode || opts.remainingMs() > 8_000L)

    private fun recoveryH2(def: MethodDef, opts: Opts, forceH2: Boolean?): Boolean? =
        if (isMasqueFamily(def, opts) && forceH2 != true &&
            !Prefs.bool("masque_h2", false)) true else forceH2

    private fun recoveryNote(forceH2: Boolean?): String =
        if (forceH2 == true) "افت خودکار ماسک از HTTP/3 به HTTP/2"
        else "اسکن دوباره و انتخاب سرور تازه (re-roll)"

    /**
     * Proof before CONNECTED/PROXY: HTTPS with checked status, exit
     * IP/country from inside the core proxy matching the method (AI must
     * prove a US exit or it is not connected at all), and a real DNS
     * query for a real domain to the exact server apps will receive —
     * real UDP first, DNS-over-TCP as the proven fallback for
     * TCP-only chains (hev udp:tcp then carries app DNS the same way).
     */
    private suspend fun verifyTraffic(
        def: MethodDef, opts: Opts, country: String, port: Int, gen: Int,
        dnsServers: List<String>,
    ): Proof? {
        LogStore.vpn("مرحله ۴: تست ترافیک و خروجی از داخل اتصال…")
        val slow = opts.isPsiphon || opts.isTor || def.kind == Kind.AI
        // Same proof as manual; only attempts/timeouts scale to the cap.
        // DEEP gets more attempts than FAST so a slow-but-working manual
        // protocol (Psiphon/Tor) is not falsely marked "does not connect".
        val attempts = when {
            opts.depth == TestDepth.FAST -> 3
            opts.depth == TestDepth.DEEP -> if (slow) 5 else 4
            opts.isTor -> 10
            slow -> 6
            else -> 3
        }
        val timeoutMs = when (opts.depth) {
            TestDepth.FAST -> 2_500
            TestDepth.DEEP -> 4_000
            null -> 10_000
        }
        var ping = -1L
        var exit: NetTools.ExitInfo? = null
        for (attempt in 1..attempts) {
            if (gen != generation.get()) return null
            if (opts.testMode && opts.remainingMs() < 1_500L) break
            val tMs = if (opts.testMode)
                minOf(timeoutMs.toLong(), opts.remainingMs() - 1_000L)
                    .coerceAtLeast(800L).toInt() else timeoutMs
            ping = NetTools.pingThroughSocks(port, timeoutMs = tMs)
            if (ping >= 0) {
                exit = NetTools.exitInfoFull(port, tMs)
                if (exit != null) break
            }
            LogStore.error("NET",
                "تست ترافیک/خروجی جواب نداد (تلاش $attempt از $attempts)")
            if (attempt < attempts) delay(when (opts.depth) {
                TestDepth.FAST -> 700L
                TestDepth.DEEP -> 1_200L
                null -> if (slow) 4_000L else 2_000L
            })
        }
        if (ping < 0) return null
        VpnState.setPing(ping)
        if (exit == null) {
            LogStore.error("NET", "آی‌پی خروجی از داخل اتصال گرفته نشد")
            return null
        }
        LogStore.net("خروجی واقعی: ${exit.ip} · کشور ${exit.loc}" +
            if (exit.warp.isNotBlank()) " · warp=${exit.warp}" else "")
        val expected = expectedCountry(def, opts, country)
        if (expected != null && def.kind == Kind.AI) {
            // AI (v6.1): BOTH exit sources must say US. Cloudflare trace
            // alone said US for exits Google still treated as non-US,
            // which is why Gemini did not open on a "connected" AI mode.
            var second = NetTools.exitCountrySecond(port, timeoutMs)
            if (second.isBlank() && (!opts.testMode ||
                    opts.remainingMs() > 6_000L)) {
                second = NetTools.exitCountrySecond(port, timeoutMs)
            }
            LogStore.net("کشور خروجی منبع دوم: ${second.ifBlank { "نامعلوم" }}")
            if (exit.loc != "US" || second != "US") {
                LogStore.error("NET",
                    "خروجی آمریکا اثبات نشد (منبع اول ${exit.loc}، منبع دوم " +
                        "${second.ifBlank { "نامعلوم" }})؛ AI «متصل» گفته نمی‌شود")
                return null
            }
        } else if (expected != null && exit.loc != expected) {
            val second = NetTools.exitCountrySecond(port, timeoutMs)
            LogStore.net("کشور خروجی منبع دوم: ${second.ifBlank { "نامعلوم" }}")
            if (second != expected) {
                LogStore.error("NET",
                    "کشور خروجی ${exit.loc} است، نه $expected؛ اتصال قبول نشد")
                return null
            }
        }
        if (isWarpMethod(def) && exit.warp != "on" && exit.warp != "plus") {
            LogStore.net("توجه: warp=${exit.warp} ولی ترافیک از تونل رد می‌شود و " +
                "کشور خروجی ${exit.loc} است؛ اتصال واقعی است")
        }
        if (isWarpMethod(def) && exit.loc == "IR") {
            LogStore.net("توجه: خروجی وارپ ایران است (در ایران معمول است). " +
                "تونل کار می‌کند ولی بعضی سایت‌ها آی‌پی ایران می‌بینند؛ " +
                "برای خروجی کشور دیگر سایفون را بزن.")
        }
        if ((def.kind == Kind.DIRECT || isDnsOnlyMethod(def)) && exit.loc != "IR") {
            LogStore.net("توجه: خروجی این روش مستقیم است ولی کشور ${exit.loc} دیده شد")
        }
        // DNS proof: exact server apps will get, real domain, real UDP.
        val dnsServer = dnsServers.first()
        val domain = proofDomainFor(def)
        val dnsTimeout = when (opts.depth) {
            TestDepth.FAST -> 1_800
            TestDepth.DEEP -> 2_800
            null -> 5_000
        }
        val udpMs = NetTools.dnsUdpThroughSocks(port, dnsServer, domain, dnsTimeout)
        var hevUdpTcp = opts.isPsiphon || opts.isTor || def.kind == Kind.AI
        val dnsMs: Long
        if (udpMs >= 0) {
            dnsMs = udpMs
            LogStore.net("DNS واقعی (UDP) از داخل اتصال جواب داد: " +
                "$domain از $dnsServer · $udpMs ms")
        } else {
            val tcpMs = NetTools.dnsTcpThroughSocksMs(
                port, dnsServer, domain, when (opts.depth) {
                    TestDepth.FAST -> 2_200
                    TestDepth.DEEP -> 3_500
                    null -> 6_000
                })
            if (tcpMs < 0) {
                LogStore.error("NET",
                    "DNS از داخل اتصال جواب نداد (نه UDP نه TCP به $dnsServer برای $domain)؛ " +
                        "«متصل» الکی نمی‌گوییم")
                return null
            }
            dnsMs = tcpMs
            hevUdpTcp = true
            LogStore.net("DNS روی UDP جواب نداد؛ DNS روی TCP داخل اتصال اثبات شد " +
                "($domain از $dnsServer · $tcpMs ms). DNS اپ‌ها با hev udp:tcp " +
                "از همین مسیر TCP می‌رود.")
        }
        if (def.kind == Kind.AI) {
            // The exact Gemini domain must resolve through the tunnel DNS
            // to a real public address — a filtered resolver answering
            // 10.x (Iran DNS filtering) means Gemini will not open even
            // with a US exit, so refuse honestly instead of "connected".
            val resolved = NetTools.dnsResolveThroughSocks(
                port, dnsServer, domain, dnsTimeout + 1_000)
            LogStore.net("حل نام $domain از DNS داخل تونل: " +
                resolved.ifBlank { "جواب نداد" })
            if (resolved.isBlank() || resolved.startsWith("10.") ||
                resolved.startsWith("0.") || resolved.startsWith("127.") ||
                resolved.startsWith("192.168.")) {
                LogStore.error("NET",
                    "DNS داخل تونل برای $domain جواب سالم نداد ($resolved)؛ " +
                        "AI «متصل» گفته نمی‌شود")
                return null
            }
            // Real reachability of the AI service itself from inside the
            // tunnel (not just gstatic): Gemini + generativelanguage,
            // with region-block markers treated as failure.
            var aiTimeout = when (opts.depth) {
                TestDepth.FAST -> 3_000
                TestDepth.DEEP -> 5_000
                null -> 10_000
            }
            if (opts.testMode) {
                aiTimeout = minOf(aiTimeout.toLong(),
                    (opts.remainingMs() / 2).coerceAtLeast(1_200L)).toInt()
            }
            val ai = NetTools.aiReachability(port, aiTimeout)
            LogStore.net("رسیدن واقعی به Gemini از داخل تونل: ${ai.second}")
            if (!ai.first) {
                LogStore.error("NET",
                    "Gemini از داخل تونل باز نشد (${ai.second})؛ " +
                        "«متصل» الکی نمی‌گوییم")
                return null
            }
        }
        // Final fresh ping for the card (real measured, green) — the
        // first proof ping can be seconds old by now.
        val finalPing = NetTools.pingThroughSocks(port, timeoutMs = timeoutMs)
        if (finalPing >= 0) ping = finalPing
        LogStore.net("تست ترافیک موفق شد · پینگ $ping ms · DNS $dnsMs ms")
        return Proof(ping, exit, hevUdpTcp, dnsMs)
    }

    private fun expectedCountry(
        def: MethodDef, opts: Opts, country: String,
    ): String? = when {
        // AI is only "connected" with a proven US exit, whatever path
        // the user picked for it (default is psiphon_wg).
        def.kind == Kind.AI -> "US"
        // Reverse Psiphon exits via WARP; its country is not chosen.
        opts.psiphonMode == "reverse" -> null
        opts.isPsiphon && country.isNotBlank() -> country.uppercase()
        // Manual Aether with a single --exit-loc country: prove it.
        def.id == "aether_manual" &&
            Prefs.str("aether_exit_loc", "").trim().uppercase()
                .matches(Regex("^[A-Z]{2}$")) ->
            Prefs.str("aether_exit_loc", "").trim().uppercase()
        // Config/account/pool methods (countries=true): the country the
        // UI passes for THIS method must be the proven exit country —
        // a Proton/Mullvad/config server in another country is an honest
        // error, not a silent wrong-country "connected". UI must pass ""
        // when the user did not pick a country for this method.
        def.countries && country.uppercase().matches(Regex("^[A-Z]{2}$")) &&
            def.kind in listOf(Kind.XRAY, Kind.POOL, Kind.AUTO) ->
            country.uppercase()
        else -> null
    }

    private fun isWarpMethod(def: MethodDef): Boolean {
        if (def.id.startsWith("psiphon") || def.id.startsWith("tor")) return false
        if (def.kind == Kind.AI) {
            return !Prefs.str("ai_method", "psiphon_wg").startsWith("psiphon")
        }
        return def.kind in listOf(Kind.AETHER, Kind.GAME)
    }

    private fun connectedLocked(
        gen: Int, def: MethodDef, port: Int,
        detail: String, notif: String, proof: Proof, proxy: Boolean,
        depth: TestDepth?,
    ) {
        val testMode = depth != null
        failClosedHold = false
        VpnState.set(if (proxy) ConnState.PROXY else ConnState.CONNECTED, detail)
        VpnState.setPing(proof.ping)
        proof.exit?.let {
            // exitIp is the pure IP; country is separate.
            VpnState.setExitIp(it.ip)
            VpnState.setExitCountry(it.loc)
        }
        VpnState.setConnectedSince(System.currentTimeMillis())
        if (!testMode) {
            Prefs.setLastMethod(def.id)
            Prefs.setStr("mae_best_${networkKey()}", def.id)
        }
        // Vibration only on real VPN on/off — never during test-all.
        if (!testMode) vibrateOnce()
        startForegroundCompat(buildNotification(
            if (proxy) notif else "$notif · ↓ 0 B/s ↑ 0 B/s"))
        LogStore.vpn(if (proxy)
            "نتیجه: پروکسی محلی فعال شد (بدون کلید VPN؛ برنامه‌ها از آن رد نمی‌شوند)"
        else "نتیجه: وصل شد ✅ پینگ ${proof.ping} ms")
        startStats(gen)
        startPingLoop(port, gen)
        watchCore(gen)
    }

    /** Short vibration on proven connect (VIBRATE permission is declared
     *  in the manifest; wrapped so a missing permission never breaks
     *  the connection). */
    private fun vibrateOnce() {
        if (!Prefs.bool("vibrate_on_toggle", true)) return
        try {
            val vibrator: Vibrator? =
                if (Build.VERSION.SDK_INT >= 31) {
                    getSystemService(VibratorManager::class.java)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Vibrator::class.java)
                }
            vibrator?.vibrate(
                VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Throwable) { /* vibration is a nicety, never fatal */ }
    }

    private fun networkKey(): String = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "none"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            else -> "other"
        }
    } catch (_: Exception) { "other" }

    private suspend fun startCore(
        def: MethodDef, country: String, port: Int, gen: Int,
        forceH2: Boolean?, opts: Opts, dnsServers: List<String>,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        // Test deadlines come from the remaining cap budget minus the
        // proof/TUN reserve; DEEP attempt 1 is sliced so the recovery
        // attempt still fits inside 30s.
        val reserveMs = when (opts.depth) {
            TestDepth.FAST -> 4_500L
            TestDepth.DEEP -> 7_000L
            null -> 0L
        }
        val sliceMs = if (!opts.testMode) Long.MAX_VALUE else {
            var slice = opts.remainingMs() - reserveMs
            if (opts.depth == TestDepth.DEEP && opts.attempt == 1 &&
                opts.maxAttempts > 1) slice = minOf(slice, 13_000L)
            slice.coerceAtLeast(3_000L)
        }
        val aetherDeadline = if (opts.testMode) sliceMs else 180_000L
        val coreDeadline = if (opts.testMode) sliceMs else 30_000L
        val dnsOverride = dnsServers.first()
        // v6 ids route by id first, whatever kind the catalog assigns.
        when (def.id) {
            "aethon_config" -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val method = opts.aetherMethod ?: Catalog.method("masque")
                return Aether.start(this, method, country, port,
                    forceH2 = forceH2, deadlineMs = aetherDeadline,
                    cancelled = cancelled, scanOverride = opts.scanOverride,
                    psiphonTransportOverride = opts.psiphonTransport,
                    psiphonModeOverride = opts.psiphonMode)
            }
            "dns_changer" -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                return Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "dns_changer", deadlineMs = coreDeadline)
            }
            "hysteria2", "tuic", "shadowtls", "naiveproxy" -> return startSingBoxConfig(
                def.id, port, cancelled, dnsOverride, coreDeadline)
        }
        return when (def.kind) {
            Kind.AETHER -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val manualOnce = def.id == "aether_manual" ||
                    Prefs.bool("aether_manual_once", false)
                if (manualOnce) {
                    Prefs.setBool("aether_manual_once", false)
                    LogStore.vpn("کانفیگ دستی Aether استفاده می‌شود")
                    Aether.start(this, Aether.manualMethod(), country, port,
                        manual = true, deadlineMs = aetherDeadline,
                        cancelled = cancelled)
                } else if (def.id == "smart") {
                    startSmart(country, port, gen, opts)
                } else {
                    Aether.start(this, catalogMethodOr(def.aetherId, "masque"),
                        country, port, forceH2 = forceH2,
                        deadlineMs = aetherDeadline, cancelled = cancelled,
                        scanOverride = opts.scanOverride)
                }
            }
            Kind.AI -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val aiMethod = catalogMethodOr(
                    Prefs.str("ai_method", "psiphon_wg"), "psiphon_wg")
                if (!aiMethod.psiphon) {
                    LogStore.error("VPN",
                        "راه AI روی ${aiMethod.id} است و کشورش دست ما نیست؛ " +
                            "فقط اگر خروجی آمریکا اثبات شود «متصل» گفته می‌شود.")
                }
                Aether.start(this, aiMethod, "US", port, aiMode = true,
                    forceH2 = forceH2, deadlineMs = aetherDeadline,
                    cancelled = cancelled, scanOverride = opts.scanOverride)
            }
            Kind.GAME -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                Aether.start(this,
                    catalogMethodOr(Prefs.str("game_method", "wg"), "wg"),
                    "", port, gameMode = true, forceH2 = forceH2,
                    deadlineMs = aetherDeadline, cancelled = cancelled)
            }
            Kind.DNS -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "dns", deadlineMs = coreDeadline)
            }
            Kind.DIRECT -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                // iran_config gets ONLY the sanction DNS (TUN + core);
                // direct/sni get the general DNS, un-polluted.
                Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = if (def.id == "iran_config") "iran" else def.id,
                    deadlineMs = coreDeadline)
            }
            Kind.XRAY -> {
                val text = Prefs.str("config_${def.id}", "").ifBlank {
                    Prefs.str("config_studio", "")
                }
                if (text.isBlank()) {
                    Result.failure(IllegalStateException(
                        "اول کانفیگ را در همین صفحه وارد کن، بعد اتصال را بزن."))
                } else if (Engines.isAmneziaConfig(text)) {
                    Result.failure(IllegalStateException(
                        "این کانفیگ AmneziaWG است و هسته‌اش داخل برنامه نیست؛ " +
                            "با وایرگارد معمولی وصل نمی‌شود و اتصال جعلی ساخته نمی‌شود."))
                } else if (Engines.forConfig(def.id, text) == EngineId.SINGBOX) {
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    val parsed = SingBox.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک tuic/hysteria2/anytls/vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else SingBox.start(this, parsed, port, cancelled,
                        dnsOverride = dnsOverride, deadlineMs = coreDeadline)
                } else {
                    VpnState.setActiveEngine(EngineId.XRAY.name)
                    val parsed = Xray.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else Xray.start(this, parsed, port, cancelled,
                        dnsOverride = dnsOverride, deadlineMs = coreDeadline)
                }
            }
            Kind.POOL, Kind.AUTO -> startFromPool(
                def.id, country, port, gen, opts, dnsOverride)
            else -> Result.failure(IllegalStateException("این روش اتصال مستقیم ندارد."))
        }
    }

    /** sing-box tiles (Hysteria2/TUIC/ShadowTLS/NaiveProxy): the config
     *  saved for that method (config_<id>). */
    private suspend fun startSingBoxConfig(
        methodId: String, port: Int, cancelled: () -> Boolean,
        dnsOverride: String, deadlineMs: Long,
    ): Result<Unit> {
        val text = Prefs.str("config_$methodId", "").ifBlank {
            Prefs.str("config_singbox", "")
        }
        val label = when (methodId) {
            "tuic" -> "TUIC"
            "shadowtls" -> "ShadowTLS"
            "naiveproxy" -> "NaiveProxy"
            else -> "Hysteria2"
        }
        if (text.isBlank()) {
            return Result.failure(IllegalStateException(
                "اول کانفیگ $label را در همین صفحه وارد کن، بعد اتصال را بزن."))
        }
        if (Engines.isAmneziaConfig(text)) {
            return Result.failure(IllegalStateException(
                "این کانفیگ AmneziaWG است و هسته‌اش داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود."))
        }
        val parsed = SingBox.parseAny(text)
            ?: return Result.failure(IllegalStateException(
                "کانفیگ خوانده نشد. لینک $label را درست وارد کن" +
                    when (methodId) {
                        "shadowtls" -> " (ss:// با پلاگین shadow-tls یا shadowtls:// با مشخصات شادوساکس داخلی)."
                        "naiveproxy" -> " (naive+https://کاربر:رمز@سرور:443)."
                        else -> "."
                    }))
        val expected = when (methodId) {
            "tuic" -> listOf("tuic")
            "shadowtls" -> listOf("shadowtls")
            "naiveproxy" -> listOf("naive")
            else -> listOf("hysteria2", "hysteria")
        }
        if (parsed.protocol !in expected) {
            return Result.failure(IllegalStateException(
                "کانفیگ ذخیره‌شده ${parsed.protocol} است، نه ${expected.first()}؛ " +
                    "کانفیگ درست را در همین صفحه وارد کن."))
        }
        VpnState.setActiveEngine(EngineId.SINGBOX.name)
        return SingBox.start(this, parsed, port, cancelled,
            dnsOverride = dnsOverride, deadlineMs = deadlineMs)
    }

    /**
     * Smart Connect (Aethon-style, our scoring): MASQUE H3, MASQUE H2,
     * WireGuard and WireGuard-over-MASQUE are really started and scored
     * by measured ping + DNS + exit proof; the best proven one stays up.
     * An excellent first score stops early so connect stays fast.
     */
    private suspend fun startSmart(
        country: String, port: Int, gen: Int, opts: Opts,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        data class Cand(val label: String, val methodId: String, val h2: Boolean?)
        val allCandidates = listOf(
            Cand("ماسک HTTP/3", "masque", false),
            Cand("وایرگارد", "wg", null),
            Cand("وایرگارد روی ماسک", "wgmasque", false),
            Cand("ماسک HTTP/2", "masque", true),
        )
        val candidates = when (opts.depth) {
            TestDepth.FAST -> allCandidates.take(2)
            TestDepth.DEEP -> allCandidates.take(3)
            null -> allCandidates
        }
        // Each candidate gets an equal slice of what is left of the cap
        // (minus proof reserve), so smart can never blow the test budget.
        fun candDeadline(): Long = if (!opts.testMode) 75_000L else
            ((opts.remainingMs() - 5_000L) / candidates.size)
                .coerceIn(3_000L, 12_000L)
        var bestLabel = ""
        var bestScore = Long.MAX_VALUE
        var bestMethod: Cand? = null
        for (cand in candidates) {
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            LogStore.net("هوشمند: تست ${cand.label}…")
            val r = Aether.start(this, Catalog.method(cand.methodId), country, port,
                forceH2 = cand.h2, deadlineMs = candDeadline(), cancelled = cancelled,
                scanOverride = opts.scanOverride)
            if (r.isFailure) {
                LogStore.error("NET", "هوشمند: ${cand.label} شروع نشد")
                Aether.stop()
                if (!waitPortsFree(port, if (opts.testMode) 2_000L else 5_000L)) break
                continue
            }
            val probeMs = if (opts.testMode) 2_500 else 10_000
            val ping = NetTools.pingThroughSocks(port, timeoutMs = probeMs)
            val dns = if (ping >= 0) NetTools.dnsThroughSocks(
                port, Xray.generalDns(), domain = "www.google.com",
                timeoutMs = probeMs) else -1
            val exit = if (ping >= 0) NetTools.exitInfoFull(port, probeMs) else null
            val proven = ping >= 0 && dns >= 0 && exit != null
            if (!proven) {
                LogStore.error("NET", "هوشمند: ${cand.label} اثبات نشد")
                Aether.stop()
                if (!waitPortsFree(port, if (opts.testMode) 2_000L else 5_000L)) break
                continue
            }
            val score = ping + dns / 2 + if (exit!!.loc == "IR") 400 else 0
            LogStore.net("هوشمند: ${cand.label} امتیاز $score (پینگ $ping · DNS $dns · ${exit!!.loc})")
            if (score < bestScore) {
                bestScore = score; bestLabel = cand.label; bestMethod = cand
            }
            if (score < 350) {
                LogStore.net("هوشمند: ${cand.label} انتخاب شد ✅")
                return Result.success(Unit)
            }
            Aether.stop()
            if (!waitPortsFree(port, if (opts.testMode) 2_000L else 5_000L)) break
        }
        val best = bestMethod ?: return Result.failure(IllegalStateException(
            "اتصال هوشمند: هیچ راهی اثبات نشد. ماسک یا سایفون را دستی امتحان کن و لاگ را ببین."))
        LogStore.net("هوشمند: بهترین راه $bestLabel بود؛ وصل می‌شود")
        return Aether.start(this, Catalog.method(best.methodId), country, port,
            forceH2 = best.h2,
            deadlineMs = if (opts.testMode)
                (opts.remainingMs() - 5_000L).coerceAtLeast(3_000L)
                else 180_000L,
            cancelled = cancelled, scanOverride = opts.scanOverride)
    }

    private suspend fun startFromPool(
        methodId: String, country: String, port: Int, gen: Int,
        opts: Opts, dnsOverride: String,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        val aetherDeadline = if (opts.testMode)
            (opts.remainingMs() - 5_000L).coerceAtLeast(3_000L) else 180_000L
        val coreDeadline = if (opts.testMode)
            (opts.remainingMs() / 3).coerceIn(3_000L, 8_000L) else 30_000L
        val wantCountry = country.uppercase()
            .takeIf { it.matches(Regex("^[A-Z]{2}$")) }
        if (Pool.entries.isEmpty() ||
            System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گرفتن کانفیگ‌های رایگان…")
            // Test fetch is time-boxed inside the cap; a slow subscription
            // must not eat the whole protocol budget (or hang the test).
            Pool.fetch(timeoutMs = when (opts.depth) {
                TestDepth.FAST -> 4_000
                TestDepth.DEEP -> 8_000
                null -> 20_000
            }).onFailure { LogStore.error("NET", it.message ?: "fetch failed") }
        }
        if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
        val remembered = Prefs.str("mae_best_${networkKey()}", "")
        if (methodId == "mae" && remembered.isNotBlank() &&
            remembered != methodId && defFor(remembered).kind == Kind.AETHER &&
            remembered != "smart" && remembered != "aethon_config") {
            LogStore.net("حافظهٔ این شبکه: دفعهٔ قبل «${defFor(remembered).fa}» جواب داد؛ اول همان")
            VpnState.setActiveEngine(EngineId.AETHER.name)
            val r = Aether.start(this,
                catalogMethodOr(defFor(remembered).aetherId, "masque"),
                country, port, deadlineMs = aetherDeadline, cancelled = cancelled,
                scanOverride = opts.scanOverride)
            if (r.isSuccess && NetTools.pingThroughSocks(port) >= 0) return r
            LogStore.error("NET", "روش حافظه جواب نداد؛ تست بقیهٔ راه‌ها")
            Aether.stop()
            if (!waitPortsFree(port, if (opts.testMode) 2_000L else 5_000L)) return Result.failure(
                IllegalStateException("پورت آزاد نشد؛ دوباره اتصال را بزن."))
        }
        if (Pool.entries.isNotEmpty()) {
            val limit = when (opts.depth) {
                TestDepth.FAST -> 16
                TestDepth.DEEP -> 32
                null -> if (methodId == "scout") 120 else 60
            }
            LogStore.net("تست واقعی ${minOf(Pool.entries.size, limit)} کانفیگ…")
            val tested = Pool.test(limit, timeoutMs = when (opts.depth) {
                TestDepth.FAST -> 1_500
                TestDepth.DEEP -> 2_500
                null -> 4_000
            })
            val lastBest = Prefs.str("config_pool_best", "")
            val alive = tested.sortedBy { e ->
                e.pingMs - if (e.parsed.link == lastBest) 150 else 0
            }
            if (methodId == "scout") {
                alive.take(5).forEachIndexed { i, e ->
                    LogStore.net("رتبه ${i + 1}: ${e.parsed.name} · ${e.pingMs}ms")
                }
            }
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            LogStore.net("کانفیگ سالم: ${alive.size}")
            // With a chosen country, try more entries and accept only a
            // proven exit in that country (checked again in verifyTraffic).
            val tries = when {
                wantCountry != null && !opts.testMode -> 8
                opts.depth == TestDepth.DEEP -> 3
                opts.testMode -> 2
                else -> 5
            }
            for (entry in alive.take(tries)) {
                if (opts.testMode && opts.remainingMs() < 6_000L) break
                LogStore.net("امتحان: ${entry.parsed.name} (${entry.pingMs}ms)")
                VpnState.setActiveEngine(EngineId.XRAY.name)
                val r = Xray.start(this, entry.parsed, port, cancelled,
                    dnsOverride = dnsOverride, deadlineMs = coreDeadline)
                if (r.isSuccess) {
                    val probeMs = if (opts.testMode) 2_500 else 10_000
                    val ping = NetTools.pingThroughSocks(port, timeoutMs = probeMs)
                    val exitOk = ping >= 0 && (wantCountry == null ||
                        NetTools.exitInfoFull(port, probeMs)?.loc == wantCountry)
                    if (ping >= 0 && !exitOk) {
                        LogStore.error("NET",
                            "خروجی این کانفیگ کشور $wantCountry نیست؛ بعدی")
                        Xray.stop()
                        if (!waitPortsFree(port, 2_500L)) break
                        continue
                    }
                    if (ping >= 0) {
                        LogStore.net("عبور واقعی تأیید شد · پینگ $ping ms")
                        if (!opts.testMode) {
                            Prefs.setStr("config_pool_best", entry.parsed.link)
                        }
                        return Result.success(Unit)
                    }
                    LogStore.error("NET", "ترافیک از این کانفیگ رد نشد؛ بعدی")
                    Xray.stop()
                    if (!waitPortsFree(port, if (opts.testMode) 2_000L else 5_000L)) break
                }
                if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            }
        }
        if (wantCountry != null && wantCountry !in Catalog.psiphonRegions) {
            // No pool config proved that country and Psiphon has no such
            // region: honest failure instead of a wrong-country connect.
            return Result.failure(IllegalStateException(
                "کانفیگ سالمی با خروجی کشور $wantCountry پیدا نشد و سایفون هم " +
                    "این کشور را ندارد؛ کشور دیگری انتخاب کن."))
        }
        LogStore.net("کانفیگ سالمی نبود؛ اتصال با سایفون + وایرگارد — موتور واقعی: aether")
        VpnState.setActiveEngine(EngineId.AETHER.name)
        return Aether.start(this, Catalog.method("psiphon_wg"), country, port,
            deadlineMs = aetherDeadline, cancelled = cancelled,
            scanOverride = opts.scanOverride)
    }

    /**
     * Live ping/exit while connected. Three dead probes in a row drop the
     * stale CONNECTED/PROXY honestly (kill switch keeps the TUN blocking
     * when the user enabled it).
     */
    private fun startPingLoop(port: Int, gen: Int) {
        pingJob?.cancel()
        pingJob = scope.launch {
          try {
            var failures = 0
            var tick = 0
            while (gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                delay(10_000)
                tick++
                if (gen != generation.get()) return@launch
                val ping = NetTools.pingThroughSocks(port)
                if (gen != generation.get()) return@launch
                VpnState.setPing(ping)
                if (ping < 0) {
                    failures++
                    LogStore.error("NET", "تست زنده جواب نداد ($failures از ۳)")
                    if (failures >= 3) {
                        scope.launch {
                            lock.withLock {
                                if (gen == generation.get() &&
                                    VpnState.state.value in
                                    listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                    deadTrafficLocked(gen,
                                        "ترافیک اتصال قطع شد؛ «متصل» کهنه نگه داشته نمی‌شود. دوباره اتصال را بزن.")
                                }
                            }
                        }
                        return@launch
                    }
                } else failures = 0
                if (Prefs.bool("auto_ip_refresh", true) && tick % 6 == 0) {
                    val info = NetTools.exitInfoFull(port)
                    if (info != null && gen == generation.get() &&
                        VpnState.state.value in
                        listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                        VpnState.setExitIp(info.ip)
                        VpnState.setExitCountry(info.loc)
                    }
                }
            }
          } catch (e: CancellationException) { throw e }
          catch (t: Throwable) {
              LogStore.error("NET", "حلقهٔ پینگ خطا داد: ${t.message}")
          }
        }
    }

    private fun watchCore(gen: Int) {
        watchJob?.cancel()
        watchJob = scope.launch {
          try {
            delay(5000)
            while (gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                val coreAlive = Engines.anyRunning()
                val hevAlive = tun == null || try {
                    synchronized(hevLock) { TProxyService.TProxyIsRunning() }
                } catch (_: Throwable) { false }
                if (!coreAlive || !hevAlive) {
                    val msg = if (!coreAlive) "هستهٔ اتصال قطع شد. دوباره اتصال را بزن."
                        else "پل تونل (hev) قطع شد. دوباره اتصال را بزن."
                    scope.launch {
                        lock.withLock {
                            if (gen == generation.get() &&
                                VpnState.state.value in
                                listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                deadTrafficLocked(gen, msg)
                            }
                        }
                    }
                    return@launch
                }
                delay(5000)
            }
          } catch (e: CancellationException) { throw e }
          catch (t: Throwable) {
              LogStore.error("VPN", "نگهبان هسته خطا داد: ${t.message}")
          }
        }
    }

    /**
     * Unexpected drop of a proven connection. With kill_switch on and a
     * TUN present, the TUN stays open with the core/hev stopped: traffic
     * is blackholed (never leaks direct) until the user manually
     * disconnects (internet returns) or reconnects. Without a TUN
     * (proxy mode) there is nothing to hold, and we say so.
     */
    private fun deadTrafficLocked(gen: Int, message: String) {
        if (Prefs.killSwitch && tun != null) {
            failClosedHold = true
            statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
            if (TProxyService.loaded) {
                try {
                    synchronized(hevLock) { TProxyService.TProxyStopService() }
                } catch (_: Throwable) {}
            }
            Engines.stopAll()
            LogStore.error("VPN",
                "$message Kill switch روشن است: تونل مسدود ماند و ترافیک رد نمی‌شود " +
                    "تا خودت قطع کنی یا دوباره وصل شوی.")
            VpnState.set(ConnState.ERROR,
                "$message Kill switch: تونل مسدود است و اینترنت رد نمی‌شود؛ " +
                    "برای اینترنت مستقیم «قطع» را بزن یا دوباره وصل شو.")
            startForegroundCompat(buildNotification("Kill switch · تونل مسدود است"))
            return
        }
        if (Prefs.killSwitch) {
            LogStore.error("VPN",
                "Kill switch روشن است ولی تونلی نیست (حالت پروکسی)؛ چیزی برای مسدودکردن نیست.")
        }
        failLocked(gen, message)
    }

    /** Measured safe MTU: underlying link MTU minus tunnel overhead. */
    private fun effectiveMtu(game: Boolean): Int {
        if (game) return minOf(Prefs.mtu, 1280)
        if (!Prefs.bool("mtu_auto", true)) return Prefs.mtu
        val linkMtu = try {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.mtu ?: 0
        } catch (_: Exception) { 0 }
        val measured = if (linkMtu > 0) (linkMtu - 80).coerceIn(1280, 1400) else 1400
        LogStore.vpn("MTU خودکار: $measured" +
            if (linkMtu > 0) " (شبکه $linkMtu)" else "")
        return measured
    }

    private fun establishTun(
        game: Boolean, dnsServers: List<String>, allowIpv6Dns: Boolean,
    ): ParcelFileDescriptor? {
        val ipv6 = Prefs.bool("ipv6", true)
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(effectiveMtu(game))
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .setBlocking(false)
        // ONLY the chosen DNS server(s) on the TUN. The Cloudflare IPv6
        // DNS is added only for general methods — never for sanction/
        // changer/AI, where it would bypass the chosen resolver.
        for (dns in dnsServers) {
            try { builder.addDnsServer(dns) } catch (_: Exception) {}
        }
        if (ipv6) {
            try {
                builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 128)
                builder.addRoute("::", 0)
                if (allowIpv6Dns) builder.addDnsServer("2606:4700:4700::1111")
            } catch (_: Exception) {}
        } else {
            LogStore.vpn("IPv6 خاموش است؛ اگر شبکه IPv6 داشته باشد ممکن است نشت کند")
        }
        val splitOn = Prefs.bool("split_enabled", false)
        val splitMode = Prefs.str("split_mode", "exclude")
        if (splitOn && splitMode == "only") {
            // Only selected apps enter the tunnel; our own core traffic
            // stays out automatically (we are not in the allowed list).
            for (pkg in Prefs.strSet("split_bypass")) {
                try { builder.addAllowedApplication(pkg) }
                catch (_: PackageManager.NameNotFoundException) {}
            }
        } else {
            if (splitOn) {
                for (pkg in Prefs.strSet("split_bypass")) {
                    try { builder.addDisallowedApplication(pkg) }
                    catch (_: PackageManager.NameNotFoundException) {}
                }
            }
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }
        return try { builder.establish() } catch (e: Exception) {
            LogStore.error("VPN", "ساخت تونل خطا داد: ${e.message}")
            null
        }
    }

    private fun writeHevConfig(port: Int, game: Boolean, udpTcp: Boolean): File {
        val tcpTimeout = if (game) 60 else 300
        val ipv6 = Prefs.bool("ipv6", true)
        // udp:tcp when the chain is TCP-only (Psiphon/Tor/AI) or when
        // real UDP DNS did not answer but DNS-over-TCP was proven: app
        // UDP (incl. DNS) is then carried inside TCP to the SOCKS.
        val udpMode = if (udpTcp) "tcp" else "udp"
        LogStore.vpn("hev: udp=$udpMode")
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${effectiveMtu(game)}")
            appendLine("  ipv4: 172.19.0.1")
            if (ipv6) appendLine("  ipv6: 'fd00:1:fd00:1:fd00:1:fd00:1'")
            appendLine("socks5:")
            appendLine("  port: $port")
            appendLine("  address: 127.0.0.1")
            appendLine("  udp: $udpMode")
            appendLine("misc:")
            appendLine("  task-stack-size: 86016")
            appendLine("  tcp-read-write-timeout: ${tcpTimeout}000")
            appendLine("  udp-read-write-timeout: 60000")
            appendLine("  log-level: warn")
        }
        return File(filesDir, "hev.yml").apply { writeText(yaml) }
    }

    /**
     * Live speed + session totals. This loop must NEVER die silently
     * (that was the permanent zero-speed bug): the whole body is guarded,
     * failures retry with backoff, hev stats falling over falls back to
     * TrafficStats for our UID (core processes share it), and a
     * generation/state guard stops stale loops from publishing.
     * Speed shown is a ~4-second moving average; session totals use the
     * raw byte deltas.
     */
    private fun startStats(gen: Int) {
        statsJob?.cancel()
        statsJob = scope.launch {
            var sessionDown = 0L
            var sessionUp = 0L
            var totalDown = Prefs.long("usage_total_down")
            var totalUp = Prefs.long("usage_total_up")
            var sinceWrite = 0
            var source = "none"
            var lastDown = -1L
            var lastUp = -1L
            var lastAt = 0L
            var hevFailStreak = 0
            var loggedFallback = false
            var backoffMs = 1_000L
            val window = ArrayDeque<Pair<Long, Long>>()

            fun readCounters(): Triple<Long, Long, String>? {
                if (tun != null) {
                    val stats = try {
                        synchronized(hevLock) { TProxyService.TProxyGetStats() }
                    } catch (_: Throwable) { null }
                    if (stats != null && stats.size >= 4) {
                        hevFailStreak = 0
                        return Triple(stats[3], stats[1], "hev")
                    }
                    hevFailStreak++
                    if (hevFailStreak < 3) return null
                }
                val rx = TrafficStats.getUidRxBytes(Process.myUid())
                val tx = TrafficStats.getUidTxBytes(Process.myUid())
                if (rx < 0 || tx < 0) return null
                if (!loggedFallback && tun != null) {
                    loggedFallback = true
                    LogStore.error("VPN",
                        "آمار پل تونل نیامد؛ سرعت از آمار خود برنامه حساب می‌شود.")
                }
                return Triple(rx, tx, "uid")
            }

            fun alive(): Boolean = gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)

            // Baseline immediately so the first sample already has speed.
            try {
                readCounters()?.let { (d, u, src) ->
                    lastDown = d; lastUp = u; source = src
                    lastAt = System.currentTimeMillis()
                }
            } catch (_: Throwable) { /* loop below retries */ }

            while (alive()) {
                try {
                    delay(1000)
                    if (!alive()) break
                    val counters = readCounters()
                    if (counters == null) continue
                    val (downCounter, upCounter, src) = counters
                    val now = System.currentTimeMillis()
                    if (src != source || lastDown < 0 || lastAt == 0L) {
                        // Source switch / first read: re-baseline, no spike.
                        source = src; lastDown = downCounter; lastUp = upCounter
                        lastAt = now
                        continue
                    }
                    val elapsed = (now - lastAt).coerceAtLeast(1)
                    val downDelta = (downCounter - lastDown).coerceAtLeast(0)
                    val upDelta = (upCounter - lastUp).coerceAtLeast(0)
                    lastDown = downCounter; lastUp = upCounter; lastAt = now
                    sessionDown += downDelta
                    sessionUp += upDelta
                    totalDown += downDelta
                    totalUp += upDelta
                    if (!alive()) break
                    VpnState.setSessionTotals(sessionDown, sessionUp)
                    window.addLast(
                        downDelta * 1000 / elapsed to upDelta * 1000 / elapsed)
                    while (window.size > 4) window.removeFirst()
                    val avgDown = window.sumOf { it.first } / window.size
                    val avgUp = window.sumOf { it.second } / window.size
                    VpnState.setSpeed(avgDown, avgUp)
                    if (++sinceWrite >= 30) {
                        sinceWrite = 0
                        Prefs.setLong("usage_total_down", totalDown)
                        Prefs.setLong("usage_total_up", totalUp)
                    }
                    // Speed lives in the notification (not the header),
                    // updated every ~2s while connected (v6.1: always).
                    if (sinceWrite % 2 == 0) {
                        try {
                            val nm = getSystemService(NotificationManager::class.java)
                            nm.notify(NOTIF_ID, buildNotification(
                                "متصل · $activeMethodFa · " +
                                    "↓ ${fmtSpeed(avgDown)} ↑ ${fmtSpeed(avgUp)}"))
                        } catch (_: Throwable) {}
                    }
                    backoffMs = 1_000L
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    LogStore.error("VPN",
                        "آمار سرعت خطا داد و دوباره تلاش می‌شود: ${t.message}")
                    delay(backoffMs)
                    backoffMs = minOf(backoffMs * 2, 5_000L)
                }
            }
        }
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps >= 1_000_000 -> String.format("%.1f MB/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format("%.0f KB/s", bps / 1_000.0)
        else -> "$bps B/s"
    }

    /** Main port and chain/secondary ports must all be free. */
    private suspend fun waitPortsFree(
        port: Int, timeoutMs: Long = 5_000L,
    ): Boolean {
        val ports = listOf(port, port + 1, port + 2, port + 3)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val busy = ports.filter { p ->
                try {
                    ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", p)) }
                    false
                } catch (_: Exception) { true }
            }
            if (busy.isEmpty()) return true
            if (System.currentTimeMillis() >= deadline) {
                LogStore.error("VPN", "پورت‌های $busy بعد از ${timeoutMs / 1000} ثانیه هنوز آزاد نشده‌اند " +
                    "(کمکی یتیم اجرای قبلی؟).")
                return false
            }
            delay(250)
        }
    }

    private fun cleanupLocked() {
        failClosedHold = false
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        if (tun != null && TProxyService.loaded) {
            try {
                val ok = synchronized(hevLock) { TProxyService.TProxyStopService() }
                if (!ok) LogStore.error("VPN", "پل تونل (hev) هنگام توقف false برگرداند.")
            } catch (t: Throwable) {
                LogStore.error("VPN", "توقف پل تونل خطا داد: ${t.message}")
            }
        }
        Engines.stopAll()
        closeTun()
    }

    /** Early honest failure that never disturbs a kill-switch hold. */
    private fun failEarlyLocked(gen: Int, message: String) {
        if (failClosedHold && tun != null) {
            LogStore.error("VPN", message)
            VpnState.set(ConnState.ERROR,
                "$message تونل kill switch همچنان مسدود است؛ برای اینترنت مستقیم «قطع» را بزن.")
            startForegroundCompat(buildNotification("Kill switch · تونل مسدود است"))
            return
        }
        failLocked(gen, message)
    }

    private fun failLocked(gen: Int, message: String) {
        cleanupLocked()
        LogStore.error("VPN", message)
        LogStore.flush()
        // Stale generation (a newer start/stop already queued, the norm
        // during test-all): clean up our own core but never overwrite
        // the new attempt's state or drop its foreground notification.
        if (gen != generation.get()) return
        VpnState.set(ConnState.ERROR, message)
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        maybeStopSelf(gen)
    }

    private fun doStop(gen: Int) {
        val wasHold = failClosedHold
        val wasLive = VpnState.state.value in
            listOf(ConnState.CONNECTED, ConnState.PROXY) || wasHold
        cleanupLocked()
        // Vibration only when the VPN really turns off (manual), never
        // for the stop between two test protocols.
        if (wasLive && activeDepth == null) vibrateOnce()
        activeDepth = null
        VpnState.set(ConnState.IDLE, "")
        LogStore.vpn(if (wasHold)
            "قطع دستی: kill switch آزاد شد و اینترنت مستقیم برگشت."
        else "قطع شد")
        LogStore.flush()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        maybeStopSelf(gen)
    }

    private fun maybeStopSelf(gen: Int) {
        if (gen == generation.get()) stopSelf()
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }
    override fun onRevoke() {
        // The system took the TUN away; a kill-switch hold is impossible
        // after revoke and we say so instead of pretending.
        if (Prefs.killSwitch) {
            LogStore.error("VPN",
                "اجازهٔ VPN توسط سیستم پس گرفته شد؛ kill switch دیگر تونلی برای نگه‌داشتن ندارد.")
        }
        try { requestStop() } catch (_: Throwable) {}
        try { super.onRevoke() } catch (_: Throwable) {}
    }
    override fun onDestroy() {
        try {
            generation.incrementAndGet()
            statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
            if (tun != null && TProxyService.loaded) {
                try {
                    synchronized(hevLock) { TProxyService.TProxyStopService() }
                } catch (_: Throwable) {}
            }
            Engines.stopAll(); closeTun(); scope.cancel()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, notification)
            true
        } catch (e: Throwable) {
            LogStore.error("VPN",
                "startForeground خطا داد: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, KurdVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_k)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع", stop)
            .setOngoing(true).build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val EXTRA_METHOD = "method"
        const val EXTRA_COUNTRY = "country"
        const val EXTRA_TEST_MODE = "test_mode"
        /** "fast" (15s/protocol) or "deep" (30s/protocol) test depth. */
        const val EXTRA_TEST_DEPTH = "test_depth"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
    }
}
