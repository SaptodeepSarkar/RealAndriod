package com.realandriod.app.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.realandriod.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Watches for Android's Wireless debugging pairing prompt and turns it into a notification
 * with an inline code field.
 *
 * This is the same convenience Shizuku offers: the pairing dialog lives in Settings, so typing
 * the code into RealAndriod would mean leaving the dialog and losing it. Instead this foreground
 * service discovers the temporary `_adb-tls-pairing._tcp` service that only exists while the
 * prompt is open, then posts a notification the user can reply to from the shade.
 *
 * The service is intentionally short-lived: it stops itself after pairing succeeds, after a
 * timeout, or when the user cancels.
 */
class PairingWatcherService : Service() {

    companion object {
        const val ACTION_START = "com.realandriod.app.action.START_PAIRING_WATCHER"
        const val ACTION_SUBMIT = "com.realandriod.app.action.SUBMIT_PAIRING_CODE"
        const val ACTION_STOP = "com.realandriod.app.action.STOP_PAIRING_WATCHER"
        const val EXTRA_CODE = "extra_pairing_code"
        const val KEY_REPLY = "key_pairing_code_reply"

        private const val CHANNEL_ID = "realandriod_pairing"
        private const val NOTIFICATION_ID = 4102
        private const val WATCH_TIMEOUT_MS = 10 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context, PairingWatcherService::class.java)
                .setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun submit(context: Context, code: String) {
            val intent = Intent(context, PairingWatcherService::class.java)
                .setAction(ACTION_SUBMIT)
                .putExtra(EXTRA_CODE, code)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, PairingWatcherService::class.java).setAction(ACTION_STOP),
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchJob: Job? = null

    @Volatile private var pairingEndpoint: AdbEndpoint? = null
    @Volatile private var waitingForCode = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundSafely(buildWaitingNotification())
                startWatching()
            }

            ACTION_SUBMIT -> {
                startForegroundSafely(buildWaitingNotification())
                val code = intent.getStringExtra(EXTRA_CODE)
                submitCode(code)
            }

            ACTION_STOP -> stopSelf()

            else -> {
                startForegroundSafely(buildWaitingNotification())
                startWatching()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startWatching() {
        if (watchJob?.isActive == true) return
        waitingForCode = true
        watchJob = scope.launch {
            // Give up after a while so the notification never hangs around forever.
            val found = withTimeoutOrNull(WATCH_TIMEOUT_MS) {
                while (isActive) {
                    val endpoint = AdbMdns.discover(
                        context = applicationContext,
                        serviceType = AdbMdns.PAIRING_SERVICE,
                        timeoutMs = 5_000L,
                    )
                    if (endpoint != null) {
                        pairingEndpoint = endpoint
                        notify(buildCodeNotification(endpoint))
                        return@withTimeoutOrNull true
                    }
                }
                false
            }
            if (found == null && waitingForCode) {
                notify(buildMessageNotification("Pairing watcher timed out. Open the pairing prompt and try again."))
                delay(4_000L)
                stopSelf()
            }
        }
    }

    private fun submitCode(raw: String?) {
        val code = raw?.filter(Char::isDigit)?.take(6).orEmpty()
        if (code.length != 6) {
            notify(buildCodeNotification(pairingEndpoint, "Enter all 6 digits."))
            return
        }
        waitingForCode = false
        notify(buildMessageNotification("Pairing with this phone…"))
        scope.launch {
            PrivilegeBridge.pair(code, pairingEndpoint)
            val terminal = withTimeoutOrNull(35_000L) {
                PrivilegeBridge.status.first {
                    it.state == BridgeState.READY || it.state == BridgeState.ERROR
                }
            }
            when {
                terminal?.state == BridgeState.READY -> {
                    notify(buildMessageNotification("Paired · shell bridge ready."))
                    delay(2_500L)
                    stopSelf()
                }

                terminal?.state == BridgeState.ERROR -> {
                    // The prompt may still be open, so allow another attempt.
                    waitingForCode = true
                    notify(
                        buildCodeNotification(
                            pairingEndpoint,
                            terminal.message.ifBlank { "Pairing failed. Try again." },
                        ),
                    )
                    startWatching()
                }

                else -> {
                    notify(buildMessageNotification("Pairing timed out. Open the pairing prompt and try again."))
                    delay(5_000L)
                    stopSelf()
                }
            }
        }
    }

    private fun startForegroundSafely(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notify(notification: android.app.Notification) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun buildWaitingNotification(): android.app.Notification =
        baseBuilder("Waiting for Wireless debugging pairing…", ongoing = true)
            .setContentText(
                "Open Settings → Developer options → Wireless debugging → Pair device " +
                    "with pairing code. A code field will appear here.",
            )
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Open Settings → Developer options → Wireless debugging → Pair device " +
                        "with pairing code. A code field will appear here automatically.",
                ),
            )
            .addAction(0, "Cancel", stopPendingIntent())
            .build()

    private fun buildCodeNotification(
        endpoint: AdbEndpoint?,
        message: String? = null,
    ): android.app.Notification {
        val remoteInput = RemoteInput.Builder(KEY_REPLY)
            .setLabel("6-digit pairing code")
            .build()
        val replyPending = PendingIntent.getBroadcast(
            this,
            101,
            Intent(this, PairingReplyReceiver::class.java)
                .setAction(PairingReplyReceiver.ACTION_REPLY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Pair",
            replyPending,
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val body = message
            ?: "Pairing prompt detected. Type the 6-digit code shown on screen."
        return baseBuilder("Enter the Wireless debugging code", ongoing = true)
            .setContentText(body)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    if (endpoint != null) "$body\n\nEndpoint: $endpoint" else body,
                ),
            )
            .addAction(replyAction)
            .addAction(0, "Cancel", stopPendingIntent())
            .build()
    }

    private fun buildMessageNotification(text: String): android.app.Notification =
        baseBuilder("RealAndriod pairing", ongoing = false)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .build()

    private fun baseBuilder(
        title: String,
        ongoing: Boolean,
    ): NotificationCompat.Builder =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pairing_notification)
            .setContentTitle(title)
            .setContentIntent(openAppPendingIntent())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(false)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, com.realandriod.app.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            this,
            102,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopPendingIntent(): PendingIntent =
        PendingIntent.getService(
            this,
            103,
            Intent(this, PairingWatcherService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wireless debugging pairing",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Inline field for the Wireless debugging pairing code."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
