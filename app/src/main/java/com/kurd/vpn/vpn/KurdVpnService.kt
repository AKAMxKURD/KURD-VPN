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
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.VpnState
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Real tunnel: aether core (SOCKS5 on local port) + hev-socks5-tunnel bridging the
 * Android TUN device to that SOCKS5. DNS is forced into the tunnel (no leak),
 * split tunneling uses addDisallowedApplication, and our own package is excluded
 * so the core's sockets never loop. Nothing is faked: "connected" is only set
 * after the SOCKS5 port answers and the TUN+hev bridge is up.
 */
class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tun: ParcelFileDescriptor? = null
    private var hev: TProxyService? = null
    private var statsJob: Job? = null
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        when (intent?.action) {
            ACTION_STOP -> stopAll()
            else -> {
                val methodId = intent?.getStringExtra(EXTRA_METHOD) ?: Prefs.method
                val country = intent?.getStringExtra(EXTRA_COUNTRY) ?: Prefs.country
                val ai = intent?.getBooleanExtra(EXTRA_AI, false) ?: false
                val game = intent?.getBooleanExtra(EXTRA_GAME, false) ?: false
                startAll(methodId, country, ai, game)
            }
        }
        return START_STICKY
    }

    private fun startAll(methodId: String, country: String, ai: Boolean, game: Boolean) {
        if (VpnState.state.value == ConnState.CONNECTING || VpnState.state.value == ConnState.CONNECTED) return
        stopping = false
        VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
        VpnState.setExitIp("")
        startForegroundCompat(buildNotification("در حال اتصال…"))
        val method = Catalog.method(methodId)
        val port = Prefs.localPort
        scope.launch {
            LogStore.vpn("شروع: ${method.title} کشور=${country.ifBlank { "خودکار" }} پورت=$port")
            val core = Aether.start(this@KurdVpnService, method, country, port, ai, game)
            if (core.isFailure) { fail(core.exceptionOrNull()?.message ?: "هسته خطا داد"); return@launch }
            if (Prefs.proxyOnly) {
                VpnState.set(ConnState.CONNECTED, "حالت پروکسی · 127.0.0.1:$port")
                startForegroundCompat(buildNotification("پروکسی فعال · پورت $port"))
                afterConnected(port)
                return@launch
            }
            if (!TProxyService.loaded) {
                Aether.stop()
                fail("پل تونل (hev) داخل برنامه نیست؛ فقط حالت پروکسی کار می‌کند.")
                return@launch
            }
            val fd = establishTun(game)
            if (fd == null) { Aether.stop(); fail("ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)"); return@launch }
            tun = fd
            try {
                val conf = writeHevConfig(port, game)
                hev = TProxyService().also { it.TProxyStartService(conf.absolutePath, fd.fd) }
            } catch (e: Throwable) {
                Aether.stop(); closeTun()
                fail("پل تونل شروع نشد: ${e.message}")
                return@launch
            }
            VpnState.set(ConnState.CONNECTED, method.title)
            startForegroundCompat(buildNotification("متصل · ${method.title}"))
            LogStore.vpn("تونل وصل شد")
            startStats()
            afterConnected(port)
        }
    }

    private fun afterConnected(port: Int) {
        scope.launch {
            if (Prefs.bool("auto_ip_refresh", true)) {
                val info = NetTools.exitInfo(port)
                if (info.isNotBlank()) { VpnState.setExitIp(info); LogStore.net("خروجی: $info") }
            }
            val ping = NetTools.pingThroughSocks(port)
            if (ping >= 0) LogStore.net("پینگ واقعی: $ping ms")
        }
    }

    private fun establishTun(game: Boolean): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(if (game) minOf(Prefs.mtu, 1280) else Prefs.mtu)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(Prefs.dnsServer)
            .setBlocking(false)
        if (Prefs.bool("ipv6", true)) {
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
              udp: udp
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
            var totalDown = Prefs.long("usage_total_down"); var totalUp = Prefs.long("usage_total_up")
            while (!stopping) {
                delay(1000)
                val stats = try { hev?.TProxyGetStats() } catch (_: Throwable) { null } ?: continue
                if (stats.size < 4) continue
                val tx = stats[1]; val rx = stats[3]
                if (!first) {
                    val up = (tx - lastTx).coerceAtLeast(0); val down = (rx - lastRx).coerceAtLeast(0)
                    VpnState.setSpeed(down, up)
                    totalDown += down; totalUp += up
                    Prefs.setLong("usage_total_down", totalDown); Prefs.setLong("usage_total_up", totalUp)
                    if (Prefs.bool("speed_notification", false)) {
                        startForegroundCompat(buildNotification(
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

    private fun fail(message: String) {
        LogStore.error("VPN", message)
        VpnState.set(ConnState.ERROR, message)
        VpnState.setSpeed(0, 0)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAll() {
        stopping = true
        statsJob?.cancel()
        scope.launch {
            try { hev?.TProxyStopService() } catch (_: Throwable) {}
            hev = null
            Aether.stop()
            closeTun()
            VpnState.set(ConnState.IDLE, "")
            VpnState.setSpeed(0, 0)
            LogStore.vpn("قطع شد")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }
    override fun onRevoke() { stopAll(); super.onRevoke() }
    override fun onDestroy() {
        stopping = true
        try { hev?.TProxyStopService() } catch (_: Throwable) {}
        Aether.stop(); closeTun(); scope.cancel(); super.onDestroy()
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
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, KurdVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher_img).setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع", stop)
            .setOngoing(true).build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val EXTRA_METHOD = "method"
        const val EXTRA_COUNTRY = "country"
        const val EXTRA_AI = "ai"
        const val EXTRA_GAME = "game"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
    }
}
