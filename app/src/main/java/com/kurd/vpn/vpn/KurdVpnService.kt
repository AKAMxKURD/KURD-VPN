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
import com.kurd.vpn.R
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real tunnel for every method kind:
 *  - aether / xray core -> local SOCKS5 -> hev tun2socks -> TUN
 *  - anti-sanction DNS  -> TUN that routes ONLY the DNS server; rest direct
 * Nothing is faked: CONNECTED is set only after the core SOCKS answers and
 * the TUN bridge is up, then real traffic is verified through the tunnel.
 *
 * v2 fixes: generation guard (stop during connect no longer resurrects the
 * tunnel), core-death watcher, DNS validation (no crash), usage written at
 * most every 30 s (was: whole UI recomposed twice a second), START_NOT_STICKY
 * so a manual disconnect stays disconnected.
 */
class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tun: ParcelFileDescriptor? = null
    private var hev: TProxyService? = null
    private var statsJob: Job? = null
    private var watchJob: Job? = null
    private val generation = AtomicInteger(0)
    @Volatile private var dnsOnly = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        when (intent?.action) {
            ACTION_STOP -> stopAll()
            ACTION_START -> {
                val methodId = intent.getStringExtra(EXTRA_METHOD) ?: Prefs.method
                val country = intent.getStringExtra(EXTRA_COUNTRY) ?: Prefs.country
                startAll(methodId, country)
            }
            else -> { /* system restart with null intent: stay down, user decides */ }
        }
        return START_NOT_STICKY
    }

    private fun startAll(methodId: String, country: String) {
        val def = Methods.byId(methodId)
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            VpnState.set(ConnState.ERROR, def.descFa)
            return
        }
        val gen = generation.incrementAndGet()
        dnsOnly = def.kind == Kind.DNS
        VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
        VpnState.setActiveMethod(methodId)
        Prefs.setStr("method", methodId)
        startForegroundCompat(buildNotification("در حال اتصال · ${def.fa}"))
        val port = Prefs.localPort
        scope.launch {
            LogStore.vpn("شروع: ${def.fa} کشور=${country.ifBlank { "خودکار" }} پورت=$port")
            val core = startCore(def.id, def.kind, country, port, gen)
            if (gen != generation.get()) return@launch
            if (core.isFailure) {
                fail(core.exceptionOrNull()?.message ?: "هسته خطا داد")
                return@launch
            }
            if (dnsOnly) {
                val fd = establishDnsTun()
                if (gen != generation.get()) { fd?.close(); return@launch }
                if (fd == null) { fail("ساخت تونل DNS ناموفق بود (اجازهٔ VPN داده نشد؟)"); return@launch }
                tun = fd
                VpnState.set(ConnState.CONNECTED, "DNS تحریم · ${Prefs.str("dns_sanction_server", "178.22.122.100")}")
                startForegroundCompat(buildNotification("DNS تحریم فعال است"))
                LogStore.vpn("تونل DNS وصل شد (فقط DNS از تونل می‌رود)")
                return@launch
            }
            if (Prefs.proxyOnly) {
                VpnState.set(ConnState.CONNECTED, "حالت پروکسی · 127.0.0.1:$port")
                startForegroundCompat(buildNotification("پروکسی فعال · پورت $port"))
                afterConnected(port, gen)
                watchCore(gen)
                return@launch
            }
            if (!TProxyService.loaded) {
                stopCores()
                fail("پل تونل (hev) داخل برنامه نیست؛ فقط حالت پروکسی کار می‌کند.")
                return@launch
            }
            val game = def.kind == Kind.GAME
            val fd = establishTun(game)
            if (gen != generation.get()) { fd?.close(); stopCores(); return@launch }
            if (fd == null) { stopCores(); fail("ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)"); return@launch }
            tun = fd
            try {
                val conf = writeHevConfig(port, game)
                hev = TProxyService().also { it.TProxyStartService(conf.absolutePath, fd.fd) }
            } catch (e: Throwable) {
                stopCores(); closeTun()
                fail("پل تونل شروع نشد: ${e.message}")
                return@launch
            }
            if (gen != generation.get()) { stopAllInternal(); return@launch }
            VpnState.set(ConnState.CONNECTED, def.fa)
            Prefs.setStr("mae_best_${networkKey()}", methodId)
            startForegroundCompat(buildNotification("متصل · ${def.fa}"))
            LogStore.vpn("تونل وصل شد")
            startStats()
            afterConnected(port, gen)
            watchCore(gen)
        }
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
        return when (kind) {
            Kind.AETHER -> {
                val def = Methods.byId(methodId)
                Aether.start(this, Catalog.method(def.aetherId), country, port)
            }
            Kind.AI -> Aether.start(
                this, Catalog.method(Prefs.str("ai_method", "gool")), "US", port, aiMode = true)
            Kind.GAME -> Aether.start(
                this, Catalog.method(Prefs.str("game_method", "wg")),
                Prefs.str("game_country", country), port, gameMode = true)
            Kind.DNS -> Result.success(Unit) // DNS-only tunnel, no core process
            Kind.DIRECT -> Xray.startDirect(this, port)
            Kind.XRAY -> {
                val text = Prefs.str("config_$methodId", "").ifBlank {
                    Prefs.str("config_studio", "")
                }
                if (text.isBlank()) {
                    Result.failure(IllegalStateException(
                        "اول کانفیگ را در همین صفحه وارد کن، بعد اتصال را بزن."))
                } else {
                    val parsed = Xray.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else Xray.start(this, parsed, port)
                }
            }
            Kind.POOL, Kind.AUTO -> startFromPool(methodId, country, port, gen)
            else -> Result.failure(IllegalStateException("این روش اتصال مستقیم ندارد."))
        }
    }

    /** Scout/FLUX/quick/pool: real-test configs, connect the winner; fall back to aether. */
    private suspend fun startFromPool(
        methodId: String, country: String, port: Int, gen: Int,
    ): Result<Unit> {
        if (Pool.entries.isEmpty() || System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گرفتن کانفیگ‌های رایگان…")
            Pool.fetch().onFailure { LogStore.error("NET", it.message ?: "fetch failed") }
        }
        if (gen != generation.get()) return Result.failure(IllegalStateException("لغو شد"))
        if (Pool.entries.isNotEmpty()) {
            LogStore.net("تست واقعی ${minOf(Pool.entries.size, 60)} کانفیگ…")
            val alive = Pool.test(60)
            if (gen != generation.get()) return Result.failure(IllegalStateException("لغو شد"))
            LogStore.net("کانفیگ سالم: ${alive.size}")
            for (entry in alive.take(5)) {
                LogStore.net("امتحان: ${entry.parsed.name} (${entry.pingMs}ms)")
                val r = Xray.start(this, entry.parsed, port)
                if (r.isSuccess) {
                    val ping = NetTools.pingThroughSocks(port)
                    if (ping >= 0) {
                        LogStore.net("عبور واقعی تأیید شد · پینگ $ping ms")
                        Prefs.setStr("config_pool_best", entry.parsed.link)
                        return Result.success(Unit)
                    }
                    LogStore.error("NET", "ترافیک از این کانفیگ رد نشد؛ بعدی")
                    Xray.stop()
                }
                if (gen != generation.get()) return Result.failure(IllegalStateException("لغو شد"))
            }
        }
        LogStore.net("کانفیگ سالمی نبود؛ اتصال با ماسک (وارپ)")
        return Aether.start(this, Catalog.method("masque"), country, port)
    }

    private fun afterConnected(port: Int, gen: Int) {
        scope.launch {
            val ping = NetTools.pingThroughSocks(port)
            if (gen != generation.get()) return@launch
            if (ping >= 0) LogStore.net("پینگ واقعی از داخل تونل: $ping ms")
            else LogStore.error("NET", "پینگ از داخل تونل جواب نداد؛ ممکن است اتصال ناپایدار باشد")
            if (Prefs.bool("auto_ip_refresh", true)) {
                val info = NetTools.exitInfo(port)
                if (gen == generation.get() && info.isNotBlank()) {
                    VpnState.setExitIp(info)
                    LogStore.net("خروجی: $info")
                }
            }
        }
    }

    /** If the core dies after connecting, say so instead of showing a dead tunnel. */
    private fun watchCore(gen: Int) {
        watchJob?.cancel()
        watchJob = scope.launch {
            delay(5000)
            while (gen == generation.get() && VpnState.state.value == ConnState.CONNECTED) {
                val alive = Aether.isRunning() || Xray.isRunning()
                if (!alive) {
                    fail("هستهٔ اتصال قطع شد. دوباره اتصال را بزن.")
                    return@launch
                }
                delay(5000)
            }
        }
    }

    private fun validIp(s: String): Boolean =
        s.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) &&
            s.split(".").all { (it.toIntOrNull() ?: 999) in 0..255 }

    private fun establishTun(game: Boolean): ParcelFileDescriptor? {
        val dns = Prefs.dnsServer.takeIf { validIp(it) } ?: "1.1.1.1"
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
        if (Prefs.bool("bypass_lan", true)) {
            // Keep local network reachable: route everything except private ranges
            // is complex; Android applies longest-prefix, so add LAN via excluded
            // routes is not available pre-33 — rely on split tunneling instead.
        }
        if (Prefs.bool("split_enabled", false)) {
            for (pkg in Prefs.strSet("split_bypass")) {
                try { builder.addDisallowedApplication(pkg) }
                catch (_: PackageManager.NameNotFoundException) {}
            }
        }
        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        return try { builder.establish() } catch (_: Exception) { null }
    }

    /** Anti-sanction DNS: route ONLY the DNS server into the TUN; all else direct. */
    private fun establishDnsTun(): ParcelFileDescriptor? {
        val dns = Prefs.str("dns_sanction_server", "178.22.122.100")
            .takeIf { validIp(it) } ?: "178.22.122.100"
        val builder = Builder()
            .setSession("KURD VPN DNS")
            .setMtu(1500)
            .addAddress("172.19.0.1", 30)
            .addRoute(dns, 32)
            .addDnsServer(dns)
            .setBlocking(false)
        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        return try { builder.establish() } catch (_: Exception) { null }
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
              udp: ${if (Prefs.bool("socks_udp", true)) "udp" else "tcp"}
            misc:
              task-stack-size: 24576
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
            while (true) {
                delay(1000)
                val stats = try { hev?.TProxyGetStats() } catch (_: Throwable) { null } ?: break
                if (stats.size < 4) continue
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

    private fun stopCores() {
        Aether.stop()
        Xray.stop()
    }

    private fun fail(message: String) {
        generation.incrementAndGet()
        statsJob?.cancel(); watchJob?.cancel()
        try { hev?.TProxyStopService() } catch (_: Throwable) {}
        hev = null
        stopCores()
        closeTun()
        LogStore.error("VPN", message)
        LogStore.flush()
        VpnState.set(ConnState.ERROR, message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAll() {
        generation.incrementAndGet()
        scope.launch { stopAllInternal() }
    }

    private fun stopAllInternal() {
        statsJob?.cancel(); watchJob?.cancel()
        try { hev?.TProxyStopService() } catch (_: Throwable) {}
        hev = null
        stopCores()
        closeTun()
        VpnState.set(ConnState.IDLE, "")
        LogStore.vpn("قطع شد")
        LogStore.flush()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }
    override fun onRevoke() { stopAll(); super.onRevoke() }
    override fun onDestroy() {
        generation.incrementAndGet()
        statsJob?.cancel(); watchJob?.cancel()
        try { hev?.TProxyStopService() } catch (_: Throwable) {}
        stopCores(); closeTun(); scope.cancel(); super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, notification)
        } catch (_: Exception) {}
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
