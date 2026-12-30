package es.rs1.iptv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService

/**
 * Keeps the app alive while the player goes on without being on screen, with its notification and
 * the controls of the system (lock screen, headphones…). The player is still that of
 * [PlayerActivity], which is the [Host]. It uses the classes of Android and not media3-session,
 * which would make the APK bigger.
 */
// What replaces the deprecated functions requires later versions of Android.
@Suppress("DEPRECATION")
class PlaybackService : Service() {
    /** What is playing. */
    data class State(
        val title: String,
        val text: String,
        val logo: String,
        val playing: Boolean,
        val loading: Boolean,
        /** There are other channels to switch to. */
        val queue: Boolean,
        /** Zero if it is a live stream. */
        val duration: Long,
    )

    interface Host {
        val state: State
        val position: Long
        fun play()
        fun pause()
        fun zap(step: Int)
        fun seekTo(position: Long)
        fun close()
    }

    private lateinit var session: MediaSession
    private lateinit var texts: Context
    private var shown: State? = null
    private var artUrl = ""
    private var art: Bitmap? = null
    private val closePaused = Runnable { host?.close() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        texts = ContextCompat.getContextForLanguage(this)
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL, texts.getString(R.string.settings_background), NotificationManager.IMPORTANCE_LOW
            )
            channel.setShowBadge(false)
            getSystemService<NotificationManager>()?.createNotificationChannel(channel)
        }
        session = MediaSession(this, "RS1")
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = act(PLAY)
            override fun onPause() = act(PAUSE)
            override fun onSkipToNext() = act(NEXT)
            override fun onSkipToPrevious() = act(PREVIOUS)
            override fun onStop() = act(CLOSE)
            override fun onCustomAction(action: String, extras: Bundle?) = act(action)
            override fun onSeekTo(pos: Long) {
                host?.seekTo(pos)
            }
        }, Repo.main)
        session.isActive = true
        service = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action != null) act(action) else {
            // Android requires it, even if the player has come back to the screen in the meantime.
            try {
                show(foreground = true)
            } catch (_: IllegalStateException) { // not allowed from the background
                host?.close()
            }
        }
        if (host == null) stopSelf()
        return START_NOT_STICKY
    }

    /** The app has been swiped away from the recent ones. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        host?.close()
        stopSelf()
    }

    override fun onDestroy() {
        service = null
        Repo.main.removeCallbacks(closePaused)
        session.release()
        super.onDestroy()
    }

    private fun act(action: String) {
        val host = host ?: return
        when (action) {
            PLAY -> host.play()
            PAUSE -> host.pause()
            PREVIOUS -> host.zap(-1)
            NEXT -> host.zap(1)
            CLOSE -> host.close()
        }
    }

    private fun show(foreground: Boolean = false) {
        val state = host?.state ?: shown ?: State("", "", "", false, false, false, 0)
        showState(state)
        if (state == shown && !foreground) return
        if (state.playing != shown?.playing) {
            Repo.main.removeCallbacks(closePaused)
            if (!state.playing) Repo.main.postDelayed(closePaused, PAUSED_MS)
        }
        shown = state
        loadArt(state.logo)
        showDetails(state)
        val notification = notification(state)
        if (foreground) {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, ID, notification, type)
        } else {
            getSystemService<NotificationManager>()?.notify(ID, notification)
        }
    }

    private fun showState(state: State) {
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (state.queue) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.duration > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        val code = when {
            !state.playing -> PlaybackState.STATE_PAUSED
            state.loading -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PLAYING
        }
        val position = if (state.duration > 0) host?.position ?: 0 else PlaybackState.PLAYBACK_POSITION_UNKNOWN
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(code, position, if (code == PlaybackState.STATE_PLAYING) 1f else 0f)
                // From Android 13 the buttons come from here and not from the notification.
                .addCustomAction(CLOSE, texts.getString(R.string.close), R.drawable.ic_close)
                .build()
        )
    }

    private fun showDetails(state: State) = session.setMetadata(
        MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, state.text)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, if (state.duration > 0) state.duration else -1)
            .putBitmap(MediaMetadata.METADATA_KEY_ART, art)
            .build()
    )

    private fun notification(state: State): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        fun button(icon: Int, label: Int, action: String) =
            builder.addAction(Notification.Action.Builder(icon, texts.getString(label), command(action)).build())

        if (state.queue) button(R.drawable.ic_previous, R.string.previous, PREVIOUS)
        if (state.playing) button(R.drawable.ic_pause, R.string.play_pause, PAUSE)
        else button(R.drawable.ic_play, R.string.play_pause, PLAY)
        if (state.queue) button(R.drawable.ic_next, R.string.next, NEXT)
        button(R.drawable.ic_close, R.string.close, CLOSE)

        // CLEAR_TOP: the list may be above the player if it was opened from the widget.
        val player = Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_RETURN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return builder
            .setSmallIcon(R.drawable.ic_tv)
            .setContentTitle(state.title)
            .setContentText(state.text)
            .setLargeIcon(art)
            .setContentIntent(PendingIntent.getActivity(this, 1, player, FLAGS))
            .setDeleteIntent(command(CLOSE))
            .setOngoing(state.playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(*if (state.queue) intArrayOf(0, 1, 2) else intArrayOf(0, 1))
            )
            .build()
    }

    private fun command(action: String): PendingIntent =
        PendingIntent.getService(this, 0, Intent(this, PlaybackService::class.java).setAction(action), FLAGS)

    /** The logo arrives later: reading it takes time and it may have to be downloaded. */
    private fun loadArt(url: String) {
        if (url == artUrl) return
        artUrl = url
        art = null
        readArt(url, retry = true)
    }

    private fun readArt(url: String, retry: Boolean): Unit = Repo.load({
        Repo.logos.cached(url) { if (retry) Repo.main.post { readArt(url, retry = false) } }?.let(::frame)
    }) { logo ->
        val state = shown
        if (logo == null || url != artUrl || service !== this || state == null) return@load
        art = logo
        showDetails(state)
        getSystemService<NotificationManager>()?.notify(ID, notification(state))
    }

    /** Many logos are white and transparent, and wider than the square they are shown in. */
    private fun frame(logo: Bitmap): Bitmap {
        val framed = Bitmap.createBitmap(ART_PX, ART_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(framed)
        canvas.drawColor(ContextCompat.getColor(this, R.color.logo_bg))
        val scale = minOf(ART_PX * 0.8f / logo.width, ART_PX * 0.8f / logo.height)
        val left = (ART_PX - logo.width * scale) / 2
        val top = (ART_PX - logo.height * scale) / 2
        canvas.drawBitmap(logo, null, RectF(left, top, ART_PX - left, ART_PX - top), Paint(Paint.FILTER_BITMAP_FLAG))
        return framed
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        private const val PLAY = "play"
        private const val PAUSE = "pause"
        private const val PREVIOUS = "previous"
        private const val NEXT = "next"
        private const val CLOSE = "close"
        private const val ART_PX = 256

        /** When paused for this long it closes, so as not to keep the app in memory. */
        private const val PAUSED_MS = 10 * 60_000L
        private val FLAGS =
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

        private var service: PlaybackService? = null

        /** The player that goes on without being on screen, if any. */
        var host: Host? = null
            private set

        /** To be called when the player leaves the screen: later, Android does not allow it. */
        fun start(context: Context, host: Host): Boolean = try {
            this.host = host
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
            true
        } catch (_: IllegalStateException) {
            this.host = null
            false
        }

        /** Shows the changes in what is playing. */
        fun update() {
            if (host != null) service?.takeIf { it.shown != null }?.show()
        }

        /** If the service has not started yet, it stops by itself when it does. */
        fun stop() {
            host = null
            service?.takeIf { it.shown != null }?.stopSelf()
        }
    }
}
