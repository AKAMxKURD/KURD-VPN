package com.kurd.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.vpn.KurdVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Home-screen widget + quick-settings tile (v6): one big coloured K,
 * one tap toggles. Tap while idle connects the last method that really
 * worked ("last_method"); if there is none, or that attempt ends in
 * ERROR, it falls back once to the automatic best ("quick"). Tap while
 * connected/connecting disconnects. State changes refresh the widget
 * and tile as far as the process is alive to observe them.
 */
class KurdWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        startObserving(ctx)
        ids.forEach { update(ctx, mgr, it) }
    }

    override fun onEnabled(ctx: Context) {
        super.onEnabled(ctx)
        startObserving(ctx)
        refresh(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        startObserving(ctx)
        // v6.11.12: taps go to KurdWidgetToggle (exported=false);
        // this exported receiver only handles APPWIDGET_UPDATE.
    }

    companion object {
        const val ACTION_TOGGLE = "com.kurd.vpn.WIDGET_TOGGLE"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        @Volatile private var observing = false
        /** Method a widget/tile tap started, for the one-shot quick fallback. */
        @Volatile private var widgetAttempt: String = ""
        @Volatile private var widgetAttemptAt: Long = 0L

        /**
         * Keep widget + tile in sync with the real connection state while
         * this process lives. Safe to call from anywhere (service, boot,
         * activity); only the first call starts the collector.
         */
        fun startObserving(ctx: Context) {
            if (observing) return
            synchronized(this) {
                if (observing) return
                observing = true
            }
            val app = ctx.applicationContext
            scope.launch {
                try {
                    combine(VpnState.state, VpnState.activeMethod) { s, m -> s to m }
                        .collect { (state, _) ->
                            try {
                                refresh(app)
                                requestTileRefresh(app)
                                maybeFallbackToQuick(app, state)
                            } catch (_: Throwable) {}
                        }
                } catch (_: Throwable) { observing = false }
            }
        }

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KurdWidget::class.java))
            ids.forEach { update(ctx, mgr, it) }
        }

        fun requestTileRefresh(ctx: Context) {
            try {
                TileService.requestListeningState(
                    ctx, ComponentName(ctx, KurdTile::class.java))
            } catch (_: Exception) { /* tile not added yet */ }
        }

        /** Colour + label for the current real state. */
        fun statusOf(state: ConnState): Pair<Int, String> = when (state) {
            ConnState.CONNECTED -> Color.parseColor("#2ECC71") to
                "متصل · ${Methods.byId(VpnState.activeMethod.value).fa}"
            ConnState.PROXY -> Color.parseColor("#29B6F6") to
                "پروکسی محلی · بدون کلید VPN"
            ConnState.CONNECTING -> Color.parseColor("#FFB300") to "در حال اتصال…"
            ConnState.ERROR -> Color.parseColor("#E53935") to
                "وصل نشد · بزن تا دوباره تلاش کند"
            ConnState.IDLE -> Color.parseColor("#9E9E9E") to
                "وصل نیست · بزن تا وصل شود"
        }

        private fun update(ctx: Context, mgr: AppWidgetManager, id: Int) {
            Prefs.init(ctx)
            val (color, status) = statusOf(VpnState.state.value)
            val views = RemoteViews(ctx.packageName, R.layout.widget_kurd)
            views.setTextViewText(R.id.widget_k, "K")
            views.setTextColor(R.id.widget_k, color)
            views.setTextViewText(R.id.widget_title, "KURD VPN")
            views.setTextViewText(R.id.widget_status, status)
            views.setTextColor(R.id.widget_status, color)
            // Unique code 7101 + unique data URI: no other
            // PendingIntent in the app can collapse into this one.
            val toggle = PendingIntent.getBroadcast(
                ctx, 7101,
                Intent(ctx, KurdWidgetToggle::class.java)
                    .setAction(ACTION_TOGGLE)
                    .setData(android.net.Uri.parse(
                        "kurdvpn://action/$ACTION_TOGGLE")),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, toggle)
            views.setOnClickPendingIntent(R.id.widget_k, toggle)
            mgr.updateAppWidget(id, views)
        }

        /** A method a one-tap surface may really start (never TOOL/INFO). */
        fun connectable(id: String): Boolean {
            if (id.isBlank()) return false
            val def = Methods.all.firstOrNull { it.id == id } ?: return false
            return def.kind != Kind.TOOL && def.kind != Kind.INFO
        }

        /**
         * last_method first; if it is missing/unusable, the automatic
         * best ("quick") — never a method that only explains itself.
         */
        fun tapMethod(): String {
            val last = Prefs.str("last_method", "")
            return if (connectable(last)) last else "quick"
        }

        fun toggle(ctx: Context) {
            Prefs.init(ctx)
            startObserving(ctx)
            // No vibration on tap: the service vibrates only when the
            // VPN really turns on (proven) or off.
            if (VpnState.state.value in listOf(ConnState.CONNECTED,
                    ConnState.PROXY, ConnState.CONNECTING)) {
                widgetAttempt = ""
                stopFromWidget(ctx)
            } else if (!Prefs.proxyOnly && VpnService.prepare(ctx) != null) {
                // VPN consent must happen inside the app (proxy mode needs none).
                ctx.startActivity(
                    Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } else {
                startMethod(ctx, tapMethod(), fromWidget = true)
            }
            refresh(ctx)
            requestTileRefresh(ctx)
        }

        /**
         * Disconnect from widget/tile. Plain startService (the old
         * stopVpn) is silently dropped while the app is in the
         * background, so the tap did nothing — «قطع نمیشه». A
         * foreground-service start is delivered (the service goes
         * foreground first in onStartCommand, then stops), and
         * during a protocol test it sends TEST_STOP so the test
         * loop is cancelled too, not left waiting forever.
         */
        fun stopFromWidget(ctx: Context) {
            val action = if (UiTaskController.testState.value.running)
                KurdVpnService.ACTION_TEST_STOP
            else KurdVpnService.ACTION_STOP
            val intent = Intent(ctx, KurdVpnService::class.java)
                .setAction(action)
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (_: Throwable) {
                try { ctx.startService(intent) } catch (_: Throwable) {
                    try {
                        ctx.startActivity(
                            Intent(ctx, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    } catch (_: Throwable) {}
                }
            }
        }

        fun startMethod(ctx: Context, methodId: String, fromWidget: Boolean = false) {
            if (fromWidget) {
                widgetAttempt = methodId
                widgetAttemptAt = System.currentTimeMillis()
            }
            val intent = Intent(ctx, KurdVpnService::class.java).apply {
                action = KurdVpnService.ACTION_START
                putExtra(KurdVpnService.EXTRA_METHOD, methodId)
                putExtra(KurdVpnService.EXTRA_COUNTRY, Prefs.country)
            }
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (_: Throwable) {
                // Background FGS limits: open the app instead of crashing.
                try {
                    ctx.startActivity(Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP))
                } catch (_: Throwable) {}
            }
        }

        /**
         * «اگر نشد»: a widget-started last_method that ends in ERROR is
         * retried once with the automatic best. Only for fresh widget
         * attempts, so a failure inside the app never surprises the user.
         */
        private fun maybeFallbackToQuick(ctx: Context, state: ConnState) {
            if (state == ConnState.CONNECTED || state == ConnState.PROXY) {
                widgetAttempt = ""
                return
            }
            if (state != ConnState.ERROR) return
            val attempt = widgetAttempt
            widgetAttempt = ""
            if (attempt.isBlank() || attempt == "quick") return
            if (System.currentTimeMillis() - widgetAttemptAt > 5 * 60_000L) return
            if (!Prefs.proxyOnly && VpnService.prepare(ctx) != null) return
            startMethod(ctx, "quick", fromWidget = true)
        }

    }
}

/** Quick-settings tile: same one-tap toggle, K icon, coloured state. */
class KurdTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        Prefs.init(this)
        KurdWidget.startObserving(this)
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        KurdWidget.toggle(this)
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val state = VpnState.state.value
        val (_, status) = KurdWidget.statusOf(state)
        tile.state = when (state) {
            ConnState.CONNECTED, ConnState.PROXY, ConnState.CONNECTING ->
                Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "KURD VPN"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_k)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = status
        tile.contentDescription = "KURD VPN · $status"
        tile.updateTile()
    }
}

/** Widget tap receiver: exported=false in the manifest, so only this
 *  app's own PendingIntent can toggle the VPN (v6.11.12). */
class KurdWidgetToggle : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == KurdWidget.ACTION_TOGGLE) {
            KurdWidget.toggle(ctx)
        }
    }
}
