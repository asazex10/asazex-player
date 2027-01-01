package com.asazex.player.util

/**
 * v4.3 two videos at once (দুই ভিডিও একসাথে): pure rules for the
 * split screen, kept out of the activity so they can be unit
 * tested without a phone.
 *
 * Layout: portrait (or square) stacks the panes top/bottom,
 * landscape puts them left/right. Sound: only ONE pane is audible
 * at a time by default — the focused pane. Tapping a pane moves
 * the sound to it; the speaker button on a pane either mutes that
 * pane or brings the sound to it. The user can also mute the
 * focused pane, leaving both silent.
 */
object SplitLogic {

    const val PANE_FIRST = 0
    const val PANE_SECOND = 1

    /** Seek slider resolution, same feel as the clip screen. */
    const val SLIDER_MAX = 10_000

    enum class LayoutMode { TOP_BOTTOM, LEFT_RIGHT }

    /** Portrait and square stack; only a wider-than-tall screen
     *  goes side by side. Unknown size (0) stacks, like portrait. */
    fun layoutFor(widthPx: Int, heightPx: Int): LayoutMode =
        if (widthPx > heightPx && heightPx > 0) {
            LayoutMode.LEFT_RIGHT
        } else {
            LayoutMode.TOP_BOTTOM
        }

    /**
     * Sound state: which pane has the sound focus, and which panes
     * the user muted by hand. A pane is audible only when it has
     * the focus and is not hand-muted, so two soundtracks never
     * play over each other.
     */
    data class AudioState(
        val focusPane: Int = PANE_FIRST,
        val mutedPanes: Set<Int> = emptySet()
    ) {
        fun isAudible(pane: Int): Boolean =
            pane == focusPane && pane !in mutedPanes

        fun volumeFor(pane: Int): Float = if (isAudible(pane)) 1f else 0f
    }

    /** At open, the first (top/left) video has the sound. */
    fun initialAudio(): AudioState = AudioState()

    /** Tapping a pane brings the sound to it (and un-mutes it). */
    fun onTapPane(state: AudioState, pane: Int): AudioState {
        if (pane != PANE_FIRST && pane != PANE_SECOND) return state
        return AudioState(focusPane = pane, mutedPanes = state.mutedPanes - pane)
    }

    /**
     * Speaker button on a pane: if that pane is the audible one,
     * mute it (both silent now); otherwise bring the sound to it.
     */
    fun onToggleMute(state: AudioState, pane: Int): AudioState {
        if (pane != PANE_FIRST && pane != PANE_SECOND) return state
        return if (state.isAudible(pane)) {
            state.copy(mutedPanes = state.mutedPanes + pane)
        } else {
            onTapPane(state, pane)
        }
    }

    /** Swap button: the videos trade places, so focus and hand
     *  mutes follow the video, not the slot. */
    fun onSwap(state: AudioState): AudioState = AudioState(
        focusPane = other(state.focusPane),
        mutedPanes = state.mutedPanes.map { other(it) }.toSet()
    )

    fun other(pane: Int): Int =
        if (pane == PANE_FIRST) PANE_SECOND else PANE_FIRST

    /** Slider progress (0..SLIDER_MAX) for a position in a video. */
    fun progressFor(ms: Long, totalMs: Long): Int {
        if (totalMs <= 0L) return 0
        return (ms.coerceIn(0L, totalMs) * SLIDER_MAX / totalMs).toInt()
            .coerceIn(0, SLIDER_MAX)
    }

    /** Video position for a slider progress value. */
    fun msForProgress(progress: Int, totalMs: Long): Long {
        if (totalMs <= 0L) return 0L
        return progress.coerceIn(0, SLIDER_MAX).toLong() * totalMs / SLIDER_MAX
    }

    /** A seek target clamped inside the video. */
    fun clampSeek(ms: Long, totalMs: Long): Long =
        if (totalMs <= 0L) 0L else ms.coerceIn(0L, totalMs)

    /**
     * The second video may be any gallery video, including the
     * same one again (watching one video at two places). Only a
     * missing uri is refused.
     */
    fun canPickSecond(firstUri: String?, candidateUri: String?): Boolean =
        !firstUri.isNullOrBlank() && !candidateUri.isNullOrBlank()

    /** Selection entry: exactly two videos selected opens split
     *  directly; any other count does not. */
    fun canOpenFromSelection(selectedVideoCount: Int, selectedTotalCount: Int): Boolean =
        selectedVideoCount == 2 && selectedTotalCount == 2
}
