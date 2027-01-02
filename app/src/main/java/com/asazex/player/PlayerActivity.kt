package com.asazex.player

import android.Manifest
import android.app.AppOpsManager
import android.app.Dialog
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
import android.graphics.drawable.ColorDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.util.Rational
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.provider.Settings
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.asazex.player.ui.PlainDialogs
import androidx.appcompat.app.AppCompatActivity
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.WatchedStore
import com.asazex.player.util.UnseenLogic
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.data.VaultMoveController
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityPlayerBinding
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.KidsSleepLogic
import com.asazex.player.util.MediaControls
import com.asazex.player.data.AppSettings
import com.asazex.player.util.PlayerGestureEngine
import com.asazex.player.util.SettingsLogic
import com.asazex.player.util.VaultLogic
import com.asazex.player.ui.VoiceControl
import com.asazex.player.util.VoiceCommandLogic
import com.asazex.player.util.ZoomEngine
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var store: PlaybackStore
    private lateinit var prefs: SharedPreferences
    private lateinit var audioManager: AudioManager
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private lateinit var appSettings: AppSettings
    private var lastKidsTouchAt = 0L

    private var videoIds: LongArray = LongArray(0)
    private var directUris: Array<String> = emptyArray()
    private var directTitles: Array<String> = emptyArray()
    // v4.0: relative paths alongside ids/titles, so watched marking
    // stores the path fallback key too (survives MediaStore id change).
    private var videoPaths: Array<String> = emptyArray()
    // Direct = vault files (URIs only, no MediaStore ids). The gallery
    // passes ids AND uris (v2.3, so mkv/ts/etc. from MediaStore.Files
    // keep their correct URI); that is not direct/vault playback.
    private val isDirect: Boolean get() = directUris.isNotEmpty() && videoIds.isEmpty()
    // v3.1 network stream (intent extra "stream_url" or Network Stream
    // dialog): a single remote item, no resume, no prev/next.
    private var streamUrl: String? = null
    private var streamTitle: String? = null
    private val isStream: Boolean get() = !streamUrl.isNullOrBlank()
    private var startIndex: Int = 0
    // v4.8 কথা খোঁজো: exact start time from a dialogue hit;
    // -1 = normal resume behaviour.
    private var startMs: Long = -1L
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
    // v4.6 ঘুম পাহারা (sleep guard): proximity/accelerometer only,
    // no camera, no eye detection. See KidsSleepLogic.SleepGuard.
    private val sleepGuard = KidsSleepLogic.SleepGuard()
    private var sensorManager: SensorManager? = null
    private var guardCovered = false
    private var guardProximityNear: Boolean? = null
    private var guardAccelZ: Float? = null
    private var guardDimmed = false
    private var guardSavedBrightness = -1f
    private var guardPromptShowing = false
    // v4.6 বাচ্চা লক প্লাস: player opened from the kids list; only
    // the allowed videos are in the queue and More/PiP are blocked.
    private var kidsMode = false
    private var scrubbing = false
    // v3.5/v5.1 seek watchdog: if a seek leaves the player buffering,
    // idle or ended with play requested, escalate in two stages
    // (re-assert play at ~1.2s, re-seek + prepare + play at ~3s)
    // instead of sitting stopped forever, as reported on the phone.
    // The resume intent token makes sure a manual pause or a newer
    // seek cancels it, so it never fights the user.
    private var seekWatchdogs: List<Runnable> = emptyList()
    private val seekResumeIntent = MediaControls.SeekResumeIntent()
    private var lastAbSeekAtMs = 0L
    private val scrubController = MediaControls.ScrubSeekController()
    private var closedFromNotification = false
    private var notificationArtwork: Bitmap? = null
    private var artworkForIndex = -1
    private var toolsExpanded = false
    private var resizeIndex = 0
    private var mediaItems: List<MediaItem> = emptyList()
    private var resumeToastShownFor = -1

    // v2.3 decoder-error recovery: retry the failing item once with
    // software-preferred decoders before giving up.
    private var softwareRetryForIndex = -1
    private var softwareDecodersActive = false

    // New overlay views (looked up by id; not in the generated binding use)
    private lateinit var centerLabel: TextView
    private lateinit var seekBubble: TextView
    private lateinit var sideSlider: LinearLayout
    private lateinit var sideIcon: ImageView
    private lateinit var sideFill: View
    private lateinit var sidePercent: TextView
    private lateinit var resumeToast: LinearLayout

    private val subtitlePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) attachExternalSubtitle(uri)
        }
    private val audioPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) attachExternalAudio(uri)
        }

    // v4.4 ভয়েস দিয়ে চালাও: microphone permission is asked only
    // when the mic tool / More entry is tapped.
    private var voiceControl: VoiceControl? = null
    private var voiceWasPlaying = false
    private val voicePermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                startVoiceControl()
            } else {
                resumeAfterVoice()
                toast(
                    "মাইক্রোফোনের অনুমতি না দিলে ভয়েস দিয়ে চালানো যাবে না"
                )
            }
        }

    // v3.1 More-page file actions (Delete / Rename / Lock-in-Privacy),
    // mirroring MainActivity's scoped-storage flows.
    private val fileExecutor = Executors.newSingleThreadExecutor()
    private var pendingRename: Pair<Uri, String>? = null
    private var vaultProgress: AlertDialog? = null
    private val vaultDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            vaultMover.onConsentResult(result.resultCode == RESULT_OK)
        }
    private val writeRequestLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val pending = pendingRename
            pendingRename = null
            if (result.resultCode == RESULT_OK && pending != null) {
                applyRename(pending.first, pending.second)
            } else if (pending != null) {
                toast(getString(R.string.rename_failed))
            }
        }
    private val trashLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                toast(getString(R.string.deleted_video))
                finish()
            }
        }
    private val vaultMover: VaultMoveController by lazy {
        VaultMoveController(
            activity = this,
            executor = fileExecutor,
            launchConsent = { sender ->
                vaultProgress?.dismiss(); vaultProgress = null
                vaultDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            onBusy = { busy ->
                if (busy) {
                    if (vaultProgress == null) {
                        vaultProgress = AlertDialog.Builder(this)
                            .setMessage(R.string.vault_moving)
                            .setCancelable(false).show()
                    }
                } else {
                    vaultProgress?.dismiss(); vaultProgress = null
                }
            },
            onDone = { result ->
                // Original is gone from the gallery: stop playing it.
                if (result == VaultLogic.MoveResult.HIDDEN) finish()
            }
        )
    }

    private class ToolViews(
        val container: View,
        val frame: View,
        val icon: ImageView?,
        val text: TextView?,
        val dot: View,
        val label: TextView
    )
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
            // v5.1: smoother seek-bar motion while controls are on
            // screen (250ms), no extra churn while they are hidden.
            val intervalMs = if (controlsVisible || scrubbing) 250L else 500L
            updateProgress()
            trackWatched(intervalMs)
            handler.postDelayed(this, intervalMs)
        }
    }

    // v3.3 unseen: accumulate real playing time per video; at 3s (or
    // on finish) the video counts watched, so NEW/badge drop.
    private var watchedIndex: Int = -1
    private var watchedPlayedMs: Long = 0L
    private var watchedMarked: Boolean = false

    private fun trackWatched(intervalMs: Long = 500L) {
        val p = player ?: return
        if (isAudio || isStream) return // v3.6: direct vault files count too
        val index = p.currentMediaItemIndex
        if (index != watchedIndex) {
            watchedIndex = index
            watchedPlayedMs = 0L
            watchedMarked = false
            // v4.0: next/prev/auto-advance also counts as recent, so
            // migration and the cyan last-played folder stay right.
            videoIds.getOrNull(index)?.let { id ->
                if (id > 0) store.addRecent(id)
            }
        }
        if (watchedMarked) return
        if (p.isPlaying) watchedPlayedMs += intervalMs
        val finished = p.playbackState == Player.STATE_ENDED
        if (UnseenLogic.shouldMarkWatched(watchedPlayedMs, finished)) {
            val id = videoIds.getOrNull(index)
            if (id != null && id > 0) {
                WatchedStore(this).markWatched(
                    id,
                    videoPaths.getOrNull(index).orEmpty(),
                    directTitles.getOrNull(index).orEmpty()
                )
            } else {
                // v3.6: vault file (no MediaStore id) — path key so its
                // NEW label and the Privacy folder badge drop too.
                directUris.getOrNull(index)?.let { uri ->
                    if (uri.contains("/vault/")) {
                        WatchedStore(this).markWatchedKey(
                            com.asazex.player.util.VaultLogic.vaultWatchedKey(
                                android.net.Uri.parse(uri).path.orEmpty()
                            )
                        )
                    }
                }
            }
            watchedMarked = true
        }
    }
    private val hideRunnable = Runnable { setControlsVisible(false) }
    private val sleepRunnable = Runnable {
        sleepEndAt = 0L
        pauseManually()
        refreshToolStates()
        Toast.makeText(this, "Sleep timer: playback paused", Toast.LENGTH_LONG).show()
    }

    // Gesture state (v1.6: activity-level dispatch + tested engine)
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var controlsBeforeFirstTap = true
    private var openDialogs = 0
    private var gestureEngine: PlayerGestureEngine? = null

    // Pinch zoom / pan state (v2.2). Only the PlayerView transforms;
    // the controls overlay above the touch layer never scales.
    private val zoomEngine = ZoomEngine()
    private var pinchActive = false
    private var lastPinchSpan = 0f
    private var suppressSingleTouch = false
    private var panActive = false
    private var panDownX = 0f
    private var panDownY = 0f
    private var panLastX = 0f
    private var panLastY = 0f
    private var lastZoomPercentShown = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Phone back button: unlock first if locked, otherwise exit player.
        // Never swallow it.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) {
                    setLocked(false)
                    Toast.makeText(
                        this@PlayerActivity, "Controls unlocked", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    finish()
                }
            }
        })
        store = PlaybackStore(this)
        appSettings = AppSettings(this)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        nightMode = prefs.getBoolean(KEY_NIGHT, false)
        shuffleOn = prefs.getBoolean(KEY_SHUFFLE, false)
        loopMode = prefs.getInt(KEY_LOOP, Player.REPEAT_MODE_OFF)
        backgroundPlay = prefs.getBoolean(KEY_BACKGROUND, false)
        rotationMode = prefs.getInt(KEY_ROTATION, ROTATION_AUTO)

        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: MEDIA_VIDEO
        kidsMode = intent.getBooleanExtra(EXTRA_KIDS_MODE, false)
        videoIds = intent.getLongArrayExtra(EXTRA_VIDEO_IDS) ?: LongArray(0)
        directUris = intent.getStringArrayExtra(EXTRA_URIS) ?: emptyArray()
        directTitles = intent.getStringArrayExtra(EXTRA_TITLES) ?: emptyArray()
        videoPaths = intent.getStringArrayExtra(EXTRA_PATHS) ?: emptyArray()
        // v3.1: "stream_url" (+ optional "stream_title") plays that URL
        // as a single item, overriding any id/uri lists.
        val streamExtra = intent.getStringExtra(EXTRA_STREAM_URL)?.trim()
        if (!streamExtra.isNullOrBlank()) {
            streamUrl = streamExtra
            streamTitle = intent.getStringExtra(EXTRA_STREAM_TITLE)
                ?.takeIf { it.isNotBlank() } ?: streamTitleFor(streamExtra)
            videoIds = LongArray(0)
            directUris = arrayOf(streamExtra)
            directTitles = arrayOf(streamTitle ?: streamExtra)
            mediaType = MEDIA_VIDEO
        }
        val count = if (directUris.isNotEmpty()) directUris.size else videoIds.size
        startMs = intent.getLongExtra(EXTRA_START_MS, -1L)
        startIndex = intent.getIntExtra(EXTRA_INDEX, 0)
            .coerceIn(0, maxOf(0, count - 1))
        if (count == 0) {
            finish()
            return
        }

        centerLabel = findViewById(R.id.centerLabel)
        seekBubble = findViewById(R.id.seekBubble)
        sideSlider = findViewById(R.id.sideSlider)
        sideIcon = findViewById(R.id.sideIcon)
        sideFill = findViewById(R.id.sideFill)
        sidePercent = findViewById(R.id.sidePercent)
        resumeToast = findViewById(R.id.resumeToast)
        findViewById<View>(R.id.resumeClose).setOnClickListener { hideResumeToast() }
        findViewById<View>(R.id.resumeStartOver).setOnClickListener {
            seekAndRestore(0L, player?.playWhenReady == true)
            hideResumeToast()
        }
        binding.hwLabel.text = decoderLabel()
        binding.hwLabel.setOnClickListener { showDecoderDialog() }
        applySubtitleStyle()
        // v2.9 Settings: default aspect ratio + PiP on/off.
        resizeIndex = when (appSettings.defaultAspect) {
            SettingsLogic.ASPECT_CROP -> 1
            SettingsLogic.ASPECT_STRETCH -> 3
            else -> 0
        }
        resizeMode = when (resizeIndex) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        applyResizeMode()
        binding.pipButton.visibility =
            if (appSettings.pipEnabled && !kidsMode) View.VISIBLE
            else View.GONE
        updatePrevNextVisibility()

        binding.toolScroll.visibility =
            if (prefs.getBoolean(KEY_SHORTCUTS, true)) View.VISIBLE else View.GONE
        hideSystemBars()
        buildToolRow()
        setupButtons()
        setupSeekBar()
        setupGestures()
        applyNightMode()
        sleepGuard.enabled = appSettings.sleepGuard
        sleepGuard.autoResume = appSettings.sleepGuardAutoResume
        applyRotation()
        initializePlayer()
        setControlsVisible(true)
    }

    // ----- Player setup -----

    private fun initializePlayer(
        forceSoftwareDecoders: Boolean = false,
        retryIndex: Int = -1,
        retryPositionMs: Long = -1L
    ) {
        softwareDecodersActive = forceSoftwareDecoders
        val renderersFactory = DefaultRenderersFactory(this)
            // Decoder fallback: if the first decoder cannot handle a
            // stream (e.g. 4K/HEVC/10-bit), ExoPlayer tries the next one
            // instead of failing outright.
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(
                when {
                    forceSoftwareDecoders ->
                        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    prefs.getString(KEY_DECODER, DECODER_HW) == DECODER_HW_PLUS ->
                        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    prefs.getString(KEY_DECODER, DECODER_HW) == DECODER_SW ->
                        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                    else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                }
            )
        if (forceSoftwareDecoders) {
            // Prefer software (non-hardware) platform codecs: the retry
            // path for files the hardware decoder rejects. Software 4K
            // may be slow on weak phones, but it plays when HW cannot.
            renderersFactory.setMediaCodecSelector(
                MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                    MediaCodecUtil.getDecoderInfos(
                        mimeType, requiresSecure, requiresTunneling
                    ).sortedBy { it.hardwareAccelerated }
                }
            )
        }
        // v2.3: NO resolution/bitrate cap — 240p through 4K (and above)
        // must all be selectable; the device decoder is the only limit.
        val trackSelector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMaxVideoBitrate(Int.MAX_VALUE)
                .setMaxVideoFrameRate(Int.MAX_VALUE)
                .clearViewportSizeConstraints()
                .setAllowMultipleAdaptiveSelections(true)
                // v2.9 Settings: preferred audio/subtitle language and
                // subtitles on/off by default.
                .setPreferredAudioLanguage(
                    appSettings.preferredAudioLang.ifEmpty { null }
                )
                .setPreferredTextLanguage(
                    appSettings.preferredSubLang.ifEmpty { null }
                )
                .setTrackTypeDisabled(
                    C.TRACK_TYPE_TEXT, !appSettings.subtitleEnabled
                )
                .build()
        }
        // Local files: resume quickly after a seek/rebuffer instead of
        // waiting to refill a large buffer first (v2.0 seek-stall fix).
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 30_000, 300, 400)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .build()
        player = exoPlayer
        // v2.0: EXACT seeking made small drags stall for seconds on
        // sparse-keyframe files (decoder decode-and-discard). Land on
        // the closest keyframe within the tolerance window instead.
        // v5.1: the before-side is wider (8s) because sparse-GOP files
        // often have no keyframe within 4s before the target, which
        // forced the exact-seek freeze; landing a few seconds early
        // plays into the dragged point, while the after-side stays 4s
        // so content is not skipped. Playback may therefore resume up
        // to 8s before / 4s after the exact dragged point.
        // Constant-bitrate seeking is deliberately NOT enabled: it only
        // helps formats without a seek map (some MP3/ADTS) and can
        // mis-seek VBR files; the video containers here carry seek
        // maps, so it would add risk without helping resume.
        exoPlayer.setSeekParameters(
            SeekParameters(
                MediaControls.SEEK_TOLERANCE_BEFORE_MS * 1000,
                MediaControls.SEEK_TOLERANCE_MS * 1000
            )
        )
        binding.playerView.player = exoPlayer
        applyVolumeBoost(exoPlayer)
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
            videoIds.mapIndexed { index, id ->
                // Prefer the exact URI from the gallery (correct for
                // MediaStore.Files rows like mkv/ts); fall back to the
                // collection URI built from the id.
                val uri = directUris.getOrNull(index)?.let { Uri.parse(it) }
                    ?: ContentUris.withAppendedId(collection, id)
                MediaItem.Builder().setUri(uri).setMediaId(id.toString()).build()
            }
        }
        // Subtitle chosen from the video list's "Search Subtitle" menu:
        // attach it to the starting item before playback begins.
        val subtitleUri = intent.getStringExtra(EXTRA_SUBTITLE_URI)
        val itemsWithSubtitle = if (!subtitleUri.isNullOrBlank() && items.isNotEmpty()) {
            val name = (intent.getStringExtra(EXTRA_SUBTITLE_NAME) ?: subtitleUri)
                .lowercase(Locale.US)
            val mime = when {
                name.endsWith(".vtt") -> androidx.media3.common.MimeTypes.TEXT_VTT
                name.endsWith(".ass") || name.endsWith(".ssa") -> "text/x-ssa"
                else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
            }
            val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleUri))
                .setMimeType(mime)
                .setLanguage("und")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            items.mapIndexed { index, item ->
                if (index == startIndex) {
                    item.buildUpon().setSubtitleConfigurations(listOf(subtitle)).build()
                } else {
                    item
                }
            }
        } else {
            items
        }
        mediaItems = itemsWithSubtitle
        val effectiveIndex = if (retryIndex >= 0) {
            retryIndex.coerceIn(0, maxOf(0, itemsWithSubtitle.size - 1))
        } else {
            startIndex
        }
        val savedResumeMs = when {
            retryPositionMs >= 0 -> retryPositionMs
            // v4.8: a dialogue hit opens at its exact time,
            // ahead of any saved resume position.
            startMs >= 0 -> startMs
            isStream -> 0L // streams never resume
            else -> store.resumePosition(currentMediaKey(startIndex))
        }
        // v2.9 Settings: Resume ask / always / never.
        val resumeMs = if (retryPositionMs >= 0 || startMs >= 0) savedResumeMs
        else SettingsLogic.effectiveResumeMs(appSettings.resumeMode, savedResumeMs)
        exoPlayer.setMediaItems(itemsWithSubtitle, effectiveIndex, resumeMs)
        if (!isStream && retryIndex < 0 && startMs < 0 && SettingsLogic.resumeAction(
                appSettings.resumeMode, savedResumeMs
            ) == SettingsLogic.ResumeAction.RESUME_WITH_PILL
        ) showResumeToast(startIndex)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        exoPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                abStart = -1L
                abEnd = -1L
                resetZoom() // new video starts at fit size
                updateTitle()
                loadNotificationArtwork()
                refreshMediaControls()
                refreshToolStates()
                if (!isAudio && !isDirect) currentVideoId()?.let { store.addRecent(it) }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
                if (rotationMode == ROTATION_AUTO) applyRotation()
                // v3.7: default fit fills the whole screen once the
                // real video size is known (no empty band on top).
                applyResizeMode()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Playback recovered after a seek: watchdog stands down.
                if (isPlaying) cancelSeekWatchdog()
                updatePlayPauseIcon()
                refreshMediaControls()
                if (isPlaying) scheduleHide() else handler.removeCallbacks(hideRunnable)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                // Seek landed: republish lock-screen position at once.
                refreshMediaControls()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                player?.let { applyVolumeBoost(it) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) cancelSeekWatchdog()
                updatePlayPauseIcon()
                updateProgress()
                refreshMediaControls()
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }
        })

        PlaybackHub.controller = mediaController
        updateTitle()
        loadNotificationArtwork()
        updatePlayPauseIcon()
        refreshToolStates()
        if (!isAudio && !isDirect) store.addRecent(videoIds[startIndex])
        handler.removeCallbacks(saveRunnable)
        handler.removeCallbacks(progressRunnable)
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
        handler.post(progressRunnable)
    }

    /**
     * v2.3: a decoder failure (common with 4K/HEVC/10-bit on phones whose
     * hardware decoder cannot handle the stream) retries ONCE with
     * software-preferred decoders at the same position. If that also
     * fails, the user gets a clear message instead of a frozen player.
     * Whether 4K plays smoothly still depends on the phone's hardware.
     */
    private fun handlePlaybackError(error: PlaybackException) {
        val p = player
        val decoderError = error.errorCode in DECODER_ERROR_CODES
        val index = p?.currentMediaItemIndex ?: startIndex
        if (decoderError && !softwareDecodersActive && softwareRetryForIndex != index) {
            softwareRetryForIndex = index
            val position = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
            Toast.makeText(this, R.string.playback_retrying, Toast.LENGTH_SHORT).show()
            handler.post {
                saveCurrentPosition()
                player?.release()
                player = null
                initializePlayer(
                    forceSoftwareDecoders = true,
                    retryIndex = index,
                    retryPositionMs = position
                )
            }
        } else {
            Toast.makeText(this, R.string.playback_cannot_play, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * v2.9 Volume Boost: real gain via LoudnessEnhancer on the player's
     * audio session (100% = no boost, up to 200%). Some phones limit
     * the effect; failure is silent and playback continues normally.
     */
    private fun applyVolumeBoost(exoPlayer: ExoPlayer) {
        try {
            loudnessEnhancer?.release()
        } catch (e: Exception) {
            // ignore
        }
        loudnessEnhancer = null
        if (!appSettings.volumeBoostOn) return
        val gainMb = SettingsLogic.boostGainMb(appSettings.volumeBoostPercent)
        if (gainMb <= 0) return
        try {
            loudnessEnhancer = LoudnessEnhancer(exoPlayer.audioSessionId).apply {
                setTargetGain(gainMb)
                enabled = true
            }
        } catch (e: Exception) {
            loudnessEnhancer = null
        }
    }

    /** v2.9 Fade on seeking: dip volume around a seek when enabled. */
    private fun seekWithFade(seek: () -> Unit) {
        val p = player
        if (!appSettings.fadeOnSeek || p == null || muted) {
            seek()
            return
        }
        val targetVolume = p.volume
        p.volume = targetVolume * 0.15f
        seek()
        handler.postDelayed({
            player?.volume = targetVolume * 0.55f
            handler.postDelayed({ player?.volume = targetVolume }, 140L)
        }, 140L)
    }

    private fun currentVideoId(): Long? {
        val index = player?.currentMediaItemIndex ?: return null
        return videoIds.getOrNull(index)
    }

    private fun mediaKey(id: Long): String =
        if (isAudio) "pos_audio_$id" else "pos_$id"

    private fun streamTitleFor(url: String): String =
        Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() } ?: url

    private fun updatePrevNextVisibility() {
        val vis = if (isStream) View.GONE else View.VISIBLE
        binding.prevButton.visibility = vis
        binding.nextButton.visibility = vis
    }

    private fun updateTitle() {
        // Titles are passed in the intent (v1.9): no MediaStore query on
        // the main thread when the player opens or the track changes.
        if (directTitles.isNotEmpty()) {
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
        if (isStream) return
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
        val overlay = binding.controlsOverlay
        overlay.animate().cancel()
        binding.topBar.animate().cancel()
        binding.toolScroll.animate().cancel()
        binding.bottomBar.animate().cancel()
        if (visible && !locked && !inPip) {
            if (overlay.visibility != View.VISIBLE) {
                // v5.1 polish, same layout/positions: fade in while the
                // top bar + tool row settle down and the bottom bar
                // settles up a few dp. Buttons are clickable from the
                // first frame, so the animation never eats a tap.
                overlay.alpha = 0f
                overlay.visibility = View.VISIBLE
                binding.topBar.translationY = -dp(14).toFloat()
                binding.toolScroll.translationY = -dp(8).toFloat()
                binding.bottomBar.translationY = dp(14).toFloat()
                val settle = android.view.animation.DecelerateInterpolator()
                binding.topBar.animate().translationY(0f)
                    .setDuration(220L).setInterpolator(settle).start()
                binding.toolScroll.animate().translationY(0f)
                    .setDuration(220L).setInterpolator(settle).start()
                binding.bottomBar.animate().translationY(0f)
                    .setDuration(220L).setInterpolator(settle).start()
            }
            overlay.animate().alpha(1f).setDuration(200L).start()
            scheduleHide()
        } else {
            handler.removeCallbacks(hideRunnable)
            // Hide IMMEDIATELY (no fade-out): a fading-but-visible
            // overlay stays clickable and eats the tap that should
            // bring the controls back. Reset transforms so the next
            // show starts clean.
            overlay.alpha = 1f
            binding.topBar.translationY = 0f
            binding.toolScroll.translationY = 0f
            binding.bottomBar.translationY = 0f
            overlay.visibility = View.GONE
        }
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        // Never auto-hide while paused, scrubbing, locked, or while a
        // panel/dialog is open.
        if (player?.isPlaying == true && !locked && !scrubbing && openDialogs == 0) {
            handler.postDelayed(hideRunnable, AUTO_HIDE_MS)
        }
    }

    private fun AlertDialog.Builder.showTracked(): AlertDialog {
        val dialog = show()
        trackDialog(dialog)
        return dialog
    }

    /** Track open panels/dialogs so controls do not auto-hide under them. */
    private fun trackDialog(dialog: Dialog): Dialog {
        openDialogs++
        handler.removeCallbacks(hideRunnable)
        dialog.setOnDismissListener {
            openDialogs = (openDialogs - 1).coerceAtLeast(0)
            scheduleHide()
        }
        return dialog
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
            // v5.1: same resume path as every other seek. Cooldown so
            // a short A-B segment (keyframe tolerance can land past B)
            // cannot seek in a tight loop.
            val now = System.currentTimeMillis()
            if (now - lastAbSeekAtMs >= 800L) {
                lastAbSeekAtMs = now
                seekAndRestore(abStart, p.playWhenReady)
            }
        }
        // v1.9: while controls are hidden there is nothing to redraw.
        if (!controlsVisible && !scrubbing) return
        if (!scrubbing && duration > 0) {
            val progress =
                ((position.toDouble() / duration) * 1000).toInt().coerceIn(0, 1000)
            if (binding.seekBar.progress != progress) {
                binding.seekBar.progress = progress
            }
            // Buffered-ahead portion of the track (lighter blue).
            val buffered = ((p.bufferedPosition.toDouble() / duration) * 1000)
                .toInt().coerceIn(0, 1000)
            if (binding.seekBar.secondaryProgress != buffered) {
                binding.seekBar.secondaryProgress = buffered
            }
        }
        val currentText = FormatUtils.duration(position)
        if (binding.currentTime.text != currentText) {
            binding.currentTime.text = currentText
        }
        val remaining = if (duration > 0) (duration - position).coerceAtLeast(0) else 0
        val remainingText = "-" + FormatUtils.duration(remaining)
        if (binding.remainingTime.text != remainingText) {
            binding.remainingTime.text = remainingText
        }
        if (sleepEndAt > 0) {
            val leftMin = ((sleepEndAt - System.currentTimeMillis()) / 60000L)
                .coerceAtLeast(0)
            toolViews[KEY_SLEEP]?.label?.text =
                getString(R.string.tool_sleep_timer) + "\n${leftMin + 1}m"
        }
    }

    /**
     * v3.5/v5.1: seek and restore the play state from before the seek.
     * Was playing -> play() again immediately (a seek alone could
     * leave the player stopped/buffering on the phone), with the
     * two-stage watchdog armed. Was paused -> stay paused, the frame
     * still moves to the target. The target is end-clamped so a seek
     * to the very end cannot land in STATE_ENDED, where play() alone
     * cannot resume. Every seek path (scrub, double-tap, swipe, voice,
     * lock-screen, prev/next restart, A-B repeat, bookmark) goes
     * through here or [seekItemAndRestore] so resume is consistent.
     */
    private fun seekAndRestore(targetMs: Long, resumePlaying: Boolean) {
        val p = player ?: return
        val safeTarget = MediaControls.clampUserSeekTarget(targetMs, p.duration)
        seekWithFade { p.seekTo(safeTarget) }
        if (resumePlaying) {
            val token = seekResumeIntent.arm(safeTarget)
            p.playWhenReady = true
            p.play()
            armSeekWatchdog(safeTarget, token)
        } else {
            // A paused seek supersedes any earlier resume intent.
            cancelSeekWatchdog()
        }
        updatePlayPauseIcon()
    }

    /** Prev/next item change with the same resume rule as a seek. */
    private fun seekItemAndRestore(next: Boolean, resumePlaying: Boolean) {
        val p = player ?: return
        if (next) {
            if (!p.hasNextMediaItem()) return
            p.seekToNextMediaItem()
        } else {
            if (!p.hasPreviousMediaItem()) return
            p.seekToPreviousMediaItem()
        }
        if (resumePlaying) {
            val token = seekResumeIntent.arm(0L)
            p.playWhenReady = true
            p.play()
            armSeekWatchdog(0L, token)
        } else {
            cancelSeekWatchdog()
        }
        updatePlayPauseIcon()
    }

    /**
     * Manual play: from STATE_ENDED, play() alone does nothing, so
     * restart from the beginning through the seek-resume path.
     */
    private fun playManually() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            seekAndRestore(0L, resumePlaying = true)
        } else {
            p.playWhenReady = true
            p.play()
        }
        updatePlayPauseIcon()
    }

    /** Manual pause: the seek watchdog must never fight it. */
    private fun pauseManually() {
        cancelSeekWatchdog()
        player?.pause()
        updatePlayPauseIcon()
    }

    private fun armSeekWatchdog(targetMs: Long, token: Int) {
        seekWatchdogs.forEach { handler.removeCallbacks(it) }
        // Stage 1 (~1.2s): re-assert play. Stage 2 (~3s): re-seek +
        // prepare + play once. STATE_ENDED is recovered at either
        // stage (seek back from the end + prepare + play), because
        // play() alone cannot leave STATE_ENDED. Cancelled on
        // STATE_READY / isPlaying / manual pause / a newer seek.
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
                    // Escalation spent; do not keep an intent alive.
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

    private fun setupSeekBar() {
        // v2.0: dragging only previews the target; exactly one seek is
        // committed on release (ScrubSeekController), and a drag that
        // lands within the deadband of the current position does not
        // seek at all, so a small drag no longer flushes the decoder
        // and stalls playback.
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val duration = player?.duration ?: 0L
                val target = scrubController.onDrag(progress, fromUser, duration)
                    ?: return
                binding.currentTime.text = FormatUtils.duration(target)
                binding.remainingTime.text =
                    "-" + FormatUtils.duration(duration - target)
                showSeekBubble(
                    FormatUtils.duration(target) + " / " +
                        FormatUtils.duration(duration)
                )
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                scrubbing = true
                // Capture play state BEFORE the drag (playWhenReady, so
                // a buffering-but-playing video also counts as playing).
                scrubController.onStartTracking(
                    wasPlaying = player?.playWhenReady == true
                )
                handler.removeCallbacks(hideRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                scrubbing = false
                hideSeekBubble()
                val p = player
                val current = p?.currentPosition ?: 0L
                val command = scrubController.onReleaseCommand(
                    seekBar.progress, p?.duration ?: 0L, current
                )
                if (command != null) {
                    if (scrubController.seekNeeded(command, current) ||
                        p?.playbackState == Player.STATE_ENDED
                    ) {
                        // Includes drag-to-the-end: target is
                        // end-clamped inside seekAndRestore, and an
                        // already-ended player is seeked back + played
                        // instead of being left stopped.
                        seekAndRestore(command.targetMs, command.resumePlaying)
                    } else if (command.resumePlaying) {
                        // Tiny drag / unknown duration: no seek, but
                        // never leave it stopped.
                        p?.playWhenReady = true
                        p?.play()
                    }
                }
                scheduleHide()
            }
        })
    }

    private fun setupButtons() {
        binding.backButton.setOnClickListener { finish() }
        binding.moreButton.setOnClickListener { showGridMenu() }
        binding.prevButton.setOnClickListener {
            val p = player
            if (p != null) {
                if (p.hasPreviousMediaItem()) {
                    seekItemAndRestore(next = false, p.playWhenReady)
                } else {
                    seekAndRestore(0L, p.playWhenReady)
                }
            }
            scheduleHide()
        }
        binding.nextButton.setOnClickListener {
            player?.let { seekItemAndRestore(next = true, it.playWhenReady) }
            scheduleHide()
        }
        binding.playPauseButton.setOnClickListener {
            // v4.6: a manual tap overrides the sleep guard.
            sleepGuard.onManualPlayPause()
            restoreGuardDim()
            player?.let { if (it.isPlaying) pauseManually() else playManually() }
            scheduleHide()
        }
        binding.pipButton.setOnClickListener { enterPip(manual = true) }
        binding.resizeButton.setOnClickListener { cycleResizeMode() }
        binding.lockButton.setOnClickListener { setLocked(true) }
        binding.unlockButton.setOnClickListener {
            // v2.9 Kids Lock: a plain tap does not unlock.
            if (appSettings.kidsLock) {
                showCenterLabel("🔒 লম্বা চাপ দাও (Long press to unlock)")
            } else {
                setLocked(false)
            }
        }
        binding.unlockButton.setOnLongClickListener {
            setLocked(false)
            true
        }
    }

    private fun setLocked(value: Boolean) {
        locked = value
        // Locked: ONLY the small lock icon (top-left) stays visible.
        binding.unlockButton.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            handler.removeCallbacks(hideRunnable)
            controlsVisible = false
            binding.controlsOverlay.visibility = View.GONE
            hideResumeToast()
            hideSeekBubble()
            hideSideSlider()
            hideIndicator()
            centerLabel.visibility = View.GONE
            Toast.makeText(this, "Controls locked", Toast.LENGTH_SHORT).show()
        } else {
            setControlsVisible(true)
        }
    }


    /**
     * v3.7 full-screen: the video surface is full-bleed; the default
     * FIT TO SCREEN zoom-crops modest aspect mismatches so no empty
     * band is left at the top/bottom, while extreme mismatches keep
     * plain FIT. Explicit CROP/STRETCH/100% modes stay exact.
     */
    private fun applyResizeMode() {
        val metrics = resources.displayMetrics
        resizeMode = when (
            com.asazex.player.util.MediaControls.fitDecision(
                resizeIndex, videoWidth, videoHeight,
                metrics.widthPixels, metrics.heightPixels
            )
        ) {
            com.asazex.player.util.MediaControls.FitDecision.ZOOM_CROP ->
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            com.asazex.player.util.MediaControls.FitDecision.FILL_STRETCH ->
                AspectRatioFrameLayout.RESIZE_MODE_FILL
            com.asazex.player.util.MediaControls.FitDecision.FIT ->
                AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        binding.playerView.resizeMode = resizeMode
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        registerSleepGuardSensors()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun cycleResizeMode() {
        resizeIndex = (resizeIndex + 1) % RESIZE_LABELS.size
        resizeMode = when (resizeIndex) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM   // CROP
            3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL   // STRETCH
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT // FIT TO SCREEN / 100%
        }
        applyResizeMode()
        resetZoom() // resize button also clears any pinch zoom
        applyResizeToolBackgrounds()
        showCenterLabel(RESIZE_LABELS[resizeIndex])
        scheduleHide()
    }

    /** In a resize mode the tool icons sit on dark circles (reference). */
    private fun applyResizeToolBackgrounds() {
        val inResize = resizeIndex != 0
        for (views in toolViews.values) {
            if (inResize) views.frame.setBackgroundResource(
                R.drawable.ic_p31_tool_circle_dark
            ) else views.frame.background = null
        }
        if (inResize) binding.resizeButton.setBackgroundResource(
            R.drawable.ic_p31_tool_circle_dark
        ) else binding.resizeButton.setBackgroundResource(
            android.R.drawable.list_selector_background
        )
    }

    private fun showCenterLabel(text: String) {
        centerLabel.text = text
        centerLabel.alpha = 1f
        centerLabel.visibility = View.VISIBLE
        handler.removeCallbacks(centerLabelRunnable)
        handler.postDelayed(centerLabelRunnable, 900L)
    }

    private val centerLabelRunnable = Runnable {
        centerLabel.animate().alpha(0f).setDuration(250).withEndAction {
            centerLabel.visibility = View.GONE
        }.start()
    }

    private fun showResumeToast(index: Int) {
        if (resumeToastShownFor == index) return
        resumeToastShownFor = index
        resumeToast.visibility = View.VISIBLE
        handler.removeCallbacks(resumeToastRunnable)
        handler.postDelayed(resumeToastRunnable, 4_000L)
    }

    private val resumeToastRunnable = Runnable { hideResumeToast() }

    private fun hideResumeToast() {
        handler.removeCallbacks(resumeToastRunnable)
        resumeToast.visibility = View.GONE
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
        ToolDef(KEY_BACKGROUND, R.string.tool_background_play, R.drawable.ic_headphones),
        ToolDef(KEY_ROTATION, R.string.tool_rotation, R.drawable.ic_p31_rotation_diamond),
        ToolDef(KEY_VOICE, R.string.tool_voice, R.drawable.ic_mic)
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildToolRow() {
        binding.toolRow.removeAllViews()
        toolViews.clear()
        speedTextView = null
        // Portrait collapsed: equalizer, 1X, screenshot, headphones,
        // rotation diamond, '>'. Landscape or expanded: the full
        // labelled row (Night Mode ... Screen Rotation).
        val isLandscape = resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        val showAll = toolsExpanded || isLandscape
        val visibleDefs = if (showAll) toolDefs else toolDefs.filter {
            it.key in COLLAPSED_TOOLS
        }
        // v1.9: clean outline icons, no filled circles. Active state is a
        // blue tint + small dot under the icon (like the reference).
        for (def in visibleDefs) {
            if (def.key != KEY_CUSTOMISE &&
                !prefs.getBoolean("show_${def.key}", true)
            ) continue

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    dp(if (showAll) 72 else 60),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                isClickable = true
                isFocusable = true
                // v5.1: subtle rounded ripple on press (this used to
                // set a selector and then null it out, so tool items
                // gave no touch feedback at all and looked flat).
                setBackgroundResource(R.drawable.bg_tool_item_ripple)
            }
            val iconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }
            var iconView: ImageView? = null
            var textView: TextView? = null
            if (def.textIcon != null) {
                val text = TextView(this).apply {
                    this.text = def.textIcon
                    textSize = if (def.key == KEY_AB) 13f else 15f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                if (def.key == KEY_SPEED) speedTextView = text
                textView = text
                iconFrame.addView(text)
            } else {
                val icon = ImageView(this).apply {
                    setImageResource(def.iconRes)
                    layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                }
                iconView = icon
                iconFrame.addView(icon)
            }
            val dot = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    dp(5), dp(5), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                )
                setBackgroundResource(R.drawable.bg_tool_dot)
                visibility = View.INVISIBLE
            }
            iconFrame.addView(dot)
            val label = TextView(this).apply {
                setText(def.labelRes)
                textSize = 11f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }
            container.addView(iconFrame)
            if (showAll) container.addView(label)
            container.setOnClickListener { onToolClicked(def.key) }
            binding.toolRow.addView(container)
            toolViews[def.key] = ToolViews(container, iconFrame, iconView, textView, dot, label)
        }
        // Expand ('>') / collapse ('<') button at the end of the row.
        val expandContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                // Same width as the tool items in this row state, so
                // the row spacing stays even when expanded.
                dp(if (showAll) 72 else 60),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.bg_tool_item_ripple)
            contentDescription = getString(
                if (toolsExpanded) R.string.collapse_tools else R.string.expand_tools
            )
        }
        val expandFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
        val expandIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            if (toolsExpanded) rotation = 180f
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        expandFrame.addView(expandIcon)
        expandContainer.addView(expandFrame)
        if (showAll) {
            // Invisible label-sized spacer: keeps the expand chevron
            // aligned with the labelled items' icons.
            expandContainer.addView(TextView(this).apply {
                text = " "
                textSize = 11f
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            })
        }
        expandContainer.setOnClickListener {
            toolsExpanded = !toolsExpanded
            buildToolRow()
            scheduleHide()
        }
        if (!isLandscape) binding.toolRow.addView(expandContainer)
        refreshToolStates()
        applyResizeToolBackgrounds()
    }

    private fun setToolActive(key: String, active: Boolean) {
        val views = toolViews[key] ?: return
        val color = if (active) ACCENT_BLUE else Color.WHITE
        views.icon?.setColorFilter(color)
        views.text?.setTextColor(color)
        views.dot.visibility = if (active) View.VISIBLE else View.INVISIBLE
        views.label.setTextColor(color)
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
        toolViews[KEY_SPEED]?.label?.text =
            "Speed " + formatSpeed(speed).replace("×", "X")
        setToolActive(KEY_SPEED, speed > 1.01f)
    }

    private fun formatSpeed(speed: Float): String =
        if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "${speed}×"

    private fun onToolClicked(key: String) {
        when (key) {
            KEY_NIGHT -> {
                nightMode = !nightMode
                prefs.edit().putBoolean(KEY_NIGHT, nightMode).apply()
                applyNightMode()
                showCenterLabel(if (nightMode) "Night Mode" else "Normal Mode")
                toast(if (nightMode) "Night Mode" else "Normal Mode")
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
                if (backgroundPlay) {
                    requestNotificationPermission()
                    // Start the media-controls service now, while the
                    // app is in the foreground, so lock-screen controls
                    // are ready when the screen goes off.
                    PlaybackService.start(this)
                } else {
                    PlaybackService.stop(this)
                }
                toast(
                    if (backgroundPlay) "Background Play on"
                    else "Background Play off"
                )
            }
            KEY_VOICE -> openVoiceControl()
            KEY_ROTATION -> {
                val isLandscape = resources.configuration.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE
                rotationMode = if (isLandscape) ROTATION_PORTRAIT
                else ROTATION_LANDSCAPE
                prefs.edit().putInt(KEY_ROTATION, rotationMode).apply()
                applyRotation()
                toast(if (isLandscape) "Portrait" else "Landscape")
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
            .showTracked()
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
            .showTracked()
    }

    // ----- v4.6 ঘুম পাহারা (sleep guard) -----
    // No camera and no eye detection: the proximity sensor (screen
    // covered) and accelerometer (phone face-down) are the only
    // signals. Covered for 5 seconds while playing -> pause + dim.
    // Uncovered -> resume by itself, or ask first (user setting).
    // The existing sleep timer above is untouched.

    private val guardTick = object : Runnable {
        override fun run() {
            feedSleepGuard()
            if (sleepGuard.enabled) handler.postDelayed(this, 500L)
        }
    }

    private val guardSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_PROXIMITY -> guardProximityNear =
                    KidsSleepLogic.proximityNear(
                        event.values[0], event.sensor.maximumRange
                    )
                Sensor.TYPE_ACCELEROMETER ->
                    guardAccelZ = event.values[2]
                else -> return
            }
            guardCovered = KidsSleepLogic.coveredState(
                guardCovered, guardProximityNear, guardAccelZ
            )
            feedSleepGuard()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun registerSleepGuardSensors() {
        if (!sleepGuard.enabled || sensorManager != null) return
        val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return
        sensorManager = sm
        sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
            sm.registerListener(
                guardSensorListener, it, SensorManager.SENSOR_DELAY_NORMAL
            )
        }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(
                guardSensorListener, it, SensorManager.SENSOR_DELAY_NORMAL
            )
        }
        handler.removeCallbacks(guardTick)
        handler.postDelayed(guardTick, 500L)
    }

    private fun unregisterSleepGuardSensors() {
        sensorManager?.unregisterListener(guardSensorListener)
        sensorManager = null
        handler.removeCallbacks(guardTick)
        guardCovered = false
        guardProximityNear = null
        guardAccelZ = null
    }

    private fun feedSleepGuard() {
        if (!sleepGuard.enabled || guardPromptShowing) return
        val action = sleepGuard.onReading(
            guardCovered,
            player?.isPlaying == true,
            System.currentTimeMillis()
        )
        when (action) {
            KidsSleepLogic.GuardAction.PAUSE_AND_DIM -> {
                pauseManually()
                updatePlayPauseIcon()
                dimForSleepGuard()
                toast("ঘুম পাহারা: ফোন ঢাকা/উল্টানো, ভিডিও থামল")
            }
            KidsSleepLogic.GuardAction.RESUME -> {
                restoreGuardDim()
                player?.play()
                updatePlayPauseIcon()
            }
            KidsSleepLogic.GuardAction.PROMPT_RESUME -> {
                restoreGuardDim()
                showGuardResumePrompt()
            }
            else -> {}
        }
    }

    private fun dimForSleepGuard() {
        if (guardDimmed) return
        guardDimmed = true
        guardSavedBrightness = window.attributes.screenBrightness
        val attrs = window.attributes
        attrs.screenBrightness = 0.01f
        window.attributes = attrs
        binding.nightOverlay.visibility = View.VISIBLE
    }

    private fun restoreGuardDim() {
        if (!guardDimmed) return
        guardDimmed = false
        val attrs = window.attributes
        attrs.screenBrightness = guardSavedBrightness
        window.attributes = attrs
        applyNightMode()
    }

    private fun showGuardResumePrompt() {
        guardPromptShowing = true
        val dialog = PlainDialogs.show(
            this, "ঘুম পাহারা",
            message = "ভিডিওটা আবার চালাব?",
            actions = listOf(
                PlainDialogs.Action("চালাও", primary = true) {
                    guardPromptShowing = false
                    player?.play()
                    updatePlayPauseIcon()
                },
                PlainDialogs.Action("থাক") {
                    guardPromptShowing = false
                }
            ),
            onCancel = { guardPromptShowing = false }
        )
        trackDialog(dialog)
    }

    private fun showSleepGuardDialog() {
        val labels = arrayOf(
            if (sleepGuard.enabled) "ঘুম পাহারা: চালু (বন্ধ করতে চাপ দাও)"
            else "ঘুম পাহারা: বন্ধ (চালু করতে চাপ দাও)",
            if (sleepGuard.autoResume)
                "ঢাকা সরলে: নিজে নিজে চলবে (বদলাতে চাপ দাও)"
            else "ঢাকা সরলে: আগে জিজ্ঞেস করবে (বদলাতে চাপ দাও)"
        )
        val dialog = PlainDialogs.show(
            this, "ঘুম পাহারা",
            message = "ক্যামেরা দিয়ে চোখ দেখে না। ফোন উল্টালে বা পর্দা " +
                "ঢাকা পড়লে ৫ সেকেন্ড পর ভিডিও থামবে আর পর্দা " +
                "অন্ধকার হবে। ঢাকা সরলে আবার চলবে।",
            items = labels.toList(),
            actions = listOf(PlainDialogs.Action(getString(R.string.cancel))),
            onItem = { which ->
                when (which) {
                    0 -> {
                        if (sleepGuard.enabled) {
                            val action = sleepGuard.onDisabled()
                            appSettings.sleepGuard = false
                            unregisterSleepGuardSensors()
                            if (action ==
                                KidsSleepLogic.GuardAction.RESUME
                            ) {
                                restoreGuardDim()
                                player?.play()
                                updatePlayPauseIcon()
                            }
                            toast("ঘুম পাহারা বন্ধ")
                        } else {
                            sleepGuard.enabled = true
                            appSettings.sleepGuard = true
                            registerSleepGuardSensors()
                            toast("ঘুম পাহারা চালু")
                        }
                    }
                    1 -> {
                        sleepGuard.autoResume = !sleepGuard.autoResume
                        appSettings.sleepGuardAutoResume =
                            sleepGuard.autoResume
                        toast(
                            if (sleepGuard.autoResume)
                                "ঢাকা সরলে নিজে নিজে চলবে"
                            else "ঢাকা সরলে আগে জিজ্ঞেস করবে"
                        )
                    }
                }
            }
        )
        trackDialog(dialog)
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
            .showTracked()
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
                .showTracked()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.tool_equalizer)
            .setView(container)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    private fun takeScreenshot() {
        if (isAudio) {
            toast("Screenshot needs a video")
            return
        }
        // v1.9: video renders on a SurfaceView (faster than TextureView),
        // so capture the frame with PixelCopy.
        val surfaceView = binding.playerView.videoSurfaceView as? SurfaceView
        if (surfaceView == null || surfaceView.width <= 0 || surfaceView.height <= 0) {
            toast("Screenshot failed")
            return
        }
        val bitmap = Bitmap.createBitmap(
            surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888
        )
        try {
            PixelCopy.request(surfaceView, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    saveScreenshot(bitmap)
                } else {
                    toast("Screenshot failed")
                }
            }, handler)
        } catch (e: Exception) {
            toast("Screenshot failed")
        }
    }

    private fun saveScreenshot(bitmap: Bitmap) {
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

    // ----- Background / lock-screen media controls (v2.0) -----
    // PlaybackService owns the MediaSession + MediaStyle notification;
    // this controller is how it reaches the real player and playlist.

    private val mediaController = object : PlaybackHub.Controller {
        override fun play() { playManually() }
        override fun pause() { pauseManually() }
        override fun togglePlayPause() {
            player?.let { if (it.isPlaying) pauseManually() else playManually() }
        }
        override fun next() {
            player?.let { seekItemAndRestore(next = true, it.playWhenReady) }
        }
        override fun previous() {
            val p = player ?: return
            // Like other players: restart if well into the item,
            // otherwise go to the previous item. Resume state kept.
            if (p.currentPosition > 3_000L || !p.hasPreviousMediaItem()) {
                seekAndRestore(0L, p.playWhenReady)
            } else {
                seekItemAndRestore(next = false, p.playWhenReady)
            }
        }
        override fun seekTo(positionMs: Long) {
            val p = player ?: return
            // Lock-screen seek: end-clamped, resume state preserved
            // (paused stays paused, playing keeps playing).
            seekAndRestore(positionMs, p.playWhenReady)
        }
        override fun seekBy(deltaMs: Long) {
            val p = player ?: return
            seekAndRestore(p.currentPosition + deltaMs, p.playWhenReady)
        }
        override fun close() {
            closedFromNotification = true
            pauseManually()
            PlaybackService.stop(this@PlayerActivity)
            finish()
        }
        override fun snapshot(): PlaybackHub.Snapshot? {
            val p = player ?: return null
            return PlaybackHub.Snapshot(
                title = MediaControls.notificationTitle(
                    binding.videoTitle.text?.toString(), isDirect
                ),
                text = MediaControls.notificationText(isDirect),
                durationMs = p.duration,
                positionMs = p.currentPosition,
                isPlaying = p.isPlaying,
                isBuffering = p.playbackState == Player.STATE_BUFFERING,
                speed = p.playbackParameters.speed,
                hasPrevious = p.hasPreviousMediaItem(),
                hasNext = p.hasNextMediaItem(),
                // Vault items: no artwork, generic title (no name leak).
                artwork = if (isDirect) null else notificationArtwork
            )
        }
    }

    /** Republish lock-screen state if the service is running. */
    private fun refreshMediaControls() {
        if (backgroundPlay) PlaybackService.refreshIfRunning()
    }

    /**
     * Load the current item's thumbnail off the main thread for the
     * lock-screen artwork. Vault (direct-URI) items get none.
     */
    private fun loadNotificationArtwork() {
        if (isDirect) {
            notificationArtwork = null
            return
        }
        val index = player?.currentMediaItemIndex ?: startIndex
        if (index == artworkForIndex && notificationArtwork != null) return
        artworkForIndex = index
        val id = videoIds.getOrNull(index) ?: return
        val collection = if (isAudio) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val uri = ContentUris.withAppendedId(collection, id)
        Thread {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(
                        uri, android.util.Size(512, 512), null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        contentResolver, id,
                        MediaStore.Video.Thumbnails.MINI_KIND, null
                    )
                }
            } catch (e: Exception) {
                null
            }
            if (bitmap != null) {
                runOnUiThread {
                    if (artworkForIndex == index) {
                        notificationArtwork = bitmap
                        refreshMediaControls()
                    }
                }
            }
        }.start()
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
            .showTracked()
    }

    // ----- Side panels (Audio Track / Subtitle) -----

    private fun sidePanel(title: String): Pair<Dialog, LinearLayout> {
        val dialog = Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_panel)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10))
        }
        content.addView(titleView)
        val scroll = ScrollView(this).apply { addView(content) }
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            val width = minOf(dp(340), (resources.displayMetrics.widthPixels * 0.85f).toInt())
            setLayout(width, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        return dialog to content
    }

    private fun panelLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor("#9FB3C8"))
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(14), 0, dp(6))
    }

    private fun panelRow(
        iconRes: Int,
        label: String,
        sub: String? = null,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.bg_tool_circle)
            background = null
        }
        if (iconRes != 0) {
            row.addView(ImageView(this).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            })
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(14) }
        }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        if (sub != null) {
            texts.addView(TextView(this).apply {
                text = sub
                textSize = 13f
                setTextColor(Color.parseColor("#9FB3C8"))
            })
        }
        row.addView(texts)
        row.setOnClickListener { onClick() }
        return row
    }

    private fun panelRadioRow(
        label: String,
        checked: Boolean,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(10))
            isClickable = true
            isFocusable = true
        }
        row.addView(RadioButton(this).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
        })
        row.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(8) }
        })
        row.setOnClickListener { onClick() }
        return row
    }

    private fun panelSwitchRow(
        label: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        row.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, value -> onChange(value) }
        })
        return row
    }

    /** Row with - value + steppers for sync offsets (stored in prefs). */
    private fun panelSyncRow(label: String, prefKey: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        val valueView = TextView(this).apply {
            text = "${prefs.getInt(prefKey, 0)} ms"
            textSize = 15f
            setTextColor(Color.parseColor("#55A7FF"))
            gravity = Gravity.CENTER
            minWidth = dp(76)
        }
        fun stepper(text: String, delta: Int): TextView = TextView(this).apply {
            this.text = text
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setBackgroundResource(R.drawable.bg_tool_circle)
            isClickable = true
            setOnClickListener {
                val next = (prefs.getInt(prefKey, 0) + delta).coerceIn(-2000, 2000)
                prefs.edit().putInt(prefKey, next).apply()
                valueView.text = "$next ms"
                toast("$label offset saved: $next ms")
            }
        }
        row.addView(stepper("−", -50))
        row.addView(valueView)
        row.addView(stepper("+", 50))
        return row
    }

    private data class TrackOption(
        val group: Tracks.Group?,
        val trackIndex: Int,
        val label: String,
        val selected: Boolean
    )

    private fun trackOptions(trackType: Int): List<TrackOption> {
        val p = player ?: return emptyList()
        val options = mutableListOf<TrackOption>()
        for (group in p.currentTracks.groups.filter { it.type == trackType }) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val label = buildString {
                    append(
                        format.label ?: format.language
                            ?: "Track ${options.size + 1}"
                    )
                    if (trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
                        append(" • ").append(format.channelCount).append("ch")
                    }
                    format.codecs?.let { append(" • ").append(it) }
                }
                options.add(TrackOption(group, i, label, group.isTrackSelected(i)))
            }
        }
        return options
    }

    private fun applyTrackOption(trackType: Int, option: TrackOption?) {
        val p = player ?: return
        val builder = p.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(trackType, true)
        } else {
            builder.setTrackTypeDisabled(trackType, false)
            option.group?.let {
                builder.setOverrideForType(
                    TrackSelectionOverride(it.mediaTrackGroup, option.trackIndex)
                )
            }
        }
        p.trackSelectionParameters = builder.build()
    }

    private fun showAudioPanel() {
        val p = player ?: return
        val (dialog, content) = sidePanel(getString(R.string.audio_track))
        val audioDisabled = p.trackSelectionParameters.disabledTrackTypes
            .contains(C.TRACK_TYPE_AUDIO)
        content.addView(panelRadioRow(getString(R.string.disable), audioDisabled) {
            applyTrackOption(C.TRACK_TYPE_AUDIO, null)
            toast("Audio disabled")
            dialog.dismiss()
        })
        val options = trackOptions(C.TRACK_TYPE_AUDIO)
        if (options.isEmpty()) {
            content.addView(panelLabel(getString(R.string.no_audio_tracks)))
        }
        for (option in options) {
            content.addView(
                panelRadioRow(option.label, option.selected && !audioDisabled) {
                    applyTrackOption(C.TRACK_TYPE_AUDIO, option)
                    dialog.dismiss()
                }
            )
        }
        content.addView(panelLabel("Decoder"))
        val checkRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        checkRow.addView(CheckBox(this).apply {
            isChecked = prefs.getBoolean(KEY_SW_AUDIO, false)
            setOnCheckedChangeListener { _, value ->
                prefs.edit().putBoolean(KEY_SW_AUDIO, value).apply()
                toast(
                    if (value) "SW audio decoder preference saved"
                    else "SW audio decoder off"
                )
            }
        })
        checkRow.addView(TextView(this).apply {
            text = getString(R.string.use_sw_audio_decoder)
            textSize = 16f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(8) }
        })
        content.addView(checkRow)
        content.addView(
            panelRow(R.drawable.ic_open_file, getString(R.string.open),
                "External audio file") {
                dialog.dismiss()
                audioPicker.launch(arrayOf("audio/*"))
            }
        )
        content.addView(
            panelSwitchRow(
                getString(R.string.stereo_mode),
                prefs.getBoolean(KEY_STEREO, false)
            ) { value ->
                prefs.edit().putBoolean(KEY_STEREO, value).apply()
                toast(if (value) "Stereo mode on" else "Stereo mode off")
            }
        )
        content.addView(panelLabel(getString(R.string.synchronization)))
        content.addView(panelSyncRow(getString(R.string.av_sync), KEY_AV_SYNC))
        trackDialog(dialog).show()
        scheduleHide()
    }

    private fun showSubtitlePanel() {
        val p = player ?: return
        val (dialog, content) = sidePanel(getString(R.string.subtitle_panel))
        val textDisabled = p.trackSelectionParameters.disabledTrackTypes
            .contains(C.TRACK_TYPE_TEXT)
        val options = trackOptions(C.TRACK_TYPE_TEXT)
        content.addView(
            panelRadioRow(getString(R.string.disable),
                textDisabled || options.none { it.selected }) {
                applyTrackOption(C.TRACK_TYPE_TEXT, null)
                dialog.dismiss()
            }
        )
        for (option in options) {
            content.addView(
                panelRadioRow(option.label, option.selected && !textDisabled) {
                    applyTrackOption(C.TRACK_TYPE_TEXT, option)
                    dialog.dismiss()
                }
            )
        }
        content.addView(
            panelRow(R.drawable.ic_open_file, getString(R.string.open),
                ".srt / .vtt subtitle file") {
                dialog.dismiss()
                subtitlePicker.launch(arrayOf("*/*"))
            }
        )
        content.addView(
            panelRow(R.drawable.ic_globe, getString(R.string.online_subtitles)) {
                toast("Online subtitles are not available offline")
            }
        )
        content.addView(
            panelRow(
                R.drawable.ic_translate,
                getString(R.string.ai_subtitle_translation)
            ) {
                toast("AI Subtitle Translation is not available offline")
            }
        )
        content.addView(panelLabel(getString(R.string.synchronization)))
        content.addView(panelSyncRow(getString(R.string.synchronization), KEY_SUB_SYNC))
        val speed = p.playbackParameters.speed
        content.addView(
            panelRow(
                R.drawable.ic_sync, getString(R.string.subtitle_speed),
                String.format(Locale.US, "%.2fX", speed)
            ) {
                dialog.dismiss()
                showSpeedDialog()
            }
        )
        content.addView(
            panelSwitchRow(
                getString(R.string.subtitle_panel_toggle),
                prefs.getBoolean(KEY_SUB_PANEL, true)
            ) { value ->
                prefs.edit().putBoolean(KEY_SUB_PANEL, value).apply()
                applySubtitleStyle()
            }
        )
        content.addView(
            panelRow(R.drawable.ic_customise, getString(R.string.customization),
                "Text size and color") {
                dialog.dismiss()
                showSubtitleCustomization()
            }
        )
        trackDialog(dialog).show()
        scheduleHide()
    }

    private fun applySubtitleStyle() {
        val subtitleView = binding.playerView.subtitleView ?: return
        val color = prefs.getInt(KEY_SUB_COLOR, Color.WHITE)
        val panelOn = prefs.getBoolean(KEY_SUB_PANEL, true)
        subtitleView.setStyle(
            CaptionStyleCompat(
                color,
                Color.TRANSPARENT,
                if (panelOn) Color.parseColor("#99000000") else Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
            )
        )
        subtitleView.setFixedTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            prefs.getFloat(KEY_SUB_SIZE, 18f)
        )
    }

    private fun showSubtitleCustomization() {
        val (dialog, content) = sidePanel(getString(R.string.customization))
        content.addView(panelLabel("Text size"))
        val currentSize = prefs.getFloat(KEY_SUB_SIZE, 18f)
        for ((label, size) in listOf(
            "Small" to 14f, "Medium" to 18f, "Large" to 22f, "Extra large" to 26f
        )) {
            content.addView(panelRadioRow(label, currentSize == size) {
                prefs.edit().putFloat(KEY_SUB_SIZE, size).apply()
                applySubtitleStyle()
                dialog.dismiss()
                showSubtitleCustomization()
            })
        }
        content.addView(panelLabel("Text color"))
        val currentColor = prefs.getInt(KEY_SUB_COLOR, Color.WHITE)
        for ((label, color) in listOf(
            "White" to Color.WHITE,
            "Yellow" to Color.YELLOW,
            "Cyan" to Color.CYAN,
            "Green" to Color.GREEN
        )) {
            content.addView(panelRadioRow(label, currentColor == color) {
                prefs.edit().putInt(KEY_SUB_COLOR, color).apply()
                applySubtitleStyle()
                dialog.dismiss()
                showSubtitleCustomization()
            })
        }
        trackDialog(dialog).show()
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: ""
        try {
            contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0) ?: name
                }
            }
        } catch (e: Exception) {
            // keep fallback name
        }
        return name
    }

    private fun attachExternalSubtitle(uri: Uri) {
        val p = player ?: return
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // temporary grant is enough for this session
        }
        val name = displayName(uri).lowercase(Locale.US)
        val mime = when {
            name.endsWith(".vtt") -> androidx.media3.common.MimeTypes.TEXT_VTT
            name.endsWith(".ass") || name.endsWith(".ssa") -> "text/x-ssa"
            else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
        }
        val index = p.currentMediaItemIndex
        val current = mediaItems.getOrNull(index) ?: p.currentMediaItem ?: return
        val subtitle = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mime)
            .setLanguage("und")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val updated = current.buildUpon()
            .setSubtitleConfigurations(listOf(subtitle))
            .build()
        mediaItems = mediaItems.toMutableList().also {
            if (index in it.indices) it[index] = updated
        }
        val position = p.currentPosition
        val wasPlaying = p.isPlaying
        p.replaceMediaItem(index, updated)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        p.seekTo(index, position)
        p.prepare()
        p.playWhenReady = wasPlaying
        toast("Subtitle attached: ${displayName(uri)}")
    }

    private fun attachExternalAudio(uri: Uri) {
        val p = player ?: return
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // temporary grant is enough for this session
        }
        val factory = DefaultMediaSourceFactory(this)
        val index = p.currentMediaItemIndex
        val position = p.currentPosition
        val wasPlaying = p.isPlaying
        val sources = mediaItems.mapIndexed { i, item ->
            val videoSource = factory.createMediaSource(item)
            if (i == index) {
                val audioItem = MediaItem.Builder().setUri(uri).build()
                MergingMediaSource(
                    videoSource, factory.createMediaSource(audioItem)
                )
            } else {
                videoSource
            }
        }
        p.setMediaSources(sources, index, position)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
        p.prepare()
        p.playWhenReady = wasPlaying
        toast("External audio attached: ${displayName(uri)}")
    }

    // ----- Decoder -----

    private fun decoderLabel(): String =
        prefs.getString(KEY_DECODER, DECODER_HW) ?: DECODER_HW

    private fun showDecoderDialog() {
        val options = arrayOf(DECODER_HW, DECODER_HW_PLUS, DECODER_SW)
        val labels = options // HW / HW+ / SW, as in the reference
        val current = options.indexOf(decoderLabel()).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.select_decoder)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                prefs.edit().putString(KEY_DECODER, options[which]).apply()
                binding.hwLabel.text = options[which]
                toast(
                    "Decoder: ${options[which]} " +
                        "(applies when the player restarts)"
                )
                dialog.dismiss()
            }
            .showTracked()
        scheduleHide()
    }


/**
     * v3.1 3-dot menu: dimmed overlay, round outline icons, 4 per row.
     * Audio Track | Subtitle | Aspect Ratio | Speed FF (Long Press)
     * Display Settings | Playlists | Network Stream | Information
     * Share | Cut | Bookmark | Tutorial
     * More >
     * Every cell wires to the existing real function.
     */
    private fun showGridMenu() {
        // v4.6 বাচ্চা লক প্লাস: no More/Delete/Settings for kids.
        if (kidsMode) {
            toast("বাচ্চা লকে এটা বন্ধ আছে")
            return
        }
        val p = player ?: return
        val dialog = Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        val grid = GridLayout(this).apply { columnCount = 4 }
        val speed = p.playbackParameters.speed
        val speedText = String.format(Locale.US, "%.1fX", speed)
        data class GridItem(
            val iconRes: Int,
            val label: String,
            val textIcon: String? = null,
            val pinkDot: Boolean = false,
            val longAction: (() -> Unit)? = null,
            val action: () -> Unit
        )
        val items = listOf(
            GridItem(R.drawable.ic_p31_audio_track, "Audio Track") {
                showAudioPanel()
            },
            GridItem(R.drawable.ic_subtitle, "Subtitle") {
                showSubtitlePanel()
            },
            GridItem(R.drawable.ic_p31_aspect, "Aspect Ratio") {
                cycleResizeMode()
            },
            GridItem(
                0, "Speed FF\n(Long Press)", textIcon = speedText,
                pinkDot = speed > 1.01f,
                action = { cycleSpeedFf() },
                longAction = {
                    toast(
                        "Speed FF: tap cycles speed. Long-press the video " +
                            "for fast-forward feel — এখন স্পিড " + speedText
                    )
                }
            ),
            GridItem(R.drawable.ic_p31_display, "Display Settings") {
                showDisplaySettings()
            },
            GridItem(R.drawable.ic_p31_playlist, "Playlists") {
                showPlaylistDialog()
            },
            GridItem(R.drawable.ic_p31_network, "Network Stream") {
                showNetworkStreamDialog()
            },
            GridItem(R.drawable.ic_p31_info, "Information") {
                showInformationDialog()
            },
            GridItem(R.drawable.ic_share, "Share") { shareCurrentMedia() },
            GridItem(R.drawable.ic_p31_cut, "Cut") {
                // v4.2: real clip cutting (ক্লিপ কাটো) in the same
                // cell that used to save a frame.
                openClipCutter()
            },
            GridItem(R.drawable.ic_p31_bookmark, "Bookmark") {
                showBookmarkDialog()
            },
            GridItem(R.drawable.ic_p31_tutorial, "Tutorial") {
                showTutorialDialog()
            },
            GridItem(R.drawable.ic_chevron_right, "More") {
                showMoreListDialog()
            }
        )
        for (item in items) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = GridLayout.LayoutParams().apply {
                    width = dp(80)
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    setMargins(dp(2), dp(7), dp(2), dp(7))
                }
                isClickable = true
                isFocusable = true
                contentDescription = item.label.replace("\n", " ")
            }
            val iconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                setBackgroundResource(R.drawable.ic_p31_circle_outline)
            }
            if (item.textIcon != null) {
                iconFrame.addView(TextView(this).apply {
                    text = item.textIcon
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                })
            } else {
                iconFrame.addView(ImageView(this).apply {
                    setImageResource(item.iconRes)
                    layoutParams = FrameLayout.LayoutParams(
                        dp(25), dp(25), Gravity.CENTER
                    )
                })
            }
            if (item.pinkDot) {
                iconFrame.addView(View(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        dp(9), dp(9), Gravity.TOP or Gravity.END
                    ).apply { topMargin = dp(3); rightMargin = dp(3) }
                    setBackgroundResource(R.drawable.ic_p31_dot_pink)
                })
            }
            cell.addView(iconFrame)
            cell.addView(TextView(this).apply {
                text = item.label
                textSize = 11.5f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 3
                setShadowLayer(4f, 0f, 1f, Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
            cell.setOnClickListener {
                dialog.dismiss()
                item.action()
            }
            if (item.longAction != null) {
                cell.setOnLongClickListener {
                    item.longAction.invoke()
                    true
                }
            }
            grid.addView(cell)
        }
        content.addView(grid)
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            // Dim the video behind the grid, like the reference.
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.55f }
        }
        trackDialog(dialog).show()
        scheduleHide()
    }

    /** Speed FF tap: cycle 1X -> 1.25X -> 1.5X -> 2.0X -> 1X. */
    private fun cycleSpeedFf() {
        val p = player ?: return
        val speeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)
        val current = p.playbackParameters.speed
        val next = speeds.firstOrNull { it > current + 0.01f } ?: 1.0f
        p.setPlaybackSpeed(next)
        showCenterLabel(String.format(Locale.US, "%.2fX", next))
        refreshToolStates()
        scheduleHide()
    }

    /** Network Stream: paste a URL, play it in this same player. */
    private fun showNetworkStreamDialog() {
        val input = EditText(this).apply {
            hint = "https://… / http://… / rtsp://…"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            if (isStream) setText(streamUrl)
        }
        AlertDialog.Builder(this)
            .setTitle("Network Stream")
            .setMessage(
                "ভিডিওর লিংক (URL) বসান, এই প্লেয়ারেই চলবে।\n" +
                    "Paste a stream URL; it plays in this player."
            )
            .setView(input)
            .setPositiveButton("Play") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) {
                    toast("লিংক দেওয়া হয়নি / No URL entered")
                } else {
                    playStream(url, null)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showTracked()
    }

    /** Switch this player to a single network stream item. */
    private fun playStream(url: String, title: String?) {
        val p = player ?: return
        val clean = url.trim()
        val scheme = Uri.parse(clean).scheme?.lowercase(Locale.US)
        if (scheme !in setOf("http", "https", "rtsp", "rtmp")) {
            toast("সঠিক লিংক দিন (http/https) / Enter a valid stream URL")
            return
        }
        streamUrl = clean
        streamTitle = title?.takeIf { it.isNotBlank() } ?: streamTitleFor(clean)
        videoIds = LongArray(0)
        directUris = arrayOf(clean)
        directTitles = arrayOf(streamTitle ?: clean)
        startIndex = 0
        abStart = -1L; abEnd = -1L
        hideResumeToast()
        resetZoom()
        val item = MediaItem.Builder().setUri(Uri.parse(clean))
            .setMediaId("stream").build()
        mediaItems = listOf(item)
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
        updateTitle()
        updatePrevNextVisibility()
        refreshToolStates()
        setControlsVisible(true)
    }

    /**
     * v3.1 More page: Tools / Delete / Rename / Lock / Settings /
     * Help / FAQ / Check for updates / Bug Report / About.
     */
    private fun showMoreListDialog() {
        val labels = arrayOf(
            "দুই ভিডিও একসাথে", "ভয়েস দিয়ে চালাও", "ঘুম পাহারা",
            "কথা খোঁজো",
            "Tools", "Delete", "Rename", "Lock", "Settings",
            "Help", "FAQ", "Check for updates", "Bug Report", "About"
        )
        AlertDialog.Builder(this)
            .setTitle("More")
            .setItems(labels) { _, which ->
                when (which) {
                    // v4.3: two videos at once; this video is the
                    // first, the picker chooses the second.
                    0 -> openSplitPicker()
                    1 -> openVoiceControl()
                    2 -> showSleepGuardDialog()
                    3 -> startActivity(
                        Intent(this, DialogueSearchActivity::class.java)
                    )
                    4 -> {
                        toolsExpanded = true
                        buildToolRow()
                        setControlsVisible(true)
                    }
                    5 -> confirmDeleteCurrent()
                    6 -> showRenameCurrentDialog()
                    7 -> lockCurrentInPrivacy()
                    8 -> startActivity(
                        Intent(this, SettingsActivity::class.java)
                    )
                    9 -> showHelpDialog()
                    10 -> showFaqDialog()
                    11 -> openUrl(
                        "https://github.com/asazex10/asazex-player/releases"
                    )
                    12 -> shareBugReport()
                    13 -> showAboutDialog()
                }
            }
            .showTracked()
    }

    // ----- v4.4 ভয়েস দিয়ে চালাও (Bengali voice control) -----

    private fun openVoiceControl() {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startVoiceControl()
        } else {
            voiceWasPlaying = player?.isPlaying == true
            voicePermissionLauncher.launch(
                Manifest.permission.RECORD_AUDIO
            )
        }
    }

    private fun startVoiceControl() {
        // Pause while listening so the video's own sound does not
        // fight the microphone; resumed after, unless the command
        // itself says pause/close.
        voiceWasPlaying = player?.isPlaying == true
        pauseManually()
        setControlsVisible(true)
        handler.removeCallbacks(hideRunnable)
        if (voiceControl == null) {
            voiceControl = VoiceControl(
                activity = this,
                hintText = "বলো: চালাও, থামাও, পরের ভিডিও, " +
                    "শব্দ বাড়াও, চুপ, জোরে, আস্তে, " +
                    "১০ সেকেন্ড আগে, ১০ সেকেন্ড পিছে, পুরো পর্দা, বন্ধ",
                onHeard = { heard -> executeVoiceCommand(heard) },
                onCancelledOrError = { resumeAfterVoice() }
            )
        }
        voiceControl?.start()
    }

    private fun resumeAfterVoice() {
        if (voiceWasPlaying) playManually()
        voiceWasPlaying = false
        scheduleHide()
    }

    private fun executeVoiceCommand(heard: String) {
        val parsed = VoiceCommandLogic.parse(heard)
        val p = player
        val wasPlaying = voiceWasPlaying
        voiceWasPlaying = false
        if (p == null) {
            toast("শুনেছি: $heard")
            return
        }
        when (parsed.command) {
            VoiceCommandLogic.Command.PLAY -> playManually()
            VoiceCommandLogic.Command.PAUSE -> pauseManually()
            VoiceCommandLogic.Command.NEXT -> {
                if (p.hasNextMediaItem()) {
                    seekItemAndRestore(next = true, wasPlaying)
                } else {
                    toast("শেষ ভিডিও, পরেরটা নেই")
                    if (wasPlaying) playManually()
                }
            }
            VoiceCommandLogic.Command.PREVIOUS -> {
                if (p.hasPreviousMediaItem()) {
                    seekItemAndRestore(next = false, wasPlaying)
                } else {
                    seekAndRestore(0L, wasPlaying)
                }
            }
            VoiceCommandLogic.Command.VOLUME_UP -> {
                if (muted) setMuted(false)
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI
                )
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.VOLUME_DOWN -> {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.MUTE -> {
                setMuted(true)
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.UNMUTE -> {
                setMuted(false)
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.SPEED_UP,
            VoiceCommandLogic.Command.SPEED_DOWN -> {
                val next = VoiceCommandLogic.nextSpeed(
                    p.playbackParameters.speed,
                    parsed.command == VoiceCommandLogic.Command.SPEED_UP
                )
                p.setPlaybackSpeed(next)
                showCenterLabel(formatSpeed(next).replace("×", "X"))
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.SEEK_FORWARD,
            VoiceCommandLogic.Command.SEEK_BACKWARD -> {
                val delta = parsed.seekSeconds * 1000L *
                    if (parsed.command ==
                        VoiceCommandLogic.Command.SEEK_FORWARD
                    ) 1 else -1
                val target = MediaControls.clampUserSeekTarget(
                    p.currentPosition + delta, p.duration
                )
                seekAndRestore(target, wasPlaying)
            }
            VoiceCommandLogic.Command.FULLSCREEN -> {
                // পুরো পর্দা: fill the screen (crop), said again
                // goes back to fit.
                resizeIndex = if (resizeIndex == 1) 0 else 1
                applyResizeMode()
                resetZoom()
                applyResizeToolBackgrounds()
                showCenterLabel(RESIZE_LABELS[resizeIndex])
                if (wasPlaying) playManually()
            }
            VoiceCommandLogic.Command.CLOSE -> {
                finish()
                return
            }
            else -> {
                toast(
                    "বুঝতে পারিনি: $heard\n" +
                        "বলো: চালাও, থামাও, পরের ভিডিও, শব্দ বাড়াও"
                )
                if (wasPlaying) playManually()
                scheduleHide()
                return
            }
        }
        toast("শুনেছি: $heard — " + VoiceCommandLogic.labelBn(parsed))
        updatePlayPauseIcon()
        refreshToolStates()
        scheduleHide()
    }

    private fun setMuted(value: Boolean) {
        val p = player ?: return
        if (muted == value) return
        muted = value
        if (muted) {
            savedVolume = p.volume
            p.volume = 0f
        } else {
            p.volume = if (savedVolume > 0f) savedVolume else 1f
        }
    }

    /** v4.3 দুই ভিডিও একসাথে from the player More list. */
    private fun openSplitPicker() {
        val uri = currentMediaUri()
        if (uri == null || isStream || isAudio ||
            uri.scheme == "http" || uri.scheme == "https"
        ) {
            toast("এই ভিডিও দিয়ে দুই ভিডিও একসাথে করা যাবে না")
            return
        }
        pauseManually()
        startActivity(
            SplitPickActivity.intent(
                this,
                uri,
                binding.videoTitle.text.toString(),
                player?.duration?.coerceAtLeast(0L) ?: 0L
            )
        )
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("ব্রাউজার পাওয়া যায়নি / No browser found")
        }
    }

    private fun appVersionName(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "3.1"
    } catch (e: Exception) {
        "3.1"
    }

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle("About")
            .setMessage(
                "NS. Player v" + appVersionName() + "\n" +
                    "ফ্রি Android ভিডিও গ্যালারি ও প্লেয়ার।\n" +
                    "A free Android video gallery and player app."
            )
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    private fun shareBugReport() {
        val text = buildString {
            append("NS. Player Bug Report\n")
            append("Version: ").append(appVersionName()).append("\n")
            append("Phone: ").append(Build.MANUFACTURER).append(" ")
                .append(Build.MODEL).append("\n")
            append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Video: ").append(binding.videoTitle.text).append("\n")
            append("সমস্যাটা এখানে লিখুন / Describe the problem here: ")
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "NS. Player Bug Report")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(intent, "Bug Report"))
        } catch (e: Exception) {
            toast("শেয়ার করার অ্যাপ পাওয়া যায়নি / No app found to share with")
        }
    }

    private fun showHelpDialog() {
        val message = """
            • একবার ট্যাপ: বোতাম দেখাও / লুকাও
            • ডাবল ট্যাপ বামে/ডানে: পেছনে / সামনে যাও
            • বামে-ডানে টানো: ভিডিও আগাও-পেছাও
            • বাম দিকে উপরে-নিচে টানো: আলো (brightness) কমাও-বাড়াও
            • ডান দিকে উপরে-নিচে টানো: শব্দ (volume) কমাও-বাড়াও
            • দুই আঙুলে চিমটি: জুম ইন / আউট
            • HW লেখায় ট্যাপ: ডিকোডার বাছাই (HW / HW+ / SW)
            • ⋮ বোতাম: Audio Track, Subtitle, Network Stream সহ সব অপশন
            • '>' বোতাম: সব টুল দেখাও (Night Mode, Shuffle, Loop ইত্যাদি)
            • তালা বোতাম: কন্ট্রোল লক করো; খুলতে উপরের ছোট তালায় ট্যাপ করো
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("Help / সাহায্য")
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    private fun showFaqDialog() {
        val message = """
            প্রশ্ন: Privacy-তে লুকানো ভিডিও কোথায় থাকে?
            উত্তর: শুধু এই ফোনের ভেতরে। অন্য গ্যালারিতে দেখা যাবে না। Restore করলে আবার গ্যালারিতে ফিরবে। অ্যাপ Uninstall করলে Privacy-র ফাইল মুছে যাবে।

            প্রশ্ন: পাসওয়ার্ড ভুলে গেলে কী হবে?
            উত্তর: ফেরত পাওয়া যাবে না, কারণ অ্যাকাউন্ট শুধু এই ফোনেই থাকে, কোনো সার্ভারে নয়।

            প্রশ্ন: Network Stream কী?
            উত্তর: ইন্টারনেটের ভিডিও লিংক (URL) বসালে সেই ভিডিও এই প্লেয়ারেই চলবে।

            প্রশ্ন: নতুন সংস্করণ কোথায় পাবো?
            উত্তর: More → Check for updates চাপুন।
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("FAQ / সাধারণ প্রশ্ন")
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    /** More > Delete: real trash/delete for gallery files. */
    private fun confirmDeleteCurrent() {
        if (isStream) {
            toast("স্ট্রিমের ফাইল মোছা যায় না / A stream has no file to delete")
            return
        }
        val uri = currentMediaUri()
        if (uri == null || uri.scheme == "file") {
            toast(
                "এই ফাইল এখান থেকে মোছা যাবে না। Privacy থেকে মুছুন।\n" +
                    "Delete vault files from Privacy."
            )
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_video_title)
            .setMessage(
                getString(R.string.delete_video_msg, binding.videoTitle.text)
            )
            .setPositiveButton(R.string.menu_delete) { _, _ ->
                pauseManually()
                trashCurrent(uri)
            }
            .setNegativeButton(R.string.cancel, null)
            .showTracked()
    }

    private fun trashCurrent(uri: Uri) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = MediaStore.createTrashRequest(
                    contentResolver, listOf(uri), true
                )
                trashLauncher.launch(
                    IntentSenderRequest.Builder(pending.intentSender).build()
                )
            } else {
                fileExecutor.execute {
                    val deleted = try {
                        contentResolver.delete(uri, null, null)
                    } catch (e: Exception) {
                        0
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (deleted > 0) {
                            toast(getString(R.string.deleted_video))
                            finish()
                        } else {
                            toast(getString(R.string.vault_failed))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            toast(getString(R.string.vault_failed))
        }
    }

    /** More > Rename: real MediaStore rename (write request on API 30+). */
    private fun showRenameCurrentDialog() {
        if (isStream) {
            toast("স্ট্রিমের নাম বদলানো যায় না / A stream cannot be renamed")
            return
        }
        val uri = currentMediaUri()
        if (uri == null || uri.scheme == "file") {
            toast("এই ফাইলের নাম এখান থেকে বদলানো যাবে না / Cannot rename here")
            return
        }
        val currentName = binding.videoTitle.text.toString()
        val input = EditText(this).apply {
            setText(currentName)
            setSelection(
                currentName.substringBeforeLast('.', currentName).length
            )
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.rename_title)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != currentName) {
                    renameCurrent(uri, newName)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showTracked()
    }

    private fun renameCurrent(uri: Uri, newName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingRename = uri to newName
            try {
                val pending = MediaStore.createWriteRequest(
                    contentResolver, listOf(uri)
                )
                writeRequestLauncher.launch(
                    IntentSenderRequest.Builder(pending.intentSender).build()
                )
            } catch (e: Exception) {
                pendingRename = null
                applyRename(uri, newName)
            }
        } else {
            applyRename(uri, newName)
        }
    }

    private fun applyRename(uri: Uri, newName: String) {
        fileExecutor.execute {
            val ok = try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
                }
                contentResolver.update(uri, values, null, null) > 0
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                toast(
                    getString(
                        if (ok) R.string.renamed else R.string.rename_failed
                    )
                )
                if (ok) {
                    val index = player?.currentMediaItemIndex ?: startIndex
                    if (directTitles.isNotEmpty() &&
                        index in directTitles.indices
                    ) {
                        directTitles[index] = newName
                    }
                    binding.videoTitle.text = newName
                }
            }
        }
    }

    /**
     * More > Lock: true Privacy move (VaultMoveController) when a
     * Privacy account exists; otherwise open Privacy to create one.
     */
    private fun lockCurrentInPrivacy() {
        if (isStream) {
            toast("স্ট্রিম Privacy-তে লুকানো যায় না / A stream cannot be hidden")
            return
        }
        val uri = currentMediaUri()
        if (uri == null || uri.scheme == "file") {
            toast("এটা আগেই Privacy-তে আছে / Already in Privacy")
            return
        }
        if (!VaultAccountStore(this).hasAccount) {
            toast(getString(R.string.lock_private_no_account))
            startActivity(Intent(this, VaultActivity::class.java))
            return
        }
        pauseManually()
        val vaultDir = File(filesDir, "vault").apply { mkdirs() }
        vaultMover.start(listOf(uri), vaultDir)
    }

    private fun showDisplaySettings() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        container.addView(panelLabel("Brightness"))
        container.addView(SeekBar(this).apply {
            max = 100
            progress = (currentBrightness() * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar, progress: Int, fromUser: Boolean
                ) {
                    if (fromUser) {
                        val params = window.attributes
                        params.screenBrightness =
                            (progress / 100f).coerceIn(0.01f, 1f)
                        window.attributes = params
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        })
        container.addView(panelSwitchRow(
            getString(R.string.video_as_play),
            prefs.getBoolean(KEY_VIDEO_AS_PLAY, false)
        ) { value ->
            prefs.edit().putBoolean(KEY_VIDEO_AS_PLAY, value).apply()
            toast(
                if (value) "Tap video to play/pause"
                else "Tap video to show/hide controls"
            )
        })
        container.addView(panelSwitchRow(
            getString(R.string.shortcuts),
            prefs.getBoolean(KEY_SHORTCUTS, true)
        ) { value ->
            prefs.edit().putBoolean(KEY_SHORTCUTS, value).apply()
            binding.toolScroll.visibility = if (value) View.VISIBLE else View.GONE
        })
        container.addView(panelSwitchRow(
            getString(R.string.tool_night_mode), nightMode
        ) { value ->
            nightMode = value
            prefs.edit().putBoolean(KEY_NIGHT, nightMode).apply()
            applyNightMode()
            showCenterLabel(if (nightMode) "Night Mode" else "Normal Mode")
            refreshToolStates()
        })
        AlertDialog.Builder(this)
            .setTitle(R.string.display_settings)
            .setView(container)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    private fun playlistTitles(): List<String> {
        if (isDirect) return directTitles.toList()
        return videoIds.map { id ->
            if (isAudio) {
                VideoRepository.queryAudioTitle(contentResolver, id) ?: "Audio $id"
            } else {
                VideoRepository.queryTitle(contentResolver, id) ?: "Video $id"
            }
        }
    }

    private fun showPlaylistDialog() {
        val p = player ?: return
        val titles = playlistTitles()
        if (titles.isEmpty()) {
            toast("Playlist is empty")
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.playlists)
            .setSingleChoiceItems(
                titles.toTypedArray(), p.currentMediaItemIndex
            ) { dialog, which ->
                val savedMs = if (isStream) 0L
                    else store.resumePosition(currentMediaKey(which))
                val resumeMs = SettingsLogic.effectiveResumeMs(
                    appSettings.resumeMode, savedMs
                )
                p.seekTo(
                    which,
                    MediaControls.clampUserSeekTarget(resumeMs, p.duration)
                )
                p.playWhenReady = true
                p.play()
                armSeekWatchdog(resumeMs, seekResumeIntent.arm(resumeMs))
                if (SettingsLogic.resumeAction(appSettings.resumeMode, savedMs) ==
                    SettingsLogic.ResumeAction.RESUME_WITH_PILL
                ) showResumeToast(which)
                dialog.dismiss()
            }
            .showTracked()
    }

    private fun showInformationDialog() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        var sizeText = ""
        try {
            if (isDirect) {
                val uri = Uri.parse(directUris.getOrNull(index) ?: "")
                if (uri.scheme == "file") {
                    val file = File(uri.path ?: "")
                    if (file.exists()) {
                        sizeText = FormatUtils.fileSize(file.length())
                    }
                }
            } else {
                val id = videoIds.getOrNull(index)
                if (id != null) {
                    val collection = if (isAudio) {
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    }
                    contentResolver.query(
                        ContentUris.withAppendedId(collection, id),
                        arrayOf(MediaStore.MediaColumns.SIZE), null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            sizeText = FormatUtils.fileSize(cursor.getLong(0))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            sizeText = ""
        }
        val videoFormat = p.currentTracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            ?.let { group ->
                (0 until group.length).firstOrNull { group.isTrackSelected(it) }
                    ?.let { group.getTrackFormat(it) }
            }
        val audioFormat = p.currentTracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
            ?.let { group ->
                (0 until group.length).firstOrNull { group.isTrackSelected(it) }
                    ?.let { group.getTrackFormat(it) }
            }
        val message = buildString {
            append(binding.videoTitle.text)
            append("\n\nDuration: ").append(FormatUtils.duration(p.duration))
            if (sizeText.isNotEmpty()) append("\nSize: ").append(sizeText)
            if (videoWidth > 0) {
                append("\nResolution: ${videoWidth}×$videoHeight")
                val quality = VaultLogic.qualityLabel(videoWidth, videoHeight)
                if (quality.isNotEmpty()) append(" ($quality)")
            }
            videoFormat?.codecs?.let { append("\nVideo codec: ").append(it) }
            audioFormat?.codecs?.let { append("\nAudio codec: ").append(it) }
            append("\nSpeed: ").append(
                String.format(Locale.US, "%.2fX", p.playbackParameters.speed)
            )
            append("\nDecoder: ").append(decoderLabel())
            append("\nPosition: ").append(index + 1).append(" / ")
                .append(p.mediaItemCount)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.information)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }

    private fun currentMediaUri(): Uri? {
        val index = player?.currentMediaItemIndex ?: return null
        directUris.getOrNull(index)?.let { return Uri.parse(it) }
        if (isDirect) return null
        val id = videoIds.getOrNull(index) ?: return null
        val collection = if (isAudio) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        return ContentUris.withAppendedId(collection, id)
    }

    /** v4.2 ক্লিপ কাটো from the player grid menu. Vault videos play
     *  from a file URI here, so the clip screen warns that the saved
     *  clip lands in the gallery, outside Privacy. */
    private fun openClipCutter() {
        val uri = currentMediaUri()
        if (uri == null || isStream || isAudio ||
            uri.scheme == "http" || uri.scheme == "https"
        ) {
            toast("এই ভিডিও থেকে ক্লিপ কাটা যাবে না")
            return
        }
        pauseManually()
        startActivity(
            ClipActivity.intent(
                this,
                uri,
                binding.videoTitle.text.toString(),
                player?.duration?.coerceAtLeast(0L) ?: 0L,
                fromVault = uri.scheme == "file"
            )
        )
    }

    private fun shareCurrentMedia() {
        if (isStream) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, streamUrl)
            }
            try {
                startActivity(
                    Intent.createChooser(intent, getString(R.string.menu_share))
                )
            } catch (e: Exception) {
                toast("No app found to share with")
            }
            return
        }
        val uri = currentMediaUri()
        if (uri == null || uri.scheme == "file") {
            toast("This file cannot be shared from here")
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (isAudio) "audio/*" else "video/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.menu_share)))
        } catch (e: Exception) {
            toast("No app found to share with")
        }
    }

    private fun bookmarksKey(): String =
        "bookmarks_" + currentMediaKey(player?.currentMediaItemIndex ?: 0)

    private fun loadBookmarks(): MutableList<Long> {
        val raw = prefs.getString(bookmarksKey(), "") ?: ""
        return raw.split(",").mapNotNull { it.toLongOrNull() }
            .sorted().toMutableList()
    }

    private fun saveBookmarks(list: List<Long>) {
        prefs.edit().putString(bookmarksKey(), list.joinToString(",")).apply()
    }

    private fun showBookmarkDialog() {
        val p = player ?: return
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.bookmark)
            .setView(ScrollView(this).apply { addView(container) })
            .setNegativeButton(R.string.close, null)
            .create()
        container.addView(panelRow(
            R.drawable.ic_add,
            "Add bookmark at ${FormatUtils.duration(p.currentPosition)}"
        ) {
            val list = loadBookmarks()
            list.add(p.currentPosition)
            saveBookmarks(list.sorted())
            toast("Bookmark saved")
            dialog.dismiss()
            showBookmarkDialog()
        })
        val bookmarks = loadBookmarks()
        if (bookmarks.isEmpty()) {
            container.addView(panelLabel("No bookmarks for this video yet"))
        }
        for (mark in bookmarks) {
            val row = panelRow(
                R.drawable.ic_bookmark, FormatUtils.duration(mark),
                "Tap to jump • long-press to delete"
            ) {
                seekAndRestore(mark, resumePlaying = true)
                dialog.dismiss()
            }
            row.setOnLongClickListener {
                val list = loadBookmarks()
                list.remove(mark)
                saveBookmarks(list)
                toast("Bookmark deleted")
                dialog.dismiss()
                showBookmarkDialog()
                true
            }
            container.addView(row)
        }
        trackDialog(dialog).show()
    }

    private fun showTutorialDialog() {
        val message = """
            • Tap: show / hide controls
            • Double-tap left / right: −10s / +10s
            • Swipe left / right: seek
            • Swipe up / down on the left: brightness
            • Swipe up / down on the right: volume
            • Pinch with two fingers: zoom in / out (50%–400%)
            • Drag while zoomed: move the video; resize button resets zoom
            • Lock button: lock controls and gestures
            • '>' button: expand all player tools
            • HW label: choose decoder
            • ⋮ menu: Audio Track, Subtitle, Network Stream and more
            • ⋮ → More: Delete, Rename, Lock (Privacy), Settings, Help
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle(R.string.tutorial)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .showTracked()
    }


    // ----- Gestures -----

    private fun setupGestures() {
        // v1.7 architecture (Option A): NO activity dispatchTouchEvent
        // interception and NO hand-rolled hit-testing. A transparent
        // touchLayer sits ABOVE PlayerView but BELOW the controls overlay.
        // Android's own dispatch gives buttons/seekbar/tool row (on top)
        // their touches first; empty-area touches fall through the
        // non-clickable overlay containers to the touch layer, which feeds
        // the gesture engine. v1.6's manual rect hit-test misclassified
        // button taps as gestures on the user's phone, so no button ever
        // received ACTION_DOWN.
        binding.playerView.isClickable = false
        binding.playerView.isFocusable = false
        binding.controlsOverlay.isClickable = false
        binding.topBar.isClickable = false
        binding.bottomBar.isClickable = false
        gestureEngine = PlayerGestureEngine(
            touchSlopPx = dp(16).toFloat(),
            callbacks = object : PlayerGestureEngine.Callbacks {
                override fun onSingleTap() {
                    controlsBeforeFirstTap = controlsVisible
                    if (prefs.getBoolean(KEY_VIDEO_AS_PLAY, false)) {
                        player?.let {
                            if (it.isPlaying) pauseManually() else playManually()
                        }
                        setControlsVisible(true)
                    } else {
                        setControlsVisible(!controlsVisible)
                    }
                }

                override fun onDoubleTapSeek(direction: Int) {
                    if (!appSettings.gestureDoubleTap) return
                    // Undo the first tap's toggle, then seek by the
                    // Settings fast-seek step (5/10/15/30s).
                    setControlsVisible(controlsBeforeFirstTap)
                    player?.let { p ->
                        seekAndRestore(
                            MediaControls.stepTarget(
                                p.currentPosition, direction, p.duration,
                                appSettings.fastSeekSeconds * 1_000L
                            ),
                            p.playWhenReady
                        )
                        showDoubleTapIndicator(direction < 0)
                        handler.postDelayed({ hideIndicator() }, 600)
                    }
                }

                override fun onSeekDrag(fraction: Float) {
                    if (!appSettings.gestureSeek) return
                    val p = player ?: return
                    val duration = p.duration
                    if (duration <= 0) return
                    val deltaMs = seekDeltaFor(fraction, duration)
                    val target = MediaControls.clampUserSeekTarget(
                        p.currentPosition + deltaMs, duration
                    )
                    val sign = if (deltaMs >= 0) "+" else "-"
                    showSeekBubble(
                        "$sign${FormatUtils.duration(abs(deltaMs))}" +
                            "   ${FormatUtils.duration(target)} / " +
                            FormatUtils.duration(duration)
                    )
                }

                override fun onSeekCommit(fraction: Float) {
                    if (!appSettings.gestureSeek) return
                    val p = player ?: return
                    val duration = p.duration
                    if (duration <= 0) return
                    val target = MediaControls.clampUserSeekTarget(
                        p.currentPosition + seekDeltaFor(fraction, duration),
                        duration
                    )
                    if (MediaControls.shouldSeek(p.currentPosition, target) ||
                        p.playbackState == Player.STATE_ENDED
                    ) {
                        seekAndRestore(target, p.playWhenReady)
                    }
                }

                override fun onBrightnessDrag(fraction: Float) {
                    if (!appSettings.gestureBrightness) return
                    val brightness =
                        (startBrightness + fraction).coerceIn(0.01f, 1f)
                    val params = window.attributes
                    params.screenBrightness = brightness
                    window.attributes = params
                    showSideSlider(
                        R.drawable.ic_brightness, (brightness * 100).toInt(), true
                    )
                }

                override fun onVolumeDrag(fraction: Float) {
                    if (!appSettings.gestureVolume) return
                    val maxVolume =
                        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    if (maxVolume <= 0) return
                    val volume = (startVolume + fraction * maxVolume)
                        .toInt().coerceIn(0, maxVolume)
                    audioManager.setStreamVolume(
                        AudioManager.STREAM_MUSIC, volume, 0
                    )
                    showSideSlider(
                        R.drawable.ic_volume, volume * 100 / maxVolume, false
                    )
                }

                override fun onDragEnd() {
                    hideIndicator()
                    hideSideSlider()
                    hideSeekBubble()
                    scheduleHide()
                }
            }
        )
        binding.touchLayer.setOnTouchListener { view, event ->
            if (inPip) return@setOnTouchListener false
            if (locked) {
                // v2.9 Kids Lock touch effect: show the lock, do nothing.
                if (appSettings.kidsLock &&
                    event.actionMasked == MotionEvent.ACTION_DOWN
                ) {
                    val now = System.currentTimeMillis()
                    if (now - lastKidsTouchAt > 700L) {
                        lastKidsTouchAt = now
                        showCenterLabel("🔒")
                    }
                }
                return@setOnTouchListener true // swallow; unlock btn is above
            }
            val w = view.width.toFloat()
            val h = view.height.toFloat()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startBrightness = currentBrightness()
                    startVolume = audioManager
                        .getStreamVolume(AudioManager.STREAM_MUSIC)
                    handler.removeCallbacks(hideRunnable)
                    pinchActive = false
                    suppressSingleTouch = false
                    panActive = false
                    panDownX = event.x; panDownY = event.y
                    panLastX = event.x; panLastY = event.y
                    // Always feed DOWN so tap / double-tap detection in
                    // the engine works zoomed or not; drags are routed
                    // below (pan while zoomed, engine gestures at fit).
                    gestureEngine?.onTouch(
                        MotionEvent.ACTION_DOWN, event.x, event.y,
                        event.eventTime, w, h
                    )
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Second finger: cancel any single-finger gesture so
                    // no tap/seek/brightness fires, then start pinch.
                    gestureEngine?.reset()
                    hideIndicator(); hideSideSlider(); hideSeekBubble()
                    pinchActive = true
                    panActive = false
                    lastPinchSpan = pinchSpan(event)
                }
                MotionEvent.ACTION_MOVE -> {
                    when {
                        pinchActive && event.pointerCount >= 2 -> {
                            val span = pinchSpan(event)
                            if (lastPinchSpan > 0f && span > 0f) {
                                zoomEngine.pinch(
                                    (event.getX(0) + event.getX(1)) / 2f,
                                    (event.getY(0) + event.getY(1)) / 2f,
                                    span / lastPinchSpan, w, h
                                )
                                applyZoom()
                                showZoomPercent()
                            }
                            lastPinchSpan = span
                        }
                        suppressSingleTouch -> Unit // finger left after pinch
                        zoomEngine.isZoomed -> {
                            // One-finger drag pans the zoomed video
                            // instead of brightness/volume/seek.
                            if (!panActive &&
                                (abs(event.x - panDownX) > dp(16) ||
                                    abs(event.y - panDownY) > dp(16))
                            ) {
                                panActive = true
                                gestureEngine?.onTouch(
                                    MotionEvent.ACTION_CANCEL, event.x, event.y,
                                    event.eventTime, w, h
                                )
                            }
                            if (panActive) {
                                zoomEngine.pan(
                                    event.x - panLastX, event.y - panLastY, w, h
                                )
                                applyZoom()
                            }
                            panLastX = event.x; panLastY = event.y
                        }
                        else -> gestureEngine?.onTouch(
                            MotionEvent.ACTION_MOVE, event.x, event.y,
                            event.eventTime, w, h
                        )
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (pinchActive) {
                        pinchActive = false
                        // Ignore the remaining finger until it lifts, so
                        // the video doesn't jump and no tap fires.
                        suppressSingleTouch = true
                        if (zoomEngine.snapToFitIfClose()) applyZoom()
                        lastZoomPercentShown = -1
                        scheduleHide()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.performClick()
                    when {
                        pinchActive || suppressSingleTouch -> Unit
                        panActive -> scheduleHide()
                        else -> gestureEngine?.onTouch(
                            MotionEvent.ACTION_UP, event.x, event.y,
                            event.eventTime, w, h
                        )
                    }
                    pinchActive = false
                    suppressSingleTouch = false
                    panActive = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    gestureEngine?.onTouch(
                        MotionEvent.ACTION_CANCEL, event.x, event.y,
                        event.eventTime, w, h
                    )
                    pinchActive = false
                    suppressSingleTouch = false
                    panActive = false
                }
            }
            true
        }
    }

    private fun pinchSpan(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** Copy zoom transform onto the video layer only (pivot 0,0). */
    private fun applyZoom() {
        val pv = binding.playerView
        pv.pivotX = 0f
        pv.pivotY = 0f
        pv.scaleX = zoomEngine.scale
        pv.scaleY = zoomEngine.scale
        pv.translationX = zoomEngine.translationX
        pv.translationY = zoomEngine.translationY
    }

    private fun resetZoom() {
        zoomEngine.reset()
        lastZoomPercentShown = -1
        applyZoom()
    }

    private fun showZoomPercent() {
        val percent = zoomEngine.percent
        if (percent == lastZoomPercentShown) return
        lastZoomPercentShown = percent
        showCenterLabel("$percent%")
    }

    private fun seekDeltaFor(fraction: Float, duration: Long): Long {
        val maxDelta = minOf(duration, MAX_SEEK_MS.toLong())
        return (fraction * maxDelta).toLong().coerceIn(-duration, duration)
    }

    private fun currentBrightness(): Float {
        val value = window.attributes.screenBrightness
        if (value in 0f..1f) return value
        return try {
            val system = Settings.System.getInt(
                contentResolver, Settings.System.SCREEN_BRIGHTNESS
            )
            (system / 255f).coerceIn(0.05f, 1f)
        } catch (e: Exception) {
            0.5f
        }
    }

    private fun hideIndicator() {
        binding.gestureIndicator.visibility = View.GONE
    }

    private fun showSeekBubble(text: String) {
        seekBubble.text = text
        seekBubble.visibility = View.VISIBLE
    }

    private fun hideSeekBubble() {
        seekBubble.visibility = View.GONE
    }

    private fun showSideSlider(iconRes: Int, percent: Int, leftSide: Boolean) {
        sideIcon.setImageResource(iconRes)
        sidePercent.text = "$percent%"
        val params = sideSlider.layoutParams as FrameLayout.LayoutParams
        params.gravity = Gravity.CENTER_VERTICAL or
            if (leftSide) Gravity.LEFT else Gravity.RIGHT
        params.leftMargin = if (leftSide) dp(18) else 0
        params.rightMargin = if (leftSide) 0 else dp(18)
        sideSlider.layoutParams = params
        val fillParams = sideFill.layoutParams
        fillParams.height = (dp(140) * percent.coerceIn(0, 100) / 100)
            .coerceAtLeast(dp(4))
        sideFill.layoutParams = fillParams
        sideSlider.visibility = View.VISIBLE
    }

    private fun hideSideSlider() {
        sideSlider.visibility = View.GONE
    }

    private fun showDoubleTapIndicator(isLeft: Boolean) {
        val indicator = binding.gestureIndicator
        val step = appSettings.fastSeekSeconds
        indicator.text = if (isLeft) "⏪  -${step}s" else "+${step}s  ⏩"
        val params = indicator.layoutParams as FrameLayout.LayoutParams
        params.gravity = Gravity.CENTER_VERTICAL or
            if (isLeft) Gravity.LEFT else Gravity.RIGHT
        params.leftMargin = if (isLeft) dp(36) else 0
        params.rightMargin = if (isLeft) 0 else dp(36)
        indicator.layoutParams = params
        indicator.visibility = View.VISIBLE
        handler.postDelayed({ hideIndicator() }, 600)
    }

    // ----- Picture-in-Picture -----

    private fun isPipAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE)
                as AppOpsManager
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                android.os.Process.myUid(), packageName
            ) == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            true // if the check itself fails, let the system decide
        }
    }

    private fun showPipPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle("Enable PIP Mode")
            .setMessage(
                "ছোট জানালায় (Picture-in-Picture) ভিডিও চালাতে " +
                    "NS. Player-কে অনুমতি দিন।\n" +
                    "Allow NS. Player to play video in a small " +
                    "Picture-in-Picture window."
            )
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("ALLOW") { _, _ ->
                try {
                    startActivity(
                        Intent(
                            "android.settings.PICTURE_IN_PICTURE_SETTINGS",
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (e2: Exception) {
                        toast("সেটিংস খোলা যায়নি / Could not open settings")
                    }
                }
            }
            .showTracked()
    }

    private fun enterPip(manual: Boolean = false) {
        if (!appSettings.pipEnabled) return
        if (!isPipAllowed()) {
            if (manual) showPipPermissionDialog()
            return
        }
        resetZoom() // PiP window always shows the full frame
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Playback continues; overlay/tool row adapt to the new size.
        // Zoom scale is kept; pan is re-clamped to the new size.
        binding.touchLayer.post {
            zoomEngine.clampPan(
                binding.touchLayer.width.toFloat(),
                binding.touchLayer.height.toFloat()
            )
            applyZoom()
        }
        buildToolRow()
        updateProgress()
        if (controlsVisible && !locked && !inPip) {
            binding.controlsOverlay.visibility = View.VISIBLE
        }
    }

    // ----- Lifecycle -----

    override fun onPause() {
        super.onPause()
        // v4.6: sensors off while away; never leave the screen dimmed.
        unregisterSleepGuardSensors()
        if (sleepGuard.onLeave() ==
            KidsSleepLogic.GuardAction.RESTORE_ONLY
        ) {
            restoreGuardDim()
        }
        saveCurrentPosition()
        if (inPip || isFinishing || closedFromNotification) return
        if (backgroundPlay) {
            // Screen off / backgrounded: keep playing with full
            // lock-screen controls (seek bar, prev/play-pause/next).
            // Started here, while still foreground, per FGS rules.
            if (player != null) PlaybackService.start(this)
        } else {
            pauseManually()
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
        // Keep the media notification while background play is on,
        // like other players; just republish fresh state.
        refreshMediaControls()
        handler.removeCallbacks(saveRunnable)
        handler.removeCallbacks(progressRunnable)
        handler.postDelayed(saveRunnable, SAVE_INTERVAL_MS)
        handler.post(progressRunnable)
        updatePlayPauseIcon()
    }

    override fun onDestroy() {
        unregisterSleepGuardSensors()
        restoreGuardDim()
        voiceControl?.destroy()
        voiceControl = null
        handler.removeCallbacksAndMessages(null)
        if (PlaybackHub.controller === mediaController) {
            PlaybackHub.controller = null
        }
        PlaybackService.stop(this)
        try {
            equalizer?.release()
        } catch (e: Exception) {
            // ignore
        }
        equalizer = null
        try {
            loudnessEnhancer?.release()
        } catch (e: Exception) {
            // ignore
        }
        loudnessEnhancer = null
        binding.playerView.player = null
        fileExecutor.shutdown()
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >=
            android.os.Build.VERSION_CODES.P
        ) {
            window.attributes.layoutInDisplayCutoutMode =
                android.view.WindowManager.LayoutParams
                    .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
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
        const val EXTRA_PATHS = "extra_paths"
        const val EXTRA_SUBTITLE_URI = "extra_subtitle_uri"
        const val EXTRA_SUBTITLE_NAME = "extra_subtitle_name"
        const val EXTRA_KIDS_MODE = "extra_kids_mode"
        const val EXTRA_START_MS = "extra_start_ms"
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_STREAM_TITLE = "stream_title"
        const val MEDIA_VIDEO = "video"
        const val MEDIA_AUDIO = "audio"

        private const val ACCENT_BLUE = 0xFF2E9BFF.toInt()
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
        private const val KEY_VOICE = "voice"
        private const val KEY_DECODER = "decoder"
        private const val KEY_SW_AUDIO = "sw_audio_decoder"
        private const val KEY_STEREO = "stereo_mode"
        private const val KEY_AV_SYNC = "av_sync_ms"
        private const val KEY_SUB_SYNC = "sub_sync_ms"
        private const val KEY_SUB_SIZE = "sub_text_size"
        private const val KEY_SUB_COLOR = "sub_text_color"
        private const val KEY_SUB_PANEL = "sub_panel"
        private const val KEY_VIDEO_AS_PLAY = "video_as_play"
        private const val KEY_SHORTCUTS = "shortcuts"
        private const val DECODER_HW = "HW"
        private const val DECODER_HW_PLUS = "HW+"
        private const val DECODER_SW = "SW"
        private val DECODER_ERROR_CODES = setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        )
        private val COLLAPSED_TOOLS = setOf(
            KEY_EQUALIZER, KEY_SPEED, KEY_SCREENSHOT, KEY_BACKGROUND, KEY_ROTATION, KEY_VOICE
        )
        private val RESIZE_LABELS = listOf(
            "FIT TO SCREEN", "CROP", "100%", "STRETCH"
        )

        private const val ROTATION_AUTO = 0
        private const val ROTATION_PORTRAIT = 1
        private const val ROTATION_LANDSCAPE = 2

        private const val SAVE_INTERVAL_MS = 5_000L
        private const val AUTO_HIDE_MS = 3_500L
        private const val MAX_SEEK_MS = 180_000f
    }
}
