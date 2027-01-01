package com.asazex.player.util

/**
 * v4.2 video clip cutting: pure range maths for the clip screen.
 *
 * The clip is saved by remuxing (copying compressed samples, no
 * re-encode), so the real start snaps back to the keyframe at or
 * before the chosen start — the screen says so honestly. This object
 * only decides the requested range: clamped inside the video, at
 * least [MIN_CLIP_MS] long, start always before end.
 */
object ClipLogic {

    /** Shortest clip we will save, so a stray slider touch cannot
     *  produce an empty or unplayable file. */
    const val MIN_CLIP_MS = 1_000L

    /** Slider resolution: progress 0..[SLIDER_MAX] maps over the
     *  whole video, fine enough for second-level trimming. */
    const val SLIDER_MAX = 10_000

    data class Range(val startMs: Long, val endMs: Long) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    }

    /**
     * Clamps a requested [startMs, endMs] into [0, totalMs] and
     * guarantees end - start >= min(MIN_CLIP_MS, totalMs). When the
     * two ends collide, the end moves first; only at the very end of
     * the video does the start move back instead.
     */
    fun clampRange(startMs: Long, endMs: Long, totalMs: Long): Range {
        if (totalMs <= 0L) return Range(0L, 0L)
        val minLen = minOf(MIN_CLIP_MS, totalMs)
        var start = startMs.coerceIn(0L, totalMs - minLen)
        var end = endMs.coerceIn(0L, totalMs)
        if (end - start < minLen) {
            end = start + minLen
            if (end > totalMs) {
                end = totalMs
                start = end - minLen
            }
        }
        return Range(start, end)
    }

    /** Moving the start slider: end stays, range stays valid. */
    fun withStart(range: Range, newStartMs: Long, totalMs: Long): Range =
        clampRange(newStartMs, range.endMs, totalMs)

    /** Moving the end slider: start stays, range stays valid. */
    fun withEnd(range: Range, newEndMs: Long, totalMs: Long): Range =
        clampRange(range.startMs, newEndMs, totalMs)

    /** Slider progress (0..SLIDER_MAX) for a position in the video. */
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

    fun isValid(range: Range, totalMs: Long): Boolean =
        totalMs > 0L && range.startMs >= 0L && range.endMs <= totalMs &&
            range.durationMs >= minOf(MIN_CLIP_MS, totalMs)

    /** Save progress percent from copied position, clamped 0..100. */
    fun savePercent(doneMs: Long, range: Range): Int {
        val total = range.durationMs
        if (total <= 0L) return 100
        return (doneMs.coerceAtLeast(0L) * 100 / total).toInt().coerceIn(0, 100)
    }

    /**
     * Output file name like "My Video_clip_1m05s-1m20s.mp4". The
     * time suffix keeps repeated clips from the same video apart;
     * characters MediaStore dislikes become "_".
     */
    fun clipFileName(title: String, range: Range): String {
        val base = title.substringBeforeLast('.', title)
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trim().ifBlank { "clip" }
        return "${base}_clip_${stamp(range.startMs)}-${stamp(range.endMs)}.mp4"
    }

    /** 65_000 -> "1m05s", 3_725_000 -> "1h02m05s", 5_000 -> "5s". */
    fun stamp(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        fun two(v: Long) = v.toString().padStart(2, '0')
        return when {
            h > 0 -> "${h}h${two(m)}m${two(s)}s"
            m > 0 -> "${m}m${two(s)}s"
            else -> "${s}s"
        }
    }
}
