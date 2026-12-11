package com.realandriod.app.hands

import android.graphics.Bitmap
import android.media.Image
import kotlin.math.max

/**
 * Converts an ARCore camera image (YUV_420_888) into an ARGB bitmap for MediaPipe.
 *
 * ARCore only exposes camera frames as YUV images, so when ARCore owns the camera there is no
 * CameraX `ImageProxy` to reuse. This converter handles both planar and semi-planar layouts and
 * respects the per-plane row/pixel strides.
 *
 * **Why the copy step exists:** an ARCore `Image` is only valid until the next
 * `Session.update()`. Reading it later from a worker thread is a use-after-free (it crashed with
 * SIGSEGV inside `DirectByteBuffer.get`). [copyForHands] copies the raw plane bytes on the render
 * thread and hands back only owned arrays; the caller must close the `Image` right after.
 */
object CameraImageConverter {

    /** Owned copy of one YUV_420_888 frame. Safe to keep after the ARCore `Image` is closed. */
    class CopiedYuv(
        val width: Int,
        val height: Int,
        val y: ByteArray,
        val yRowStride: Int,
        val yPixelStride: Int,
        val u: ByteArray,
        val uRowStride: Int,
        val uPixelStride: Int,
        val v: ByteArray,
        val vRowStride: Int,
        val vPixelStride: Int,
    )

    /**
     * Copies the plane bytes of [image] into owned arrays. Call on the render thread, then close
     * the image immediately. This is a bulk row copy, not a per-pixel conversion, so it is cheap.
     */
    fun copyForHands(image: Image): CopiedYuv {
        require(image.planes.size >= 3) { "Expected a YUV_420_888 image" }
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val chromaRows = (height + 1) / 2
        return CopiedYuv(
            width = width,
            height = height,
            y = copyPlane(yPlane, height),
            yRowStride = yPlane.rowStride,
            yPixelStride = yPlane.pixelStride,
            u = copyPlane(uPlane, chromaRows),
            uRowStride = uPlane.rowStride,
            uPixelStride = uPlane.pixelStride,
            v = copyPlane(vPlane, chromaRows),
            vRowStride = vPlane.rowStride,
            vPixelStride = vPlane.pixelStride,
        )
    }

    /**
     * Converts the owned frame to an ARGB bitmap, downsampled so its longest side is at most
     * [maxDimension]. The hand model works on a small input, so shrinking here removes most of the
     * conversion cost without hurting landmark accuracy.
     */
    fun toBitmap(frame: CopiedYuv, maxDimension: Int = 640): Bitmap {
        val step = ((max(frame.width, frame.height) + maxDimension - 1) / maxDimension)
            .coerceAtLeast(1)
        val outWidth = (frame.width / step).coerceAtLeast(1)
        val outHeight = (frame.height / step).coerceAtLeast(1)
        val pixels = IntArray(outWidth * outHeight)

        val yBuf = frame.y
        val uBuf = frame.u
        val vBuf = frame.v
        for (outRow in 0 until outHeight) {
            val srcRow = outRow * step
            val yRowOffset = srcRow * frame.yRowStride
            val uRowOffset = (srcRow / 2) * frame.uRowStride
            val vRowOffset = (srcRow / 2) * frame.vRowStride
            val outBase = outRow * outWidth
            for (outCol in 0 until outWidth) {
                val srcCol = outCol * step
                val uvCol = srcCol / 2
                val y = yBuf[yRowOffset + srcCol * frame.yPixelStride].toInt() and 0xFF
                val u = (uBuf[uRowOffset + uvCol * frame.uPixelStride].toInt() and 0xFF) - 128
                val v = (vBuf[vRowOffset + uvCol * frame.vPixelStride].toInt() and 0xFF) - 128

                val r = (y + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (y - 0.344136f * u - 0.714136f * v).toInt().coerceIn(0, 255)
                val b = (y + 1.772f * u).toInt().coerceIn(0, 255)
                pixels[outBase + outCol] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outWidth, outHeight, Bitmap.Config.ARGB_8888)
    }

    private fun copyPlane(plane: Image.Plane, rowCount: Int): ByteArray {
        val rowStride = plane.rowStride
        val bytes = ByteArray(rowStride * rowCount)
        val source = plane.buffer.duplicate()
        val limit = source.limit()
        for (row in 0 until rowCount) {
            val start = row * rowStride
            if (start >= limit) break
            source.position(start)
            val length = minOf(rowStride, limit - start)
            if (length > 0) source.get(bytes, start, length)
        }
        return bytes
    }
}
