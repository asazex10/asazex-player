package com.asazex.player.util

import kotlin.math.abs

/**
 * Pure, Android-free pinch-zoom / pan math for the video layer (v2.2).
 *
 * Transform model (matches View properties with pivot at 0,0):
 *   screenPoint = scale * viewPoint + (translationX, translationY)
 * The activity copies [scale]/[translationX]/[translationY] onto the
 * PlayerView (scaleX/scaleY/translationX/translationY, pivot 0,0).
 * Controls overlay is a sibling above the touch layer and never scales.
 *
 * Keeping this free of Android types lets it be unit-tested on a JVM.
 */
class ZoomEngine {

    var scale: Float = 1f
        private set
    var translationX: Float = 0f
        private set
    var translationY: Float = 0f
        private set

    /** True when zoomed in OR shrunk away from fit (pan mode applies). */
    val isZoomed: Boolean get() = abs(scale - 1f) > ZOOM_EPSILON

    val percent: Int get() = (scale * 100f + 0.5f).toInt()

    /**
     * Pinch by [factor] (>1 zoom in, <1 zoom out) around the focal point,
     * keeping the content point under the fingers fixed on screen.
     * Scale is clamped to [MIN_SCALE]..[MAX_SCALE] (shrink below fit too).
     */
    fun pinch(focalX: Float, focalY: Float, factor: Float, width: Float, height: Float) {
        if (factor <= 0f || width <= 0f || height <= 0f) return
        val newScale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        if (newScale == scale) return
        val ratio = newScale / scale
        translationX = focalX - ratio * (focalX - translationX)
        translationY = focalY - ratio * (focalY - translationY)
        scale = newScale
        clampPan(width, height)
    }

    /** One-finger drag while zoomed: move the video by (dx, dy). */
    fun pan(dx: Float, dy: Float, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        translationX += dx
        translationY += dy
        clampPan(width, height)
    }

    /**
     * Keep the scaled video from flying off screen: when larger than the
     * screen its edges may not pass the screen edges; when smaller it must
     * stay fully on screen (so a shrunk video can be moved around).
     */
    fun clampPan(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        translationX = clampAxis(translationX, width * scale, width)
        translationY = clampAxis(translationY, height * scale, height)
    }

    private fun clampAxis(translation: Float, scaledSize: Float, screenSize: Float): Float {
        val lo = minOf(0f, screenSize - scaledSize)
        val hi = maxOf(0f, screenSize - scaledSize)
        return translation.coerceIn(lo, hi)
    }

    /** Snap back to exact fit when a pinch ends very close to 100%. */
    fun snapToFitIfClose(): Boolean {
        if (abs(scale - 1f) <= SNAP_EPSILON) {
            reset()
            return true
        }
        return false
    }

    fun reset() {
        scale = 1f
        translationX = 0f
        translationY = 0f
    }

    companion object {
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 4f
        const val ZOOM_EPSILON = 0.01f
        const val SNAP_EPSILON = 0.03f
    }
}
