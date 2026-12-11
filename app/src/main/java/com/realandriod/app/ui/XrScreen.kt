package com.realandriod.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.realandriod.app.bridge.AndroidAppBridge
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.hands.HandState
import com.realandriod.app.hosting.HostedDisplayController
import com.realandriod.app.hosting.HostedDisplayState
import com.realandriod.app.ui.theme.Accent
import com.realandriod.app.ui.theme.Hair
import com.realandriod.app.ui.theme.Ink1
import com.realandriod.app.ui.theme.Text1
import com.realandriod.app.ui.theme.Text2
import com.realandriod.app.ui.theme.Text3
import androidx.compose.foundation.layout.width
import com.realandriod.app.xr.CameraXrBinder
import com.realandriod.app.xr.DrmApps
import com.realandriod.app.xr.LauncherState
import com.realandriod.app.xr.SpatialWindowManager
import com.realandriod.app.xr.SpatialWorld
import com.realandriod.app.xr.StereoRenderer
import com.realandriod.app.xr.TrackingService
import com.realandriod.app.xr.XrInteraction
import com.realandriod.app.xr.XrState
import com.realandriod.app.xr.XrView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * XR immersive surface.
 *
 * Live camera passthrough fills the background. ARCore owns the camera when it is available and
 * drives both 6DoF head tracking and hand detection; otherwise CameraX is bound and tracking falls
 * back to the IMU. Windows are world-locked quads managed by [SpatialWindowManager], and the
 * launcher is a palm-attached 3D panel from [LauncherState].
 */
@Composable
fun XrScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> hasCamera = granted }

    LaunchedEffect(Unit) {
        if (!hasCamera) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val cameraSurface = remember { mutableStateOf<SurfaceTexture?>(null) }
    var arCoreActive by remember { mutableStateOf(false) }

    val renderer = remember {
        StereoRenderer(context) { texture, isArCore ->
            cameraSurface.value = texture
            arCoreActive = isArCore
        }
    }
    val binder = remember {
        CameraXrBinder(context, lifecycleOwner) { geometry ->
            renderer.setPreviewGeometry(geometry)
        }
    }
    val view = remember {
        XrView(
            context = context,
            renderer = renderer,
            onPauseTracking = { renderer.requestPause() },
            onResumeTracking = { renderer.requestResume() },
        )
    }

    // Track RESUMED so camera/MediaPipe/VirtualDisplay are torn down the moment we lose focus.
    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner, view) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                    view.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    view.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            view.onResume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            view.onPause()
        }
    }

    // CameraX is the fallback only: ARCore owns the camera whenever it started successfully.
    LaunchedEffect(hasCamera, resumed, cameraSurface.value, arCoreActive) {
        val texture = cameraSurface.value
        if (texture == null || !hasCamera || !resumed || arCoreActive) {
            binder.stop()
            return@LaunchedEffect
        }
        val started = binder.start(texture) { message ->
            XrState.setStatus("Camera: $message")
        }
        if (started) XrState.setStatus("Passthrough live (IMU fallback)")
        // No stop() in a finally/cancellation path here. Compose cancels this effect before
        // launching the restarted one; a cleanup stop would then race the new binder.start() and
        // unbind the freshly bound camera, freezing the passthrough. The branch above and the
        // DisposableEffect below cover every real teardown path.
        awaitCancellation()
    }

    // Spatial tracking. Restored layouts are deliberately NOT relaunched here: silently starting
    // saved apps dropped Drive/Notes/Pay onto the phone's normal display. Apps now start only when
    // the user picks them; DRM apps go to Theater, everything else is hosted in XR.
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration) {
        // The IMU fallback remaps raw device axes onto the screen; keep that current if the phone
        // is turned the other way inside the headset.
        TrackingService.setDisplayRotation(context.display?.rotation ?: Surface.ROTATION_0)
    }

    LaunchedEffect(hasCamera, resumed) {
        if (!hasCamera || !resumed) {
            SpatialWorld.stopTracking()
            return@LaunchedEffect
        }
        SpatialWorld.startTracking(context)
        awaitCancellation()
    }

    // Discover the full launchable app catalogue once, with icons, off the main thread.
    LaunchedEffect(Unit) {
        val bridge = AndroidAppBridge(context)
        val apps = withContext(Dispatchers.IO) {
            bridge.discover().map { entry ->
                entry.copy(icon = bridge.icon(entry.packageName, 128))
            }
        }
        LauncherState.setApps(apps)
        XrState.setStatus("${apps.size} apps ready — open a palm to launch")
    }

    // Hand tracking → interaction loop.
    LaunchedEffect(Unit) {
        val interaction = XrInteraction(
            context = context,
            scope = scope,
            onLaunchApp = { packageName ->
                val label = LauncherState.apps.value
                    .firstOrNull { it.packageName == packageName }?.label ?: packageName
                if (DrmApps.isDrm(packageName)) {
                    // DRM surfaces cannot be captured. Hand off to the real phone display instead
                    // of spawning a panel that would render black.
                    val component = context.packageManager
                        .getLaunchIntentForPackage(packageName)?.component
                    if (component == null) {
                        XrState.setStatus("No launchable activity for $label")
                    } else {
                        XrState.setStatus("Theater: $label")
                        scope.launch {
                            PrivilegeBridge.shell(
                                "am start -n ${component.flattenToShortString()}",
                            ).onFailure {
                                XrState.setStatus("Theater failed: ${it.message}")
                            }
                        }
                    }
                    return@XrInteraction
                }
                val head = SpatialWorld.worldFrame.value.headPose
                val window = SpatialWindowManager.spawnInFront(packageName, label, head)
                HostedDisplayController.hostToImageReader(
                    context = context,
                    panelId = window.id,
                    packageName = packageName,
                    width = StereoRenderer.DISPLAY_WIDTH,
                    height = StereoRenderer.DISPLAY_HEIGHT,
                )
                XrState.setStatus("Launching $label…")
            },
        )
        HandState.frame.collect { frame ->
            if (frame != null) interaction.onHandFrame(frame)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            binder.stop()
            SpatialWorld.stopTracking()
            HostedDisplayController.stopAll()
            HandState.reset()
            LauncherState.reset()
            SpatialWindowManager.reset()
            XrState.reset()
        }
    }

    val pointer by XrState.pointer.collectAsStateWithLifecycle()
    val status by XrState.status.collectAsStateWithLifecycle()
    val hostedPackage by HostedDisplayState.packageName.collectAsStateWithLifecycle()
    val handFps by HandState.fps.collectAsStateWithLifecycle()
    val bridgeStatus by PrivilegeBridge.status.collectAsStateWithLifecycle()
    val trackingSource by SpatialWorld.worldFrame.collectAsStateWithLifecycle()

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())

        StatusHud(
            status = status,
            handFps = handFps,
            hostedPackage = hostedPackage,
            trackingLabel = trackingSource.source.name,
            tracking = trackingSource.isTracking,
            pointer = pointer,
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
        )

        Row(
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = { SpatialWorld.recenter() }) {
                Text("Recenter", color = Accent, fontSize = 12.sp)
            }
            TextButton(onClick = onExit) {
                Text("Exit", color = Text2, fontSize = 12.sp)
            }
        }

        if (!hasCamera) {
            CameraPermissionPrompt(
                onGrant = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (bridgeStatus.state != com.realandriod.app.bridge.BridgeState.READY) {
            Surface(
                color = Ink1,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Hair),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        "Passthrough is live",
                        style = MaterialTheme.typography.titleMedium,
                        color = Text1,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        "The embedded shell bridge is not connected, so new apps cannot be " +
                            "hosted yet. Tracking and the launcher keep working. Pair the bridge " +
                            "on the dashboard.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Text2,
                    )
                    Spacer(Modifier.size(12.dp))
                    Button(onClick = onExit) { Text("Back to dashboard") }
                }
            }
        }
    }
}

@Composable
private fun StatusHud(
    status: String,
    handFps: Float,
    hostedPackage: String?,
    trackingLabel: String,
    tracking: Boolean,
    pointer: com.realandriod.app.xr.PointerState,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Ink1.copy(alpha = 0.78f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Hair),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(status, color = Text1, fontSize = 11.sp)
            Text(
                "track $trackingLabel${if (tracking) " 6DoF" else " 3DoF"} · " +
                    "hands ${"%.1f".format(handFps)} fps · host ${hostedPackage ?: "—"}",
                color = Text3,
                fontSize = 10.sp,
            )
            if (pointer.visible) {
                Text(
                    if (pointer.pinching) "pinch" else "point",
                    color = if (pointer.dragging) Accent else Text3,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

@Composable
private fun CameraPermissionPrompt(onGrant: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = Ink1,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Hair),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text("Camera access needed", style = MaterialTheme.typography.titleMedium, color = Text1)
            Spacer(Modifier.size(8.dp))
            Text(
                "XR passthrough, head tracking and hand tracking use the camera.",
                style = MaterialTheme.typography.bodySmall,
                color = Text2,
            )
            Spacer(Modifier.size(12.dp))
            Button(onClick = onGrant) { Text("Grant camera") }
        }
    }
}
