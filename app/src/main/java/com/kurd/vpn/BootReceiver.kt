package com.kurd.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.vpn.KurdVpnService

/**
 * Auto-connect after reboot (v6): only when the user turned it on
 * ("auto_connect", legacy "boot_connect" still honoured). A full tunnel
 * can only start if VPN consent was already granted (prepare() == null);
 * consent itself can never be granted from the background, so without it
 * nothing fake is started. Connects last_method, else the automatic best.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Prefs.init(context)
        KurdWidget.startObserving(context)
        KurdWidget.refresh(context)
        if (!Prefs.bool("auto_connect", false) &&
            !Prefs.bool("boot_connect", false)) return
        if (!Prefs.proxyOnly && VpnService.prepare(context) != null) return
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, KurdVpnService::class.java).apply {
                    action = KurdVpnService.ACTION_START
                    putExtra(KurdVpnService.EXTRA_METHOD, KurdWidget.tapMethod())
                    putExtra(KurdVpnService.EXTRA_COUNTRY, Prefs.country)
                },
            )
        } catch (_: Exception) {
            // Background FGS limits on some OEM builds: the widget/tile and
            // opening the app still connect with one tap; never crash boot.
        }
    }
}
