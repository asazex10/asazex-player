package com.asazex.player

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.asazex.player.util.AudioLogic
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.MediaControls
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * v3.8 dedicated music screen. Playing audio used to open the video
 * player (black screen); now Music list and Privacy audio open here:
 * album art (embedded/MediaStore, music-icon placeholder), title,
 * artist/album/folder, seek bar with times, play/pause/prev/next,
 * shuffle, repeat (off/all/one), speed, sleep timer, background
 * play with lock-screen/notification controls via PlaybackService.
 * Playlist = the audio list the user came from.
 */
class AudioPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private var uris: List<Uri> = emptyList()
    private var titles: List<String> = emptyList()
    private var artists: List<String> = emptyList()
    private var albums: List<String> = emptyList()
    private var folders: List<String> = emptyList()
    private var isVault: Boolean = false
    private var repeatMode = AudioLogic.RepeatMode.OFF
    private var shuffleOn = false
    private var artwork: Bitmap? = null
    private var artworkForIndex = -1
    private var closed = false
    private var sleepEndAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val scrub = MediaControls.ScrubSeekController()
    // v5.1: same seek-resume watchdog as the video player.
    private var seekWatchdogs: List<Runnable> = emptyList()
    private val seekResumeIntent = MediaControls.SeekResumeIntent()

    private lateinit var artView: ImageView
    private lateinit var artPlaceholder: ImageView
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var counterView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var currentView: TextView
    private lateinit var totalView: TextView
    private lateinit var playPauseButton: ImageButton
    private lateinit var shuffleButton: ImageButton
    private lateinit var repeatButton: ImageButton
    private lateinit var speedView: TextView
    private lateinit var sleepLabel: TextView

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            // v5.1: smoother seek-bar motion (updates are change-only).
            handler.postDelayed(this, 250L)
        }
    }

    private val sleepRunnable = Runnable {
        sleepEndAt = 0L
        pauseManually()
        updateSleepLabel()
        Toast.makeText(
            this, "ঘুমের টাইমার: গান থামানো হয়েছে", Toast.LENGTH_LONG
        ).show()
    }

    private val mediaController = object : PlaybackHub.Controller {
        override fun play() { playManually() }
        override fun pause() { pauseManually() }
        override fun togglePlayPause() {
            player?.let { if (it.isPlaying) pauseManually() else playManually() }
        }
        override fun next() = playNext(manual = true)
        override fun previous() = playPrevious()
        override fun seekTo(positionMs: Long) {
            val p = player ?: return
            // End-clamped; paused stays paused, playing keeps playing.
            seekAndRestore(positionMs, p.playWhenReady)
        }
        override fun seekBy(deltaMs: Long) {
            val p = player ?: return
            seekAndRestore(p.currentPosition + deltaMs, p.playWhenReady)
        }
        override fun close() {
            closed = true
            pauseManually()
            PlaybackService.stop(this@AudioPlayerActivity)
            finish()
        }
        override fun snapshot(): PlaybackHub.Snapshot? {
            val p = player ?: return null
            val index = p.currentMediaItemIndex
            return PlaybackHub.Snapshot(
                title = MediaControls.notificationTitle(
                    titles.getOrNull(index), isVault
                ),
                text = if (isVault) {
                    MediaControls.notificationText(true)
                } else {
                    AudioLogic.artistAlbumLine(
                        artists.getOrNull(index), albums.getOrNull(index),
                        folders.getOrNull(index)
                    ).ifBlank { "NS. Player" }
                },
                durationMs = p.duration,
                positionMs = p.currentPosition,
                isPlaying = p.isPlaying,
                isBuffering = p.playbackState == Player.STATE_BUFFERING,
                speed = p.playbackParameters.speed,
                hasPrevious = uris.size > 1,
                hasNext = uris.size > 1,
                // Privacy audio: no artwork/name leak on lock screen.
                artwork = if (isVault) null else artwork,
                isAudio = true
            )
        }

        override fun queueTitles(): List<String> =
            titles.map { it.ifBlank { "গান" } }

        override fun queueIndex(): Int =
            player?.currentMediaItemIndex ?: -1

        override fun playQueueIndex(index: Int) {
            val p = player ?: return
            if (index in uris.indices) {
                p.seekTo(index, 0L)
                p.playWhenReady = true
                p.play()
                armSeekWatchdog(0L, seekResumeIntent.arm(0L))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_audio)
        artView = findViewById(R.id.audioArt)
        artPlaceholder = findViewById(R.id.audioArtPlaceholder)
        titleView = findViewById(R.id.audioTitle)
        artistView = findViewById(R.id.audioArtist)
        counterView = findViewById(R.id.audioCounter)
        seekBar = findViewById(R.id.audioSeek)
        currentView = findViewById(R.id.audioCurrent)
        totalView = findViewById(R.id.audioTotal)
        playPauseButton = findViewById(R.id.audioPlayPause)
        shuffleButton = findViewById(R.id.audioShuffle)
        repeatButton = findViewById(R.id.audioRepeat)
        speedView = findViewById(R.id.audioSpeed)
        sleepLabel = findViewById(R.id.audioSleepLabel)

        uris = intent.getStringArrayExtra(EXTRA_URIS).orEmpty()
            .map { Uri.parse(it) }
        titles = intent.getStringArrayExtra(EXTRA_TITLES).orEmpty().toList()
        artists = intent.getStringArrayExtra(EXTRA_ARTISTS).orEmpty().toList()
        albums = intent.getStringArrayExtra(EXTRA_ALBUMS).orEmpty().toList()
        folders = intent.getStringArrayExtra(EXTRA_FOLDERS).orEmpty().toList()
        isVault = intent.getBooleanExtra(EXTRA_IS_VAULT, false)
        val startIndex = intent.getIntExtra(EXTRA_INDEX, 0)
            .coerceIn(0, (uris.size - 1).coerceAtLeast(0))

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        shuffleOn = prefs.getBoolean(KEY_SHUFFLE, false)
        repeatMode = AudioLogic.RepeatMode.values().getOrElse(
            prefs.getInt(KEY_REPEAT, 0)
        ) { AudioLogic.RepeatMode.OFF }

        if (uris.isEmpty()) {
            Toast.makeText(this, "কোনো গান পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        val items = uris.mapIndexed { index, uri ->
            MediaItem.Builder()
                .setUri(uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(titles.getOrNull(index))
                        .setArtist(artists.getOrNull(index))
                        .setAlbumTitle(albums.getOrNull(index))
                        .build()
                )
                .build()
        }
        exo.setMediaItems(items, startIndex, 0L)
        exo.shuffleModeEnabled = shuffleOn
        exo.repeatMode = exoRepeatMode()
        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: MediaItem?, reason: Int
            ) {
                updateTrackUi()
                PlaybackService.refreshIfRunning()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) cancelSeekWatchdog()
                updatePlayPause()
                if (isPlaying) {
                    requestNotificationPermission()
                    PlaybackService.start(this@AudioPlayerActivity)
                } else {
                    PlaybackService.refreshIfRunning()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) cancelSeekWatchdog()
                if (state == Player.STATE_ENDED) {
                    // Repeat-off at the last track: ExoPlayer already
                    // stopped; reflect it in the UI.
                    updatePlayPause()
                    PlaybackService.refreshIfRunning()
                }
            }
        })
        exo.prepare()
        exo.play()

        findViewById<ImageButton>(R.id.audioBack).setOnClickListener {
            leaveKeepingBackground()
        }
        playPauseButton.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) pauseManually() else playManually()
        }
        findViewById<ImageButton>(R.id.audioNext).setOnClickListener {
            playNext(manual = true)
        }
        findViewById<ImageButton>(R.id.audioPrev).setOnClickListener {
            playPrevious()
        }
        shuffleButton.setOnClickListener {
            shuffleOn = !shuffleOn
            player?.shuffleModeEnabled = shuffleOn
            prefs.edit().putBoolean(KEY_SHUFFLE, shuffleOn).apply()
            updateToggleUi()
            toast(if (shuffleOn) "শাফল চালু" else "শাফল বন্ধ")
        }
        repeatButton.setOnClickListener {
            repeatMode = AudioLogic.nextRepeatMode(repeatMode)
            player?.repeatMode = exoRepeatMode()
            prefs.edit().putInt(KEY_REPEAT, repeatMode.ordinal).apply()
            updateToggleUi()
            toast(AudioLogic.repeatLabelBn(repeatMode))
        }
        speedView.setOnClickListener { showSpeedDialog() }
        sleepLabel.setOnClickListener { showSleepDialog() }
        findViewById<ImageButton>(R.id.audioSleep).setOnClickListener {
            showSleepDialog()
        }
        seekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar, progress: Int, fromUser: Boolean
                ) {
                    val p = player ?: return
                    scrub.onDrag(progress, fromUser, p.duration)?.let { target ->
                        currentView.text = FormatUtils.duration(target)
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar) {
                    scrub.onStartTracking(player?.playWhenReady == true)
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    val p = player ?: return
                    // v5.1: target is end-clamped (dragging to the very
                    // end cannot land in STATE_ENDED); unknown duration
                    // still restores the play state; paused stays paused.
                    val command = scrub.onReleaseCommand(
                        bar.progress, p.duration, p.currentPosition
                    ) ?: return
                    if (scrub.seekNeeded(command, p.currentPosition) ||
                        p.playbackState == Player.STATE_ENDED
                    ) {
                        seekAndRestore(command.targetMs, command.resumePlaying)
                    } else if (command.resumePlaying) {
                        p.playWhenReady = true
                        p.play()
                    }
                }
            }
        )
        onBackPressedDispatcher.addCallback(
            this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = leaveKeepingBackground()
            }
        )
        PlaybackHub.controller = mediaController
        updateTrackUi()
        updateToggleUi()
        updatePlayPause()
        handler.post(tick)
    }

    /**
     * v5.1 seek + restore, same rule as the video player: end-clamped
     * target, was playing -> play again with the two-stage watchdog,
     * was paused -> frame moves and stays paused.
     */
    private fun seekAndRestore(targetMs: Long, resumePlaying: Boolean) {
        val p = player ?: return
        val safeTarget = MediaControls.clampUserSeekTarget(targetMs, p.duration)
        p.seekTo(safeTarget)
        if (resumePlaying) {
            val token = seekResumeIntent.arm(safeTarget)
            p.playWhenReady = true
            p.play()
            armSeekWatchdog(safeTarget, token)
        } else {
            cancelSeekWatchdog()
        }
        updatePlayPause()
    }

    /** From STATE_ENDED play() alone does nothing: restart at 0. */
    private fun playManually() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            seekAndRestore(0L, resumePlaying = true)
        } else {
            p.playWhenReady = true
            p.play()
        }
        updatePlayPause()
    }

    /** Manual pause: the seek watchdog must never fight it. */
    private fun pauseManually() {
        cancelSeekWatchdog()
        player?.pause()
        updatePlayPause()
    }

    private fun armSeekWatchdog(targetMs: Long, token: Int) {
        seekWatchdogs.forEach { handler.removeCallbacks(it) }
        val stages = listOf(
            1 to MediaControls.SEEK_WATCHDOG_STAGE1_MS,
            2 to MediaControls.SEEK_WATCHDOG_STAGE2_MS
        )
        seekWatchdogs = stages.map { (stage, delayMs) ->
            val runnable = Runnable {
                val p = player ?: return@Runnable
                when (
                    MediaControls.watchdogAction(
                        stage = stage,
                        playbackState = p.playbackState,
                        playWhenReady = p.playWhenReady,
                        intentCurrent = seekResumeIntent.isCurrent(token),
                        isPlaying = p.isPlaying
                    )
                ) {
                    MediaControls.WatchdogAction.NONE -> Unit
                    MediaControls.WatchdogAction.REASSERT_PLAY -> {
                        p.playWhenReady = true
                        p.play()
                    }
                    MediaControls.WatchdogAction.RESEEK_PREPARE_PLAY,
                    MediaControls.WatchdogAction.RECOVER_FROM_ENDED -> {
                        p.seekTo(
                            MediaControls.clampUserSeekTarget(
                                targetMs, p.duration
                            )
                        )
                        p.prepare()
                        p.playWhenReady = true
                        p.play()
                    }
                }
                if (stage >= 2 && seekResumeIntent.isCurrent(token)) {
                    seekResumeIntent.clear()
                }
            }
            handler.postDelayed(runnable, delayMs)
            runnable
        }
    }

    private fun cancelSeekWatchdog() {
        seekWatchdogs.forEach { handler.removeCallbacks(it) }
        seekWatchdogs = emptyList()
        seekResumeIntent.clear()
    }

    private fun exoRepeatMode(): Int = when (repeatMode) {
        AudioLogic.RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        AudioLogic.RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        AudioLogic.RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    /**
     * Back leaves the screen; music keeps playing in background.
     * v3.9: bring the home screen forward (this screen stays in the
     * stack) so the mini audio bar shows there; tapping it brings
     * this screen back instead of starting a second player.
     */
    private fun leaveKeepingBackground() {
        if (player?.isPlaying == true) {
            PlaybackService.start(this)
            toast("গান পেছনে চলতে থাকবে — নিচের বার থেকে থামাতে পারবেন")
            startActivity(
                android.content.Intent(this, MainActivity::class.java).apply {
                    flags = android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
            )
        } else {
            finish()
        }
    }

    private fun playNext(manual: Boolean) {
        val p = player ?: return
        val next = AudioLogic.nextIndex(
            p.currentMediaItemIndex, uris.size, repeatMode,
            shuffleOn, Random.nextInt()
        )
        if (next < 0) return
        if (next == p.currentMediaItemIndex && uris.size == 1) {
            seekAndRestore(0L, resumePlaying = true)
            return
        }
        p.seekTo(next, 0L)
        p.playWhenReady = true
        p.play()
        armSeekWatchdog(0L, seekResumeIntent.arm(0L))
    }

    private fun playPrevious() {
        val p = player ?: return
        if (p.currentPosition > 3_000L) {
            // Restart this track, keeping the play/pause state.
            seekAndRestore(0L, p.playWhenReady)
            return
        }
        val prev = AudioLogic.previousIndex(
            p.currentMediaItemIndex, uris.size, repeatMode,
            shuffleOn, Random.nextInt()
        )
        if (prev < 0) return
        p.seekTo(prev, 0L)
        p.playWhenReady = true
        p.play()
        armSeekWatchdog(0L, seekResumeIntent.arm(0L))
    }

    private fun updateTrackUi() {
        val index = player?.currentMediaItemIndex ?: 0
        titleView.text = titles.getOrNull(index)
            ?.takeIf { it.isNotBlank() } ?: "গান"
        artistView.text = AudioLogic.artistAlbumLine(
            artists.getOrNull(index), albums.getOrNull(index),
            folders.getOrNull(index)
        )
        counterView.text = "${index + 1} / ${uris.size}"
        loadArtwork(index)
        updateProgress()
    }

    private fun loadArtwork(index: Int) {
        if (index == artworkForIndex && artwork != null) return
        artworkForIndex = index
        artView.setImageBitmap(null)
        artPlaceholder.visibility = android.view.View.VISIBLE
        val uri = uris.getOrNull(index) ?: return
        executor.execute {
            val bitmap = loadArtworkBitmap(uri)
            runOnUiThread {
                if (isDestroyed || artworkForIndex != index) return@runOnUiThread
                artwork = bitmap
                if (bitmap != null) {
                    artView.setImageBitmap(bitmap)
                    artPlaceholder.visibility = android.view.View.GONE
                }
                PlaybackService.refreshIfRunning()
            }
        }
    }

    /** Embedded art first, then MediaStore thumbnail; null = placeholder. */
    private fun loadArtworkBitmap(uri: Uri): Bitmap? {
        try {
            val retriever = MediaMetadataRetriever()
            try {
                if (uri.scheme == "file") {
                    retriever.setDataSource(uri.path)
                } else {
                    retriever.setDataSource(this, uri)
                }
                retriever.embeddedPicture?.let { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?.let { return it }
                }
            } finally {
                retriever.release()
            }
        } catch (e: Exception) {
            // Fall through to MediaStore art.
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                uri.scheme == "content"
            ) {
                contentResolver.loadThumbnail(uri, Size(512, 512), null)
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun updateProgress() {
        val p = player ?: return
        if (!scrub.isScrubbing) {
            val duration = p.duration
            val progress = if (duration > 0) {
                (p.currentPosition * 1000 / duration).toInt()
            } else {
                0
            }
            if (seekBar.progress != progress) seekBar.progress = progress
            if (duration > 0) {
                val buffered = (p.bufferedPosition * 1000 / duration)
                    .toInt().coerceIn(0, 1000)
                if (seekBar.secondaryProgress != buffered) {
                    seekBar.secondaryProgress = buffered
                }
            }
            val currentText = FormatUtils.duration(p.currentPosition)
            if (currentView.text != currentText) {
                currentView.text = currentText
            }
            val totalText = FormatUtils.duration(
                if (duration > 0) duration else 0L
            )
            if (totalView.text != totalText) totalView.text = totalText
        }
        if (sleepEndAt > 0) updateSleepLabel()
    }

    private fun updatePlayPause() {
        playPauseButton.setImageResource(
            if (player?.isPlaying == true) R.drawable.ic_pause
            else R.drawable.ic_play
        )
    }

    private fun updateToggleUi() {
        val active = Color.parseColor("#4FC3F7")
        val inactive = Color.parseColor("#8B98A8")
        shuffleButton.setColorFilter(if (shuffleOn) active else inactive)
        repeatButton.setColorFilter(
            if (repeatMode != AudioLogic.RepeatMode.OFF) active else inactive
        )
        speedView.text = "স্পিড " +
            AudioLogic.speedLabel(player?.playbackParameters?.speed ?: 1f)
        updateSleepLabel()
    }

    private fun updateSleepLabel() {
        sleepLabel.text = if (sleepEndAt > 0) {
            val leftMin = ((sleepEndAt - System.currentTimeMillis()) / 60_000L)
                .coerceAtLeast(0)
            "ঘুমের টাইমার: ${leftMin + 1} মিনিট"
        } else {
            "ঘুমের টাইমার"
        }
    }

    private fun showSpeedDialog() {
        val p = player ?: return
        val speeds = AudioLogic.SPEED_STEPS
        val labels = speeds.map { AudioLogic.speedLabel(it) }.toTypedArray()
        val current = speeds.indexOfFirst {
            kotlin.math.abs(it - p.playbackParameters.speed) < 0.01f
        }
        AlertDialog.Builder(this)
            .setTitle("গানের স্পিড")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                p.setPlaybackSpeed(speeds[which])
                updateToggleUi()
                dialog.dismiss()
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    private fun showSleepDialog() {
        val options = AudioLogic.SLEEP_MINUTES
        val labels = options.map { AudioLogic.sleepLabelBn(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("ঘুমের টাইমার")
            .setItems(labels) { _, which ->
                val minutes = options[which]
                handler.removeCallbacks(sleepRunnable)
                if (minutes <= 0) {
                    sleepEndAt = 0L
                    toast("ঘুমের টাইমার বন্ধ")
                } else {
                    sleepEndAt = System.currentTimeMillis() + minutes * 60_000L
                    handler.postDelayed(sleepRunnable, minutes * 60_000L)
                    toast(AudioLogic.sleepLabelBn(minutes))
                }
                updateSleepLabel()
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002
            )
        }
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(sleepRunnable)
        cancelSeekWatchdog()
        executor.shutdown()
        if (PlaybackHub.controller === mediaController) {
            PlaybackHub.controller = null
        }
        if (closed || player?.isPlaying != true) {
            PlaybackService.stop(this)
            player?.release()
        }
        player = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URIS = "audio_uris"
        const val EXTRA_TITLES = "audio_titles"
        const val EXTRA_ARTISTS = "audio_artists"
        const val EXTRA_ALBUMS = "audio_albums"
        const val EXTRA_FOLDERS = "audio_folders"
        const val EXTRA_INDEX = "audio_index"
        const val EXTRA_IS_VAULT = "audio_is_vault"
        private const val PREFS = "player"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "audio_repeat"
    }
}
