package com.realandriod.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.realandriod.app.bridge.PrivilegeBridge
import com.realandriod.app.ui.Phase0Screen
import com.realandriod.app.ui.theme.RealAndriodTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hideSystemBars()
        PrivilegeBridge.init(applicationContext)

        setContent {
            RealAndriodTheme {
                Phase0Screen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Reconnect lazily and make sure the keep-alive service is alive. The bridge deliberately
        // outlives the Activity: once paired it stays connected through app close and reboot.
        PrivilegeBridge.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /**
     * Immersive sticky mode: hide the status and navigation bars, and let a swipe from the
     * edge reveal them transiently. Re-applied on focus so they stay hidden during the session.
     */
    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}
