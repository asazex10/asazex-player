package com.asazex.player

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.GifLogic
import com.asazex.player.util.VideoFileTools
import java.util.concurrent.Executors

/**
 * v4.5 GIF বানাও screen, reached from the existing video menu
 * (gallery and Privacy item menu). Existing design is unchanged:
 * same shell as Clip/Tools, same blue buttons.
 *
 * Pick a start, a length (2–10 seconds) and a width (320/480);
 * the GIF is encoded on the phone (pure Kotlin, free) and saved
 * to Pictures/NS Player GIFs. A GIF made from Privacy lands in
 * the gallery, outside Privacy — the screen warns before saving.
 */
class GifActivity : AppCompatActivity() {

    private lateinit var gifPreview: ImageView
    private lateinit var gifPreviewTime: TextView
    private lateinit var gifStartSlider: SeekBar
    private lateinit var gifStartTime: TextView
    private lateinit var gifLengthSlider: SeekBar
    private lateinit var gifLengthTime: TextView
    private lateinit var gifSummary: TextView
    private lateinit var gifWidthSmall: TextView
    private lateinit var gifWidthLarge: TextView
    private lateinit var gifSaveButton: TextView
    private lateinit var gifShareButton: TextView
    private lateinit var gifProgress: ProgressBar
    private lateinit var gifStatus: TextView
    private val executor = Executors.newSingleThreadExecutor()

    private var sourceUri: Uri? = null
    private var sourceTitle: String = ""
    private var totalMs: Long = 0L
    private var startMs: Long = 0L
    private var lengthSec: Int = 5
    private var width: Int = GifLogic.WIDTH_LARGE
    private var saving = false
    private var savedGifUri: Uri? = null
    private var previewRequest = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gif)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        gifPreview = findViewById(R.id.gifPreview)
        gifPreviewTime = findViewById(R.id.gifPreviewTime)
        gifStartSlider = findViewById(R.id.gifStartSlider)
        gifStartTime = findViewById(R.id.gifStartTime)
        gifLengthSlider = findViewById(R.id.gifLengthSlider)
        gifLengthTime = findViewById(R.id.gifLengthTime)
        gifSummary = findViewById(R.id.gifSummary)
        gifWidthSmall = findViewById(R.id.gifWidthSmall)
        gifWidthLarge = findViewById(R.id.gifWidthLarge)
        gifSaveButton = findViewById(R.id.gifSaveButton)
        gifShareButton = findViewById(R.id.gifShareButton)
        gifProgress = findViewById(R.id.gifProgress)
        gifStatus = findViewById(R.id.gifStatus)

        sourceUri = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        sourceTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        totalMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
        val fromVault = intent.getBooleanExtra(EXTRA_FROM_VAULT, false)

        findViewById<ImageButton>(R.id.gifBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.gifVideoName).text = sourceTitle
        if (fromVault) findViewById<TextView>(R.id.gifVaultNote).visibility = View.VISIBLE

        val uri = sourceUri
        if (uri == null) {
            Toast.makeText(this, "ভিডিও পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setupSliders()
        updateLabels()
        updateWidthButtons()
        gifWidthSmall.setOnClickListener {
            width = GifLogic.WIDTH_SMALL; updateWidthButtons(); updateLabels()
        }
        gifWidthLarge.setOnClickListener {
            width = GifLogic.WIDTH_LARGE; updateWidthButtons(); updateLabels()
        }
        gifSaveButton.setOnClickListener { saveGif() }
        gifShareButton.setOnClickListener { shareGif() }

        // Duration may be unknown (Privacy); read it, then refresh.
        if (totalMs <= 0L) {
            executor.execute {
                val info = try {
                    VideoFileTools.videoInfo(this, uri)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (info != null && info.durationMs > 0) {
                        totalMs = info.durationMs
                        startMs = GifLogic.clampStartMs(startMs, totalMs)
                        setupSliders()
                        updateLabels()
                    }
                    loadPreview()
                }
            }
        } else {
            loadPreview()
        }
    }

    private fun setupSliders() {
        gifStartSlider.max = GifLogic.SLIDER_MAX
        gifStartSlider.progress = GifLogic.progressFor(startMs, totalMs)
        gifStartSlider.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar?, progress: Int, fromUser: Boolean
                ) {
                    if (!fromUser || totalMs <= 0L) return
                    startMs = GifLogic.clampStartMs(
                        GifLogic.msForProgress(progress, totalMs), totalMs
                    )
                    gifStartSlider.progress =
                        GifLogic.progressFor(startMs, totalMs)
                    updateLabels()
                }

                override fun onStartTrackingTouch(bar: SeekBar?) { }
                override fun onStopTrackingTouch(bar: SeekBar?) = loadPreview()
            }
        )
        gifLengthSlider.max =
            GifLogic.MAX_LENGTH_SEC - GifLogic.MIN_LENGTH_SEC
        gifLengthSlider.progress = lengthSec - GifLogic.MIN_LENGTH_SEC
        gifLengthSlider.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar?, progress: Int, fromUser: Boolean
                ) {
                    if (!fromUser) return
                    lengthSec = GifLogic.clampLengthSec(
                        progress + GifLogic.MIN_LENGTH_SEC
                    )
                    updateLabels()
                }

                override fun onStartTrackingTouch(bar: SeekBar?) { }
                override fun onStopTrackingTouch(bar: SeekBar?) { }
            }
        )
    }

    private fun updateLabels() {
        gifStartTime.text = FormatUtils.duration(startMs)
        gifLengthTime.text = "$lengthSec সেকেন্ড"
        val effective = GifLogic.effectiveLengthMs(startMs, lengthSec, totalMs)
        gifSummary.text = "GIF হবে " + FormatUtils.duration(effective) +
            " লম্বা, মাপ $width"
        gifPreviewTime.text = FormatUtils.duration(startMs) +
            if (totalMs > 0) " / " + FormatUtils.duration(totalMs) else ""
    }

    private fun updateWidthButtons() {
        gifWidthSmall.alpha = if (width == GifLogic.WIDTH_SMALL) 1f else 0.45f
        gifWidthLarge.alpha = if (width == GifLogic.WIDTH_LARGE) 1f else 0.45f
    }

    private fun loadPreview() {
        val uri = sourceUri ?: return
        val request = ++previewRequest
        val atMs = startMs
        executor.execute {
            val bitmap = VideoFileTools.gifPreviewFrame(this, uri, atMs, 480)
            runOnUiThread {
                if (isDestroyed || request != previewRequest) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }
                if (bitmap != null) gifPreview.setImageBitmap(bitmap)
            }
        }
    }

    private fun saveGif() {
        if (saving) return
        val uri = sourceUri ?: return
        saving = true
        gifSaveButton.isEnabled = false
        gifShareButton.visibility = View.GONE
        savedGifUri = null
        gifProgress.visibility = View.VISIBLE
        gifProgress.progress = 0
        gifStatus.text = "GIF বানানো হচ্ছে… 0%"
        val chosenStart = startMs
        val chosenLength = lengthSec
        val chosenWidth = width
        executor.execute {
            try {
                val result = VideoFileTools.makeGif(
                    this, uri, sourceTitle,
                    chosenStart, chosenLength, chosenWidth
                ) { percent ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        gifProgress.progress = percent
                        gifStatus.text = "GIF বানানো হচ্ছে… $percent%"
                    }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    saving = false
                    gifSaveButton.isEnabled = true
                    gifProgress.progress = 100
                    savedGifUri = result.uri
                    gifStatus.text =
                        "হয়ে গেছে। GIF সেভ হয়েছে Pictures / NS Player GIFs ফোল্ডারে: " +
                            result.displayName + " (" +
                            FormatUtils.fileSize(result.sizeBytes) + ")"
                    gifShareButton.visibility = View.VISIBLE
                    Toast.makeText(this, "GIF সেভ হয়েছে", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    saving = false
                    gifSaveButton.isEnabled = true
                    gifProgress.visibility = View.GONE
                    gifStatus.text =
                        "GIF বানানো যায়নি: " + (e.message ?: "error") +
                            "\nআসল ভিডিও ঠিক আছে।"
                }
            }
        }
    }

    private fun shareGif() {
        val uri = savedGifUri ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/gif"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "GIF শেয়ার করো"))
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URI = "extra_gif_uri"
        const val EXTRA_TITLE = "extra_gif_title"
        const val EXTRA_DURATION_MS = "extra_gif_duration_ms"
        const val EXTRA_FROM_VAULT = "extra_gif_from_vault"

        fun intent(
            context: android.content.Context,
            uri: Uri,
            title: String,
            durationMs: Long,
            fromVault: Boolean = false
        ): Intent = Intent(context, GifActivity::class.java).apply {
            putExtra(EXTRA_URI, uri.toString())
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_DURATION_MS, durationMs)
            putExtra(EXTRA_FROM_VAULT, fromVault)
        }
    }
}
