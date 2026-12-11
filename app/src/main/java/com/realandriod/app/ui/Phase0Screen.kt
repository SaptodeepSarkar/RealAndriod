package com.realandriod.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.realandriod.app.arcore.ArCoreInstaller
import com.realandriod.app.arcore.ArCoreProbe
import com.realandriod.app.arcore.ArCoreStatus
import com.realandriod.app.capture.CaptureController
import com.realandriod.app.capture.CaptureState
import com.realandriod.app.diagnostics.DeviceDiagnostics
import com.realandriod.app.diagnostics.DeviceSnapshot
import com.realandriod.app.input.RealAndriodAccessibilityService
import com.realandriod.app.input.TapResult
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.ui.theme.Accent
import com.realandriod.app.ui.theme.Bad
import com.realandriod.app.ui.theme.Good
import com.realandriod.app.ui.theme.Hair
import com.realandriod.app.ui.theme.Ink0
import com.realandriod.app.ui.theme.Ink1
import com.realandriod.app.ui.theme.Text1
import com.realandriod.app.ui.theme.Text2
import com.realandriod.app.ui.theme.Text3
import com.realandriod.app.ui.theme.Warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun Phase0Screen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf(DeviceDiagnostics.collect(context)) }
    var arCore by remember { mutableStateOf<ArCoreStatus?>(null) }
    var arCoreChecking by remember { mutableStateOf(false) }
    var tapResult by remember { mutableStateOf<TapResult?>(null) }
    var showXr by remember { mutableStateOf(false) }

    val frame by CaptureState.frame.collectAsStateWithLifecycle()
    val captureRunning by CaptureState.running.collectAsStateWithLifecycle()
    val fps by CaptureState.fps.collectAsStateWithLifecycle()
    val blackRatio by CaptureState.blackRatio.collectAsStateWithLifecycle()
    val blackSamples by CaptureState.blackSamples.collectAsStateWithLifecycle()
    val captureError by CaptureState.error.collectAsStateWithLifecycle()

    fun refreshDevice() {
        snapshot = DeviceDiagnostics.collect(context)
    }

    fun recheckArCore() {
        scope.launch {
            arCoreChecking = true
            arCore = withContext(Dispatchers.IO) { ArCoreProbe.check(context) }
            arCoreChecking = false
        }
    }

    fun installArCore() {
        val activity = context.findActivity()
        if (activity == null) {
            ArCoreInstaller.openPlayStore(context)
            return
        }
        val requested = ArCoreInstaller.request(activity)
        if (requested) {
            // The Play flow may come straight back when ARCore is already present.
            scope.launch {
                delay(1_500)
                recheckArCore()
            }
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            CaptureController.start(context, result.resultCode, data)
        } else {
            CaptureState.setError("Capture permission was cancelled.")
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        projectionLauncher.launch(CaptureController.createRequestIntent(context))
    }

    fun startCapture() {
        val needsNotifications = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED

        if (needsNotifications) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            projectionLauncher.launch(CaptureController.createRequestIntent(context))
        }
    }

    LaunchedEffect(Unit) {
        refreshDevice()
        arCore = withContext(Dispatchers.IO) { ArCoreProbe.check(context) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshDevice()
        // Catch the return from the Play Store install flow and keep the card honest.
        recheckArCore()
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Ink0) {
        if (showXr) {
            XrScreen(onExit = { showXr = false })
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(20.dp),
            ) {
            Header(
                snapshot = snapshot,
                onRefresh = {
                    refreshDevice()
                    recheckArCore()
                },
            )

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DeviceCard(snapshot)
                    ArCoreCard(
                        status = arCore,
                        checking = arCoreChecking,
                        onRecheck = ::recheckArCore,
                        onInstall = ::installArCore,
                    )
                    AccessibilityCard(
                        snapshot = snapshot,
                        tapResult = tapResult,
                        onOpenSettings = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        onTestTap = {
                            tapResult = RealAndriodAccessibilityService.tapCenterOrNull()
                                ?: TapResult(
                                    dispatched = false,
                                    queueLatencyMs = 0,
                                    message = "Enable RealAndriod accessibility first.",
                                )
                        },
                    )
                    BridgeCard()
                    XrCard(onEnterXr = { showXr = true })
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CameraSpikeCard()
                    CaptureCard(
                        running = captureRunning,
                        fps = fps,
                        blackRatio = blackRatio,
                        blackSamples = blackSamples,
                        error = captureError,
                        frameBitmap = frame?.bitmap,
                        onStart = ::startCapture,
                        onStop = { CaptureController.stop(context) },
                    )
                    HostedDisplayCard()
                }
            }
        }
    }
    }
}

@Composable
private fun Header(snapshot: DeviceSnapshot, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark()
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text = "RealAndriod",
                style = MaterialTheme.typography.titleMedium,
                color = Text1,
            )
            Text(
                text = "Phase 0 · feasibility spikes",
                style = MaterialTheme.typography.labelSmall,
                color = Text2,
            )
        }

        Spacer(Modifier.weight(1f))

        Text(
            text = "${snapshot.model} · API ${snapshot.sdk}",
            style = MaterialTheme.typography.labelSmall,
            color = Text2,
        )
        Spacer(Modifier.width(12.dp))
        TextButton(onClick = onRefresh) {
            Text("Refresh", color = Accent)
        }
    }
}

@Composable
private fun BrandMark() {
    Canvas(modifier = Modifier.size(22.dp)) {
        val inset = size.width * 0.16f
        val arm = size.width * 0.27f
        val stroke = 1.7.dp.toPx()

        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(
                color = Accent,
                start = Offset(x, y),
                end = Offset(x + dx, y),
                strokeWidth = stroke,
            )
            drawLine(
                color = Accent,
                start = Offset(x, y),
                end = Offset(x, y + dy),
                strokeWidth = stroke,
            )
        }

        val left = inset
        val top = inset
        val right = size.width - inset
        val bottom = size.height - inset

        corner(left, top, arm, arm)
        corner(right, top, -arm, arm)
        corner(right, bottom, -arm, -arm)
        corner(left, bottom, arm, -arm)
        drawCircle(Accent, radius = size.width * 0.055f, center = center)
    }
}

@Composable
private fun DeviceCard(snapshot: DeviceSnapshot) {
    SpikeCard(
        code = "ENV",
        title = "Device",
        status = "ready",
        statusColor = Good,
    ) {
        InfoRow("Model", snapshot.model)
        InfoRow("Android", "${snapshot.androidRelease} · API ${snapshot.sdk}")
        InfoRow("OpenGL ES", snapshot.gles)
        InfoRow("Back cameras", snapshot.backCameras.toString())
        InfoRow("Accessibility", if (snapshot.accessibilityEnabled) "enabled" else "disabled")
        InfoRow("Overlay", if (snapshot.overlayGranted) "granted" else "not granted")
        InfoRow(
            "Battery",
            if (snapshot.ignoringBatteryOptimizations) "unrestricted" else "optimized",
        )
    }
}

@Composable
private fun ArCoreCard(
    status: ArCoreStatus?,
    checking: Boolean,
    onRecheck: () -> Unit,
    onInstall: () -> Unit,
) {
    SpikeCard(
        code = "S0.5",
        title = "ARCore availability",
        status = when {
            checking -> "checking"
            status == null -> "waiting"
            status.installed && status.supported -> "ready"
            status.supported -> "install needed"
            else -> "fallback"
        },
        statusColor = when {
            checking || status == null -> Text3
            status.installed && status.supported -> Good
            else -> Warn
        },
    ) {
        Text(
            text = status?.detail ?: "Checking whether this device is ARCore-certified.",
            style = MaterialTheme.typography.bodySmall,
            color = Text2,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onRecheck, enabled = !checking) {
                Text("Re-check")
            }
            if (status != null && status.supported && !status.installed) {
                Button(onClick = onInstall, enabled = !checking) {
                    Text("Install ARCore")
                }
            }
            if (checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Accent,
                )
            }
        }
        if (status != null && status.supported && !status.installed) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Installs the official ARCore service from Google Play. It is required " +
                    "for 6DoF world position; hand tracking and the IMU fallback keep working " +
                    "without it.",
                style = MaterialTheme.typography.labelSmall,
                color = Text3,
            )
        }
    }
}

/** Walks a ContextWrapper chain to the hosting Activity without leaking it. */
private fun android.content.Context.findActivity(): Activity? {
    var current: android.content.Context? = this
    while (current is android.content.ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

@Composable
private fun AccessibilityCard(
    snapshot: DeviceSnapshot,
    tapResult: TapResult?,
    onOpenSettings: () -> Unit,
    onTestTap: () -> Unit,
) {
    SpikeCard(
        code = "S0.4",
        title = "Tap injection",
        status = if (snapshot.accessibilityEnabled) "connected" else "disabled",
        statusColor = if (snapshot.accessibilityEnabled) Good else Bad,
    ) {
        Text(
            text = "The accessibility service injects a gesture at the centre of the screen. " +
                "This is the mechanism that will click inside captured apps.",
            style = MaterialTheme.typography.bodySmall,
            color = Text2,
        )
        Spacer(Modifier.height(8.dp))
        if (tapResult != null) {
            Text(
                text = tapResult.message,
                style = MaterialTheme.typography.labelSmall,
                color = if (tapResult.dispatched) Good else Warn,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenSettings) {
                Text("Open settings")
            }
            Button(onClick = onTestTap, enabled = snapshot.accessibilityEnabled) {
                Text("Test tap")
            }
        }
    }
}

@Composable
private fun CaptureCard(
    running: Boolean,
    fps: Float,
    blackRatio: Float,
    blackSamples: Int,
    error: String?,
    frameBitmap: android.graphics.Bitmap?,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    SpikeCard(
        code = "S0.2",
        title = "Single-app capture",
        status = if (running) "live" else "idle",
        statusColor = if (running) Good else Text3,
    ) {
        Text(
            text = "Android 14+ lets the user choose one app to capture. Frames are mirrored " +
                "below at low resolution so the pipeline can be checked on this device. " +
                "Single-app capture only streams frames while the chosen app is the focused, " +
                "visible task — if RealAndriod is in front, the captured app is paused by the " +
                "system and the preview stops updating. That is a platform behavior, not a bug.",
            style = MaterialTheme.typography.bodySmall,
            color = Text2,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onStart, enabled = !running) {
                Text("Start capture")
            }
            OutlinedButton(onClick = onStop, enabled = running) {
                Text("Stop")
            }
        }

        if (error != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = Bad,
            )
        }

        Spacer(Modifier.height(10.dp))
        InfoRow("Frame rate", String.format(Locale.US, "%.1f fps", fps))
        InfoRow(
            "Black frames",
            if (blackSamples == 0) "no samples" else String.format(
                Locale.US,
                "%.0f%% of %d",
                blackRatio * 100f,
                blackSamples,
            ),
        )

        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp, max = 230.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black)
                .border(1.dp, Hair, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (frameBitmap != null) {
                Image(
                    bitmap = frameBitmap.asImageBitmap(),
                    contentDescription = "Captured app preview",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    text = "No frames yet. Start capture, then pick an app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Text3,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        if (blackRatio > 0.9f && blackSamples >= 5) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Nearly every sampled frame is black. Likely a DRM/secure surface — " +
                    "the theater hand-off is required.",
                style = MaterialTheme.typography.bodySmall,
                color = Warn,
            )
        }
    }
}

@Composable
private fun SpikeCard(
    code: String,
    title: String,
    status: String,
    statusColor: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Ink1,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Hair),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = code,
                    style = MaterialTheme.typography.labelSmall,
                    color = Text3,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Text1,
                )
                Spacer(Modifier.weight(1f))
                StatusPill(status, statusColor)
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = CircleShape,
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Text2,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = Text1,
            fontWeight = FontWeight.Normal,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun XrCard(onEnterXr: () -> Unit) {
    var bridgeReady by remember { mutableStateOf(PrivilegeBridge.isReady()) }

    // Poll the bridge so the Enter XR button reflects pairing/connection immediately.
    LaunchedEffect(Unit) {
        while (true) {
            bridgeReady = PrivilegeBridge.isReady()
            delay(1_000L)
        }
    }

    SpikeCard(
        code = "XR",
        title = "XR passthrough + hand tracking",
        status = if (bridgeReady) "ready" else "passthrough only",
        statusColor = if (bridgeReady) Good else Warn,
    ) {
        Text(
            text = "Live camera passthrough as the background with the privileged hosted app " +
                "pinned as a floating panel in front of the viewer. Point with your index " +
                "fingertip, pinch to tap the panel/tiles, and pinch-drag to move or pin it.",
            style = MaterialTheme.typography.bodySmall,
            color = Text2,
        )
        Spacer(Modifier.height(10.dp))
        Button(onClick = onEnterXr) {
            Text("Enter XR")
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (bridgeReady) {
                "Shell bridge connected: hosted apps can launch onto their own display."
            } else {
                "Passthrough and hand tracking work now. Pair the embedded shell bridge " +
                    "above to pin real third-party apps."
            },
            style = MaterialTheme.typography.labelSmall,
            color = Text3,
        )
    }
}
