package com.realandriod.app.xr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import com.realandriod.app.bridge.AppEntry
import com.realandriod.app.hands.HandDetectionFrame
import com.realandriod.app.hands.HandPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan

/** The current world pose of the palm-attached launcher, or null when it is hidden. */
data class LauncherPanel(
    val position: Vector3,
    val rotation: Quaternion,
    val widthMeters: Float,
    val heightMeters: Float,
    val columns: Int,
    val entries: List<AppEntry>,
)

/**
 * A palm-summoned 3D application launcher.
 *
 * Only the **left** hand raises it (matching the design: right hand points/clicks, left palm opens
 * the app menu). Handedness comes from MediaPipe, not from a wrist-position guess, so raising the
 * right hand no longer opens it.
 *
 * The launcher is pinned to the open palm. Monocular hand tracking has no true depth, so the palm
 * is unprojected along its camera ray at a depth estimated from the apparent palm width. That depth
 * is clamped to a comfortable arm's-length band and heavily smoothed, and the resulting world
 * position is passed through a sticky deadband so small hand tremor does not move the panel. The
 * result is a panel that visibly rides on the palm but stays still unless the hand really moves.
 *
 * It always faces the user, so turning the head never makes it sweep across the view.
 */
object LauncherState {

    /** Grid layout chosen from the app count; also stored on the panel for hit testing. */
    private var columns = 3

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps.asStateFlow()

    private val _bitmap = MutableStateFlow<Bitmap?>(null)
    val bitmap: StateFlow<Bitmap?> = _bitmap.asStateFlow()

    private val _panel = MutableStateFlow<LauncherPanel?>(null)
    val panel: StateFlow<LauncherPanel?> = _panel.asStateFlow()

    private val _highlighted = MutableStateFlow(-1)
    val highlighted: StateFlow<Int> = _highlighted.asStateFlow()

    // ---- Filtering state ----
    private var palmCenterX = Float.NaN
    private var palmCenterY = Float.NaN
    private var lastPalmSeenMs = 0L
    private var stableFrames = 0
    private var smoothPosition: Vector3? = null
    private var smoothRotation: Quaternion? = null
    private var palmDepth = Float.NaN

    /** Fallback depth when the palm width cannot be measured. */
    private const val FALLBACK_DEPTH_METERS = 0.45f
    /** Depth is clamped to a comfortable band so a bad width estimate cannot throw the panel. */
    private const val MIN_DEPTH_METERS = 0.28f
    private const val MAX_DEPTH_METERS = 0.85f
    /** Typical adult palm width (index MCP to pinky MCP), used to estimate depth. */
    private const val PALM_WIDTH_METERS = 0.085f
    /** Float the panel just above the palm so the hand does not cover it. */
    private const val PALM_UP_OFFSET_METERS = 0.06f

    private const val CENTER_ALPHA = 0.40f
    private const val DEPTH_ALPHA = 0.10f
    private const val POSITION_ALPHA = 0.12f
    private const val ROTATION_ALPHA = 0.12f
    /** Hand tremor below this distance (3 cm) never moves the panel. */
    private const val POSITION_DEADBAND_SQ = 0.0009f
    private const val SHOW_FRAMES = 2
    private const val HIDE_AFTER_MS = 350L

    /**
     * Publishes the app list and its prebuilt texture. Callers build the bitmap off the main
     * thread (it can be tens of megabytes for a full app drawer) and pass it in.
     */
    fun setApps(apps: List<AppEntry>, columns: Int, bitmap: Bitmap?) {
        this.columns = columns
        _apps.value = apps
        _bitmap.value = bitmap
        _highlighted.value = -1
    }

    /** Columns the grid uses for [count] apps. */
    fun columnsFor(count: Int): Int = chooseColumns(count)

    private fun chooseColumns(count: Int): Int = when {
        count <= 9 -> 3
        count <= 16 -> 4
        count <= 30 -> 5
        count <= 42 -> 6
        else -> 7
    }

    fun setHighlighted(index: Int) {
        _highlighted.value = index
    }

    /** Drops the launcher from the scene and forgets the filter state. The app list is kept. */
    fun hide() {
        _panel.value = null
        clearTracking()
    }

    fun reset() {
        _panel.value = null
        _apps.value = emptyList()
        _bitmap.value = null
        _highlighted.value = -1
        clearTracking()
    }

    private fun clearTracking() {
        palmCenterX = Float.NaN
        palmCenterY = Float.NaN
        palmDepth = Float.NaN
        stableFrames = 0
        smoothPosition = null
        smoothRotation = null
        _highlighted.value = -1
    }

    /**
     * Updates the launcher pose from a hand frame. Shows it while the **left** open palm is
     * visible and holds it briefly through detection dropouts.
     */
    fun updateFromHand(frame: HandDetectionFrame, headPose: XrPose, fovYDeg: Float = XrMath.FOV_Y_DEG) {
        val imageWidth = frame.imageWidth
        val imageHeight = frame.imageHeight
        if (imageWidth <= 0 || imageHeight <= 0) {
            hide()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val leftPalm = frame.hands.indices.firstOrNull { index ->
            val hand = frame.hands[index]
            hand.size >= 21 && isOpenPalm(hand) && isLeftHand(frame, index)
        }?.let { frame.hands[it] }
        if (leftPalm == null) {
            if (now - lastPalmSeenMs > HIDE_AFTER_MS) hide()
            return
        }
        lastPalmSeenMs = now
        stableFrames++

        val wrist = leftPalm[0]
        val indexMcp = leftPalm[5]
        val pinkyMcp = leftPalm[17]
        val rawCenterX = (wrist.x + indexMcp.x + pinkyMcp.x) / 3f
        val rawCenterY = (wrist.y + indexMcp.y + pinkyMcp.y) / 3f
        palmCenterX = ema(palmCenterX, rawCenterX, CENTER_ALPHA)
        palmCenterY = ema(palmCenterY, rawCenterY, CENTER_ALPHA)

        val aspect = imageWidth.toFloat() / imageHeight.toFloat()
        val tanHalfFov = tan(Math.toRadians(fovYDeg / 2.0)).toFloat()

        // Estimate depth from the apparent palm width. A wider palm means a closer hand. The
        // estimate is smoothed and clamped so a noisy frame cannot yank the panel to the face or
        // off into space.
        val palmSpan = hypot(indexMcp.x - pinkyMcp.x, indexMcp.y - pinkyMcp.y)
        val rawDepth = if (palmSpan > 1e-4f) {
            (PALM_WIDTH_METERS / (palmSpan * 2f * tanHalfFov * aspect))
                .coerceIn(MIN_DEPTH_METERS, MAX_DEPTH_METERS)
        } else {
            FALLBACK_DEPTH_METERS
        }
        palmDepth = ema(palmDepth, rawDepth, DEPTH_ALPHA)

        // Unproject the smoothed palm centre along the camera ray and pin the panel just above it.
        val local = Vector3(
            (palmCenterX * 2f - 1f) * aspect * tanHalfFov,
            (1f - palmCenterY * 2f) * tanHalfFov,
            -1f,
        )
        val up = headPose.rotation * Vector3(0f, 1f, 0f)
        val rawPosition = headPose.position +
            unit(headPose.rotation * local) * palmDepth +
            up * PALM_UP_OFFSET_METERS

        // Sticky smoothing: ignore tremor inside the deadband, otherwise ease toward the hand.
        val position = smoothPosition?.let { previous -> smooth(previous, rawPosition) } ?: rawPosition
        smoothPosition = position

        val targetRotation = SpatialWindowManager.facingOrientation(position, headPose.position)
        val rotation = smoothRotation?.let { previous ->
            XrTransforms.slerp(previous, targetRotation, ROTATION_ALPHA)
        } ?: targetRotation
        smoothRotation = rotation

        // Wait for a couple of detections so a single false positive cannot pop it in.
        if (_panel.value == null && stableFrames < SHOW_FRAMES) return

        val width = panelWidth()
        val bitmapValue = _bitmap.value
        val aspectBitmap = if (bitmapValue != null && bitmapValue.width > 0) {
            bitmapValue.height.toFloat() / bitmapValue.width.toFloat()
        } else {
            rows(_apps.value.size).toFloat() / columns.toFloat()
        }
        _panel.value = LauncherPanel(
            position = position,
            rotation = rotation,
            widthMeters = width,
            heightMeters = width * aspectBitmap,
            columns = columns,
            entries = _apps.value,
        )
    }

    /** True when the hand at [index] is the user's left hand. */
    private fun isLeftHand(frame: HandDetectionFrame, index: Int): Boolean {
        // MediaPipe labels are the subject's own hands, so this needs no mirror correction and no
        // wrist-position guess (that guess is what let a right hand on the left side open it).
        return HandSelection.isLeft(frame.handedness, index)
    }

    /** Maps normalized launcher-surface coordinates to an app index, or -1. */
    fun indexAt(u: Float, v: Float): Int {
        val panel = _panel.value ?: return -1
        if (panel.entries.isEmpty()) return -1
        val panelColumns = panel.columns.coerceAtLeast(1)
        val panelRows = ceil(panel.entries.size.toFloat() / panelColumns).toInt().coerceAtLeast(1)
        if (u !in 0f..1f || v !in 0f..1f) return -1
        val column = (u * panelColumns).toInt().coerceIn(0, panelColumns - 1)
        val row = (v * panelRows).toInt().coerceIn(0, panelRows - 1)
        val index = row * panelColumns + column
        return if (index in panel.entries.indices) index else -1
    }

    fun rows(count: Int = _apps.value.size): Int =
        if (count <= 0) 1 else ceil(count.toFloat() / columns).toInt()

    private fun panelWidth(): Float = (columns * 0.032f).coerceIn(0.18f, 0.30f)

    private fun ema(previous: Float, current: Float, alpha: Float): Float =
        if (previous.isNaN()) current else previous + (current - previous) * alpha

    private fun unit(v: Vector3): Vector3 {
        val length = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        if (length < 1e-6f) return Vector3(0f, 0f, -1f)
        return Vector3(v.x / length, v.y / length, v.z / length)
    }

    /** Smooths a world-space position, but snaps inside a small deadband to kill jitter. */
    private fun smooth(previous: Vector3, current: Vector3): Vector3 {
        val dx = current.x - previous.x
        val dy = current.y - previous.y
        val dz = current.z - previous.z
        if (dx * dx + dy * dy + dz * dz < POSITION_DEADBAND_SQ) return previous
        return Vector3(
            previous.x + dx * POSITION_ALPHA,
            previous.y + dy * POSITION_ALPHA,
            previous.z + dz * POSITION_ALPHA,
        )
    }

    private fun isOpenPalm(hand: List<HandPoint>): Boolean {
        val wrist = hand[0]
        fun extended(tip: Int, pip: Int): Boolean {
            val tipDistance = hypot(hand[tip].x - wrist.x, hand[tip].y - wrist.y)
            val pipDistance = hypot(hand[pip].x - wrist.x, hand[pip].y - wrist.y)
            return tipDistance > pipDistance * 1.1f
        }
        val extendedCount = listOf(
            extended(8, 6),
            extended(12, 10),
            extended(16, 14),
            extended(20, 18),
        ).count { it }
        return extendedCount >= 3
    }
}

/** Renders the launcher's icon grid into a single texture. */
object LauncherTextureBuilder {

    private const val CELL_PX = 200
    private const val ICON_PX = 128
    private const val LABEL_TEXT_PX = 26f

    fun build(apps: List<AppEntry>, columns: Int = 3): Bitmap? {
        if (apps.isEmpty() || columns <= 0) return null
        val rows = ceil(apps.size.toFloat() / columns).toInt().coerceAtLeast(1)
        val width = columns * CELL_PX
        val height = rows * CELL_PX
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.argb(225, 18, 21, 27))

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 32, 37, 46)
            style = Paint.Style.FILL
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 232, 236, 242)
            textSize = LABEL_TEXT_PX
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        apps.forEachIndexed { index, entry ->
            val column = index % columns
            val row = index / columns
            val left = column * CELL_PX.toFloat()
            val top = row * CELL_PX.toFloat()
            val inset = 16f
            canvas.drawRoundRect(
                RectF(left + inset, top + inset, left + CELL_PX - inset, top + CELL_PX - inset),
                28f,
                28f,
                cellPaint,
            )
            val icon = entry.icon
            val iconLeft = left + (CELL_PX - ICON_PX) / 2f
            val iconTop = top + 24f
            if (icon != null) {
                // Draw into the destination rect instead of allocating a scaled copy per icon.
                canvas.drawBitmap(
                    icon,
                    null,
                    RectF(iconLeft, iconTop, iconLeft + ICON_PX, iconTop + ICON_PX),
                    iconPaint,
                )
            } else {
                canvas.drawCircle(
                    left + CELL_PX / 2f,
                    iconTop + ICON_PX / 2f,
                    ICON_PX / 2.6f,
                    cellPaint,
                )
            }
            val label = entry.label.take(18)
            canvas.drawText(label, left + CELL_PX / 2f, top + CELL_PX - 28f, labelPaint)
        }
        return bitmap
    }
}
