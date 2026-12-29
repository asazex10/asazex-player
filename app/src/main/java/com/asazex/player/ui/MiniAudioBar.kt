package com.asazex.player.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.asazex.player.AudioPlayerActivity
import com.asazex.player.PlaybackHub
import com.asazex.player.R
import com.asazex.player.util.MovePickerLogic
import kotlin.math.abs

/**
 * v3.9 mini audio bar, reference-video system: when audio is
 * playing (or paused) in the background, a bar sits at the bottom
 * of the home / Privacy screens — music icon or artwork,
 * "Title - Artist", play/pause, playlist queue. Tap opens the
 * audio player; swipe sideways or the ✕ stops playback.
 * Video playback never shows this bar (snapshot.isAudio gate).
 */
class MiniAudioBar(
    private val activity: Activity,
    /** Extra bottom margin, e.g. above the selection toolbar. */
    private val bottomMarginDp: () -> Int = { 0 },
    private val onVisibilityChanged: (Boolean) -> Unit = {},
    /** Extra gate, e.g. Privacy unlocked. */
    private val visibleGate: () -> Boolean = { true }
) {
    private var bar: LinearLayout? = null
    private var artView: ImageView? = null
    private var titleView: TextView? = null
    private var playPauseView: ImageView? = null
    private var lastVisible: Boolean = false
    private var lastTitle: String = ""
    private var lastPlaying: Boolean? = null

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    fun attach(root: FrameLayout) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#14202F"))
            setPadding(dp(12), dp(8), dp(4), dp(8))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        artView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_music)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        titleView = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        playPauseView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_play)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            isClickable = true
            isFocusable = true
            contentDescription = "Play/Pause"
            setOnClickListener { PlaybackHub.controller?.togglePlayPause() }
        }
        val queueButton = ImageView(activity).apply {
            setImageResource(R.drawable.ic_playlist)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            isClickable = true
            isFocusable = true
            contentDescription = "Playlist"
            setOnClickListener { showQueue() }
        }
        val closeButton = ImageView(activity).apply {
            setImageResource(R.drawable.ic_close)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            isClickable = true
            isFocusable = true
            contentDescription = "Stop"
            setOnClickListener { stopPlayback() }
        }
        container.addView(artView)
        container.addView(titleView)
        container.addView(playPauseView)
        container.addView(queueButton)
        container.addView(closeButton)

        // Tap opens the audio player; sideways swipe dismisses.
        var downX = 0f
        var downY = 0f
        container.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    when {
                        MovePickerLogic.swipeDismissed(dx, dp(72).toFloat()) &&
                            abs(dx) > abs(dy) -> stopPlayback()
                        abs(dx) < dp(12) && abs(dy) < dp(12) ->
                            openAudioPlayer()
                    }
                    view.performClick()
                    true
                }
                else -> true
            }
        }
        root.addView(container)
        bar = container
        refresh()
    }

    /** Start/stop the light refresh loop with the host lifecycle. */
    fun onResume() {
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun onPause() {
        handler.removeCallbacks(tick)
    }

    fun refresh() {
        val container = bar ?: return
        val snapshot = try {
            PlaybackHub.controller?.snapshot()
        } catch (e: Exception) {
            null
        }
        val show = snapshot != null && snapshot.isAudio && visibleGate()
        if (!show) {
            if (lastVisible) {
                container.visibility = View.GONE
                lastVisible = false
                lastTitle = ""
                lastPlaying = null
                onVisibilityChanged(false)
            }
            return
        }
        val title = MovePickerLogic.miniBarTitle(snapshot.title, snapshot.text)
        if (title != lastTitle) {
            lastTitle = title
            titleView?.text = title
            val artwork = snapshot.artwork
            if (artwork != null) {
                artView?.setImageBitmap(artwork)
            } else {
                artView?.setImageResource(R.drawable.ic_music)
            }
        }
        if (snapshot.isPlaying != lastPlaying) {
            lastPlaying = snapshot.isPlaying
            playPauseView?.setImageResource(
                if (snapshot.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
        }
        val params = container.layoutParams as FrameLayout.LayoutParams
        val margin = dp(bottomMarginDp())
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            container.layoutParams = params
        }
        if (!lastVisible) {
            container.visibility = View.VISIBLE
            lastVisible = true
            onVisibilityChanged(true)
        }
    }

    private fun openAudioPlayer() {
        // The existing audio screen is still in the task stack;
        // bring it forward instead of starting a second player.
        activity.startActivity(
            Intent(activity, AudioPlayerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        )
    }

    private fun showQueue() {
        val controller = PlaybackHub.controller ?: return
        val titles = try {
            controller.queueTitles()
        } catch (e: Exception) {
            emptyList()
        }
        if (titles.isEmpty()) {
            openAudioPlayer()
            return
        }
        val current = try {
            controller.queueIndex()
        } catch (e: Exception) {
            -1
        }
        AlertDialog.Builder(activity)
            .setTitle("Playlist")
            .setSingleChoiceItems(titles.toTypedArray(), current) { dialog, which ->
                controller.playQueueIndex(which)
                dialog.dismiss()
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    private fun stopPlayback() {
        try {
            PlaybackHub.controller?.close()
        } catch (e: Exception) {
            // Already gone; the next refresh hides the bar.
        }
        refresh()
    }

    companion object {
        private const val TICK_MS = 700L
    }
}
