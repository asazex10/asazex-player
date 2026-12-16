package com.asazex.player

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityPlayerBinding
import com.asazex.player.util.FormatUtils
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var store: PlaybackStore
    private lateinit var prefs: SharedPreferences
    private lateinit var audioManager: AudioManager
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null

    private var videoIds: LongArray = LongArray(0)
    private var directUris: Array<String> = emptyArray()
    private var directTitles: Array<String> = emptyArray()
    private val isDirect: Boolean get() = directUris.isNotEmpty()
    private var startIndex: Int = 0
    private var mediaType: String = MEDIA_VIDEO
    private val isAudio: Boolean get() = mediaType == MEDIA_AUDIO
    private var inPip: Boolean = false
    private var videoWidth = 0
    private var videoHeight = 0

    // Tool state
    private var nightMode = false
    private var shuffleOn = false
    private var loopMode = Player.REPEAT_MODE_OFF
    private var muted = false
    private var savedVolume = 1f
    private var backgroundPlay = false
    private var rotationMode = ROTATION_AUTO
    private var resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var locked = false
    private var controlsVisible = true
    private var abStart = -1L
    private var abEnd = -1L
    private var sleepEndAt = 0L
    private var scrubbing = false

    private class ToolViews(val container: View, val circle: FrameLayout, val label: TextView)
    private val toolViews = mutableMapOf<String, ToolViews>()
    private var speedTextView: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveCurrentPosition()
            handler.postDelayed(this, SAVE_INTERVAL_MS)
        }
    }
    private val progressRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500L)
        }
    }
    private val hideRunnable = Runnable { setControlsVisible(false) }
    private val sleepRunnable = Runnable {
        sleepEndAt = 0L
        player?.pause()
        refreshToolStates()
        Toast.makeText(this, "Sleep timer: playback paused", Toast.LENGTH_LONG).show()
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
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        nightMode = prefs.getBoolean(KEY_NIGHT, false)
        shuffleOn = prefs.getBoolean(KEY_SHUFFLE, false)
        loopMode = prefs.getInt(KEY_LOOP, Player.REPEAT_MODE_OFF)
        backgroundPlay = prefs.getBoolean(KEY_BACKGROUND, false)
        rotationMode = prefs.getInt(KEY_ROTATION, ROTATION_AUTO)

        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: MEDIA_VIDEO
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
        buildToolRow()
        setupButtons()
        setupSeekBar()
        setupGestures()
        applyNightMode()
        applyRotation()
        initializePlayer()
        setControlsVisible(true)
    }

    // ----- Player setup -----

    private fun initializePlayer() {
        val exoPlayer = ExoPlayer.Builder(this).build()
        player = exoPlayer
        binding.playerView.player = exoPlayer
        exoPlayer.setWakeMode(C.WAKE_MODE_LOCAL)
        exoPlayer.shuffleModeEnabled = shuffleOn
        exoPlayer.repeatMode = loopMode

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
                abStart = -1L
                abEnd = -1L
                updateTitle()
                refreshToolStates()
                if (!isAudio && !isDirect) currentVideoId()?.let { store.addRecent(it) }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
                if (rotationMode == ROTATION_AUTO) applyRotation()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon()
                if (isPlaying) scheduleHide() else handler.removeCallbacks(hideRunnable)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updatePlayPauseIcon()
                updateProgress()
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity, R.string.playback_error, Toast.LENGTH_LONG
                ).show()
            }
        })

        updateTitle()
        updatePlayPauseIcon()
        refreshToolStates()
        if (!isAudio && !isDirect) store.addRecent(videoIds[startIndex])
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
        handler.post(progressRunnable)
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

    // ----- Controls overlay -----

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        binding.controlsOverlay.visibility =
            if (visible && !locked && !inPip) View.VISIBLE else View.GONE
        if (visible) scheduleHide()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        if (player?.isPlaying == true && !locked) {
            handler.postDelayed(hideRunnable, AUTO_HIDE_MS)
        }
    }

    private fun updatePlayPauseIcon() {
        val playing = player?.isPlaying == true
        binding.playPauseButton.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun updateProgress() {
        val p = player ?: return
        val duration = p.duration
        val position = p.currentPosition
        if (abStart >= 0 && abEnd > abStart && position >= abEnd) {
            p.seekTo(abStart)
        }
        if (!scrubbing && duration > 0) {
            binding.seekBar.progress =
                ((position.toDouble() / duration) * 1000).toInt().coerceIn(0, 1000)
        }
        binding.currentTime.text = FormatUtils.duration(position)
        val remaining = if (duration > 0) (duration - position).coerceAtLeast(0) else 0
        binding.remainingTime.text = "-" + FormatUtils.duration(remaining)
        if (sleepEndAt > 0) {
            val leftMin = ((sleepEndAt - System.currentTimeMillis()) / 60000L)
                .coerceAtLeast(0)
            toolViews[KEY_SLEEP]?.label?.text =
                getString(R.string.tool_sleep_timer) + "\n${leftMin + 1}m"
        }
    }

    private fun setupSeekBar() {
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val duration = player?.duration ?: 0L
                    if (duration > 0) {
                        val target = duration * progress / 1000
                        binding.currentTime.text = FormatUtils.duration(target)
                        binding.remainingTime.text =
                            "-" + FormatUtils.duration(duration - target)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                scrubbing = true
                handler.removeCallbacks(hideRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                scrubbing = false
                val duration = player?.duration ?: 0L
                if (duration > 0) player?.seekTo(duration * seekBar.progress / 1000)
                scheduleHide()
            }
        })
    }

    private fun setupButtons() {
        binding.backButton.setOnClickListener { finish() }
        binding.audioButton.setOnClickListener { showTrackDialog(C.TRACK_TYPE_AUDIO) }
        binding.subtitleButton.setOnClickListener { showTrackDialog(C.TRACK_TYPE_TEXT) }
        binding.moreButton.setOnClickListener { showMoreMenu(it) }
        binding.prevButton.setOnClickListener {
            player?.let { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() else it.seekTo(0) }
            scheduleHide()
        }
        binding.nextButton.setOnClickListener {
            player?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
            scheduleHide()
        }
        binding.playPauseButton.setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
            updatePlayPauseIcon()
            scheduleHide()
        }
        binding.pipButton.setOnClickListener { enterPip() }
        binding.resizeButton.setOnClickListener { cycleResizeMode() }
        binding.lockButton.setOnClickListener { setLocked(true) }
        binding.unlockButton.setOnClickListener { setLocked(false) }
    }

    private fun setLocked(value: Boolean) {
        locked = value
        binding.unlockButton.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            handler.removeCallbacks(hideRunnable)
            binding.controlsOverlay.visibility = View.GONE
            Toast.makeText(this, "Controls locked", Toast.LENGTH_SHORT).show()
        } else {
            setControlsVisible(true)
        }
    }

    private fun cycleResizeMode() {
        resizeMode = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        binding.playerView.resizeMode = resizeMode
        val name = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
            AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Stretch"
            else -> "Fit"
        }
        Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        scheduleHide()
    }

    private fun showMoreMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, R.string.speed)
        menu.menu.add(0, 2, 1, R.string.audio)
        menu.menu.add(0, 3, 2, R.string.subtitles)
        menu.menu.add(0, 4, 3, R.string.pip)
        menu.menu.add(0, 5, 4, R.string.details)
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showSpeedDialog()
                2 -> showTrackDialog(C.TRACK_TYPE_AUDIO)
                3 -> showTrackDialog(C.TRACK_TYPE_TEXT)
                4 -> enterPip()
                5 -> showDetailsDialog()
            }
            true
        }
        menu.show()
    }

    private fun showDetailsDialog() {
        val p = player ?: return
        val message = buildString {
            append(binding.videoTitle.text)
            append("\n\nDuration: ").append(FormatUtils.duration(p.duration))
            if (videoWidth > 0) append("\nResolution: ${videoWidth}×$videoHeight")
            append("\nSpeed: ").append(formatSpeed(p.playbackParameters.speed))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.details)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    // ----- Tool row -----

    private data class ToolDef(
        val key: String,
        val labelRes: Int,
        val iconRes: Int,
        val textIcon: String? = null
    )

    private val toolDefs = listOf(
        ToolDef(KEY_NIGHT, R.string.tool_night_mode, R.drawable.ic_night),
        ToolDef(KEY_CUSTOMISE, R.string.tool_customise, R.drawable.ic_customise),
        ToolDef(KEY_SHUFFLE, R.string.tool_shuffle, R.drawable.ic_shuffle),
        ToolDef(KEY_LOOP, R.string.tool_loop, R.drawable.ic_loop),
        ToolDef(KEY_MUTE, R.string.tool_mute, R.drawable.ic_mute),
        ToolDef(KEY_SLEEP, R.string.tool_sleep_timer, R.drawable.ic_sleep_timer),
        ToolDef(KEY_AB, R.string.tool_ab_repeat, 0, "A⇄B"),
        ToolDef(KEY_EQUALIZER, R.string.tool_equalizer, R.drawable.ic_equalizer),
        ToolDef(KEY_SPEED, R.string.speed, 0, "1X"),
        ToolDef(KEY_SCREENSHOT, R.string.tool_screenshot, R.drawable.ic_screenshot),
        ToolDef(KEY_BACKGROUND, R.string.tool_background_play, R.drawable.ic_background_play),
        ToolDef(KEY_ROTATION, R.string.tool_rotation, R.drawable.ic_rotation)
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildToolRow() {
        binding.toolRow.removeAllViews()
        toolViews.clear()
        speedTextView = null
        for (def in toolDefs) {
            if (def.key != KEY_CUSTOMISE &&
                !prefs.getBoolean("show_${def.key}", true)
            ) continue

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
                isClickable = true
                isFocusable = true
            }
            val circle = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                setBackgroundResource(R.drawable.bg_tool_circle)
            }
            if (def.textIcon != null) {
                val text = TextView(this).apply {
                    this.text = def.textIcon
                    textSize = if (def.key == KEY_AB) 13f else 16f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                if (def.key == KEY_SPEED) speedTextView = text
                circle.addView(text)
            } else {
                val icon = ImageView(this).apply {
                    setImageResource(def.iconRes)
                    layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
                }
                circle.addView(icon)
            }
            val label = TextView(this).apply {
                setText(def.labelRes)
                textSize = 11f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
            container.addView(circle)
            container.addView(label)
            container.setOnClickListener { onToolClicked(def.key) }
            binding.toolRow.addView(container)
            toolViews[def.key] = ToolViews(container, circle, label)
        }
        refreshToolStates()
    }

    private fun setToolActive(key: String, active: Boolean) {
        toolViews[key]?.circle?.setBackgroundResource(
            if (active) R.drawable.bg_tool_circle_active else R.drawable.bg_tool_circle
        )
    }

    private fun refreshToolStates() {
        setToolActive(KEY_NIGHT, nightMode)
        setToolActive(KEY_SHUFFLE, shuffleOn)
        setToolActive(KEY_LOOP, loopMode != Player.REPEAT_MODE_OFF)
        setToolActive(KEY_MUTE, muted)
        setToolActive(KEY_SLEEP, sleepEndAt > 0)
        setToolActive(KEY_AB, abStart >= 0)
        setToolActive(KEY_BACKGROUND, backgroundPlay)
        setToolActive(KEY_ROTATION, rotationMode != ROTATION_AUTO)
        toolViews[KEY_LOOP]?.label?.text = when (loopMode) {
            Player.REPEAT_MODE_ONE -> getString(R.string.tool_loop) + "\nOne"
            Player.REPEAT_MODE_ALL -> getString(R.string.tool_loop) + "\nAll"
            else -> getString(R.string.tool_loop)
        }
        if (sleepEndAt <= 0) {
            toolViews[KEY_SLEEP]?.label?.setText(R.string.tool_sleep_timer)
        }
        toolViews[KEY_AB]?.label?.text = when {
            abEnd > abStart && abStart >= 0 ->
                getString(R.string.tool_ab_repeat) + "\nA-B"
            abStart >= 0 -> getString(R.string.tool_ab_repeat) + "\nA set"
            else -> getString(R.string.tool_ab_repeat)
        }
        val speed = player?.playbackParameters?.speed ?: 1f
        speedTextView?.text = formatSpeed(speed).replace("×", "X")
    }

    private fun formatSpeed(speed: Float): String =
        if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "${speed}×"

    private fun onToolClicked(key: String) {
        when (key) {
            KEY_NIGHT -> {
                nightMode = !nightMode
                prefs.edit().putBoolean(KEY_NIGHT, nightMode).apply()
                applyNightMode()
                toast(if (nightMode) "Night Mode on" else "Night Mode off")
            }
            KEY_CUSTOMISE -> showCustomiseDialog()
            KEY_SHUFFLE -> {
                shuffleOn = !shuffleOn
                player?.shuffleModeEnabled = shuffleOn
                prefs.edit().putBoolean(KEY_SHUFFLE, shuffleOn).apply()
                toast(if (shuffleOn) "Shuffle on" else "Shuffle off")
            }
            KEY_LOOP -> {
                loopMode = when (loopMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
                    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
                    else -> Player.REPEAT_MODE_OFF
                }
                player?.repeatMode = loopMode
                prefs.edit().putInt(KEY_LOOP, loopMode).apply()
                toast(
                    when (loopMode) {
                        Player.REPEAT_MODE_ONE -> "Loop one"
                        Player.REPEAT_MODE_ALL -> "Loop all"
                        else -> "Loop off"
                    }
                )
            }
            KEY_MUTE -> {
                val p = player ?: return
                muted = !muted
                if (muted) {
                    savedVolume = p.volume
                    p.volume = 0f
                } else {
                    p.volume = if (savedVolume > 0f) savedVolume else 1f
                }
                toast(if (muted) "Muted" else "Unmuted")
            }
            KEY_SLEEP -> showSleepTimerDialog()
            KEY_AB -> handleAbRepeat()
            KEY_EQUALIZER -> showEqualizerDialog()
            KEY_SPEED -> showSpeedDialog()
            KEY_SCREENSHOT -> takeScreenshot()
            KEY_BACKGROUND -> {
                backgroundPlay = !backgroundPlay
                prefs.edit().putBoolean(KEY_BACKGROUND, backgroundPlay).apply()
                if (backgroundPlay) requestNotificationPermission()
                toast(
                    if (backgroundPlay) "Background Play on"
                    else "Background Play off"
                )
            }
            KEY_ROTATION -> {
                rotationMode = (rotationMode + 1) % 3
                prefs.edit().putInt(KEY_ROTATION, rotationMode).apply()
                applyRotation()
                toast(
                    when (rotationMode) {
                        ROTATION_PORTRAIT -> "Portrait"
                        ROTATION_LANDSCAPE -> "Landscape"
                        else -> "Auto rotation"
                    }
                )
            }
        }
        refreshToolStates()
        scheduleHide()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun applyNightMode() {
        binding.nightOverlay.visibility = if (nightMode) View.VISIBLE else View.GONE
    }

    private fun applyRotation() {
        requestedOrientation = when {
            isAudio && rotationMode == ROTATION_AUTO ->
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            rotationMode == ROTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            rotationMode == ROTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            videoWidth > 0 && videoHeight > videoWidth ->
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            videoWidth > 0 ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun showCustomiseDialog() {
        val defs = toolDefs.filter { it.key != KEY_CUSTOMISE }
        val labels = defs.map { getString(it.labelRes) }.toTypedArray()
        val checked = defs.map { prefs.getBoolean("show_${it.key}", true) }
            .toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.tool_customise)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                val editor = prefs.edit()
                defs.forEachIndexed { index, def ->
                    editor.putBoolean("show_${def.key}", checked[index])
                }
                editor.apply()
                buildToolRow()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSleepTimerDialog() {
        val minutes = intArrayOf(0, 5, 10, 15, 30, 60)
        val labels = arrayOf("Off", "5 minutes", "10 minutes", "15 minutes",
            "30 minutes", "60 minutes")
        AlertDialog.Builder(this)
            .setTitle(R.string.tool_sleep_timer)
            .setItems(labels) { _, which ->
                handler.removeCallbacks(sleepRunnable)
                val mins = minutes[which]
                if (mins == 0) {
                    sleepEndAt = 0L
                    toast("Sleep timer off")
                } else {
                    sleepEndAt = System.currentTimeMillis() + mins * 60_000L
                    handler.postDelayed(sleepRunnable, mins * 60_000L)
                    toast("Sleep timer: $mins minutes")
                }
                refreshToolStates()
            }
            .show()
    }

    private fun handleAbRepeat() {
        val p = player ?: return
        when {
            abStart < 0 -> {
                abStart = p.currentPosition
                toast("A set at ${FormatUtils.duration(abStart)}")
            }
            abEnd < 0 -> {
                val pos = p.currentPosition
                if (pos <= abStart + 500) {
                    toast("Move forward, then tap again to set B")
                    return
                }
                abEnd = pos
                toast("A-B repeat ${FormatUtils.duration(abStart)} - " +
                    FormatUtils.duration(abEnd))
            }
            else -> {
                abStart = -1L
                abEnd = -1L
                toast("A-B repeat off")
            }
        }
        refreshToolStates()
    }

    private fun showSpeedDialog() {
        val p = player ?: return
        val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val labels = speeds.map { formatSpeed(it) }.toTypedArray()
        val current = speeds.indexOfFirst { abs(it - p.playbackParameters.speed) < 0.01f }
        AlertDialog.Builder(this)
            .setTitle(R.string.speed)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                p.setPlaybackSpeed(speeds[which])
                refreshToolStates()
                dialog.dismiss()
            }
            .show()
    }

    private fun showEqualizerDialog() {
        val p = player ?: return
        val eq = try {
            equalizer ?: Equalizer(0, p.audioSessionId).also {
                it.enabled = true
                equalizer = it
            }
        } catch (e: Exception) {
            null
        }
        if (eq == null) {
            toast("Equalizer is not available on this device")
            return
        }
        val range = eq.bandLevelRange
        val minLevel = range[0].toInt()
        val maxLevel = range[1].toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val presetButton = TextView(this).apply {
            text = "Preset: " + try {
                eq.getPresetName(eq.currentPreset)
            } catch (e: Exception) {
                "Custom"
            }
            textSize = 16f
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
        }
        container.addView(presetButton)
        val sliders = mutableListOf<SeekBar>()
        for (band in 0 until eq.numberOfBands) {
            val freqHz = eq.getCenterFreq(band.toShort()) / 1000
            val label = TextView(this).apply {
                text = if (freqHz >= 1000) "${freqHz / 1000} kHz" else "$freqHz Hz"
                textSize = 13f
            }
            container.addView(label)
            val slider = SeekBar(this).apply {
                max = maxLevel - minLevel
                progress = eq.getBandLevel(band.toShort()).toInt() - minLevel
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        seekBar: SeekBar, progress: Int, fromUser: Boolean
                    ) {
                        if (fromUser) {
                            try {
                                eq.setBandLevel(
                                    band.toShort(), (progress + minLevel).toShort()
                                )
                                presetButton.text = "Preset: Custom"
                            } catch (e: Exception) {
                                // ignore unsupported band
                            }
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar) {}
                })
            }
            sliders.add(slider)
            container.addView(slider)
        }
        presetButton.setOnClickListener {
            val presets = (0 until eq.numberOfPresets).map {
                eq.getPresetName(it.toShort())
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.tool_equalizer)
                .setItems(presets) { _, which ->
                    try {
                        eq.usePreset(which.toShort())
                        presetButton.text = "Preset: " + presets[which]
                        sliders.forEachIndexed { band, slider ->
                            slider.progress =
                                eq.getBandLevel(band.toShort()).toInt() - minLevel
                        }
                    } catch (e: Exception) {
                        toast("Preset unavailable")
                    }
                }
                .show()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.tool_equalizer)
            .setView(container)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun takeScreenshot() {
        if (isAudio) {
            toast("Screenshot needs a video")
            return
        }
        val surface = binding.playerView.videoSurfaceView
        val bitmap = (surface as? TextureView)?.bitmap
        if (bitmap == null) {
            toast("Screenshot failed")
            return
        }
        val name = "NSPlayer_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date()) + ".jpg"
        Thread {
            var saved = false
            try {
                val output: OutputStream? = if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_PICTURES + "/NSPlayer"
                        )
                    }
                    val uri = contentResolver.insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                    )
                    uri?.let { contentResolver.openOutputStream(it) }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_PICTURES
                        ), "NSPlayer"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    FileOutputStream(File(dir, name))
                }
                output?.use {
                    saved = bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)
                }
            } catch (e: Exception) {
                saved = false
            }
            runOnUiThread {
                toast(
                    if (saved) "Screenshot saved to Pictures/NSPlayer"
                    else "Screenshot failed"
                )
            }
        }.start()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun showBackgroundNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Background Play",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
        val intent = Intent(this, PlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(binding.videoTitle.text)
            .setContentText("NS. Player is playing in the background")
            .setContentIntent(pending)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Notification permission not granted; playback still continues.
        }
    }

    private fun hideBackgroundNotification() {
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
    }

    // ----- Track dialogs -----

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
        val listener = View.OnTouchListener { view, event -> handleTouch(view, event) }
        binding.playerView.setOnTouchListener(listener)
        binding.controlsOverlay.setOnTouchListener(listener)
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        if (locked || inPip) return true
        val width = binding.root.width.toFloat().coerceAtLeast(1f)
        val height = binding.root.height.toFloat().coerceAtLeast(1f)
        // Coordinates relative to the whole screen for left/right decisions.
        val x = event.rawX
        val y = event.rawY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                downTime = event.eventTime
                gestureMode = Gesture.NONE
                seekDeltaMs = 0L
                startBrightness = currentBrightness()
                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - downX
                val dy = y - downY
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

                val tapDuration = event.eventTime - downTime
                if (tapDuration < TAP_TIMEOUT_MS) {
                    val now = event.eventTime
                    val isDoubleTap = now - lastTapTime < DOUBLE_TAP_MS &&
                        abs(x - lastTapX) < width / 3
                    if (isDoubleTap) {
                        lastTapTime = 0L
                        player?.let { p ->
                            val delta = if (x < width / 2) -10_000L else 10_000L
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
                    lastTapX = x
                    // Single tap toggles the overlay (delayed so a double-tap
                    // does not flicker it).
                    handler.postDelayed({
                        if (lastTapTime == now) {
                            setControlsVisible(!controlsVisible)
                        }
                    }, DOUBLE_TAP_MS)
                    return true
                }
                return false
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
        val ratio = if (videoWidth > 0 && videoHeight > 0) {
            Rational(videoWidth, videoHeight)
        } else {
            Rational(16, 9)
        }
        val builder = PictureInPictureParams.Builder().setAspectRatio(ratio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(true)
        }
        enterPictureInPictureMode(builder.build())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (backgroundPlay) return
        if (player?.isPlaying == true && !inPip && !isAudio) enterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        binding.controlsOverlay.visibility =
            if (inPip || locked) View.GONE
            else if (controlsVisible) View.VISIBLE else View.GONE
        binding.unlockButton.visibility =
            if (!inPip && locked) View.VISIBLE else View.GONE
    }

    // ----- Lifecycle -----

    override fun onPause() {
        super.onPause()
        saveCurrentPosition()
        if (inPip || isFinishing) return
        if (backgroundPlay) {
            if (player?.isPlaying == true) showBackgroundNotification()
        } else {
            player?.pause()
        }
    }

    override fun onStop() {
        saveCurrentPosition()
        handler.removeCallbacks(saveRunnable)
        handler.removeCallbacks(progressRunnable)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        hideBackgroundNotification()
        handler.removeCallbacks(saveRunnable)
        handler.removeCallbacks(progressRunnable)
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
        handler.post(progressRunnable)
        updatePlayPauseIcon()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        hideBackgroundNotification()
        try {
            equalizer?.release()
        } catch (e: Exception) {
            // ignore
        }
        equalizer = null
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

        private const val PREFS = "player_tools"
        private const val KEY_NIGHT = "night"
        private const val KEY_CUSTOMISE = "customise"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_LOOP = "loop"
        private const val KEY_MUTE = "mute"
        private const val KEY_SLEEP = "sleep"
        private const val KEY_AB = "ab"
        private const val KEY_EQUALIZER = "equalizer"
        private const val KEY_SPEED = "speed"
        private const val KEY_SCREENSHOT = "screenshot"
        private const val KEY_BACKGROUND = "background"
        private const val KEY_ROTATION = "rotation"

        private const val ROTATION_AUTO = 0
        private const val ROTATION_PORTRAIT = 1
        private const val ROTATION_LANDSCAPE = 2

        private const val CHANNEL_ID = "background_play"
        private const val NOTIFICATION_ID = 2001

        private const val SAVE_INTERVAL_MS = 5_000L
        private const val AUTO_HIDE_MS = 3_500L
        private const val TOUCH_SLOP = 24f
        private const val TAP_TIMEOUT_MS = 250L
        private const val DOUBLE_TAP_MS = 300L
        private const val MAX_SEEK_MS = 180_000f
    }
}
