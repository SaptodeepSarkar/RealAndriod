package com.realandriod.app

import android.app.Application
import com.realandriod.app.bridge.PrivilegeBridge

/**
 * Initialises the embedded ADB bridge as soon as the process starts. The pairing notification
 * receiver and foreground service can run while no Activity exists, so they need the bridge's
 * certificate store ready without waiting for MainActivity.
 */
class RealAndriodApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PrivilegeBridge.init(this)
    }
}
