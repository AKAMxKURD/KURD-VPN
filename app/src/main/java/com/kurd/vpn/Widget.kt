package com.kurd.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.vpn.KurdVpnService

/** Home-screen widget: one-tap connect/disconnect with real state. */
class KurdWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(ctx, mgr, it) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_TOGGLE) toggle(ctx)
    }

    companion object {
        const val ACTION_TOGGLE = "com.kurd.vpn.WIDGET_TOGGLE"

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KurdWidget::class.java))
            ids.forEach { update(ctx, mgr, it) }
        }

        private fun update(ctx: Context, mgr: AppWidgetManager, id: Int) {
            Prefs.init(ctx)
            val connected = VpnState.state.value == ConnState.CONNECTED
            val proxy = VpnState.state.value == ConnState.PROXY
            val views = RemoteViews(ctx.packageName, R.layout.widget_kurd)
            views.setTextViewText(R.id.widget_title, "KURD VPN")
            views.setTextViewText(
                R.id.widget_status,
                when {
                    connected -> "متصل · ${Methods.byId(VpnState.activeMethod.value).fa}"
                    proxy -> "پروکسی محلی · بدون کلید VPN"
                    else -> "وصل نیست · بزن تا وصل شود"
                },
            )
            val toggle = PendingIntent.getBroadcast(
                ctx, 0,
                Intent(ctx, KurdWidget::class.java).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, toggle)
            mgr.updateAppWidget(id, views)
        }

        fun toggle(ctx: Context) {
            Prefs.init(ctx)
            if (VpnState.state.value in listOf(ConnState.CONNECTED,
                    ConnState.PROXY, ConnState.CONNECTING)) {
                stopVpn(ctx)
            } else if (!Prefs.proxyOnly && VpnService.prepare(ctx) != null) {
                // VPN consent must happen inside the app (proxy mode needs none).
                ctx.startActivity(
                    Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                val intent = Intent(ctx, KurdVpnService::class.java).apply {
                    action = KurdVpnService.ACTION_START
                    putExtra(KurdVpnService.EXTRA_METHOD, Prefs.selectedMethod)
                    putExtra(KurdVpnService.EXTRA_COUNTRY, Prefs.country)
                }
                ContextCompat.startForegroundService(ctx, intent)
            }
            refresh(ctx)
        }
    }
}

/** Quick-settings tile: same one-tap toggle. */
class KurdTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        Prefs.init(this)
        val tile = qsTile ?: return
        val connected = VpnState.state.value == ConnState.CONNECTED
        tile.state = if (connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "KURD VPN"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (connected)
                Methods.byId(VpnState.activeMethod.value).fa else "وصل نیست"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        KurdWidget.toggle(this)
        onStartListening()
    }
}
