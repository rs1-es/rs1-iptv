package es.rs1.iptv

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import es.rs1.iptv.databinding.MiniPlayerBinding

/**
 * Bar of [MainActivity] with what goes on playing after leaving the player with the back button.
 *
 * The player is still that of [PlayerActivity], which stays below in the task: only the surface the
 * picture is drawn on changes. It has nothing to do with the background playback, which starts from
 * here in the same way as from the player when the app leaves the screen.
 */
@OptIn(UnstableApi::class)
class MiniPlayer(private val ui: MiniPlayerBinding, onOpen: () -> Unit) {
    interface Source : PlaybackService.Host {
        /** The channel has video, although its [picture] may not have arrived yet. */
        val video: Boolean
        val picture: Boolean
        val aspect: Float
        val inBackground: Boolean

        fun showOn(surface: SurfaceView)

        /** The app is no longer on the screen, or is again. */
        fun onHidden()
        fun onShown()
    }

    private var logo: String? = null

    /** There is little room with the keyboard open. */
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            show()
        }

    init {
        ui.row.setOnClickListener { onOpen() }
        ui.play.setOnClickListener { toggle() }
        ui.close.setOnClickListener { source?.close() }
    }

    fun start() {
        bar = this
        source?.onShown()
        attach()
    }

    /** [recreated]: the screen is about to be back, for example after changing the theme. */
    fun stop(recreated: Boolean) {
        if (bar === this) bar = null
        if (!recreated) source?.onHidden()
    }

    private fun attach() {
        source?.showOn(ui.surface)
        show()
    }

    private fun show() {
        val source = source
        val shown = source != null && !covered
        val state = source?.state
        ui.root.isVisible = shown
        ui.root.keepScreenOn = shown && source?.video == true && state?.playing == true
        if (source == null || state == null || !shown) return
        ui.name.text = state.title
        ui.detail.text = state.text
        ui.play.setImageResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play)
        ui.surface.isVisible = source.video
        ui.cover.isVisible = !source.picture
        if (source.aspect > 0) ui.videoFrame.setAspectRatio(source.aspect)
        val key = state.title + '\n' + state.logo
        if (logo != key) {
            logo = key
            ui.initials.text = initials(state.title)
            ui.initials.isVisible = true
            Repo.logos.load(state.logo, ui.logo) { ui.initials.isVisible = false }
        }
    }

    companion object {
        /** The bar on the screen, if any. */
        private var bar: MiniPlayer? = null

        val onScreen get() = bar != null

        /** The player that was left and goes on. */
        var source: Source? = null
            private set

        /** To be called when leaving the player, and with null when what was playing is closed. */
        fun show(source: Source?) {
            this.source = source
            bar?.attach()
        }

        /** The player is coming back. The bar stays as it is, since it is still seen while it goes away. */
        fun handBack() {
            source = null
        }

        fun update() {
            if (source != null) bar?.show()
        }

        fun toggle() {
            source?.run { if (state.playing) pause() else play() }
        }
    }
}

/** The list and the player replace each other at once, without the animation of Android. */
fun withoutAnimation(context: Context): Bundle? =
    ActivityOptionsCompat.makeCustomAnimation(context, 0, 0).toBundle()

/**
 * When a screen that is at the bottom of the task stops, Android 5 gives the keys to the home screen,
 * even if the app is still shown: neither a remote nor the back button work then. The mini player
 * swaps the two screens, so either of them can be at the bottom.
 */
object KeyFocus {
    /** The screen in use, if the app is on the screen. */
    var front: Activity? = null

    fun leave(screen: Activity) {
        if (front === screen) front = null
    }

    /** To be called when [stopped] is stopped. It does nothing if the app was left. */
    @Suppress("DEPRECATION") // its replacement is from Android 10
    fun restore(stopped: Activity) {
        if (Build.VERSION.SDK_INT >= 26 || front == null || front === stopped) return
        stopped.getSystemService<ActivityManager>()?.appTasks
            ?.firstOrNull { it.taskInfo?.id == stopped.taskId }?.moveToFront()
    }
}
