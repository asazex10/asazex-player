package com.asazex.player.util

/**
 * v3.3 unseen ("NEW") logic, MX behaviour: a video is NEW until it has
 * actually been watched once. The folder red badge is the count of
 * unseen videos in that folder; watching one removes its NEW label and
 * drops the badge by one. Pure functions so they are unit-testable.
 */
object UnseenLogic {

    /** Playback must run at least this long before a video counts watched. */
    const val WATCHED_THRESHOLD_MS = 3_000L

    fun idKey(id: Long): String = "id:$id"

    /** Path fallback key, survives MediaStore id changes. */
    fun pathKey(relativePath: String, title: String): String =
        "path:" + relativePath.trim().trim('/') + "/" + title.trim()

    fun isWatched(
        id: Long,
        relativePath: String,
        title: String,
        watchedKeys: Set<String>
    ): Boolean =
        idKey(id) in watchedKeys || pathKey(relativePath, title) in watchedKeys

    fun isUnseen(
        id: Long,
        relativePath: String,
        title: String,
        watchedKeys: Set<String>
    ): Boolean = !isWatched(id, relativePath, title, watchedKeys)

    /** Badge count for one folder: unseen videos only, never negative. */
    fun badgeCount(unseenFlags: List<Boolean>): Int =
        unseenFlags.count { it }.coerceAtLeast(0)

    /**
     * Mark watched once playback has really run: accumulated playing
     * time reaches the threshold, or the video finished. A tap that
     * opens and instantly closes does not count.
     */
    fun shouldMarkWatched(playedMs: Long, finished: Boolean): Boolean =
        finished || playedMs >= WATCHED_THRESHOLD_MS

    /**
     * Migration from pre-v3.3: anything in the recent list or with a
     * saved resume position was clearly watched before, so it is not
     * NEW. Everything else starts unseen, exactly like MX.
     */
    fun migrationKeys(
        recentIds: List<Long>,
        resumeKeys: Collection<String>
    ): Set<String> {
        val keys = mutableSetOf<String>()
        recentIds.forEach { if (it > 0) keys.add(idKey(it)) }
        resumeKeys.forEach { key ->
            val id = key.removePrefix("pos_").toLongOrNull()
            if (key.startsWith("pos_") && id != null && id > 0) {
                keys.add(idKey(id))
            }
        }
        return keys
    }

    /**
     * v4.0: camera glyph ONLY on the actual Camera folder (the
     * DCIM/Camera bucket shows as "Camera"). DCIM itself and every
     * other folder stay plain, like the reference.
     */
    fun isCameraFolder(folderName: String): Boolean =
        folderName.trim().equals("Camera", ignoreCase = true)

    /** Keys for marking many videos watched at once (folder / all). */
    fun keysForAll(
        entries: List<Triple<Long, String, String>>
    ): Set<String> {
        val keys = mutableSetOf<String>()
        entries.forEach { (id, path, title) -> keys.addAll(keysFor(id, path, title)) }
        return keys
    }

    /** Keys to store when a video is watched (id + path fallback). */
    fun keysFor(id: Long, relativePath: String, title: String): Set<String> {
        val keys = mutableSetOf<String>()
        if (id > 0) keys.add(idKey(id))
        if (title.isNotBlank()) keys.add(pathKey(relativePath, title))
        return keys
    }
}
