package com.kurd.vpn

import android.app.Application
import com.kurd.vpn.core.CrashStore
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Prefs

class KurdVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // First, so even an early crash leaves its exact error behind.
        CrashStore.install(this)
        Prefs.init(this)
        // Fresh process = previous exit: logs start empty (akma).
        LogStore.clear()
        LogStore.app("KURD VPN ${BuildConfig.VERSION_NAME} شروع شد")
    }
}
