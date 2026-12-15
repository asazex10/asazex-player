package com.asazex.player

import android.app.PictureInPictureParams
import android.content.ContentUris
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityPlayerBinding
import com.asazex.player.util.FormatUtils
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var store: PlaybackStore
    private lateinit var audioManager: AudioManager
    private var player: ExoPlayer? = null

    private var videoIds: LongArray = LongArray(0)
    private var directUris: Array<String> = emptyArray()
    private var directTitles: Array<String> = emptyArray()
    private val isDirect: Boolean get() = directUris.isNotEmpty()
    private var startIndex: Int = 0
    private var mediaType: String = MEDIA_VIDEO
    private val isAudio: Boolean get() = mediaType == MEDIA_AUDIO
    private var inPip: Boolean = false

    private val handler = Handler(Looper.getMainLooper())
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveCurrentPosition()
            handler.postDelayed(this, SAVE_INTERVAL_MS)
        }
    }

    // Gesture state
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var gestureMode = Gesture.NONE
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var seekDeltaMs = 0L
    private var lastTapTime = 0L
    private var lastTapX = 0f

    private enum class Gesture { NONE, SEEK, BRIGHTNESS, VOLUME }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = PlaybackStore(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: MEDIA_VIDEO
        if (isAudio) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        videoIds = intent.getLongArrayExtra(EXTRA_VIDEO_IDS) ?: LongArray(0)
        directUris = intent.getStringArrayExtra(EXTRA_URIS) ?: emptyArray()
        directTitles = intent.getStringArrayExtra(EXTRA_TITLES) ?: emptyArray()
        val count = if (directUris.isNotEmpty()) directUris.size else videoIds.size
        startIndex = intent.getIntExtra(EXTRA_INDEX, 0)
            .coerceIn(0, maxOf(0, count - 1))
        if (count == 0) {
            finish()
            return
        }

        hideSystemBars()
        setupButtons()
        setupGestures()
        initializePlayer()
    }

    // ----- Player setup -----

    private fun initializePlayer() {
        val exoPlayer = ExoPlayer.Builder(this).build()
        player = exoPlayer
        binding.playerView.player = exoPlayer
        exoPlayer.setWakeMode(C.WAKE_MODE_LOCAL)

        val collection = if (isAudio) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val items = if (isDirect) {
            directUris.mapIndexed { index, uri ->
                MediaItem.Builder().setUri(Uri.parse(uri))
                    .setMediaId("direct_$index").build()
            }
        } else {
            videoIds.map { id ->
                val uri = ContentUris.withAppendedId(collection, id)
                MediaItem.Builder().setUri(uri).setMediaId(id.toString()).build()
            }
        }
        val resumeMs = store.resumePosition(currentMediaKey(startIndex))
        exoPlayer.setMediaItems(items, startIndex, resumeMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        exoPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                updateTitle()
                if (!isAudio && !isDirect) currentVideoId()?.let { store.addRecent(it) }
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity, R.string.playback_error, Toast.LENGTH_LONG
                ).show()
            }
        })

        binding.playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                binding.topBar.visibility =
                    if (visibility == View.VISIBLE && !inPip) View.VISIBLE else View.GONE
            }
        )
        updateTitle()
        if (!isAudio && !isDirect) store.addRecent(videoIds[startIndex])
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
    }

    private fun currentVideoId(): Long? {
        val index = player?.currentMediaItemIndex ?: return null
        return videoIds.getOrNull(index)
    }

    private fun mediaKey(id: Long): String =
        if (isAudio) "pos_audio_$id" else "pos_$id"

    private fun updateTitle() {
        if (isDirect) {
            val index = player?.currentMediaItemIndex ?: startIndex
            binding.videoTitle.text = directTitles.getOrNull(index) ?: ""
            return
        }
        val id = currentVideoId() ?: return
        binding.videoTitle.text = if (isAudio) {
            VideoRepository.queryAudioTitle(contentResolver, id) ?: ""
        } else {
            VideoRepository.queryTitle(contentResolver, id) ?: ""
        }
    }

    private fun saveCurrentPosition() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        if (!isDirect && currentVideoId() == null) return
        store.savePosition(currentMediaKey(index), p.currentPosition, p.duration)
    }

    private fun currentMediaKey(index: Int): String = if (isDirect) {
        "pos_vault_" + (directUris.getOrNull(index)?.hashCode() ?: index)
    } else {
        mediaKey(videoIds.getOrNull(index) ?: 0L)
    }

    // ----- Buttons / dialogs -----

    private fun setupButtons() {
        binding.speedButton.setOnClickListener { showSpeedDialog() }
        binding.audioButton.setOnClickListener { showTrackDialog(C.TRACK_TYPE_AUDIO) }
        binding.subtitleButton.setOnClickListener { showTrackDialog(C.TRACK_TYPE_TEXT) }
        binding.pipButton.setOnClickListener { enterPip() }
    }

    private fun showSpeedDialog() {
        val p = player ?: return
        val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val labels = speeds.map { "${it}×" }.toTypedArray()
        val current = speeds.indexOfFirst { abs(it - p.playbackParameters.speed) < 0.01f }
        AlertDialog.Builder(this)
            .setTitle(R.string.speed)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                p.setPlaybackSpeed(speeds[which])
                dialog.dismiss()
            }
            .show()
    }

    private fun showTrackDialog(trackType: Int) {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == trackType }
        val isSubtitle = trackType == C.TRACK_TYPE_TEXT
        if (groups.isEmpty()) {
            Toast.makeText(
                this,
                if (isSubtitle) R.string.no_subtitle_tracks else R.string.no_audio_tracks,
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        // Flatten (group, trackIndex) pairs into a selectable list.
        data class Option(val group: Tracks.Group?, val trackIndex: Int, val label: String)

        val options = mutableListOf<Option>()
        options.add(
            Option(
                null, -1,
                getString(if (isSubtitle) R.string.track_off else R.string.track_default)
            )
        )
        var selectedIndex = 0
        for (group in groups) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val label = buildString {
                    append(format.label ?: format.language ?: "Track ${options.size}")
                    if (trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
                        append(" • ").append(format.channelCount).append("ch")
                    }
                    format.codecs?.let { append(" • ").append(it) }
                }
                if (group.isTrackSelected(i)) selectedIndex = options.size
                options.add(Option(group, i, label))
            }
        }
        if (isSubtitle && groups.none { g -> (0 until g.length).any { g.isTrackSelected(it) } }) {
            selectedIndex = 0
        }

        AlertDialog.Builder(this)
            .setTitle(if (isSubtitle) R.string.subtitles else R.string.audio)
            .setSingleChoiceItems(
                options.map { it.label }.toTypedArray(), selectedIndex
            ) { dialog, which ->
                val option = options[which]
                val builder = p.trackSelectionParameters.buildUpon()
                if (option.group == null) {
                    if (isSubtitle) {
                        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    } else {
                        builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    }
                } else {
                    if (isSubtitle) builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    builder.setOverrideForType(
                        TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex)
                    )
                }
                p.trackSelectionParameters = builder.build()
                dialog.dismiss()
            }
            .show()
    }

    // ----- Gestures -----

    private fun setupGestures() {
        binding.playerView.setOnTouchListener { view, event ->
            handleTouch(view, event)
        }
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        val width = view.width.toFloat().coerceAtLeast(1f)
        val height = view.height.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                gestureMode = Gesture.NONE
                seekDeltaMs = 0L
                startBrightness = currentBrightness()
                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                return false // let PlayerView see the down event
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (gestureMode == Gesture.NONE &&
                    (abs(dx) > TOUCH_SLOP || abs(dy) > TOUCH_SLOP)
                ) {
                    gestureMode = when {
                        abs(dx) > abs(dy) -> Gesture.SEEK
                        downX < width / 2 -> Gesture.BRIGHTNESS
                        else -> Gesture.VOLUME
                    }
                }
                when (gestureMode) {
                    Gesture.SEEK -> {
                        val duration = player?.duration ?: 0L
                        if (duration > 0) {
                            seekDeltaMs =
                                ((dx / width) * MAX_SEEK_MS).toLong()
                                    .coerceIn(-duration, duration)
                            val target = ((player?.currentPosition ?: 0L) + seekDeltaMs)
                                .coerceIn(0, duration)
                            val sign = if (seekDeltaMs >= 0) "+" else "-"
                            showIndicator(
                                "$sign${FormatUtils.duration(abs(seekDeltaMs))}" +
                                    "  /  ${FormatUtils.duration(target)}"
                            )
                        }
                        return true
                    }
                    Gesture.BRIGHTNESS -> {
                        val fraction = (-dy / height).coerceIn(-1f, 1f)
                        val brightness =
                            (startBrightness + fraction).coerceIn(0.01f, 1f)
                        val params = window.attributes
                        params.screenBrightness = brightness
                        window.attributes = params
                        showIndicator("☀ ${(brightness * 100).toInt()}%")
                        return true
                    }
                    Gesture.VOLUME -> {
                        val maxVolume =
                            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val fraction = (-dy / height).coerceIn(-1f, 1f)
                        val volume = (startVolume + fraction * maxVolume)
                            .toInt().coerceIn(0, maxVolume)
                        audioManager.setStreamVolume(
                            AudioManager.STREAM_MUSIC, volume, 0
                        )
                        val percent = if (maxVolume > 0) volume * 100 / maxVolume else 0
                        showIndicator("🔊 $percent%")
                        return true
                    }
                    Gesture.NONE -> return false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasGesture = gestureMode != Gesture.NONE
                if (gestureMode == Gesture.SEEK && seekDeltaMs != 0L) {
                    player?.let { p ->
                        val target = (p.currentPosition + seekDeltaMs)
                            .coerceIn(0, maxOf(0L, p.duration))
                        p.seekTo(target)
                    }
                }
                gestureMode = Gesture.NONE
                hideIndicator()
                if (wasGesture) return true

                // Tap: check for double-tap seek on left/right thirds.
                val tapDuration = event.eventTime - downTime
                if (tapDuration < TAP_TIMEOUT_MS) {
                    val now = event.eventTime
                    val isDoubleTap = now - lastTapTime < DOUBLE_TAP_MS &&
                        abs(event.x - lastTapX) < width / 3
                    if (isDoubleTap) {
                        lastTapTime = 0L
                        player?.let { p ->
                            val delta = if (event.x < width / 2) -10_000L else 10_000L
                            val target = (p.currentPosition + delta)
                                .coerceIn(0, maxOf(0L, p.duration))
                            p.seekTo(target)
                            showIndicator(
                                if (delta < 0) "⏪ -0:10" else "⏩ +0:10"
                            )
                            handler.postDelayed({ hideIndicator() }, 600)
                        }
                        return true
                    }
                    lastTapTime = now
                    lastTapX = event.x
                }
                return false // single tap toggles the controller via PlayerView
            }
        }
        return false
    }

    private fun currentBrightness(): Float {
        val value = window.attributes.screenBrightness
        return if (value in 0f..1f) value else 0.5f
    }

    private fun showIndicator(text: String) {
        binding.gestureIndicator.text = text
        binding.gestureIndicator.visibility = View.VISIBLE
    }

    private fun hideIndicator() {
        binding.gestureIndicator.visibility = View.GONE
    }

    // ----- Picture-in-Picture -----

    private fun enterPip() {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(true)
        }
        enterPictureInPictureMode(builder.build())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying == true && !inPip) enterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        binding.topBar.visibility = if (inPip) View.GONE else View.VISIBLE
        binding.playerView.useController = !inPip
    }

    // ----- Lifecycle -----

    override fun onPause() {
        super.onPause()
        saveCurrentPosition()
        if (!inPip) player?.pause()
    }

    override fun onStop() {
        saveCurrentPosition()
        handler.removeCallbacks(saveRunnable)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(saveRunnable)
        binding.playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    companion object {
        const val EXTRA_VIDEO_IDS = "extra_video_ids"
        const val EXTRA_INDEX = "extra_index"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_URIS = "extra_uris"
        const val EXTRA_TITLES = "extra_titles"
        const val MEDIA_VIDEO = "video"
        const val MEDIA_AUDIO = "audio"
        private const val SAVE_INTERVAL_MS = 5_000L
        private const val TOUCH_SLOP = 24f
        private const val TAP_TIMEOUT_MS = 250L
        private const val DOUBLE_TAP_MS = 300L
        private const val MAX_SEEK_MS = 180_000f
    }
}
