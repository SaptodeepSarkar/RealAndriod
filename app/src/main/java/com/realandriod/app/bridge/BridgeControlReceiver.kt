package com.realandriod.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the "Disconnect" action on the persistent bridge notification.
 *
 * Disconnecting from the notification is an explicit user choice, so it also clears the
 * keep-alive opt-in; otherwise the service would reconnect a few seconds later.
 */
class BridgeControlReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_DISCONNECT = "com.realandriod.app.action.BRIDGE_DISCONNECT"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DISCONNECT) return
        PrivilegeBridge.init(context)
        PrivilegeBridge.disconnect(context)
    }
}
