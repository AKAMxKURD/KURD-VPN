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
import com.kurd.vpn.core.MethodRegistry
import com.kurd.vpn.core.SplitMode
import com.kurd.vpn.core.TunnelConfig
import com.kurd.vpn.core.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tun: ParcelFileDescriptor? = null
    private var activeMethodId: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            else -> {
                val config = TunnelConfig(methodId = intent?.getStringExtra(EXTRA_METHOD) ?: "singbox")
                startTunnel(config)
            }
        }
        return START_STICKY
    }

    private fun startTunnel(config: TunnelConfig) {
        if (_state.value == TunnelState.CONNECTED || _state.value == TunnelState.CONNECTING) return
        _state.value = TunnelState.PREPARING
        startForegroundCompat(buildNotification("در حال آماده‌سازی…"))
        scope.launch {
            val plugin = MethodRegistry.get(config.methodId)
            if (plugin == null) {
                // Phase 1 honesty rule: no core installed yet -> no TUN, no fake "connected".
                fail("هستهٔ «${config.methodId}» هنوز نصب نشده (فاز ۳). اتصال برقرار نشد.")
                return@launch
            }
            _state.value = TunnelState.CONNECTING
            val started = plugin.startCore(this@KurdVpnService, config)
            if (started.isFailure) { fail(started.exceptionOrNull()?.message ?: "core failed"); return@launch }
            val fd = establishTun(config)
            if (fd == null) { plugin.stopCore(); fail("ساخت TUN ناموفق بود"); return@launch }
            tun = fd; activeMethodId = config.methodId
            val attached = plugin.attachTun(fd, config)
            if (attached.isFailure) {
                plugin.stopCore(); closeTun()
                fail(attached.exceptionOrNull()?.message ?: "tun2socks failed"); return@launch
            }
            _state.value = TunnelState.CONNECTED
            startForegroundCompat(buildNotification("متصل — ${plugin.manifest.displayName}"))
        }
    }

    private fun establishTun(config: TunnelConfig): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(config.mtu)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(config.dnsServer)
            .setBlocking(false)
        if (config.splitMode == SplitMode.ALL_EXCEPT_SELECTED) {
            for (pkg in config.bypassPackages) {
                try { builder.addDisallowedApplication(pkg) }
                catch (_: PackageManager.NameNotFoundException) { /* app uninstalled: skip */ }
            }
        }
        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        return builder.establish()
    }

    private fun fail(message: String) {
        _lastError.value = message
        _state.value = TunnelState.ERROR
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTunnel() {
        _state.value = TunnelState.STOPPING
        scope.launch {
            activeMethodId?.let { MethodRegistry.get(it)?.stopCore() }
            activeMethodId = null
            closeTun()
            _state.value = TunnelState.IDLE
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }

    override fun onRevoke() { stopTunnel(); super.onRevoke() }
    override fun onDestroy() { closeTun(); scope.cancel(); super.onDestroy() }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(NOTIF_ID, notification)
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher).setContentIntent(open)
            .setOngoing(true).build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val EXTRA_METHOD = "method"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
        private val _state = MutableStateFlow(TunnelState.IDLE)
        val state: StateFlow<TunnelState> = _state.asStateFlow()
        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }
}
