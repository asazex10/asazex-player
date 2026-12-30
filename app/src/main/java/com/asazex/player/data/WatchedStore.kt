package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.UnseenLogic

/**
 * v3.3: which videos have been watched at least once. A video not in
 * here is NEW/unseen: it carries the pink NEW label and counts into
 * its folder's red badge. First run migrates the recent list and
 * saved resume positions, so videos watched before v3.3 are not NEW.
 */
class WatchedStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        // v4.0: merge recent/resume into watched on EVERY start, not
        // only the first v3.3 run. Videos watched before the unseen
        // system (or in an older install whose migration ran before
        // any recent list existed) otherwise stay NEW forever and
        // the folder badge equals the total count.
        val playback = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val recent = playback.getString("recent_ids", null)
            ?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()
        val migrated = UnseenLogic.migrationKeys(recent, playback.all.keys)
        val current = watchedKeys()
        if (!prefs.getBoolean(KEY_MIGRATED, false) ||
            !current.containsAll(migrated)
        ) {
            prefs.edit()
                .putStringSet(KEY_WATCHED, current + migrated)
                .putBoolean(KEY_MIGRATED, true)
                .commit()
        }
    }

    fun watchedKeys(): Set<String> =
        prefs.getStringSet(KEY_WATCHED, emptySet())?.toSet() ?: emptySet()

    fun isWatched(id: Long, relativePath: String, title: String): Boolean =
        UnseenLogic.isWatched(id, relativePath, title, watchedKeys())

    fun markWatched(id: Long, relativePath: String = "", title: String = "") {
        val add = UnseenLogic.keysFor(id, relativePath, title)
        if (add.isEmpty()) return
        val keys = watchedKeys().toMutableSet()
        if (keys.addAll(add)) {
            // commit: badge drop must survive an immediate restart/kill.
            prefs.edit().putStringSet(KEY_WATCHED, keys).commit()
        }
    }

    /** v3.6: vault videos use a path key (no MediaStore id). */
    fun isWatchedKey(key: String): Boolean = key in watchedKeys()

    fun markWatchedKey(key: String) {
        if (key.isBlank()) return
        val keys = watchedKeys().toMutableSet()
        if (keys.add(key)) {
            prefs.edit().putStringSet(KEY_WATCHED, keys).commit()
        }
    }

    /**
     * v4.0: mark many videos watched at once (one folder, or all
     * videos from Settings) so inflated badges can be cleared.
     * Returns how many entries were passed in.
     */
    fun markAllWatched(
        entries: List<Triple<Long, String, String>>
    ): Int {
        if (entries.isEmpty()) return 0
        val keys = watchedKeys().toMutableSet()
        keys.addAll(UnseenLogic.keysForAll(entries))
        prefs.edit().putStringSet(KEY_WATCHED, keys).commit()
        return entries.size
    }

    companion object {
        private const val PREFS = "watched"
        private const val KEY_WATCHED = "watched_keys"
        private const val KEY_MIGRATED = "migrated_v33"
    }
}
