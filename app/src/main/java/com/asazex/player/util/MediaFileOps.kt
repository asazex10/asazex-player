package com.asazex.player.util

/**
 * Pure (Android-free) logic for the video bottom-sheet menu features:
 * playlist storage format, cut-range parsing/validation, and local
 * subtitle matching. Kept Android-free so it can be unit-tested on the JVM.
 */
object MediaFileOps {

    // ----- Playlists -----
    // Storage format (one playlist per line):
    //   name<US>id1,id2,id3
    // where <US> is the unit-separator control char, which cannot appear in a
    // playlist name typed by the user (we strip control chars on save).

    private const val FIELD_SEP = "\u001F"

    data class Playlist(val name: String, val videoIds: List<Long>)

    fun serializePlaylists(playlists: List<Playlist>): String =
        playlists.joinToString("\n") { playlist ->
            val safeName = playlist.name.replace(Regex("[\\u0000-\\u001F\\n\\r]"), " ").trim()
            safeName + FIELD_SEP + playlist.videoIds.joinToString(",")
        }

    fun parsePlaylists(raw: String?): List<Playlist> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split(FIELD_SEP, limit = 2)
            val name = parts.getOrNull(0)?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val ids = parts.getOrNull(1)
                ?.split(",")
                ?.mapNotNull { it.trim().toLongOrNull() }
                ?: emptyList()
            Playlist(name, ids.distinct())
        }
    }

    /** Returns a new list with [videoId] added to playlist [name] (created if missing). */
    fun addToPlaylist(
        playlists: List<Playlist>,
        name: String,
        videoId: Long
    ): List<Playlist> {
        val clean = name.trim()
        if (clean.isEmpty()) return playlists
        val existing = playlists.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        return if (existing == null) {
            playlists + Playlist(clean, listOf(videoId))
        } else {
            playlists.map { playlist ->
                if (playlist === existing && videoId !in playlist.videoIds) {
                    playlist.copy(videoIds = playlist.videoIds + videoId)
                } else {
                    playlist
                }
            }
        }
    }

    /** Clean a user-typed playlist name (control chars stripped). */
    fun cleanPlaylistName(name: String): String =
        name.replace(Regex("[\\u0000-\\u001F\\n\\r]"), " ").trim()

    /**
     * v5.0: create an empty playlist. Returns the new list, or null
     * when the name is blank or already taken (case-insensitive).
     */
    fun createPlaylist(
        playlists: List<Playlist>,
        name: String
    ): List<Playlist>? {
        val clean = cleanPlaylistName(name)
        if (clean.isEmpty()) return null
        if (playlists.any { it.name.equals(clean, ignoreCase = true) }) {
            return null
        }
        return playlists + Playlist(clean, emptyList())
    }

    /** v5.0: add many videos at once, deduped. Returns list + how many were new. */
    fun addManyToPlaylist(
        playlists: List<Playlist>,
        name: String,
        videoIds: List<Long>
    ): Pair<List<Playlist>, Int> {
        val clean = cleanPlaylistName(name)
        if (clean.isEmpty()) return playlists to 0
        val existing = playlists.firstOrNull {
            it.name.equals(clean, ignoreCase = true)
        }
        val fresh = videoIds.distinct()
            .filter { existing == null || it !in existing.videoIds }
        val updated = if (existing == null) {
            playlists + Playlist(clean, fresh)
        } else {
            playlists.map {
                if (it === existing) {
                    it.copy(videoIds = it.videoIds + fresh)
                } else {
                    it
                }
            }
        }
        return updated to fresh.size
    }

    /** v5.0: remove one video from a playlist (file itself untouched). */
    fun removeFromPlaylist(
        playlists: List<Playlist>,
        name: String,
        videoId: Long
    ): List<Playlist> = playlists.map {
        if (it.name.equals(name, ignoreCase = true)) {
            it.copy(videoIds = it.videoIds - videoId)
        } else {
            it
        }
    }

    /**
     * v5.0: rename a playlist, keeping its videos and position.
     * Returns the new list, or null when the new name is blank or
     * already taken by another playlist.
     */
    fun renamePlaylist(
        playlists: List<Playlist>,
        oldName: String,
        newName: String
    ): List<Playlist>? {
        val clean = cleanPlaylistName(newName)
        if (clean.isEmpty()) return null
        if (playlists.any {
                !it.name.equals(oldName, ignoreCase = true) &&
                    it.name.equals(clean, ignoreCase = true)
            }
        ) {
            return null
        }
        return playlists.map {
            if (it.name.equals(oldName, ignoreCase = true)) {
                it.copy(name = clean)
            } else {
                it
            }
        }
    }

    /** v5.0: delete a playlist (videos themselves untouched). */
    fun deletePlaylist(
        playlists: List<Playlist>,
        name: String
    ): List<Playlist> = playlists.filterNot {
        it.name.equals(name, ignoreCase = true)
    }

    // ----- Cut range -----

    /**
     * Parses a time typed by the user: plain seconds ("90"), "mm:ss" or
     * "hh:mm:ss". Returns milliseconds, or null when unparsable/negative.
     */
    fun parseTimeToMs(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(":")
        if (parts.size > 3) return null
        var totalSec = 0L
        for ((index, part) in parts.withIndex()) {
            val value = part.trim().toLongOrNull() ?: return null
            if (value < 0) return null
            // Minutes/seconds fields after the first must be < 60.
            if (index > 0 && value >= 60) return null
            totalSec = totalSec * 60 + value
        }
        return totalSec * 1000L
    }

    sealed class CutValidation {
        data class Ok(val startMs: Long, val endMs: Long) : CutValidation()
        data class Error(val message: String) : CutValidation()
    }

    fun validateCutRange(
        startText: String,
        endText: String,
        durationMs: Long
    ): CutValidation {
        val startMs = parseTimeToMs(startText)
            ?: return CutValidation.Error("Start time is not valid. Use seconds or mm:ss.")
        val endMs = if (endText.isBlank()) {
            durationMs
        } else {
            parseTimeToMs(endText)
                ?: return CutValidation.Error("End time is not valid. Use seconds or mm:ss.")
        }
        if (durationMs > 0 && startMs >= durationMs) {
            return CutValidation.Error("Start time is after the video ends.")
        }
        if (endMs <= startMs) {
            return CutValidation.Error("End time must be after the start time.")
        }
        val clampedEnd = if (durationMs > 0) minOf(endMs, durationMs) else endMs
        if (clampedEnd - startMs < 500L) {
            return CutValidation.Error("Clip is too short (minimum about 1 second).")
        }
        return CutValidation.Ok(startMs, clampedEnd)
    }

    // ----- Subtitle matching -----

    val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")

    fun isSubtitleFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in SUBTITLE_EXTENSIONS

    /**
     * Scores how well a subtitle file name matches a video file name.
     * Higher is better; 0 means "not a match".
     * Exact same base name (movie.srt for movie.mp4) scores highest, then
     * base name + language suffix (movie.en.srt), then names containing the
     * video base name.
     */
    fun subtitleMatchScore(videoName: String, subtitleName: String): Int {
        if (!isSubtitleFile(subtitleName)) return 0
        val videoBase = videoName.substringBeforeLast('.', videoName).lowercase().trim()
        val subBase = subtitleName.substringBeforeLast('.', subtitleName).lowercase().trim()
        if (videoBase.isEmpty() || subBase.isEmpty()) return 0
        return when {
            subBase == videoBase -> 100
            subBase.startsWith("$videoBase.") || subBase.startsWith("$videoBase-") ||
                subBase.startsWith("${videoBase}_") -> 80
            subBase.contains(videoBase) -> 50
            videoBase.contains(subBase) && subBase.length >= 4 -> 30
            else -> 0
        }
    }

    /** MIME type for a subtitle file name, for Media3 SubtitleConfiguration. */
    fun subtitleMimeType(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "vtt" -> "text/vtt"
            "ass", "ssa" -> "text/x-ssa"
            else -> "application/x-subrip"
        }
}
