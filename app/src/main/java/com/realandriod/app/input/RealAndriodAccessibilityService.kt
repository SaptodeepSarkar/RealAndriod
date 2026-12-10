package com.realandriod.app.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

data class TapResult(
    val dispatched: Boolean,
    val queueLatencyMs: Long,
    val message: String,
)

/**
 * Phase 0 spike S0.4.
 *
 * A minimal accessibility service whose only job is to inject a tap. In the finished
 * product this is the mechanism that clicks inside a captured third-party app.
 */
class RealAndriodAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        Log.i(TAG, "Accessibility service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        Log.i(TAG, "Accessibility service destroyed")
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun tapCenter(): TapResult {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val y = metrics.heightPixels / 2f
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()

        val start = SystemClock.elapsedRealtime()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    Log.i(TAG, "Tap completed at $x,$y")
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w(TAG, "Tap cancelled at $x,$y")
                }
            },
            null,
        )
        val latency = SystemClock.elapsedRealtime() - start
        Log.i(TAG, "Tap dispatch=$dispatched latency=${latency}ms at $x,$y")

        return TapResult(
            dispatched = dispatched,
            queueLatencyMs = latency,
            message = if (dispatched) {
                "Tap queued at ${x.toInt()}, ${y.toInt()} in ${latency}ms"
            } else {
                "Tap rejected. Check that the service is enabled and can perform gestures."
            },
        )
    }

    companion object {
        private const val TAG = "RealAndriodA11y"

        @Volatile
        private var instance: RealAndriodAccessibilityService? = null

        fun isConnected(): Boolean = instance != null

        fun tapCenterOrNull(): TapResult? = instance?.tapCenter()
    }
}
