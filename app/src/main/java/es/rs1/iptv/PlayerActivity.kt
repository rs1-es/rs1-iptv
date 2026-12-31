package es.rs1.iptv

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import es.rs1.iptv.databinding.ActivityPlayerBinding
import es.rs1.iptv.databinding.ItemLevelBinding
import es.rs1.iptv.databinding.PlayerLowerBinding
import java.text.NumberFormat
import java.util.Formatter
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity(), Player.Listener {
    /** What goes over the video, always with the dark theme. */
    private lateinit var ui: ActivityPlayerBinding

    /** What goes below it in portrait, with the theme of the app. */
    private lateinit var below: PlayerLowerBinding
    private val dark: Context by lazy {
        ContextThemeWrapper(this, R.style.Theme_Iptv_Player).apply {
            applyOverrideConfiguration(Configuration(this@PlayerActivity.resources.configuration).apply {
                uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or Configuration.UI_MODE_NIGHT_YES
            })
        }
    }

    /** Theme for the views that move between both parts. */
    private val look get() = if (portrait) this else dark
    private var player: ExoPlayer? = null
    private val http = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(12_000)
        .setReadTimeoutMs(15_000)

    private var channelId = 0L
    private var channel: Channel? = null

    /** Kept when leaving and coming back, like the position if it is not a live stream. */
    private var trackParameters: TrackSelectionParameters? = null
    private var resumeAt = C.TIME_UNSET
    private var retries = 0

    /** Playing without being on screen, with the notification of [PlaybackService]. */
    private var background = false
    private val wakeLock by lazy {
        getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rs1:playback")
            ?.apply { setReferenceCounted(false) }
    }

    /** Format to try when the address does not reveal it and the first attempt failed. */
    private var guessedType: String? = null
    private var warnedAudio = false

    /** The channel only has sound. */
    private var radio = false
    private var oggSong: String? = null

    /** It has played, so an error is not because of its format. */
    private var played = false
    private var seeking = false

    private lateinit var channels: ChannelAdapter
    private var insets: WindowInsetsCompat? = null

    /** Video on top, with the information and the list below. Otherwise the video fills the screen. */
    private var portrait = false

    /** Full screen without rotating, for tablets, where Android does not allow forcing the rotation. */
    private var fullscreenUpright = false
    private val rotation by lazy { RotationWatcher(this) }

    /** Those with a [level] are only a slider and take the place of a row of buttons. */
    private enum class Panel(val level: Levels.Kind? = null) {
        QUALITY, AUDIO, SUBTITLES, BRIGHTNESS(Levels.Kind.BRIGHTNESS), VOLUME(Levels.Kind.VOLUME)
    }
    private var panel: Panel? = null
    private var controlsBeforePanel = false
    private val levels by lazy { Levels(this) }

    private val handler = Repo.main
    private val hideControls = Runnable {
        // When paused, at the end of a video or with an error message they stay visible.
        if (panel == null && !ui.error.isVisible && isActive()) showControls(false)
    }
    private var levelRow: View? = null
    private val hideLevel = Runnable { ui.level.isVisible = false }
    private val reconnect = Runnable {
        player?.run {
            if (!isVod()) seekToDefaultPosition()
            prepare()
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        channelId = savedInstanceState?.getLong(EXTRA_ID) ?: intent.getLongExtra(EXTRA_ID, 0)
        // The theme stays the same while watching: changing it would interrupt the video.
        delegate.localNightMode = if (isNight()) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        ui = ActivityPlayerBinding.inflate(layoutInflater.cloneInContext(dark))
        below = PlayerLowerBinding.inflate(layoutInflater, ui.root, true)
        setContentView(ui.root)
        volumeControlStream = AudioManager.STREAM_MUSIC
        ui.root.keepScreenOn = true

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { _, insets ->
            this.insets = insets
            applyInsets()
            WindowInsetsCompat.CONSUMED
        }

        ui.subtitles.setUserDefaultStyle()
        ui.subtitles.setUserDefaultTextSize()

        ui.playerBox.setOnClickListener {
            if (panel != null) closePanel() else showControls(!ui.controls.isVisible)
        }
        levels.attach(ui.playerBox, { panel == null }, ::showLevel)
        ui.playerBox.isFocusable = false // Android would make it focusable again when making it clickable
        ui.back.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        ui.fullscreen.setOnClickListener { toggleFullscreen() }
        channels = ChannelAdapter(Repo.db, Repo.logos, { if (it.id != channelId) open(it.id) }, ::toggleFavorite)
        below.channels.layoutManager = LinearLayoutManager(this)
        below.channels.setHasFixedSize(true)
        (below.channels.itemAnimator as SimpleItemAnimator).supportsChangeAnimations = false
        below.channels.adapter = channels
        // Its height changes when rotating or when the bars appear, and the current channel could end up hidden.
        below.channels.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) view.post { revealCurrent() }
        }
        ui.fav.setOnClickListener { channel?.let(::toggleFavorite) }
        ui.play.setOnClickListener { togglePlay() }
        ui.previous.setOnClickListener { zap(-1) }
        ui.next.setOnClickListener { zap(1) }
        ui.quality.setOnClickListener { openPanel(Panel.QUALITY) }
        ui.audio.setOnClickListener { openPanel(Panel.AUDIO) }
        ui.subs.setOnClickListener { openPanel(Panel.SUBTITLES) }
        ui.aspect.setOnClickListener { nextAspect() }
        ui.brightness.isVisible = Levels.Kind.BRIGHTNESS in levels.kinds
        ui.brightness.setOnClickListener { openPanel(Panel.BRIGHTNESS) }
        ui.volume.isVisible = Levels.Kind.VOLUME in levels.kinds
        ui.volume.setOnClickListener { openPanel(Panel.VOLUME) }
        ui.panelClose.setOnClickListener { closePanel() }
        below.url.setOnClickListener { showUrl() }
        ui.retry.setOnClickListener { play() }
        ui.openApp.setOnClickListener { openOutside(browser = false) }
        ui.openBrowser.setOnClickListener { openOutside(browser = true) }
        ui.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val target = seekTarget()
                ui.position.text = time(target)
                // With a keyboard or remote there is no "release": seek right away.
                if (!seeking) player?.seekTo(target)
                keepControls()
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                player?.seekTo(seekTarget())
            }
        })
        onBackPressedDispatcher.addCallback(this) {
            when {
                panel != null -> closePanel()
                fullscreenUpright || rotation.isForcedLandscape -> toggleFullscreen()
                else -> leave()
            }
        }
        applyLayout()
        setAspect(getPreferences(MODE_PRIVATE).getInt("aspect", 0))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // From the notification: onStart takes care of it, unless it was closed in the meantime.
        if (intent.getBooleanExtra(EXTRA_RETURN, false)) return
        setIntent(intent)
        val id = intent.getLongExtra(EXTRA_ID, 0)
        // The one that was playing in the bar of the list: it just goes on, now in this screen.
        if (id == channelId && channel != null && isActive() && !ui.error.isVisible) return showQueue()
        channelId = id
        // If the screen was hidden, onStart opens it.
        if (player != null) open(channelId, fromFavorites()) else channel = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(EXTRA_ID, channelId)
    }

    override fun onStart() {
        super.onStart()
        val wasMini = takeBack()
        MiniPlayer.source?.close() // another player, if a channel was opened from the widget
        when {
            background -> leaveBackground()
            wasMini && player != null -> showControls(channel?.id == channelId && (!isActive() || ui.error.isVisible))
            else -> {
                PlaybackService.host?.close() // another player, if the app was opened twice
                createPlayer()
                if (channel == null) open(channelId, fromFavorites()) else play()
            }
        }
        handler.post(tick)
        rotation.start()
    }

    override fun onResume() {
        super.onResume()
        KeyFocus.front = this
        takeBack() // going to the list and back so quickly that this screen was not stopped
    }

    override fun onPause() {
        KeyFocus.leave(this)
        super.onPause()
    }

    override fun onStop() {
        KeyFocus.restore(this)
        rotation.stop()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideControls)
        hideLevel.run()
        // In the bar of the list it is still on the screen.
        if (MiniPlayer.source !== mini && !enterBackground()) release()
        super.onStop()
    }

    override fun onDestroy() {
        if (MiniPlayer.source === mini) MiniPlayer.show(null)
        release()
        super.onDestroy()
    }

    private fun release() {
        handler.removeCallbacks(reconnect)
        player?.let {
            it.enableVideo(true)
            trackParameters = it.trackSelectionParameters
            resumeAt = if (isVod()) it.currentPosition else C.TIME_UNSET
            it.release()
        }
        player = null
        if (!background) return
        background = false
        wakeLock?.release()
        PlaybackService.stop()
    }

    // --- Background playback ---

    /** When leaving the screen, goes on with the sound if the setting is on and there is something playing. */
    private fun enterBackground(): Boolean {
        val player = player ?: return false
        if (!goesOnInBackground() || isFinishing || isChangingConfigurations) return false
        if (channel == null || !isActive() || ui.error.isVisible) return false
        // Opened from the widget: the list may be opened over it, and its bar has to show it.
        val bar = MiniPlayer.source === mini || isTaskRoot
        val listOpen = bar && MiniPlayer.onScreen // before Android stopped this screen
        if (!listOpen && !PlaybackService.start(this, if (bar) mini else host)) return false
        if (bar && MiniPlayer.source !== mini) MiniPlayer.show(mini)
        if (listOpen) return true
        background = true
        player.setWakeMode(C.WAKE_MODE_NETWORK)
        player.enableVideo(false)
        return true
    }

    private fun goesOnInBackground() = when (Settings.background) {
        Settings.BACKGROUND_ALL -> true
        Settings.BACKGROUND_RADIO -> radio
        else -> false
    }

    private fun leaveBackground() {
        background = false
        wakeLock?.release()
        PlaybackService.stop()
        val player = player ?: return
        player.setWakeMode(C.WAKE_MODE_NONE)
        drawn = false
        ui.shutter.isVisible = true // until there is a picture again
        player.enableVideo(true)
        updateProgress()
        if (!isActive()) showControls(true) // paused from the notification
    }

    /** Without a screen, decoding the video would only use up battery. */
    private fun ExoPlayer.enableVideo(enable: Boolean) {
        trackSelectionParameters =
            trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enable).build()
    }

    /** The player lets the device sleep while it is stopped, for example before reconnecting. */
    private fun stayAwake() {
        if (background) wakeLock?.acquire(AWAKE_MS)
    }

    private val host = object : PlaybackService.Host {
        override val state
            get() = PlaybackService.State(
                title = channel?.name.orEmpty(),
                text = when {
                    ui.error.isVisible -> ui.errorTitle.text.toString()
                    else -> song().ifEmpty { ui.group.text.toString() }
                },
                logo = channel?.logo.orEmpty(),
                playing = goesOn() && !ui.error.isVisible,
                loading = player?.playbackState != Player.STATE_READY,
                queue = Repo.queue.size > 1,
                duration = if (isVod()) player?.duration ?: 0 else 0,
            )
        /** Unlike [isActive], a live stream that was cut and is about to reconnect also counts. */
        private fun goesOn() =
            player?.run { playWhenReady && !(playbackState == Player.STATE_ENDED && isVod()) } == true

        override val position get() = player?.currentPosition ?: 0

        override fun play() {
            if (!state.playing) togglePlay()
        }

        override fun pause() {
            player?.pause()
        }

        override fun zap(step: Int) = this@PlayerActivity.zap(step)

        override fun seekTo(position: Long) {
            player?.seekTo(position)
        }

        override fun close() = release()
    }

    // --- Mini player ---

    /**
     * Goes back to the list. What is playing goes on in the bar at the bottom of it or, if there is
     * no list below, in the background when the setting allows it.
     */
    private fun leave() {
        val goesOn = channel != null && isActive() && !ui.error.isVisible
        // From the widget there is no list to go back to.
        val list = !isTaskRoot || !fromFavorites()
        if (goesOn && list) {
            MiniPlayer.show(mini)
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                withoutAnimation(this)
            )
            return
        }
        if (goesOn && !Settings.tv && enterBackground()) {
            moveTaskToBack(true)
            return
        }
        if (isTaskRoot && list) startActivity(Intent(this, MainActivity::class.java), withoutAnimation(this))
        finish()
        @Suppress("DEPRECATION") // its replacement is from Android 14
        if (list) overridePendingTransition(0, 0)
    }

    /** Whether the bar had the picture, which returns to this screen. */
    private fun takeBack(): Boolean {
        if (MiniPlayer.source !== mini) return false
        MiniPlayer.handBack()
        showOn(ui.surface)
        return true
    }

    /** There is a picture on the surface in use, here or in the bar. */
    private var drawn = false

    private fun showOn(surface: SurfaceView) {
        drawn = false
        // The one that is left keeps its last picture: covering it would be a black flash.
        if (surface === ui.surface) ui.shutter.isVisible = true
        player?.setVideoSurfaceView(surface)
    }

    private val mini = object : MiniPlayer.Source, PlaybackService.Host by host {
        /** It was not paused when it was released. */
        private var resumes = false

        override val video get() = !radio && !ui.error.isVisible
        override val picture get() = video && drawn
        override val aspect
            get() = player?.videoSize?.takeIf { it.height > 0 }
                ?.let { it.width * it.pixelWidthHeightRatio / it.height } ?: 0f
        override val inBackground get() = goesOnInBackground()

        override fun showOn(surface: SurfaceView) = this@PlayerActivity.showOn(surface)

        override fun onHidden() {
            resumes = isActive()
            if (!enterBackground()) release()
        }

        override fun onShown() {
            if (background) leaveBackground()
            if (player != null) return
            createPlayer()
            if (resumes) play()
        }

        override fun close() {
            release()
            MiniPlayer.show(null)
            finish()
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        updateRadio()
        publish()
    }

    /** Tells the changes to those that show what is playing elsewhere. */
    private fun publish() {
        PlaybackService.update()
        MiniPlayer.update()
    }

    // --- Radio ---

    /** What is playing, if it is a radio station that tells it. */
    private fun song(): String {
        if (!radio) return ""
        return oggSong ?: player?.mediaMetadata?.let { songName(it.artist, it.title) }.orEmpty()
    }

    private fun showOggSong(song: String) {
        oggSong = song
        updateRadio()
        publish()
    }

    /** The logo and the song, where the picture would be. The controls and the messages take their place. */
    private fun updateRadio() {
        for (view in arrayOf(ui.quality, ui.subs, ui.aspect)) view.isVisible = !radio
        val show = radio && !ui.controls.isVisible && !ui.error.isVisible && !ui.buffering.isVisible
        ui.radio.isVisible = show
        if (!show) return
        val channel = channel ?: return
        if (ui.radioName.text.toString() != channel.name || ui.radioLogo.tag != channel.logo) {
            ui.radioName.text = channel.name
            ui.radioInitials.text = initials(channel.name)
            ui.radioInitials.isVisible = true
            Repo.logos.load(channel.logo, ui.radioLogo) { ui.radioInitials.isVisible = false }
        }
        ui.radioName.isVisible = !portrait
        val song = song()
        ui.radioSong.isVisible = song.isNotEmpty()
        if (ui.radioSong.text.toString() != song) ui.radioSong.text = song
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) fullscreenUpright = false
        applyLayout()
    }

    // --- Portrait and full screen layout ---

    private fun applyLayout() {
        val config = resources.configuration
        val density = resources.displayMetrics.density
        portrait = config.orientation == Configuration.ORIENTATION_PORTRAIT && !fullscreenUpright

        ui.titleBox.moveTo(if (portrait) below.infoTitleSlot else ui.titleSlot)
        ui.options.moveTo(if (portrait) below.infoOptionsSlot else ui.optionsSlot)
        ui.optionsRow.gravity = if (portrait) Gravity.START else Gravity.END
        // In portrait the progress bar takes the space left by the buttons.
        ui.seekRow.moveTo(if (portrait) ui.optionsSlot else ui.seekSlot)
        placePanel()
        applyLook()
        updateRadio()

        below.root.isVisible = portrait
        ui.playerBox.updateLayoutParams {
            height = if (portrait) {
                minOf(config.screenWidthDp * 9 / 16, config.screenHeightDp / 2).times(density).toInt()
            } else MATCH_PARENT
        }
        // In the small frame the message has no card and leaves the corner buttons free.
        val (sidePadding, edgePadding) = if (portrait) 40 to 4 else 24 to 24
        ui.error.setBackgroundResource(if (portrait) 0 else R.drawable.bg_card)
        ui.error.setPadding(
            (sidePadding * density).toInt(), (edgePadding * density).toInt(),
            (sidePadding * density).toInt(), (edgePadding * density).toInt()
        )
        ui.errorTitle.textSize = if (portrait) 16f else 18f

        ui.fullscreen.setImageResource(if (portrait) R.drawable.ic_fullscreen else R.drawable.ic_fullscreen_exit)
        ui.fullscreen.contentDescription =
            getString(if (portrait) R.string.fullscreen else R.string.fullscreen_exit)
        // A TV cannot be rotated, and on a tablet in landscape there is nothing to exit from.
        ui.fullscreen.isVisible = portrait || fullscreenUpright ||
            (!isTablet() && packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN))

        applySystemBars()
        applyInsets()
        updateProgress()
    }

    /** The panel covers the lower part in portrait and one side in full screen, except for the sliders. */
    private fun placePanel() {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val cut = insets?.getInsets(WindowInsetsCompat.Type.displayCutout())?.takeIf { !portrait }
        val level = panel?.level != null
        val slot = when {
            !portrait -> ui.playerBox
            level -> below.infoOptionsSlot
            else -> below.root
        }
        ui.panel.moveTo(slot, when {
            !level -> FrameLayout.LayoutParams(if (portrait) MATCH_PARENT else dp(320), MATCH_PARENT, Gravity.END)
            portrait -> FrameLayout.LayoutParams(MATCH_PARENT, dp(44)).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
            else -> FrameLayout.LayoutParams(
                dp(minOf(400, resources.configuration.screenWidthDp - 32)), dp(56), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(24) + (cut?.bottom ?: 0) }
        })
        ui.panel.background = ContextCompat.getDrawable(
            look, if (level) R.drawable.bg_level else if (portrait) R.color.surface else R.drawable.bg_panel
        )
        if (level) ui.panel.setPadding(dp(14), 0, dp(2), 0)
        else ui.panel.setPadding(dp(12), dp(12), dp(8) + (cut?.right ?: 0), 0)
        ui.panelTitle.isVisible = !level
        ui.panelScroll.isVisible = !level
        ui.options.isInvisible = level && portrait
    }

    /** Gives the views that change place the colors of where they are. */
    private fun applyLook() {
        val look = look
        fun color(id: Int) = ContextCompat.getColor(look, id)
        fun drawable(id: Int) = ContextCompat.getDrawable(look, id)
        ui.name.setTextColor(color(R.color.text))
        ui.group.setTextColor(color(R.color.text_dim))
        ui.fav.background = drawable(R.drawable.bg_round_button)
        ui.fav.setImageDrawable(null) // so that it is loaded again with the new color
        showFavorite(ui.fav, channel?.fav == true, R.color.text, look)
        for ((button, icon) in arrayOf(
            ui.quality to R.drawable.ic_quality, ui.audio to R.drawable.ic_audio, ui.subs to R.drawable.ic_subtitles,
            ui.aspect to R.drawable.ic_aspect, ui.brightness to R.drawable.ic_brightness,
            ui.volume to R.drawable.ic_volume,
        )) {
            button.background = drawable(R.drawable.bg_pill)
            button.setTextColor(color(R.color.text))
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable(icon), null, null, null)
        }
        ui.panelTitle.setTextColor(color(R.color.text))
        ui.panelClose.background = drawable(R.drawable.bg_round_button)
        ui.panelClose.setImageDrawable(drawable(R.drawable.ic_close))
        panel?.let(::fillPanel)
    }

    private fun View.moveTo(slot: ViewGroup, params: ViewGroup.LayoutParams = layoutParams) {
        if (parent !== slot) {
            (parent as ViewGroup).removeView(this)
            slot.addView(this, params)
        } else {
            layoutParams = params
        }
    }

    private fun applyInsets() {
        val insets = insets ?: return
        val edge = (16 * resources.displayMetrics.density).toInt()
        if (portrait) {
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            ui.root.setPadding(bars.left, bars.top, bars.right, 0)
            ui.topBar.updatePadding(left = edge / 4, top = 0, right = edge / 4)
            ui.bottomBar.updatePadding(left = edge * 3 / 4, right = edge / 4, bottom = 0)
            below.root.updatePadding(bottom = bars.bottom)
        } else {
            // The bars are ignored because they are hidden: only the cutouts matter.
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            ui.root.setPadding(0, 0, 0, 0)
            ui.topBar.updatePadding(left = edge + cut.left, top = edge / 2 + cut.top, right = edge + cut.right)
            ui.bottomBar.updatePadding(left = edge + cut.left, right = edge / 2 + cut.right, bottom = edge + cut.bottom)
        }
        placePanel()
    }

    private fun isTablet() = resources.configuration.smallestScreenWidthDp >= 600

    private fun toggleFullscreen() {
        if (isTablet() || fullscreenUpright) {
            fullscreenUpright = portrait
            applyLayout()
        } else {
            rotation.force(landscape = portrait)
        }
        keepControls()
    }

    /** Scrolls the list to the current channel if it is not visible. */
    private fun revealCurrent() {
        val index = channels.ids.indexOf(channelId)
        val list = below.channels.layoutManager as LinearLayoutManager
        val first = list.findFirstCompletelyVisibleItemPosition()
        if (index >= 0 && (first < 0 || index !in first..list.findLastCompletelyVisibleItemPosition())) {
            list.scrollToPositionWithOffset(index, 0)
        }
    }

    @Suppress("DEPRECATION") // without effect since Android 15, where it is not needed
    private fun applySystemBars() {
        // Up to Android 7.1 the navigation icons are always white.
        if (Build.VERSION.SDK_INT < 26) {
            window.navigationBarColor =
                ContextCompat.getColor(this, if (portrait && !isNight()) R.color.nav_bar else R.color.transparent)
        }
        WindowInsetsControllerCompat(window, ui.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = portrait && !isNight()
            if (portrait) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // --- Playback ---

    private fun createPlayer() {
        Tls.install(this)
        // Bounded buffer: on devices with little memory the default value can exhaust it.
        val memory = (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 40_000, 1_500, 3_000)
            .setTargetBufferBytes((memory / 4).coerceIn(12, 48) * 1024 * 1024)
            .build()
        val sources = DefaultMediaSourceFactory(this)
            .setDataSourceFactory {
                val url = channel?.url
                val source = ResolvingDataSource(
                    DefaultDataSource.Factory(this, http).createDataSource(), PointerResolver(http)
                )
                OggSource(source) { song -> handler.post { if (channel?.url == url) showOggSong(song) } }
            }
            .setDrmSessionManagerProvider {
                val drm = channel?.drm.orEmpty()
                if (drm.isEmpty()) DrmSessionManager.DRM_UNSUPPORTED else Drm.sessionManager(drm, http)
            }
        val created = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(sources)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Subtitles are only shown when chosen, or in all channels with the setting (showSubtitles).
        // The player would turn on by itself those that the channel marks as default and, if captions
        // are enabled in Android, those in their language: some channels would have them and others not.
        created.trackSelectionParameters = trackParameters ?: created.trackSelectionParameters.buildUpon()
            .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .setPreferredTextLanguages()
            .build()
        created.addListener(this)
        created.setVideoSurfaceView(ui.surface)
        player = created
    }

    /** Opened from the widget: the channels to switch between are the favorites. */
    private fun fromFavorites() = intent.getBooleanExtra(EXTRA_FAVORITES, false)

    private fun open(id: Long, favorites: Boolean = false) {
        channelId = id
        Repo.load({ db ->
            val playlist = db.playlistOf(id)
            val loaded = db.channel(id)
            if (favorites) Repo.queue = db.channelIds(Filter(favOnly = true))
            // Without a source list (for example, if Android killed the app) its category is used.
            if (loaded != null && id !in Repo.queue) {
                Repo.queue = db.channelIds(Filter(playlist?.id, loaded.group))
            }
            loaded to playlist
        }) { (loaded, playlist) ->
            if (channelId != id || isDestroyed) return@load
            if (loaded == null) {
                Toast.makeText(this, R.string.channel_gone, Toast.LENGTH_SHORT).show()
                finish()
                return@load
            }
            channel = loaded
            coverVideo()
            resumeAt = C.TIME_UNSET
            guessedType = null
            warnedAudio = false
            radio = false
            oggSong = null
            played = false
            // The quality and the tracks chosen by hand belong to each channel.
            player?.run {
                trackSelectionParameters =
                    trackSelectionParameters.buildUpon().clearOverrides().preferHeight(Settings.quality)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
            }
            ui.name.text = loaded.name
            ui.group.text = listOf(loaded.group, playlist?.name.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
            below.url.text = loaded.url
            showQueue()
            showFavorite(ui.fav, loaded.fav, R.color.text, look)
            play()
            publish()
        }
    }

    /** Starts the current channel from scratch. */
    private fun play() {
        val player = player ?: return
        // The controls only appear on tap: leave them as they were, except those brought up by an error.
        val controls = ui.controls.isVisible && !ui.error.isVisible
        retries = 0
        ui.error.isVisible = false
        updateButtons()
        closePanel()
        val platform = channel?.let { platformOf(it.url) }
        if (platform != null) return showPlatform(platform)
        start(player)
        showControls(controls)
    }

    private fun start(player: ExoPlayer) {
        val channel = channel ?: return
        handler.removeCallbacks(reconnect)
        http.setUserAgent(channel.userAgent.ifEmpty { Repo.USER_AGENT })
        http.setDefaultRequestProperties(
            if (channel.referer.isEmpty()) emptyMap() else mapOf("Referer" to channel.referer)
        )
        if (channel.url.startsWith("rtmp", ignoreCase = true) && !loadRtmp()) {
            return showError(getString(R.string.play_err_format))
        }
        val item = MediaItem.Builder().setUri(channel.url).setMimeType(
            guessedType ?: when (channel.type) {
                "mpd" -> MimeTypes.APPLICATION_MPD
                "hls" -> MimeTypes.APPLICATION_M3U8
                "ism" -> MimeTypes.APPLICATION_SS
                else -> null
            }
        )
        player.setMediaItem(item.build(), resumeAt)
        player.prepare()
        player.play()
    }

    /** Checks that the native library works on this device: if it failed later, the app would close. */
    private fun loadRtmp(): Boolean = try {
        System.loadLibrary("rtmp-jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private fun zap(step: Int) {
        val queue = Repo.queue
        val index = queue.indexOf(channelId)
        if (index < 0 || queue.size < 2) return
        stayAwake()
        player?.stop()
        open(queue[(index + step + queue.size) % queue.size])
    }

    private fun togglePlay() {
        val player = player ?: return
        when {
            player.playbackState == Player.STATE_IDLE -> play()
            player.playbackState == Player.STATE_ENDED -> {
                player.seekToDefaultPosition()
                player.play()
            }
            player.isPlaying -> player.pause()
            else -> {
                // Resuming a live stream goes back to the present.
                if (!player.playWhenReady && !isVod()) {
                    player.seekToDefaultPosition()
                    if (!player.isCurrentMediaItemLive) player.prepareAgain()
                }
                player.play()
            }
        }
        keepControls()
    }

    /** A live stream over continuous http cannot be rewound: it has to reconnect. */
    private fun ExoPlayer.prepareAgain() {
        stop()
        prepare()
    }

    /** Video with a beginning and an end, not a live stream. */
    private fun isVod(): Boolean = player?.run {
        !isCurrentMediaItemLive && isCurrentMediaItemSeekable && duration != C.TIME_UNSET
    } == true

    override fun onPlaybackStateChanged(state: Int) {
        ui.buffering.isVisible = state == Player.STATE_BUFFERING
        when (state) {
            Player.STATE_READY -> {
                retries = 0
                played = true
                ui.error.isVisible = false
            }
            // The server has cut a live stream: reconnect.
            Player.STATE_ENDED -> if (isVod()) showControls(true) else retryOr { showError(null) }
            else -> Unit
        }
        updateProgress()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        ui.play.setImageResource(if (playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
        keepControls()
    }

    override fun onVideoSizeChanged(size: VideoSize) {
        if (size.height > 0) {
            ui.videoFrame.setAspectRatio(size.width * size.pixelWidthHeightRatio / size.height)
        }
        updateButtons()
    }

    override fun onRenderedFirstFrame() {
        drawn = true
        ui.shutter.isVisible = false
    }

    private fun coverVideo() {
        drawn = false
        ui.shutter.isVisible = true
        ui.subtitles.setCues(emptyList())
    }

    override fun onCues(cueGroup: CueGroup) {
        ui.subtitles.setCues(cueGroup.cues)
    }

    override fun onTracksChanged(tracks: Tracks) {
        radio = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.containsType(C.TRACK_TYPE_VIDEO)
        // If it goes on without the screen, there is no need to keep it on: there is nothing to see.
        ui.root.keepScreenOn = !(radio && goesOnInBackground())
        updateButtons()
        panel?.takeIf { it.level == null }?.let(::fillPanel) // a slider may be in use
        // Without any track to play there is no error: the screen would stay black.
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO || it.type == C.TRACK_TYPE_AUDIO }
        if (!background && groups.isNotEmpty() && groups.none { it.isSelected }) {
            val protected = groups.any { group ->
                (0 until group.length).any { group.getTrackSupport(it) == C.FORMAT_UNSUPPORTED_DRM }
            }
            player?.stop()
            return showError(getString(if (protected) R.string.play_err_drm else R.string.play_err_format))
        }
        if (!warnedAudio && tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            warnedAudio = true
            Toast.makeText(this, R.string.audio_unsupported, Toast.LENGTH_LONG).show()
        }
        if (Settings.subtitles) showSubtitles()
    }

    /** Turns on the best subtitles of the channel, unless the user has chosen others or none. */
    private fun showSubtitles() {
        val player = player ?: return
        val parameters = player.trackSelectionParameters
        val tracks = tracks(C.TRACK_TYPE_TEXT)
        if (C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes || tracks.any { it.selected || isOverridden(it) }) return
        val language = textLocale().language
        val best = tracks.filter { it.playable }.maxWithOrNull(
            compareBy(
                { it.format.language?.let(Locale::forLanguageTag)?.language == language },
                { !it.isClosedCaptions }, // often announced but empty
                { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 },
            )
        ) ?: return
        player.trackSelectionParameters = parameters.buildUpon().setOverrideForType(best.toOverride()).build()
    }

    override fun onPlayerError(error: PlaybackException) {
        val player = player ?: return
        val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
            }
            // Many IPTV addresses are HLS even if they do not end in .m3u8.
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED && guessedType == null -> {
                guessedType = MimeTypes.APPLICATION_M3U8
                start(player)
            }
            // And some are DASH.
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED &&
                guessedType == MimeTypes.APPLICATION_M3U8 -> {
                guessedType = MimeTypes.APPLICATION_MPD
                start(player)
            }
            error.errorCode in 2000..2999 && (status == null || status >= 500) -> retryOr { showError(error) }
            // Something in the stream that the decoder could not take: another song, an ad…
            radio && played && error.errorCode in 3000..4999 -> retryOr { showError(error) }
            else -> showError(error)
        }
    }

    private fun retryOr(giveUp: () -> Unit) {
        // Without looking at the screen, it is better to wait for the connection to come back.
        if (retries >= if (background) MAX_RETRIES_BACKGROUND else MAX_RETRIES) return giveUp()
        retries++
        stayAwake()
        ui.buffering.isVisible = true
        handler.removeCallbacks(reconnect)
        handler.postDelayed(reconnect, retries.coerceAtMost(6) * 1_500L)
    }

    private fun showError(error: PlaybackException?) {
        val status = (error?.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val notVideo = status == null && error != null && error.errorCode in 3000..3999
        val text = when {
            status == 403 || status == 451 -> getString(R.string.play_err_forbidden, status)
            status == 404 || status == 410 -> getString(R.string.play_err_gone, status)
            status != null -> getString(R.string.play_err_http, status)
            error == null || error.errorCode in 2000..2999 -> getString(R.string.play_err_network)
            notVideo -> getString(R.string.play_err_content)
            error.errorCode in 4000..4999 -> getString(R.string.play_err_format)
            error.errorCode in 6000..6999 -> getString(R.string.play_err_drm)
            else -> getString(R.string.play_err_generic)
        }
        showError(text, notVideo && channel?.let { mayBePage(it.url) } == true)
    }

    private fun showError(text: String, browser: Boolean = false) {
        ui.retry.isVisible = true
        ui.openApp.isVisible = false
        ui.openBrowser.isVisible = browser
        showMessage(getString(R.string.play_error_title), text)
        ui.retry.requestFocus()
    }

    /** The channel is a page of a video platform: instead of trying to play it, offers to open it outside. */
    private fun showPlatform(name: String) {
        handler.removeCallbacks(reconnect)
        player?.run {
            stop()
            clearMediaItems()
        }
        ui.retry.isVisible = false
        ui.openApp.isVisible = true
        ui.openBrowser.isVisible = true
        showMessage(getString(R.string.platform_title, name), getString(R.string.platform_text))
        ui.openApp.requestFocus()
    }

    private fun showMessage(title: String, text: String) {
        ui.errorTitle.text = title
        ui.errorText.text = text
        closePanel()
        coverVideo()
        ui.buffering.isVisible = false
        ui.error.isVisible = true
        updateButtons()
        showControls(true)
        publish()
    }

    /** Opens the channel in the app Android has for that address (without one, the browser) or always in the browser. */
    private fun openOutside(browser: Boolean) {
        val url = channel?.url ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE)
        // Looking for who opens any web address leaves out the apps of each platform.
        if (browser) {
            intent.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
        }
    }

    /** Works both for the current channel and for any other in the list. */
    private fun toggleFavorite(target: Channel) {
        val changed = target.copy(fav = !target.fav)
        channel?.takeIf { it.url == changed.url }?.let {
            channel = it.copy(fav = changed.fav)
            showFavorite(ui.fav, changed.fav, R.color.text, look)
        }
        channels.update(changed)
        Repo.setFavorite(changed.id, changed.fav) { channels.update(changed) }
        keepControls()
    }

    private fun showQueue() {
        if (channels.ids !== Repo.queue) channels.submit(Repo.queue)
        channels.currentId = channelId
        val format = NumberFormat.getInstance(textLocale())
        below.place.text = getString(
            R.string.place,
            format.format(channels.ids.indexOf(channelId) + 1), format.format(channels.ids.size)
        )
        below.channels.post { revealCurrent() }
    }

    private fun showUrl() {
        val url = channel?.url ?: return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.channel_url)
            .setMessage(url)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.copy) { _, _ ->
                getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText(getString(R.string.channel_url), url))
                // Since Android 13 the system already reports it.
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .show()
        dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    /** Stream details: resolution, frames per second, codecs and bitrate. */
    private fun updateTech() {
        val video = player?.videoFormat
        val audio = player?.audioFormat
        val parts = ArrayList<String>()
        if (video != null) {
            if (video.width > 0 && video.height > 0) parts += "${video.width}×${video.height}"
            if (video.frameRate > 0) parts += "${Math.round(video.frameRate)} fps"
            codecName(video.sampleMimeType)?.let { parts += it }
            if (video.bitrate > 0) parts += String.format(textLocale(), "%.1f Mbps", video.bitrate / 1_000_000f)
        }
        if (audio != null) {
            val layout = when (audio.channelCount) {
                1 -> "mono"
                2 -> getString(R.string.stereo)
                6 -> "5.1"
                8 -> "7.1"
                else -> null
            }
            listOfNotNull(codecName(audio.sampleMimeType), layout).joinToString(" ")
                .takeIf { it.isNotEmpty() }?.let { parts += it }
            val bitrate = tracks(C.TRACK_TYPE_AUDIO).find { it.selected }?.format?.bitrate ?: 0
            if (radio && bitrate > 0) parts += "${bitrate / 1000} kbps"
        }
        val text = parts.joinToString(" · ")
        if (below.tech.text.toString() != text) below.tech.text = text
    }

    private fun codecName(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_H265 -> "HEVC"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "AC-3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        else -> mime.substringAfter('/').substringAfterLast('.').uppercase(Locale.ROOT)
    }

    // --- Controls ---

    /** Whether it is playing or loading, that is, neither paused nor finished. */
    private fun isActive() = player?.run { playWhenReady && playbackState != Player.STATE_ENDED } == true

    private fun showControls(show: Boolean) {
        applySystemBars() // the keyboard or other windows may have brought them back
        ui.controls.isVisible = show
        ui.center.isVisible = !ui.error.isVisible
        updateRadio()
        if (show) {
            if (!ui.root.isInTouchMode && ui.controls.findFocus() == null) ui.play.requestFocus()
            keepControls()
        } else {
            handler.removeCallbacks(hideControls)
        }
    }

    /** Restarts the countdown to hide the controls. */
    private fun keepControls() {
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, CONTROLS_MS)
    }

    private fun updateProgress() {
        if (portrait) updateTech()
        val player = player ?: return
        val vod = isVod() && !ui.error.isVisible
        ui.seekRow.isVisible = vod
        ui.live.isVisible = !vod && player.playbackState == Player.STATE_READY
        if (!vod || seeking || !ui.controls.isVisible) return
        ui.position.text = time(player.currentPosition)
        ui.duration.text = time(player.duration)
        ui.seek.progress = (player.currentPosition * SEEK_STEPS / player.duration.coerceAtLeast(1)).toInt()
        ui.seek.secondaryProgress = player.bufferedPercentage * SEEK_STEPS / 100
    }

    private fun seekTarget(): Long = (player?.duration ?: 0) * ui.seek.progress / SEEK_STEPS

    private fun time(ms: Long): String = Util.getStringForTime(StringBuilder(), Formatter(Locale.getDefault()), ms)

    private fun nextAspect() {
        val next = ((ui.aspect.tag as? Int ?: 0) + 1) % 3
        setAspect(next)
        getPreferences(MODE_PRIVATE).edit().putInt("aspect", next).apply()
        keepControls()
    }

    private fun setAspect(mode: Int) {
        ui.aspect.tag = mode
        val (resize, label) = when (mode) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.aspect_zoom
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.aspect_fill
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.aspect_fit
        }
        ui.videoFrame.resizeMode = resize
        ui.aspect.setText(label)
        ui.aspect.contentDescription = getString(R.string.aspect) + ": " + getString(label)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    zap(1)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    zap(-1)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                    togglePlay()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!portrait && !ui.controls.isVisible && panel == null) {
                        showControls(true)
                        ui.play.requestFocus()
                        return true
                    }
                    keepControls()
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // --- Quality, audio and subtitles ---

    /** A specific track within the groups offered by the channel. */
    private class Track(val group: Tracks.Group, val index: Int) {
        val format: Format get() = group.getTrackFormat(index)
        val supported get() = group.isTrackSupported(index)

        /** The device knows the format, even if it does not guarantee this resolution or profile. */
        val playable get() = group.isTrackSupported(index, true)
        val selected get() = group.isTrackSelected(index)
        val isClosedCaptions
            get() = format.sampleMimeType == MimeTypes.APPLICATION_CEA608 ||
                format.sampleMimeType == MimeTypes.APPLICATION_CEA708

        fun toOverride() = TrackSelectionOverride(group.mediaTrackGroup, index)
    }

    private fun tracks(type: Int): List<Track> =
        player?.currentTracks?.groups.orEmpty()
            .filter { it.type == type }
            .flatMap { group -> (0 until group.length).map { Track(group, it) } }

    private fun override(type: Int): TrackSelectionOverride? =
        player?.trackSelectionParameters?.overrides?.values?.find { it.type == type }

    /**
     * Sets the default resolution. If the channel does not have it, the player uses the next lower
     * one and, failing that, the lowest. With zero it adapts to the connection again.
     */
    private fun TrackSelectionParameters.Builder.preferHeight(height: Int) =
        if (height == 0) clearVideoSizeConstraints().setMinVideoSize(0, 0)
        else setMaxVideoSize(Int.MAX_VALUE, height).setMinVideoSize(0, height)

    /** The quality follows the connection: neither chosen in this channel nor set by default. */
    private fun isAdaptive() =
        override(C.TRACK_TYPE_VIDEO) == null && player?.trackSelectionParameters?.minVideoHeight == 0

    /** Chosen by hand, or the one matching the default resolution. */
    private fun isChosen(track: Track): Boolean = when {
        isAdaptive() -> false
        override(C.TRACK_TYPE_VIDEO) != null -> isOverridden(track)
        else -> track.selected && player?.videoFormat.let {
            it == null || it.height == track.format.height && it.bitrate == track.format.bitrate
        }
    }

    private fun isOverridden(track: Track): Boolean =
        override(track.group.type)?.let {
            it.mediaTrackGroup == track.group.mediaTrackGroup && track.index in it.trackIndices
        } == true

    private fun updateButtons() {
        val height = player?.videoFormat?.height?.takeIf { it > 0 } ?: player?.videoSize?.height ?: 0
        ui.quality.text = when {
            height <= 0 -> getString(R.string.quality)
            isAdaptive() && tracks(C.TRACK_TYPE_VIDEO).size > 1 ->
                getString(R.string.quality_auto_now, "${height}p")
            else -> "${height}p"
        }
        // Buttons with nothing to offer in this channel are dimmed.
        val ready = ui.error.isVisible.not()
        ui.quality.isEnabled = ready
        ui.audio.isEnabled = ready
        ui.subs.isEnabled = ready
        ui.quality.alpha = if (tracks(C.TRACK_TYPE_VIDEO).size > 1) 1f else DIMMED
        ui.audio.alpha = if (tracks(C.TRACK_TYPE_AUDIO).size > 1) 1f else DIMMED
        ui.subs.alpha = if (tracks(C.TRACK_TYPE_TEXT).isNotEmpty()) 1f else DIMMED
    }

    private fun openPanel(which: Panel) {
        panel = which
        controlsBeforePanel = ui.controls.isVisible
        placePanel()
        fillPanel(which)
        ui.panel.isVisible = true
        showControls(false)
        if (!ui.root.isInTouchMode) (levelRow ?: ui.panelItems.getChildAt(0) ?: ui.panelClose).requestFocus()
    }

    /** Closing it does not bring up the controls, unless they were already visible with the video stopped. */
    private fun closePanel() {
        val closed = panel ?: return
        panel = null
        ui.panel.isVisible = false
        placePanel()
        showControls(controlsBeforePanel && !isActive())
        // With a remote or keyboard, in portrait the focus returns to the button that opened it.
        if (portrait && !ui.root.isInTouchMode) when (closed) {
            Panel.QUALITY -> ui.quality
            Panel.AUDIO -> ui.audio
            Panel.SUBTITLES -> ui.subs
            Panel.BRIGHTNESS -> ui.brightness
            Panel.VOLUME -> ui.volume
        }.requestFocus()
    }

    private fun fillPanel(which: Panel) {
        ui.panelItems.removeAllViews()
        levelRow?.let(ui.panelHeader::removeView)
        levelRow = null
        when (which) {
            Panel.QUALITY -> fillQuality()
            Panel.AUDIO -> fillAudio()
            Panel.SUBTITLES -> fillSubtitles()
            Panel.BRIGHTNESS, Panel.VOLUME -> which.level?.let(::fillLevel)
        }
    }

    private fun fillQuality() {
        ui.panelTitle.setText(R.string.quality)
        val tracks = tracks(C.TRACK_TYPE_VIDEO)
        if (tracks.size < 2) return addNote(R.string.none_quality)
        addOption(getString(R.string.quality_auto), isAdaptive()) {
            select { it.clearOverridesOfType(C.TRACK_TYPE_VIDEO).preferHeight(0) }
        }
        tracks.sortedWith(compareByDescending<Track> { it.format.height }.thenByDescending { it.format.bitrate })
            .mapIndexed { i, track -> track to qualityLabel(track.format, i + 1) }
            // Some channels repeat the same quality for each audio track.
            .groupBy({ it.second }, { it.first })
            .forEach { (label, same) ->
                val track = same.find { isChosen(it) } ?: same.find { it.supported } ?: same.first()
                addTrack(track, label, isChosen(track))
            }
    }

    private fun qualityLabel(format: Format, number: Int): String {
        val parts = ArrayList<String>()
        if (format.height > 0) parts += "${format.height}p"
        if (format.frameRate > 30.5f) parts += "${Math.round(format.frameRate)} fps"
        if (format.bitrate > 0) parts += String.format(textLocale(), "%.1f Mbps", format.bitrate / 1_000_000f)
        return if (parts.isEmpty()) getString(R.string.quality_n, number) else parts.joinToString(" · ")
    }

    private fun fillAudio() {
        ui.panelTitle.setText(R.string.audio)
        val tracks = tracks(C.TRACK_TYPE_AUDIO)
        if (tracks.isEmpty()) return addNote(R.string.none_audio)
        tracks.forEachIndexed { i, track ->
            val format = track.format
            val channels = when (format.channelCount) {
                6 -> "5.1"
                8 -> "7.1"
                else -> null
            }
            val name = trackName(format) ?: getString(R.string.audio_n, i + 1)
            addTrack(track, listOfNotNull(name, channels).joinToString(" · "), track.selected)
        }
    }

    private fun fillSubtitles() {
        ui.panelTitle.setText(R.string.subtitles)
        val tracks = tracks(C.TRACK_TYPE_TEXT)
        if (tracks.isEmpty()) return addNote(R.string.none_subtitles)
        addOption(getString(R.string.subtitles_off), tracks.none { it.selected }) {
            select {
                it.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            }
        }
        tracks.forEachIndexed { i, track ->
            val name = trackName(track.format)
                ?: if (track.isClosedCaptions) getString(R.string.subtitles_cc) else getString(R.string.subtitles_n, i + 1)
            addTrack(track, name, track.selected)
        }
    }

    private fun fillLevel(kind: Levels.Kind) {
        val row = ItemLevelBinding.inflate(LayoutInflater.from(look), ui.panelHeader, false)
        ui.panelHeader.addView(row.root, 0)
        levelRow = row.root
        row.icon.setImageDrawable(ContextCompat.getDrawable(look, kind.icon))
        row.value.text = percent(levels[kind])
        row.bar.contentDescription = getString(kind.label)
        row.bar.max = levels.steps(kind)
        row.bar.keyProgressIncrement = 1
        row.bar.progress = (levels[kind] * row.bar.max).roundToInt()
        row.bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val value = progress.toFloat() / bar.max
                if (fromUser) levels[kind] = value
                row.value.text = percent(value)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    private fun percent(value: Float): String =
        NumberFormat.getPercentInstance(textLocale()).format(value.toDouble())

    /** Shows for a moment the value that a finger is changing over the video. */
    private fun showLevel(kind: Levels.Kind, value: Float) {
        ui.levelIcon.setImageResource(kind.icon)
        ui.levelBar.progress = (value * 100).roundToInt()
        ui.levelText.text = percent(value)
        ui.level.isVisible = true
        handler.removeCallbacks(hideLevel)
        handler.postDelayed(hideLevel, LEVEL_MS)
    }

    /** Name of the track: the one given by the channel or, if missing, its language. */
    private fun trackName(format: Format): String? {
        val language = format.language?.takeIf { it != C.LANGUAGE_UNDETERMINED && it.isNotEmpty() }?.let {
            val locale = Locale.forLanguageTag(it)
            // Private codes (qaa, qad…) have no name and mean nothing to the user.
            locale.getDisplayName(textLocale()).takeIf { name -> name.isNotEmpty() && !name.equals(it, ignoreCase = true) }
                ?.replaceFirstChar { c -> c.titlecase() }
        }
        val label = format.label?.takeIf { it.isNotBlank() }
        return when {
            label == null -> language
            language == null || label.contains(language, ignoreCase = true) -> label
            else -> "$language · $label"
        }
    }

    private fun addTrack(track: Track, label: String, checked: Boolean) {
        val text = when {
            track.supported -> label
            track.playable -> getString(R.string.maybe_unsupported, label)
            else -> getString(R.string.unsupported, label)
        }
        val row = addOption(text, checked) {
            select {
                it.setTrackTypeDisabled(track.group.type, false)
                    .setOverrideForType(track.toOverride())
            }
        }
        if (!track.playable) {
            row.isEnabled = false
            row.alpha = DIMMED
        }
    }

    private fun addOption(label: String, checked: Boolean, onClick: () -> Unit): TextView {
        val row = LayoutInflater.from(look).inflate(R.layout.item_option, ui.panelItems, false) as TextView
        row.text = label
        row.isSelected = checked
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (checked) R.drawable.ic_check else 0, 0)
        row.setOnClickListener { onClick() }
        ui.panelItems.addView(row)
        return row
    }

    private fun addNote(text: Int) {
        val row = LayoutInflater.from(look).inflate(R.layout.item_option, ui.panelItems, false) as TextView
        row.setText(text)
        row.isFocusable = false
        ui.panelItems.addView(row)
    }

    private fun select(change: (TrackSelectionParameters.Builder) -> TrackSelectionParameters.Builder) {
        val player = player ?: return
        player.trackSelectionParameters = change(player.trackSelectionParameters.buildUpon()).build()
        updateButtons()
        closePanel()
    }

    companion object {
        const val EXTRA_ID = "channel"
        const val EXTRA_FAVORITES = "favorites"

        /** Only brings back to the screen what is playing. */
        const val EXTRA_RETURN = "return"
        private const val MAX_RETRIES = 4
        private const val MAX_RETRIES_BACKGROUND = 20
        private const val AWAKE_MS = 30_000L
        private const val CONTROLS_MS = 4_000L
        private const val LEVEL_MS = 800L
        private const val SEEK_STEPS = 1000
        private const val DIMMED = 0.5f
    }
}
