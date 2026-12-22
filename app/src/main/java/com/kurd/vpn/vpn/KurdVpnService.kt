package com.kurd.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.kurd.vpn.MainActivity
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.EngineId
import com.kurd.vpn.core.Engines
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Xray
import hev.htproxy.TProxyService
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
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real tunnel for every method kind:
 *  - aether / xray core -> local SOCKS5 -> hev tun2socks -> TUN (full tunnel)
 *  - anti-sanction DNS  -> Xray freedom outbound + full TUN whose DNS is the
 *    anti-sanction server: only DNS changes, traffic itself goes direct
 *    (v2 routed only the DNS server into a TUN with no reader, which killed
 *    the internet; that black hole is gone)
 *
 * v3 connection fixes:
 *  - hev JNI is the official static/Boolean contract; start result and
 *    TProxyIsRunning are checked, load errors are logged, never swallowed
 *  - start/stop are serialized with a Mutex; cores stop synchronously and
 *    the local port must be free before a new core starts; the previous
 *    tunnel is closed at the start of every start; a queued stop can never
 *    kill a newer connection (generation guard)
 *  - CONNECTED is set only after proof: core SOCKS ready + hev running +
 *    a real traffic test through the SOCKS. Every stage is logged in
 *    simple Persian. No fake "connected".
 */
class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var pingJob: Job? = null
    private var watchJob: Job? = null
    private val generation = AtomicInteger(0)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        when (intent?.action) {
            ACTION_STOP -> requestStop()
            ACTION_START -> {
                val methodId = intent.getStringExtra(EXTRA_METHOD) ?: Prefs.selectedMethod
                val country = intent.getStringExtra(EXTRA_COUNTRY) ?: Prefs.country
                requestStart(methodId, country)
            }
            else -> { /* system restart with null intent: stay down, user decides */ }
        }
        return START_NOT_STICKY
    }

    private fun requestStart(methodId: String, country: String) {
        val gen = generation.incrementAndGet()
        val def = Methods.byId(methodId)
        if (def.kind != Kind.INFO && def.kind != Kind.TOOL) {
            VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
            VpnState.setActiveMethod(methodId)
        }
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                doStart(gen, methodId, country)
            }
        }
    }

    private fun requestStop() {
        val gen = generation.incrementAndGet()
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                doStop(gen)
            }
        }
    }

    private suspend fun doStart(gen: Int, methodId: String, country: String) {
        val def = Methods.byId(methodId)
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            cleanupLocked()
            LogStore.error("VPN", def.descFa)
            VpnState.set(ConnState.ERROR, def.descFa)
            stopForeground(STOP_FOREGROUND_REMOVE)
            maybeStopSelf(gen)
            return
        }
        VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
        VpnState.setActiveMethod(methodId)
        Prefs.setSelectedMethod(methodId)
        val port = Prefs.localPort
        LogStore.vpn("شروع اتصال: ${def.fa}" +
            (if (def.id == "psiphon" && country.isNotBlank()) " کشور=$country" else "") +
            " پورت=$port")
        // Close the previous tunnel/core before anything new starts.
        cleanupLocked()
        if (!startForegroundCompat(buildNotification("در حال اتصال · ${def.fa}"))) {
            failLocked(gen, "اعلان اتصال شروع نشد؛ اتصال انجام نشد. لاگ را ببین.")
            return
        }
        if (!waitPortFree(port)) {
            failLocked(gen, "پورت $port آزاد نشد؛ یک برنامهٔ دیگر یا اتصال قبلی آن را گرفته است.")
            return
        }
        LogStore.vpn("مرحله ۱: شروع هسته…")
        val core = startCore(def.id, def.kind, country, port, gen)
        if (gen != generation.get()) { cleanupLocked(); return }
        if (core.isFailure) {
            failLocked(gen, core.exceptionOrNull()?.message ?: "هسته خطا داد")
            return
        }
        LogStore.vpn("مرحله ۲: SOCKS آماده شد")
        val dnsServer = Prefs.str("dns_sanction_server", "178.22.122.100")
        if (Prefs.proxyOnly) {
            LogStore.vpn("حالت پروکسی: تونل دستگاه ساخته نمی‌شود")
            val ping = verifyTraffic(port, gen)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (ping < 0) {
                failLocked(gen, "ترافیک از پروکسی رد نشد؛ اتصال واقعی برقرار نشد. لاگ را ببین.")
                return
            }
            connectedLocked(gen, def.id, port,
                if (def.kind == Kind.DNS) "DNS تحریم · $dnsServer (فقط DNS عوض می‌شود)"
                else "حالت پروکسی · 127.0.0.1:$port",
                "پروکسی فعال · پورت $port", ping)
            return
        }
        if (!TProxyService.loaded) {
            LogStore.error("VPN", "پل تونل (hev) لود نشد: ${TProxyService.loadError}")
            failLocked(gen, "پل تونل (hev) داخل برنامه لود نشد؛ فقط حالت پروکسی کار می‌کند. علت در لاگ است.")
            return
        }
        LogStore.vpn("مرحله ۳: ساخت تونل…")
        val game = def.kind == Kind.GAME
        val fd = establishTun(game, if (def.kind == Kind.DNS) dnsServer else "")
        if (gen != generation.get()) { fd?.close(); cleanupLocked(); return }
        if (fd == null) {
            failLocked(gen, "ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)")
            return
        }
        tun = fd
        val conf = writeHevConfig(port, game)
        val started = try {
            TProxyService.TProxyStartService(conf.absolutePath, fd.fd)
        } catch (t: Throwable) {
            LogStore.error("VPN", "شروع پل تونل (hev) خطا داد: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
        var running = false
        if (started) {
            for (i in 0 until 15) {
                running = try { TProxyService.TProxyIsRunning() } catch (_: Throwable) { false }
                if (running) break
                delay(200)
            }
        }
        if (!started || !running) {
            LogStore.error("VPN",
                "پل تونل (hev) روشن نشد: start=$started running=$running")
            failLocked(gen, "پل تونل شروع نشد؛ اتصال برقرار نشد. علت در لاگ است.")
            return
        }
        LogStore.vpn("پل تونل روشن شد")
        val ping = verifyTraffic(port, gen)
        if (gen != generation.get()) { cleanupLocked(); return }
        if (ping < 0) {
            failLocked(gen, "ترافیک از تونل رد نشد؛ اتصال واقعی برقرار نشد. لاگ را ببین.")
            return
        }
        connectedLocked(gen, def.id, port,
            if (def.kind == Kind.DNS) "DNS تحریم · $dnsServer (فقط DNS عوض می‌شود)"
            else def.fa,
            "متصل · ${def.fa}", ping)
    }

    /** Proof before CONNECTED: real HTTPS through the core SOCKS. */
    private suspend fun verifyTraffic(port: Int, gen: Int): Long {
        LogStore.vpn("مرحله ۴: تست ترافیک از داخل اتصال…")
        repeat(3) { attempt ->
            if (gen != generation.get()) return -1
            val ping = NetTools.pingThroughSocks(port)
            if (ping >= 0) {
                VpnState.setPing(ping)
                LogStore.net("تست ترافیک موفق شد · پینگ $ping ms")
                return ping
            }
            LogStore.error("NET", "تست ترافیک جواب نداد (تلاش ${attempt + 1} از ۳)")
            if (attempt < 2) delay(2000)
        }
        return -1
    }

    private fun connectedLocked(
        gen: Int, methodId: String, port: Int,
        detail: String, notif: String, ping: Long,
    ) {
        VpnState.set(ConnState.CONNECTED, detail)
        VpnState.setPing(ping)
        Prefs.setStr("mae_best_${networkKey()}", methodId)
        startForegroundCompat(buildNotification(notif))
        LogStore.vpn("نتیجه: وصل شد ✅ پینگ $ping ms")
        if (tun != null) startStats()
        startPingLoop(port, gen)
        watchCore(gen)
    }

    private fun networkKey(): String =
        try {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val net = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(net)
            when {
                caps == null -> "none"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                else -> "other"
            }
        } catch (_: Exception) { "other" }

    private suspend fun startCore(
        methodId: String, kind: Kind, country: String, port: Int, gen: Int,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        return when (kind) {
            Kind.AETHER -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val def = Methods.byId(methodId)
                // One-shot manual PattNG config from the Aether screen.
                val manualOnce = Prefs.bool("aether_manual_once", false)
                if (manualOnce) {
                    Prefs.setBool("aether_manual_once", false)
                    LogStore.vpn("کانفیگ دستی Aether استفاده می‌شود")
                }
                Aether.start(this,
                    if (manualOnce) Aether.manualMethod()
                    else Catalog.method(def.aetherId),
                    country, port, cancelled = cancelled)
            }
            // AI: Psiphon with US region when chosen (default); other routes
            // get no forced exit country — WARP country is not ours to pick.
            Kind.AI -> { VpnState.setActiveEngine(EngineId.AETHER.name); Aether.start(
                this, Catalog.method(Prefs.str("ai_method", "psiphon_gool")),
                "US", port, aiMode = true, cancelled = cancelled) }
            Kind.GAME -> { VpnState.setActiveEngine(EngineId.AETHER.name); Aether.start(
                this, Catalog.method(Prefs.str("game_method", "wg")),
                "", port, gameMode = true, cancelled = cancelled) }
            // Anti-sanction DNS: full tunnel + freedom exit + sanction DNS.
            Kind.DNS -> { VpnState.setActiveEngine(EngineId.XRAY.name); Xray.startDirect(this, port,
                Prefs.str("dns_sanction_server", "178.22.122.100"), cancelled) }
            Kind.DIRECT -> { VpnState.setActiveEngine(EngineId.XRAY.name)
                Xray.startDirect(this, port, "", cancelled) }
            Kind.XRAY -> {
                val text = Prefs.str("config_$methodId", "").ifBlank {
                    Prefs.str("config_studio", "")
                }
                if (text.isBlank()) {
                    Result.failure(IllegalStateException(
                        "اول کانفیگ را در همین صفحه وارد کن، بعد اتصال را بزن."))
                } else if (Engines.forConfig(methodId, text) == EngineId.SINGBOX) {
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    val parsed = SingBox.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک tuic/hysteria2/anytls/vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else SingBox.start(this, parsed, port, cancelled)
                } else {
                    VpnState.setActiveEngine(EngineId.XRAY.name)
                    val parsed = Xray.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else Xray.start(this, parsed, port, cancelled)
                }
            }
            Kind.POOL, Kind.AUTO -> startFromPool(methodId, country, port, gen)
            else -> Result.failure(IllegalStateException("این روش اتصال مستقیم ندارد."))
        }
    }

    /**
     * Adaptive engine (our own): candidates are real-tested, scored by
     * measured ping plus this network's remembered success, tried in score
     * order with traffic proof, and the winner is remembered per network.
     * Scout tests more candidates and logs the ranking; MAE trusts memory
     * first; FLUX/quick take the fastest proven. Fallback is aether MASQUE
     * and is announced honestly (active engine shows the real core).
     */
    private suspend fun startFromPool(
        methodId: String, country: String, port: Int, gen: Int,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        if (Pool.entries.isEmpty() || System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گرفتن کانفیگ‌های رایگان…")
            Pool.fetch().onFailure { LogStore.error("NET", it.message ?: "fetch failed") }
        }
        if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
        val remembered = Prefs.str("mae_best_${networkKey()}", "")
        if (methodId == "mae" && remembered.isNotBlank() &&
            remembered != methodId && Methods.byId(remembered).kind == Kind.AETHER) {
            LogStore.net("حافظهٔ این شبکه: دفعهٔ قبل «${Methods.byId(remembered).fa}» جواب داد؛ اول همان")
            VpnState.setActiveEngine(EngineId.AETHER.name)
            val r = Aether.start(this, Catalog.method(Methods.byId(remembered).aetherId),
                country, port, cancelled = cancelled)
            if (r.isSuccess && NetTools.pingThroughSocks(port) >= 0) return r
            LogStore.error("NET", "روش حافظه جواب نداد؛ تست بقیهٔ راه‌ها")
            Aether.stop()
            if (!waitPortFree(port)) return Result.failure(
                IllegalStateException("پورت آزاد نشد؛ دوباره اتصال را بزن."))
        }
        if (Pool.entries.isNotEmpty()) {
            val limit = if (methodId == "scout") 120 else 60
            LogStore.net("تست واقعی ${minOf(Pool.entries.size, limit)} کانفیگ…")
            val tested = Pool.test(limit)
            // Score: measured ping, minus a bonus for the config that won
            // on this network before (memory), so MAE learning is real.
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
            for (entry in alive.take(5)) {
                LogStore.net("امتحان: ${entry.parsed.name} (${entry.pingMs}ms)")
                VpnState.setActiveEngine(EngineId.XRAY.name)
                val r = Xray.start(this, entry.parsed, port, cancelled)
                if (r.isSuccess) {
                    val ping = NetTools.pingThroughSocks(port)
                    if (ping >= 0) {
                        LogStore.net("عبور واقعی تأیید شد · پینگ $ping ms")
                        Prefs.setStr("config_pool_best", entry.parsed.link)
                        return Result.success(Unit)
                    }
                    LogStore.error("NET", "ترافیک از این کانفیگ رد نشد؛ بعدی")
                    Xray.stop()
                    if (!waitPortFree(port)) break
                }
                if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            }
        }
        LogStore.net("کانفیگ سالمی نبود؛ اتصال با ماسک (وارپ) — موتور واقعی: aether")
        VpnState.setActiveEngine(EngineId.AETHER.name)
        return Aether.start(this, Catalog.method("masque"), "", port, cancelled = cancelled)
    }

    /** Live ping + exit IP while connected; resets on disconnect/error. */
    private fun startPingLoop(port: Int, gen: Int) {
        pingJob?.cancel()
        pingJob = scope.launch {
            var first = true
            while (gen == generation.get() &&
                VpnState.state.value == ConnState.CONNECTED) {
                if (!first) {
                    val ping = NetTools.pingThroughSocks(port)
                    if (gen != generation.get()) return@launch
                    VpnState.setPing(ping)
                }
                if (Prefs.bool("auto_ip_refresh", true) &&
                    (first || VpnState.exitIp.value.isBlank())) {
                    val info = NetTools.exitInfo(port)
                    if (gen == generation.get() && info.isNotBlank() &&
                        VpnState.state.value == ConnState.CONNECTED) {
                        VpnState.setExitIp(info)
                        LogStore.net("خروجی: $info")
                    }
                }
                first = false
                delay(10_000)
            }
        }
    }

    /** If the core or the TUN bridge dies after connecting, say so. */
    private fun watchCore(gen: Int) {
        watchJob?.cancel()
        watchJob = scope.launch {
            delay(5000)
            while (gen == generation.get() && VpnState.state.value == ConnState.CONNECTED) {
                val coreAlive = Engines.anyRunning()
                val hevAlive = tun == null || try {
                    TProxyService.TProxyIsRunning()
                } catch (_: Throwable) { false }
                if (!coreAlive || !hevAlive) {
                    val msg = if (!coreAlive) "هستهٔ اتصال قطع شد. دوباره اتصال را بزن."
                    else "پل تونل (hev) قطع شد. دوباره اتصال را بزن."
                    scope.launch {
                        lock.withLock {
                            if (gen == generation.get() &&
                                VpnState.state.value == ConnState.CONNECTED) {
                                failLocked(gen, msg)
                            }
                        }
                    }
                    return@launch
                }
                delay(5000)
            }
        }
    }

    private fun validIp(s: String): Boolean =
        s.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) &&
            s.split(".").all { (it.toIntOrNull() ?: 999) in 0..255 }

    private fun establishTun(game: Boolean, dnsOverride: String = ""): ParcelFileDescriptor? {
        val dns = dnsOverride.takeIf { validIp(it) }
            ?: Prefs.dnsServer.takeIf { validIp(it) } ?: "1.1.1.1"
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(if (game) minOf(Prefs.mtu, 1280) else Prefs.mtu)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(dns)
            .setBlocking(false)
        if (Prefs.bool("ipv6", false)) {
            try {
                builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 128)
                builder.addRoute("::", 0)
            } catch (_: Exception) {}
        }
        if (Prefs.bool("split_enabled", false)) {
            for (pkg in Prefs.strSet("split_bypass")) {
                try { builder.addDisallowedApplication(pkg) }
                catch (_: PackageManager.NameNotFoundException) {}
            }
        }
        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        return try { builder.establish() } catch (e: Exception) {
            LogStore.error("VPN", "ساخت تونل خطا داد: ${e.message}")
            null
        }
    }

    private fun writeHevConfig(port: Int, game: Boolean): File {
        val tcpTimeout = if (game) 60 else 300
        val yaml = """
            tunnel:
              mtu: ${if (game) minOf(Prefs.mtu, 1280) else Prefs.mtu}
              ipv4: 172.19.0.1
            socks5:
              port: $port
              address: 127.0.0.1
              udp: udp
            misc:
              task-stack-size: 86016
              tcp-read-write-timeout: ${tcpTimeout}000
              udp-read-write-timeout: 60000
              log-level: warn
        """.trimIndent()
        return File(filesDir, "hev.yml").apply { writeText(yaml) }
    }

    private fun startStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            var lastTx = 0L; var lastRx = 0L; var first = true
            var totalDown = Prefs.long("usage_total_down")
            var totalUp = Prefs.long("usage_total_up")
            var sinceWrite = 0
            var emptyStats = 0
            while (true) {
                delay(1000)
                val stats = try {
                    TProxyService.TProxyGetStats()
                } catch (t: Throwable) {
                    LogStore.error("VPN", "آمار ترافیک خطا داد: ${t.message}")
                    null
                }
                if (stats == null || stats.size < 4) {
                    if (++emptyStats == 3) {
                        LogStore.error("VPN", "آمار ترافیک از پل تونل نیامد؛ سرعت نشان داده نمی‌شود.")
                        break
                    }
                    continue
                }
                emptyStats = 0
                val tx = stats[1]; val rx = stats[3]
                if (!first) {
                    val up = (tx - lastTx).coerceAtLeast(0)
                    val down = (rx - lastRx).coerceAtLeast(0)
                    VpnState.setSpeed(down, up)
                    totalDown += down; totalUp += up
                    // Persist at most every 30 s — v1 wrote twice a second and
                    // recomposed the whole UI each time.
                    if (++sinceWrite >= 30) {
                        sinceWrite = 0
                        Prefs.setLong("usage_total_down", totalDown)
                        Prefs.setLong("usage_total_up", totalUp)
                    }
                    if (Prefs.bool("speed_notification", false) && sinceWrite % 5 == 0) {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.notify(NOTIF_ID, buildNotification(
                            "متصل · ↓ ${fmtSpeed(down)} ↑ ${fmtSpeed(up)}"))
                    }
                }
                first = false; lastTx = tx; lastRx = rx
            }
        }
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps >= 1_000_000 -> String.format("%.1f MB/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format("%.0f KB/s", bps / 1_000.0)
        else -> "$bps B/s"
    }

    /** Wait until nothing listens on the local SOCKS port anymore. */
    private suspend fun waitPortFree(port: Int): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            val free = try {
                ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port)) }
                true
            } catch (_: Exception) { false }
            if (free) return true
            if (System.currentTimeMillis() >= deadline) {
                LogStore.error("VPN", "پورت $port بعد از ۵ ثانیه هنوز آزاد نشده است.")
                return false
            }
            delay(250)
        }
    }

    /** Synchronous cleanup; caller must hold [lock] (or be onDestroy). */
    private fun cleanupLocked() {
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        if (tun != null && TProxyService.loaded) {
            try {
                val ok = TProxyService.TProxyStopService()
                if (!ok) LogStore.error("VPN", "پل تونل (hev) هنگام توقف false برگرداند.")
            } catch (t: Throwable) {
                LogStore.error("VPN", "توقف پل تونل خطا داد: ${t.message}")
            }
        }
        Engines.stopAll()
        closeTun()
    }

    private fun failLocked(gen: Int, message: String) {
        cleanupLocked()
        LogStore.error("VPN", message)
        LogStore.flush()
        VpnState.set(ConnState.ERROR, message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        maybeStopSelf(gen)
    }

    private fun doStop(gen: Int) {
        cleanupLocked()
        VpnState.set(ConnState.IDLE, "")
        LogStore.vpn("قطع شد")
        LogStore.flush()
        stopForeground(STOP_FOREGROUND_REMOVE)
        maybeStopSelf(gen)
    }

    /** Never stopSelf over a newer queued start/stop. */
    private fun maybeStopSelf(gen: Int) {
        if (gen == generation.get()) stopSelf()
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }
    override fun onRevoke() { requestStop(); super.onRevoke() }
    override fun onDestroy() {
        generation.incrementAndGet()
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        if (tun != null && TProxyService.loaded) {
            try { TProxyService.TProxyStopService() } catch (_: Throwable) {}
        }
        Engines.stopAll(); closeTun(); scope.cancel(); super.onDestroy()
    }

    /** Returns false (and logs) instead of swallowing startForeground errors. */
    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, notification)
            true
        } catch (e: Exception) {
            LogStore.error("VPN", "startForeground خطا داد: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, KurdVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع", stop)
            .setOngoing(true).build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val EXTRA_METHOD = "method"
        const val EXTRA_COUNTRY = "country"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
    }
}
