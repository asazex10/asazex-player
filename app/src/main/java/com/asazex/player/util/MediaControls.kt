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
 * player lands on the closest keyframe inside the tolerance window
 * around the target, which resumes almost immediately. Trade-off:
 * playback may resume before/after the exact dragged point (see the
 * asymmetric window below). Only when no keyframe exists inside the
 * window does it fall back to an exact seek.
 *
 * v5.1 seek-resume hardening: a user seek that lands exactly on the
 * duration puts ExoPlayer in STATE_ENDED, where play() alone does not
 * restart playback ("dragged and the video stopped for good"). User
 * seek targets are therefore clamped a little before the end, and a
 * two-stage watchdog (re-assert play, then re-seek + prepare + play)
 * rescues a seek that stays buffering/idle/ended. The watchdog only
 * runs while its resume intent is current, so a manual pause, a newer
 * seek or successful playback cancels it and it never fights the user.
 */
object MediaControls {

    /**
     * Keyframe tolerance after the target. Landing late skips content
     * the user dragged to, so this side stays at the v2.0 value.
     */
    const val SEEK_TOLERANCE_MS = 4_000L

    /**
     * v5.1: wider tolerance before the target (was 4s). Sparse-GOP
     * files (downloaded/WhatsApp MP4s often keyframe every 8-10s) had
     * no keyframe inside a 4s window, so the player fell back to an
     * exact seek: decode-and-discard from a far keyframe, i.e. the
     * frozen-after-drag report. Landing up to this far early is the
     * trade-off; playback then plays into the dragged point instead of
     * skipping past it or stalling.
     */
    const val SEEK_TOLERANCE_BEFORE_MS = 8_000L

    /**
     * User seeks stop this far before the duration. Seeking to the
     * exact duration ends playback (STATE_ENDED) and play() cannot
     * resume from there; stopping 0.5s early lets the last moment play
     * and the item then ends/auto-advances naturally. Applied to
     * paused seeks too, so pressing play afterwards is never trapped
     * in STATE_ENDED either.
     */
    const val SEEK_END_EPSILON_MS = 500L

    /** First watchdog check after a resume seek: re-assert play. */
    const val SEEK_WATCHDOG_STAGE1_MS = 1_200L

    /** Second watchdog check: re-seek + prepare + play, once. */
    const val SEEK_WATCHDOG_STAGE2_MS = 3_000L

    // Player playback-state values (mirror media3 Player constants so
    // this file stays testable without Android classes).
    const val PLAYER_STATE_IDLE = 1
    const val PLAYER_STATE_BUFFERING = 2
    const val PLAYER_STATE_READY = 3
    const val PLAYER_STATE_ENDED = 4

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

    /**
     * Clamp for a user-initiated seek (drag/tap, double-tap, swipe,
     * voice, lock-screen, step): never the exact duration, which would
     * land in STATE_ENDED where play() cannot resume. Unknown duration
     * (<=0) only floors at 0; the caller must still restore the play
     * state in that case instead of dropping the command.
     */
    fun clampUserSeekTarget(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0) {
            targetMs.coerceIn(
                0L, (durationMs - SEEK_END_EPSILON_MS).coerceAtLeast(0L)
            )
        } else {
            targetMs.coerceAtLeast(0L)
        }

    // ----- v5.1 seek watchdog -----

    enum class WatchdogAction {
        /** Playback recovered, user paused, or intent superseded. */
        NONE,
        /** Still buffering/idle at stage 1: just re-assert play. */
        REASSERT_PLAY,
        /** Still stuck at stage 2: re-seek to target + prepare + play. */
        RESEEK_PREPARE_PLAY,
        /** Landed in STATE_ENDED: seek back from the end + play. */
        RECOVER_FROM_ENDED
    }

    /**
     * What the seek watchdog should do at [stage] (1 = ~1.2s after the
     * seek, 2 = ~3s). Pure so the escalation is unit-testable.
     *
     * Never acts when the resume intent is no longer current (manual
     * pause or a newer seek cleared/superseded it), when play is no
     * longer requested, or once playback is ready/playing. STATE_ENDED
     * is recovered at either stage because re-asserting play() alone
     * cannot leave STATE_ENDED.
     */
    fun watchdogAction(
        stage: Int,
        playbackState: Int,
        playWhenReady: Boolean,
        intentCurrent: Boolean,
        isPlaying: Boolean
    ): WatchdogAction {
        if (!intentCurrent || !playWhenReady || isPlaying) {
            return WatchdogAction.NONE
        }
        return when (playbackState) {
            PLAYER_STATE_ENDED -> WatchdogAction.RECOVER_FROM_ENDED
            PLAYER_STATE_BUFFERING, PLAYER_STATE_IDLE ->
                if (stage <= 1) WatchdogAction.REASSERT_PLAY
                else WatchdogAction.RESEEK_PREPARE_PLAY
            else -> WatchdogAction.NONE // READY (or unknown): recovered
        }
    }

    /**
     * Tracks the latest "this seek must resume playing" intent. Each
     * resume seek arms a new token, superseding the previous one; a
     * manual pause (or a paused seek, or playback recovering) clears
     * it. Watchdog runnables capture their token and act only while it
     * is still current, so a stale watchdog can never restart playback
     * the user has since paused or seeked away from.
     */
    class SeekResumeIntent {
        private var token: Int = 0
        var targetMs: Long = 0L
            private set
        var isActive: Boolean = false
            private set

        /** Arm for a new resume seek; returns the token to capture. */
        fun arm(targetMs: Long): Int {
            token++
            this.targetMs = targetMs
            isActive = true
            return token
        }

        fun clear() {
            isActive = false
        }

        fun isCurrent(capturedToken: Int): Boolean =
            isActive && capturedToken == token
    }

    /** True when a seek to [targetMs] is far enough to be worth doing. */
    fun shouldSeek(currentMs: Long, targetMs: Long): Boolean =
        abs(targetMs - currentMs) >= SEEK_DEADBAND_MS

    fun stepTarget(currentMs: Long, direction: Int, durationMs: Long): Long =
        clampUserSeekTarget(currentMs + direction * SEEK_STEP_MS, durationMs)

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
    ): Long = clampUserSeekTarget(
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
         * Finger released: returns the single target to seek to. A
         * second call without a new drag returns null, so a duplicate
         * release event cannot seek twice.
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
            if (durationMs <= 0) {
                // v5.1: duration unknown (still preparing / stream):
                // no target can be computed, but the command must not
                // be dropped — return a no-seek command at the current
                // position so the caller still restores the play state
                // captured at drag start instead of leaving it stopped.
                return ReleaseCommand(currentMs.coerceAtLeast(0L), wasPlaying)
            }
            // End-clamped: dragging to the very end must not land in
            // STATE_ENDED, where play() cannot resume (v5.1).
            val target = clampUserSeekTarget(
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
