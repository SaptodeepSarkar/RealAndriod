package com.realandriod.app.xr

/**
 * Apps whose video is DRM-protected and therefore cannot be captured into a VirtualDisplay.
 *
 * They are the only apps that get the Theater hand-off: launched fullscreen on the phone's real
 * display (seen through the lenses), instead of being hosted as a floating panel. Normal apps are
 * never launched on the phone's own display.
 */
object DrmApps {

    private val packages = setOf(
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "in.startv.hotstar",
        "com.jio.media.jiocloud.jiocinema",
        "com.wbd.stream",
        "com.hbo.hbonow",
        "com.sonyliv",
        "com.zee5.andromeda",
        "com.apple.atve.androidtv.appletv",
        "com.google.android.youtube",
    )

    fun isDrm(packageName: String): Boolean = packageName in packages
}
