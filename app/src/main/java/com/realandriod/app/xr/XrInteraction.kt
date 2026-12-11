package com.realandriod.app.xr

import android.content.Context
import android.os.SystemClock
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.hands.HandDetectionFrame
import com.realandriod.app.hands.HandPoint
import com.realandriod.app.hosting.HostedDisplayController
import com.realandriod.app.hosting.HostedDisplayState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Hand interaction in world space.
 *
 * The old controller treated the fingertip as a 2D screen pointer and hit-tested windows with
 * screen rectangles at a fixed depth. That cannot work once windows are independently rotated and
 * placed. Instead:
 *  - the fingertip landmark is turned into a world-space ray from the head,
 *  - [SpatialWindowManager.hitTest] intersects that ray with each window's actual plane and
 *    bounds,
 *  - a pinch grabs the window and drags it on its own plane,
 *  - a pinch over the palm launcher picks the app under the fingertip.
 *
 * The launcher itself is kept up to date by [LauncherState] from the same hand frame.
 */
class XrInteraction(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Called when the user pinches a launcher icon. */
    private val onLaunchApp: (String) -> Unit = {},
) {
    private var wasPinching = false
    private var pinchStartMs = 0L
    private var dragWindowId: String? = null
    private var dragLastPoint: Vector3? = null
    private var dragDistance = 0f
    private var pendingLaunch: AppEntryRef? = null
    private var pressHit: SurfaceHit? = null

    private val pinchEnterThreshold = 0.055f
    private val pinchExitThreshold = 0.085f
    private val dragThresholdMeters = 0.01f
    private val dragDeadbandMeters = 0.004f
    private val shortPressMaxMs = 700L

    private data class AppEntryRef(val packageName: String, val label: String)

    fun reset() {
        wasPinching = false
        dragWindowId = null
        dragLastPoint = null
        dragDistance = 0f
        pendingLaunch = null
        LauncherState.hide()
        XrState.setPointer(PointerState())
    }

    fun onHandFrame(frame: HandDetectionFrame) {
        val headPose = SpatialWorld.worldFrame.value.headPose
        val imageWidth = frame.imageWidth
        val imageHeight = frame.imageHeight
        if (imageWidth <= 0 || imageHeight <= 0) {
            reset()
            return
        }
        val aspect = imageWidth.toFloat() / imageHeight.toFloat()
        val tanHalfFov = tan(Math.toRadians(XrMath.FOV_Y_DEG / 2.0)).toFloat()

        // Keep the palm launcher attached to an open palm every frame.
        LauncherState.updateFromHand(frame, headPose)

        // The right hand points and clicks; the left palm only summons the launcher. Pick the
        // right hand by MediaPipe handedness instead of trusting array order, which is arbitrary
        // when two hands are visible.
        val hand = pointerHand(frame)
        if (hand == null || hand.size < 21) {
            finishPinch(now = SystemClock.elapsedRealtime())
            wasPinching = false
            XrState.setPointer(PointerState())
            return
        }

        val index = hand[8]
        val thumb = hand[4]
        val ray = rayForLandmark(index, aspect, tanHalfFov, headPose)

        val pinchDistance = hypot(thumb.x - index.x, thumb.y - index.y)
        // Hysteresis: enter a pinch on a close gap and only exit on a clearly open one, so a
        // borderline pinch does not flicker on/off every frame and break drags.
        val pinchThreshold = if (wasPinching) pinchExitThreshold else pinchEnterThreshold
        val pinching = pinchDistance < pinchThreshold
        val now = SystemClock.elapsedRealtime()

        val windowHit = SpatialWindowManager.hitTest(ray.first, ray.second)
        val launcherHit = hitLauncher(ray.first, ray.second)
        val launcherIndex = launcherHit?.let { LauncherState.indexAt(it.u, it.v) } ?: -1

        if (pinching && !wasPinching) {
            pinchStartMs = now
            dragWindowId = null
            dragLastPoint = null
            dragDistance = 0f
            pendingLaunch = null
            pressHit = windowHit
            when {
                launcherIndex >= 0 -> {
                    val entry = LauncherState.panel.value?.entries?.getOrNull(launcherIndex)
                    if (entry != null) {
                        pendingLaunch = AppEntryRef(entry.packageName, entry.label)
                        LauncherState.setHighlighted(launcherIndex)
                    }
                }
                // The launcher is in front of the scene; pinching its background must not grab a
                // window behind it.
                launcherHit != null -> Unit
                windowHit != null -> {
                    dragWindowId = windowHit.window.id
                    dragLastPoint = windowHit.worldPoint
                    SpatialWindowManager.focus(windowHit.window.id)
                }
            }
        } else if (pinching && wasPinching) {
            val windowId = dragWindowId
            if (windowId != null) {
                val window = SpatialWindowManager.get(windowId)
                if (window != null) {
                    val current = planePoint(
                        ray.first,
                        ray.second,
                        window.position,
                        window.normal(),
                    )
                    val last = dragLastPoint
                    if (current != null && last != null) {
                        val delta = current - last
                        // Deadband the per-frame motion: ray/landmark jitter below a few millimetres
                        // is ignored, and real motion is damped slightly so drags stay calm.
                        if (delta.length() > dragDeadbandMeters) {
                            dragDistance += delta.length()
                            if (dragDistance > dragThresholdMeters) {
                                SpatialWindowManager.moveBy(windowId, delta * 0.85f)
                            }
                            dragLastPoint = current
                        }
                    }
                }
            }
        } else if (!pinching && wasPinching) {
            finishPinch(now)
        }

        wasPinching = pinching

        XrState.setPointer(
            PointerState(
                visible = true,
                pinching = pinching,
                dragging = dragWindowId != null && dragDistance > dragThresholdMeters,
                handCount = frame.hands.size,
                leftPalmVisible = LauncherState.panel.value != null,
            ),
        )
    }

    private fun finishPinch(now: Long) {
        val duration = now - pinchStartMs
        val launch = pendingLaunch
        val windowId = dragWindowId
        val drag = dragDistance
        val hit = pressHit
        when {
            launch != null && duration < shortPressMaxMs -> {
                XrState.setStatus("Launching ${launch.label}…")
                onLaunchApp(launch.packageName)
            }
            windowId != null && drag <= dragThresholdMeters -> {
                tapWindow(windowId, hit)
            }
            windowId != null -> {
                XrState.setStatus("Window moved")
            }
        }
        pendingLaunch = null
        dragWindowId = null
        dragLastPoint = null
        dragDistance = 0f
        pressHit = null
        LauncherState.setHighlighted(-1)
    }

    /**
     * Returns the right hand, or null when only the left hand is visible. If MediaPipe returned no
     * labels at all (older model/empty classification) fall back to the first hand so tracking
     * still works.
     */
    private fun pointerHand(frame: HandDetectionFrame): List<HandPoint>? {
        val labelled = frame.hands.indices.firstOrNull { index ->
            frame.handedness.getOrNull(index) == "Right"
        }
        if (labelled != null) return frame.hands.getOrNull(labelled)
        val hasAnyLabel = frame.handedness.any { it.isNotBlank() }
        return if (hasAnyLabel) null else frame.hands.firstOrNull()
    }

    /** Ray from the head through a hand landmark, using the camera's vertical FOV. */
    private fun rayForLandmark(
        point: HandPoint,
        aspect: Float,
        tanHalfFov: Float,
        headPose: XrPose,
    ): Pair<Vector3, Vector3> {
        val local = Vector3(
            (point.x * 2f - 1f) * aspect * tanHalfFov,
            (1f - point.y * 2f) * tanHalfFov,
            -1f,
        )
        val worldDirection = unit(headPose.rotation * local)
        return headPose.position to worldDirection
    }

    private fun hitLauncher(origin: Vector3, direction: Vector3): SurfaceHit? {
        val panel = LauncherState.panel.value ?: return null
        val window = SpatialWindow(
            id = "launcher",
            position = panel.position,
            rotation = panel.rotation,
            widthMeters = panel.widthMeters,
            heightMeters = panel.heightMeters,
        )
        return window.intersect(origin, direction)
    }

    /**
     * Taps the hosted display under the fingertip. The tap position comes from the ray's surface
     * coordinates, so it works for a rotated, off-axis window.
     */
    private fun tapWindow(windowId: String, hit: SurfaceHit?) {
        if (SpatialWindowManager.get(windowId) == null) return
        val displayId = HostedDisplayController.getDisplayId(windowId) ?: return
        val width = HostedDisplayState.panelWidth(windowId).coerceAtLeast(1)
        val height = HostedDisplayState.panelHeight(windowId).coerceAtLeast(1)
        val u = hit?.u ?: 0.5f
        val v = hit?.v ?: 0.5f
        val px = (u * width).toInt().coerceIn(0, width - 1)
        val py = (v * height).toInt().coerceIn(0, height - 1)
        scope.launch(Dispatchers.IO) {
            PrivilegeBridge.tapOnDisplay(displayId, px, py)
                .onSuccess { XrState.setStatus("Tap → $px,$py") }
                .onFailure { XrState.setStatus("Tap failed: ${it.message}") }
        }
    }

    private fun planePoint(
        origin: Vector3,
        direction: Vector3,
        planePoint: Vector3,
        normal: Vector3,
    ): Vector3? {
        val denominator = dot(direction, normal)
        if (abs(denominator) < 1e-5f) return null
        val t = dot(planePoint - origin, normal) / denominator
        if (t <= 0f) return null
        return origin + direction * t
    }

    private fun unit(v: Vector3): Vector3 {
        val length = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        if (length < 1e-6f) return Vector3(0f, 0f, -1f)
        return Vector3(v.x / length, v.y / length, v.z / length)
    }

    private fun dot(a: Vector3, b: Vector3): Float = a.x * b.x + a.y * b.y + a.z * b.z
}
