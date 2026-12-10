package com.realandriod.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/**
 * Receives the inline reply from the pairing notification. The system sends this broadcast on
 * behalf of RealAndriod, so the receiver stays unexported.
 */
class PairingReplyReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_REPLY = "com.realandriod.app.action.PAIRING_CODE_REPLY"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REPLY) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(PairingWatcherService.KEY_REPLY)?.toString() ?: return
        PairingWatcherService.submit(context.applicationContext, code)
    }
}
