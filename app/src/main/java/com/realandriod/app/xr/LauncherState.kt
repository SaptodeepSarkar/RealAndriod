package com.realandriod.app.xr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.realandriod.app.bridge.AppEntry
import com.realandriod.app.hands.HandDetectionFrame
import com.realandriod.app.hands.HandPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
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
 * A palm-tracked 3D application launcher.
 *
 * The launcher is a textured panel attached to the user's palm. It is not a Compose overlay and
 * not positioned in screen pixels: [updateFromHand] derives a real palm pose from the MediaPipe
 * landmarks and a depth estimate from the apparent palm width, then smooths it.
 *
 * Pocket XR draws a similar launcher in-scene (`LauncherGl`); this is an independent
 * implementation with a single generated texture instead of per-icon meshes.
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

    private var smoothPosition: Vector3? = null
    private var smoothRotation: Quaternion? = null

    fun setApps(apps: List<AppEntry>) {
        columns = chooseColumns(apps.size)
        _apps.value = apps
        _bitmap.value = LauncherTextureBuilder.build(apps, columns)
        _highlighted.value = -1
    }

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

    /** Drops the launcher from the scene. The app list and texture are kept. */
    fun hide() {
        _panel.value = null
        smoothPosition = null
        smoothRotation = null
        _highlighted.value = -1
    }

    fun reset() {
        _panel.value = null
        _apps.value = emptyList()
        _bitmap.value = null
        _highlighted.value = -1
        smoothPosition = null
        smoothRotation = null
    }

    /**
     * Updates the launcher pose from a hand frame. Shows it while an open palm is visible and
     * hides it otherwise.
     *
     * @param fovYDeg vertical camera field of view used to turn image-space landmarks into rays.
     */
    fun updateFromHand(frame: HandDetectionFrame, headPose: XrPose, fovYDeg: Float = XrMath.FOV_Y_DEG) {
        val imageWidth = frame.imageWidth
        val imageHeight = frame.imageHeight
        if (imageWidth <= 0 || imageHeight <= 0) {
            hide()
            return
        }
        val aspect = imageWidth.toFloat() / imageHeight.toFloat()
        val tanHalfFov = tan(Math.toRadians(fovYDeg / 2.0)).toFloat()

        val openPalm = frame.hands.firstOrNull { hand -> hand.size >= 21 && isOpenPalm(hand) }
        if (openPalm == null) {
            hide()
            return
        }

        val wrist = openPalm[0]
        val indexMcp = openPalm[5]
        val pinkyMcp = openPalm[17]
        val palmCenter = HandPoint(
            x = (wrist.x + indexMcp.x + pinkyMcp.x) / 3f,
            y = (wrist.y + indexMcp.y + pinkyMcp.y) / 3f,
        )

        val centerDir = landmarkDirection(palmCenter, aspect, tanHalfFov)
        val worldDir = (headPose.rotation * centerDir).let { normalize(it) }

        // Apparent palm width: index MCP to pinky MCP. Average adult palm width is ~0.08 m.
        val palmFraction = abs(indexMcp.x - pinkyMcp.x).coerceAtLeast(0.015f)
        val distance = (0.08f / (2f * palmFraction * tanHalfFov * aspect))
            .coerceIn(0.28f, 0.85f)
        val position = headPose.position + worldDir * distance

        val rotation = SpatialWindowManager.facingOrientation(position, headPose.position)
        val filteredPosition = smoothPosition?.let { previous ->
            lerp(previous, position, 0.35f)
        } ?: position
        val filteredRotation = smoothRotation?.let { previous ->
            XrTransforms.slerp(previous, rotation, 0.35f)
        } ?: rotation
        smoothPosition = filteredPosition
        smoothRotation = filteredRotation

        val bitmap = _bitmap.value
        val rowsForBitmap = rows(_apps.value.size)
        // One grid cell is roughly 6 cm wide, so the panel grows with the number of columns.
        val width = (columns * 0.06f).coerceIn(0.30f, 0.62f)
        val aspectBitmap = if (bitmap != null && bitmap.width > 0) {
            bitmap.height.toFloat() / bitmap.width.toFloat()
        } else {
            rowsForBitmap.toFloat() / columns.toFloat()
        }
        _panel.value = LauncherPanel(
            position = filteredPosition,
            rotation = filteredRotation,
            widthMeters = width,
            heightMeters = width * aspectBitmap,
            columns = columns,
            entries = _apps.value,
        )
    }

    /** Maps normalized launcher-surface coordinates to an app index, or -1. */
    fun indexAt(u: Float, v: Float): Int {
        val panel = _panel.value ?: return -1
        if (panel.entries.isEmpty()) return -1
        val rows = rows(panel.entries.size)
        if (u !in 0f..1f || v !in 0f..1f) return -1
        val column = (u * panel.columns).toInt().coerceIn(0, panel.columns - 1)
        val row = (v * rows).toInt().coerceIn(0, rows - 1)
        val index = row * panel.columns + column
        return if (index in panel.entries.indices) index else -1
    }

    fun rows(count: Int = _apps.value.size): Int =
        if (count <= 0) 1 else ceil(count.toFloat() / columns).toInt()

    private fun landmarkDirection(point: HandPoint, aspect: Float, tanHalfFov: Float): Vector3 {
        val x = (point.x * 2f - 1f) * aspect * tanHalfFov
        val y = (1f - point.y * 2f) * tanHalfFov
        return Vector3(x, y, -1f)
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

    private fun normalize(v: Vector3): Vector3 {
        val length = v.length()
        if (length < 1e-6f) return Vector3(0f, 0f, -1f)
        return Vector3(v.x / length, v.y / length, v.z / length)
    }

    private fun lerp(a: Vector3, b: Vector3, t: Float): Vector3 = Vector3(
        a.x + (b.x - a.x) * t,
        a.y + (b.y - a.y) * t,
        a.z + (b.z - a.z) * t,
    )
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
                canvas.drawBitmap(
                    Bitmap.createScaledBitmap(icon, ICON_PX, ICON_PX, true),
                    iconLeft,
                    iconTop,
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
