package com.kurd.vpn.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import java.util.concurrent.atomic.AtomicInteger

/**
 * v6.13.55 (akma: background tasks stopped when leaving the app).
 * A silent foreground service held while any long task runs
 * (test-all, speed test, signal finder, config fetch, connect),
 * so Samsung/Android does not kill the process in background.
 * Refcounted: acquire on start, release on finish.
 */
object TaskFg {
    private val refs = AtomicInteger(0)
    @Volatile private var label = "در حال انجام…"

    /** Returns true when a ref is held and must be released. */
    fun acquire(ctx: Context?, what: String): Boolean {
        val c = ctx?.applicationContext ?: Prefs.appCtx ?: return false
        label = what
        if (refs.incrementAndGet() == 1) {
            try {
                c.startForegroundService(
                    Intent(c, TaskFgService::class.java)
                        .putExtra("label", what))
            } catch (_: Throwable) {
                refs.decrementAndGet()
                return false
            }
        } else {
            try {
                c.startService(Intent(c, TaskFgService::class.java)
                    .putExtra("label", what))
            } catch (_: Throwable) {}
        }
        return true
    }

    fun release(ctx: Context? = null) {
        if (refs.decrementAndGet() <= 0) {
            refs.set(0)
            val c = ctx?.applicationContext ?: Prefs.appCtx ?: return
            try { c.stopService(Intent(c, TaskFgService::class.java)) }
            catch (_: Throwable) {}
        }
    }
}

class TaskFgService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int,
    ): Int {
        val label = intent?.getStringExtra("label")
            ?: "در حال انجام…"
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(
                "task_silent", "کار در پس‌زمینه (بی‌صدا)",
                NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false)
                setShowBadge(false)
            })
            val n: Notification = Notification.Builder(
                this, "task_silent")
                .setContentTitle("KURD VPN")
                .setContentText(label)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setSound(null)
                .build()
            startForeground(7099, n)
        } catch (_: Throwable) {}
        return START_STICKY
    }
}
