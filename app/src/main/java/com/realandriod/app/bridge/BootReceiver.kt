package com.realandriod.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts the persistent shell bridge after a reboot or an app update.
 *
 * Only does anything when the user has already paired and left keep-alive enabled. Wireless
 * debugging itself must still be on (Developer options); the service rediscovers the port with
 * mDNS when it comes up.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            -> {
                val app = context.applicationContext
                PrivilegeBridge.init(app)
                BridgeKeepAliveService.startIfEnabled(app)
            }
        }
    }
}
