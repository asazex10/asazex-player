package com.asazex.player.util

import kotlin.math.abs

/**
 * Pure, Android-free gesture decision logic for the video player.
 *
 * The activity feeds every empty-area touch event here (action constants
 * mirror MotionEvent: DOWN=0, UP=1, MOVE=2, CANCEL=3) and the engine calls
 * back exactly one high-level action per gesture. Keeping this free of
 * Android types lets it be unit-tested on a plain JVM.
 */
class PlayerGestureEngine(
    private val touchSlopPx: Float,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** Single tap on empty area: toggle all controls immediately. */
        fun onSingleTap()
        /** Double tap on left (direction=-1) / right (+1) third: seek ∓10s. */
        fun onDoubleTapSeek(direction: Int)
        /** Horizontal drag preview; fraction of screen width, -1..1. */
        fun onSeekDrag(fraction: Float)
        /** Horizontal drag released; commit seek by this fraction. */
        fun onSeekCommit(fraction: Float)
        /** Vertical drag on left half; fraction of screen height, up = +. */
        fun onBrightnessDrag(fraction: Float)
        /** Vertical drag on right half; fraction of screen height, up = +. */
        fun onVolumeDrag(fraction: Float)
        /** Any drag ended (up or cancel): hide indicators. */
        fun onDragEnd()
    }

    enum class Mode { NONE, SEEK, BRIGHTNESS, VOLUME }

    var mode: Mode = Mode.NONE
        private set

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var active = false

    /** Returns true if the event was consumed by the gesture engine. */
    fun onTouch(
        action: Int, x: Float, y: Float, eventTime: Long,
        width: Float, height: Float
    ): Boolean {
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        when (action) {
            ACTION_DOWN -> {
                downX = x
                downY = y
                downTime = eventTime
                mode = Mode.NONE
                active = true
                return true
            }
            ACTION_MOVE -> {
                if (!active) return false
                val dx = x - downX
                val dy = y - downY
                if (mode == Mode.NONE &&
                    (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)
                ) {
                    mode = when {
                        abs(dx) > abs(dy) -> Mode.SEEK
                        downX < w / 2f -> Mode.BRIGHTNESS
                        else -> Mode.VOLUME
                    }
                }
                when (mode) {
                    Mode.SEEK -> callbacks.onSeekDrag((dx / w).coerceIn(-1f, 1f))
                    Mode.BRIGHTNESS ->
                        callbacks.onBrightnessDrag((-dy / h).coerceIn(-1f, 1f))
                    Mode.VOLUME ->
                        callbacks.onVolumeDrag((-dy / h).coerceIn(-1f, 1f))
                    Mode.NONE -> Unit
                }
                return true
            }
            ACTION_UP, ACTION_CANCEL -> {
                if (!active) return false
                active = false
                val finishedMode = mode
                mode = Mode.NONE
                if (finishedMode != Mode.NONE) {
                    if (finishedMode == Mode.SEEK && action == ACTION_UP) {
                        callbacks.onSeekCommit(
                            ((x - downX) / w).coerceIn(-1f, 1f)
                        )
                    }
                    callbacks.onDragEnd()
                    return true
                }
                if (action == ACTION_CANCEL) return true
                val duration = eventTime - downTime
                val moved = abs(x - downX) > touchSlopPx ||
                    abs(y - downY) > touchSlopPx
                if (duration > TAP_TIMEOUT_MS || moved) return true
                // It is a tap.
                val inSideThird = x < w / 3f || x > w * 2f / 3f
                val isDoubleTap = inSideThird &&
                    eventTime - lastTapTime in 1..DOUBLE_TAP_MS &&
                    abs(x - lastTapX) < w / 3f
                if (isDoubleTap) {
                    lastTapTime = 0L
                    callbacks.onDoubleTapSeek(if (x < w / 2f) -1 else 1)
                } else {
                    lastTapTime = eventTime
                    lastTapX = x
                    callbacks.onSingleTap()
                }
                return true
            }
        }
        return false
    }

    /** Forget any in-progress gesture (e.g. a control took the touch). */
    fun reset() {
        active = false
        mode = Mode.NONE
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val TAP_TIMEOUT_MS = 300L
        const val DOUBLE_TAP_MS = 350L
    }
}
