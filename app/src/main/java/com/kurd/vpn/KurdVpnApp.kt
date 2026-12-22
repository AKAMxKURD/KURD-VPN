package com.kurd.vpn

import android.app.Application
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Prefs

class KurdVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        LogStore.app("KURD VPN ${BuildConfig.VERSION_NAME} شروع شد")
    }
}
