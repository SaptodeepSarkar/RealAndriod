package com.realandriod.app.hands

import android.graphics.Bitmap
import android.media.Image

/**
 * Converts an ARCore camera image (YUV_420_888) into an ARGB bitmap for MediaPipe.
 *
 * ARCore only exposes camera frames as YUV images, so when ARCore owns the camera there is no
 * CameraX `ImageProxy` to reuse. This converter handles both planar and semi-planar layouts and
 * respects the per-plane row/pixel strides.
 */
object CameraImageConverter {

    fun toBitmap(image: Image): Bitmap {
        require(image.planes.size >= 3) { "Expected a YUV_420_888 image" }
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val yRowOffset = row * yRowStride
            val uvRowOffset = (row / 2)
            val uRowOffset = uvRowOffset * uRowStride
            val vRowOffset = uvRowOffset * vRowStride
            for (col in 0 until width) {
                val yIndex = yRowOffset + col * yPixelStride
                val uvCol = col / 2
                val uIndex = uRowOffset + uvCol * uPixelStride
                val vIndex = vRowOffset + uvCol * vPixelStride
                val y = yBuffer.get(yIndex).toInt() and 0xFF
                val u = (uBuffer.get(uIndex).toInt() and 0xFF) - 128
                val v = (vBuffer.get(vIndex).toInt() and 0xFF) - 128

                val r = (y + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (y - 0.344136f * u - 0.714136f * v).toInt().coerceIn(0, 255)
                val b = (y + 1.772f * u).toInt().coerceIn(0, 255)
                pixels[row * width + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
