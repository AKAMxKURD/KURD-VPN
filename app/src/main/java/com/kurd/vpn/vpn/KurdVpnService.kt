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
import com.kurd.vpn.countryHintOf
import com.kurd.vpn.R
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.CoreProcesses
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
import com.kurd.vpn.core.StunOpener
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.TestDepth
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.V2Settings
import com.kurd.vpn.core.Xray
import hev.htproxy.TProxyService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.random.Random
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
    @Volatile private var connectJob: Job? = null
    @Volatile private var failClosedHold = false
    /** Serializes every native hev call (start/stop/isRunning/stats).
     *  v6.1 crash fix: the stats/watch loops were only cancelled, not
     *  joined, so TProxyGetStats could run concurrently with
     *  TProxyStopService + TUN close + the next test's start — a native
     *  use-after-free that killed the process during test-all. */
    private val hevLock = Any()
    /** True only between a successful TProxyStartService and the stop
     *  that clears it — always read/written under [hevLock] (v6.2).
     *  GetStats/IsRunning/Stop are called ONLY while this is true, and
     *  it is cleared inside the lock BEFORE Stop, so a stats/watch loop
     *  that outlives its cancel can never touch native hev after stop
     *  (the native use-after-free crash), and double-stop is impossible. */
    private var hevRunning = false
    /** Set when TProxyStopService returns false/throws: the native hev
     *  instance may still be alive, so hev is never started again in
     *  this process (a native double-start is a SIGSEGV no try/catch
     *  can intercept — prime suspect for the test-all crash). The TUN
     *  fd is also kept open (leaked on purpose) so native threads can
     *  never touch a closed/reused fd. Closing and reopening the app
     *  clears it. Guarded by [hevLock]. */
    private var hevBroken = false
    private var leakedTun: ParcelFileDescriptor? = null
    /** Latest onStartCommand startId: stopSelf(startId) then cannot
     *  kill a newer start that arrived after a stop/failure (v6.2 —
     *  the next test protocol's start was being killed by the previous
     *  protocol's stopSelf). */
    @Volatile private var lastStartId = 0
    /** Depth of the live/last start (null = manual); test connects and
     *  test stops never vibrate. */
    @Volatile private var activeDepth: TestDepth? = null
    @Volatile private var activeMethodFa: String = ""
    // v6.13.0 (akma): auto-reconnect on network change/drop.
    // Manual disconnect always wins and never auto-reconnects.
    @Volatile private var manualStop = false
    @Volatile private var pausedByNotif = false
    /** Test paused from the notification: the current protocol
     *  finishes, the next one must not start until «ادامه تست»
     *  (UiTaskController.testPaused is the loop-side flag). */
    @Volatile private var testPausedNotif = false
    /** Pending «رفرش» restart; a stop must cancel it, otherwise the
     *  refresh reconnects 1.5s after the user tapped «قطع». */
    @Volatile private var refreshJob: Job? = null
    @Volatile private var lastMethodId: String = ""
    @Volatile private var lastCountry: String = ""
    @Volatile private var reconnectAttempts = 0
    @Volatile private var jumpHops = 0
    @Volatile private var jumpWindowStart = 0L
    private var reconnectJob: Job? = null
    @Volatile private var lastTransport: String = ""
    private var networkCallback:
        android.net.ConnectivityManager.NetworkCallback? = null
    /** v6.13.41 exact engines alive at proven connect; watchCore
     *  checks THESE (all), never "any engine somewhere". */
    @Volatile private var sessionEngineIds: Set<EngineId> = emptySet()
    /** URnetwork session live: TUN fd is owned by the SDK IoLoop
     *  (tun == null here), watch/stats must not use hev/SOCKS. */
    @Volatile private var urActive = false
    /** Per-app firewall session: blackhole TUN, no SOCKS/hev. */
    @Volatile private var firewallActive = false
    @Volatile private var firewallDroppedBytes = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // v6.2.2 FGS crash (akma's crash log, twice 2026-12-24):
        // ForegroundServiceDidNotStartInTimeException. Every
        // startForegroundService MUST call startForeground within ~5s,
        // whatever the action; the old code only did it on ACTION_START
        // after Prefs.init/defFor/buildNotification, and when that
        // failed it stopSelf()ed without ever going foreground —
        // Android then killed the whole process mid ping-test.
        // Now: foreground FIRST, unconditionally, before anything else.
        ensureForeground("KURD VPN")
        // Never throw out of onStartCommand: during test-all a crash here
        // killed the whole app (and Android showed the clear-cache dialog).
        try {
            Prefs.init(this)
            when (intent?.action) {
                ACTION_STOP -> {
                    pausedByNotif = false
                    // Plain STOP is also the internal stop between
                    // test protocols: during a test it must NOT clear
                    // a test pause or cancel the test loop (that is
                    // ACTION_TEST_STOP). Outside a test, clear any
                    // stale test-pause so the next test cannot hang.
                    if (activeDepth == null) {
                        testPausedNotif = false
                        com.kurd.vpn.UiTaskController.pauseTest(false)
                    }
                    requestStop()
                }
                // Stale notification taps must never break a running
                // test: pause/resume/refresh are manual-connect
                // actions only, ignored while a test owns the service.
                ACTION_PAUSE -> if (activeDepth == null) {
                    pausedByNotif = true; requestStop()
                    ensureForeground("مکث کرده · برای ادامه «شروع» را بزن")
                }
                ACTION_RESUME -> if (activeDepth == null) {
                    pausedByNotif = false
                    val m = lastMethodId.ifBlank { Prefs.selectedMethod }
                    val c = lastCountry.ifBlank { Prefs.country }
                    ensureForeground("در حال اتصال…")
                    requestStart(m, c, null)
                }
                ACTION_REFRESH -> if (activeDepth == null) {
                    pausedByNotif = false
                    val m = lastMethodId.ifBlank { Prefs.selectedMethod }
                    val c = lastCountry.ifBlank { Prefs.country }
                    requestStop()
                    // Generation guard + refreshJob cancel in
                    // requestStop: a «قطع» (or any newer start/stop)
                    // after «رفرش» wins, no surprise reconnect.
                    val genAfterStop = generation.get()
                    refreshJob = scope.launch {
                        kotlinx.coroutines.delay(1500)
                        if (genAfterStop == generation.get())
                            requestStart(m, c, null)
                    }
                }
                ACTION_TEST_PAUSE -> if (activeDepth != null) {
                    testPausedNotif = true
                    com.kurd.vpn.UiTaskController.pauseTest(true)
                    ensureForeground(
                        "تست مکث کرده · پروتکل فعلی تمام شود، " +
                            "بعدی شروع نمی‌شود")
                } else {
                    // No test running: never leave the pause flag set,
                    // it would hang the NEXT test at its first loop.
                    testPausedNotif = false
                    com.kurd.vpn.UiTaskController.pauseTest(false)
                }
                ACTION_TEST_RESUME -> if (activeDepth != null) {
                    testPausedNotif = false
                    com.kurd.vpn.UiTaskController.pauseTest(false)
                    ensureForeground("تست ادامه دارد…")
                } else {
                    testPausedNotif = false
                    com.kurd.vpn.UiTaskController.pauseTest(false)
                }
                ACTION_TEST_STOP -> {
                    // Real test stop from the notification: cancel
                    // the test loop AND the current protocol at once.
                    // (Plain ACTION_STOP alone left the loop waiting
                    // forever on a protocol that would never finish.)
                    testPausedNotif = false
                    com.kurd.vpn.UiTaskController.pauseTest(false)
                    activeDepth = null
                    try { com.kurd.vpn.UiTaskController.cancelTest() }
                    catch (_: Throwable) {}
                    requestStop()
                }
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
                    // If going foreground fails, do NOT queue work:
                    // Android kills a startForegroundService that never
                    // went foreground ~5s later, mid-test, which looks
                    // exactly like "the app crashes out".
                    ensureForeground("در حال اتصال · " +
                        try { defFor(methodId).fa } catch (_: Throwable) { methodId })
                    if (depth == null && activeDepth == null) {
                        testPausedNotif = false
                        com.kurd.vpn.UiTaskController.pauseTest(false)
                    }
                    requestStart(methodId, country, depth)
                }
                else -> {
                    // System restart / unknown action: the FGS obligation
                    // is already satisfied above; stay down honestly.
                    try { stopForeground(STOP_FOREGROUND_REMOVE) }
                    catch (_: Throwable) {}
                    stopSelf(startId)
                }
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

    /** Per-protocol test cap; slow engines get a longer proof budget. */
    private fun testCapMs(methodId: String, depth: TestDepth): Long =
        if (methodId == "tor_dnstt" || methodId == "i2p")
            if (depth == TestDepth.FAST) 180_000L else 300_000L
        else if (methodId == "tor_webtunnel")
            if (depth == TestDepth.FAST) 90_000L else 180_000L
        else
        // v6.11.1: a 15s FAST cap marked psiphon/smart/free/v2kurd and
        // the DNS tunnels dead even when a manual connect works.
        // Slow families get a real budget; the card still shows the
        // measured result only.
        if (methodId in listOf("lantern", "geph", "tor_snowflake", "tor_webtunnel", "tor_dnstt", "tor_obfs4", "tor_meek", "tor_conjure",
                "game", "tor", "tor_wg", "tor_masque", "wayout",
                "psiphon", "psiphon_wg", "psiphon_masque", "ai",
                "smart", "quick", "scout", "flux", "mae", "free", "v2kurd",
                "aether_manual", "brook", "clean_ip", "freesocks", "opera", "veepn",
                "firefox", "vpngate", "urnetwork", "dnscrypt",
                "wg", "masque", "wiw", "gool", "mim", "openvpn",
                "amneziawg", "wireguard_own"))
            if (depth == TestDepth.FAST) 60_000L else 90_000L
        else depth.capMs

    private fun requestStart(methodId: String, country: String, depth: TestDepth?) {
        val gen = generation.incrementAndGet()
        activeDepth = depth
        if (depth == null) {
            manualStop = false
            lastMethodId = methodId; lastCountry = country
            registerNetworkWatch()
        }
        try {
            val def = defFor(methodId)
            activeMethodFa = def.fa
            if (def.kind != Kind.INFO && def.kind != Kind.TOOL) {
                VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
                VpnState.setActiveMethod(methodId)
        LogStore.currentMethod = methodId
            }
        } catch (_: Throwable) {}
        // A newer start supersedes a still-connecting older one:
        // cancel it explicitly. Overwriting connectJob alone left
        // the older job uncancellable, so a later «قطع» cancelled
        // only the queued job while the first kept connecting.
        connectJob?.cancel()
        connectJob = scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                // A test (or any connect) must NEVER crash the app: any
                // Throwable becomes an honest ERROR on the card instead.
                // SupervisorJob alone does not do this — an uncaught
                // exception in a launch still reaches the process handler.
                try {
                    if (depth == TestDepth.FAST) {
                        // Hard cap: the WHOLE FAST test start runs
                        // under withTimeout(testCapMs). DEEP is the
                        // one unlimited «تست» (stop button cancels)
                        // and must NOT be cut by any withTimeout.
                        withTimeout(testCapMs(methodId, depth)) {
                            doStart(gen, methodId, country, depth)
                        }
                    } else {
                        doStart(gen, methodId, country, depth)
                    }
                } catch (e: TimeoutCancellationException) {
                    // Cap hit: clean up our own core/hev honestly and
                    // report the timeout; the service stays alive for
                    // the next test protocol (no stopSelf in test).
                    if (gen == generation.get()) {
                        failLocked(gen,
                            "در سقف زمانی تست (${com.kurd.vpn.core.fmtMinSec(testCapMs(methodId, depth!!) / 1000)}) وصل نشد.",
                            joinTimeoutMs = 700L)
                    } else {
                        cleanupLocked()
                    }
                } catch (e: CancellationException) {
                    try { cleanupLocked(joinTimeoutMs = 700L) }
                    catch (_: Throwable) {}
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
        manualStop = true
        reconnectJob?.cancel()
        // Stop wins over a pending refresh restart, always.
        refreshJob?.cancel(); refreshJob = null
        // Loops stop now, not only when the locked cleanup gets
        // the mutex (disconnect while connecting must be instant);
        // cleanupLocked still joins them before hev/TUN teardown.
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        unregisterNetworkWatch()
        val gen = generation.incrementAndGet()
        // v6.4.0: disconnect must be immediate, never queued behind
        // the connect lock (akma: stop while connecting did nothing
        // or came very late). Cancel connect, kill cores, reset UI
        // now; locked cleanup only finishes the job.
        val wasLive = VpnState.state.value in
            listOf(ConnState.CONNECTED, ConnState.PROXY,
                ConnState.CONNECTING)
        connectJob?.cancel(); connectJob = null
        VpnState.set(ConnState.IDLE, "")
        scope.launch(Dispatchers.IO) {
            // v6.11.2 race fix: this async stop used to land AFTER a
            // new connect/test had already started and kill its core,
            // hev or TUN (test-all: IDLE is announced before cleanup
            // finishes). Every step now checks the generation; a new
            // connect's own cleanupLocked stops the old cores anyway.
            // Capture THIS generation's TUN fd: a stale stop must
            // never close a newer connect's tunnel.
            val oldTun = tun
            try {
                Engines.stopAll { gen == generation.get() }
            } catch (_: Throwable) {}
            if (gen == generation.get()) {
                try { stopHev() } catch (_: Throwable) {}
                // UR disconnect is immediate too, not queued.
                urActive = false; firewallActive = false
                try { com.kurd.vpn.core.UrEngine.stop() }
                catch (_: Throwable) {}
            }
            if (gen == generation.get() && tun === oldTun) {
                try { closeTun() } catch (_: Throwable) {}
            }
        }
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                try {
                    doStop(gen, wasLive)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    LogStore.error("VPN", "قطع اتصال خطا داد: " +
                        "${t.javaClass.simpleName}: ${t.message}")
                    try { cleanupLocked() } catch (_: Throwable) {}
                    VpnState.set(ConnState.IDLE, "")
                    stopForegroundBounded(gen)
                }
            }
        }
    }

    /** Method definition, with v6 ids synthesized if the catalog has not
     *  caught up yet (never silently fall back to another method). */
    private fun defFor(methodId: String): MethodDef {
        val found = Methods.all.firstOrNull { it.id == methodId }
        if (found != null) {
            // v6.2 new methods route by engine/id in startCore whatever
            // kind the catalog gave them; INFO/TOOL would be rejected
            // early, so normalize those two kinds for connectable ids.
            return when {
                Engines.genericFor(found) != null &&
                    found.kind in listOf(Kind.INFO, Kind.TOOL) ->
                    found.copy(kind = Kind.XRAY, hasConfig = true)
                found.id == "clean_ip" &&
                    found.kind in listOf(Kind.INFO, Kind.TOOL) ->
                    found.copy(kind = Kind.AETHER, aetherId = "masque")
                else -> found
            }
        }
        return when (methodId) {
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
            "github_tunnel", "gscript", "lokinet",
            "whitedns", "cottendns", "slipnet", "masterdns",
            "vaydns", "dnstt",
            "store", "tools", "widget" ->
                MethodDef(methodId, methodId, methodId, "!", 0xFF9E9E9E,
                    Kind.INFO,
                    "این روش در نسخهٔ 6.1 حذف شده چون موتور واقعی قابل اتصال " +
                        "نداشت؛ اتصال جعلی ساخته نمی‌شود.", "removed")
            "amneziawg" -> MethodDef("amneziawg", "AmneziaWG", "AmneziaWG",
                "A", 0xFFE53935, Kind.XRAY,
                "هستهٔ AmneziaWG داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود.", "xray")
            // v6.2 methods, synthesized until the catalog carries them:
            // generic binary engines (config_<id> args, local SOCKS)
            // and the clean-IP scan (real CF IP ping, then aether).
            "brook" -> MethodDef("brook", "Brook", "Brook",
                "B", 0xFF26A69A, Kind.XRAY,
                "هستهٔ Brook با کانفیگ خودت وصل می‌شود.", "brook",
                engine = "brook", group = "brook", hasConfig = true,
                countries = true)
            "clean_ip" -> MethodDef("clean_ip", "آی‌پی تمیز", "Clean IP",
                "✦", 0xFFFFB300, Kind.AETHER,
                "آی‌پی‌های کلادفلر را واقعی پینگ می‌کند، بهترین را ذخیره و با همان و ماسک وصل می‌شود.",
                "aether", "masque", group = "aether",
                hasConfig = true, hasSettings = true, countries = false)
            else -> if (Methods.all.any { it.id == methodId } ||
                methodId in listOf("aether", "aethon_config",
                    "dns_sanction"))
                Methods.byId(methodId)
            else MethodDef(methodId, methodId, methodId, "!",
                0xFF9E9E9E, Kind.INFO,
                "شناسهٔ پروتکل ناشناخته است؛ به‌جای آن چیزی " +
                    "وصل نمی‌شود. پروتکل را دوباره از لیست انتخاب کن.",
                "unknown")
        }
    }

    private data class Opts(
        val depth: TestDepth? = null,
        val proxyOnlyTemp: Boolean = false,
        val aetherMethod: Method? = null,
        var scanOverride: String? = null,
        var psiphonTransport: String? = null,
        var psiphonMode: String? = null,
        var torMode: String? = null,
        val torBridgeLines: List<String> = emptyList(),
        // v6.11.0 chosen Tor exit country ("" = auto, aether Tor path;
        // non-blank = classic tor with ExitNodes, see TorClassic).
        val torCountry: String = "",
        // v6.12.1: Geph auto (measured best) must not become a
        // forced country; only a user-chosen country is proven.
        val gephChosen: Boolean = false,
        val isPsiphon: Boolean = false,
        val isTor: Boolean = false,
        // Test budget (epoch ms end of the per-protocol cap; MAX = manual)
        // and attempt position, set by doStart before startCore.
        var budgetEndMs: Long = Long.MAX_VALUE,
        var attempt: Int = 1,
        var maxAttempts: Int = 1,
        // Game attempt's proven country (handshake/Psiphon attempt 1);
        // attempt 2 (WIW !IR) clears it so stale DE never rejects it.
        var gameExpected: String? = null,
        // v6.11.1 recovery: attempt 2 runs a DIFFERENT proven route
        // (masque<->wg, psiphon_masque->psiphon_wg, tor_masque carrier
        // ->wg) instead of repeating the exact failed attempt.
        var fallbackAetherId: String? = null,
        // v6.11.12: cached gateway tried on attempt 1 (pure
        // masque/wg/gool manual only); cleared before attempt 2.
        var cachedPeer: String? = null,
        var cachedPeerKind: String = "",
        // v6.13.41 proven-exit country set (Opera region set,
        // VeePN/Firefox/VPN Gate single country). Empty = the
        // single-country expectedCountry() rules decide.
        val expectedCountries: Set<String> = emptySet(),
        // v6.13.61 Outline rotation: key for THIS attempt.
        var configOverride: String = "",
        var configName: String = "",
        var outlineFastProof: Boolean = false,
        // v6.13.61 Firefox allocated entry/bootstrap ports.
        var aiRouteId: String = "",
        var firefoxEntryPort: Int = 0,
        var firefoxBootstrapPort: Int = 0,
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
            // v6.3.0: mode buttons removed; full tunnel only.
            val psiMode: String? = null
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
            var countryEff = Prefs.aethonCountry.ifBlank { country }.uppercase()
            if (method.tor) {
                val tc = Prefs.str("tor_country", "").trim().uppercase()
                if (tc in Catalog.torExitRegions) countryEff = tc
            }
            val scan = Prefs.aethonScan.lowercase().trim()
                .takeIf { it in listOf("turbo", "balanced", "thorough", "verified", "ironclad") }
            LogStore.vpn("Aethon: پروتکل=${method.id} حالت=${modeRaw.ifBlank { "vpn" }}" +
                " کشور=${countryEff.ifBlank { "auto" }} اسکن=${scan ?: "پیش‌فرض"}" +
                " حمل‌ونقل سایفون=${transport ?: "auto"}")
            val torCountryA = if (method.tor)
                Prefs.str("tor_country", "").trim().uppercase()
                    .takeIf { it in Catalog.torExitRegions } ?: ""
                else ""
            return Opts(
                depth = depth,
                torCountry = torCountryA,
                // Proxy mode here is temporary for this connection only;
                // the global proxy_only setting is never touched.
                proxyOnlyTemp = false,
                aetherMethod = method,
                // v6.2.1: test uses the SAME scan as manual connect.
                // Forcing turbo in FAST tested a weaker scan than the
                // one that connects by hand (v5.1 behaviour restored).
                scanOverride = scan,
                psiphonTransport = transport,
                psiphonMode = psiMode,
                isPsiphon = method.psiphon || psiMode != null,
                isTor = method.tor,
            ) to countryEff
        }
        val base: Method? = when (def.kind) {
            Kind.AI -> catalogMethodOr(Prefs.str("ai_method", "psiphon_wg"), "psiphon_wg")
            Kind.GAME -> when (Prefs.str("game_method", "handshake")) {
                "psiphon_game" -> Catalog.method("psiphon_wg")
                "handshake", "" -> Catalog.method("masque")
                else -> catalogMethodOr(
                    Prefs.str("game_method", "handshake"), "masque")
            }
            Kind.AETHER -> when {
                def.id == "aether_manual" ||
                    Prefs.bool("aether_manual_once", false) -> Aether.manualMethod()
                def.id == "smart" -> null
                else -> catalogMethodOr(def.aetherId, "masque")
            }
            else -> null
        }
        val isPsiphon = base?.psiphon == true
        // v6.2.2: "Psiphon alone" / "Tor alone" really are alone first
        // (--psiphon-only / --tor-only, no WARP carrier); they used to
        // secretly ride MASQUE, which fails on akma's network, while
        // Psiphon+WG / Tor+WG connect. Attempt 2 falls back to the
        // proven WireGuard carrier (see doStart recovery).
        val aloneMode = when (def.id) {
            "psiphon" -> "only"
            else -> null
        }
        val aloneTorMode = if (def.id in
            listOf("tor", "tor_snowflake", "tor_webtunnel")) "only" else null
        // Tor PT bridge lines (v6.7.0): snowflake default/custom,
        // webtunnel user line, general tor family custom lines.
        val torLines = when (def.id) {
            "tor_snowflake" -> {
                // Custom line(s) override; default is BOTH current
                // official builtin lines (v6.11.8).
                val custom = Prefs.str("tor_snowflake_bridge", "").lines()
                    .map { it.trim() }.filter { it.isNotEmpty() }
                custom.ifEmpty { Aether.SNOWFLAKE_BRIDGES }
            }
            "tor_webtunnel" -> {
                val manual = Prefs.str("tor_webtunnel_bridge", "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                val auto = Prefs.str("tor_webtunnel_auto_bridge", "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                // Only real webtunnel lines; never obfs4/default
                // bridges substituted for WebTunnel.
                com.kurd.vpn.core.TorClassic.sanitizeBridgeLines(
                    manual + auto, onlyTransport = "webtunnel")
            }
            "tor_conjure" -> {
                val manual = Prefs.str("tor_conjure_bridge", "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (manual.isNotEmpty()) manual else try {
                    assets.open("conjure_bridge.txt")
                        .bufferedReader().readLines()
                        .map { it.trim() }
                        .filter { it.startsWith("conjure ") }
                } catch (_: Throwable) { emptyList() }
            }
            "tor_obfs4", "tor_meek" -> {
                val manual = Prefs.str("tor_${def.id}_bridge", "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                val auto = Prefs.str("tor_${def.id}_auto_bridge", "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                (manual + auto).distinct()
            }
            "tor", "tor_wg", "tor_masque" ->
                Prefs.str("tor_bridge_lines", "").lines()
                    .map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
        // Country (v6.2): Prefs.country is the Psiphon country. It is
        // imposed ONLY where a country is really selectable/provable —
        // Psiphon chains, AI (US), manual Aether (its Psiphon/exit-loc)
        // and Aethon (handled above). Config/pool/account/DNS/direct/
        // generic methods get "" so a saved Psiphon country can never
        // fail or reroute them.
        val countryEff = when {
            def.id == "geph" -> {
                // v6.8.3: free countries come from the broker itself
                // (net_status cache); US/JP/CH are NOT free (phone
                // proof). Fallback candidates: LT (proven) + broker
                // default-free CA/NL/FR/PL/DE.
                val freeList = com.kurd.vpn.core.GephEngine
                    .cachedFreeCountries()
                    .ifEmpty { listOf("LT", "DE", "NL", "CA", "PL", "FR") }
                val chosen = Prefs.str("geph_country", "").trim().uppercase()
                when {
                    chosen.isNotBlank() && chosen in freeList -> chosen
                    chosen.isNotBlank() -> {
                        LogStore.error("NET", "گف: کشور $chosen برای حساب " +
                            "رایگان داده نمی‌شود؛ خودکار وصل می‌شود " +
                            "(رایگان‌ها: ${freeList.joinToString("، ")})")
                        ""
                    }
                    else -> {
                        // Measured auto: lowest measured latency among
                        // genuinely free countries; else upstream auto.
                        val now = System.currentTimeMillis()
                        freeList
                            .map { cc -> cc to Prefs.long("geph_lat_$cc", -1) }
                            .filter { it.second > 0 &&
                                now - Prefs.long("geph_lat_at_${it.first}", 0) < 3L*24*3600_000 }
                            .minByOrNull { it.second }?.first ?: ""
                    }
                }
            }
            def.id == "wayout" ->
                Prefs.str("wayout_country", "").trim().uppercase()
            // v6.13.41 country proof: VPN Gate / Firefox chosen
            // country (own pref, else the passed country), VeePN
            // region mapped to its announced country code. Opera
            // proves a region country SET (expectedCountries).
            def.id == "vpngate" ->
                Prefs.str("vpngate_country", "").trim().uppercase()
            def.id == "gatepro" ->
                Prefs.str("gatepro_country", "").trim().uppercase()
                    .ifBlank { Prefs.str(
                        "gatepro_best_${networkKey()}", "") }
                    .ifBlank { country.trim().uppercase() }
                    .takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: ""
            def.id == "firefox" ->
                Prefs.str("firefox_country", "").trim().uppercase()
                    .takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: ""
            def.id == "warp_country" ->
                Prefs.str("warp_country_cc", "DE").trim().uppercase()
                    .takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: "DE"
            def.id == "urnetwork" ->
                Prefs.str("urnetwork_country", "").trim().uppercase()
                    .takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: ""
            def.id == "veepn" ->
                Methods.veepnRegionCountry(
                    Prefs.str("veepn_region", ""))
            def.id == "opera" -> ""
            def.kind == Kind.GAME ->
                if (Prefs.str("game_method", "auto") in
                    listOf("auto", "handshake", "psiphon_game", ""))
                    Prefs.str("game_country", "DE").trim().uppercase()
                        .ifBlank { "DE" }
                else ""
            def.id == "mami" ->
                Prefs.str("mami_country", "").trim().uppercase()
            def.kind == Kind.AUTO ->
                Prefs.str("${def.id}_country", "").trim().uppercase()
            isPsiphon || def.kind == Kind.AI ||
                (def.id == "aether_manual" &&
                    manualChainMode("aether_manual_tor") !in
                        listOf("chain", "only")) -> country.uppercase()
            def.id in listOf("tor", "tor_wg", "tor_masque",
                "tor_snowflake", "tor_webtunnel", "tor_obfs4",
                "tor_meek") ->
                Prefs.str("tor_country", "").trim().uppercase()
                    .takeIf { it in Catalog.torExitRegions } ?: ""
            // v6.13.41: manual Aether with Tor on + a chosen Tor
            // exit country routes to classic Tor (ExitNodes).
            def.id == "aether_manual" &&
                manualChainMode("aether_manual_tor") in
                    listOf("chain", "only") ->
                Prefs.str("tor_country", "").trim().uppercase()
                    .takeIf { it in Catalog.torExitRegions } ?: ""
            else -> ""
        }
        val expectedCountries: Set<String> = when (def.id) {
            "opera" -> Methods.operaRegionCountries(
                Prefs.str("opera_region", ""))
            "veepn", "firefox", "vpngate", "gatepro", "warp_country", "urnetwork" ->
                if (countryEff.isNotBlank()) setOf(countryEff)
                else emptySet()
            else -> emptySet()
        }
        return Opts(
            depth = depth,
            // v6.2.1: no scan override in test — the test must measure
            // the same connection the user makes by hand (balanced),
            // not a forced weaker turbo scan.
            scanOverride = null,
            psiphonMode = aloneMode,
            torMode = aloneTorMode,
            torCountry = if (def.id in listOf("tor", "tor_wg",
                "tor_masque", "tor_snowflake", "tor_webtunnel",
                "tor_obfs4", "tor_meek"))
                countryEff.takeIf {
                    it in Catalog.torExitRegions } ?: "" else "",
            gephChosen = def.id == "geph" &&
                Prefs.str("geph_country", "").trim().isNotBlank(),
            isPsiphon = isPsiphon,
            isTor = base?.tor == true ||
                (def.id == "aether_manual" &&
                    manualChainMode("aether_manual_tor") in
                        listOf("chain", "only")),
            torBridgeLines = torLines,
            expectedCountries = expectedCountries,
        ) to countryEff
    }

    private fun isDnsOnlyMethod(def: MethodDef): Boolean =
        def.id in listOf("dns_changer", "iran_config") ||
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
        // Outline: TUN DNS is exactly 1.1.1.1 (no IPv6 DNS,
        // see allowIpv6Dns), answered by DoH in the core.
        def.id == "outline" -> listOf("1.1.1.1")
        def.id == "dnscrypt" -> listOf("127.0.0.1")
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
        // v6.11.12: v2kurd/free "VPN DNS" setting is real now.
        def.id in listOf("v2kurd", "free") -> {
            val v = V2Settings.str(def.id, "vpn_dns", "").trim()
            if (validIpAny(v)) listOf(v) else listOf(Xray.generalDns())
        }
        else -> listOf(Xray.generalDns())
    }

    private fun proofDomainFor(def: MethodDef): String = when {
        def.kind == Kind.AI -> "gemini.google.com"
        def.id == "dns_changer" || def.id == "iran_config" ||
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
        val (opts, resolvedCountry) = resolveOpts(def, country, depth)
        var countryEff = resolvedCountry
        // Hard per-protocol test cap: FAST 15s, DEEP 30s, counted from
        // here (cleanup + core + proof + TUN all inside the budget).
        if (depth != null) {
            // Slow engines (Lantern/Geph/Tor PT) get a longer proof
            // budget in tests; a 15s cap marked them dead while the
            // manual connect works (v6.7.0).
            // v6.13.12 (akma): the one «تست» button has NO
            // per-protocol time limit — it runs until the protocol
            // connects or definitively fails (stop button cancels).
            // 24h budget = effectively unlimited, overflow-safe.
            opts.budgetEndMs = System.currentTimeMillis() +
                if (depth == TestDepth.DEEP) 24L * 3600_000L
                else testCapMs(def.id, depth)
        }
        // Honest early failures (before touching any live tunnel/hold).
        // v6.5.0: AmneziaWG has a real engine now (libawg.so); no
        // early failure — startCore routes it to AwgEngine.
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            failEarlyLocked(gen, def.descFa)
            return
        }
        // Conjure is experimental upstream; engine + public bridge
        // are bundled, failure is reported honestly by TorClassic.
        // WebTunnel with no saved line auto-fetches via Moat in
        // startTorClassic; manual paste stays an optional fallback.
        if (opts.isPsiphon && opts.psiphonMode != "reverse" &&
            countryEff.isNotBlank() && countryEff !in Catalog.psiphonRegions) {
            // v6.2.1: never refuse the whole connection over a saved
            // country Psiphon does not offer — connect with auto exit
            // and say so in the log (v5.1 let the connection proceed).
            LogStore.error("VPN",
                "کشور $countryEff در سایفون نیست؛ با خروجی خودکار وصل می‌شود. " +
                    "کشور دیگری از لیست انتخاب کن.")
            countryEff = ""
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
        if (!testMode) VpnState.setConnectStage(
            "در حال پیدا کردن سرور")
        if (!testMode) Prefs.setSelectedMethod(methodId)
        V2Settings.activeScope =
            if (def.id in listOf("v2kurd", "free")) def.id else ""
        var port = if (V2Settings.activeScope.isNotBlank())
            V2Settings.int(def.id, "local_port", Prefs.localPort)
                .coerceIn(1024, 65520)
            else Prefs.localPort
        // Firefox core owns fixed 10810 (SOCKS) / 10820 (dashboard);
        // the main SOCKS must never sit on either.
        if (def.id == "firefox" && port in listOf(10810, 10820)) {
            LogStore.net("پورت اصلی روی پورت ثابت فایرفاکس بود؛ جابه‌جا شد")
            port += 22
        }
        val proxyOnly = Prefs.proxyOnly || opts.proxyOnlyTemp
        val dnsServers = dnsServersFor(def)
        val privateDnsWarn = privateDnsWarning()
        if (privateDnsWarn != null && (isDnsOnlyMethod(def) || def.kind == Kind.AI)) {
            LogStore.error("VPN", "هشدار: $privateDnsWarn")
        }
        LogStore.vpn("شروع اتصال: ${def.fa}" +
            (if ((opts.isPsiphon || opts.torCountry.isNotBlank()) &&
                countryEff.isNotBlank())
                " کشور=$countryEff" else "") +
            " پورت=$port DNS=${dnsServers.joinToString(",")}" +
            (if (depth == TestDepth.FAST)
                " (تست سریع: حداکثر ${com.kurd.vpn.core.fmtMinSec(testCapMs(def.id, depth) / 1000)})"
                else if (depth == TestDepth.DEEP) " (تست: بدون سقف زمانی)"
                else "") +
            if (proxyOnly) " (حالت پروکسی: بدون کلید VPN)" else " (تونل کامل)")
        if (failClosedHold) {
            LogStore.vpn("وصل دستی: تونل مسدود kill switch آزاد و اتصال تازه شروع می‌شود.")
        }
        cleanupLocked(joinTimeoutMs = if (testMode)
            (opts.remainingMs() / 5).coerceIn(0L, 2_000L) else 2_000L)
        // Already foreground since onStartCommand; a notification
        // refresh failure is logged inside ensureForeground and must
        // never kill a working connection attempt.
        ensureForeground("در حال اتصال · ${def.fa}")
        // URnetwork owns the packet path (SDK DeviceLocal + IoLoop
        // on the TUN fd): no SOCKS, no hev, no local port. Separate
        // branch so the proven hev path is untouched.
        if (def.id == "firewall") {
            doStartFirewall(gen, def, opts, depth, proxyOnly)
            return
        }
        if (Prefs.bool("firewall_enabled", false) &&
            Prefs.strSet("firewall_blocked").isNotEmpty()) {
            // Honest limit (Android: one TUN; hev path has no
            // per-app UID drop): never pretend blocked apps are
            // blocked while a protocol tunnel is connected.
            LogStore.error("VPN",
                "فایروال روشن است ولی وقتی پروتکل وصل است جدا اعمال " +
                    "نمی‌شود (اندروید فقط یک تونل اجازه می‌دهد)؛ " +
                    "برنامه‌های انتخابی الان از همین پروتکل می‌روند. " +
                    "برای قطع واقعی اینترنتشان، پروتکل را قطع و " +
                    "فایروال را وصل کن.")
        }
        if (def.id == "urnetwork") {
            doStartUr(gen, def, countryEff, opts, depth, proxyOnly)
            return
        }
        var portsNeeded = neededPorts(def, opts, port)
        if (!waitPortsFree(portsNeeded,
                if (testMode) minOf(2_500L, opts.remainingMs() / 4)
                    .coerceAtLeast(0L) else 5_000L)) {
            failLocked(gen, "پورت $port آزاد نشد؛ یک برنامهٔ دیگر یا اتصال قبلی آن را گرفته است.")
            return
        }
        // Attempt 1, then one recovery attempt for aether-family methods
        // (manual and DEEP test; FAST test is a single attempt).
        var forceH2: Boolean? = null
        var lastError = "اتصال برقرار نشد. لاگ را ببین."
        // v6.11.10: tor/snowflake/mim/psiphon+masque/tor+masque get a
        // long manual attempt (360s in startCore) instead of 2x180s
        // identical attempts that killed the core mid-progress on
        // akma's phone (obfs4 bridges, snowflake rendezvous, mim inner
        // edges, masque rescans all continue inside the core). Test
        // modes keep their caps and the DEEP recovery attempt.
        // v6.11.11: maxAttempts was 1 for long-wait manual methods but
        // the recovery branch still logged "تلاش دوم" and continued
        // into a loop that had already ended — a phantom retry
        // (psiphon+masque and snowflake logs, 2026-12-27). Now a
        // second attempt exists but is only taken when the core
        // exited on its own before the app deadline (e.g. core
        // psiphon internal timeout); a full 360s app timeout is
        // final, so snowflake/tor do not run another identical 6min.
        // v6.13.61 Outline rotation: up to 8 saved proven
        // keys, selected first; +1 slot to return to the
        // best slow-but-working key if the rest are worse.
        // Outline with <4 saved keys: fetch fresh list at
        // connect so rotation really has next keys (akma
        // log: only 1 key, DNS failed, stopped).
        if (def.id == "outline" && !testMode &&
            com.kurd.vpn.core.FreeExtras.outlineSavedKeys()
                .size < 4) {
            try {
                LogStore.net("Outline: کلید ذخیره کم است؛ " +
                    "لیست تازه گرفته می‌شود تا کلید بعدی باشد…")
                val fresh = com.kurd.vpn.core.FreeExtras
                    .fetchOutlineKeys(24)
                if (fresh.isNotEmpty())
                    com.kurd.vpn.core.FreeExtras
                        .saveOutlineKeys(fresh)
            } catch (_: Throwable) {}
        }
        val outlineKeys = if (def.id == "outline")
            com.kurd.vpn.core.FreeExtras.outlineSavedKeys()
                .take(8) else emptyList()
        var outlineBest: com.kurd.vpn.core.FreeExtras
            .OutlineKey? = null
        var outlineBestBps = -1L
        var outlineFallback = false
        val maxAttempts = when {
            outlineKeys.isNotEmpty() &&
                depth != TestDepth.FAST ->
                outlineKeys.size +
                    if (outlineKeys.size > 1 && !testMode) 1 else 0
            depth == TestDepth.FAST -> 1
            // AI auto-fallback chain: chosen/memory route, then
            // psiphon_wg, psiphon_masque, psiphon_wgmasque.
            def.kind == Kind.AI -> 4
            else -> 2
        }
        opts.maxAttempts = maxAttempts
        for (attempt in 1..maxAttempts) {
            opts.attempt = attempt
            if (outlineKeys.isNotEmpty()) {
                if (attempt > outlineKeys.size) {
                    val best = outlineBest ?: break
                    outlineFallback = true
                    opts.configOverride = best.text
                    opts.configName = best.name
                    opts.outlineFastProof = false
                    LogStore.net("Outline: برگشت به بهترین کلید " +
                        "سالم «${best.name}»")
                } else {
                    val key = outlineKeys[attempt - 1]
                    opts.configOverride = key.text
                    opts.configName = key.name
                    opts.outlineFastProof = !testMode
                    LogStore.net("Outline: $attempt. کلید " +
                        "«${key.name}»" +
                        (if (key.country.isNotBlank())
                            " (${key.country})" else "") +
                        (if (key.delayMs > 0)
                            " · پینگ ذخیره ${key.delayMs} ms"
                            else "") + " امتحان می‌شود…")
                }
            }
            if (testMode && opts.remainingMs() < 2_500L) {
                lastError = "در سقف زمانی تست (${com.kurd.vpn.core.fmtMinSec(testCapMs(def.id, depth!!) / 1000)}) وصل نشد."
                break
            }
            if (gen != generation.get()) { cleanupLocked(); return }
            if (!testMode) VpnState.setConnectStage("در حال وصل شدن")
            VpnState.setHealthStage("موتور")
            LogStore.vpn("مرحله 1: شروع هسته…" +
                if (attempt == 2) " (تلاش دوم — هسته دوباره شروع می‌شود)" else "")
            val core = startCore(def, countryEff, port, gen, forceH2, opts, dnsServers)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (core.isFailure) {
                lastError = core.exceptionOrNull()?.message ?: "هسته خطا داد"
                if (outlineKeys.isNotEmpty() &&
                    attempt < maxAttempts &&
                    (attempt < outlineKeys.size ||
                        outlineBest != null)) {
                    LogStore.error("VPN", "Outline: $attempt. " +
                        "«${opts.configName}» نشد؛ کلید بعدی…")
                    cleanupLocked(joinTimeoutMs = 2_000L)
                    if (!waitPortsFree(portsNeeded, 5_000L)) break
                    continue
                }
                if ((attempt == 1 || def.kind == Kind.AI) &&
                    attempt < maxAttempts &&
                    canRecover(def, opts) &&
                    !isFinalLongTimeout(def, opts, lastError)) {
                    applyOnlyModeFallback(def, opts)
                    clearCachedPeer(opts)
                    portsNeeded = neededPorts(def, opts, port)
                    forceH2 = recoveryH2(def, opts, forceH2)
                    LogStore.error("VPN", "$lastError — تلاش دوم: ${recoveryNote(def, opts, forceH2)}")
                    cleanupLocked(joinTimeoutMs = if (testMode)
                        (opts.remainingMs() / 5).coerceIn(0L, 2_000L) else 2_000L)
                    if (!waitPortsFree(portsNeeded,
                            if (testMode) minOf(2_000L, opts.remainingMs() / 4)
                                .coerceAtLeast(0L) else 5_000L)) break
                    continue
                }
                break
            }
            LogStore.vpn("مرحله 2: SOCKS آماده شد")
            // Proof BEFORE the TUN: hev UDP mode + TUN DNS come from
            // measured facts, and failure never blackholes the phone.
            val proof = verifyTraffic(def, opts, countryEff, port, gen, dnsServers)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (proof == null) {
                lastError = if (def.id in listOf("openvpn", "vpngate") &&
                    SingBox.openVpnTerminalError == "cipher")
                    "OpenVPN وصل نشد: سرور و کانفیگ روی روش رمزگذاری " +
                        "به توافق نرسیدند. فایل کانفیگ را دوباره از " +
                        "منبعش بگیر؛ شاید سرور عوض شده باشد."
                else if (def.id in listOf("openvpn", "vpngate") &&
                    SingBox.openVpnAuthFailed)
                    "OpenVPN وصل نشد: سرور احراز هویت را قبول نکرد. " +
                        "اگر این کانفیگ نام کاربری و رمز دارد در صفحهٔ " +
                        "OpenVPN بنویس؛ اگر ندارد، فایل کانفیگ را دوباره " +
                        "از منبعش بگیر، شاید منقضی شده باشد."
                else "ترافیک، خروجی یا DNS از اتصال اثبات نشد؛ «متصل» اعلام نمی‌شود. لاگ را ببین."
                if (outlineKeys.isNotEmpty() &&
                    attempt < maxAttempts &&
                    (attempt < outlineKeys.size ||
                        outlineBest != null)) {
                    LogStore.error("VPN", "Outline: $attempt. " +
                        "«${opts.configName}» ترافیک/DNS نداد؛ " +
                        "کلید بعدی…")
                    cleanupLocked(joinTimeoutMs = 2_000L)
                    if (!waitPortsFree(portsNeeded, 5_000L)) break
                    continue
                }
                if ((attempt == 1 || def.kind == Kind.AI) &&
                    attempt < maxAttempts &&
                    canRecover(def, opts) &&
                    !isFinalLongTimeout(def, opts, lastError)) {
                    applyOnlyModeFallback(def, opts)
                    clearCachedPeer(opts)
                    portsNeeded = neededPorts(def, opts, port)
                    forceH2 = recoveryH2(def, opts, forceH2)
                    LogStore.error("VPN", "تلاش دوم: ${recoveryNote(def, opts, forceH2)}")
                    cleanupLocked(joinTimeoutMs = if (testMode)
                        (opts.remainingMs() / 5).coerceIn(0L, 2_000L) else 2_000L)
                    if (!waitPortsFree(portsNeeded,
                            if (testMode) minOf(2_000L, opts.remainingMs() / 4)
                                .coerceAtLeast(0L) else 5_000L)) break
                    continue
                }
                break
            }
            // v6.13.44 item 3: Psiphon throughput check. A proven
            // but slow (<0.9 Mbps) Psiphon server is switched once:
            // same chosen country = fresh server, auto = next
            // region. Toggle in Psiphon settings, default on.
            if (opts.isPsiphon && !testMode && attempt == 1 &&
                Prefs.bool("psiphon_speed_switch", true)) {
                val downBps = com.kurd.vpn.core.FreeExtras
                    .measureBps(port)
                val upBps = com.kurd.vpn.core.FreeExtras
                    .measureUpBps(port)
                val bps = when {
                    downBps > 0 && upBps > 0 ->
                        (downBps * 3 + upBps) / 4
                    downBps > 0 -> downBps
                    else -> upBps
                }
                LogStore.net("Outline: دانلود واقعی " +
                    (if (downBps > 0) String.format(
                        java.util.Locale.US, "%.2f Mbps",
                        downBps / 1_000_000.0) else "نامشخص") +
                    " · آپلود واقعی " +
                    (if (upBps > 0) String.format(
                        java.util.Locale.US, "%.2f Mbps",
                        upBps / 1_000_000.0) else "نامشخص"))
                if (bps > 0) {
                    val mbps = bps / 1_000_000.0
                    LogStore.net("سایفون: سرعت واقعی " +
                        String.format(java.util.Locale.US,
                            "%.2f", mbps) + " Mbps")
                    if (bps < 900_000) {
                        val regions = listOf("DE", "NL", "GB",
                            "CA", "FR", "US")
                        val next = if (countryEff.isBlank())
                            regions.first()
                        else countryEff
                        LogStore.error("NET",
                            "سایفون کند است (کمتر از 0.9 Mbps)؛ " +
                                "سرور عوض می‌شود" +
                                if (countryEff.isBlank())
                                    " و کشور $next امتحان می‌شود"
                                else " (همان کشور $countryEff)")
                        countryEff = next
                        cleanupLocked(joinTimeoutMs = 2_000L)
                        if (!waitPortsFree(portsNeeded, 5_000L))
                            break
                        continue
                    }
                } else {
                    LogStore.net("سایفون: سنجش سرعت جواب نداد؛ " +
                        "همان سرور می‌ماند")
                }
            }
            // Outline slow-key rotation: proven but ping
            // >=350ms -> measure real bps; under 0.9 Mbps
            // with spares left, keep it as best fallback
            // and try the next key. Unknown bps = keep.
            if (def.id == "outline" && !testMode &&
                !outlineFallback &&
                Prefs.bool("outline_speed_test", true) &&
                attempt <= outlineKeys.size &&
                (attempt < outlineKeys.size ||
                    outlineBest != null)) {
                val bps = com.kurd.vpn.core.FreeExtras
                    .measureBps(port)
                if (bps > 0) {
                    LogStore.net("Outline: سرعت واقعی " +
                        String.format(java.util.Locale.US,
                            "%.2f", bps / 1_000_000.0) + " Mbps")
                    if (bps < 900_000 &&
                        (attempt < outlineKeys.size ||
                            bps < outlineBestBps)) {
                        if (bps > outlineBestBps) {
                            outlineBestBps = bps
                            outlineBest =
                                outlineKeys[attempt - 1]
                        }
                        LogStore.error("NET", "Outline: کلید " +
                            "کند است؛ کلید بعدی امتحان می‌شود " +
                            "(بهترین سالم نگه داشته شد)")
                        cleanupLocked(joinTimeoutMs = 2_000L)
                        if (!waitPortsFree(portsNeeded, 5_000L))
                            break
                        continue
                    }
                } else {
                    LogStore.net("Outline: سنجش سرعت جواب " +
                        "نداد؛ همان کلید می‌ماند")
                }
            }
            if (def.id == "outline" &&
                opts.configOverride.isNotBlank()) {
                com.kurd.vpn.core.FreeExtras.updateOutlineWinner(
                    opts.configOverride, opts.configName,
                    proof.ping, proof.exit?.loc ?: "")
                LogStore.net("Outline: کلید «${opts.configName}» " +
                    "وصل شد و انتخاب ذخیره شد")
            }
            if (def.kind == Kind.AI && !testMode &&
                opts.aiRouteId.isNotBlank()) {
                Prefs.setStr("ai_last_route_${networkKey()}",
                    opts.aiRouteId)
                LogStore.net("AI: راه ${opts.aiRouteId} برای " +
                    "همین شبکه ذخیره شد؛ دفعهٔ بعد اول همین می‌آید.")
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
            if (synchronized(hevLock) { hevBroken }) {
                failLocked(gen,
                    "پل تونل در اجرای قبلی درست بسته نشد؛ برای امنیت برنامه را " +
                        "کامل ببند و دوباره باز کن، بعد وصل شو.")
                return
            }
            VpnState.setHealthStage("تونل")
            LogStore.vpn("مرحله 3: ساخت تونل…")
            if (Prefs.bool("split_enabled", false) &&
                Prefs.str("split_mode", "exclude") == "only" &&
                Prefs.strSet("split_bypass").isEmpty()) {
                failLocked(gen, "اسپلیت تونل روی «فقط برنامه‌های " +
                    "انتخابی» است ولی هیچ برنامه‌ای انتخاب نشده؛ " +
                    "اول برنامه انتخاب کن یا حالت را عوض کن. " +
                    "تونل خالی ساخته نمی‌شود.")
                return
            }
            val game = def.kind == Kind.GAME
            val allowIpv6Dns = !isDnsOnlyMethod(def) &&
                def.kind != Kind.AI && def.id != "outline"
            val fd = establishTun(game, dnsServers, allowIpv6Dns,
                ipv6Tun = def.kind != Kind.AI)
            if (gen != generation.get()) { fd?.close(); cleanupLocked(); return }
            if (fd == null) {
                failLocked(gen, "ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)")
                return
            }
            tun = fd
            val conf = writeHevConfig(port, game, proof.hevUdpTcp,
                ipv6Tun = def.kind != Kind.AI)
            val started = try {
                synchronized(hevLock) {
                    val ok = TProxyService.TProxyStartService(
                        conf.absolutePath, fd.fd)
                    // Flag only after a successful start, inside the lock.
                    if (ok) hevRunning = true
                    ok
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
                        synchronized(hevLock) {
                            if (hevRunning) TProxyService.TProxyIsRunning()
                            else false
                        }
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
        // v6.13.6: MASQUE failed end-to-end manually — the first
        // SNI name may have been learned/cut; rotate it to the back
        // so the next connect leads with the next clean name.
        if (depth == null && isMasqueFamily(def, opts)) {
            com.kurd.vpn.core.MasqueSni.order().firstOrNull()?.let {
                com.kurd.vpn.core.MasqueSni.markCut(it)
            }
        }
        if (def.id == "tor_snowflake") {
            // Only when the failure really is the DataChannel case
            // (broker/peer reached, WebRTC channel never opened) —
            // never as a blanket explanation for every failure.
            val ownLog = try {
                LogStore.dump(method = def.id)
            } catch (_: Throwable) { "" }
            val dataChannelCase = listOf(lastError, ownLog).any {
                it.contains("DataChannel", true) ||
                    it.contains("data channel", true) ||
                    it.contains("snowflake", true) &&
                        (it.contains("broker", true) ||
                            it.contains("بروکر") ||
                            it.contains("webrtc", true))
            }
            if (dataChannelCase) {
                lastError += " بروکر اسنوفلیک جواب می‌دهد و همتا پیدا " +
                    "می‌شود، ولی کانال دادهٔ WebRTC (DataChannel) روی این " +
                    "اینترنت باز نمی‌شود؛ این محدودیت شبکه است، نه خرابی " +
                    "برنامه. «تور» یا «تور + ماسک» را بزن."
            }
        }
        failLocked(gen, lastError)
    }

    /**
     * URnetwork connect: prove the provider window first (no TUN
     * blackhole on failure), then establish the TUN with the SDK's
     * own tunnel address/DNS/MTU and hand the detached fd to the
     * SDK IoLoop. Exit country = connect location's country with a
     * satisfied window; own-app traffic bypasses the TUN, so no
     * direct IP check from this process is used as proof.
     */

    /**
     * Per-app firewall (akma 2027-01-01 «همه رو اضافه کن»): a real
     * blackhole TUN containing ONLY the chosen apps
     * (addAllowedApplication per blocked app, all IPv4+IPv6 routes
     * inside, packets drained and dropped, no forwarder). Every
     * other app stays direct. Android allows one TUN and the hev
     * protocol path cannot drop by app UID, so while a protocol
     * tunnel is connected the firewall is NOT silently applied —
     * that limit is stated in the panel and logged on connect.
     */
    private suspend fun doStartFirewall(
        gen: Int, def: MethodDef, opts: Opts,
        depth: TestDepth?, proxyOnly: Boolean,
    ) {
        if (proxyOnly) {
            failLocked(gen, "فایروال حالت پروکسی ندارد؛ حالت پروکسی " +
                "را خاموش کن تا تونل مسدود ساخته شود.")
            return
        }
        if (opts.testMode) {
            failLocked(gen, "فایروال تست اتصال ندارد؛ خودش یک " +
                "قابلیت است، نه پروتکل.")
            return
        }
        val blocked = Prefs.strSet("firewall_blocked")
            .filter { it != packageName }.toSet()
        if (blocked.isEmpty()) {
            failLocked(gen, "اول در تنظیمات فایروال برنامه‌هایی که " +
                "اینترنتشان قطع شود را تیک بزن، بعد وصل شو.")
            return
        }
        VpnState.setHealthStage("تونل")
        if (depth == null) VpnState.setConnectStage("در حال وصل شدن")
        val builder = Builder()
            .setSession("KURD VPN Firewall")
            .setMtu(1500)
            .setBlocking(true)
        try {
            builder.addAddress("10.10.0.2", 32)
            builder.addRoute("0.0.0.0", 0)
            builder.addDnsServer("10.10.0.1")
            try {
                builder.addAddress("fd00:10::2", 128)
                builder.addRoute("::", 0)
            } catch (e: Exception) {
                LogStore.error("VPN",
                    "فایروال: مسیر IPv6 ساخته نشد: ${e.message}")
            }
            var added = 0
            for (pkg in blocked) {
                try {
                    builder.addAllowedApplication(pkg); added++
                } catch (e: Exception) {
                    LogStore.error("VPN",
                        "فایروال: برنامهٔ $pkg پیدا نشد و رد شد")
                }
            }
            if (added == 0) {
                failLocked(gen, "هیچ‌کدام از برنامه‌های انتخابی " +
                    "پیدا نشدند؛ لیست فایروال را دوباره انتخاب کن.")
                return
            }
            val fd = builder.establish()
            if (fd == null) {
                failLocked(gen, "ساخت تونل فایروال ناموفق بود " +
                    "(اجازهٔ VPN داده نشد؟)")
                return
            }
            tun = fd
            firewallActive = true
            firewallDroppedBytes = 0L
            Prefs.setBool("firewall_enabled", true)
            // Drain + drop: blocked apps' packets go nowhere.
            Thread {
                val buf = ByteArray(32767)
                try {
                    java.io.FileInputStream(fd.fileDescriptor).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            firewallDroppedBytes += n
                        }
                    }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true; name = "kurd-firewall" }.start()
            LogStore.vpn("فایروال روشن شد: اینترنت $added برنامه " +
                "کامل قطع است (تونل مسدود)؛ بقیهٔ گوشی مستقیم و " +
                "آی‌پی عوض نمی‌شود. برای برگشت، فایروال را قطع کن.")
            val proof = Proof(-1L, null, hevUdpTcp = false, dnsMs = -1L)
            connectedLocked(gen, def, 0,
                "فایروال · اینترنت $added برنامه قطع است · بقیه مستقیم",
                "متصل · فایروال هر برنامه", proof,
                proxy = false, depth = depth)
        } catch (t: Throwable) {
            firewallActive = false
            failLocked(gen, "فایروال شروع نشد: " +
                (t.message ?: t.javaClass.simpleName))
        }
    }

    private suspend fun doStartUr(
        gen: Int, def: MethodDef, countryEff: String, opts: Opts,
        depth: TestDepth?, proxyOnly: Boolean,
    ) {
        if (proxyOnly) {
            failLocked(gen, "URnetwork حالت پروکسی ندارد؛ " +
                "حالت پروکسی را خاموش کن و با تونل کامل وصل شو.")
            return
        }
        if (!com.kurd.vpn.core.UrEngine.hasAccount()) {
            failLocked(gen, "اول در تنظیمات URnetwork دکمهٔ " +
                "«ساخت حساب فوری» را بزن (ایمیل و کارت نمی‌خواهد)، " +
                "بعد وصل شو.")
            return
        }
        if (Prefs.bool("split_enabled", false) &&
            Prefs.str("split_mode", "exclude") == "only" &&
            Prefs.strSet("split_bypass").isEmpty()) {
            failLocked(gen, "اسپلیت تونل روی «فقط برنامه‌های " +
                "انتخابی» است ولی هیچ برنامه‌ای انتخاب نشده؛ " +
                "اول برنامه انتخاب کن یا حالت را عوض کن.")
            return
        }
        val timeoutMs = if (opts.testMode)
            (opts.remainingMs() - 3_000L).coerceIn(10_000L, 90_000L)
        else 120_000L
        VpnState.setHealthStage("موتور")
        if (depth == null) VpnState.setConnectStage("در حال وصل شدن")
        val info = try {
            com.kurd.vpn.core.UrEngine.startAndProve(
                this, countryEff, timeoutMs,
                cancelled = { gen != generation.get() })
        } catch (e: CancellationException) {
            com.kurd.vpn.core.UrEngine.stop()
            throw e
        } catch (t: Throwable) {
            if (gen == generation.get())
                failLocked(gen, t.message
                    ?: "URnetwork وصل نشد؛ لاگ را ببین.")
            else com.kurd.vpn.core.UrEngine.stop()
            return
        }
        if (gen != generation.get()) {
            com.kurd.vpn.core.UrEngine.stop()
            return
        }
        VpnState.setHealthStage("تونل")
        LogStore.vpn("مرحله 3: ساخت تونل URnetwork…")
        val fd = establishUrTun(info)
        if (fd == null) {
            failLocked(gen, "ساخت تونل URnetwork ناموفق بود " +
                "(اجازهٔ VPN داده نشد؟)")
            return
        }
        try {
            // Ownership of the fd moves to the SDK pump here.
            com.kurd.vpn.core.UrEngine.attachTun(fd)
        } catch (t: Throwable) {
            try { fd.close() } catch (_: Throwable) {}
            failLocked(gen, "پمپ تونل URnetwork شروع نشد: " +
                (t.message ?: t.javaClass.simpleName))
            return
        }
        urActive = true
        LogStore.vpn("تونل URnetwork روشن شد؛ کلید VPN باید " +
            "بالای گوشی بیاید · اشتراک‌گذاری خاموش و قفل")
        val detail = "URnetwork · کشور " +
            info.country.ifBlank { "نامشخص" } +
            " · ${info.providers} ارائه‌دهنده · اشتراک‌گذاری خاموش"
        // Ping stays unknown (-1): no SOCKS to probe honestly.
        val proof = Proof(-1L,
            if (info.country.length == 2)
                NetTools.ExitInfo("", info.country, "") else null,
            hevUdpTcp = false, dnsMs = -1L)
        connectedLocked(gen, def, 0, detail,
            "متصل · ${def.fa}", proof, proxy = false, depth = depth)
    }

    /** TUN for URnetwork: SDK tunnel address/DNS/MTU, split rules
     *  honoured, own app always out (SDK transport must not loop). */
    private fun establishUrTun(
        info: com.kurd.vpn.core.UrEngine.TunnelInfo,
    ): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(info.mtu.coerceIn(1100, 1500))
            .setBlocking(false)
        try { builder.addAddress(info.ipv4, 32) }
        catch (e: Exception) {
            LogStore.error("VPN",
                "نشانی تونل URnetwork درست نبود: ${e.message}")
            return null
        }
        builder.addRoute("0.0.0.0", 0)
        for (dns in info.dns4) {
            try { builder.addDnsServer(dns) } catch (_: Exception) {}
        }
        if (info.ipv6.isNotBlank()) {
            try {
                builder.addAddress(info.ipv6,
                    info.ipv6Prefix.coerceIn(64, 128))
                builder.addRoute("::", 0)
                for (dns in info.dns6) {
                    try { builder.addDnsServer(dns) }
                    catch (_: Exception) {}
                }
            } catch (e: Exception) {
                LogStore.error("VPN",
                    "مسیر IPv6 تونل URnetwork ساخته نشد: ${e.message}")
            }
        }
        val splitOn = Prefs.bool("split_enabled", false)
        val splitMode = Prefs.str("split_mode", "exclude")
        if (splitOn && splitMode == "only" &&
            Prefs.strSet("split_bypass").isEmpty()) {
            // Never fall back to all-apps: that is the opposite of
            // what the user chose. No tunnel is built.
            LogStore.error("VPN", "اسپلیت «فقط انتخابی» بدون " +
                "برنامهٔ انتخاب‌شده؛ تونل ساخته نشد.")
            return null
        }
        if (splitOn && splitMode == "only" &&
            Prefs.strSet("split_bypass").isNotEmpty()) {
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
            try { builder.addDisallowedApplication(packageName) }
            catch (_: Exception) {}
        }
        return try { builder.establish() }
        catch (e: Exception) {
            LogStore.error("VPN", "ساخت تونل خطا داد: ${e.message}")
            null
        }
    }

    private fun detailFor(
        def: MethodDef, dnsServers: List<String>, proof: Proof,
        privateDnsWarn: String?,
    ): String {
        val base = when {
            def.id == "dns_changer" ->
                "DNS چنجر · ${dnsServers.joinToString(" / ")} (فقط DNS عوض می‌شود، آی‌پی عوض نمی‌شود)"
            def.id == "dnscrypt" ->
                "DNSCrypt · DNS رمزنگاری‌شده (فقط DNS؛ آی‌پی عوض نمی‌شود)"
            def.id == "i2p" ->
                "I2P (آزمایشی) · شبکهٔ داخلی ‎.i2p‎ اثبات شد؛ اینترنت عادی قول داده نمی‌شود"
            def.kind == Kind.DNS ->
                "DNS · ${dnsServers.first()} (فقط DNS عوض می‌شود، آی‌پی ایران می‌ماند)"
            def.kind == Kind.AI ->
                "مخصوص AI · خروجی آمریکا اثبات شد (${proof.exit?.ip ?: ""}) · DNS داخل تونل 1.1.1.1 · نتیجهٔ Gemini در لاگ"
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
            Kind.GAME -> catalogMethodOr(Prefs.str("game_method", "wiw"), "wiw").protocol
            else -> catalogMethodOr(def.aetherId, "masque").protocol
        }
        return proto in listOf("masque", "mim", "wgmasque")
    }

    private fun canRecover(def: MethodDef, opts: Opts): Boolean =
        // Bridge Tor (WebTunnel/obfs4/meek/DNSTT/Conjure/Snowflake):
        // a second attempt would repeat the exact same Moat fetch /
        // bridge bootstrap and was even labelled HTTP/3 (akma log
        // 2027-01-01: Moat blocked, useless identical retry). One
        // honest attempt, then manual-bridge guidance.
        def.id !in listOf("tor_webtunnel", "tor_obfs4", "tor_meek",
            "tor_dnstt", "tor_conjure", "tor_snowflake") &&
        opts.depth != TestDepth.FAST && def.id != "smart" &&
            (isAetherFamily(def) || def.id in listOf(
                "lantern", "geph", "wayout", "free", "opera", "veepn")) &&
            // firefox/vpngate do their own carrier/server cycling
            // inside; a whole-method HTTP/3 retry only repeats
            // captcha triggers / the same dead server.
            (!opts.testMode || opts.remainingMs() > 8_000L)

    /** Methods whose core keeps making progress past 180s. */
    private fun isLongWaitMethod(def: MethodDef, opts: Opts): Boolean {
        val ids = listOf("tor", "tor_snowflake", "tor_webtunnel",
            "tor_obfs4", "tor_meek", "tor_dnstt", "tor_conjure",
            "mim", "psiphon_masque", "tor_masque")
        return def.id in ids || opts.aetherMethod?.id in ids
    }

    /** Long-wait manual attempt that used the whole app deadline:
     *  retrying would just repeat the same 360s (snowflake/tor), so
     *  it is final. A core that exited on its own earlier (message
     *  "متوقف شد (کد …)") may retry once for real. */
    private fun isFinalLongTimeout(
        def: MethodDef, opts: Opts, error: String,
    ): Boolean = !opts.testMode && isLongWaitMethod(def, opts) &&
        ("در این زمان" in error) &&
        // v6.11.12: psiphon-only/tor-only attempt 2 is a DIFFERENT
        // route (chain via WireGuard), so a full attempt-1 timeout
        // still earns the fallback. Snowflake stays final.
        !(def.id == "tor" && opts.torMode == "only") &&
        !(def.id == "psiphon" && opts.psiphonMode == "only")

    /**
     * v6.11.12 (Gemini review, verified): fallbackAetherId was never
     * assigned, so psiphon-only/tor-only retry repeated the same
     * only mode. Now attempt 2 really falls back to the proven
     * WireGuard chain, as Methods text always promised.
     */
    private fun applyOnlyModeFallback(def: MethodDef, opts: Opts) {
        // Psiphon direct/meek timeout: attempt2 CDN transport.
        if (opts.isPsiphon && opts.psiphonTransport != "cdn") {
            opts.psiphonTransport = "cdn"
            LogStore.net("سایفون مستقیم نشد؛ تلاش دوم: راه CDN")
        }
        when {
            def.id == "psiphon" && opts.psiphonMode == "only" -> {
                opts.psiphonMode = "chain"
                opts.fallbackAetherId = "psiphon_wg"
                LogStore.net("سایفون تنها وصل نشد؛ تلاش دوم: سایفون + وایرگارد")
            }
            def.id == "tor" && opts.torMode == "only" -> {
                opts.torMode = "chain"
                opts.fallbackAetherId = "tor_wg"
                LogStore.net("تور تنها وصل نشد؛ تلاش دوم: تور + وایرگارد")
            }
        }
    }

    private fun clearCachedPeer(opts: Opts) {
        if (opts.cachedPeer != null && opts.cachedPeerKind.isNotBlank()) {
            Aether.clearCachedGateway(opts.cachedPeerKind, networkKey())
            LogStore.net("دروازهٔ ذخیره‌شده جواب نداد و پاک شد؛ اسکن کامل انجام می‌شود")
        }
        opts.cachedPeer = null
    }

    /** Only-mode tor/psiphon have no WARP transport to flip H2/H3. */
    private fun isOnlyMode(def: MethodDef, opts: Opts): Boolean =
        def.id in listOf("tor", "tor_snowflake", "tor_webtunnel",
            "tor_obfs4", "tor_meek", "tor_dnstt", "tor_conjure",
            "psiphon") ||
            opts.aetherMethod?.id in listOf("tor", "tor_snowflake", "psiphon")

    private fun recoveryH2(def: MethodDef, opts: Opts, forceH2: Boolean?): Boolean? {
        // v6.11.11: tor-only/snowflake/psiphon-only retry is the same
        // core path again — no H2/H3 flip and no scan change, and the
        // log note must not claim HTTP/3 (snowflake log did).
        if (isOnlyMode(def, opts)) return forceH2
        // v6.11.10: MASQUE family retry stays on H2 with a fresh
        // balanced rescan. H3/QUIC never found a gateway on akma's
        // network (every H3 retry in the v6.11.9 logs failed), so
        // flipping to H3 just burned the second attempt. H3 remains
        // only when the user explicitly turned masque_h2 off in
        // settings or chose it in manual mode (manual proto is not
        // classified masque-family here, so its choice is untouched).
        if (isMasqueFamily(def, opts) && Prefs.bool("masque_h2", true)) {
            if (!opts.testMode) opts.scanOverride = "balanced"
            return true
        }
        // Non-MASQUE (e.g. WireGuard) recovery unchanged: same route,
        // other transport, thorough scan.
        if (!opts.testMode && isAetherFamily(def) &&
            opts.scanOverride == null) {
            opts.scanOverride = "thorough"
        }
        val cur = forceH2 ?: Prefs.bool("masque_h2", true)
        return !cur
    }

    private fun recoveryNote(def: MethodDef, opts: Opts, forceH2: Boolean?): String =
        if (opts.fallbackAetherId == "psiphon_wg")
            "سایفون از داخل وایرگارد (راه جایگزین)"
        else if (opts.fallbackAetherId == "tor_wg")
            "تور از داخل وایرگارد (راه جایگزین)"
        else if (isOnlyMode(def, opts)) "همان مسیر، هسته از اول شروع می‌شود"
        else if (isMasqueFamily(def, opts) && forceH2 == true)
            "همان مسیر با HTTP/2 و اسکن تازهٔ balanced"
        else if (forceH2 == true) "همان مسیر با HTTP/2 و اسکن تازه"
        else "همان مسیر با HTTP/3 و اسکن تازه"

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
        LogStore.vpn("مرحله 4: تست ترافیک و خروجی از داخل اتصال…")
        VpnState.setHealthStage("پروکسی")
        if (!opts.testMode) VpnState.setConnectStage("در حال تست اینترنت")
        // OpenVPN endpoint needs handshake+auth after SOCKS is up;
        // proving instantly burns attempts on "endpoint not ready".
        val slow = opts.isPsiphon || opts.isTor || def.kind == Kind.AI ||
            def.id in listOf("lantern", "geph", "wayout", "openvpn",
                "wireguard_own", "amneziawg", "opera", "veepn",
                "firefox", "vpngate", "i2p", "dnscrypt")
        // Same proof as manual; only attempts/timeouts scale to the cap.
        // DEEP gets more attempts than FAST so a slow-but-working manual
        // protocol (Psiphon/Tor) is not falsely marked "does not connect".
        val attempts = when {
            opts.outlineFastProof -> 2
            opts.depth == TestDepth.FAST -> 4
            opts.depth == TestDepth.DEEP -> if (slow) 5 else 4
            // WebTunnel phone-proven connected+stayed in
            // 6.14.42 (akma «بقیه وصل»): keep its old generous
            // proof budget; only the failing Tor transports
            // got the shorter bounded proof.
            def.id == "tor_webtunnel" -> 6
            // I2P needs minutes to warm (akma 52 log: reseed
            // 4s, 125 routers, tunnels up, .i2p EOF, 6 fast
            // fails in ~2.5 min). Many more spaced rounds.
            def.id == "i2p" && !opts.testMode -> 14
            def.id == "i2p" -> 6
            // DNSTT (akma log 2027-01-02): bridges carried
            // traffic and Tor hit 100% in ~5 min, but 3 proof
            // attempts rejected it after ~8 min. DNSTT is
            // extremely slow: many more, much longer, lightest
            // sequential proof rounds, Tor kept alive.
            def.id == "tor_dnstt" && !opts.testMode -> 8
            opts.isTor -> 3
            slow -> 8
            else -> 4
        }
        val configLike = def.kind == Kind.XRAY || def.kind == Kind.POOL
        val timeoutMs = when {
            opts.outlineFastProof -> 4_000
            opts.depth == TestDepth.FAST -> 2_500
            opts.depth == TestDepth.DEEP -> 4_000
            def.id == "i2p" -> 45_000
            def.id == "tor_webtunnel" -> 20_000
            def.id == "tor_dnstt" && !opts.testMode -> 90_000
            opts.isTor -> 15_000
            else -> if (configLike) 8_000 else 10_000
        }
        // Direct/DNS methods: proof must not force Cloudflare trace or
        // gstatic (both can be filtered while the direct path works);
        // real HTTPS to another host + the DNS proof below is the proof,
        // and a missing exit IP is "unknown", not a failure.
        // I2P: no clearnet exit to prove; proof is a real .i2p
        // fetch through the router SOCKS (below), exit unknown.
        val directLike = def.kind == Kind.DIRECT ||
            isDnsOnlyMethod(def) || def.id == "i2p"
        var ping = -1L
        var exit: NetTools.ExitInfo? = null
        for (attempt in 1..attempts) {
            if (gen != generation.get()) return null
            if (def.id in listOf("openvpn", "vpngate") &&
                SingBox.openVpnTerminalError != null) {
                LogStore.error("NET", if (
                    SingBox.openVpnTerminalError == "cipher")
                    "OpenVPN: مذاکرهٔ رمزگذاری با سرور شکست خورد؛ " +
                        "تست متوقف شد"
                    else "OpenVPN: سرور نام کاربری/رمز را قبول نکرد")
                return null
            }
            if (opts.testMode && opts.remainingMs() < 700L) break
            // No floor above the budget: the probe timeout is whatever
            // is actually left (minus a small reserve), or we stop.
            val tMs = if (opts.testMode)
                minOf(timeoutMs.toLong(), opts.remainingMs() - 500L).toInt()
                else timeoutMs
            if (tMs <= 0) break
            // v6.11.10: ping and exit probes run in parallel (tor
            // verify took ~84s sequentially on akma's phone). Same
            // proof rules; only the waiting overlaps.
            val tExitPar = if (opts.testMode) minOf(tMs.toLong(),
                (opts.remainingMs() - 500L).coerceAtLeast(0L)).toInt()
                else tMs
            coroutineScope {
                val pingD = async(Dispatchers.IO) {
                    when {
                        def.id == "i2p" ->
                            // Real .i2p proof by known b32
                            // (stats.i2p / i2p-projekt.i2p):
                            // plain stats.i2p is not in the
                            // address book yet on first run
                            // (akma log 2027-01-01).
                            NetTools.pingThroughSocks(port,
                                if (attempt % 2 == 1)
                                    "http://kqypgjpjwrphnzebod5ev3ts2vtii6e5tntrg4rnfijqc7rypldq.b32.i2p/"
                                else
                                    "http://udhdrtrcetjm5sxzskjyr5ztpeszydbh4dpl3pl4utgqqw2v4jna.b32.i2p/",
                                tMs)
                        // Tor: ONE light endpoint per attempt,
                        // rotating — not 3 sequential timeouts
                        // x 6 identical rounds (akma obfs4 log
                        // 2027-01-01: ~4 min wasted).
                        opts.isTor -> NetTools.probeUrl(port,
                            listOf(
                                "https://www.gstatic.com/generate_204",
                                "https://cp.cloudflare.com/generate_204",
                                "https://www.google.com/generate_204",
                            )[(attempt - 1) % 3], tMs)
                        else -> NetTools.pingThroughSocks(
                            port, timeoutMs = tMs)
                    }
                }
                // DNSTT: sequential, lightest first — parallel
                // probes choke the DNS tunnel and both die.
                // Exit is asked only after traffic really passed.
                val dnsttSlow = def.id == "tor_dnstt" &&
                    !opts.testMode
                if (dnsttSlow) {
                    LogStore.net("DNSTT: تور 100٪ آماده است؛ " +
                        "اثبات ترافیک خیلی کند است، تلاش " +
                        "$attempt از $attempts با صبر زیاد و " +
                        "سبک‌ترین تست…")
                    VpnState.setConnectStage(
                        "اثبات ترافیک DNSTT (کند) $attempt/$attempts")
                }
                val exitD = if (dnsttSlow) null
                    else async(Dispatchers.IO) {
                        if (!directLike && tExitPar > 0)
                            NetTools.exitInfoFull(port, tExitPar)
                            else null
                    }
                ping = pingD.await()
                if (exit == null) exit = when {
                    exitD != null -> exitD.await()
                    ping >= 0 && !directLike ->
                        NetTools.exitInfoFull(port, tExitPar)
                    else -> null
                }
            }
            if (ping < 0 && directLike && def.id != "i2p") {
                for (url in listOf("https://dl.google.com/generate_204",
                        "https://www.google.com/")) {
                    if (opts.testMode && opts.remainingMs() < 700L) break
                    val t2 = if (opts.testMode) minOf(tMs.toLong(),
                        opts.remainingMs() - 500L).toInt() else tMs
                    if (t2 <= 0) break
                    ping = NetTools.pingThroughSocks(port, url, t2)
                    if (ping >= 0) break
                }
            }
            if (ping >= 0) {
                if (exit != null || directLike || attempt >= 2) break
            }
            LogStore.error("NET",
                "تست ترافیک/خروجی جواب نداد (تلاش $attempt از $attempts)")
            if (opts.isTor && ping < 0 && attempt < attempts) {
                // Isolate: does Tor SOCKS itself carry traffic,
                // or does the Xray relay break it?
                val directPort =
                    com.kurd.vpn.core.TorClassic.lastTorPort
                if (directPort > 0 && directPort != port) {
                    val direct = NetTools.probeUrl(directPort,
                        "https://www.gstatic.com/generate_204",
                        if (def.id == "tor_dnstt" &&
                            !opts.testMode) 90_000 else 15_000)
                    LogStore.net(if (direct >= 0)
                        "تور مستقیم ترافیک رد کرد ($direct ms) " +
                            "ولی از واسط رد نشد؛ مشکل واسط است"
                    else "تور مستقیم هم ترافیک رد نکرد؛ " +
                        "مدار/خروجی تور مرده است، مدار تازه " +
                        "ساخته می‌شود")
                    if (direct >= 0) {
                        // Relay fault but Tor works: traffic
                        // proof is real; keep connection, app
                        // traffic rides the same relay config
                        // fixed to pass domains untouched.
                        ping = direct
                        break
                    }
                }
                if (com.kurd.vpn.core.TorClassic
                        .newIdentity { LogStore.net(it) }) {
                    // Circuit rebuild over DNSTT takes far
                    // longer than over a normal bridge; Tor
                    // stays alive the whole proof.
                    delay(if (def.id == "tor_dnstt" &&
                        !opts.testMode) 25_000 else 6_000)
                }
            }
            if (def.id in listOf("openvpn", "vpngate") &&
                SingBox.openVpnTerminalError != null) return null
            if (attempt < attempts) {
                val pause = when (opts.depth) {
                    TestDepth.FAST -> 700L
                    TestDepth.DEEP -> 1_200L
                    // I2P warms over minutes; staged waits,
                    // not 8 attempts in 10 seconds.
                    null -> if (def.id == "i2p") 35_000L
                        else if (def.id == "tor_dnstt") 10_000L
                        else if (slow) 1_500L else 800L
                }
                if (def.id == "i2p" && !opts.testMode)
                    LogStore.net("I2P: شبکه هنوز در حال " +
                        "گرم‌شدن است؛ مرحلهٔ $attempt از " +
                        "$attempts — 20 ثانیه صبر و دوباره " +
                        "تست سایت داخلی ‎.i2p‎…")
                delay(if (opts.testMode)
                    minOf(pause, (opts.remainingMs() - 700L).coerceAtLeast(0L))
                    else pause)
            }
        }
        if (ping < 0) return null
        VpnState.setPing(ping)
        VpnState.setHealthStage("ترافیک")
        // v6.13.41: a proven-exit country SET (Opera region) or a
        // single chosen country (VeePN/Firefox/VPN Gate/Psiphon…).
        val expectedSet: Set<String> =
            if (opts.expectedCountries.isNotEmpty())
                opts.expectedCountries
            else expectedCountry(def, opts, country)
                ?.let { setOf(it) } ?: emptySet()
        val countryRequired = expectedSet.isNotEmpty() ||
            def.kind == Kind.AI || def.kind == Kind.GAME
        if (exit == null && !directLike && countryRequired) {
            // Trace failed: the second source can still prove the exit
            // country (IP unknown). Only mandatory when a country was
            // actually requested (or AI/Game); otherwise real traffic
            // through the tunnel is the proof and exit stays unknown.
            val second = if (!opts.testMode || opts.remainingMs() > 1_000L)
                NetTools.exitCountrySecond(port,
                    if (opts.testMode) minOf(timeoutMs.toLong(),
                        opts.remainingMs() - 500L).coerceAtLeast(0L).toInt()
                    else timeoutMs) else ""
            if (second.isNotBlank()) {
                exit = NetTools.ExitInfo("", second, "")
                LogStore.net("منبع اول خروجی جواب نداد؛ کشور خروجی از منبع دوم: $second")
            }
        }
        if (exit == null && !directLike && countryRequired) {
            LogStore.error("NET",
                "ترافیک از تونل رد شد، ولی کشور انتخابی اثبات نشد؛ اتصال تأیید نمی‌شود")
            return null
        }
        if (exit == null && !directLike) {
            LogStore.net("ترافیک واقعی از تونل رد شد؛ کشور خروجی نامشخص ماند")
        }
        if (exit != null) {
            LogStore.net("خروجی واقعی: ${exit.ip.ifBlank { "نامشخص" }} · کشور ${exit.loc}" +
                if (exit.warp.isNotBlank()) " · warp=${exit.warp}" else "")
        } else {
            LogStore.net("خروجی این روش مستقیم است و آی‌پی خروجی گرفته نشد؛ " +
                "اثبات با ترافیک واقعی و DNS انجام می‌شود.")
        }
        // Outline/config: cross-check country with second
        // source; name may say DE while real exit is NL.
        if (expectedSet.isEmpty() && exit != null &&
            exit.loc.isNotBlank() && !opts.testMode) {
            val second = NetTools.exitCountrySecond(port, timeoutMs)
            if (second.isNotBlank() && second != exit.loc) {
                LogStore.net("کشور خروجی: منبع اول ${exit.loc}، " +
                    "منبع دوم $second؛ کشور واقعی منبع دوم " +
                    "نشان داده می‌شود، اسم کانفیگ ملاک نیست")
                exit = exit.copy(loc = second)
            }
        }
        val expected = expectedSet.joinToString("/")
            .takeIf { it.isNotBlank() }
        if (expected != null && exit != null) {
            // Second source: blank means UNKNOWN, not rejection (v6.2).
            // It only vetoes when it positively says another country
            // than the first source / the expected one (AI: trace alone
            // said US for exits Google treated as non-US, so a positive
            // non-US second source still refuses AI).
            val secondTimeout = if (opts.testMode)
                minOf(timeoutMs.toLong(),
                    (opts.remainingMs() - 1_000L).coerceAtLeast(0L)).toInt()
                else timeoutMs
            var second = if (secondTimeout > 0)
                NetTools.exitCountrySecond(port, secondTimeout) else ""
            if (second.isBlank() && def.kind == Kind.AI &&
                (!opts.testMode || opts.remainingMs() > 6_000L)) {
                second = NetTools.exitCountrySecond(port, timeoutMs)
            }
            LogStore.net("کشور خروجی منبع دوم: " +
                second.ifBlank { "نامشخص (رد نمی‌شود)" })
            val firstOk = exit.loc in expectedSet
            val secondOk = second in expectedSet
            // v6.12.0 (akma): Germany selected, IP checker showed
            // Norway — the two geo sources disagreed and the app
            // believed only the first. A positive second source
            // saying another country now rejects; blank (unknown)
            // still does not reject a proven first source.
            if (!firstOk && !secondOk ||
                second.isNotBlank() && !secondOk) {
                LogStore.error("NET",
                    "کشور خروجی اثبات نشد (منبع اول ${exit.loc}، منبع دوم " +
                        "${second.ifBlank { "نامشخص" }}، لازم $expected)؛ " +
                        "«متصل» گفته نمی‌شود")
                return null
            }
            // v6.12.1: display the proven country, not the first
            // source's wrong/blank value.
            if (secondOk && exit.loc !in expectedSet)
                exit = exit.copy(loc = second)
        }
        if (exit != null && exit.loc.length == 2 && ping > 0) {
            // Real tunnel ping per proven exit country only —
            // written after the country proof passed (v6.12.1).
            Prefs.setLong("country_real_ping_${exit.loc}", ping)
            Prefs.setLong("country_real_ping_at_${exit.loc}",
                System.currentTimeMillis())
            if (def.id == "geph") {
                Prefs.setLong("geph_lat_${exit.loc}", ping)
                Prefs.setLong("geph_lat_at_${exit.loc}",
                    System.currentTimeMillis())
            }
        }
        if (exit != null && isWarpMethod(def) &&
            exit.warp.isNotBlank() && exit.warp != "on" && exit.warp != "plus") {
            LogStore.net("توجه: warp=${exit.warp} ولی ترافیک از تونل رد می‌شود و " +
                "کشور خروجی ${exit.loc} است؛ اتصال واقعی است")
        }
        if (def.kind == Kind.GAME &&
            Prefs.str("game_tunnel_mode", "tunnel") != "dns" &&
            exit != null &&
            (exit.loc == "IR" || exit.loc.isBlank())) {
            // Game with an Iran (or unproven) exit does not enter
            // games; never present it as game-ready (v6.2.2). The
            // recovery attempt tries WARP-in-WARP for a foreign exit.
            LogStore.error("NET",
                "گیم: خروجی ${exit.loc.ifBlank { "نامشخص" }} است و وارد بازی نمی‌شود؛ این اتصال قبول نیست")
            return null
        }
        if (exit?.loc == "IR" && isWarpMethod(def)) {
            LogStore.net("توجه: خروجی وارپ ایران است (در ایران معمول است). " +
                "تونل کار می‌کند ولی بعضی سایت‌ها آی‌پی ایران می‌بینند؛ " +
                "برای خروجی کشور دیگر سایفون را بزن.")
        }
        if (exit != null && (def.kind == Kind.DIRECT || isDnsOnlyMethod(def)) &&
            exit.loc.isNotBlank() && exit.loc != "IR") {
            LogStore.net("توجه: خروجی این روش مستقیم است ولی کشور ${exit.loc} دیده شد")
        }
        // DNS proof (v5.1 behaviour restored): general methods prove
        // example.com via 1.1.1.1 through the tunnel; DNS-only/direct
        // methods prove their exact chosen server, AI proves Gemini.
        // Proving the TUN DNS server for every method rejected working
        // tunnels whenever that resolver did not answer in-chain.
        VpnState.setHealthStage("DNS")
        if (def.id == "i2p") {
            // .i2p names resolve inside I2P itself; clearnet DNS
            // through the router is not promised (outproxy off).
            LogStore.net("I2P: رسیدن واقعی به سایت داخلی ‎.i2p‎ " +
                "(stats.i2p با آدرس b32) از داخل " +
                "روتر اثبات شد · پینگ $ping ms · اینترنت عادی و " +
                "کشور خروجی قول داده نمی‌شود")
            return Proof(ping, null, true, ping)
        }
        val dnsServer = if (directLike || def.kind == Kind.AI ||
            def.id == "outline")
            dnsServers.first() else "1.1.1.1"
        val domain = if (directLike || def.kind == Kind.AI)
            proofDomainFor(def) else "example.com"
        var dnsTimeout = when (opts.depth) {
            TestDepth.FAST -> 1_800
            TestDepth.DEEP -> 2_800
            null -> 5_000
        }
        if (opts.testMode) dnsTimeout = minOf(dnsTimeout.toLong(),
            (opts.remainingMs() / 2).coerceAtLeast(0L)).toInt()
        if (dnsTimeout <= 0) return null
        // Tor: app DNS goes hev udp:tcp -> Xray relay dns-out ->
        // DNS-over-TCP through Tor. Prove THAT path (UDP DNS
        // through the relay SOCKS), then TCP to several
        // resolvers/hosts with a Tor-sized budget. A proved Tor
        // exit + traffic is never rejected only because one DNS
        // probe to 1.1.1.1 failed (akma obfs4 log 2027-01-01:
        // bootstrap 100%, exit proved, DNS probe killed it).
        var hevUdpTcp = opts.isPsiphon || opts.isTor ||
            def.kind == Kind.AI || def.id == "outline"
        val dnsMs: Long
        if (opts.isTor && !directLike) {
            val torDnsTimeout = if (opts.testMode)
                minOf(12_000L, (opts.remainingMs() / 2)
                    .coerceAtLeast(0L)).toInt() else 15_000
            var proved = -1L
            var provedHow = ""
            // 1) App path: UDP DNS through relay (dns-out).
            proved = NetTools.dnsUdpThroughSocks(
                port, "1.1.1.1", domain, torDnsTimeout)
            if (proved >= 0) provedHow =
                "DNS اپ‌ها از واسط تور (UDP→TCP داخل تور)"
            // 2) TCP DNS to several resolvers/hosts.
            if (proved < 0) {
                for ((srv, host) in listOf(
                    "1.1.1.1" to domain, "9.9.9.9" to domain,
                    "8.8.8.8" to "www.google.com")) {
                    val ms = NetTools.dnsTcpThroughSocksMs(
                        port, srv, host, torDnsTimeout)
                    if (ms >= 0) {
                        proved = ms
                        provedHow = "DNS روی TCP از داخل تور " +
                            "($host از $srv)"
                        break
                    }
                }
            }
            if (proved >= 0) {
                dnsMs = proved
                LogStore.net("$provedHow اثبات شد · $proved ms")
            } else if (ping > 0) {
                // Exit + traffic already proved above; DNS probes
                // are slow/unreliable over Tor circuits. Keep the
                // working connection; app DNS still rides the
                // relay dns-out path.
                dnsMs = ping
                LogStore.error("NET",
                    "هشدار: تست DNS تور جواب نداد ولی خروجی و " +
                        "ترافیک تور اثبات شده؛ اتصال سالم رد " +
                        "نمی‌شود. DNS اپ‌ها از واسط تور می‌رود.")
            } else {
                LogStore.error("NET",
                    "DNS از داخل تور جواب نداد و ترافیک هم " +
                        "اثبات نشده؛ «متصل» الکی نمی‌گوییم")
                return null
            }
        } else {
        val udpMs = if (opts.isPsiphon ||
            def.id == "outline") -1L else
            NetTools.dnsUdpThroughSocks(port, dnsServer, domain, dnsTimeout)
        if (udpMs >= 0) {
            dnsMs = udpMs
            LogStore.net("DNS واقعی (UDP) از داخل اتصال جواب داد: " +
                "$domain از $dnsServer · $udpMs ms")
        } else {
            val tcpTimeout = if (opts.testMode) minOf(
                    when (opts.depth) {
                        TestDepth.FAST -> 2_200L
                        TestDepth.DEEP -> 3_500L
                        null -> 6_000L
                    }, (opts.remainingMs() - 300L).coerceAtLeast(0L)).toInt()
                else when (opts.depth) {
                    TestDepth.FAST -> 2_200
                    TestDepth.DEEP -> 3_500
                    null -> 6_000
                }
            val tcpMs = if (tcpTimeout > 0) NetTools.dnsTcpThroughSocksMs(
                port, dnsServer, domain, tcpTimeout) else -1L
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
                // Advisory only (v6.2.1): a proven US tunnel is not
                // rejected over this; the log warns Gemini may not open.
                LogStore.error("NET",
                    "هشدار: DNS داخل تونل برای $domain جواب سالم نداد " +
                        "($resolved)؛ خروجی آمریکا اثبات شده ولی Gemini " +
                        "ممکن است باز نشود.")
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
                    (opts.remainingMs() / 2).coerceAtLeast(0L)).toInt()
            }
            if (aiTimeout > 0) {
                val ai = NetTools.aiReachability(port, aiTimeout)
                LogStore.net("رسیدن واقعی به Gemini از داخل تونل: ${ai.second}")
                if (!ai.first) {
                    // Advisory only (v6.2.1): US exit is proven; whether
                    // Gemini opens also depends on IP reputation/account.
                    LogStore.error("NET",
                        "هشدار: خروجی آمریکا اثبات شده (${exit?.ip} · US) " +
                            "ولی Gemini از داخل تونل جواب نداد (${ai.second}). " +
                            "یعنی تونل و کشور درست است؛ مشکل از تمیزی آی‌پی یا " +
                            "حساب/کش برنامهٔ Gemini است، نه از اتصال. " +
                            "کش برنامهٔ Gemini را پاک کن و دوباره بازش کن.")
                } else {
                    LogStore.net("Gemini از داخل تونل جواب داد ✅ " +
                        "خروجی ${exit?.ip} · US")
                }
            }
        }
        // Final fresh ping for the card (real measured, green) — the
        // first proof ping can be seconds old by now.
        if ((!opts.testMode && !configLike) ||
            (opts.testMode && opts.remainingMs() > 1_500L)) {
            val fpTimeout = if (opts.testMode) minOf(timeoutMs.toLong(),
                opts.remainingMs() - 500L).toInt() else timeoutMs
            if (fpTimeout > 0) {
                val finalPing = NetTools.pingThroughSocks(port,
                    timeoutMs = fpTimeout)
                if (finalPing >= 0) ping = finalPing
            }
        }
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
        def.id == "geph" && opts.gephChosen && country.isNotBlank() ->
            country.uppercase()
        def.id == "wayout" && country.isNotBlank() -> country.uppercase()
        // v6.13.41: chosen country must be proven from real exit.
        def.id in listOf("vpngate", "firefox", "veepn") &&
            country.isNotBlank() -> country.uppercase()
        def.kind == Kind.GAME -> opts.gameExpected
        def.kind == Kind.AUTO && country.isNotBlank() ->
            country.uppercase()
        opts.isPsiphon && country.isNotBlank() -> country.uppercase()
        // v6.11.0 Tor exit country: only "connected" when the real
        // exit IP proves the chosen country; mismatch is said plainly
        // in the log and the connect is refused, never a fake flag.
        opts.isTor && opts.torCountry.isNotBlank() -> opts.torCountry
        // Manual Aether with a single --exit-loc country: prove it.
        def.id == "aether_manual" &&
            Prefs.str("aether_exit_loc", "").trim().uppercase()
                .matches(Regex("^[A-Z]{2}$")) ->
            Prefs.str("aether_exit_loc", "").trim().uppercase()
        // Config/pool/account/generic methods: NO country is imposed
        // (v6.2). Prefs.country is the Psiphon country; the exit
        // country is whatever the config/server gives and is shown
        // from the real exit, never promised or enforced here.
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
        VpnState.setHealthStage(if (proxy) "پروکسی" else "متصل")
        VpnState.setPing(proof.ping)
        proof.exit?.let {
            // exitIp is the pure IP; country is separate.
            VpnState.setExitIp(it.ip)
            VpnState.setExitCountry(it.loc)
        }
        VpnState.setConnectedSince(System.currentTimeMillis())
        if (!testMode) {
            val startedAt = VpnState.connectStartedAt.value
            if (startedAt > 0L) {
                val sec = ((System.currentTimeMillis() - startedAt) /
                    1000L).coerceAtLeast(1L)
                VpnState.setLastConnectSec(sec)
                Prefs.setLong("connect_time_${def.id}", sec)
                LogStore.vpn("در ${com.kurd.vpn.core.fmtMinSec(sec)} وصل شد")
            }
            // v6.13.74: a real manual connect fills the card ping
            // (quick included) with the proven tunnel ping.
            if (proof.ping > 0) {
                Prefs.setLong("test_ping_${def.id}", proof.ping)
                Prefs.setStr("test_result_${def.id}",
                    "✅ وصل شد · پینگ ${proof.ping}ms")
            }
            Prefs.setLastMethod(def.id)
            if (def.id == "gatepro" &&
                !proof.exit?.loc.isNullOrBlank())
                Prefs.setStr("gatepro_best_${networkKey()}",
                    proof.exit!!.loc)
            Prefs.setStr("mae_best_${networkKey()}", def.id)
            // v6.13.41 smart-route memory per network key.
            Prefs.recordSmartRoute(networkKey(), def.id, true)
        }
        sessionEngineIds = Engines.all
            .filter { try { it.isRunning() } catch (_: Throwable) { false } }
            .map { it.id }.toSet()
        // Vibration only on real VPN on/off — never during test-all.
        if (!testMode) vibrateOnce()
        ensureForeground(
            if (proxy || !Prefs.speedNotification) notif
            else "$notif · ↓ 0 B/s ↑ 0 B/s")
        LogStore.vpn(if (proxy)
            "نتیجه: پروکسی محلی فعال شد (بدون کلید VPN؛ برنامه‌ها از آن رد نمی‌شوند)"
        else if (proof.ping >= 0) "نتیجه: وصل شد ✅ پینگ ${proof.ping} ms"
        else "نتیجه: وصل شد ✅ (پینگ این روش نامشخص است)")
        // v6.13.0: Settings log gets only connected/not.
        LogStore.summary(def.fa, !proxy)
        reconnectAttempts = 0
        if (!testMode && def.kind == Kind.GAME) {
            LogStore.vpn("گیم: حالت «" +
                Prefs.str("game_mode", "auto") + "»" +
                if (Prefs.bool("game_only_app", false))
                    " · فقط بازی از تونل" else " · همه از تونل")
            if (Prefs.bool("game_open_after", false)) {
                val pkg = Prefs.str("game_app_pkg", "").trim()
                try {
                    val launch = packageManager
                        .getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        LogStore.vpn("گیم: بازی بعد از اتصال باز شد")
                    } else LogStore.error("VPN",
                        "گیم: برنامهٔ بازی پیدا نشد تا باز شود")
                } catch (t: Throwable) {
                    LogStore.error("VPN",
                        "گیم: باز کردن بازی نشد: ${t.message}")
                }
            }
        }
        startStats(gen)
        // URnetwork has no SOCKS port to probe; its window status
        // is watched in watchCore instead. Probing port 0 would
        // falsely kill a working tunnel after two ticks.
        if (!urActive && !firewallActive) startPingLoop(port, gen)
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

    /**
     * Per-network memory key: transport + a short hash of the
     * Wi-Fi SSID / cellular operator, so smart-route and gateway
     * memory are per real network, not just wifi-vs-cell. The raw
     * SSID/operator is never stored. Falls back to the coarse
     * wifi/cell/other key when the name is unavailable.
     */
    @Suppress("DEPRECATION")
    private fun networkKey(): String = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        fun hash8(raw: String): String {
            val digest = java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(raw.trim().lowercase()
                    .toByteArray(Charsets.UTF_8))
            return digest.take(4).joinToString("") {
                "%02x".format(it) }
        }
        when {
            caps == null -> "none"
            caps.hasTransport(
                android.net.NetworkCapabilities.TRANSPORT_WIFI) -> {
                val ssid = try {
                    (getSystemService(android.net.wifi.WifiManager::class.java)
                        ?.connectionInfo?.ssid ?: "")
                        .trim().trim('"')
                } catch (_: Throwable) { "" }
                if (ssid.isBlank() || ssid == "<unknown ssid>") "wifi"
                else "wifi_${hash8(ssid)}"
            }
            caps.hasTransport(
                android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val operator = try {
                    val tm = getSystemService(
                        android.telephony.TelephonyManager::class.java)
                    (tm?.networkOperatorName ?: "")
                        .ifBlank { tm?.simOperatorName ?: "" }
                } catch (_: Throwable) { "" }
                if (operator.isBlank()) "cell"
                else "cell_${hash8(operator)}"
            }
            else -> "other"
        }
    } catch (_: Exception) { "other" }

    /** Coarse wifi/cell/other prefix of [networkKey] (old memory). */
    private fun coarseNetworkKey(): String =
        networkKey().substringBefore("_")

    /**
     * v6.11.0 Tor with a chosen exit country: classic tor with real
     * ExitNodes {cc} (TorClassic). Carrier rules mirror the aether
     * cards: tor alone goes direct first and rides the WARP WireGuard
     * carrier on the recovery attempt; tor_wg / tor_masque always ride
     * their carrier (tor dials out through its SOCKS5); tor_snowflake
     * uses its bridge line. The exit country is proven from the real
     * exit IP in verifyTraffic (expectedCountry) before CONNECTED.
     */
    private suspend fun startTorClassic(
        def: MethodDef, port: Int, gen: Int, forceH2: Boolean?,
        opts: Opts, deadlineMs: Long,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        val proto = opts.aetherMethod?.protocol ?: def.aetherId
        val carrierId = when {
            def.id in listOf("tor_snowflake", "tor_webtunnel",
                "tor_dnstt", "tor_obfs4", "tor_meek",
                "tor_conjure") -> ""
            // v6.11.1 recovery: tor_masque attempt 2 rides WireGuard.
            opts.fallbackAetherId == "tor_wg" -> "wg"
            def.id == "tor_masque" || proto == "tor_masque" -> "masque"
            def.id == "tor_wg" || proto == "tor_wg" -> "wg"
            def.id == "aethon_config" && opts.aetherMethod?.tor == true ->
                if (proto == "masque") "masque" else "wg"
            // v6.13.41 manual Aether + Tor country: chain rides the
            // WARP WireGuard carrier, only goes direct.
            def.id == "aether_manual" ->
                if (manualChainMode("aether_manual_tor") == "chain")
                    "wg" else ""
            // tor alone: direct first, WARP carrier on recovery.
            opts.attempt >= 2 -> "wg"
            else -> ""
        }
        var upstream = 0
        if (carrierId.isNotBlank()) {
            upstream = port + 7
            VpnState.setActiveEngine(EngineId.AETHER.name)
            LogStore.net("تور با کشور ${opts.torCountry}: اول حامل " +
                "$carrierId وصل می‌شود، بعد تور از داخل آن")
            val carrier = Aether.start(this,
                catalogMethodOr(carrierId, "wg"), "", upstream,
                forceH2 = forceH2, deadlineMs = deadlineMs,
                cancelled = cancelled)
            if (carrier.isFailure) {
                return Result.failure(IllegalStateException(
                    "حامل وارپ برای تور وصل نشد: " +
                        (carrier.exceptionOrNull()?.message ?: "")))
            }
        }
        VpnState.setActiveEngine(EngineId.TOR.name)
        if (def.id == "tor_conjure") {
            val cj = java.io.File(applicationInfo.nativeLibraryDir,
                "libconjure.so")
            if (!cj.exists() || cj.length() < 500_000) {
                return Result.failure(IllegalStateException(
                    "موتور Conjure داخل این ساخت نیست " +
                    "(libconjure.so ساخته نشده)؛ اتصال جعلی " +
                    "ساخته نمی‌شود. Snowflake یا WebTunnel را بزن."))
            }
            if (opts.torBridgeLines.isEmpty()) {
                return Result.failure(IllegalStateException(
                    "خط پل عمومی Conjure داخل این ساخت نیست؛ " +
                    "در تنظیماتش خط پل دستی بچسبان یا روش دیگری بزن."))
            }
            LogStore.net("تور + Conjure (آزمایشی): ثبت‌نام پل " +
                "ممکن است طول بکشد یا وصل نشود؛ خود تیم تور " +
                "می‌گوید هنوز آمادهٔ استفادهٔ واقعی نیست")
        }
        // Cached auto bridges first: bridges Moat already gave
        // (and that may have just bootstrapped Tor to 100%) are
        // NEVER thrown away to refetch from scratch on a retry.
        val cachedAuto = when (def.id) {
            "tor_webtunnel" -> Prefs.str(
                "tor_webtunnel_auto_bridge", "")
            "tor_obfs4", "tor_meek" -> Prefs.str(
                "tor_${def.id}_auto_bridge", "")
            else -> ""
        }.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val bridges = if (opts.torBridgeLines.isEmpty() &&
            cachedAuto.isNotEmpty() &&
            def.id in listOf("tor_webtunnel", "tor_obfs4",
                "tor_meek")) {
            LogStore.net("${def.fa}: پل ذخیره‌شدهٔ قبلی استفاده " +
                "می‌شود (${cachedAuto.size} پل)؛ دوباره از Moat " +
                "گرفته نمی‌شود")
            if (def.id == "tor_meek") cachedAuto + listOf(
                "meek_lite 192.0.2.18:80 " +
                    "BE776A53492E1E044A26F17306E1BC46A55A1625 " +
                    "url=https://meek.azureedge.net/ " +
                    "front=ajax.aspnetcdn.com",
                "meek_lite 192.0.2.20:80 " +
                    "url=https://1314488750.rsc.cdn77.org " +
                    "front=www.phpmyadmin.net " +
                    "utls=HelloRandomizedALPN",
            ).filter { it !in cachedAuto } else cachedAuto
        } else if (def.id == "tor_webtunnel" &&
            opts.torBridgeLines.isEmpty() &&
            Prefs.str("hot_webtunnel_bridges", "").isNotBlank()) {
            // Signed emergency-config bridges: start without
            // fetching. (Public default WebTunnel bridges do
            // not exist by design; lines are never invented.)
            val hot = Prefs.str("hot_webtunnel_bridges", "")
                .lines().map { it.trim() }
                .filter { it.startsWith("webtunnel ") }
            LogStore.net("تور + WebTunnel: پل کانفیگ اضطراری " +
                "امضاشده استفاده می‌شود (${hot.size} پل)")
            hot
        } else if (def.id == "tor_webtunnel" &&
            opts.torBridgeLines.isEmpty()) {
            LogStore.net("تور + WebTunnel: خط پل ذخیره‌شده نیست؛ " +
                "خودکار از سرویس پل تور (Moat) گرفته می‌شود")
            try {
                val fetched = com.kurd.vpn.core.Moat
                    .fetchWebTunnel(this) { LogStore.net(it) }
                if (fetched.webtunnel.isEmpty()) {
                    return Result.failure(IllegalStateException(
                        "سرویس پل تور برای ایران پل WebTunnel نداد" +
                        (if (fetched.otherTypes.isNotEmpty())
                            " (فقط ${fetched.otherTypes.joinToString()} داد)"
                        else "") +
                        ". راه دستی: در تلگرام @GetBridgesBot " +
                        "/webtunnel بفرست و خط را در تنظیمات همین " +
                        "کارت بچسبان."))
                }
                Prefs.setStr("tor_webtunnel_auto_bridge",
                    fetched.webtunnel.joinToString("\n"))
                Prefs.setLong("tor_webtunnel_auto_at",
                    System.currentTimeMillis())
                LogStore.net("Moat: ${fetched.webtunnel.size} پل " +
                    "WebTunnel گرفته و فقط داخل گوشی ذخیره شد")
                fetched.webtunnel
            } catch (e: Throwable) {
                return Result.failure(IllegalStateException(
                    "گرفتن خودکار پل WebTunnel نشد: ${e.message}. " +
                    "راه دستی: @GetBridgesBot در تلگرام، " +
                    "/webtunnel، بعد خط را در تنظیمات بچسبان."))
            }
        } else if (def.id in listOf("tor_obfs4", "tor_meek") &&
            opts.torBridgeLines.isEmpty()) {
            val type = if (def.id == "tor_obfs4") "obfs4"
                else "meek_lite"
            LogStore.net("تور + $type: خط پل ذخیره‌شده نیست؛ " +
                "خودکار از سرویس پل تور (Moat) گرفته می‌شود")
            try {
                val fetched = try {
                    com.kurd.vpn.core.Moat
                        .fetchTransport(this, type) {
                            LogStore.net(it) }
                } catch (e: Throwable) {
                    if (def.id != "tor_meek") throw e
                    LogStore.net("Moat پل meek نداد (${e.message})؛ " +
                        "پل‌های پیش‌فرض عمومی مرورگر تور " +
                        "امتحان می‌شود")
                    emptyList()
                }
                val result = if (fetched.isEmpty()) {
                    if (def.id == "tor_meek") {
                        // Tor Browser built-in default meek
                        // bridges (public defaults, pt_config).
                        LogStore.net("تور + meek: Moat پل نداد؛ " +
                            "پل پیش‌فرض عمومی مرورگر تور " +
                            "(meek_lite) استفاده می‌شود")
                        // Azure first: CDN77 front returned
                        // 502/PROTOCOL_ERROR repeatedly on
                        // akma's network (2027-01-02 log);
                        // both official defaults stay, Tor
                        // tries the next when one refuses.
                        listOf(
                            "meek_lite 192.0.2.18:80 " +
                                "BE776A53492E1E044A26F17306E1BC46A55A1625 " +
                                "url=https://meek.azureedge.net/ " +
                                "front=ajax.aspnetcdn.com",
                            "meek_lite 192.0.2.20:80 " +
                                "url=https://1314488750.rsc.cdn77.org " +
                                "front=www.phpmyadmin.net " +
                                "utls=HelloRandomizedALPN",
                        )
                    } else return Result.failure(
                        IllegalStateException(
                        "سرویس پل تور پل $type نداد. در تنظیمات " +
                        "همین کارت خط پل دستی بچسبان یا از " +
                        "@GetBridgesBot در تلگرام /$type بگیر."))
                } else fetched
                if (fetched.isNotEmpty()) Prefs.setStr(
                    "tor_${def.id}_auto_bridge",
                    fetched.joinToString("\n"))
                result
            } catch (e: Throwable) {
                return Result.failure(IllegalStateException(
                    "گرفتن خودکار پل $type نشد: ${e.message}"))
            }
        } else if (def.id == "tor_dnstt") {
            val resolver = Prefs.str("tor_dnstt_resolver", "auto")
            LogStore.net("تور + DNSTT: تونل DNS به پل‌های عمومی " +
                "ایران با resolver $resolver؛ خیلی کند و اضطراری است، " +
                "چند دقیقه صبر کن")
            val started = com.kurd.vpn.core.TorClassic
                .startDnsttClients(this, resolver) { LogStore.net(it) }
            if (started.isFailure) {
                return Result.failure(started.exceptionOrNull()
                    ?: IllegalStateException("dnstt شروع نشد"))
            }
            started.getOrDefault(emptyList())
        } else if (def.id == "aethon_config") {
            val lines = Prefs.str("tor_bridge_lines", "").lines()
                .map { it.trim() }.filter { it.isNotEmpty() }
            lines
        } else opts.torBridgeLines
        // Tor has NO UDP: hev udp:tcp straight into Tor's SOCKS
        // produced a flood of "socks5: parsing failed" (akma log
        // 2027-01-01) and app UDP/DNS broke. Tor now listens on
        // port+11 and an Xray relay owns the main SOCKS port:
        // TCP -> Tor, DNS UDP/53 -> DNS-over-TCP through Tor,
        // every other UDP -> dropped cleanly, never reaching Tor.
        val torPort = port + 11
        val tor = com.kurd.vpn.core.TorClassic.start(this, torPort,
            opts.torCountry, bridgeLines = bridges,
            upstreamSocksPort = upstream, cancelled = cancelled,
            deadlineMs = deadlineMs)
        if (tor.isFailure) return tor
        LogStore.net("تور: واسط Xray روی پورت اصلی؛ DNS روی TCP " +
            "از داخل تور، بقیهٔ UDP تمیز انداخته می‌شود " +
            "(تور UDP ندارد)")
        val relay = com.kurd.vpn.core.Xray.startTorRelay(
            this, port, torPort, cancelled)
        if (relay.isFailure) {
            com.kurd.vpn.core.TorClassic.stop()
            return Result.failure(IllegalStateException(
                "واسط تور شروع نشد: " +
                    (relay.exceptionOrNull()?.message ?: "")))
        }
        return relay
    }

    private suspend fun startCore(
        def: MethodDef, country: String, port: Int, gen: Int,
        forceH2: Boolean?, opts: Opts, dnsServers: List<String>,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        // Test deadlines come from the remaining cap budget minus the
        // proof/TUN reserve; DEEP attempt 1 is sliced so the recovery
        // attempt still fits inside 30s.
        val reserveMs = when (opts.depth) {
            TestDepth.FAST -> 2_500L
            TestDepth.DEEP -> 4_000L
            null -> 0L
        }
        val sliceMs = if (!opts.testMode) Long.MAX_VALUE else {
            // No attempt slicing: Psiphon/Tor need the whole remaining
            // budget to come up, exactly like a manual connect.
            var slice = opts.remainingMs() - reserveMs
            // No floor: a slice at/below zero fails honestly below
            // instead of running past the hard cap.
            slice
        }
        if (opts.testMode && sliceMs <= 0) {
            return Result.failure(IllegalStateException(
                "در سقف زمانی تست (${com.kurd.vpn.core.fmtMinSec(testCapMs(def.id, opts.depth!!) / 1000)}) وصل نشد."))
        }
        // v6.11.12: only-mode attempt 1 is capped (tor 150s,
        // psiphon 120s) so the WireGuard-chain fallback (attempt 2)
        // is reached in reasonable time instead of after 6 minutes.
        // Attempt 2 (chain) keeps the normal long deadline.
        val onlyAttempt1 = !opts.testMode && opts.attempt == 1 &&
            ((def.id == "tor" && opts.torMode == "only") ||
                (def.id == "psiphon" && opts.psiphonMode == "only"))
        // v6.11.12 gateway cache: pure masque/wg/gool manual attempt 1
        // tries the last gateway this network selected, 25s cap.
        // Chains/manual/smart/game/ai/test keep proven behaviour.
        val pureProto = opts.aetherMethod?.protocol
            ?: catalogMethodOr(def.aetherId, "masque").protocol
        val pureKind = when (pureProto) {
            "masque", "wgmasque", "gool" -> "masque"
            "wg" -> "wg"
            else -> ""
        }
        // v6.13.41 generalized gateway cache: pure masque/wg/gool,
        // Psiphon/Tor chains (their WARP carrier gateway), wiw/mim
        // (wg/masque kind), smart/ai/game. The cached peer is only
        // a hint for attempt 1; chains keep their full deadline
        // (below), so a dead cached gateway never cuts a proven
        // Psiphon/Tor/AI connect short.
        val cacheKind = when {
            pureKind.isNotBlank() -> pureKind
            def.id == "wiw" || def.id.startsWith("psiphon") ||
                def.id in listOf("tor", "tor_wg", "tor_masque") -> "wg"
            def.id == "mim" -> "masque"
            def.kind == Kind.AI ->
                if (catalogMethodOr(Prefs.str("ai_method", "psiphon_wg"),
                        "psiphon_wg").protocol == "masque")
                    "masque" else "wg"
            def.kind == Kind.GAME -> "masque"
            def.id == "smart" -> "wg"
            else -> ""
        }
        val cacheEligible = !opts.testMode && opts.attempt == 1 &&
            cacheKind.isNotBlank() &&
            (def.id in listOf("masque", "wg", "gool", "wiw", "mim",
                "smart", "aethon_config") ||
                def.id.startsWith("psiphon") ||
                def.id in listOf("tor", "tor_wg", "tor_masque") ||
                def.kind == Kind.AI || def.kind == Kind.GAME) &&
            opts.psiphonMode != "only" && opts.torMode != "only" &&
            opts.torCountry.isBlank()
        if (cacheEligible) {
            opts.cachedPeerKind = cacheKind
            // Per-network key first, then the coarse key, then a
            // fallback scan of the other network types (Aether
            // saves under its coarse wifi/cell key).
            val keys = listOf(networkKey(), coarseNetworkKey(),
                "wifi", "cell", "other", "none").distinct()
            opts.cachedPeer = keys.firstNotNullOfOrNull { k ->
                Aether.cachedGateway(cacheKind, k)
            } ?: Aether.cachedGateway(
                if (cacheKind == "wg") "masque" else "wg",
                coarseNetworkKey())
            if (opts.cachedPeer != null) LogStore.net(
                "اتصال سریع: اول دروازهٔ ذخیره‌شدهٔ این شبکه امتحان می‌شود " +
                    "(${opts.cachedPeer})؛ نشد اسکن کامل انجام می‌شود")
        }
        val aetherDeadline = when {
            opts.testMode -> sliceMs
            opts.cachedPeer != null &&
                def.id in listOf("masque", "wg", "gool",
                    "aethon_config") -> 25_000L
            onlyAttempt1 && def.id == "tor" -> 150_000L
            onlyAttempt1 -> 120_000L
            def.id == "tor_snowflake" -> 90_000L
            def.id == "tor_dnstt" -> 300_000L
            def.id in listOf("tor_webtunnel", "tor_obfs4",
                "tor_meek", "tor_conjure") -> 180_000L
            isLongWaitMethod(def, opts) -> 360_000L
            else -> 180_000L
        }
        // v6.11.1: 30s was too short for config/DNS-tunnel cores on a
        // weak filtered network; manual connects get 60s. Test caps
        // still bound test mode.
        val coreDeadline = if (opts.testMode) sliceMs else 60_000L
        // Only DNS/direct methods pin the exact chosen DNS in the core;
        // general config/pool methods keep the [dns, 1.1.1.1] fallback
        // (v5.1), instead of dnsOnly with no fallback.
        val dnsOverride = when {
            def.id == "dnscrypt" ->
                "127.0.0.1:${com.kurd.vpn.core.DnscryptEngine.LISTEN_PORT}"
            isDnsOnlyMethod(def) || def.kind == Kind.DIRECT ->
                dnsServers.first()
            else -> ""
        }
        // v6.2 generic binary engines (brook/chisel) route by
        // engine string / id, whatever kind the catalog assigns: run
        // the binary from nativeLibraryDir with config_<id> args, get a
        // local SOCKS, then hev + proof like every other engine.
        Engines.genericFor(def)?.let { generic ->
            VpnState.setActiveEngine(generic.id.name)
            return generic.start(this, def.id, port, cancelled, coreDeadline)
        }
        if (def.id == "clean_ip") {
            VpnState.setActiveEngine(EngineId.AETHER.name)
            return startCleanIp(port, gen, opts, aetherDeadline)
        }
        // v6 ids route by id first, whatever kind the catalog assigns.
        when (def.id) {
            "aethon_config" -> {
                if (opts.torCountry.isNotBlank()) {
                    return startTorClassic(def, port, gen, forceH2,
                        opts, aetherDeadline)
                }
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val method = opts.aetherMethod ?: Catalog.method("masque")
                return Aether.start(this, method, country, port,
                    forceH2 = forceH2, deadlineMs = aetherDeadline,
                    peerOverride = opts.cachedPeer,
                    cancelled = cancelled, scanOverride = opts.scanOverride,
                    psiphonTransportOverride = opts.psiphonTransport,
                    psiphonModeOverride = opts.psiphonMode)
            }
            "tor", "tor_wg", "tor_masque", "tor_snowflake",
            "tor_webtunnel", "tor_dnstt", "tor_obfs4",
            "tor_meek", "tor_conjure" -> {
                if (opts.torCountry.isNotBlank() ||
                    def.id in listOf("tor_webtunnel", "tor_dnstt",
                        "tor_obfs4", "tor_meek", "tor_conjure")) {
                    return startTorClassic(def, port, gen, forceH2,
                        opts, aetherDeadline)
                }
                // No country chosen: proven aether Tor path; recovery
                // swaps a failed MASQUE carrier for WireGuard.
                VpnState.setActiveEngine(EngineId.AETHER.name)
                return Aether.start(this,
                    catalogMethodOr(opts.fallbackAetherId ?: def.aetherId,
                        "masque"),
                    country, port, forceH2 = forceH2,
                    deadlineMs = aetherDeadline, cancelled = cancelled,
                    scanOverride = opts.scanOverride,
                    psiphonModeOverride = opts.psiphonMode,
                    torModeOverride = opts.torMode,
                    torBridgeLines = opts.torBridgeLines)
            }
            "psiphon_beast" -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                return Aether.startBeast(this, country, port,
                    deadlineMs = aetherDeadline, cancelled = cancelled)
            }
            "residential" -> {
                val user = Prefs.str("residential_user", "").trim()
                val pass = com.kurd.vpn.core.SecretStore
                    .get("residential_pass")
                if (user.isBlank() || pass.isBlank())
                    return Result.failure(IllegalStateException(
                        "حساب Residential وارد نشده؛ در تنظیماتش نام کاربری و رمز حسابت را بزن. آی‌پی‌ت لو می‌ره"))
                val cc = Prefs.str("residential_country", "US")
                    .trim().uppercase()
                val fullUser = if (user.contains("-country-")) user
                    else "$user-country-${cc.lowercase()}"
                val ob = org.json.JSONObject().put("type", "socks")
                    .put("tag", "proxy").put("server", "p.shifter.io")
                    .put("server_port", 443).put("version", "5")
                    .put("username", fullUser).put("password", pass)
                val parsed = SingBox.Parsed("Residential", "socks",
                    "p.shifter.io", 443, ob, null, "")
                VpnState.setActiveEngine(EngineId.SINGBOX.name)
                return SingBox.start(this, parsed, port, cancelled,
                    dnsOverride = dnsOverride,
                    deadlineMs = coreDeadline)
            }
            "dns_changer" -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                return Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "dns_changer", deadlineMs = coreDeadline)
            }
            "dnscrypt" -> {
                VpnState.setActiveEngine(EngineId.DNSCRYPT.name)
                val dc = com.kurd.vpn.core.DnscryptEngine.start(
                    this, cancelled,
                    if (opts.testMode) coreDeadline else 90_000L)
                if (dc.isFailure) return dc
                return Xray.startDirect(this, port, dnsOverride,
                    cancelled, mode = "dnscrypt",
                    deadlineMs = coreDeadline)
            }
            "cotten_dns" -> {
                VpnState.setActiveEngine(EngineId.COTTEN.name)
                return com.kurd.vpn.core.CottenEngine.start(
                    this, port, cancelled,
                    if (opts.testMode) coreDeadline else 300_000L)
            }
            "i2p" -> {
                VpnState.setActiveEngine(EngineId.I2P.name)
                return com.kurd.vpn.core.I2pEngine.start(
                    this, port, cancelled,
                    if (opts.testMode) coreDeadline else 240_000L)
            }
            "hysteria2", "tuic", "shadowtls", "naiveproxy" -> return startSingBoxConfig(
                def.id, port, cancelled, dnsOverride, coreDeadline)
            // v6.5.0 real engines: AmneziaWG binary + sing-box
            // openvpn-client / sstp-client endpoints.
            "amneziawg" -> {
                VpnState.setActiveEngine(EngineId.AWG.name)
                return com.kurd.vpn.core.AwgEngine.start(
                    this, port, cancelled, coreDeadline)
            }
            // v6.6.0 real engines: Geph (own account secret) and
            // Lantern Radiance (free, no account).
            "geph" -> {
                VpnState.setActiveEngine(EngineId.GEPH.name)
                return com.kurd.vpn.core.GephEngine.start(
                    this, port, country, cancelled, coreDeadline)
            }
            "lantern" -> {
                VpnState.setActiveEngine(EngineId.LANTERN.name)
                return com.kurd.vpn.core.LanternEngine.start(
                    this, port, cancelled, coreDeadline)
            }
            "wayout" -> return startWayout(
                port, gen, opts, dnsOverride)
            // v6.13.6: Opera/VeePN free guest proxies (FreeProxy).
            "opera", "veepn" -> return startFreeProxy(
                def, port, cancelled, dnsOverride, coreDeadline, opts)
            "firefox" -> return startFirefox(
                port, cancelled, dnsOverride, coreDeadline, opts)
            "warp_country" -> return startWarpCountry(
                port, country, cancelled, dnsOverride,
                coreDeadline, opts)
            "vpngate", "gatepro" -> {
                VpnState.setActiveEngine(EngineId.SINGBOX.name)
                // Cache-date log: when a cached server list exists
                // its date is said plainly; no cache = said too.
                val cacheAt = Prefs.long("vpngate_cache_at", 0L)
                LogStore.net("VPN Gate: کشور انتخابی " +
                    country.ifBlank { "خودکار" } + "؛ لیست سرور " +
                    if (cacheAt > 0L) "از کش تاریخ " +
                        java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm", java.util.Locale.US)
                            .format(java.util.Date(cacheAt))
                    else "تازه از لیست رسمی گرفته می‌شود (کش نیست)")
                return com.kurd.vpn.core.VpnGateEngine.start(
                    this, port, country, cancelled, dnsOverride,
                    coreDeadline, fallbackCountry = def.id == "gatepro")
            }
            "openvpn", "wireguard_own" -> return startEndpointConfig(
                def.id, port, cancelled, dnsOverride, coreDeadline)
            "tor_conjure" -> return Result.failure(IllegalStateException(
                "موتور Conjure هنوز داخل برنامه نیست؛ اتصال جعلی ساخته نمی‌شود."))
            "v2kurd" -> {
                // Configs that need a dedicated Go core (Brook /
                // Chisel) live inside v2kurd; route by source.
                // v6.13.38 (akma): all DNS tunnels deleted — an old
                // saved DNS-tunnel config fails honestly, never
                // silently connects something else.
                val source = Prefs.str("v2kurd_source", "")
                val text = Prefs.str("config_v2kurd", "")
                if (source in listOf("whitedns", "cottendns",
                        "slipnet", "masterdns", "vaydns", "dnstt"))
                    return Result.failure(IllegalStateException(
                        "تانل DNS حذف شده؛ این کانفیگ قدیمی دیگر وصل نمی‌شود."))
                // Source/config mismatch guard: a Brook/Chisel
                // entry holding an Xray/sing-box link (or the other
                // engine's link) fails honestly instead of feeding
                // the wrong core a config it cannot run.
                val scheme = text.trim().substringBefore("://", "")
                    .lowercase()
                val xraySchemes = listOf("vless", "vmess", "trojan",
                    "ss", "hysteria2", "hy2", "tuic", "anytls",
                    "shadowtls", "naive+https", "wireguard")
                if ((source in listOf("brook", "chisel") &&
                        scheme in xraySchemes) ||
                    (source == "chisel" && scheme == "brook")) {
                    return Result.failure(IllegalStateException(
                        "کانفیگ انتخابی با منبعش نمی‌خواند " +
                            "(منبع $source ولی لینک $scheme است)؛ " +
                            "کانفیگ را دوباره از لیست v2kurd انتخاب کن."))
                }
                val genericId = when {
                    source == "brook" || text.trim()
                        .startsWith("brook://") -> "brook"
                    source == "chisel" -> "chisel"
                    else -> ""
                }
                if (genericId.isNotEmpty()) {
                    if (text.isNotBlank())
                        Prefs.setStr("config_$genericId", text)
                    val engine = when (genericId) {
                        "chisel" -> com.kurd.vpn.core.ChiselEngine.impl
                        else -> com.kurd.vpn.core.BrookEngine.impl
                    }
                    VpnState.setActiveEngine(engine.id.name)
                    return engine.start(this, genericId, port,
                        cancelled, coreDeadline)
                }
            }
            "revive" -> {
                // v6.13.44 (akma): revive a dead config — repaired
                // variants (alt ports, clean IP, same SNI) are all
                // traffic-tested; only a proven one connects.
                val original = Prefs.str("config_revive", "").trim()
                if (original.isBlank()) return Result.failure(
                    IllegalStateException(
                        "اول در تنظیمات «زنده‌کردن کانفیگ» کانفیگ " +
                            "مرده را بچسبان و ثبت کن."))
                val variants = com.kurd.vpn.core.ConfigReviver
                    .variants(original)
                LogStore.net("زنده‌کردن کانفیگ: ${variants.size} " +
                    "تعمیر ساخته شد؛ همه با ترافیک واقعی تست می‌شوند…")
                val candidates = listOf("کانفیگ اصلی" to original) +
                    variants.map { it.labelFa to it.text }
                val delays = com.kurd.vpn.core.RealDelay.testAll(
                    this, candidates.map { it.second })
                val winner = candidates
                    .map { it to (delays[it.second] ?: 0L) }
                    .filter { it.second > 0 }
                    .minByOrNull { it.second }
                    ?: return Result.failure(IllegalStateException(
                        "زنده نشد؛ هیچ تعمیری ترافیک نداد. این کانفیگ " +
                            "احتمالاً کاملاً مرده است؛ کانفیگ تازه بگیر."))
                LogStore.net("زنده شد ✅ تعمیر برنده: " +
                    "${winner.first.first} · پینگ ${winner.second} ms")
                Prefs.setStr("config_revive_winner", winner.first.second)
                val picked = winner.first.second
                if (Engines.forConfig("revive", picked) ==
                    EngineId.SINGBOX) {
                    val parsed = SingBox.parseAny(picked)
                        ?: return Result.failure(IllegalStateException(
                            "نسخهٔ زنده‌شده خوانده نشد؛ دوباره امتحان کن."))
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    return SingBox.start(this, parsed, port,
                        cancelled, dnsOverride = dnsOverride,
                        deadlineMs = coreDeadline)
                }
                val parsed = Xray.parseAny(picked)
                    ?: return Result.failure(IllegalStateException(
                        "نسخهٔ زنده‌شده خوانده نشد؛ دوباره امتحان کن."))
                VpnState.setActiveEngine(EngineId.XRAY.name)
                return Xray.start(this, parsed, port, cancelled,
                    dnsOverride = dnsOverride,
                    deadlineMs = coreDeadline)
            }
            "free" -> {
                // A free config the user picked in the list connects
                // directly (real Xray/sing-box path), no pool lottery.
                val picked = Prefs.str("config_free_selected", "")
                if (picked.isNotBlank()) {
                    if (Engines.forConfig("free", picked) ==
                        EngineId.SINGBOX) {
                        val parsed = SingBox.parseAny(picked)
                            ?: return Result.failure(IllegalStateException(
                                "کانفیگ رایگان انتخاب‌شده خوانده نشد؛ یکی دیگر را انتخاب کن."))
                        VpnState.setActiveEngine(EngineId.SINGBOX.name)
                        return SingBox.start(this, parsed, port,
                            cancelled, dnsOverride = dnsOverride,
                            deadlineMs = coreDeadline)
                    }
                    val parsed = Xray.parseAny(picked)
                        ?: return Result.failure(IllegalStateException(
                            "کانفیگ رایگان انتخاب‌شده خوانده نشد؛ یکی دیگر را انتخاب کن."))
                    VpnState.setActiveEngine(EngineId.XRAY.name)
                    return Xray.start(this, parsed, port, cancelled,
                        dnsOverride = dnsOverride,
                        deadlineMs = coreDeadline)
                }
            }
        }
        return when (def.kind) {
            Kind.AETHER -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val manualOnce = def.id == "aether_manual" ||
                    Prefs.bool("aether_manual_once", false)
                if (manualOnce) {
                    // Manual config always runs itself: protocol, peer,
                    // Psiphon, exit-node and bridge lines all apply.
                    // (Tor country belongs to the Tor cards, not here.)
                    Prefs.setBool("aether_manual_once", false)
                    LogStore.vpn("کانفیگ دستی Aether استفاده می‌شود")
                    Aether.start(this, Aether.manualMethod(), country, port,
                        manual = true, deadlineMs = aetherDeadline,
                        cancelled = cancelled)
                } else if (def.id == "smart") {
                    startSmart(country, port, gen, opts)
                } else {
                    // v6.11.1: recovery attempt runs the fallback route.
                    val routeId = opts.fallbackAetherId ?: def.aetherId
                    if (opts.fallbackAetherId != null) LogStore.net(
                        "تلاش دوم با راه جایگزین: $routeId")
                    // Handshake via saved WireGuard/AmneziaWG config:
                    // helper SOCKS first, MASQUE handshake exits in the
                    // config's country, then traffic goes direct.
                    var handshakeSocks: String? = null
                    if (Prefs.bool("aether_handshake_wg", false) &&
                        routeId in listOf("masque", "wgmasque", "smart")) {
                        val conf = Prefs.str("config_wireguard_own", "")
                            .ifBlank { Prefs.str("config_amneziawg", "") }
                        if (conf.contains("[Interface]")) {
                            val helperPort = try {
                                ServerSocket(0).use { it.localPort }
                            } catch (_: Exception) { 0 }
                            if (helperPort > 0) {
                                val hr = com.kurd.vpn.core.AwgEngine.start(
                                    this, helperPort, cancelled, 30_000,
                                    configOverride = conf)
                                if (hr.isSuccess) {
                                    handshakeSocks =
                                        "socks5://127.0.0.1:$helperPort"
                                    LogStore.net("هندشیک Aether از راه کانفیگ وایرگارد ذخیره‌شده")
                                } else {
                                    LogStore.error("NET",
                                        "هندشیک وایرگارد آماده نشد؛ اتصال عادی ادامه دارد")
                                }
                            }
                        }
                    }
                    Aether.start(this, catalogMethodOr(routeId, "masque"),
                        country, port,
                        forceH2 = if (handshakeSocks != null) false else forceH2,
                        deadlineMs = aetherDeadline, cancelled = cancelled,
                        peerOverride = opts.cachedPeer,
                        scanOverride = opts.scanOverride,
                        psiphonModeOverride = opts.psiphonMode,
                        torModeOverride = opts.torMode,
                        torBridgeLines = opts.torBridgeLines,
                        handshakeVia = handshakeSocks)
                }
            }
            Kind.AI -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                // v6.2.2: attempt 2 always uses the one route proven on
                // akma's phone (Psiphon+WireGuard, US region enforced
                // below) when the chosen AI route failed.
                // Connection memory: the route that last really
                // connected on THIS network goes first; then the
                // auto-fallback chain, each a different route.
                val aiMemory = Prefs.str(
                    "ai_last_route_${networkKey()}", "")
                val aiFirst = aiMemory.ifBlank {
                    Prefs.str("ai_method", "auto")
                        .let { if (it == "auto") "psiphon_wg" else it } }
                val aiChain = listOf(aiFirst, "psiphon_wg",
                    "psiphon_masque", "psiphon_wgmasque").distinct()
                val aiRoute = aiChain.getOrElse(
                    opts.attempt - 1) { aiChain.last() }
                val aiMethod = catalogMethodOr(aiRoute, "psiphon_wg")
                opts.aiRouteId = aiMethod.id
                LogStore.net("AI: تلاش ${opts.attempt} با راه " +
                    "${aiMethod.id} و کشور آمریکا (US)" +
                    if (opts.attempt == 1 && aiMemory.isNotBlank())
                        " (حافظهٔ همین شبکه)" else "")
                if (!aiMethod.psiphon) {
                    LogStore.error("VPN",
                        "راه AI روی ${aiMethod.id} است و کشورش دست ما نیست؛ " +
                            "فقط اگر خروجی آمریکا اثبات شود «متصل» گفته می‌شود.")
                }
                Aether.start(this, aiMethod, "US", port, aiMode = true,
                    forceH2 = forceH2, deadlineMs = aetherDeadline,
                    cancelled = cancelled,
                    peerOverride = if (opts.attempt >= 2) null
                        else opts.cachedPeer,
                    scanOverride = opts.scanOverride)
            }
            Kind.GAME -> {
              if (Prefs.str("game_tunnel_mode", "tunnel") == "dns") {
                // Smart DNS: only game login DNS opens, game itself
                // stays on own internet (IP unchanged, honest).
                opts.gameExpected = null
                LogStore.net("گیم: DNS هوشمند؛ فقط ورود بازی باز می‌شود و خود بازی با اینترنت خودت می‌ماند (IP عوض نمی‌شود)")
                VpnState.setActiveEngine(EngineId.XRAY.name)
                Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "dns", deadlineMs = coreDeadline)
              } else {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                // v6.7.1 game: Psiphon chain ping was too high (TCP
                // only, game UDP encapsulated). Default is now
                // handshake-via: MASQUE H3 starts via Psiphon in the
                // chosen country, then QUIC migrates direct; exit
                // country is proven, UDP is direct datagram.
                // Attempt 2: WIW with --exit-loc !IR. Turkey has no
                // free real exit in these cores and is never faked.
                // Akam final 2027-01-02: BOTH (method+mode)
                // or SINGLE (only one) — user toggles.
                val gamePick = Prefs.str("game_pick", "both")
                val gameMode = Prefs.str("game_mode", "auto")
                val modeRoute = when (gameMode) {
                    "pulse" -> "handshake"
                    "nitro" -> "wg"
                    "shield" -> "wgmasque"
                    "hyper" -> "masque"
                    else -> "handshake"
                }
                val methodRoute = Prefs.str("game_method", "auto")
                    .ifBlank { "auto" }
                    .let { if (it == "auto") "handshake" else it }
                val chosen = when (gamePick) {
                    "mode" -> modeRoute
                    else -> methodRoute
                }
                LogStore.net(when (gamePick) {
                    "mode" -> "گیم: فقط حالت «$gameMode» تکی " +
                        "وصل می‌شود (روش «$chosen»)"
                    "method" -> "گیم: فقط روش «$chosen» تکی " +
                        "وصل می‌شود"
                    else -> "گیم: هر دو با هم؛ حالت «$gameMode» " +
                        "+ روش واقعی «$chosen»"
                })
                val gameCountry = Prefs.str("game_country", "DE")
                    .trim().uppercase().ifBlank { "DE" }
                    .takeIf { it in Catalog.psiphonRegions } ?: "DE"
                when {
                    opts.attempt >= 2 -> {
                        opts.gameExpected = null
                        LogStore.net("گیم: تلاش دوم وارپ در وارپ با خروجی غیرایران (کشور واقعی نشان داده می‌شود)")
                        Aether.start(this, Catalog.method("wiw"),
                            "", port, gameMode = true, forceH2 = forceH2,
                            deadlineMs = aetherDeadline,
                            cancelled = cancelled,
                            exitLocOverride = "!IR")
                    }
                    chosen == "hy2tuic" && opts.attempt < 2 -> {
                        startGameHy2Tuic(port, gen, opts, dnsOverride)
                    }
                    chosen == "colo_scan" && opts.attempt < 2 -> {
                        // v6.8.6 game (akma): WARP/MASQUE scan toward
                        // Istanbul/Dubai/Frankfurt exits. Country is
                        // labelled only from the proven real exit
                        // (verifyTraffic rejects IR/unknown for game);
                        // never faked.
                        opts.gameExpected = null
                        LogStore.net("گیم: اسکن وارپ سمت استانبول/دبی/" +
                            "فرانکفورت (MASQUE H3)؛ کشور فقط با خروجی " +
                            "واقعی گفته می‌شود")
                        Aether.start(this, Catalog.method("masque"),
                            "", port, gameMode = true, forceH2 = true,
                            deadlineMs = maxOf(aetherDeadline, 180_000L),
                            cancelled = cancelled,
                            scanOverride = "thorough",
                            exitLocOverride = "TR,AE,DE")
                    }
                    chosen == "psiphon_game" -> {
                        opts.gameExpected = gameCountry
                        LogStore.net("گیم: سایفون + وایرگارد با خروجی " +
                            "$gameCountry (TCP است؛ پینگش برای بازی بالاست)")
                        Aether.start(this, Catalog.method("psiphon_wg"),
                            gameCountry, port, gameMode = true,
                            forceH2 = forceH2,
                            deadlineMs = aetherDeadline,
                            cancelled = cancelled)
                    }
                    chosen in listOf("wg", "masque", "wgmasque", "wiw") -> {
                        opts.gameExpected = null
                        Aether.start(this, catalogMethodOr(chosen, "masque"),
                            "", port, gameMode = true, forceH2 = forceH2,
                            deadlineMs = aetherDeadline,
                            cancelled = cancelled,
                            exitLocOverride = "!IR")
                    }
                    else -> {
                        // MASQUE has NO country choice (akma
                        // order): never demand DE from it, never
                        // loop rejecting IR exits. Non-IR exit,
                        // real country shown honestly, bounded.
                        opts.gameExpected = null
                        LogStore.net("گیم: MASQUE H2 ثابت‌شده؛ " +
                            "ماسک انتخاب کشور ندارد، خروجی " +
                            "غیرایران گرفته و کشور واقعی نشان " +
                            "داده می‌شود.")
                        Aether.start(this, Catalog.method("masque"),
                            "", port, gameMode = true, forceH2 = true,
                            deadlineMs = maxOf(aetherDeadline, 180_000L),
                            cancelled = cancelled,
                            peerOverride = opts.cachedPeer,
                            exitLocOverride = "!IR")
                    }
                }
              }
            }
            Kind.DNS -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "dns", deadlineMs = coreDeadline)
            }
            Kind.DIRECT -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                // iran_config is the only DIRECT method left (v6.8.5):
                // fragmentation + sanction DNS, IP stays Iranian.
                Xray.startDirect(this, port, dnsOverride, cancelled,
                    mode = "iran",
                    deadlineMs = coreDeadline)
            }
            Kind.XRAY -> {
                // No silent config_studio fallback: each protocol
                // runs ONLY its own saved config. A studio config
                // silently serving another protocol hid exactly
                // which config was connected.
                val text = when {
                    def.id == "outline" &&
                        opts.configOverride.isNotBlank() ->
                        opts.configOverride
                    def.id == "freesocks" ->
                        com.kurd.vpn.core.FreeSocks.config()
                    else -> Prefs.str("config_${def.id}", "")
                }
                val invalidReason = if (text.isNotBlank() &&
                    def.id != "freesocks")
                    com.kurd.vpn.core.ConfigValidator.validate(text)
                    else null
                if (invalidReason != null) {
                    Result.failure(IllegalStateException(invalidReason))
                } else if (def.id == "v2kurd" &&
                    com.kurd.vpn.core.V2Settings.bool(
                        "v2kurd", "load_balance", false)) {
                    // Load balance: healthy pinged configs from
                    // the v2kurd list, selected first, lowest
                    // real latency wins inside the core.
                    val healthy = try {
                        val arr = org.json.JSONArray(
                            Prefs.str("v2kurd_configs", "[]"))
                        val items = mutableListOf<Pair<String, Long>>()
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val ping = o.optLong("ping", -1)
                            val txt = o.optString("text", "")
                            if (ping > 0 && txt.isNotBlank())
                                items += txt to ping
                        }
                        items.sortedBy { it.second }
                            .map { it.first }
                    } catch (_: Throwable) { emptyList() }
                    val group = (listOf(text) + healthy)
                        .distinct().take(8)
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    if (group.size >= 2) SingBox.startLoadBalance(
                        this, group, port, cancelled,
                        dnsOverride = dnsOverride,
                        deadlineMs = coreDeadline)
                    else {
                        LogStore.error("NET",
                            "تعادل بار روشن است ولی کانفیگ سالم " +
                                "پینگ‌خورده کم است؛ اول پینگ بزن. " +
                                "فعلاً فقط کانفیگ انتخابی وصل می‌شود.")
                        val parsed = SingBox.parseAny(text)
                        if (parsed == null) Result.failure(
                            IllegalStateException(
                                "کانفیگ خوانده نشد."))
                        else SingBox.start(this, parsed, port,
                            cancelled, dnsOverride = dnsOverride,
                            deadlineMs = coreDeadline)
                    }
                } else if (text.isBlank()) {
                    Result.failure(IllegalStateException(
                        when {
                            def.id == "freesocks" ->
                                "اول در صفحهٔ FreeSocks حساب رایگان بساز و کلید را وارد کن، بعد اتصال را بزن."
                            def.id != "studio" &&
                                Prefs.str("config_studio", "")
                                    .isNotBlank() ->
                                "برای این پروتکل کانفیگی ذخیره نشده؛ کانفیگ استدیو به‌جای آن استفاده نمی‌شود. اول کانفیگ همین صفحه را وارد کن."
                            else ->
                                "اول کانفیگ را در همین صفحه وارد کن، بعد اتصال را بزن."
                        }))
                } else if (Engines.isAmneziaConfig(text)) {
                    Result.failure(IllegalStateException(
                        "این کانفیگ AmneziaWG است؛ از پروتکل «AmneziaWG» وصل شو، " +
                            "با وایرگارد معمولی وصل نمی‌شود و اتصال جعلی ساخته نمی‌شود."))
                } else if (Engines.forConfig(def.id, text) == EngineId.SINGBOX) {
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    val parsed = SingBox.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک tuic/hysteria2/anytls/vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else SingBox.start(this, parsed, port, cancelled,
                        dnsOverride = dnsOverride,
                        deadlineMs = coreDeadline,
                        internalMethod = if (def.id == "outline")
                            "outline" else "")
                } else {
                    VpnState.setActiveEngine(EngineId.XRAY.name)
                    val effText = if (def.id == "sni_spoof") {
                        val decoy = Prefs.str("sni_spoof_decoy",
                            "www.google.com").trim()
                        val base = text.trim()
                        if (decoy.isNotBlank() &&
                            !base.contains("sni=", true) &&
                            base.contains("://")) {
                            val sep = if (base.contains("?")) "&" else "?"
                            val hash = base.indexOf('#')
                            val core = if (hash >= 0)
                                base.substring(0, hash) else base
                            val frag = if (hash >= 0)
                                base.substring(hash) else ""
                            core + sep + "sni=" + decoy +
                                "&frag=1&fp=chrome" + frag
                        } else base
                    } else text
                    val parsed = Xray.parseAny(effText)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else Xray.start(this, parsed, port, cancelled,
                        dnsOverride = dnsOverride,
                        deadlineMs = coreDeadline,
                        outlineMode = def.id == "outline")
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
                "این کانفیگ AmneziaWG است؛ از پروتکل «AmneziaWG» وصل شو، اتصال جعلی ساخته نمی‌شود."))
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

    /** v6.5.0 endpoint engine (OpenVPN): config_<id> parsed into a
     *  sing-box endpoint, same SOCKS+proof. */
    private suspend fun startEndpointConfig(
        methodId: String, port: Int, cancelled: () -> Boolean,
        dnsOverride: String, deadlineMs: Long,
    ): Result<Unit> {
        val text = Prefs.str("config_$methodId", "")
        val label = if (methodId == "wireguard_own")
            "وایرگارد (کانفیگ خودم)" else "OpenVPN"
        if (text.isBlank()) {
            return Result.failure(IllegalStateException(
                "اول کانفیگ $label را در همین صفحه وارد کن، بعد اتصال را بزن."))
        }
        if (methodId == "wireguard_own" &&
            com.kurd.vpn.core.Engines.isAmneziaConfig(text)) {
            return Result.failure(IllegalStateException(
                "این کانفیگ AmneziaWG است؛ از پروتکل «AmneziaWG» وصل شو، " +
                    "با وایرگارد معمولی وصل نمی‌شود."))
        }
        val want = if (methodId == "wireguard_own") "wireguard"
            else "openvpn"
        val parsed = SingBox.parseAny(text)
            ?.takeIf { it.protocol == want }
            ?: return Result.failure(IllegalStateException(
                if (methodId == "wireguard_own")
                    "کانفیگ وایرگارد خوانده نشد؛ متن کامل فایل .conf " +
                        "(با [Interface] و [Peer]) را بچسبان."
                else "پروفایل .ovpn خوانده نشد؛ متن کامل فایل (با <ca>) را بچسبان."))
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
        // v6.2.2 order from akma's phone: WireGuard paths connect,
        // MASQUE/H3 paths fail. Proven carriers first; MASQUE only
        // over HTTP/2 as a later candidate, never first.
        val allCandidates = listOf(
            Cand("وایرگارد", "wg", null),
            Cand("وارپ در وارپ", "wiw", null),
            Cand("ماسک HTTP/2", "masque", true),
            Cand("وایرگارد روی ماسک HTTP/2", "wgmasque", true),
        )
        // v6.11.19 speed: the candidate that last proved itself on
        // this network goes FIRST (same idea as the MASQUE gateway
        // cache); proven order otherwise unchanged.
        val lastGood = Prefs.str(
            "smart_last_good_${networkKey()}", "")
            .ifBlank { Prefs.str("smart_last_good", "") }
        val ordered = allCandidates.sortedByDescending {
            it.methodId == lastGood
        }
        val candidates = when (opts.depth) {
            TestDepth.FAST -> ordered.take(2)
            TestDepth.DEEP -> ordered.take(3)
            null -> ordered
        }
        // Each candidate gets an equal slice of what is left of the cap
        // (minus proof reserve), so smart can never blow the test budget.
        fun candDeadline(): Long = if (!opts.testMode) 60_000L else
            (opts.remainingMs() - 5_000L)
                .coerceAtMost(12_000L) // no floor above the budget
        var bestLabel = ""
        var bestScore = Long.MAX_VALUE
        var bestMethod: Cand? = null
        for (cand in candidates) {
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            if (opts.testMode && candDeadline() <= 0) break
            LogStore.net("هوشمند: تست ${cand.label}…")
            val r = Aether.start(this, Catalog.method(cand.methodId), country, port,
                forceH2 = cand.h2, deadlineMs = candDeadline(), cancelled = cancelled,
                peerOverride = opts.cachedPeer,
                scanOverride = opts.scanOverride)
            if (r.isFailure) {
                LogStore.error("NET", "هوشمند: ${cand.label} شروع نشد")
                Aether.stop()
                if (!waitPortsFree(listOf(port),
                    if (opts.testMode) minOf(2_000L, opts.remainingMs() / 4)
                        .coerceAtLeast(0L) else 5_000L)) break
                continue
            }
            val probeMs = if (opts.testMode) minOf(2_500L,
                (opts.remainingMs() - 4_000L).coerceAtLeast(0L)).toInt()
                else 10_000
            val ping = if (probeMs > 0) NetTools.pingThroughSocks(port, timeoutMs = probeMs) else -1L
            val dns = if (ping >= 0) NetTools.dnsThroughSocks(
                port, Xray.generalDns(), domain = "www.google.com",
                timeoutMs = probeMs) else -1L
            val exit = if (ping >= 0) NetTools.exitInfoFull(port, probeMs) else null
            val proven = ping >= 0 && dns >= 0 && exit != null
            if (!proven) {
                LogStore.error("NET", "هوشمند: ${cand.label} اثبات نشد")
                Aether.stop()
                if (!waitPortsFree(listOf(port),
                    if (opts.testMode) minOf(2_000L, opts.remainingMs() / 4)
                        .coerceAtLeast(0L) else 5_000L)) break
                continue
            }
            val score = ping + dns / 2 + if (exit!!.loc == "IR") 400 else 0
            LogStore.net("هوشمند: ${cand.label} امتیاز $score (پینگ $ping · DNS $dns · ${exit!!.loc})")
            if (score < bestScore) {
                bestScore = score; bestLabel = cand.label; bestMethod = cand
            }
            if (score < 900) {
                // Keep THIS proven core up; restarting the "best" one
                // could fail and lose a working connection.
                if (!opts.testMode) {
                    Prefs.setStr("smart_last_good", cand.methodId)
                    Prefs.setStr(
                        "smart_last_good_${networkKey()}",
                        cand.methodId)
                }
                LogStore.net("هوشمند: ${cand.label} انتخاب شد ✅")
                return Result.success(Unit)
            }
            Aether.stop()
            if (!waitPortsFree(listOf(port),
                    if (opts.testMode) minOf(2_000L, opts.remainingMs() / 4)
                        .coerceAtLeast(0L) else 5_000L)) break
        }
        val best = bestMethod ?: return Result.failure(IllegalStateException(
            "اتصال هوشمند: هیچ راهی اثبات نشد. ماسک یا سایفون را دستی امتحان کن و لاگ را ببین."))
        if (!opts.testMode && bestMethod != null) {
            Prefs.setStr("smart_last_good", bestMethod!!.methodId)
            Prefs.setStr("smart_last_good_${networkKey()}",
                bestMethod!!.methodId)
        }
        LogStore.net("هوشمند: بهترین راه $bestLabel بود؛ وصل می‌شود")
        val bestDeadline = if (opts.testMode)
            opts.remainingMs() - 5_000L else 180_000L
        if (bestDeadline <= 0) return Result.failure(IllegalStateException(
            "اتصال هوشمند: در سقف زمانی تست وقتی برای وصل‌کردن بهترین راه نماند."))
        return Aether.start(this, Catalog.method(best.methodId), country, port,
            forceH2 = best.h2, deadlineMs = bestDeadline,
            cancelled = cancelled, scanOverride = opts.scanOverride)
    }

    /**
     * Clean IP (v6.2): real TCP ping scan of Cloudflare anycast IPs,
     * best (lowest measured latency) saved to clean_ip_best and used
     * as the aether MASQUE peer for this connection (peerOverride —
     * the user's manual peer fields are not overwritten). If the UI
     * already scanned and stored an IP in config_clean_ip, that IP is
     * ping-verified first and used when it answers; otherwise the
     * scan runs here. Bounded by the start deadline (test cap).
     */
    private suspend fun startCleanIp(
        port: Int, gen: Int, opts: Opts, aetherDeadline: Long,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        if (aetherDeadline <= 0) return Result.failure(IllegalStateException(
            "در سقف زمانی تست وقتی برای اسکن آی‌پی تمیز نماند."))
        val scanBudgetMs = minOf(aetherDeadline / 3, 15_000L)
            .coerceAtLeast(0L)
        // UI scan stores clean_ip_best; a config_clean_ip IP also counts.
        val stored = (listOf(Prefs.str("clean_ip_best", "")) +
            Regex("""(\d{1,3}\.){3}\d{1,3}""")
                .findAll(Prefs.str("config_clean_ip", ""))
                .map { it.value }.toList())
            .filter { validIp(it) }.distinct()
        var bestIp = ""
        var bestMs = Long.MAX_VALUE
        if (stored.isNotEmpty()) {
            LogStore.net("آی‌پی تمیز ذخیره‌شده بررسی می‌شود: ${stored.first()}")
            val ms = tcpPingMs(stored.first(), 443,
                minOf(1_500L, scanBudgetMs).coerceAtLeast(1L).toInt())
            if (ms >= 0) { bestIp = stored.first(); bestMs = ms }
            else LogStore.error("NET",
                "آی‌پی ذخیره‌شده جواب نداد؛ اسکن تازه شروع می‌شود.")
        }
        if (bestIp.isBlank()) {
            val candidates = cloudflareCandidates(48)
            LogStore.net("اسکن آی‌پی تمیز کلادفلر: ${candidates.size} آی‌پی با پینگ واقعی…")
            val deadline = System.currentTimeMillis() + scanBudgetMs
            // Bounded parallel TCP pings (16 at a time), each socket
            // timeout-capped; stop when the scan budget is spent.
            val sem = kotlinx.coroutines.sync.Semaphore(8)
            val scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() +
                    kotlinx.coroutines.Dispatchers.IO)
            val jobs = candidates.map { ip ->
                scope.async {
                    sem.withPermit {
                        val remain = deadline - System.currentTimeMillis()
                        if (remain <= 0 || cancelled()) ip to -1L
                        else ip to tcpPingMs(ip, 443,
                            minOf(900L, remain).coerceAtLeast(1L).toInt())
                    }
                }
            }
            val results = withTimeoutOrNull(scanBudgetMs.coerceAtLeast(1L)) {
                jobs.map { it.await() }
            } ?: jobs.filter { it.isCompleted }
                .mapNotNull { try { it.await() } catch (_: Throwable) { null } }
            scope.cancel()
            val alive = results.filter { it.second >= 0 }
                .sortedBy { it.second }
            LogStore.net("اسکن آی‌پی تمیز: ${alive.size} آی‌پی جواب داد" +
                if (alive.isNotEmpty())
                    "؛ بهترین ${alive.first().first} با ${alive.first().second} ms"
                else "")
            if (alive.isEmpty()) return Result.failure(IllegalStateException(
                "هیچ آی‌پی تمیز کلادفلری جواب نداد؛ شبکه را عوض کن و دوباره اسکن کن."))
            bestIp = alive.first().first
            bestMs = alive.first().second
        }
        if (cancelled()) return Result.failure(
            IllegalStateException("اتصال لغو شد"))
        Prefs.setStr("clean_ip_best", bestIp)
        Prefs.setLong("clean_ip_best_ping", bestMs)
        Prefs.setLong("clean_ip_best_ms", bestMs)
        val remainDeadline = if (opts.testMode)
            (opts.remainingMs() - 5_000L) else aetherDeadline
        if (remainDeadline <= 0) return Result.failure(IllegalStateException(
            "آی‌پی تمیز پیدا شد ($bestIp) ولی در سقف تست وقتی برای اتصال نماند."))
        LogStore.net("اتصال با آی‌پی تمیز $bestIp (پینگ $bestMs ms) و ماسک…")
        return Aether.start(this, Catalog.method("masque"), "", port,
            deadlineMs = remainDeadline, cancelled = cancelled,
            scanOverride = opts.scanOverride,
            peerOverride = "$bestIp:443")
    }

    private fun tcpPingMs(host: String, port: Int, timeoutMs: Int): Long =
        try {
            val t0 = System.currentTimeMillis()
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            System.currentTimeMillis() - t0
        } catch (_: Throwable) { -1L }

    /** Sample of real Cloudflare anycast ranges (public CF prefixes). */
    private fun cloudflareCandidates(count: Int): List<String> {
        val prefixes = listOf(
            "104.16", "104.17", "104.18", "104.19", "104.20", "104.21",
            "104.22", "104.23", "104.24", "104.25", "104.26", "104.27",
            "172.64", "172.65", "172.66", "172.67", "162.159",
            "188.114.96", "188.114.97", "188.114.98", "188.114.99",
            "190.93.240", "190.93.241", "141.101.64", "141.101.65",
            "108.162.192", "173.245.48", "103.21.244", "103.22.200",
            "103.31.4", "198.41.128", "131.0.72",
        )
        val rnd = Random(System.currentTimeMillis())
        val out = LinkedHashSet<String>()
        // A previously found best IP is always re-checked first.
        Prefs.str("clean_ip_best", "").takeIf { validIp(it) }
            ?.let { out += it }
        while (out.size < count) {
            val pre = prefixes[rnd.nextInt(prefixes.size)]
            val parts = pre.split(".").size
            val ip = when (parts) {
                2 -> "$pre.${rnd.nextInt(256)}.${rnd.nextInt(1, 255)}"
                else -> "$pre.${rnd.nextInt(1, 255)}"
            }
            out += ip
        }
        return out.toList()
    }

    /**
     * KURD BRIDGE chain (v6.8.0, method learned from KURD BRIDGE, own code):
     * WARP MASQUE entry (HTTP/3 with STUN opener, HTTP/2 carrier flip
     * on blackhole) -> config list fetched THROUGH the entry tunnel ->
     * configs checked through the chain in random order, first that
     * answers and proves the chosen exit country serves; up to 4 more
     * proven exits are kept as spares for instant switch next time.
     * The exit config is never dialed directly (dialerProxy).
     */
    /** Opera/VeePN: guest sign-in, fetch free HTTPS proxies from
     *  ALL free locations, real-probe them (TLS+CONNECT 200), run
     *  the winner on sing-box. v6.13.11 (his MCI log: filtered DNS
     *  fake IP for Opera, dead nl servers for VeePN): direct entry
     *  first (DoH real IPs, SNI variants); if direct is blocked, a
     *  proven WARP entry (WireGuard, then MASQUE H2 — same entry
     *  as KURD BRIDGE) carries the API calls, the probes and the
     *  exit proxy itself (sing-box detour). Traffic/exit proof
     *  afterwards is the generic verifyTraffic; country shown is
     *  the measured Opera/VeePN exit, never the entry's. */
    private suspend fun startFreeProxy(
        def: MethodDef, port: Int, cancelled: () -> Boolean,
        dnsOverride: String, deadlineMs: Long, opts: Opts,
    ): Result<Unit> {
        suspend fun fetchAndServe(socksPort: Int): Result<Unit> {
            val servers = if (def.id == "opera")
                com.kurd.vpn.core.FreeProxy.operaServers(socksPort, networkKey())
            else com.kurd.vpn.core.FreeProxy.veepnServers(socksPort, networkKey())
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            val winner = com.kurd.vpn.core.FreeProxy
                .pickWorking(servers, def.fa, socksPort, networkKey())
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            VpnState.setActiveEngine(EngineId.SINGBOX.name)
            return SingBox.start(this,
                com.kurd.vpn.core.FreeProxy.singBoxParsed(
                    def.fa, winner, entryPort = socksPort),
                port, cancelled, dnsOverride = dnsOverride,
                deadlineMs = deadlineMs, internalMethod = def.id,
                skipCheck = true)
        }
        // 1) Direct entry.
        try {
            LogStore.net("${def.fa}: ورود مستقیم (آدرس واقعی از DoH)…")
            val direct = fetchAndServe(0)
            if (direct.isSuccess) {
                if (!opts.testMode)
                    Prefs.setStr("${def.id}_carrier_ok", "direct")
                return direct
            }
            if (cancelled()) return direct
            LogStore.error("NET", "${def.fa}: مستقیم نشد (" +
                (direct.exceptionOrNull()?.message ?: "") +
                ")؛ ورود از داخل تونل وارپ امتحان می‌شود")
            SingBox.stop()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            LogStore.error("NET", "${def.fa}: مستقیم نشد " +
                "(${t.message})؛ ورود از داخل تونل وارپ امتحان می‌شود")
            SingBox.stop()
        }
        // 2) Chained entry. v6.13.26 (his Opera log 2026-12-29):
        // WARP entry worked but its exit is IR and Opera answered
        // «No Available Proxies (801)» for every region — Opera
        // refuses an Iranian exit. Opera therefore enters through
        // a FOREIGN-exit tunnel first (Psiphon, then Geph if he
        // has a key, then Lantern), exit country verified non-IR,
        // WARP only as last fallback. VeePN (phone-proven France)
        // keeps its exact proven path: direct, then WARP.
        val entryPort = port + 10
        // Last proven carrier on this app goes first (direct is
        // still tried before carriers: it fails fast when blocked
        // and is the proven VeePN/Opera first step).
        val rememberedCarrier =
            Prefs.str("${def.id}_carrier_ok", "")
        val carriers = (listOf(rememberedCarrier) +
            if (def.id == "opera")
                listOf("psiphon", "geph", "lantern", "wg", "h2")
            else listOf("wg", "h2"))
            .filter { it in listOf("psiphon", "geph", "lantern",
                "wg", "h2") }.distinct()
        val carrierCapMs = mapOf("wg" to 90_000L, "h2" to 240_000L,
            "psiphon" to 240_000L, "geph" to 180_000L,
            "lantern" to 180_000L)
        var lastError = ""
        for (carrier in carriers) {
            if (cancelled()) { Aether.stop()
                com.kurd.vpn.core.GephEngine.stop()
                com.kurd.vpn.core.LanternEngine.stop()
                return Result.failure(
                IllegalStateException("اتصال لغو شد")) }
            val slice = if (opts.testMode)
                minOf(carrierCapMs[carrier] ?: 90_000L,
                    (opts.remainingMs() / 2).coerceAtLeast(0L))
                else carrierCapMs[carrier] ?: 90_000L
            if (slice <= 5_000L) continue
            val label = when (carrier) {
                "wg" -> "وایرگارد وارپ"
                "h2" -> "وارپ ماسک HTTP/2"
                "psiphon" -> "سایفون (خروجی خارجی)"
                "geph" -> "گف (خروجی خارجی)"
                else -> "لنترن (خروجی خارجی)"
            }
            fun stopCarrier() {
                when (carrier) {
                    "geph" -> com.kurd.vpn.core.GephEngine.stop()
                    "lantern" ->
                        com.kurd.vpn.core.LanternEngine.stop()
                    else -> Aether.stop()
                }
            }
            LogStore.net("${def.fa}: ساخت تونل ورود با $label…")
            VpnState.setActiveEngine(when (carrier) {
                "geph" -> EngineId.GEPH.name
                "lantern" -> EngineId.LANTERN.name
                else -> EngineId.AETHER.name
            })
            val entry = when (carrier) {
                "wg" -> Aether.start(this, Catalog.method("wg"), "",
                    entryPort, deadlineMs = slice,
                    cancelled = cancelled, scanOverride = null)
                "h2" -> Aether.start(this,
                    Catalog.method("masque"), "",
                    entryPort, forceH2 = true,
                    deadlineMs = slice, cancelled = cancelled,
                    scanOverride = "turbo", wayoutProfile = true)
                "psiphon" -> Aether.start(this,
                    Catalog.method("psiphon_wg"), "",
                    entryPort, deadlineMs = slice,
                    cancelled = cancelled, scanOverride = null)
                "geph" -> com.kurd.vpn.core.GephEngine.start(
                    this, entryPort, "", cancelled, slice)
                else -> com.kurd.vpn.core.LanternEngine.start(
                    this, entryPort, cancelled, slice)
            }
            if (entry.isFailure) {
                lastError = entry.exceptionOrNull()?.message ?: ""
                LogStore.error("NET",
                    "${def.fa}: تونل ورود $label نشد؛ $lastError")
                stopCarrier()
                if (!waitPortsFree(listOf(entryPort), 2_500L)) break
                continue
            }
            // Foreign carriers must really exit abroad; an IR exit
            // is exactly what Opera refused (801).
            if (carrier in listOf("psiphon", "geph", "lantern")) {
                val info = NetTools.exitInfoFull(entryPort,
                    timeoutMs = 12_000)
                val cc = info?.loc?.uppercase().orEmpty()
                if (cc == "IR") {
                    lastError = "خروجی $label ایران بود"
                    LogStore.error("NET", "${def.fa}: خروجی " +
                        "$label ایران است؛ اپرا قبول نمی‌کند، " +
                        "حامل بعدی امتحان می‌شود")
                    stopCarrier()
                    if (!waitPortsFree(listOf(entryPort),
                            2_500L)) break
                    continue
                }
                LogStore.net("${def.fa}: خروجی $label: " +
                    if (cc.isNotBlank()) cc
                    else "نامشخص (ادامه می‌دهیم)")
            }
            val ping = NetTools.pingThroughSocks(entryPort,
                timeoutMs = if (opts.testMode) 3_000 else 10_000)
            if (ping < 0) {
                LogStore.error("NET", "${def.fa}: تونل ورود $label " +
                    "ترافیک رد نکرد؛ حامل عوض می‌شود")
                stopCarrier()
                if (!waitPortsFree(listOf(entryPort), 2_500L)) break
                continue
            }
            LogStore.net("${def.fa}: تونل ورود ثابت شد ($label) · " +
                "پینگ $ping ms؛ حالا خروجی ${def.fa} از داخلش…")
            try {
                val chained = fetchAndServe(entryPort)
                if (chained.isSuccess) {
                    LogStore.net("${def.fa}: زنجیره کامل شد " +
                        "(ورود $label ← خروجی ${def.fa})")
                    if (!opts.testMode)
                        Prefs.setStr("${def.id}_carrier_ok", carrier)
                    return chained
                }
                lastError = chained.exceptionOrNull()?.message ?: ""
                LogStore.error("NET",
                    "${def.fa}: از داخل تونل ورود هم نشد؛ $lastError")
            } catch (e: kotlinx.coroutines.CancellationException) {
                stopCarrier(); throw e
            } catch (t: Throwable) {
                lastError = t.message ?: ""
                LogStore.error("NET",
                    "${def.fa}: از داخل تونل ورود هم نشد؛ $lastError")
            }
            SingBox.stop(); stopCarrier()
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            if (!waitPortsFree(listOf(entryPort, port), 2_500L)) break
        }
        return Result.failure(IllegalStateException(
            if (def.id == "opera")
                "اپرا وصل نشد؛ مستقیم، سایفون، گف، لنترن و " +
                    "وارپ امتحان شدند. ${lastError.take(160)}"
            else "${def.fa} وصل نشد؛ مستقیم و از داخل تونل " +
                "وارپ هر دو امتحان شدند. ${lastError.take(160)}"))
    }

    /** Firefox/Mozilla (v6.13.37): free Mozilla account required.
     *  Direct first; Mozilla refuses Iranian addresses, so then a
     *  foreign-exit entry (Psiphon, Geph if key, Lantern) carries
     *  sign-in + proxy dial, exit verified non-IR like Opera. */
    /** Terminal Mozilla account states: another carrier cannot
     *  heal CAPTCHA / wrong password / email-link / missing code.
     *  Defensive: typed signal (class name) or message tokens,
     *  whichever the Firefox engine provides. */
    private fun firefoxTerminal(error: Throwable?): Boolean {
        if (error == null) return false
        val name = error.javaClass.simpleName.lowercase()
        // Captcha is carrier-fixable (flagged exit), NOT terminal:
        // switch to a cleaner exit and retry; user never types it.
        if (listOf("wrongpassword", "emaillink",
                "needcode", "terminal").any { it in name }) return true
        val msg = (error.message ?: "").lowercase()
        return listOf("need_email_link", "rate_limit",
            "email_link", "wrong_password",
            "ایمیل یا رمز موزیلا درست نیست", "کد تأیید می‌خواهد",
            "ایمیل و رمز", "داخل این نسخه نیست")
            .any { it.lowercase() in msg }
    }


    /** v6.13.44 item 11: WARP chosen country. WARP entry first,
     *  then a free proxy of the chosen country chained after it;
     *  the proxy is only used after a real trace through the
     *  whole chain proves loc == chosen country. Dead proxies are
     *  skipped automatically. Free proxy owner unknown (warned). */
    private suspend fun startWarpCountry(
        port: Int, country: String, cancelled: () -> Boolean,
        dnsOverride: String, deadlineMs: Long, opts: Opts,
    ): Result<Unit> {
        val cc = country.trim().uppercase()
            .ifBlank { "DE" }
        val entryPort = port + 10
        LogStore.net("کشور دلخواه وارپ: کشور انتخابی $cc؛ اول " +
            "وارپ، بعد پروکسی رایگان همان کشور با اثبات خروجی…")
        LogStore.error("NET", "هشدار: صاحب پروکسی رایگان " +
            "ناشناس است؛ برای بانک و کار حساس استفاده نکن.")
        val entry = Aether.start(this, Catalog.method("wg"), "",
            entryPort, deadlineMs = if (opts.testMode)
                minOf(90_000L, opts.remainingMs() / 2) else 120_000L,
            cancelled = cancelled, scanOverride = null)
        if (entry.isFailure) {
            // MASQUE carrier fallback (UDP-blocked networks).
            Aether.stop()
            val h2 = Aether.start(this, Catalog.method("masque"),
                "", entryPort, forceH2 = true,
                deadlineMs = if (opts.testMode)
                    minOf(120_000L, opts.remainingMs() / 2)
                else 180_000L,
                cancelled = cancelled, scanOverride = "turbo")
            if (h2.isFailure) {
                Aether.stop()
                return Result.failure(IllegalStateException(
                    "کشور دلخواه وارپ: خود وارپ وصل نشد؛ " +
                        (h2.exceptionOrNull()?.message ?: "")))
            }
        }
        if (cancelled()) { Aether.stop()
            return Result.failure(IllegalStateException("اتصال لغو شد")) }
        // Wait until WARP entry really passes traffic (stale WG
        // tunnel reconnecting made every proxy test fail).
        var entryOk = false
        repeat(8) { attempt ->
            if (cancelled()) return@repeat
            val probe = com.kurd.vpn.core.FreeExtras.ChainProxy(
                "socks5", "cloudflare.com", 443)
            // Direct trace through entry: reuse prove with a
            // dummy proxy is wrong, so simple socket+SOCKS check:
            entryOk = try {
                java.net.Socket().use { sock ->
                    sock.connect(java.net.InetSocketAddress(
                        "127.0.0.1", entryPort), 3_000)
                    sock.soTimeout = 6_000
                    val o = sock.getOutputStream()
                    val i = sock.getInputStream()
                    o.write(byteArrayOf(5, 1, 0)); o.flush()
                    val g = ByteArray(2); i.read(g)
                    g[0].toInt() == 5 && g[1].toInt() == 0
                }
            } catch (_: Throwable) { false }
            if (entryOk) return@repeat
            LogStore.net("کشور دلخواه وارپ: وارپ هنوز آماده نیست؛ " +
                "صبر برای اتصال دوباره (${attempt + 1})…")
            kotlinx.coroutines.delay(4_000)
        }
        if (!entryOk) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                "کشور دلخواه وارپ: خود وارپ ترافیک رد نکرد؛ " +
                    "اول وارپ ساده را تست کن، بعد دوباره بزن."))
        }
        val proxies = com.kurd.vpn.core.FreeExtras
            .fetchCountryProxies(cc)
        if (proxies.isEmpty()) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                "کشور دلخواه وارپ: پروکسی رایگانی برای $cc پیدا " +
                    "نشد؛ کشور دیگری انتخاب کن."))
        }
        val winner = com.kurd.vpn.core.FreeExtras
            .pickProvenProxy(entryPort, proxies, cc, cancelled)
        if (winner == null) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                "کشور دلخواه وارپ: هیچ پروکسی رایگانی خروجی " +
                    "$cc را اثبات نکرد؛ کشور جعل نمی‌شود. " +
                    "دوباره بزن یا کشور دیگری انتخاب کن."))
        }
        val outbound = org.json.JSONObject()
            .put("type", if (winner.scheme == "socks5")
                "socks" else "http")
            .put("tag", "proxy")
            .put("server", winner.host)
            .put("server_port", winner.port)
            .put("detour", "entry")
        if (winner.scheme == "socks5")
            outbound.put("version", "5")
        val extra = org.json.JSONArray().put(org.json.JSONObject()
            .put("type", "socks").put("tag", "entry")
            .put("server", "127.0.0.1")
            .put("server_port", entryPort).put("version", "5"))
        VpnState.setActiveEngine(EngineId.SINGBOX.name)
        val served = SingBox.start(this,
            SingBox.Parsed("کشور دلخواه وارپ", winner.scheme,
                winner.host, winner.port, outbound, null, "", extra),
            port, cancelled, dnsOverride = dnsOverride,
            deadlineMs = deadlineMs, internalMethod = "warp_country",
            skipCheck = true)
        if (served.isFailure) Aether.stop()
        return served
    }

    private suspend fun startFirefox(
        port: Int, cancelled: () -> Boolean,
        dnsOverride: String, deadlineMs: Long, opts: Opts,
    ): Result<Unit> {
        VpnState.setActiveEngine(EngineId.FIREFOX.name)
        // Captcha avoidance (akma: never show/type captcha).
        // His 2026-12-31 log: Psiphon US/DE/GB/CA/NL, Tor and
        // Lantern DE ALL got Mozilla login captcha even though
        // the clean-check page answered HTTP 200 — those are
        // shared datacenter exits Mozilla flags at login time.
        // So the CLEANEST exits now go first: VeePN (proven FR)
        // and Opera (proven US) as local SOCKS via the
        // FreeProxy bridge (sing-box is the singleton the
        // Firefox exit needs), FreeSocks (own US config on
        // Xray, separate core), Geph (free account auto-made
        // once if missing), then Psiphon/Tor/Lantern, direct
        // last. A captcha answer = flagged exit: next carrier
        // automatically, nothing shown or typed. Once signed
        // in, the core's saved account is reused and sign-in
        // (and its captcha risk) is skipped entirely.
        // VPN Gate cannot carry here: it runs on the same
        // single sing-box as the Firefox exit.
        val (entryPort, bootstrapPort) = firefoxPorts(port, opts)
        var lastError = ""
        var captchaExits = 0
        val ff = com.kurd.vpn.core.FirefoxEngine
        val signedIn = ff.hasSavedAccount(this)
        // Budget BEFORE any carrier is built: when spent,
        // stop honestly instead of building carrier after
        // carrier only to be refused at sign-in.
        if (!signedIn) {
            if (!ff.hasCredentials() && opts.testMode) {
                // Test-all never opens the sign-in page.
                return Result.failure(IllegalStateException(
                    "حساب موزیلا وارد نشده؛ اول دستی با دکمهٔ " +
                        "«کپچا / بررسی موزیلا» وارد شو، بعد تست " +
                        "همه کار می‌کند."))
            }
            if (!ff.hasCredentials())
                LogStore.net("فایرفاکس: صفحهٔ واقعی ورود " +
                    "موزیلا داخل برنامه باز می‌شود؛ ایمیل و " +
                    "رمز را همان‌جا بزن")
            // Budget guards the old credential-POST path only;
            // the browser sign-in page is not a POST we make.
            val waitMin = if (ff.hasCredentials())
                ff.budgetWaitMin() else 0
            if (waitMin > 0) {
                LogStore.error("NET", "فایرفاکس: بودجهٔ ورود " +
                    "تمام شده؛ هیچ حاملی ساخته نمی‌شود. حدود " +
                    "$waitMin دقیقه صبر کن.")
                return Result.failure(
                    com.kurd.vpn.core.FirefoxException(
                        com.kurd.vpn.core.FirefoxFailKind
                            .RATE_LIMIT,
                        ff.cooldownMessage(waitMin)))
            }
        }
        // Flagged VeePN/Opera exit IPs (24h): pick a
        // different server next time, skip a flagged exit
        // before any sign-in POST.
        val nowMs = System.currentTimeMillis()
        if (!Prefs.bool("firefox_flagged_reset_63", false)) {
            Prefs.setStr("firefox_flagged_exit_ips", "")
            Prefs.setBool("firefox_flagged_reset_63", true)
        }
        val flaggedIps = Prefs.str("firefox_flagged_exit_ips", "")
            .split(",").mapNotNull {
                val ip = it.substringBefore("|").trim()
                val at = it.substringAfter("|", "")
                    .toLongOrNull() ?: 0L
                if (ip.isNotBlank() &&
                    nowMs - at < 24 * 3600_000L) ip else null
            }.toSet()
        fun rememberFlagged(ip: String) {
            if (ip.isBlank()) return
            val kept = Prefs.str("firefox_flagged_exit_ips", "")
                .split(",").filter {
                    val at = it.substringAfter("|", "")
                        .toLongOrNull() ?: 0L
                    nowMs - at < 24 * 3600_000L &&
                        it.substringBefore("|") != ip
                }
            Prefs.setStr("firefox_flagged_exit_ips",
                (kept + "$ip|$nowMs").takeLast(12)
                    .joinToString(","))
        }
        val remembered = Prefs.str("firefox_carrier_ok", "")
        val cleanOrder = listOf("veepn", "opera", "freesocks",
            "geph", "psiphon_wg", "psiphon_de", "psiphon_gb",
            "psiphon_ca", "psiphon_nl", "tor", "lantern",
            "direct")
        // Not signed in: at most 3 clean carriers (VeePN,
        // Opera, then FreeSocks if configured else Geph).
        // Psiphon/Tor/Lantern shared exits only burn the
        // sign-in budget. Signed in: full list is fine
        // (no credential POST at all).
        val carriers = if (signedIn) {
            (listOf(remembered) + cleanOrder)
                .filter { it in cleanOrder }.distinct()
        } else {
            val fsCfg = com.kurd.vpn.core.FreeSocks.config()
            val fsOk = fsCfg.isNotBlank() &&
                Xray.parseAny(fsCfg) != null
            val gephSecret = com.kurd.vpn.core.SecretStore
                .get("config_geph").trim()
            val gephOk = gephSecret.matches(
                Regex("^[A-Za-z0-9+/=_-]{20,}$")) ||
                !opts.testMode
            if (!fsOk) LogStore.net("فایرفاکس: کانفیگ " +
                "FreeSocks نیست؛ در صفحهٔ FreeSocks حسابت را " +
                "بچسبان تا خروجی آمریکا هم امتحان شود")
            val base = listOf("veepn", "opera",
                if (gephOk) "geph" else "",
                if (fsOk) "freesocks" else "")
                .filter { it.isNotBlank() }
            (listOf(remembered) + base)
                .filter { it in base }.distinct().take(4)
        }
        LogStore.net("فایرفاکس: " +
            if (signedIn) "حساب ذخیره هست؛ ورود دوباره لازم نیست"
            else "حساب ذخیره نیست؛ حداکثر ${carriers.size} " +
                "خروجی تمیز امتحان می‌شود")
        for (carrier in carriers) {
            com.kurd.vpn.core.FirefoxEngine.stop()
            SingBox.stop()
            com.kurd.vpn.core.FreeProxy.stopSocksBridge()
            if (cancelled()) {
                Aether.stop(); Xray.stop()
                com.kurd.vpn.core.GephEngine.stop()
                com.kurd.vpn.core.LanternEngine.stop()
                return Result.failure(
                    IllegalStateException("اتصال لغو شد"))
            }
            val slice = if (opts.testMode)
                minOf(180_000L,
                    (opts.remainingMs() / 2).coerceAtLeast(0L))
                else 180_000L
            if (slice <= 5_000L) continue
            val label = when (carrier) {
                "veepn" -> "وی‌پی‌ان (خروجی تمیز)"
                "opera" -> "اپرا (خروجی تمیز)"
                "freesocks" -> "FreeSocks (آمریکا)"
                "psiphon_wg" -> "سایفون + وایرگارد (آمریکا)"
                "psiphon_de" -> "سایفون (آلمان)"
                "psiphon_gb" -> "سایفون (بریتانیا)"
                "psiphon_ca" -> "سایفون (کانادا)"
                "psiphon_nl" -> "سایفون (هلند)"
                "tor" -> "تور"
                "geph" -> "گف"
                "lantern" -> "لنترن"
                else -> "مستقیم"
            }
            fun stopCarrier() {
                when (carrier) {
                    "veepn", "opera" -> {
                        com.kurd.vpn.core.FreeProxy
                            .stopSocksBridge()
                        Aether.stop()
                    }
                    "freesocks" -> Xray.stop()
                    "geph" -> com.kurd.vpn.core.GephEngine.stop()
                    "lantern" ->
                        com.kurd.vpn.core.LanternEngine.stop()
                    "tor" -> com.kurd.vpn.core.TorClassic.stop()
                    "direct" -> Unit
                    else -> Aether.stop()
                }
            }
            var useEntryPort = entryPort
            var carrierExitIp = ""
            if (carrier == "direct") {
                useEntryPort = 0
                LogStore.net("فایرفاکس: ورود مستقیم (آخرین راه)…")
            } else {
                LogStore.net("فایرفاکس: ساخت تونل ورود با $label…")
                val entry: Result<Unit> = when (carrier) {
                    "veepn" -> try {
                        val servers = com.kurd.vpn.core.FreeProxy
                            .veepnServers(0, networkKey())
                        val winner = com.kurd.vpn.core.FreeProxy
                            .pickWorking(servers, "VeePN", 0,
                                networkKey(), flaggedIps)
                        if (com.kurd.vpn.core.FreeProxy
                                .startSocksBridge(winner, entryPort))
                            Result.success(Unit)
                        else Result.failure(IllegalStateException(
                            "پل خروجی وی‌پی‌ان باز نشد"))
                    } catch (e: CancellationException) { throw e }
                    catch (t: Throwable) {
                        Result.failure(IllegalStateException(
                            t.message ?: "وی‌پی‌ان آماده نشد"))
                    }
                    "opera" -> {
                        // Direct first; Opera refuses an Iranian
                        // exit (801), so on direct failure fetch
                        // + dial Opera through a Psiphon bootstrap.
                        // Mozilla only ever sees the Opera exit.
                        var directErr = ""
                        val direct = try {
                            val servers =
                                com.kurd.vpn.core.FreeProxy
                                    .operaServers(0, networkKey())
                            val winner =
                                com.kurd.vpn.core.FreeProxy
                                    .pickWorking(servers, "Opera",
                                        0, networkKey(),
                                        flaggedIps)
                            if (com.kurd.vpn.core.FreeProxy
                                    .startSocksBridge(winner,
                                        entryPort))
                                Result.success(Unit)
                            else Result.failure(
                                IllegalStateException(
                                    "پل خروجی اپرا باز نشد"))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            directErr = t.message ?: ""
                            Result.failure(IllegalStateException(
                                directErr))
                        }
                        if (direct.isSuccess) direct else {
                            LogStore.net("فایرفاکس: اپرا مستقیم " +
                                "نشد؛ از داخل سایفون گرفته " +
                                "می‌شود (موزیلا فقط خروجی اپرا " +
                                "را می‌بیند)…")
                            val boot = Aether.start(this,
                                Catalog.method("psiphon_wg"), "US",
                                bootstrapPort, deadlineMs = slice,
                                cancelled = cancelled,
                                scanOverride = null)
                            if (boot.isFailure) boot else try {
                                val servers =
                                    com.kurd.vpn.core.FreeProxy
                                        .operaServers(bootstrapPort,
                                            networkKey())
                                val winner =
                                    com.kurd.vpn.core.FreeProxy
                                        .pickWorking(servers,
                                            "Opera", bootstrapPort,
                                            networkKey(),
                                            flaggedIps)
                                if (com.kurd.vpn.core.FreeProxy
                                        .startSocksBridge(winner,
                                            entryPort, bootstrapPort))
                                    Result.success(Unit)
                                else Result.failure(
                                    IllegalStateException(
                                        "پل خروجی اپرا باز نشد"))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (t: Throwable) {
                                Result.failure(
                                    IllegalStateException(
                                        t.message
                                            ?: "اپرا آماده نشد"))
                            }
                        }
                    }
                    "freesocks" -> {
                        val cfg = com.kurd.vpn.core.FreeSocks
                            .config()
                        val parsed = if (cfg.isBlank()) null
                            else Xray.parseAny(cfg)
                        when {
                            cfg.isBlank() -> {
                                LogStore.net("فایرفاکس: کانفیگ " +
                                    "FreeSocks نیست؛ این حامل " +
                                    "رد شد (حسابش را در صفحهٔ " +
                                    "FreeSocks بساز تا خروجی " +
                                    "تمیز آمریکا هم امتحان شود)")
                                Result.failure(
                                    IllegalStateException(
                                        "کانفیگ FreeSocks نیست"))
                            }
                            parsed == null -> Result.failure(
                                IllegalStateException(
                                    "کانفیگ FreeSocks خوانده نشد"))
                            else -> Xray.start(this, parsed,
                                entryPort, cancelled, "",
                                deadlineMs = slice)
                        }
                    }
                    "psiphon_wg" -> Aether.start(this,
                        Catalog.method("psiphon_wg"), "US",
                        entryPort, deadlineMs = slice,
                        cancelled = cancelled, scanOverride = null)
                    "psiphon_de", "psiphon_gb", "psiphon_ca",
                    "psiphon_nl" -> Aether.start(this,
                        Catalog.method("psiphon_wg"),
                        carrier.substringAfter("_").uppercase(),
                        entryPort, deadlineMs = slice,
                        cancelled = cancelled, scanOverride = null)
                    // Real classic Tor (the old aether "tor"
                    // carrier secretly rode MASQUE with IR exit).
                    "tor" -> com.kurd.vpn.core.TorClassic.start(
                        this, entryPort, "",
                        bridgeLines = Prefs.str(
                            "tor_bridge_lines", "").lines()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() },
                        cancelled = cancelled,
                        deadlineMs = slice)
                    "geph" -> {
                        // No Geph account yet: make the one free
                        // account automatically (official PoW
                        // flow, stored encrypted, shown in Geph
                        // page). Manual connect only — test-all
                        // must not spend minutes registering.
                        var regErr: Result<Unit>? = null
                        if (com.kurd.vpn.core.SecretStore
                                .get("config_geph").isBlank()) {
                            if (opts.testMode) {
                                LogStore.net("فایرفاکس: حساب گف " +
                                    "نیست و در تست خودکار " +
                                    "ساخته نمی‌شود؛ رد شد")
                                regErr = Result.failure(
                                    IllegalStateException(
                                        "حساب گف نیست"))
                            } else {
                                LogStore.net("فایرفاکس: حساب گف " +
                                    "نیست؛ حساب رایگان گف " +
                                    "خودکار ساخته می‌شود " +
                                    "(ممکن است چند دقیقه " +
                                    "طول بکشد)…")
                                val reg = com.kurd.vpn.core
                                    .GephEngine
                                    .registerFreeAccount(this) { pct ->
                                        if (pct % 25 == 0)
                                            LogStore.net(
                                                "فایرفاکس: ساخت " +
                                                    "حساب گف $pct٪")
                                    }
                                if (reg.isFailure) regErr = reg
                            }
                        }
                        regErr ?: com.kurd.vpn.core.GephEngine
                            .start(this, entryPort, "",
                                cancelled, slice)
                    }
                    else -> com.kurd.vpn.core.LanternEngine.start(
                        this, entryPort, cancelled, slice)
                }
                if (entry.isFailure) {
                    lastError = entry.exceptionOrNull()?.message ?: ""
                    LogStore.error("NET",
                        "فایرفاکس: تونل ورود $label نشد؛ $lastError")
                    stopCarrier()
                    if (!waitPortsFree(
                            listOf(entryPort, entryPort + 1,
                                bootstrapPort, bootstrapPort + 1,
                                10810, 10820),
                            2_500L)) break
                    continue
                }
                val info = NetTools.exitInfoFull(entryPort,
                    timeoutMs = 12_000)
                carrierExitIp = info?.ip.orEmpty()
                val cc = info?.loc?.uppercase().orEmpty()
                if (!signedIn && carrierExitIp.isNotBlank() &&
                    carrierExitIp in flaggedIps) {
                    lastError = "خروجی $label قبلاً پرچم‌دار بود"
                    LogStore.error("NET", "فایرفاکس: خروجی " +
                        "$label قبلاً کپچا گرفته بود؛ بدون ورود " +
                        "رد شد تا سرور دیگری انتخاب شود…")
                    stopCarrier()
                    if (!waitPortsFree(
                            listOf(entryPort, entryPort + 1,
                                bootstrapPort, bootstrapPort + 1,
                                10810, 10820),
                            2_500L)) break
                    continue
                }
                if (cc == "IR") {
                    lastError = "خروجی $label ایران بود"
                    LogStore.error("NET", "فایرفاکس: خروجی $label " +
                        "ایران است؛ موزیلا قبول نمی‌کند، حامل بعدی…")
                    stopCarrier()
                    if (!waitPortsFree(
                            listOf(entryPort, entryPort + 1,
                                bootstrapPort, bootstrapPort + 1,
                                10810, 10820),
                            2_500L)) break
                    continue
                }
                LogStore.net("فایرفاکس: خروجی $label: " +
                    if (cc.isNotBlank()) cc else "نامشخص (ادامه می‌دهیم)")
            }
            VpnState.setActiveEngine(EngineId.FIREFOX.name)
            try {
                // NO Mozilla check/captcha page is ever shown.
                // A flagged exit returns BLOCKED and the loop
                // moves to the next clean carrier; no typing.
                val chained = com.kurd.vpn.core.FirefoxEngine.start(
                    this, port, useEntryPort, cancelled, dnsOverride,
                    deadlineMs, allowSignIn = !opts.testMode)
                if (chained.isSuccess) {
                    Prefs.setStr("firefox_carrier_ok", carrier)
                    LogStore.net("فایرفاکس: زنجیره کامل شد " +
                        "(ورود $label ← خروجی موزیلا)")
                    return chained
                }
                lastError = chained.exceptionOrNull()?.message ?: ""
                val ffEx = chained.exceptionOrNull() as?
                    com.kurd.vpn.core.FirefoxException
                val isCaptcha = ffEx?.kind ==
                    com.kurd.vpn.core.FirefoxFailKind.CAPTCHA ||
                    (ffEx?.kind ==
                        com.kurd.vpn.core.FirefoxFailKind.BLOCKED &&
                        (ffEx.message ?: "").contains("کپچا"))
                val preflightOnly = isCaptcha &&
                    (ffEx.message ?: "").contains("رد شد")
                if (isCaptcha && !preflightOnly) {
                    captchaExits++
                    if (carrier in listOf("veepn", "opera"))
                        rememberFlagged(carrierExitIp)
                    LogStore.error("NET", "فایرفاکس: خروجی $label " +
                        "کپچا خواست ($captchaExits)؛ بدون کپچا" +
                        if (captchaExits >= 3 && !signedIn)
                            "، توقف برای پرچم‌دارتر نشدن حساب…"
                        else "، خودکار حامل بعدی…")
                } else {
                    LogStore.error("NET",
                        "فایرفاکس: از داخل $label هم نشد؛ $lastError")
                }
                if (ffEx?.fastBreak == true ||
                    firefoxTerminal(chained.exceptionOrNull())) {
                    com.kurd.vpn.core.FirefoxEngine.stop()
                    SingBox.stop()
                    stopCarrier()
                    return chained
                }
                // Stop after 2 captcha exits (not signed in):
                // more POSTs only raise Mozilla's risk score.
                if (!signedIn && captchaExits >= 3) {
                    com.kurd.vpn.core.FirefoxEngine.stop()
                    SingBox.stop()
                    stopCarrier()
                    val waitMin = ff.budgetWaitMin()
                    return Result.failure(IllegalStateException(
                        "فایرفاکس وصل نشد؛ موزیلا روی 3 خروجی " +
                            "تمیز کپچا خواست و برای بدتر نشدن " +
                            "حساب متوقف شدیم. کپچا نشان داده " +
                            "نمی‌شود؛ " +
                            if (waitMin > 0)
                                "حدود $waitMin دقیقه صبر کن، " +
                                    "بعد دوباره بزن."
                            else "کمی بعد دوباره بزن تا " +
                                "خروجی عوض شود."))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                stopCarrier(); throw e
            } catch (t: Throwable) {
                lastError = t.message ?: ""
                LogStore.error("NET",
                    "فایرفاکس: از داخل $label هم نشد؛ $lastError")
            }
            SingBox.stop(); stopCarrier()
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            if (!waitPortsFree(
                    listOf(entryPort, entryPort + 1,
                        bootstrapPort, bootstrapPort + 1,
                        port, 10810, 10820),
                    2_500L)) break
            if (captchaExits > 0 && !signedIn) delay(3_000L)
        }
        val waitMin = if (signedIn) 0 else ff.budgetWaitMin()
        return Result.failure(IllegalStateException(
            if (captchaExits > 0)
                "فایرفاکس وصل نشد؛ موزیلا روی $captchaExits " +
                    "خروجی تمیز کپچا خواست. کپچا نشان داده " +
                    "نمی‌شود؛ " +
                    if (waitMin > 0)
                        "حدود $waitMin دقیقه صبر کن، بعد " +
                            "دوباره بزن."
                    else "کمی بعد دوباره بزن تا خروجی عوض شود."
            else "فایرفاکس وصل نشد؛ خروجی‌های تمیز امتحان " +
                "شدند. " + lastError.take(160)))
    }

    private suspend fun startWayout(
        port: Int, gen: Int, opts: Opts, dnsOverride: String,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        val entryPort = port + 10
        val probePort = port + 11
        val wantCountry = Prefs.str("wayout_country", "").trim()
            .uppercase().takeIf { it.matches(Regex("^[A-Z]{2}$")) }
        val carrierPref = Prefs.str("wayout_carrier", "auto")
        val remembered = Prefs.str("wayout_carrier_ok", "")
        // v6.8.3: WireGuard WARP entry first in auto (proven on his
        // phone; MASQUE entry timed out). MASQUE H2/H3 stay as
        // fallback for UDP-blocked networks. Entry transport does
        // not change KURD BRIDGE semantics: exit is chained, never direct.
        val carriers = when (carrierPref) {
            "wg" -> listOf("wg")
            "h3" -> listOf("h3")
            "h2" -> listOf("h2")
            else -> (listOf(remembered) + listOf("wg", "h2", "h3"))
                .filter { it in listOf("wg", "h2", "h3") }.distinct()
        }
        // Overall entry budget; each carrier gets a capped slice so
        // H3 cannot burn everything and H2 is not cut mid-scan.
        val entryEnd = System.currentTimeMillis() +
            if (opts.testMode) (opts.remainingMs() / 2).coerceAtLeast(0L)
            else 330_000L
        if (entryEnd <= System.currentTimeMillis()) return Result.failure(
            IllegalStateException(
                "در سقف زمانی تست وقتی برای ورود KURD BRIDGE نماند."))
        val carrierCapMs = mapOf("wg" to 90_000L, "h2" to 240_000L,
            "h3" to 60_000L)
        var entryUp = false
        for (carrier in carriers) {
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            val slice = minOf(carrierCapMs[carrier] ?: 90_000L,
                entryEnd - System.currentTimeMillis())
            if (slice <= 5_000L) continue
            val label = when (carrier) {
                "wg" -> "وایرگارد وارپ"
                "h2" -> "وارپ ماسک HTTP/2"
                else -> "وارپ ماسک HTTP/3"
            }
            LogStore.net("KURD BRIDGE: ورود با $label")
            VpnState.setActiveEngine(EngineId.AETHER.name)
            val r = if (carrier == "wg") {
                // Byte-identical to the proven WireGuard card except
                // bind port; scan = user's proven setting.
                Aether.start(this, Catalog.method("wg"), "",
                    entryPort, deadlineMs = slice,
                    cancelled = cancelled, scanOverride = null)
            } else {
                Aether.start(this, Catalog.method("masque"), "",
                    entryPort, forceH2 = carrier == "h2",
                    deadlineMs = slice, cancelled = cancelled,
                    scanOverride = "turbo", wayoutProfile = true)
            }
            if (r.isFailure) {
                LogStore.error("NET", "KURD BRIDGE: ورود $label نشد؛ " +
                    (r.exceptionOrNull()?.message ?: ""))
                Aether.stop()
                if (!waitPortsFree(listOf(entryPort), 2_500L)) break
                continue
            }
            // Blackhole check: SOCKS answering is not enough, real
            // traffic must pass the entry before it counts.
            val probeMs = if (opts.testMode) 3_000 else 10_000
            val ping = NetTools.pingThroughSocks(entryPort,
                timeoutMs = probeMs)
            if (ping < 0) {
                LogStore.error("NET", "KURD BRIDGE: ورود $label " +
                    "ترافیک رد نکرد (blackhole)؛ حامل عوض می‌شود")
                Aether.stop()
                if (!waitPortsFree(listOf(entryPort), 2_500L)) break
                continue
            }
            LogStore.net("KURD BRIDGE: ورود ثابت شد ($label) · پینگ $ping ms")
            if (!opts.testMode) Prefs.setStr("wayout_carrier_ok", carrier)
            entryUp = true
            break
        }
        if (!entryUp) return Result.failure(IllegalStateException(
            "KURD BRIDGE: هیچ ورودی روی این شبکه جواب نداد " +
                "(وایرگارد، ماسک HTTP/2 و HTTP/3). لاگ را ببین."))
        // Config list through the entry tunnel; cached pool fallback.
        val ownSub = Prefs.str("wayout_sub_url", "").trim()
        LogStore.net("KURD BRIDGE: گرفتن لیست کانفیگ از داخل تونل ورود…")
        Pool.fetch(timeoutMs = if (opts.testMode) 6_000 else 60_000,
            proxyPort = entryPort,
            extraUrls = if (ownSub.startsWith("http"))
                listOf(ownSub) else emptyList())
            .onFailure {
                LogStore.error("NET",
                    "KURD BRIDGE: لیست از داخل تونل گرفته نشد؛ " +
                        "از لیست ذخیره‌شده استفاده می‌شود") }
        if (cancelled()) { Aether.stop(); return Result.failure(
            IllegalStateException("اتصال لغو شد")) }
        // Candidates: proven spares first, then own configs, then the
        // fetched list in random order (KURD BRIDGE checks randomly).
        val spareLinks = Prefs.str("wayout_spares", "").lines()
            .map { it.trim() }.filter { it.isNotEmpty() }
        val ownLinks = Prefs.str("config_wayout", "").lines()
            .map { it.trim() }.filter { it.contains("://") }
        val lastExit = Prefs.str("wayout_last_exit", "").trim()
        val candidates = (listOf(lastExit).filter{it.isNotEmpty()} + spareLinks + ownLinks +
            Pool.entries.shuffled().map { it.parsed.link })
            .distinct()
            .mapNotNull { Xray.parseLink(it) }
            .filter { it.protocol != "wireguard" }
        if (candidates.isEmpty()) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                "KURD BRIDGE: لیست کانفیگ خروجی گرفته نشد و لیست ذخیره‌شده‌ای هم نیست؛ دوباره تلاش کن. جزئیات هر منبع در لاگ است."))
        }
        val maxCheck = if (opts.testMode) 6 else 24
        val proven = mutableListOf<Pair<Xray.Parsed, String>>()
        var checked = 0
        var checkedAfterFirst = 0
        for (cand in candidates) {
            // v6.8.5: keep up to 3 proven exits (winner + spares) so a
            // final-serve failure fails over to the next proven exit
            // instead of dying; at most 4 extra checks after the first
            // proven exit so connect stays fast.
            if (proven.size >= 3 || checked >= maxCheck ||
                (proven.isNotEmpty() && checkedAfterFirst >= 4)) break
            if (proven.isNotEmpty()) checkedAfterFirst++
            if (cancelled()) { Aether.stop(); Xray.stop()
                return Result.failure(IllegalStateException("اتصال لغو شد")) }
            if (opts.testMode && opts.remainingMs() < 8_000L) break
            checked++
            LogStore.net("KURD BRIDGE: تست خروجی ${Xray.safeName(cand.name)} از داخل زنجیره…")
            VpnState.setActiveEngine(EngineId.XRAY.name)
            val r = Xray.startChained(this, cand, probePort, entryPort,
                cancelled, dnsOverride = dnsOverride,
                deadlineMs = if (opts.testMode) 5_000L else 12_000L)
            if (r.isFailure) { Xray.stop(); continue }
            val probeMs = if (opts.testMode) 3_000 else 8_000
            val ping = NetTools.pingThroughSocks(probePort,
                timeoutMs = probeMs)
            val exit = if (ping >= 0)
                NetTools.exitInfoFull(probePort, probeMs) else null
            Xray.stop()
            if (!waitPortsFree(listOf(probePort), 2_000L)) break
            if (ping < 0 || exit == null) {
                LogStore.error("NET",
                    "KURD BRIDGE: خروجی ${Xray.safeName(cand.name)} جواب نداد؛ بعدی")
                continue
            }
            if (wantCountry != null && exit.loc != wantCountry) {
                LogStore.error("NET", "KURD BRIDGE: خروجی ${Xray.safeName(cand.name)} کشور " +
                    "${exit.loc} است، نه $wantCountry؛ قبول نمی‌شود")
                continue
            }
            LogStore.net("KURD BRIDGE: خروجی ثابت شد ${Xray.safeName(cand.name)} · " +
                "${exit.loc} · پینگ $ping ms")
            proven += cand to exit.loc
        }
        if (proven.isEmpty()) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                if (wantCountry != null)
                    "KURD BRIDGE: خروجی سالمی با کشور $wantCountry پیدا نشد؛ کشور را خودکار کن یا دوباره تلاش کن."
                else "KURD BRIDGE: هیچ خروجی از داخل زنجیره جواب نداد؛ دوباره تلاش کن و لاگ را ببین."))
        }
        // Winner serves on the main port; the rest stay as spares.
        // v6.8.5: the entry must still be alive at handover (the old
        // orphan sweep killed it here), and the final chained serve
        // is proven on the main port; on failure the next proven
        // exit serves instead of 6 proofs on a dead chain.
        if (NetTools.pingThroughSocks(entryPort,
                timeoutMs = if (opts.testMode) 3_000 else 8_000) < 0) {
            Aether.stop()
            return Result.failure(IllegalStateException(
                "KURD BRIDGE: تونل ورود قبل از وصل خروجی قطع شد؛ دوباره تلاش کن."))
        }
        LogStore.net("KURD BRIDGE: ورود هنوز زنده است؛ خروجی روی پورت اصلی وصل می‌شود…")
        var lastError = ""
        for ((index, exitPair) in proven.withIndex()) {
            if (cancelled()) { Aether.stop(); Xray.stop()
                return Result.failure(IllegalStateException("اتصال لغو شد")) }
            val winner = exitPair.first
            VpnState.setActiveEngine(EngineId.XRAY.name)
            val started = Xray.startChained(this, winner, port, entryPort,
                cancelled, dnsOverride = dnsOverride,
                deadlineMs = if (opts.testMode) 5_000L else 12_000L)
            if (started.isFailure) {
                lastError = started.exceptionOrNull()?.message ?: ""
                LogStore.error("NET",
                    "KURD BRIDGE: خروجی ${Xray.safeName(winner.name)} روی پورت اصلی شروع نشد؛ بعدی")
                Xray.stop()
                if (!waitPortsFree(listOf(port), 2_000L)) break
                continue
            }
            val probeMs = if (opts.testMode) 3_000 else 8_000
            val ping = NetTools.pingThroughSocks(port, timeoutMs = probeMs)
            val exit = if (ping >= 0)
                NetTools.exitInfoFull(port, probeMs) else null
            if (ping >= 0 && exit != null &&
                (wantCountry == null || exit.loc == wantCountry)) {
                LogStore.net("KURD BRIDGE: زنجیره کامل ثابت شد ${Xray.safeName(winner.name)} · " +
                    "${exit.loc} · پینگ $ping ms")
                if (!opts.testMode) {
                    Prefs.setStr("wayout_spares",
                        proven.filterIndexed { i, _ -> i != index }
                            .joinToString("\n") { it.first.link })
                    Prefs.setStr("wayout_last_exit", winner.link)
                    LogStore.net("KURD BRIDGE: ${proven.size - 1} خروجی آمادهٔ جایگزین نگه داشته شد")
                }
                return Result.success(Unit)
            }
            lastError = "ترافیک از زنجیره رد نشد"
            LogStore.error("NET",
                "KURD BRIDGE: خروجی ${Xray.safeName(winner.name)} روی پورت اصلی جواب نداد؛ خروجی جایگزین امتحان می‌شود")
            Xray.stop()
            if (!waitPortsFree(listOf(port), 2_000L)) break
        }
        Aether.stop(); Xray.stop()
        return Result.failure(IllegalStateException(
            "KURD BRIDGE: هیچ خروجی ثابت‌شده‌ای روی پورت اصلی جواب نداد ($lastError)؛ دوباره تلاش کن و لاگ را ببین."))
    }


    /**
     * v6.8.6 game (akma, registered): Hysteria2/TUIC from the free
     * pool, filtered to a proven Turkey/Germany exit. Real delay
     * through each config first, then connect best-first and prove
     * exit country + real UDP (DNS-over-UDP through the SOCKS)
     * before accepting. Honest failure if none proves TR/DE.
     */
    private suspend fun startGameHy2Tuic(
        port: Int, gen: Int, opts: Opts, dnsOverride: String,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        if (Pool.rawLinks.isEmpty() ||
            System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گیم: گرفتن کانفیگ‌های رایگان برای شکار ترکیه/آلمان…")
            Pool.fetch(timeoutMs = if (opts.testMode)
                (opts.remainingMs() - 8_000L).coerceIn(2_000L, 8_000L)
                    .toInt() else 20_000)
                .onFailure { LogStore.error("NET", it.message ?: "fetch") }
        }
        if (cancelled()) return Result.failure(
            IllegalStateException("اتصال لغو شد"))
        val links = Pool.rawLinks.filter {
            it.startsWith("hysteria2://") || it.startsWith("hy2://") ||
                it.startsWith("tuic://")
        }.distinct().take(48)
        if (links.isEmpty()) return Result.failure(IllegalStateException(
            "گیم: در کانفیگ‌های رایگان فعلی Hysteria2/TUIC پیدا نشد؛ " +
                "روش «کشور مستقیم کم‌پینگ» را بزن."))
        LogStore.net("گیم: تست واقعی ${links.size} کانفیگ Hysteria2/TUIC…")
        val delays = com.kurd.vpn.core.RealDelay.testAll(this, links)
        val alive = links.filter { (delays[it] ?: 0L) > 0 }
            .sortedBy { delays[it] }
        LogStore.net("گیم: کانفیگ سالم Hysteria2/TUIC: ${alive.size}")
        if (alive.isEmpty()) return Result.failure(IllegalStateException(
            "گیم: هیچ کانفیگ Hysteria2/TUIC سالمی جواب نداد؛ " +
                "روش «کشور مستقیم کم‌پینگ» را بزن."))
        for (link in alive.take(6)) {
            if (cancelled()) return Result.failure(
                IllegalStateException("اتصال لغو شد"))
            if (opts.testMode && opts.remainingMs() < 6_000L) break
            val parsed = SingBox.parseAny(link) ?: continue
            LogStore.net("گیم: امتحان ${Xray.safeName(parsed.name)} " +
                "(${delays[link]}ms)…")
            VpnState.setActiveEngine(EngineId.SINGBOX.name)
            val r = SingBox.start(this, parsed, port, cancelled,
                dnsOverride = dnsOverride,
                deadlineMs = if (opts.testMode)
                    (opts.remainingMs() / 3).coerceAtMost(8_000L)
                else 30_000L)
            if (r.isFailure) {
                LogStore.error("NET",
                    "گیم: این کانفیگ شروع نشد؛ بعدی")
                continue
            }
            val probeMs = if (opts.testMode)
                minOf(4_000L, (opts.remainingMs() - 3_000L)
                    .coerceAtLeast(0L)).toInt() else 10_000
            val exit = if (probeMs > 0)
                NetTools.exitInfoFull(port, probeMs) else null
            val loc = exit?.loc?.uppercase() ?: ""
            if (loc !in listOf("TR", "DE")) {
                LogStore.error("NET",
                    "گیم: خروجی این کانفیگ ${loc.ifBlank { "نامشخص" }} " +
                        "است، ترکیه/آلمان نیست؛ بعدی")
                SingBox.stop()
                if (!waitPortsFree(listOf(port), 2_500L)) break
                continue
            }
            val udpMs = NetTools.dnsUdpThroughSocks(
                port, "1.1.1.1", "example.com",
                if (opts.testMode) 2_500 else 5_000)
            if (udpMs < 0) {
                LogStore.error("NET",
                    "گیم: UDP بازی از این کانفیگ رد نشد؛ بعدی")
                SingBox.stop()
                if (!waitPortsFree(listOf(port), 2_500L)) break
                continue
            }
            opts.gameExpected = loc
            LogStore.net("گیم: خروجی $loc اثبات شد · UDP واقعی " +
                "$udpMs ms · ${Xray.safeName(parsed.name)}")
            return Result.success(Unit)
        }
        return Result.failure(IllegalStateException(
            "گیم: کانفیگ Hysteria2/TUIC با خروجی واقعی ترکیه/آلمان " +
                "پیدا نشد؛ کشور جعلی ساخته نمی‌شود. روش «کشور مستقیم " +
                "کم‌پینگ» را بزن."))
    }

    private suspend fun startFromPool(
        methodId: String, country: String, port: Int, gen: Int,
        opts: Opts, dnsOverride: String,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        val aetherDeadline = if (opts.testMode)
            opts.remainingMs() - 5_000L else 180_000L
        val coreDeadline = if (opts.testMode)
            (opts.remainingMs() / 3).coerceAtMost(8_000L) else 30_000L
        val wantCountry = country.uppercase()
            .takeIf { it.matches(Regex("^[A-Z]{2}$")) }
        if (Pool.entries.isEmpty() ||
            System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گرفتن کانفیگ‌های رایگان…")
            // Test fetch is time-boxed inside the cap; a slow subscription
            // must not eat the whole protocol budget (or hang the test).
            Pool.fetch(onlyUrls = when (methodId) {
                // Distinct sources (akma): Jumping = Radikal only,
                // Mami = Patterniha only; never same config both.
                "jump" -> listOf(
                    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt",
                    "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/top100.txt")
                "mami" -> listOf(
                    "https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt",
                    "https://cdn.jsdelivr.net/gh/patterniha/Free-Configs@main/configs.txt")
                else -> emptyList()
            }, timeoutMs = (when (opts.depth) {
                TestDepth.FAST -> 4_000L
                TestDepth.DEEP -> 8_000L
                null -> 20_000L
            }).let { cap ->
                if (opts.testMode) minOf(cap,
                    (opts.remainingMs() - 5_000L).coerceAtLeast(0L)) else cap
            }.toInt()).onFailure {
                LogStore.error("NET", it.message ?: "fetch failed") }
        }
        if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
        val remembered = Prefs.smartRouteBest(networkKey())
            .ifBlank { Prefs.str("mae_best_${networkKey()}", "") }
            .ifBlank { Prefs.str("mae_best_${coarseNetworkKey()}", "") }
        if (methodId in listOf("mae", "quick") &&
            remembered.isNotBlank() &&
            remembered != methodId && defFor(remembered).kind == Kind.AETHER &&
            remembered != "smart" && remembered != "aethon_config") {
            LogStore.net("حافظهٔ این شبکه: دفعهٔ قبل «${defFor(remembered).fa}» جواب داد؛ اول همان")
            VpnState.setActiveEngine(EngineId.AETHER.name)
            val r = Aether.start(this,
                catalogMethodOr(defFor(remembered).aetherId, "masque"),
                country, port, deadlineMs = aetherDeadline, cancelled = cancelled,
                scanOverride = opts.scanOverride)
            val maeProbeMs = if (opts.testMode) minOf(2_500L,
                (opts.remainingMs() - 4_000L).coerceAtLeast(0L)).toInt()
                else 10_000
            if (r.isSuccess && maeProbeMs > 0 &&
                NetTools.pingThroughSocks(port, timeoutMs = maeProbeMs) >= 0) return r
            LogStore.error("NET", "روش حافظه جواب نداد؛ حافظه پاک شد، تست بقیهٔ راه‌ها")
            // v6.13.72: don't stay stuck on remembered wg forever
            Prefs.setStr("smart_route_${networkKey()}_best", "")
            Prefs.setStr("mae_best_${networkKey()}", "")
            Prefs.setStr("mae_best_${coarseNetworkKey()}", "")
            Aether.stop()
            // Remembered method may be a Psiphon/Tor chain: its hop
            // port (+1) must be free too, nothing beyond that.
            if (!waitPortsFree(listOf(port, port + 1),
                    if (opts.testMode) minOf(2_000L, opts.remainingMs() / 4)
                        .coerceAtLeast(0L) else 5_000L)) return Result.failure(
                IllegalStateException("پورت آزاد نشد؛ دوباره اتصال را بزن."))
        }
        if (Pool.entries.isNotEmpty()) {
            val limit = when (opts.depth) {
                TestDepth.FAST -> 16
                TestDepth.DEEP -> 32
                null -> if (methodId == "scout")
                    Prefs.str("scout_limit", "120").toIntOrNull()
                        ?.coerceIn(20, 200) ?: 120 else 60
            }
            LogStore.net("تست واقعی ${minOf(Pool.entries.size, limit)} کانفیگ…")
            val tested = Pool.test(limit, timeoutMs = when (opts.depth) {
                TestDepth.FAST -> 1_500
                TestDepth.DEEP -> 2_500
                null -> 4_000
            }, overallMs = if (opts.testMode)
                (opts.remainingMs() - 6_000L).coerceAtLeast(0L)
                else Long.MAX_VALUE)
            val lastBest = Prefs.str("config_pool_best", "")
            var alive = tested.sortedBy { e ->
                // v6.12.0: with a chosen country, configs hinting
                // that country go first (fastest proven wins);
                // the hint never replaces exit proof below.
                val hintBonus = if (wantCountry != null &&
                    countryHintOf(e.parsed.name) == wantCountry)
                    100_000L else 0L
                e.pingMs - hintBonus -
                    if (e.parsed.link == lastBest) 150 else 0
            }
            if (methodId == "flux") {
                // v6.13.62 FLUX: race proven configs, keep 2 standby
                // paths named for the panel; IP version filter is on
                // the server address the config really dials.
                val ipv = Prefs.str("flux_ipver", "both")
                val filtered = alive.filter { e ->
                    val a = e.parsed.address
                    when (ipv) {
                        "6" -> a.contains(":")
                        "4" -> a.matches(Regex("^(\\d{1,3}\\.){3}\\d{1,3}$"))
                        else -> true
                    }
                }
                LogStore.net("FLUX: ${filtered.size} کانفیگ سالم با نسخهٔ IP انتخابی مسابقه دادند")
                if (filtered.isNotEmpty()) alive = filtered
                Prefs.setStr("flux_standby", filtered.drop(1).take(2)
                    .joinToString(" · ") {
                        Xray.safeName(it.parsed.name) + " " + it.pingMs + "ms"
                    }.ifBlank { "مسیر آماده‌ای پیدا نشد" })
            }
            if (methodId == "scout") {
                alive.take(5).forEachIndexed { i, e ->
                    val cc = countryHintOf(e.parsed.name)
                    LogStore.net("رتبه ${i + 1}: " +
                        (if (cc.isNotBlank()) cc else "—") +
                        " · ${e.pingMs}ms")
                }
            }
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            LogStore.net("کانفیگ سالم: ${alive.size}")
            // With a chosen country, try more entries and accept only a
            // proven exit in that country (checked again in verifyTraffic).
            val tries = when {
                wantCountry != null && !opts.testMode -> 14
                opts.depth == TestDepth.DEEP -> 3
                opts.testMode -> 2
                else -> 5
            }
            for (entry in alive.take(tries)) {
                if (opts.testMode && opts.remainingMs() < 6_000L) break
                LogStore.net("امتحان: ${Xray.safeName(entry.parsed.name)} (${entry.pingMs}ms)")
                VpnState.setActiveEngine(EngineId.XRAY.name)
                val r = Xray.start(this, entry.parsed, port, cancelled,
                    dnsOverride = dnsOverride, deadlineMs = coreDeadline)
                if (r.isSuccess) {
                    val probeMs = if (opts.testMode) minOf(2_500L,
                (opts.remainingMs() - 4_000L).coerceAtLeast(0L)).toInt()
                else 10_000
                    val ping = if (probeMs > 0) NetTools.pingThroughSocks(port, timeoutMs = probeMs) else -1L
                    val exitLoc = if (ping >= 0 && wantCountry != null)
                        NetTools.exitInfoFull(port, probeMs)?.loc
                        else null
                    val secondLoc = if (exitLoc == wantCountry)
                        NetTools.exitCountrySecond(port, probeMs)
                        else ""
                    val exitOk = ping >= 0 && (wantCountry == null ||
                        (exitLoc == wantCountry &&
                            (secondLoc.isBlank() ||
                                secondLoc == wantCountry)))
                    if (ping >= 0 && !exitOk) {
                        LogStore.error("NET",
                            "خروجی این کانفیگ کشور $wantCountry نیست؛ بعدی")
                        Xray.stop()
                        if (!waitPortsFree(listOf(port),
                                if (opts.testMode) minOf(2_500L,
                                    opts.remainingMs() / 4).coerceAtLeast(0L)
                                else 2_500L)) break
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
                    if (!waitPortsFree(listOf(port),
                    if (opts.testMode) minOf(2_000L, opts.remainingMs() / 4)
                        .coerceAtLeast(0L) else 5_000L)) break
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
        if (aetherDeadline <= 0) return Result.failure(IllegalStateException(
            "در سقف زمانی تست وقتی برای راه جایگزین نماند."))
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
            // Slow protocols (Tor family/DNSTT/I2P/Snowflake/Conjure):
            // akma log 2027-01-01 WebTunnel connected for real
            // (ping 2173ms, DNS 5869ms) and the old guard (probe
            // every 10s, 3.5s timeout, 2 failures) killed it 41s
            // later. Slow = probe every 20s, 20s timeout, and only
            // 6 consecutive failures (~3+ minutes sustained) count
            // as dead. Core death is still caught by watchCore.
            val slowId = VpnState.activeMethod.value
            val slowGuard = slowId.startsWith("tor") ||
                slowId in listOf("i2p", "dnstt", "snowflake") ||
                "snowflake" in slowId || "conjure" in slowId ||
                "dnstt" in slowId || "webtunnel" in slowId
            val guardDelayMs = if (slowGuard) 20_000L else 10_000L
            val guardTimeoutMs = if (slowGuard) 20_000 else 3_500
            val guardMaxFailures = if (slowGuard) 6 else 2
            while (gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                val interactive = try {
                    getSystemService(android.os.PowerManager::class.java)
                        .isInteractive
                } catch (_: Throwable) { true }
                delay(if (interactive) guardDelayMs
                    else guardDelayMs * 2)
                tick++
                if (gen != generation.get()) return@launch
                val ping = NetTools.pingThroughSocks(port,
                    timeoutMs = guardTimeoutMs)
                if (gen != generation.get()) return@launch
                VpnState.setPing(ping)
                if (ping > 0) {
                    val activeId = VpnState.activeMethod.value
                    if (activeId.isNotBlank()) {
                        Prefs.setLong("test_ping_$activeId", ping)
                        Prefs.setStr("test_result_$activeId",
                            "✅ وصل شد · پینگ ${ping}ms")
                    }
                }
                if (ping < 0) {
                    failures++
                    LogStore.error("NET", "نگهبان تونل: تست جواب نداد " +
                        "($failures از $guardMaxFailures" +
                        (if (slowGuard)
                            "؛ روش کند است، صبر نگهبان بیشتر است"
                            else "") + ")")
                    if (failures >= guardMaxFailures) {
                        scope.launch {
                            try {
                                lock.withLock {
                                    if (gen == generation.get() &&
                                        VpnState.state.value in
                                        listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                        deadTrafficLocked(gen,
                                            "ترافیک اتصال قطع شد؛ «متصل» کهنه نگه داشته نمی‌شود. دوباره اتصال را بزن.")
                                    }
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (t: Throwable) {
                                LogStore.error("NET",
                                    "قطع اتصال مرده خطا داد: ${t.message}")
                            }
                        }
                        return@launch
                    }
                } else failures = 0
                if (Prefs.bool("auto_ip_refresh", true) &&
                    tick % (if (slowGuard) 18 else 6) == 0) {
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
                // Exact session engines, ALL of them: a leftover
                // unrelated engine must not mask a dead session
                // core, and one dead chain leg is a dead session.
                val coreAlive = if (firewallActive) tun != null
                else if (urActive)
                    com.kurd.vpn.core.UrEngine.isAlive()
                else if (sessionEngineIds.isEmpty())
                    Engines.anyRunning()
                else Engines.all
                    .filter { it.id in sessionEngineIds }
                    .all { try { it.isRunning() }
                        catch (_: Throwable) { false } }
                val hevAlive = urActive || firewallActive || tun == null || try {
                    synchronized(hevLock) {
                        // Only while hevRunning: after a stop the flag
                        // is false and native hev is never touched.
                        hevRunning && TProxyService.TProxyIsRunning()
                    }
                } catch (_: Throwable) { false }
                if (!coreAlive || !hevAlive) {
                    val msg = if (!coreAlive) "هستهٔ اتصال قطع شد. دوباره اتصال را بزن."
                        else "پل تونل (hev) قطع شد. دوباره اتصال را بزن."
                    scope.launch {
                        try {
                            lock.withLock {
                                if (gen == generation.get() &&
                                    VpnState.state.value in
                                    listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                    deadTrafficLocked(gen, msg)
                                }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (t: Throwable) {
                            LogStore.error("VPN",
                                "قطع اتصال مرده خطا داد: ${t.message}")
                        }
                    }
                    return@launch
                }
                // Screen off: check every 10s (battery);
                // screen on: 5s. Core death still caught.
                val interactive = try {
                    getSystemService(
                        android.os.PowerManager::class.java)
                        .isInteractive
                } catch (_: Throwable) { true }
                delay(if (interactive) 5_000L else 10_000L)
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
    private suspend fun deadTrafficLocked(gen: Int, message: String) {
        if (Prefs.killSwitch && tun != null) {
            failClosedHold = true
            stopLoopsJoined(2_000L)
            stopHev()
            Engines.stopAll { gen == generation.get() }
            LogStore.error("VPN",
                "$message Kill switch روشن است: تونل مسدود ماند و ترافیک رد نمی‌شود " +
                    "تا خودت قطع کنی یا دوباره وصل شوی.")
            VpnState.set(ConnState.ERROR,
                "$message Kill switch: تونل مسدود است و اینترنت رد نمی‌شود؛ " +
                    "برای اینترنت مستقیم «قطع» را بزن یا دوباره وصل شو.")
            ensureForeground("Kill switch · تونل مسدود است")
            scheduleReconnect("اتصال قطع شد")
            return
        }
        if (Prefs.killSwitch) {
            LogStore.error("VPN", if (urActive)
                "Kill switch: تونل URnetwork دست SDK است و مثل hev " +
                    "مسدود نگه داشته نمی‌شود؛ وصل دوبارهٔ خودکار " +
                    "تلاش می‌کند."
            else "Kill switch روشن است ولی تونلی نیست (حالت پروکسی)؛ چیزی برای مسدودکردن نیست.")
        }
        failLocked(gen, message)
        scheduleReconnect("اتصال قطع شد")
    }

    /** v6.13.0 (akma): reconnect the same method after a drop or
     *  a Wi-Fi/mobile change, with a silent notice. Never after a
     *  manual disconnect, never during tests, max 3 tries. */
    private fun scheduleReconnect(reason: String) {
        val isJump = lastMethodId in listOf("jump", "mami") &&
            Prefs.bool("jump_hop", true)
        // Bridge Tor methods: one honest attempt. Auto-reconnect
        // repeated the whole DNSTT/meek run identically (akma
        // log 2027-01-01, ~5 min twice).
        if (lastMethodId in listOf("tor_webtunnel", "tor_obfs4",
                "tor_meek", "tor_dnstt", "tor_conjure",
                "tor_snowflake")) return
        if (manualStop || activeDepth != null ||
            lastMethodId.isBlank() ||
            (!isJump && reconnectAttempts >= 3)) return
        if (isJump) {
            val now = System.currentTimeMillis()
            if (now - jumpWindowStart > 600_000L) {
                jumpWindowStart = now; jumpHops = 0
            }
            if (jumpHops >= 10) {
                LogStore.error("NET",
                    "جامپینگ: 10 پرش در 10 دقیقه شد؛ برای باتری و حجم متوقف شد. خودت دوباره وصل شو.")
                return
            }
            jumpHops++
            // Never retry the dead public server from memory.
            Prefs.setStr("config_pool_best", "")
            LogStore.net("جامپینگ: سرور خراب شد؛ پرش $jumpHops به سرور بعدی…")
        }
        reconnectAttempts++
        val attempt = reconnectAttempts
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(
                "reconnect", "وصل دوباره",
                NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 1108,
                Intent(this, MainActivity::class.java)
                    .setData(android.net.Uri.parse(
                        "kurdvpn://open/reconnect"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE)
            nm.notify(7005, Notification.Builder(this, "reconnect")
                .setContentTitle("KURD VPN")
                .setContentText("$reason؛ خودش دوباره وصل می‌شود…")
                .setSmallIcon(R.drawable.ic_stat_k)
                .setContentIntent(open)
                .setOnlyAlertOnce(true).setAutoCancel(true).build())
        } catch (_: Throwable) { }
        LogStore.vpn("$reason؛ وصل دوبارهٔ خودکار " +
            "(تلاش $attempt از 3)…")
        reconnectJob?.cancel()
        val genAtSchedule = generation.get()
        reconnectJob = scope.launch {
            delay(if (isJump) 1_500L else 5_000L * attempt)
            // Manual stop / newer start during the wait wins.
            if (!manualStop && activeDepth == null &&
                genAtSchedule == generation.get() &&
                VpnState.state.value != ConnState.CONNECTED &&
                VpnState.state.value != ConnState.CONNECTING) {
                requestStart(lastMethodId, lastCountry, null)
            }
        }
    }

    private fun registerNetworkWatch() {
        if (networkCallback != null) return
        try {
            val cm = getSystemService(
                android.net.ConnectivityManager::class.java)
            fun transportOf(
                caps: android.net.NetworkCapabilities?): String =
                when {
                    caps == null -> ""
                    caps.hasTransport(android.net.NetworkCapabilities
                        .TRANSPORT_VPN) -> "vpn"
                    caps.hasTransport(android.net.NetworkCapabilities
                        .TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(android.net.NetworkCapabilities
                        .TRANSPORT_CELLULAR) -> "cell"
                    else -> "other"
                }
            lastTransport = transportOf(
                cm.getNetworkCapabilities(cm.activeNetwork))
            val cb = object :
                android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: android.net.Network,
                    caps: android.net.NetworkCapabilities,
                ) {
                    val t = transportOf(caps)
                    if (t.isBlank() || t == "vpn") return
                    val prev = lastTransport
                    lastTransport = t
                    if (prev.isNotBlank() && prev != "vpn" &&
                        prev != t && !manualStop &&
                        activeDepth == null &&
                        VpnState.state.value == ConnState.CONNECTED) {
                        val genAtChange = generation.get()
                        scope.launch {
                            delay(3_000)
                            // A stop (or a newer manual connect) in
                            // the 3s window wins: generation moved.
                            if (!manualStop &&
                                genAtChange == generation.get() &&
                                VpnState.state.value ==
                                ConnState.CONNECTED) {
                                LogStore.vpn(
                                    "اینترنت عوض شد؛ وصل دوبارهٔ خودکار…")
                                requestStart(lastMethodId,
                                    lastCountry, null)
                            }
                        }
                    }
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Throwable) { }
    }

    private fun unregisterNetworkWatch() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            getSystemService(
                android.net.ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) { }
    }

    /** Measured safe MTU: underlying link MTU minus tunnel overhead. */
    private fun effectiveMtu(game: Boolean): Int {
        // v6.13.44 (akma): per-protocol MTU (settings of each
        // protocol, mtu_<id>); blank/auto keeps the measured one.
        val perMethod = Prefs.str("mtu_$lastMethodId", "").trim()
            .toIntOrNull()?.takeIf { it in 1200..1500 }
        if (perMethod != null) {
            LogStore.vpn("MTU این پروتکل: $perMethod (تنظیم خودت)")
            return perMethod
        }
        val general = Prefs.str("mtu_general", "").trim()
            .toIntOrNull()?.takeIf { it in 1200..1500 }
        if (general != null) {
            LogStore.vpn("MTU تنظیمات عمومی: $general")
            return general
        }
        // v6.11.12: v2kurd/free MTU setting (only when the user
        // actually wrote it; the untouched 1500 default keeps auto).
        val scope = V2Settings.activeScope
        if (scope.isNotBlank() &&
            Prefs.all().containsKey(V2Settings.key(scope, "mtu"))) {
            val m = V2Settings.str(scope, "mtu", "").trim()
                .toIntOrNull()?.takeIf { it in 1200..1500 }
            if (m != null) return m
        }
        if (game && Prefs.bool("game_adaptive_mtu", true)) {
            // Adaptive game MTU: measured packet loss from the
            // lag test lowers MTU; no loss keeps the light 1280.
            val loss = Prefs.long("game_loss_pct", 0L)
            val mtu = when {
                loss > 20 -> 1200
                loss > 10 -> 1240
                else -> minOf(Prefs.mtu, 1280)
            }
            LogStore.vpn("MTU تطبیقی گیم: $mtu (گم‌شدن بسته $loss٪)")
            return mtu
        }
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
        ipv6Tun: Boolean = true,
    ): ParcelFileDescriptor? {
        // v6.11.12 IPv6 leak block: the IPv6 address + ::/0 route are
        // ALWAYS added to the TUN. When IPv6 tunnelling is off (AI
        // TCP-only chain, global switch, or v2 switch), hev gets no
        // ipv6 config and those packets drop inside the TUN instead
        // of leaking out of the physical interface. Apps fall back
        // to IPv4 (Happy Eyeballs); QUIC/UDP 443 rides hev udp:tcp.
        val scope = V2Settings.activeScope
        val ipv6 = ipv6Tun && Prefs.bool("ipv6_guard", true) && Prefs.bool("ipv6", true) &&
            (scope.isBlank() || V2Settings.bool(scope, "ipv6", true))
        if (!ipv6) LogStore.net(
            "IPv6 داخل تونل بسته است (نشت نمی‌کند؛ برنامه‌ها روی IPv4 می‌روند)")
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(effectiveMtu(game))
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .setBlocking(false)
        // v6.13.0 (akma): hotspot/USB sharing without root. With
        // the toggle on, the VPN declares its underlying networks
        // so Android 12+ tethering (which follows the system
        // default network) can route hotspot clients into this
        // tunnel once always-on VPN is set in system settings.
        // Honest limit: some phones still bypass; the Settings
        // guide tells him to check the IP on the other device
        // and fall back to LAN proxy share if it does not work.
        // setUnderlyingNetworks lives on VpnService, applied
        // right after establish() below.
        val hotspotUnderlying: Array<android.net.Network>? =
            if (Prefs.bool("hotspot_share", false)) {
                try {
                    val cm = getSystemService(
                        android.net.ConnectivityManager::class.java)
                    cm.allNetworks.filter { n ->
                        val caps = cm.getNetworkCapabilities(n)
                        caps != null && !caps.hasTransport(
                            android.net.NetworkCapabilities
                                .TRANSPORT_VPN) &&
                            caps.hasCapability(
                                android.net.NetworkCapabilities
                                    .NET_CAPABILITY_INTERNET)
                    }.toTypedArray().takeIf { it.isNotEmpty() }
                } catch (e: Exception) {
                    LogStore.error("VPN", "اشتراک هات‌اسپات روی " +
                        "این گوشی تنظیم نشد: ${e.message}")
                    null
                }
            } else null
        fun finishEstablish(): ParcelFileDescriptor? {
            val fd = try { builder.establish() }
                catch (e: Exception) {
                    LogStore.error("VPN",
                        "ساخت تونل خطا داد: ${e.message}")
                    null
                }
            if (fd != null && hotspotUnderlying != null) {
                try {
                    setUnderlyingNetworks(hotspotUnderlying)
                    LogStore.vpn("اشتراک هات‌اسپات روشن است؛ " +
                        "دستگاه‌های هات‌اسپات/USB باید از تونل " +
                        "رد شوند. روی دستگاه دیگر آی‌پی را چک کن.")
                } catch (e: Exception) {
                    LogStore.error("VPN", "اشتراک هات‌اسپات روی " +
                        "این گوشی تنظیم نشد: ${e.message}")
                }
            }
            return fd
        }
        // ONLY the chosen DNS server(s) on the TUN. The Cloudflare IPv6
        // DNS is added only for general methods — never for sanction/
        // changer/AI, where it would bypass the chosen resolver.
        for (dns in dnsServers) {
            try { builder.addDnsServer(dns) } catch (_: Exception) {}
        }
        try {
            builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 128)
            builder.addRoute("::", 0)
            if (ipv6 && allowIpv6Dns)
                builder.addDnsServer("2606:4700:4700::1111")
        } catch (e: Exception) {
            LogStore.error("VPN",
                "مسیر IPv6 تونل ساخته نشد: ${e.message}")
        }
        // v6.8.6 game (akma): only the game app through the tunnel,
        // everything else direct, for lower game ping.
        val gameOnlyPkg = if (game && Prefs.bool("game_only_app", false))
            Prefs.str("game_app_pkg", "").trim() else ""
        if (gameOnlyPkg.isNotBlank()) {
            try {
                builder.addAllowedApplication(gameOnlyPkg)
                LogStore.vpn("گیم: فقط $gameOnlyPkg از تونل رد می‌شود")
            } catch (_: PackageManager.NameNotFoundException) {
                LogStore.error("VPN",
                    "گیم: برنامهٔ بازی پیدا نشد ($gameOnlyPkg)؛ همه از تونل می‌روند")
                try { builder.addDisallowedApplication(packageName) }
                catch (_: Exception) {}
            }
            return finishEstablish()
        }
        val splitOn = Prefs.bool("split_enabled", false)
        val splitMode = Prefs.str("split_mode", "exclude")
        if (splitOn && splitMode == "only" &&
            Prefs.strSet("split_bypass").isEmpty()) {
            LogStore.error("VPN", "اسپلیت «فقط انتخابی» بدون " +
                "برنامهٔ انتخاب‌شده؛ تونل ساخته نشد.")
            return null
        }
        if (splitOn && splitMode == "only" && Prefs.strSet("split_bypass").isNotEmpty()) {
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
        return finishEstablish()
    }

    private fun writeHevConfig(port: Int, game: Boolean, udpTcp: Boolean,
        ipv6Tun: Boolean = true): File {
        val scope = V2Settings.activeScope
        val hevTimeouts = if (scope.isNotBlank())
            V2Settings.str(scope, "hev_timeout", "300,60")
                .split(",").map { it.trim().toIntOrNull() }
            else emptyList()
        val tcpTimeout = if (game) 60
            else hevTimeouts.getOrNull(0)?.coerceIn(10, 3600) ?: 300
        val udpTimeout = hevTimeouts.getOrNull(1)?.coerceIn(10, 3600) ?: 60
        val hevLog = if (scope.isNotBlank())
            V2Settings.str(scope, "hev_log", "warn")
                .takeIf { it in listOf("warn", "info", "debug", "error") }
                ?: "warn"
            else "warn"
        // No ipv6 line when blocked: hev drops IPv6 packets that the
        // TUN route captured (see establishTun), nothing leaks.
        val ipv6 = ipv6Tun && Prefs.bool("ipv6_guard", true) && Prefs.bool("ipv6", true) &&
            (scope.isBlank() || V2Settings.bool(scope, "ipv6", true))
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
            appendLine("  udp-read-write-timeout: ${udpTimeout}000")
            appendLine("  log-level: $hevLog")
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
            var sinceWrite = 0
            var lastAt = 0L
            var loggedSource = ""
            var backoffMs = 1_000L
            val window = ArrayDeque<Pair<Long, Long>>()
            // Two real counters are read every tick: hev TUN bytes
            // (exact tunnel traffic) and this UID's TrafficStats
            // (core processes share the UID, so their sockets are
            // the tunnel traffic). Whichever actually moves wins:
            // hev stats returning zeros forever was the permanent
            // «download/upload 0» bug on every protocol, because the
            // old code only fell back when hev returned null.
            var idleTicks = 0
            var lastHevDown = -1L
            var lastHevUp = -1L
            var lastUidDown = -1L
            var lastUidUp = -1L

            fun readHev(): Pair<Long, Long>? {
                if (tun == null) return null
                val stats = try {
                    synchronized(hevLock) {
                        if (hevRunning) TProxyService.TProxyGetStats()
                        else null
                    }
                } catch (_: Throwable) { null }
                if (stats == null || stats.size < 4) return null
                // [txPackets, txBytes, rxPackets, rxBytes]
                return stats[3] to stats[1]
            }

            fun readUid(): Pair<Long, Long>? {
                val rx = TrafficStats.getUidRxBytes(Process.myUid())
                val tx = TrafficStats.getUidTxBytes(Process.myUid())
                if (rx < 0 || tx < 0) return null
                return rx to tx
            }

            fun alive(): Boolean = gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)

            // Baseline immediately so the first sample already has speed.
            try {
                readHev()?.let { lastHevDown = it.first; lastHevUp = it.second }
                readUid()?.let { lastUidDown = it.first; lastUidUp = it.second }
                lastAt = System.currentTimeMillis()
            } catch (_: Throwable) { /* loop below retries */ }

            while (alive()) {
                try {
                    // Idle battery (2027-01-02): no traffic for
                    // ~30s -> sample every 5s instead of 1s.
                    // Tunnel is never touched; first new traffic
                    // is seen within 5s and sampling speeds up.
                    delay(if (idleTicks >= 30) 5_000L else 1_000L)
                    if (!alive()) break
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastAt).coerceAtLeast(1)
                    val hev = readHev()
                    val uid = readUid()
                    var hevDownDelta = 0L
                    var hevUpDelta = 0L
                    if (hev != null) {
                        if (lastHevDown >= 0) {
                            hevDownDelta = (hev.first - lastHevDown).coerceAtLeast(0)
                            hevUpDelta = (hev.second - lastHevUp).coerceAtLeast(0)
                        }
                        lastHevDown = hev.first; lastHevUp = hev.second
                    }
                    var uidDownDelta = 0L
                    var uidUpDelta = 0L
                    if (uid != null) {
                        if (lastUidDown >= 0) {
                            uidDownDelta = (uid.first - lastUidDown).coerceAtLeast(0)
                            uidUpDelta = (uid.second - lastUidUp).coerceAtLeast(0)
                        }
                        lastUidDown = uid.first; lastUidUp = uid.second
                    }
                    if (hev == null && uid == null) continue
                    // Prefer exact TUN bytes; if hev is silent while
                    // the UID counter moves, the UID delta is the
                    // real traffic (never show a fake permanent 0).
                    val useHev = hevDownDelta > 0 || hevUpDelta > 0 ||
                        (uidDownDelta == 0L && uidUpDelta == 0L && hev != null)
                    val downDelta = if (useHev) hevDownDelta else uidDownDelta
                    val upDelta = if (useHev) hevUpDelta else uidUpDelta
                    val src = if (useHev) "hev" else "uid"
                    if ((downDelta > 0 || upDelta > 0) && src != loggedSource) {
                        loggedSource = src
                        LogStore.vpn("آمار ترافیک واقعی از " +
                            if (useHev) "پل تونل" else "آمار خود برنامه (پل تونل صفر می‌داد)")
                    }
                    lastAt = now
                    idleTicks = if (downDelta > 0 || upDelta > 0)
                        0 else idleTicks + 1
                    sessionDown += downDelta
                    sessionUp += upDelta
                    if (!alive()) break
                    VpnState.setSessionTotals(sessionDown, sessionUp)
                    window.addLast(
                        downDelta * 1000 / elapsed to upDelta * 1000 / elapsed)
                    while (window.size > 4) window.removeFirst()
                    val avgDown = window.sumOf { it.first } / window.size
                    val avgUp = window.sumOf { it.second } / window.size
                    VpnState.setSpeed(avgDown, avgUp)
                    if (++sinceWrite >= 30) sinceWrite = 0
                    val showSpeed = Prefs.speedNotification &&
                        (V2Settings.activeScope.isBlank() ||
                            V2Settings.bool(V2Settings.activeScope,
                                "ui_speed", true))
                    if (showSpeed && sinceWrite % 2 == 0) {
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

    /**
     * Ports THIS method actually binds (v6.2): the main SOCKS port,
     * plus only the chain/hop ports its mechanism really uses —
     * Psiphon/Tor chain hop (+1, both chains +2), reverse-Tor hop,
     * manual-Aether exit hop (+3), pool/AUTO Psiphon fallback (+1).
     * Checking +1..+3 for every method failed connects on ports the
     * method never touches.
     */
    /**
     * Firefox entry/bootstrap allocation (v6.13.61): blocks
     * of two (carrier SOCKS + its chain hop) searched upward
     * from port+14, distinct from {port, 10810, 10820} and
     * from each other, and actually free right now. Stored
     * in [opts] so neededPorts/startFirefox agree.
     */
    private fun firefoxPorts(port: Int, opts: Opts): Pair<Int, Int> {
        if (opts.firefoxEntryPort > 0 &&
            opts.firefoxBootstrapPort > 0)
            return opts.firefoxEntryPort to
                opts.firefoxBootstrapPort
        val reserved = setOf(port, 10810, 10820)
        fun free(p: Int): Boolean = try {
            ServerSocket().use {
                it.bind(InetSocketAddress("127.0.0.1", p)) }
            true
        } catch (_: Exception) { false }
        fun blockOk(p: Int, taken: Set<Int>): Boolean =
            p in 1024..65534 && p !in reserved &&
                p + 1 !in reserved && p !in taken &&
                p + 1 !in taken && free(p) && free(p + 1)
        var entry = -1
        var bootstrap = -1
        var cand = port + 14
        while (cand <= 65534 && (entry < 0 || bootstrap < 0)) {
            if (entry < 0) {
                if (blockOk(cand, emptySet())) entry = cand
            } else if (blockOk(cand, setOf(entry, entry + 1))) {
                bootstrap = cand
            }
            cand++
        }
        if (entry < 0) entry = port + 14
        if (bootstrap < 0) bootstrap = entry + 2
        opts.firefoxEntryPort = entry
        opts.firefoxBootstrapPort = bootstrap
        LogStore.net("فایرفاکس: پورت ورود $entry و بوت‌استرپ " +
            "$bootstrap (جدا از داشبورد 10820 و SOCKS 10810)")
        return entry to bootstrap
    }

    private fun neededPorts(def: MethodDef, opts: Opts, port: Int): List<Int> {
        if (Engines.genericFor(def) != null || def.id == "clean_ip") {
            return listOf(port)
        }
        if (def.id == "wayout") return listOf(port, port + 10, port + 11)
        // Opera/VeePN chained entry SOCKS on port+10.
        if (def.id == "psiphon_beast")
            return listOf(port, port + 20, port + 40, port + 60,
                port + 80, port + 100)
        if (def.id in listOf("opera", "veepn", "warp_country"))
            return listOf(port, port + 10)
        // Firefox: allocated entry/bootstrap pairs (see
        // firefoxPorts) plus fixed dashboard 10820 / SOCKS
        // 10810. Old entry=port+10/bootstrap=port+12 hit
        // 10820 exactly at the default port 10808.
        if (def.id == "firefox") {
            val (entry, bootstrap) = firefoxPorts(port, opts)
            return listOf(port, entry, entry + 1, bootstrap,
                bootstrap + 1, 10810, 10820).distinct()
        }
        // Classic tor + WARP carrier upstream SOCKS on port+7.
        // Tor alone needs it too: the recovery attempt rides the
        // carrier, so +7 must be free before attempt 1 starts.
        if (def.id in listOf("tor_webtunnel", "tor_dnstt",
                "tor_obfs4", "tor_meek", "tor_conjure") ||
            (opts.torCountry.isNotBlank() &&
            def.id in listOf("tor", "tor_wg", "tor_masque",
                "aethon_config", "aether_manual")))
            return listOf(port, port + 7, port + 11)
        if (opts.torCountry.isNotBlank())
            return listOf(port, port + 11)
        return when (def.kind) {
            Kind.POOL, Kind.AUTO -> listOf(port, port + 1)
            Kind.AETHER, Kind.AI, Kind.GAME -> {
                val ports = linkedSetOf(port)
                var next = port + 1
                var mainTaken = false
                val psiMode = when {
                    def.id == "aether_manual" ->
                        manualChainMode("aether_manual_psiphon")
                    opts.psiphonMode != null -> opts.psiphonMode
                    opts.isPsiphon -> "chain"
                    else -> "off"
                }
                val torMode = when {
                    def.id == "aether_manual" ->
                        manualChainMode("aether_manual_tor")
                    opts.torMode != null -> opts.torMode
                    opts.isTor -> "chain"
                    else -> "off"
                }
                // Mirror Aether.buildArgs: chain exit takes the main
                // port and the WARP hop the next; ONLY modes bind
                // only the core --bind on main (no psiphon/tor bind
                // flag is sent), so no extra port is needed.
                if (psiMode == "chain") mainTaken = true
                if (torMode == "chain") {
                    if (mainTaken) ports += next++ else mainTaken = true
                }
                if (mainTaken) ports += next++ // WARP hop
                if (torMode == "reverse") ports += next++
                // Manual exit hop (+3) only when a hop field is
                // really set; empty fields = no needless Xray hop.
                if ((def.id == "aether_manual" ||
                        Prefs.bool("aether_manual_once", false)) &&
                    listOf("aether_exit_node", "aether_final_mask",
                        "aether_dial_mode", "aether_tcp_user_timeout",
                        "aether_target_strategy").any {
                        Prefs.str(it, "").isNotBlank() })
                    ports += port + 3
                ports.toList()
            }
            else -> listOf(port)
        }
    }

    private fun manualChainMode(key: String): String {
        val mode = Prefs.str("${key}_mode", "")
        if (mode in listOf("off", "chain", "reverse", "only")) return mode
        return if (Prefs.bool(key, false)) "chain" else "off"
    }

    /**
     * Orphan cores of this app are reaped first (same uid, our lib
     * names — see CoreProcesses.killOrphans), then only [ports] (the
     * ones this method binds) must be free.
     */
    private suspend fun waitPortsFree(
        ports: List<Int>, timeoutMs: Long = 5_000L,
    ): Boolean {
        try { CoreProcesses.killOrphans() } catch (_: Throwable) {}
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
                LogStore.error("VPN", "پورت‌های $busy بعد از ${com.kurd.vpn.core.fmtMinSec(timeoutMs / 1000)} هنوز آزاد نشده‌اند " +
                    "(کمکی یتیم اجرای قبلی؟).")
                return false
            }
            delay(minOf(250L,
                (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
        }
    }

    /** Stop hev exactly once: flag cleared inside the lock BEFORE the
     *  native Stop, and Stop is called only if it was running. */
    private fun stopHev() {
        synchronized(hevLock) {
            if (!hevRunning) return
            hevRunning = false
            if (TProxyService.loaded) {
                try {
                    val ok = TProxyService.TProxyStopService()
                    if (!ok) {
                        // Old native instance may still be alive:
                        // never start hev again in this process.
                        hevBroken = true
                        LogStore.error("VPN",
                            "پل تونل (hev) هنگام توقف false برگرداند؛ " +
                                "تا بستن کامل برنامه دوباره شروع نمی‌شود.")
                    }
                } catch (t: Throwable) {
                    hevBroken = true
                    LogStore.error("VPN", "توقف پل تونل خطا داد: ${t.message}")
                }
            }
        }
    }

    /** Cancel stats/ping/watch and JOIN them (bounded) so no loop can
     *  touch hev/TUN/state after cleanup proceeds. A loop stuck in a
     *  blocking probe is bounded by its socket timeout and by the
     *  hevRunning flag; the join itself never exceeds [timeoutMs]. */
    private suspend fun stopLoopsJoined(timeoutMs: Long) {
        val jobs = listOfNotNull(statsJob, pingJob, watchJob)
        statsJob = null; pingJob = null; watchJob = null
        jobs.forEach { it.cancel() }
        if (jobs.isNotEmpty() && timeoutMs > 0) {
            withTimeoutOrNull(timeoutMs) { jobs.joinAll() }
        }
    }

    private suspend fun cleanupLocked(joinTimeoutMs: Long = 2_000L) {
        failClosedHold = false
        // Join loops BEFORE stopping hev and closing the TUN (v6.2).
        stopLoopsJoined(joinTimeoutMs)
        stopHev()
        Engines.stopAll()
        // URnetwork: closing the IoLoop closes its TUN fd in Go.
        urActive = false; firewallActive = false
        try { com.kurd.vpn.core.UrEngine.stop() } catch (_: Throwable) {}
        closeTun()
    }

    /** Early honest failure that never disturbs a kill-switch hold. */
    private suspend fun failEarlyLocked(gen: Int, message: String) {
        if (failClosedHold && tun != null) {
            LogStore.error("VPN", message)
            VpnState.set(ConnState.ERROR,
                "$message تونل kill switch همچنان مسدود است؛ برای اینترنت مستقیم «قطع» را بزن.")
            ensureForeground("Kill switch · تونل مسدود است")
            return
        }
        failLocked(gen, message)
    }

    private suspend fun failLocked(
        gen: Int, message: String, joinTimeoutMs: Long = 2_000L,
    ) {
        cleanupLocked(joinTimeoutMs)
        LogStore.error("VPN", message)
        // v6.13.13 (akma): the protocol's own log states the
        // problem plainly (علت + راه حل from its log patterns);
        // Settings log only names it «فلان پروتکل وصل نشد».
        try {
            val own = LogStore.dump(method = LogStore.currentMethod)
            com.kurd.vpn.core.Diagnose.lines(own,
                activeMethodFa.ifBlank { "این پروتکل" })
                .forEach { LogStore.error("VPN", it) }
        } catch (_: Throwable) {}
        LogStore.flush()
        // Stale generation (a newer start/stop already queued, the norm
        // during test-all): clean up our own core but never overwrite
        // the new attempt's state or drop its foreground notification.
        if (gen != generation.get()) return
        LogStore.summary(activeMethodFa.ifBlank { "پروتکل" }, false)
        VpnState.set(ConnState.ERROR, message)
        stopForegroundBounded(gen)
    }

    private suspend fun doStop(gen: Int, wasLiveIn: Boolean = false) {
        val wasHold = failClosedHold
        val wasLive = wasLiveIn || wasHold
        cleanupLocked(joinTimeoutMs = 700L)
        // Vibration only when the VPN really turns off (manual), never
        // for the stop between two test protocols.
        if (wasLive && activeDepth == null) vibrateOnce()
        VpnState.set(ConnState.IDLE, "")
        LogStore.vpn(if (wasHold)
            "قطع دستی: kill switch آزاد شد و اینترنت مستقیم برگشت."
        else "قطع شد")
        LogStore.flush()
        stopForegroundBounded(gen)
    }

    /**
     * Foreground/self stop, bounded so it can never kill the next
     * start (v6.2): during test-all (activeDepth != null) the service
     * stays alive and foreground between protocols — no stopSelf, no
     * stopForeground — and an idle timer releases it only if no new
     * start arrives; a manual stop/failure uses stopSelf(lastStartId)
     * so a newer start already delivered is never stopped.
     */
    private fun stopForegroundBounded(gen: Int) {
        if (gen != generation.get()) return
        if (pausedByNotif) {
            ensureForeground("مکث کرده · برای ادامه «شروع» را بزن")
            return
        }
        if (activeDepth != null) {
            ensureForeground("KURD VPN · آمادهٔ تست بعدی")
            scheduleIdleStop(gen)
            return
        }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        stopSelf(lastStartId)
    }

    private fun scheduleIdleStop(gen: Int) {
        scope.launch {
          try {
            delay(20_000)
            lock.withLock {
                // Never idle-stop while the test is paused from the
                // notification: that removed the «ادامه تست» button
                // after 20s and left the test loop paused forever.
                if (gen == generation.get() && activeDepth != null &&
                    !testPausedNotif &&
                    !com.kurd.vpn.UiTaskController.testPaused &&
                    VpnState.state.value in
                    listOf(ConnState.IDLE, ConnState.ERROR)) {
                    activeDepth = null
                    testPausedNotif = false
                    com.kurd.vpn.UiTaskController.pauseTest(false)
                    try { stopForeground(STOP_FOREGROUND_REMOVE) }
                    catch (_: Throwable) {}
                    stopSelf(lastStartId)
                }
            }
          } catch (e: CancellationException) { throw e }
          catch (t: Throwable) {
              LogStore.error("VPN", "توقف خودکار سرویس خطا داد: ${t.message}")
          }
        }
    }

    private fun closeTun() {
        val fd = tun
        tun = null
        if (fd == null) return
        if (synchronized(hevLock) { hevBroken }) {
            // Native hev may still hold this fd; closing it could let
            // the fd number be reused under native threads. Leak it
            // until the process dies instead.
            leakedTun = fd
            LogStore.error("VPN",
                "تونل برای امنیت بسته نشد (پل تونل درست نایستاد)؛ " +
                    "برنامه را کامل ببند و دوباره باز کن.")
            return
        }
        try { fd.close() } catch (_: Exception) {}
    }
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
            unregisterNetworkWatch()
            generation.incrementAndGet()
            statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
            // Flag-guarded single stop; loops that outlive the cancel
            // see hevRunning=false and never touch native hev.
            stopHev()
            urActive = false; firewallActive = false
            try { com.kurd.vpn.core.UrEngine.stop() } catch (_: Throwable) {}
            Engines.stopAll(); closeTun(); scope.cancel()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    /**
     * Go foreground, with fallbacks (v6.2.2): rich notification typed,
     * rich untyped, minimal typed, minimal untyped. Every failure is
     * logged with its exact exception so the next crash log names it.
     * Returns true when startForeground actually succeeded.
     */
    private fun ensureForeground(text: String): Boolean {
        val candidates = mutableListOf<Pair<String, () -> Notification>>()
        candidates += "rich" to { buildNotification(text) }
        candidates += "minimal" to { minimalNotification(text) }
        for ((name, build) in candidates) {
            val notif = try { build() } catch (e: Throwable) {
                LogStore.error("VPN", "ساخت اعلان $name خطا داد: " +
                    "${e.javaClass.simpleName}: ${e.message}")
                continue
            }
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    startForeground(NOTIF_ID, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    return true
                } catch (e: Throwable) {
                    LogStore.error("VPN", "startForeground($name,typed) " +
                        "خطا داد: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            try {
                startForeground(NOTIF_ID, notif)
                return true
            } catch (e: Throwable) {
                LogStore.error("VPN", "startForeground($name) خطا داد: " +
                    "${e.javaClass.simpleName}: ${e.message}")
            }
        }
        try { LogStore.flush() } catch (_: Throwable) {}
        return false
    }

    /** Smallest possible notification: channel + title + icon only. */
    private fun minimalNotification(text: String): Notification {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(NotificationChannel(
                CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        } catch (_: Throwable) {}
        val icon = try { R.drawable.ic_stat_k }
            catch (_: Throwable) { android.R.drawable.ic_dialog_info }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(icon).setOngoing(true).build()
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        // Unique request code AND unique data URI per action, so no
        // two notification buttons can ever collapse into one
        // PendingIntent (identity ignores extras). Codes 1100-1107
        // are this service's; see Updater 7003/7007/7010/7011,
        // Widget 7101, BatchExtras 7102/7401.
        val open = PendingIntent.getActivity(this, 1100,
            Intent(this, MainActivity::class.java)
                .setData(android.net.Uri.parse("kurdvpn://open/vpn"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun svc(code: Int, act: String) = PendingIntent.getService(this, code,
            Intent(this, KurdVpnService::class.java).setAction(act)
                .setData(android.net.Uri.parse("kurdvpn://action/$act")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_k)
            .setContentIntent(open).setOngoing(true)
        if (activeDepth != null) {
            // One state, one honest button set: paused shows
            // «ادامه تست», running shows «مکث تست», and «قطع تست»
            // is always there so the test can really be stopped
            // from the notification (it could not before).
            if (testPausedNotif) {
                b.addAction(android.R.drawable.ic_media_play, "ادامه تست",
                    svc(1106, ACTION_TEST_RESUME))
            } else {
                b.addAction(android.R.drawable.ic_media_pause, "مکث تست",
                    svc(1105, ACTION_TEST_PAUSE))
            }
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                "قطع تست", svc(1107, ACTION_TEST_STOP))
        } else if (pausedByNotif) {
            b.addAction(android.R.drawable.ic_media_play, "شروع",
                svc(1103, ACTION_RESUME))
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع",
                svc(1101, ACTION_STOP))
        } else {
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع",
                svc(1101, ACTION_STOP))
            b.addAction(android.R.drawable.ic_menu_rotate, "رفرش",
                svc(1104, ACTION_REFRESH))
            b.addAction(android.R.drawable.ic_media_pause, "مکث",
                svc(1102, ACTION_PAUSE))
        }
        return b.build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val ACTION_PAUSE = "com.kurd.vpn.PAUSE"
        const val ACTION_RESUME = "com.kurd.vpn.RESUME"
        const val ACTION_REFRESH = "com.kurd.vpn.REFRESH"
        const val ACTION_TEST_PAUSE = "com.kurd.vpn.TEST_PAUSE"
        const val ACTION_TEST_RESUME = "com.kurd.vpn.TEST_RESUME"
        const val ACTION_TEST_STOP = "com.kurd.vpn.TEST_STOP"
        const val EXTRA_METHOD = "method"
        const val EXTRA_COUNTRY = "country"
        const val EXTRA_TEST_MODE = "test_mode"
        /** "fast" (15s/protocol) or "deep" (30s/protocol) test depth. */
        const val EXTRA_TEST_DEPTH = "test_depth"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
    }
}
