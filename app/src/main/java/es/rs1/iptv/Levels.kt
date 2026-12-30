package es.rs1.iptv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings.System
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.getSystemService
import kotlin.math.abs
import kotlin.math.roundToInt

/** Brightness of the player, which leaves that of the device as it was, and volume. Both go from 0 to 1. */
class Levels(private val activity: Activity) {
    enum class Kind(val icon: Int, val label: Int) {
        BRIGHTNESS(R.drawable.ic_brightness, R.string.brightness),
        VOLUME(R.drawable.ic_volume, R.string.volume),
    }

    private val audio = activity.getSystemService<AudioManager>()
    private val maxVolume = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0

    /** A TV is adjusted with its own remote. */
    val kinds: List<Kind> = when {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) -> emptyList()
        audio == null || audio.isVolumeFixed || maxVolume == 0 -> listOf(Kind.BRIGHTNESS)
        else -> Kind.entries
    }

    /** Positions of its slider. */
    fun steps(kind: Kind) = if (kind == Kind.VOLUME) maxVolume else 20

    operator fun get(kind: Kind): Float = when (kind) {
        Kind.VOLUME -> (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / maxVolume
        Kind.BRIGHTNESS -> activity.window.attributes.screenBrightness.takeIf { it >= 0 }
            ?: (System.getInt(activity.contentResolver, System.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(0f, 1f)
    }

    operator fun set(kind: Kind, value: Float) {
        when (kind) {
            Kind.VOLUME -> try {
                audio?.setStreamVolume(AudioManager.STREAM_MUSIC, (value * maxVolume).roundToInt(), 0)
            } catch (_: SecurityException) {
                // Some devices do not allow it in "do not disturb" mode.
            }
            Kind.BRIGHTNESS -> activity.window.attributes = activity.window.attributes.apply {
                screenBrightness = value.coerceIn(0.01f, 1f) // zero could turn the screen off
            }
        }
    }

    /**
     * Sliding a finger up or down over [box] changes the brightness on the left half and the volume
     * on the right one. Taps still reach its OnClickListener.
     */
    @SuppressLint("ClickableViewAccessibility") // there are sliders with the same function
    fun attach(box: View, enabled: () -> Boolean, onChange: (Kind, Float) -> Unit) {
        val slop = ViewConfiguration.get(box.context).scaledTouchSlop
        // The edges belong to the gestures of the system.
        val edge = 24 * box.resources.displayMetrics.density
        var startX = 0f
        var startY = 0f
        var startValue = 0f
        var tracking = false
        var kind: Kind? = null
        box.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    kind = null
                    tracking = enabled() && event.y > edge && event.y < box.height - edge
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val side = if (startX < box.width / 2) Kind.BRIGHTNESS else Kind.VOLUME
                    val vertical = abs(event.y - startY)
                    if (tracking && kind == null && vertical > slop && vertical > abs(event.x - startX) && side in kinds) {
                        kind = side
                        startY = event.y
                        startValue = this[side]
                        // It is no longer a tap.
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        box.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    kind?.let {
                        val value = (startValue + (startY - event.y) / box.height).coerceIn(0f, 1f)
                        this[it] = value
                        onChange(it, value)
                    }
                    kind != null
                }
                else -> {
                    tracking = false
                    kind != null
                }
            }
        }
    }
}
