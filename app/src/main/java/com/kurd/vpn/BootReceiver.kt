package com.kurd.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.vpn.KurdVpnService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Prefs.init(context)
        if (!Prefs.bool("boot_connect", false)) return
        // VPN consent cannot be granted from background; only proxy mode can auto-start.
        if (!Prefs.proxyOnly) return
        context.startForegroundService(
            Intent(context, KurdVpnService::class.java).apply {
                action = KurdVpnService.ACTION_START
                putExtra(KurdVpnService.EXTRA_METHOD, Prefs.selectedMethod)
                putExtra(KurdVpnService.EXTRA_COUNTRY, Prefs.country)
            }
        )
    }
}
