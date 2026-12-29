package com.asazex.player.util

/**
 * v3.8 audio-player pure logic (no Android), unit-tested on JVM:
 * next/previous with shuffle + repeat, what happens when a track
 * ends, speed steps and sleep-timer choices for the music screen.
 */
object AudioLogic {

    enum class RepeatMode { OFF, ALL, ONE }

    /** Repeat button cycle: off -> all -> one -> off. */
    fun nextRepeatMode(current: RepeatMode): RepeatMode = when (current) {
        RepeatMode.OFF -> RepeatMode.ALL
        RepeatMode.ALL -> RepeatMode.ONE
        RepeatMode.ONE -> RepeatMode.OFF
    }

    fun repeatLabelBn(mode: RepeatMode): String = when (mode) {
        RepeatMode.OFF -> "রিপিট বন্ধ"
        RepeatMode.ALL -> "সব আবার চলবে"
        RepeatMode.ONE -> "এই গানটাই আবার চলবে"
    }

    /**
     * Shuffle pick: a deterministic index in [0, size) from [seed]
     * that is never [current] when size > 1 (so shuffle never
     * immediately repeats the same song).
     */
    fun shuffleIndex(current: Int, size: Int, seed: Int): Int {
        if (size <= 0) return -1
        if (size == 1) return 0
        val span = size - 1
        var pick = ((seed % span) + span) % span
        if (pick >= current) pick += 1
        return pick.coerceIn(0, size - 1)
    }

    /** Manual Next button. Wraps only with repeat-all/shuffle. */
    fun nextIndex(
        current: Int,
        size: Int,
        repeat: RepeatMode,
        shuffle: Boolean,
        seed: Int = 0
    ): Int {
        if (size <= 0) return -1
        if (shuffle) return shuffleIndex(current, size, seed)
        return when {
            current + 1 < size -> current + 1
            repeat == RepeatMode.ALL || repeat == RepeatMode.ONE -> 0
            else -> size - 1
        }
    }

    /** Manual Previous button (caller restarts track if >3s in). */
    fun previousIndex(
        current: Int,
        size: Int,
        repeat: RepeatMode,
        shuffle: Boolean,
        seed: Int = 0
    ): Int {
        if (size <= 0) return -1
        if (shuffle) return shuffleIndex(current, size, seed)
        return when {
            current - 1 >= 0 -> current - 1
            repeat == RepeatMode.ALL || repeat == RepeatMode.ONE -> size - 1
            else -> 0
        }
    }

    /**
     * Track ended by itself: index to play next, or -1 to stop.
     * Repeat-one replays the same track; shuffle keeps going;
     * repeat-off stops after the last track.
     */
    fun onTrackEnded(
        current: Int,
        size: Int,
        repeat: RepeatMode,
        shuffle: Boolean,
        seed: Int = 0
    ): Int {
        if (size <= 0) return -1
        if (repeat == RepeatMode.ONE) return current.coerceIn(0, size - 1)
        if (shuffle) return shuffleIndex(current, size, seed)
        return when {
            current + 1 < size -> current + 1
            repeat == RepeatMode.ALL -> 0
            else -> -1
        }
    }

    val SPEED_STEPS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun speedLabel(speed: Float): String =
        if (speed == speed.toInt().toFloat()) "${speed.toInt()}X"
        else "${speed}X"

    /** Sleep timer choices in minutes; 0 = off. */
    val SLEEP_MINUTES = listOf(0, 5, 10, 15, 30, 45, 60)

    fun sleepLabelBn(minutes: Int): String =
        if (minutes <= 0) "ঘুমের টাইমার বন্ধ" else "$minutes মিনিট পর বন্ধ হবে"

    /** Artist/album line for the music screen; hides "<unknown>". */
    fun artistAlbumLine(artist: String?, album: String?, folder: String?): String {
        val parts = listOf(artist, album, folder)
            .map { it?.trim().orEmpty() }
            .filter { it.isNotEmpty() && it != "<unknown>" }
            .distinct()
        return parts.joinToString("  •  ")
    }
}
