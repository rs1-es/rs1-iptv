package es.rs1.iptv

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface

/**
 * Allows rotating the screen with a button. While the rotation is forced, it waits for the user to
 * hold the device in that position and then hands control back to auto-rotation.
 */
class RotationWatcher(private val activity: Activity) : OrientationEventListener(activity) {

    private var started = false

    private val isForced get() = activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    val isForcedLandscape
        get() = activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

    fun force(landscape: Boolean) {
        activity.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        if (started) enable()
    }

    fun start() {
        started = true
        if (isForced) enable()
    }

    fun stop() {
        started = false
        disable()
    }

    override fun onOrientationChanged(degrees: Int) {
        if (degrees == ORIENTATION_UNKNOWN || !isForced) return
        // With rotation locked in the system, the button always rules.
        val resolver = activity.contentResolver
        if (Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 1) return

        val fromUpright = degrees % 180
        val heldNaturally = fromUpright <= 30 || fromUpright >= 150
        val heldSideways = fromUpright in 60..120
        if (!heldNaturally && !heldSideways) return
        val heldLandscape = heldNaturally == naturalLandscape()
        if (heldLandscape == isForcedLandscape) {
            disable()
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    /** The natural position of some devices is landscape. */
    @Suppress("DEPRECATION") // The alternative requires Android 11.
    private fun naturalLandscape(): Boolean {
        val rotation = activity.windowManager.defaultDisplay.rotation
        val upright = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
        val landscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return upright == landscape
    }
}
