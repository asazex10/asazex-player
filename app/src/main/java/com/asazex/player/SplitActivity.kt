package com.asazex.player

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.SplitLogic

/**
 * v4.3 two videos at once (দুই ভিডিও একসাথে). Existing design is
 * unchanged: same shell as Clip/Tools, same dark style. Portrait
 * stacks the videos top/bottom, landscape side by side.
 *
 * Each pane has its own play/pause, seek bar and speaker button.
 * Only one soundtrack is audible at a time: tapping a pane brings
 * the sound to it, the other pane shows the mute icon. The swap
 * button trades the panes' places. Both players pause when the
 * screen leaves and are released on destroy.
 *
 * Limit, said plainly: two big videos (4K + 4K) can lag or fail
 * on a weak phone, because the phone must decode both at once.
 * A pane that cannot play shows a message and the other keeps
 * playing.
 */
class SplitActivity : AppCompatActivity() {

    private class Pane(
        val root: LinearLayout,
        val frame: View,
        val video: VideoView,
        val name: TextView,
        val soundIcon: ImageView,
        val playButton: ImageButton,
        val seek: SeekBar,
        val time: TextView,
        val muteButton: ImageButton
    ) {
        var uri: Uri? = null
        var title: String = ""
        var totalMs: Long = 0L
        var prepared: Boolean = false
        var wantPlaying: Boolean = true
        var player: MediaPlayer? = null
        var scrubbing: Boolean = false
    }

    private lateinit var panes: List<Pane>
    private var audio: SplitLogic.AudioState = SplitLogic.initialAudio()
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            panes.forEach { pane ->
                if (pane.prepared && !pane.scrubbing) {
                    val pos = pane.video.currentPosition.toLong()
                    pane.seek.progress = SplitLogic.progressFor(pos, pane.totalMs)
                    pane.time.text =
                        FormatUtils.duration(pos) + " / " +
                            FormatUtils.duration(pane.totalMs)
                }
            }
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_split)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )

        val firstUri = intent.getStringExtra(EXTRA_URI_1)?.let { Uri.parse(it) }
        val secondUri = intent.getStringExtra(EXTRA_URI_2)?.let { Uri.parse(it) }
        if (firstUri == null || secondUri == null) {
            Toast.makeText(this, "ভিডিও পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        panes = listOf(paneViews(1), paneViews(2))
        setupPanesOrientation()
        findViewById<ImageButton>(R.id.splitBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.splitClose).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.splitSwap).setOnClickListener { swapPanes() }

        loadPane(
            SplitLogic.PANE_FIRST, firstUri,
            intent.getStringExtra(EXTRA_TITLE_1).orEmpty(),
            intent.getLongExtra(EXTRA_DURATION_1, 0L)
        )
        loadPane(
            SplitLogic.PANE_SECOND, secondUri,
            intent.getStringExtra(EXTRA_TITLE_2).orEmpty(),
            intent.getLongExtra(EXTRA_DURATION_2, 0L)
        )
        applyAudio()
        handler.post(tick)
    }

    private fun paneViews(n: Int): Pane {
        fun <T : View> id(name: String): T {
            @Suppress("UNCHECKED_CAST")
            return findViewById(
                resources.getIdentifier(name, "id", packageName)
            ) as T
        }
        return Pane(
            root = id("splitPane$n"),
            frame = id("splitFrame$n"),
            video = id("splitVideo$n"),
            name = id("splitName$n"),
            soundIcon = id("splitSoundIcon$n"),
            playButton = id("splitPlay$n"),
            seek = id("splitSeek$n"),
            time = id("splitTime$n"),
            muteButton = id("splitMute$n")
        )
    }

    /** Portrait top/bottom, landscape left/right (SplitLogic). */
    private fun setupPanesOrientation() {
        val metrics = resources.displayMetrics
        val mode = SplitLogic.layoutFor(metrics.widthPixels, metrics.heightPixels)
        val container = findViewById<LinearLayout>(R.id.splitPanes)
        val divider = findViewById<View>(R.id.splitDivider)
        val density = metrics.density
        if (mode == SplitLogic.LayoutMode.LEFT_RIGHT) {
            container.orientation = LinearLayout.HORIZONTAL
            divider.layoutParams = LinearLayout.LayoutParams(
                (2 * density).toInt(), LinearLayout.LayoutParams.MATCH_PARENT
            )
            panes.forEach { pane ->
                pane.root.layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
                )
            }
        } else {
            container.orientation = LinearLayout.VERTICAL
            divider.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (2 * density).toInt()
            )
            panes.forEach { pane ->
                pane.root.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::panes.isInitialized) setupPanesOrientation()
    }

    private fun loadPane(index: Int, uri: Uri, title: String, durationMs: Long) {
        val pane = panes[index]
        pane.uri = uri
        pane.title = title
        pane.totalMs = durationMs
        pane.prepared = false
        pane.wantPlaying = true
        pane.name.text = title
        pane.seek.max = SplitLogic.SLIDER_MAX
        pane.seek.progress = 0
        pane.time.text =
            FormatUtils.duration(0) + " / " + FormatUtils.duration(durationMs)
        updatePlayIcon(pane)

        pane.frame.setOnClickListener {
            audio = SplitLogic.onTapPane(audio, index)
            applyAudio()
        }
        pane.playButton.setOnClickListener { togglePlay(index) }
        pane.muteButton.setOnClickListener {
            audio = SplitLogic.onToggleMute(audio, index)
            applyAudio()
        }
        pane.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ms = SplitLogic.msForProgress(progress, pane.totalMs)
                pane.time.text =
                    FormatUtils.duration(ms) + " / " +
                        FormatUtils.duration(pane.totalMs)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                pane.scrubbing = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                pane.scrubbing = false
                val ms = SplitLogic.clampSeek(
                    SplitLogic.msForProgress(bar?.progress ?: 0, pane.totalMs),
                    pane.totalMs
                )
                if (pane.prepared) pane.video.seekTo(ms.toInt())
            }
        })

        pane.video.apply {
            setVideoURI(uri)
            setOnPreparedListener { player ->
                pane.player = player
                pane.prepared = true
                if (pane.totalMs <= 0L) {
                    pane.totalMs = player.duration.toLong().coerceAtLeast(0L)
                }
                applyAudio()
                if (pane.wantPlaying) start() else pause()
                updatePlayIcon(pane)
            }
            setOnErrorListener { _, _, _ ->
                pane.prepared = false
                pane.wantPlaying = false
                updatePlayIcon(pane)
                Toast.makeText(
                    this@SplitActivity,
                    "একটা ভিডিও চালানো যাচ্ছে না: " + pane.title,
                    Toast.LENGTH_LONG
                ).show()
                true
            }
            setOnCompletionListener {
                pane.wantPlaying = false
                updatePlayIcon(pane)
            }
        }
    }

    private fun togglePlay(index: Int) {
        val pane = panes[index]
        if (!pane.prepared) {
            Toast.makeText(this, "ভিডিও তৈরি হচ্ছে, একটু অপেক্ষা করো", Toast.LENGTH_SHORT)
                .show()
            return
        }
        if (pane.video.isPlaying) {
            pane.video.pause()
            pane.wantPlaying = false
        } else {
            // Restart from the beginning when it had finished.
            if (pane.totalMs > 0 &&
                pane.video.currentPosition >= pane.totalMs - 300
            ) {
                pane.video.seekTo(0)
            }
            pane.video.start()
            pane.wantPlaying = true
        }
        updatePlayIcon(pane)
    }

    private fun updatePlayIcon(pane: Pane) {
        pane.playButton.setImageResource(
            if (pane.wantPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    /** One soundtrack at a time; the silent pane shows mute. */
    private fun applyAudio() {
        if (!::panes.isInitialized) return
        panes.forEachIndexed { index, pane ->
            val volume = audio.volumeFor(index)
            try {
                pane.player?.setVolume(volume, volume)
            } catch (e: Exception) {
                // Player released mid-change; icon still updates.
            }
            val audible = audio.isAudible(index)
            pane.soundIcon.setImageResource(
                if (audible) R.drawable.ic_volume else R.drawable.ic_mute
            )
            pane.muteButton.setImageResource(
                if (audible) R.drawable.ic_volume else R.drawable.ic_mute
            )
        }
    }

    /** Swap the two videos' places, keeping positions and sound. */
    private fun swapPanes() {
        val first = panes[SplitLogic.PANE_FIRST]
        val second = panes[SplitLogic.PANE_SECOND]
        val firstUri = first.uri ?: return
        val secondUri = second.uri ?: return
        val firstTitle = first.title
        val secondTitle = second.title
        val firstTotal = first.totalMs
        val secondTotal = second.totalMs
        val firstPos = if (first.prepared) first.video.currentPosition else 0
        val secondPos = if (second.prepared) second.video.currentPosition else 0
        val firstPlaying = first.wantPlaying
        val secondPlaying = second.wantPlaying

        audio = SplitLogic.onSwap(audio)
        loadPane(SplitLogic.PANE_FIRST, secondUri, secondTitle, secondTotal)
        loadPane(SplitLogic.PANE_SECOND, firstUri, firstTitle, firstTotal)
        panes[SplitLogic.PANE_FIRST].wantPlaying = secondPlaying
        panes[SplitLogic.PANE_SECOND].wantPlaying = firstPlaying
        // Restore positions once each pane is prepared again.
        seekWhenPrepared(SplitLogic.PANE_FIRST, secondPos)
        seekWhenPrepared(SplitLogic.PANE_SECOND, firstPos)
        applyAudio()
        Toast.makeText(this, "উপর-নিচ বদলে গেছে", Toast.LENGTH_SHORT).show()
    }

    private fun seekWhenPrepared(index: Int, positionMs: Int) {
        if (positionMs <= 0) return
        val pane = panes[index]
        var attempts = 0
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isDestroyed) return
                if (pane.prepared) {
                    pane.video.seekTo(positionMs)
                } else if (++attempts < 25) {
                    handler.postDelayed(this, 200)
                }
            }
        }, 200)
    }

    override fun onPause() {
        super.onPause()
        if (::panes.isInitialized) {
            panes.forEach { pane ->
                if (pane.prepared && pane.video.isPlaying) pane.video.pause()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::panes.isInitialized) {
            panes.forEach { pane ->
                if (pane.prepared && pane.wantPlaying && !pane.video.isPlaying) {
                    pane.video.start()
                }
                updatePlayIcon(pane)
            }
            applyAudio()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (::panes.isInitialized) {
            panes.forEach { pane ->
                try {
                    pane.video.stopPlayback()
                } catch (e: Exception) {
                    // Already released.
                }
                pane.player = null
                pane.prepared = false
            }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URI_1 = "extra_split_uri_1"
        const val EXTRA_TITLE_1 = "extra_split_title_1"
        const val EXTRA_DURATION_1 = "extra_split_duration_1"
        const val EXTRA_URI_2 = "extra_split_uri_2"
        const val EXTRA_TITLE_2 = "extra_split_title_2"
        const val EXTRA_DURATION_2 = "extra_split_duration_2"

        fun intent(
            context: Context,
            firstUri: Uri,
            firstTitle: String,
            firstDurationMs: Long,
            secondUri: Uri,
            secondTitle: String,
            secondDurationMs: Long
        ): Intent = Intent(context, SplitActivity::class.java).apply {
            putExtra(EXTRA_URI_1, firstUri.toString())
            putExtra(EXTRA_TITLE_1, firstTitle)
            putExtra(EXTRA_DURATION_1, firstDurationMs)
            putExtra(EXTRA_URI_2, secondUri.toString())
            putExtra(EXTRA_TITLE_2, secondTitle)
            putExtra(EXTRA_DURATION_2, secondDurationMs)
        }
    }
}
