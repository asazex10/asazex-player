package com.asazex.player.data

import android.content.Context

/** Persists resume positions and the recently-played list in SharedPreferences. */
class PlaybackStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun savePosition(videoId: Long, positionMs: Long, durationMs: Long) {
        // Forget the position when the video is (almost) finished.
        if (durationMs > 0 && positionMs >= durationMs - FINISH_MARGIN_MS) {
            prefs.edit().remove(key(videoId)).apply()
        } else if (positionMs > MIN_RESUME_MS) {
            prefs.edit().putLong(key(videoId), positionMs).apply()
        }
    }

    fun resumePosition(videoId: Long): Long = prefs.getLong(key(videoId), 0L)

    fun addRecent(videoId: Long) {
        val ids = getRecentIds().toMutableList()
        ids.remove(videoId)
        ids.add(0, videoId)
        val trimmed = ids.take(MAX_RECENT)
        prefs.edit()
            .putString(KEY_RECENT, trimmed.joinToString(","))
            .apply()
    }

    fun getRecentIds(): List<Long> {
        val raw = prefs.getString(KEY_RECENT, null) ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        return raw.split(",").mapNotNull { it.toLongOrNull() }
    }

    private fun key(videoId: Long) = "pos_$videoId"

    companion object {
        private const val PREFS = "playback"
        private const val KEY_RECENT = "recent_ids"
        private const val MAX_RECENT = 50
        private const val MIN_RESUME_MS = 5_000L
        private const val FINISH_MARGIN_MS = 10_000L
    }
}
