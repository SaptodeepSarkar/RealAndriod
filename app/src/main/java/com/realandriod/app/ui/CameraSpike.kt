package com.realandriod.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.realandriod.app.hands.HandAnalyzer
import com.realandriod.app.hands.HandDetectionFrame
import com.realandriod.app.hands.HandState
import com.realandriod.app.hands.HandTracker
import com.realandriod.app.ui.theme.Accent
import com.realandriod.app.ui.theme.Bad
import com.realandriod.app.ui.theme.Good
import com.realandriod.app.ui.theme.Hair
import com.realandriod.app.ui.theme.Ink1
import com.realandriod.app.ui.theme.Text1
import com.realandriod.app.ui.theme.Text2
import com.realandriod.app.ui.theme.Text3
import com.realandriod.app.ui.theme.Warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Real camera passthrough (back camera) with live MediaPipe hand tracking drawn on top.
 * This replaces the earlier synthetic MediaPipe benchmark: every detection here is on a
 * real CameraX frame.
 */
@Composable
fun CameraSpikeCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val frame by HandState.frame.collectAsStateWithLifecycle()
    val fps by HandState.fps.collectAsStateWithLifecycle()
    val running by HandState.running.collectAsStateWithLifecycle()
    val detectionError by HandState.error.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (!granted) cameraError = "Camera permission was denied."
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val handCount = frame?.hands?.size ?: 0
    val status = when {
        !hasPermission -> "permission"
        cameraError != null -> "error"
        running -> if (handCount > 0) "tracking" else "live"
        else -> "starting"
    }
    val statusColor = when (status) {
        "tracking" -> Good
        "live" -> Accent
        "error", "permission" -> Bad
        else -> Text3
    }

    Surface(
        color = Ink1,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Hair),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CAM", style = MaterialTheme.typography.labelSmall, color = Text3)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Camera & hand tracking",
                    style = MaterialTheme.typography.titleMedium,
                    color = Text1,
                )
                Spacer(Modifier.weight(1f))
                Surface(color = statusColor.copy(alpha = 0.12f), shape = CircleShape) {
                    Text(
                        text = status,
                        color = statusColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Live back-camera feed. MediaPipe finds hands on each frame and draws the " +
                    "landmarks here. Hold a hand up in front of the lens.",
                style = MaterialTheme.typography.bodySmall,
                color = Text2,
            )
            Spacer(Modifier.height(10.dp))

            if (!hasPermission) {
                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("Grant camera")
                }
            } else {
                CameraPreviewBox(
                    frame = frame,
                    onError = { cameraError = it },
                )
            }

            if (cameraError != null) {
                Spacer(Modifier.height(8.dp))
                Text(cameraError!!, style = MaterialTheme.typography.bodySmall, color = Bad)
            }
            if (detectionError != null) {
                Spacer(Modifier.height(8.dp))
                Text(detectionError!!, style = MaterialTheme.typography.bodySmall, color = Bad)
            }

            Spacer(Modifier.height(10.dp))
            InfoLine("Hands now", handCount.toString(), if (handCount > 0) Good else Text1)
            InfoLine("Detection", String.format(Locale.US, "%.1f fps", fps), Text1)
            InfoLine(
                "Inference",
                frame?.let { String.format(Locale.US, "%.1f ms", it.inferenceMs) } ?: "—",
                Text1,
            )
            InfoLine("Source", "back camera · CameraX", Text2)
        }
    }
}

@Composable
private fun CameraPreviewBox(
    frame: HandDetectionFrame?,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val trackerRef = remember { mutableStateOf<HandTracker?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            HandState.setRunning(false)
            runCatching { trackerRef.value?.close() }
            trackerRef.value = null
            executor.shutdown()
        }
    }

    LaunchedEffect(Unit) {
        try {
            val provider = withContext(Dispatchers.IO) {
                ProcessCameraProvider.getInstance(context).get()
            }
            val tracker = withContext(Dispatchers.Default) { HandTracker(context) }
            trackerRef.value = tracker

            val preview = Preview.Builder().build().apply {
                setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .apply { setAnalyzer(executor, HandAnalyzer(tracker)) }

            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis,
            )
            HandState.setRunning(true)
        } catch (error: Throwable) {
            HandState.setRunning(false)
            HandState.setError(error.message ?: error.javaClass.simpleName)
            onError(error.message ?: error.javaClass.simpleName)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .border(1.dp, Hair, RoundedCornerShape(10.dp)),
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )
        HandOverlay(frame = frame, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun HandOverlay(frame: HandDetectionFrame?, modifier: Modifier = Modifier) {
    if (frame == null || frame.hands.isEmpty()) return

    Canvas(modifier = modifier) {
        val imageW = frame.imageWidth.toFloat()
        val imageH = frame.imageHeight.toFloat()
        if (imageW <= 0f || imageH <= 0f) return@Canvas

        // ContentScale.Fit mapping: scale to fit the frame inside the canvas, centered.
        val scale = min(size.width / imageW, size.height / imageH)
        val drawnW = imageW * scale
        val drawnH = imageH * scale
        val offsetX = (size.width - drawnW) / 2f
        val offsetY = (size.height - drawnH) / 2f

        fun px(x: Float) = offsetX + x * drawnW
        fun py(y: Float) = offsetY + y * drawnH

        val pointRadius = 3.5.dp.toPx()
        val jointColor = Good

        for (hand in frame.hands) {
            // Draw the palm/finger skeleton first.
            for ((a, b) in HAND_CONNECTIONS) {
                if (a >= hand.size || b >= hand.size) continue
                drawLine(
                    color = jointColor.copy(alpha = 0.85f),
                    start = androidx.compose.ui.geometry.Offset(px(hand[a].x), py(hand[a].y)),
                    end = androidx.compose.ui.geometry.Offset(px(hand[b].x), py(hand[b].y)),
                    strokeWidth = 2.dp.toPx(),
                )
            }
            for (point in hand) {
                drawCircle(
                    color = Accent,
                    radius = pointRadius,
                    center = androidx.compose.ui.geometry.Offset(px(point.x), py(point.y)),
                )
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Text2)
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = valueColor,
            fontWeight = FontWeight.Normal,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/** MediaPipe hand landmark connections (21-point hand model). */
private val HAND_CONNECTIONS = listOf(
    0 to 1, 1 to 2, 2 to 3, 3 to 4,
    0 to 5, 5 to 6, 6 to 7, 7 to 8,
    0 to 9, 9 to 10, 10 to 11, 11 to 12,
    0 to 13, 13 to 14, 14 to 15, 15 to 16,
    0 to 17, 17 to 18, 18 to 19, 19 to 20,
    5 to 9, 9 to 13, 13 to 17,
)
