package com.asazex.player.util

import kotlin.math.abs

/**
 * Pure (no Android UI) logic for seeking and for the lock-screen /
 * background media controls, kept separate so it can be unit-tested
 * without a device.
 *
 * Seek-stall background (v2.0): ExoPlayer's default SeekParameters.EXACT
 * forces the decoder to decode-and-discard from the previous keyframe to
 * the exact dragged frame. On files with sparse keyframes (many
 * WhatsApp/downloaded MP4s) that can freeze playback for seconds after
 * even a small drag. We therefore seek with a tolerance window: the
 * player lands on the closest keyframe within [SEEK_TOLERANCE_MS] of
 * the target, which resumes almost immediately. Trade-off: playback may
 * resume up to that many milliseconds before/after the exact dragged
 * point. Only when no keyframe exists inside the window does it fall
 * back to an exact seek.
 */
object MediaControls {

    /** Keyframe tolerance window for user seeks, each side of target. */
    const val SEEK_TOLERANCE_MS = 4_000L

    /**
     * A drag that lands within this distance of the current position is
     * not worth a decoder flush; skipping it keeps playback running
     * instead of stalling for a near-zero move.
     */
    const val SEEK_DEADBAND_MS = 750L

    /** Double-tap / fast-forward / rewind step. */
    const val SEEK_STEP_MS = 10_000L

    fun clampSeekTarget(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0) targetMs.coerceIn(0L, durationMs)
        else targetMs.coerceAtLeast(0L)

    /** True when a seek to [targetMs] is far enough to be worth doing. */
    fun shouldSeek(currentMs: Long, targetMs: Long): Boolean =
        abs(targetMs - currentMs) >= SEEK_DEADBAND_MS

    fun stepTarget(currentMs: Long, direction: Int, durationMs: Long): Long =
        clampSeekTarget(currentMs + direction * SEEK_STEP_MS, durationMs)

    // ----- v3.7 full-screen fit -----

    enum class FitDecision { FIT, ZOOM_CROP, FILL_STRETCH }

    /**
     * Default "FIT TO SCREEN" must fill the screen: plain FIT leaves a
     * big empty band at the top/bottom of a tall phone for a 9:16
     * video (user complaint). When the aspect mismatch is modest
     * (crop loses at most ~30% of one side) zoom-crop to fill the
     * whole screen; for extreme mismatches (e.g. 21:9 film on a
     * portrait phone) keep FIT so nothing important is cut off.
     * Explicit user modes: 1=CROP always zoom, 3=STRETCH always fill,
     * 2=100% plain fit.
     */
    fun fitDecision(
        resizeIndex: Int,
        videoWidth: Int,
        videoHeight: Int,
        screenWidth: Int,
        screenHeight: Int
    ): FitDecision = when (resizeIndex) {
        1 -> FitDecision.ZOOM_CROP
        3 -> FitDecision.FILL_STRETCH
        2 -> FitDecision.FIT
        else -> {
            if (videoWidth <= 0 || videoHeight <= 0 ||
                screenWidth <= 0 || screenHeight <= 0
            ) {
                FitDecision.FIT
            } else {
                val videoAspect = videoWidth.toDouble() / videoHeight
                val screenAspect = screenWidth.toDouble() / screenHeight
                val mismatch = maxOf(
                    videoAspect / screenAspect, screenAspect / videoAspect
                )
                if (mismatch <= 1.35) FitDecision.ZOOM_CROP else FitDecision.FIT
            }
        }
    }

    /** v2.9: fast-seek step is a Settings choice (5/10/15/30 seconds). */
    fun stepTarget(
        currentMs: Long, direction: Int, durationMs: Long, stepMs: Long
    ): Long = clampSeekTarget(
        currentMs + direction * stepMs.coerceAtLeast(1_000L), durationMs
    )

    /**
     * Seek-bar scrubbing state machine. Dragging only previews the
     * target; exactly one seek is committed, on release. This prevents
     * a seek storm (one decoder flush per progress change) while the
     * finger is moving.
     */
    /** What to do when the finger lifts: seek, and whether to play. */
    data class ReleaseCommand(val targetMs: Long, val resumePlaying: Boolean)

    class ScrubSeekController(private val maxProgress: Int = 1000) {
        var isScrubbing: Boolean = false
            private set
        /** playWhenReady captured when the drag began (v3.5). */
        var wasPlaying: Boolean = false
            private set
        private var lastProgress: Int = 0

        fun onStartTracking(wasPlaying: Boolean = false) {
            isScrubbing = true
            this.wasPlaying = wasPlaying
        }

        /** Returns the preview target for display, or null. Never seeks. */
        fun onDrag(progress: Int, fromUser: Boolean, durationMs: Long): Long? {
            if (!fromUser || !isScrubbing || durationMs <= 0) return null
            lastProgress = progress.coerceIn(0, maxProgress)
            return durationMs * lastProgress / maxProgress
        }

        /**
         * Finger released: returns the single target to seek to, or null
         * when the move is inside the deadband / duration is unknown.
         * A second call without a new drag also returns null, so a
         * duplicate release event cannot seek twice.
         */
        fun onRelease(progress: Int, durationMs: Long, currentMs: Long): Long? =
            onReleaseCommand(progress, durationMs, currentMs)?.targetMs

        /**
         * v3.5: the release command also carries whether playback must
         * resume. The phone report was "dragging stops the video and it
         * stays stopped": after a seek the player could sit paused /
         * buffering with playWhenReady lost, so the caller now re-asserts
         * play() whenever the video was playing before the drag. When it
         * was paused before, it stays paused and only the frame moves.
         * A drag inside the deadband still returns a command with
         * targetMs = currentMs so the caller can restore play state
         * without a decoder flush; seekNeeded says whether to seek.
         */
        fun onReleaseCommand(
            progress: Int, durationMs: Long, currentMs: Long
        ): ReleaseCommand? {
            if (!isScrubbing) return null
            isScrubbing = false
            if (durationMs <= 0) return null
            val target = clampSeekTarget(
                durationMs * progress.coerceIn(0, maxProgress) / maxProgress,
                durationMs
            )
            return if (shouldSeek(currentMs, target)) {
                ReleaseCommand(target, wasPlaying)
            } else {
                ReleaseCommand(currentMs, wasPlaying)
            }
        }

        fun seekNeeded(command: ReleaseCommand, currentMs: Long): Boolean =
            shouldSeek(currentMs, command.targetMs)

        fun onCancel() {
            isScrubbing = false
            wasPlaying = false
        }
    }

    /** Actions the media notification / lock screen can send. */
    enum class ControlAction {
        CLOSE, PREVIOUS, PLAY_PAUSE, NEXT, REFRESH;

        companion object {
            fun fromIntentAction(action: String?): ControlAction? = when (action) {
                ACTION_CLOSE -> CLOSE
                ACTION_PREVIOUS -> PREVIOUS
                ACTION_PLAY_PAUSE -> PLAY_PAUSE
                ACTION_NEXT -> NEXT
                ACTION_REFRESH -> REFRESH
                else -> null
            }
        }
    }

    const val ACTION_CLOSE = "com.asazex.player.action.CLOSE"
    const val ACTION_PREVIOUS = "com.asazex.player.action.PREVIOUS"
    const val ACTION_PLAY_PAUSE = "com.asazex.player.action.PLAY_PAUSE"
    const val ACTION_NEXT = "com.asazex.player.action.NEXT"
    const val ACTION_REFRESH = "com.asazex.player.action.REFRESH"

    /**
     * Notification action order, matching the reference lock-screen
     * layout: close, previous, play/pause, next. Compact view shows
     * previous / play-pause / next (indices 1, 2, 3).
     */
    val NOTIFICATION_ACTIONS = listOf(
        ControlAction.CLOSE,
        ControlAction.PREVIOUS,
        ControlAction.PLAY_PAUSE,
        ControlAction.NEXT
    )
    val COMPACT_ACTION_INDICES = intArrayOf(1, 2, 3)

    // PlaybackState action bits (values mirror
    // android.media.session.PlaybackState so this file stays testable
    // without instantiating Android classes).
    const val STATE_ACTION_STOP = 1L
    const val STATE_ACTION_PAUSE = 2L
    const val STATE_ACTION_PLAY = 4L
    const val STATE_ACTION_REWIND = 8L
    const val STATE_ACTION_SKIP_TO_PREVIOUS = 16L
    const val STATE_ACTION_SKIP_TO_NEXT = 32L
    const val STATE_ACTION_FAST_FORWARD = 64L
    const val STATE_ACTION_SEEK_TO = 256L
    const val STATE_ACTION_PLAY_PAUSE = 512L

    // PlaybackState state values (mirror android.media.session.PlaybackState).
    const val STATE_NONE = 0
    const val STATE_STOPPED = 1
    const val STATE_PAUSED = 2
    const val STATE_PLAYING = 3
    const val STATE_BUFFERING = 6

    /**
     * Actions advertised to the system. SEEK_TO is what makes the lock
     * screen show a draggable seek bar with elapsed/total times.
     */
    fun playbackActions(hasPrevious: Boolean, hasNext: Boolean): Long {
        var actions = STATE_ACTION_PLAY or STATE_ACTION_PAUSE or
            STATE_ACTION_PLAY_PAUSE or STATE_ACTION_SEEK_TO or
            STATE_ACTION_STOP or STATE_ACTION_FAST_FORWARD or
            STATE_ACTION_REWIND
        if (hasPrevious) actions = actions or STATE_ACTION_SKIP_TO_PREVIOUS
        if (hasNext) actions = actions or STATE_ACTION_SKIP_TO_NEXT
        return actions
    }

    fun playbackState(isPlaying: Boolean, isBuffering: Boolean): Int = when {
        isBuffering -> STATE_BUFFERING
        isPlaying -> STATE_PLAYING
        else -> STATE_PAUSED
    }

    /** Speed reported to the system so it can extrapolate the seek bar. */
    fun playbackSpeed(isPlaying: Boolean, speed: Float): Float =
        if (isPlaying) speed else 0f

    /**
     * Title shown on the lock screen / notification. Privacy Vault
     * items must never leak their real file name there.
     */
    fun notificationTitle(rawTitle: String?, isVault: Boolean): String =
        if (isVault) "NS. Player"
        else rawTitle?.takeIf { it.isNotBlank() } ?: "NS. Player"

    fun notificationText(isVault: Boolean): String =
        if (isVault) "Playing in background" else "NS. Player"
}
