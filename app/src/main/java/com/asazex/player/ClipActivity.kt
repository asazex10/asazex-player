package com.asazex.player

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.util.ClipLogic
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.VideoFileTools
import java.util.concurrent.Executors

/**
 * v4.2 clip cutting screen, reached from the existing video menu
 * (gallery, player Cut cell, Privacy item menu). Existing design is
 * unchanged: same shell as Settings/Tools, same blue buttons.
 *
 * Preview plays only the chosen part. Saving remuxes (copies the
 * compressed samples, no re-encode) into Movies/NS Player Clips;
 * the original is never touched. The real start snaps to the
 * keyframe at or before the chosen start, which the note on screen
 * says plainly. A clip cut from Privacy lands in the gallery,
 * outside Privacy — the screen warns about that before saving.
 */
class ClipActivity : AppCompatActivity() {

    private lateinit var clipPreview: VideoView
    private lateinit var clipPreviewTime: TextView
    private lateinit var clipStartSlider: SeekBar
    private lateinit var clipEndSlider: SeekBar
    private lateinit var clipStartTime: TextView
    private lateinit var clipEndTime: TextView
    private lateinit var clipDuration: TextView
    private lateinit var clipPlayButton: TextView
    private lateinit var clipSaveButton: TextView
    private lateinit var clipShareButton: TextView
    private lateinit var clipProgress: ProgressBar
    private lateinit var clipStatus: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var sourceUri: Uri? = null
    private var sourceTitle: String = ""
    private var totalMs: Long = 0L
    private var range = ClipLogic.Range(0L, 0L)
    private var prepared = false
    private var playingSelection = false
    private var saving = false
    private var savedClipUri: Uri? = null

    private val previewTick = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val preview: VideoView = clipPreview
            if (prepared) {
                clipPreviewTime.text =
                    FormatUtils.duration(preview.currentPosition.toLong()) +
                        " / " + FormatUtils.duration(totalMs)
                if (playingSelection &&
                    preview.currentPosition >= range.endMs - 60
                ) {
                    preview.pause()
                    playingSelection = false
                    updatePlayButton()
                }
            }
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clip)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        clipPreview = findViewById(R.id.clipPreview)
        clipPreviewTime = findViewById(R.id.clipPreviewTime)
        clipStartSlider = findViewById(R.id.clipStartSlider)
        clipEndSlider = findViewById(R.id.clipEndSlider)
        clipStartTime = findViewById(R.id.clipStartTime)
        clipEndTime = findViewById(R.id.clipEndTime)
        clipDuration = findViewById(R.id.clipDuration)
        clipPlayButton = findViewById(R.id.clipPlayButton)
        clipSaveButton = findViewById(R.id.clipSaveButton)
        clipShareButton = findViewById(R.id.clipShareButton)
        clipProgress = findViewById(R.id.clipProgress)
        clipStatus = findViewById(R.id.clipStatus)

        sourceUri = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        sourceTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        totalMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
        val fromVault = intent.getBooleanExtra(EXTRA_FROM_VAULT, false)

        findViewById<ImageButton>(R.id.clipBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.clipVideoName).text = sourceTitle
        if (fromVault) findViewById<TextView>(R.id.clipVaultNote).visibility = View.VISIBLE

        val uri = sourceUri
        if (uri == null) {
            Toast.makeText(this, "ভিডিও পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        range = ClipLogic.clampRange(0L, totalMs, totalMs)
        setupSliders()
        updateLabels()

        clipPreview.apply {
            setVideoURI(uri)
            setOnPreparedListener { player ->
                prepared = true
                if (totalMs <= 0L) {
                    // Player menu / Privacy may not know the duration.
                    totalMs = player.duration.toLong().coerceAtLeast(0L)
                    range = ClipLogic.clampRange(range.startMs, totalMs, totalMs)
                    setupSliders()
                }
                seekTo(range.startMs.toInt())
                updateLabels()
            }
            setOnErrorListener { _, _, _ ->
                Toast.makeText(
                    this@ClipActivity,
                    "এই ভিডিওর প্রিভিউ চালানো যাচ্ছে না, তবু স্লাইডার টেনে ক্লিপ সেভ করা যাবে।",
                    Toast.LENGTH_LONG
                ).show()
                true
            }
            setOnCompletionListener {
                playingSelection = false
                updatePlayButton()
            }
        }

        clipPlayButton.setOnClickListener { togglePlaySelection() }
        clipSaveButton.setOnClickListener { saveClip() }
        clipShareButton.setOnClickListener { shareClip() }
        handler.post(previewTick)
    }

    private fun setupSliders() {
        clipStartSlider.max = ClipLogic.SLIDER_MAX
        clipEndSlider.max = ClipLogic.SLIDER_MAX
        clipStartSlider.progress = ClipLogic.progressFor(range.startMs, totalMs)
        clipEndSlider.progress = ClipLogic.progressFor(range.endMs, totalMs)
        clipStartSlider.setOnSeekBarChangeListener(sliderListener(isStart = true))
        clipEndSlider.setOnSeekBarChangeListener(sliderListener(isStart = false))
    }

    private fun sliderListener(isStart: Boolean) =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || totalMs <= 0L) return
                val ms = ClipLogic.msForProgress(progress, totalMs)
                range = if (isStart) {
                    ClipLogic.withStart(range, ms, totalMs)
                } else {
                    ClipLogic.withEnd(range, ms, totalMs)
                }
                // Keep both thumbs on the clamped range.
                clipStartSlider.progress =
                    ClipLogic.progressFor(range.startMs, totalMs)
                clipEndSlider.progress =
                    ClipLogic.progressFor(range.endMs, totalMs)
                updateLabels()
                if (prepared && !playingSelection) {
                    clipPreview.seekTo(
                        (if (isStart) range.startMs else range.endMs).toInt()
                    )
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                if (playingSelection) {
                    clipPreview.pause()
                    playingSelection = false
                    updatePlayButton()
                }
            }

            override fun onStopTrackingTouch(bar: SeekBar?) { /* labels already live */ }
        }

    private fun updateLabels() {
        clipStartTime.text = FormatUtils.duration(range.startMs)
        clipEndTime.text = FormatUtils.duration(range.endMs)
        clipDuration.text =
            "ক্লিপের দৈর্ঘ্য: " + FormatUtils.duration(range.durationMs)
        updatePlayButton()
    }

    private fun updatePlayButton() {
        clipPlayButton.text =
            if (playingSelection) "❚❚ থামাও" else "▶ বাছাই করা অংশ চালাও"
    }

    private fun togglePlaySelection() {
        val preview = clipPreview
        if (playingSelection) {
            preview.pause()
            playingSelection = false
        } else {
            if (!prepared) {
                Toast.makeText(this, "ভিডিও তৈরি হচ্ছে, একটু অপেক্ষা করো", Toast.LENGTH_SHORT)
                    .show()
                return
            }
            preview.seekTo(range.startMs.toInt())
            preview.start()
            playingSelection = true
        }
        updatePlayButton()
    }

    private fun saveClip() {
        if (saving) return
        val uri = sourceUri ?: return
        if (!ClipLogic.isValid(range, totalMs)) {
            Toast.makeText(
                this, "ক্লিপটা খুব ছোট, আরেকটু লম্বা অংশ বাছো", Toast.LENGTH_LONG
            ).show()
            return
        }
        saving = true
        playingSelection = false
        clipPreview.pause()
        updatePlayButton()
        clipSaveButton.isEnabled = false
        clipShareButton.visibility = View.GONE
        savedClipUri = null
        clipProgress.visibility = View.VISIBLE
        clipProgress.progress = 0
        clipStatus.text = "ক্লিপ সেভ হচ্ছে… 0%"
        val chosen = range
        executor.execute {
            try {
                val result = VideoFileTools.trimClip(
                    this, uri, sourceTitle, chosen.startMs, chosen.endMs
                ) { percent ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        clipProgress.progress = percent
                        clipStatus.text = "ক্লিপ সেভ হচ্ছে… $percent%"
                    }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    saving = false
                    clipSaveButton.isEnabled = true
                    clipProgress.progress = 100
                    savedClipUri = result.uri
                    clipStatus.text =
                        "হয়ে গেছে। ক্লিপ সেভ হয়েছে Movies / NS Player Clips ফোল্ডারে: " +
                            result.displayName
                    clipShareButton.visibility = View.VISIBLE
                    Toast.makeText(this, "ক্লিপ সেভ হয়েছে", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    saving = false
                    clipSaveButton.isEnabled = true
                    clipProgress.visibility = View.GONE
                    clipStatus.text =
                        "ক্লিপ সেভ হয়নি: " + (e.message ?: "error") +
                            "\nএই ফাইলের ধরন ক্লিপে বদলানো যাচ্ছে না হতে পারে। আসল ভিডিও ঠিক আছে।"
                }
            }
        }
    }

    private fun shareClip() {
        val uri = savedClipUri ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "ক্লিপ শেয়ার করো"))
    }

    override fun onPause() {
        super.onPause()
        if (playingSelection) {
            clipPreview.pause()
            playingSelection = false
            updatePlayButton()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(previewTick)
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URI = "extra_clip_uri"
        const val EXTRA_TITLE = "extra_clip_title"
        const val EXTRA_DURATION_MS = "extra_clip_duration_ms"
        const val EXTRA_FROM_VAULT = "extra_clip_from_vault"

        fun intent(
            context: android.content.Context,
            uri: Uri,
            title: String,
            durationMs: Long,
            fromVault: Boolean = false
        ): Intent = Intent(context, ClipActivity::class.java).apply {
            putExtra(EXTRA_URI, uri.toString())
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_DURATION_MS, durationMs)
            putExtra(EXTRA_FROM_VAULT, fromVault)
        }
    }
}
