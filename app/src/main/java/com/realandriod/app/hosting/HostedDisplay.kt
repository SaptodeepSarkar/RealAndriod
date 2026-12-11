package com.realandriod.app.hosting

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.capture.FpsCounter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** A single frame mirrored from the hosted VirtualDisplay. */
data class HostedFrame(val bitmap: Bitmap, val timestampMs: Long)

/**
 * One tightly packed RGBA_8888 frame from the hosted display, ready for
 * `GLES20.glTexSubImage2D`. The buffer is owned by the GL thread until it is passed to
 * [HostedDisplayController.recycleDisplayFrame].
 */
class DisplayFrame(
    val pixels: ByteBuffer,
    val width: Int,
    val height: Int,
    val timestampMs: Long,
)

object HostedDisplayState {
    // ------------------------------------------------------------------
    // Legacy single-value state flows (dashboard preview path via `host()`).
    // ------------------------------------------------------------------
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _packageName = MutableStateFlow<String?>(null)
    val packageName: StateFlow<String?> = _packageName.asStateFlow()

    private val _frame = MutableStateFlow<HostedFrame?>(null)
    val frame: StateFlow<HostedFrame?> = _frame.asStateFlow()

    private val _fps = MutableStateFlow(0f)
    val fps: StateFlow<Float> = _fps.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _displayId = MutableStateFlow<Int?>(null)
    val displayId: StateFlow<Int?> = _displayId.asStateFlow()

    private val _width = MutableStateFlow(0)
    val width: StateFlow<Int> = _width.asStateFlow()

    private val _height = MutableStateFlow(0)
    val height: StateFlow<Int> = _height.asStateFlow()

    fun setRunning(value: Boolean) { _running.value = value }
    fun setPackage(value: String?) { _packageName.value = value }

    internal fun setFrame(value: HostedFrame) {
        _frame.value = value
        _running.value = true
    }

    internal fun setFps(value: Float) { _fps.value = value }
    fun setError(value: String?) { _error.value = value }

    internal fun setGeometry(displayId: Int?, width: Int, height: Int) {
        _displayId.value = displayId
        _width.value = width
        _height.value = height
    }

    internal fun reset() {
        _frame.value = null
        _fps.value = 0f
        _error.value = null
        _running.value = false
        _displayId.value = null
        _width.value = 0
        _height.value = 0
    }

    // ------------------------------------------------------------------
    // Per-panel state: one entry per floating app panel in 3D space.
    // ------------------------------------------------------------------
    private val panelLock = Any()
    private val panelDisplayIdMap = mutableMapOf<String, Int?>()
    private val panelWidthMap = mutableMapOf<String, Int>()
    private val panelHeightMap = mutableMapOf<String, Int>()
    private val panelPackageMap = mutableMapOf<String, String?>()
    private val panelRunningMap = mutableMapOf<String, Boolean>()
    private val panelErrorMap = mutableMapOf<String, String?>()
    private val panelFpsMap = mutableMapOf<String, Float>()

    fun panelDisplayId(panelId: String): Int? = synchronized(panelLock) { panelDisplayIdMap[panelId] }
    fun panelWidth(panelId: String): Int = synchronized(panelLock) { panelWidthMap[panelId] ?: 0 }
    fun panelHeight(panelId: String): Int = synchronized(panelLock) { panelHeightMap[panelId] ?: 0 }
    fun panelPackage(panelId: String): String? = synchronized(panelLock) { panelPackageMap[panelId] }
    fun panelRunning(panelId: String): Boolean = synchronized(panelLock) { panelRunningMap[panelId] ?: false }
    fun panelError(panelId: String): String? = synchronized(panelLock) { panelErrorMap[panelId] }
    fun panelFps(panelId: String): Float = synchronized(panelLock) { panelFpsMap[panelId] ?: 0f }

    fun setPanelPackage(panelId: String, value: String?) = synchronized(panelLock) {
        panelPackageMap[panelId] = value
    }
    fun setPanelError(panelId: String, value: String?) = synchronized(panelLock) {
        panelErrorMap[panelId] = value
    }
    fun setPanelFps(panelId: String, value: Float) = synchronized(panelLock) {
        panelFpsMap[panelId] = value
    }
    fun setPanelRunning(panelId: String, value: Boolean) = synchronized(panelLock) {
        panelRunningMap[panelId] = value
    }

    internal fun setPanelGeometry(panelId: String, displayId: Int?, width: Int, height: Int) =
        synchronized(panelLock) {
            panelDisplayIdMap[panelId] = displayId
            panelWidthMap[panelId] = width
            panelHeightMap[panelId] = height
        }

    internal fun resetPanel(panelId: String) = synchronized(panelLock) {
        panelDisplayIdMap.remove(panelId)
        panelWidthMap.remove(panelId)
        panelHeightMap.remove(panelId)
        panelPackageMap.remove(panelId)
        panelRunningMap.remove(panelId)
        panelErrorMap.remove(panelId)
        panelFpsMap.remove(panelId)
    }
}

/**
 * VirtualDisplay hosting.
 *
 * A third-party app is launched onto a private [VirtualDisplay], so it keeps rendering while
 * RealAndriod is the focused app on the main display. This fixes the "single-app capture freezes
 * on focus loss" behavior of MediaProjection.
 *
 * Each floating app panel in 3D space gets its own session ([panelId] → [HostedSession]): a private
 * [VirtualDisplay], its own [ImageReader], its own [HandlerThread], and its own pending-frame
 * buffer, so panels can run concurrently and independently.
 *
 * Two output paths exist:
 *  - [host] mirrors into an [ImageReader] and publishes low-res bitmaps (dashboard preview).
 *  - [hostToImageReader] renders straight into a per-panel [ImageReader] and hands tightly packed
 *    frames to the GL thread via [pollDisplayFrame] / [recycleDisplayFrame], so each hosted app can
 *    be composited in 3D at full resolution.
 */
object HostedDisplayController {
    /**
     * Hidden public-SDK flag (`1 << 7`). A display in its own display group is allowed to host
     * tasks, unlike a plain private virtual display. The constant is not exposed in the SDK, so
     * the numeric value is used directly.
     */
    private const val VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP = 1 shl 7

    private const val LEGACY_WIDTH = 640
    private const val LEGACY_HEIGHT = 360
    private const val DENSITY_DPI = 160
    private const val PREVIEW_WIDTH = 320
    private const val PREVIEW_INTERVAL_MS = 150L

    /** Panel id used by the legacy single-session API. */
    private const val DEFAULT_PANEL_ID = "default"

    // ------------------------------------------------------------------
    // Legacy single-session state (dashboard preview path via `host`).
    // ------------------------------------------------------------------
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private val fpsCounter = FpsCounter()
    private var lastPreviewMs = 0L

    /** Newest frame waiting for the GL thread (legacy single-session path). */
    private val pendingFrame = AtomicReference<DisplayFrame?>(null)
    private val freeFrameBuffers = ArrayDeque<ByteBuffer>()
    private val frameBufferLock = Any()

    // ------------------------------------------------------------------
    // Multi-panel sessions: one VirtualDisplay + ImageReader + HandlerThread
    // plus its own pending-frame buffer per floating app panel.
    // ------------------------------------------------------------------
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class HostedSession(
        val virtualDisplay: VirtualDisplay,
        val imageReader: ImageReader,
        val handler: Handler,
        val thread: HandlerThread,
    ) {
        /** Newest frame waiting for the GL thread. */
        val pendingFrame = AtomicReference<DisplayFrame?>(null)
        val freeFrameBuffers = ArrayDeque<ByteBuffer>()
        val frameBufferLock = Any()
        val fpsCounter = FpsCounter()
    }

    private val sessions = ConcurrentHashMap<String, HostedSession>()

    // ------------------------------------------------------------------
    // Public API — multi-panel
    // ------------------------------------------------------------------

    /** Called from the GL thread: newest frame for the default panel, or null. */
    fun pollDisplayFrame(): DisplayFrame? = pollDisplayFrame(DEFAULT_PANEL_ID)

    /**
     * Called from the GL thread: newest frame for [panelId], or null when nothing new arrived.
     * The returned frame must be passed to [recycleDisplayFrame] once its pixels are uploaded.
     */
    fun pollDisplayFrame(panelId: String): DisplayFrame? =
        sessions[panelId]?.pendingFrame?.getAndSet(null)

    /** Called from the GL thread once the pixels have been uploaded (default panel). */
    fun recycleDisplayFrame(frame: DisplayFrame) {
        recycleDisplayFrame(DEFAULT_PANEL_ID, frame)
    }

    /**
     * Called from the GL thread once the pixels of [frame] (produced for [panelId]) have been
     * uploaded, returning its buffer to that panel's pool.
     */
    fun recycleDisplayFrame(panelId: String, frame: DisplayFrame) {
        sessions[panelId]?.let { session ->
            synchronized(session.frameBufferLock) {
                if (session.freeFrameBuffers.size < 2) session.freeFrameBuffers.addLast(frame.pixels)
            }
        }
    }

    /**
     * Render the hosted display into an [ImageReader] with an explicit RGBA_8888 consumer
     * format, then hand tightly packed frames to the GL renderer.
     *
     * Legacy single-session entry point: the default panel ("default") is used, so existing
     * single-panel callers keep working unchanged. The per-panel state is mirrored into the
     * legacy single-value state flows in [HostedDisplayState].
     *
     * Why not a SurfaceTexture external texture? On this OEM/Adreno stack the virtual-display
     * producer tags its buffers in a way that makes `samplerExternalOES` apply a BT.601 YUV
     * decode to RGB content, turning dark UI bright green and white text magenta. An
     * ImageReader lets RealAndriod choose the format, so the panel renders with correct colors.
     */
    fun hostToImageReader(
        context: Context,
        packageName: String?,
        width: Int,
        height: Int,
    ) {
        HostedDisplayState.reset()
        hostToImageReader(context, DEFAULT_PANEL_ID, packageName, width, height)
        // Mirror the default panel into the legacy single-value state flows.
        HostedDisplayState.setPackage(packageName)
        HostedDisplayState.setGeometry(
            HostedDisplayState.panelDisplayId(DEFAULT_PANEL_ID), width, height
        )
    }

    /**
     * Create (or replace) the hosted session for [panelId] and launch [packageName] onto it.
     *
     * Any existing session for [panelId] is stopped first. Each session owns its own
     * [ImageReader], [HandlerThread] and pending-frame buffer, so multiple panels can run
     * concurrently. Per-panel state is stored in [HostedDisplayState].
     */
    fun hostToImageReader(
        context: Context,
        panelId: String,
        packageName: String?,
        width: Int,
        height: Int,
    ) {
        val app = context.applicationContext
        // Replacing a panel with the same app keeps it running; replacing it with a different app
        // terminates the old one so Android cannot move its task onto the phone's main display
        // when the VirtualDisplay is released.
        val previousPackage = HostedDisplayState.panelPackage(panelId)
        stop(panelId, terminateApp = previousPackage != null && previousPackage != packageName)
        HostedDisplayState.resetPanel(panelId)

        val thread = HandlerThread("RealAndriodHost-$panelId").also { it.start() }
        val h = Handler(thread.looper)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r -> drainFrame(panelId, r) }, h)

        val dm = app.getSystemService(DisplayManager::class.java)
        val display = runCatching {
            dm.createVirtualDisplay(
                "RealAndriodHost-$panelId",
                width,
                height,
                DENSITY_DPI,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP,
            )
        }.getOrElse { error ->
            HostedDisplayState.setPanelError(panelId, "createVirtualDisplay failed: ${error.message}")
            reader.close()
            thread.quitSafely()
            return
        }

        sessions[panelId] = HostedSession(display, reader, h, thread)

        HostedDisplayState.setPanelPackage(panelId, packageName)
        HostedDisplayState.setPanelGeometry(panelId, display.display.displayId, width, height)
        HostedDisplayState.setPanelError(panelId, null)

        if (packageName != null) {
            val launchIntent = app.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent == null) {
                HostedDisplayState.setPanelError(panelId, "No launchable activity for $packageName")
                return
            }
            launchLaunchIntent(panelId, launchIntent, display.display.displayId)
        }
    }

    /** Launch another app onto the display that is already hosting the default panel. */
    fun launchOnHostedDisplay(context: Context, packageName: String) {
        launchOnHostedDisplay(context, DEFAULT_PANEL_ID, packageName)
    }

    /**
     * Launch another app onto the display that is already hosting [panelId].
     * Does nothing (and records an error) when no session exists for [panelId].
     */
    fun launchOnHostedDisplay(context: Context, panelId: String, packageName: String) {
        val app = context.applicationContext
        val session = sessions[panelId] ?: run {
            HostedDisplayState.setPanelError(panelId, "No hosted display yet for panel $panelId")
            return
        }
        val displayId = session.virtualDisplay.display.displayId
        val launchIntent = app.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            HostedDisplayState.setPanelError(panelId, "No launchable activity for $packageName")
            return
        }
        HostedDisplayState.setPanelPackage(panelId, packageName)
        HostedDisplayState.setPanelError(panelId, null)
        launchLaunchIntent(panelId, launchIntent, displayId)
    }

    private fun launchLaunchIntent(panelId: String, launchIntent: Intent, displayId: Int) {
        val component = launchIntent.component
        if (component == null) {
            HostedDisplayState.setPanelError(panelId, "No component for ${launchIntent.`package`}")
            return
        }
        scope.launch {
            PrivilegeBridge.launchOnDisplay(displayId, component.flattenToShortString())
                .onSuccess {
                    HostedDisplayState.setPanelRunning(panelId, true)
                    if (panelId == DEFAULT_PANEL_ID) HostedDisplayState.setRunning(true)
                }
                .onFailure { error ->
                    HostedDisplayState.setPanelRunning(panelId, false)
                    HostedDisplayState.setPanelError(panelId, error.message ?: "Launch failed")
                    if (panelId == DEFAULT_PANEL_ID) {
                        HostedDisplayState.setRunning(false)
                        HostedDisplayState.setError(error.message ?: "Launch failed")
                    }
                }
        }
    }

    // ------------------------------------------------------------------
    // Public API — lifecycle
    // ------------------------------------------------------------------

    /** Legacy bitmap-mirroring path used by the dashboard card. */
    fun host(context: Context, packageName: String) {
        val app = context.applicationContext
        stop()
        HostedDisplayState.reset()

        val launchIntent = app.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            HostedDisplayState.setError("No launchable activity for $packageName")
            return
        }

        val thread = HandlerThread("RealAndriodHost").also { it.start() }
        val h = Handler(thread.looper)
        worker = thread
        handler = h

        val reader = ImageReader.newInstance(LEGACY_WIDTH, LEGACY_HEIGHT, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r -> handleImage(r) }, h)

        val dm = app.getSystemService(DisplayManager::class.java)
        val display = createDisplay(dm, reader) ?: run {
            reader.close()
            thread.quitSafely()
            return
        }

        imageReader = reader
        virtualDisplay = display
        HostedDisplayState.setPackage(packageName)
        HostedDisplayState.setGeometry(display.display.displayId, LEGACY_WIDTH, LEGACY_HEIGHT)

        launchLaunchIntent(DEFAULT_PANEL_ID, launchIntent, display.display.displayId)
    }

    /** Stop every hosted panel session in [sessions] and release all their resources. */
    fun stopAll() {
        sessions.keys.toList().forEach { panelId -> stop(panelId, terminateApp = true) }
        sessions.clear()
    }

    /** Stop every hosted panel session (used on XR screen dispose) and the legacy session. */
    fun stop() {
        stopAll()
        stopLegacy()
    }

    /**
     * Stop the hosted session for [panelId] and release its resources.
     *
     * When [terminateApp] is true the hosted package is force-stopped first. If the VirtualDisplay
     * is released while the app still owns a task on it, Android moves that task to the default
     * display — which is why Drive/Notes/Pay used to pop up on the phone after leaving XR.
     */
    fun stop(panelId: String, terminateApp: Boolean = true) {
        val session = sessions.remove(panelId) ?: return
        val packageName = HostedDisplayState.panelPackage(panelId)
        // Kill the hosted app before releasing the display, so its task is gone by the time the
        // display disappears and cannot be migrated to the phone's main screen.
        if (terminateApp && packageName != null) terminateApp(packageName)
        runCatching { session.virtualDisplay.setSurface(null) }
        runCatching { session.virtualDisplay.release() }
        runCatching { session.imageReader.close() }
        session.pendingFrame.getAndSet(null)?.let { recycleDisplayFrame(panelId, it) }
        synchronized(session.frameBufferLock) { session.freeFrameBuffers.clear() }
        session.thread.quitSafely()
        HostedDisplayState.resetPanel(panelId)
    }

    /** Kills an app that was hosted on a now-released display so its task cannot migrate. */
    private fun terminateApp(packageName: String) {
        scope.launch {
            PrivilegeBridge.shell("am force-stop $packageName")
        }
    }

    private fun stopLegacy() {
        HostedDisplayState.setRunning(false)
        runCatching { virtualDisplay?.setSurface(null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        pendingFrame.getAndSet(null)?.let { frame ->
            synchronized(frameBufferLock) {
                if (freeFrameBuffers.size < 2) freeFrameBuffers.addLast(frame.pixels)
            }
        }
        synchronized(frameBufferLock) { freeFrameBuffers.clear() }
        worker?.quitSafely()
        worker = null
        handler = null
        fpsCounter.reset()
        lastPreviewMs = 0L
        HostedDisplayState.setGeometry(null, 0, 0)
    }

    /** The display id of the hosted session for [panelId], or null when not hosted. */
    fun getDisplayId(panelId: String): Int? = HostedDisplayState.panelDisplayId(panelId)

    /**
     * The (width, height) of the hosted session for [panelId], or null when no session exists
     * for [panelId].
     */
    fun getGeometry(panelId: String): Pair<Int, Int>? {
        val session = sessions[panelId] ?: return null
        return HostedDisplayState.panelWidth(panelId) to HostedDisplayState.panelHeight(panelId)
    }

    // ------------------------------------------------------------------
    // Private helpers
    // ------------------------------------------------------------------

    private fun createDisplay(dm: DisplayManager, reader: ImageReader): VirtualDisplay? =
        runCatching {
            dm.createVirtualDisplay(
                "RealAndriodHost",
                LEGACY_WIDTH,
                LEGACY_HEIGHT,
                DENSITY_DPI,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
        }.getOrElse { error ->
            HostedDisplayState.setError("createVirtualDisplay failed: ${error.message}")
            null
        }

    private fun drainFrame(panelId: String, reader: ImageReader) {
        val session = sessions[panelId] ?: return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        try {
            val plane = image.planes[0]
            val width = image.width
            val height = image.height
            val packedSize = width * height * 4
            val source = plane.buffer.duplicate()
            val destination = obtainFrameBuffer(panelId, packedSize)

            destination.clear()
            if (plane.rowStride == width * plane.pixelStride) {
                destination.put(source)
            } else {
                val row = ByteArray(width * plane.pixelStride)
                for (y in 0 until height) {
                    source.position(y * plane.rowStride)
                    source.get(row, 0, row.size)
                    destination.put(row, 0, row.size)
                }
            }
            destination.position(0)
            destination.limit(packedSize)

            val frame = DisplayFrame(destination, width, height, now)
            // If a newer frame arrives before the GL thread consumes the previous one, recycle
            // it here; it was never handed to the renderer.
            session.pendingFrame.getAndSet(frame)?.let { recycleDisplayFrame(panelId, it) }
            session.fpsCounter.onFrame(now)?.let { HostedDisplayState.setPanelFps(panelId, it) }
            HostedDisplayState.setPanelError(panelId, null)
        } catch (error: Throwable) {
            HostedDisplayState.setPanelError(panelId, "Frame copy failed: ${error.message}")
        } finally {
            image.close()
        }
    }

    private fun obtainFrameBuffer(panelId: String, size: Int): ByteBuffer {
        val session = sessions[panelId] ?: return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        synchronized(session.frameBufferLock) {
            while (true) {
                val buffer = session.freeFrameBuffers.pollFirst() ?: break
                if (buffer.capacity() >= size) return buffer
            }
        }
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    }

    private fun handleImage(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        fpsCounter.onFrame(now)?.let(HostedDisplayState::setFps)
        try {
            if (now - lastPreviewMs < PREVIEW_INTERVAL_MS) return
            lastPreviewMs = now

            val full = image.toBitmap()
            val previewHeight = (PREVIEW_WIDTH * full.height / full.width.toFloat()).roundToInt()
            val preview = Bitmap.createScaledBitmap(full, PREVIEW_WIDTH, previewHeight, true)
            if (preview !== full) full.recycle()
            HostedDisplayState.setFrame(HostedFrame(preview, now))
            HostedDisplayState.setError(null)
        } catch (error: Throwable) {
            HostedDisplayState.setError("Frame conversion failed: ${error.message}")
        } finally {
            image.close()
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes.first()
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width

        val padded = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888,
        )
        padded.copyPixelsFromBuffer(buffer)

        return if (rowPadding == 0) {
            padded
        } else {
            Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
        }
    }
}
