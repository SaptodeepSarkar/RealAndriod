package com.realandriod.app.xr

import kotlin.math.tan

/**
 * Shared geometry for the XR scene. Each hosted-app panel is a flat quad parallel to the camera
 * at its own depth, so its projection stays an axis-aligned rectangle. The renderer uses these
 * same numbers to place the quad and the hand controller uses them to hit-test it.
 */
object XrMath {

    const val FOV_Y_DEG = 60f
    const val PANEL_Z = -2.0f

    /** Default world-space size of the hosted panel (16:9 at scale 1). */
    const val PANEL_WIDTH = 2.0f
    const val PANEL_HEIGHT = 1.125f

    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    /** Half-extents (width, height) of the view frustum at depth [z], in world units. */
    fun worldHalfExtentsAtZ(viewWidth: Int, viewHeight: Int, z: Float): Pair<Float, Float> {
        val halfHeight = tan(Math.toRadians(FOV_Y_DEG / 2.0)).toFloat() * -z
        val aspect = viewWidth.toFloat() / viewHeight.toFloat()
        return (halfHeight * aspect) to halfHeight
    }

    /** Half-extents (width, height) of the view frustum at the panel depth, in world units. */
    fun worldHalfExtents(viewWidth: Int, viewHeight: Int): Pair<Float, Float> =
        worldHalfExtentsAtZ(viewWidth, viewHeight, PANEL_Z)

    fun panelScreenRect(
        viewWidth: Int,
        viewHeight: Int,
        offsetX: Float,
        offsetY: Float,
        scale: Float,
        z: Float = PANEL_Z,
    ): Rect {
        val (halfW, halfH) = worldHalfExtentsAtZ(viewWidth, viewHeight, z)
        val cx = offsetX / halfW
        val cy = offsetY / halfH
        val hx = (PANEL_WIDTH * scale / 2f) / halfW
        val hy = (PANEL_HEIGHT * scale / 2f) / halfH

        val left = ndcToPxX(cx - hx, viewWidth)
        val right = ndcToPxX(cx + hx, viewWidth)
        val top = ndcToPxY(cy + hy, viewHeight)
        val bottom = ndcToPxY(cy - hy, viewHeight)
        return Rect(left, top, right, bottom)
    }

    /** Compute the screen rect for a panel at the specific depth [offsetZ]. */
    fun panelScreenRectAtZ(
        viewWidth: Int,
        viewHeight: Int,
        offsetX: Float,
        offsetY: Float,
        offsetZ: Float,
        scale: Float,
    ): Rect = panelScreenRect(viewWidth, viewHeight, offsetX, offsetY, scale, offsetZ)

    /** Map a screen point inside [rect] to normalized UV (0..1, top-left origin). */
    fun screenToUv(rect: Rect, x: Float, y: Float): Pair<Float, Float>? {
        if (!rect.contains(x, y) || rect.width <= 0f || rect.height <= 0f) return null
        return ((x - rect.left) / rect.width) to ((y - rect.top) / rect.height)
    }

    /** Convert a screen-space pixel delta into a world-space delta at depth [offsetZ]. */
    fun screenDeltaToWorldAtZ(
        dxPx: Float,
        dyPx: Float,
        viewWidth: Int,
        viewHeight: Int,
        offsetZ: Float,
    ): Pair<Float, Float> {
        val (halfW, halfH) = worldHalfExtentsAtZ(viewWidth, viewHeight, offsetZ)
        val dx = dxPx / viewWidth.toFloat() * 2f * halfW
        val dy = -dyPx / viewHeight.toFloat() * 2f * halfH
        return dx to dy
    }

    /** Convert a screen-space pixel delta into a world-space delta at the panel depth. */
    fun screenDeltaToWorld(
        dxPx: Float,
        dyPx: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): Pair<Float, Float> =
        screenDeltaToWorldAtZ(dxPx, dyPx, viewWidth, viewHeight, PANEL_Z)

    private fun ndcToPxX(ndc: Float, width: Int): Float = (ndc * 0.5f + 0.5f) * width
    private fun ndcToPxY(ndc: Float, height: Int): Float = (1f - (ndc * 0.5f + 0.5f)) * height
}
