package com.realandriod.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import com.realandriod.app.bridge.BridgeState
import com.realandriod.app.bridge.PairingWatcherService
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.ui.theme.Accent
import com.realandriod.app.ui.theme.Bad
import com.realandriod.app.ui.theme.Good
import com.realandriod.app.ui.theme.Hair
import com.realandriod.app.ui.theme.Ink1
import com.realandriod.app.ui.theme.Text1
import com.realandriod.app.ui.theme.Text2
import com.realandriod.app.ui.theme.Text3
import com.realandriod.app.ui.theme.Warn

/**
 * Embedded shell bridge card.
 *
 * There is deliberately no "install Shizuku" step here: RealAndriod contains its own ADB
 * client and talks to this phone's Wireless debugging service directly. The only one-time
 * action is switching Wireless debugging on in Developer options, which is the same toggle
 * Shizuku itself used.
 */
@Composable
fun BridgeCard(modifier: Modifier = Modifier) {
    val status by PrivilegeBridge.status.collectAsStateWithLifecycle()
    var pairingCode by remember { mutableStateOf("") }
    val context = LocalContext.current

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            PairingWatcherService.start(context)
        } else {
            Toast.makeText(
                context,
                "Allow notifications so the pairing code field can appear.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun startPairingNotification() {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            PairingWatcherService.start(context)
            Toast.makeText(
                context,
                "Open Wireless debugging → Pair device with pairing code.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    LaunchedEffect(Unit) { PrivilegeBridge.start() }

    val color = when (status.state) {
        BridgeState.READY -> Good
        BridgeState.ERROR -> Bad
        BridgeState.NEEDS_PAIRING -> Warn
        BridgeState.PAIRING, BridgeState.CONNECTING, BridgeState.DISCOVERING -> Accent
        BridgeState.IDLE -> Text3
    }
    val label = when (status.state) {
        BridgeState.READY -> "ready"
        BridgeState.ERROR -> "error"
        BridgeState.NEEDS_PAIRING -> "needs pairing"
        BridgeState.PAIRING -> "pairing"
        BridgeState.CONNECTING -> "connecting"
        BridgeState.DISCOVERING -> "searching"
        BridgeState.IDLE -> "off"
    }

    Surface(
        color = Ink1,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Hair),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PRIV", style = MaterialTheme.typography.labelSmall, color = Text3)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Embedded shell bridge",
                    style = MaterialTheme.typography.titleMedium,
                    color = Text1,
                )
                Spacer(Modifier.weight(1f))
                Surface(color = color.copy(alpha = 0.12f), shape = CircleShape) {
                    Text(
                        text = label,
                        color = color,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Android blocks a normal app from launching other apps onto its " +
                    "VirtualDisplay. RealAndriod ships its own ADB client, pairs with this " +
                    "phone's Wireless debugging once, and then runs the shell commands itself. " +
                    "No separate Shizuku app is installed or kept running.",
                style = MaterialTheme.typography.bodySmall,
                color = Text2,
            )

            if (status.endpoint != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "endpoint ${status.endpoint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Text3,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "One-time setup: Settings → Developer options → Wireless debugging → " +
                    "on. To pair: tap \"Pair device with pairing code\", then type the 6-digit " +
                    "code below while that dialog is open.",
                style = MaterialTheme.typography.labelSmall,
                color = Text3,
            )

            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { startPairingNotification() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Pair from a notification")
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Preferred: this watches for the pairing prompt and posts a " +
                    "notification where you can type the code without leaving the dialog.",
                style = MaterialTheme.typography.labelSmall,
                color = Text3,
            )

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pairingCode,
                onValueChange = { value -> pairingCode = value.filter(Char::isDigit).take(6) },
                label = { Text("Pairing code") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        PrivilegeBridge.pair(pairingCode)
                        pairingCode = ""
                    },
                    enabled = pairingCode.length == 6 && !status.isBusy,
                ) {
                    Text("Pair")
                }
                OutlinedButton(
                    onClick = { PrivilegeBridge.reconnect() },
                    enabled = !status.isBusy,
                ) {
                    Text("Connect")
                }
                OutlinedButton(
                    onClick = { PrivilegeBridge.disconnect(context) },
                    enabled = status.state != BridgeState.IDLE,
                ) {
                    Text("Disconnect")
                }
            }

            if (status.message.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = status.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.state == BridgeState.ERROR) Bad else Text2,
                )
            }
        }
    }
}
