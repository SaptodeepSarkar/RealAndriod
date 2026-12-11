package com.realandriod.app.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.realandriod.app.MainActivity
import com.realandriod.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the embedded ADB shell bridge connected after the app is closed.
 *
 * The user pairs once. From then on this foreground service owns the transport: it reconnects
 * with mDNS rediscovery whenever the Wireless debugging port changes (reboot, Wi-Fi toggle,
 * timeout), keeps the socket warm, and is restarted by the system (`START_STICKY`) and at boot
 * ([BootReceiver]). Because it runs in the same process as the UI, [PrivilegeBridge.status] stays
 * accurate when the app is reopened — no second connection is made.
 *
 * Nothing is faked here: it is a real ADB transport over the phone's loopback/LAN interface,
 * exactly what a PC's `adb` would use.
 */
class BridgeKeepAliveService : Service() {

    companion object {
        private const val ACTION_START = "com.realandriod.app.action.START_BRIDGE_KEEPALIVE"
        private const val ACTION_STOP = "com.realandriod.app.action.STOP_BRIDGE_KEEPALIVE"

        private const val CHANNEL_ID = "realandriod_bridge"
        private const val NOTIFICATION_ID = 4103

        /** Re-check cadence when healthy; retry cadence when the transport is down. */
        private const val HEALTHY_INTERVAL_MS = 30_000L
        private const val RETRY_INTERVAL_MS = 10_000L

        @Volatile
        private var running = false

        /** Starts the service only if the user has opted into a persistent bridge. */
        fun startIfEnabled(context: Context) {
            val app = context.applicationContext
            PrivilegeBridge.init(app)
            if (PrivilegeBridge.isKeepAliveEnabled()) start(app)
        }

        fun start(context: Context) {
            if (running) return
            val intent = Intent(context, BridgeKeepAliveService::class.java)
                .setAction(ACTION_START)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BridgeKeepAliveService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must call startForeground promptly on every path, including ACTION_STOP.
        startForegroundSafely(buildNotification("Holding the shell bridge…"))

        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            else -> {
                PrivilegeBridge.init(applicationContext)
                startLoop()
            }
        }
        // Restart after the system kills the process, as long as the user keeps keep-alive on.
        return START_STICKY
    }

    override fun onDestroy() {
        loop?.cancel()
        scope.cancel()
        running = false
        super.onDestroy()
    }

    private fun startLoop() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                if (!PrivilegeBridge.isKeepAliveEnabled()) {
                    stopSelf()
                    return@launch
                }
                val connected = runCatching { PrivilegeBridge.ensureConnected() }.getOrDefault(false)
                updateNotification(
                    if (connected) "Shell bridge connected" else "Reconnecting shell bridge…",
                    connected,
                )
                delay(if (connected) HEALTHY_INTERVAL_MS else RETRY_INTERVAL_MS)
            }
        }
    }

    private fun startForegroundSafely(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun updateNotification(text: String, connected: Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            manager.notify(NOTIFICATION_ID, buildNotification(text, connected))
        }
    }

    private fun buildNotification(
        text: String,
        connected: Boolean = false,
    ): android.app.Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pairing_notification)
            .setContentTitle("RealAndriod shell bridge")
            .setContentText(text)
            .setContentIntent(openAppPendingIntent())
            .setPriority(if (connected) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(0, "Disconnect", disconnectPendingIntent())
            .build()

    private fun openAppPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            201,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun disconnectPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            202,
            Intent(this, BridgeControlReceiver::class.java)
                .setAction(BridgeControlReceiver.ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Shell bridge",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the paired shell bridge connected in the background."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
