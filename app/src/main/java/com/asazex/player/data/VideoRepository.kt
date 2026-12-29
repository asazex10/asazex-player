package com.asazex.player.data

import android.content.ContentUris
import android.content.ContentResolver
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.asazex.player.model.AudioItem
import com.asazex.player.model.VideoItem
import com.asazex.player.util.VaultLogic
import java.io.File

object VideoRepository {

    // v3.8 speed: whole-list cache keyed by the MediaStore
    // generation. Returning to home / reloading after an in-app
    // action reuses the list when nothing in the gallery changed;
    // any add/delete/paste bumps the generation and forces a rescan.
    @Volatile private var cachedGeneration: Long = -1L
    @Volatile private var cachedVideos: List<VideoItem>? = null

    fun invalidateCache() {
        cachedGeneration = -1L
        cachedVideos = null
    }

    /**
     * Queries all videos visible through MediaStore. Call from a
     * background thread. [generation] (Android 11+) enables the
     * cache above; -1 always rescans.
     */
    fun queryAllVideos(
        resolver: ContentResolver,
        generation: Long = -1L
    ): List<VideoItem> {
        if (generation > 0 && generation == cachedGeneration) {
            cachedVideos?.let { return it }
        }
        val result = queryAllVideosUncached(resolver)
        if (generation > 0) {
            cachedGeneration = generation
            cachedVideos = result
        }
        return result
    }

    private fun queryAllVideosUncached(resolver: ContentResolver): List<VideoItem> {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Video.Media.RELATIVE_PATH)
            projection.add(MediaStore.Video.Media.IS_PENDING)
            projection.add(MediaStore.Video.Media.IS_TRASHED)
            // v3.8 speed: DATA is NOT projected and no File.exists()
            // stat runs per row. On scoped storage that stat goes
            // through FUSE for every single video and was the main
            // reason the folder list felt very slow. Broken leftover
            // rows are filtered by size/pending/trashed here and
            // cleaned for real by the Privacy outside-copy cleanup.
        }
        // v1.9: one query for all .srt names instead of two File.exists()
        // disk stats per video (very slow on scoped storage).
        val srtKeys = querySrtKeys(resolver)
        val videos = mutableListOf<VideoItem>()
        resolver.query(
            collection,
            projection.toTypedArray(),
            null,
            null,
            MediaStore.Video.Media.DATE_MODIFIED + " DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bucketNameCol =
                cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val mimeCol = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
            val relativePathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                -1
            }
            val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Video.Media.IS_PENDING)
            } else {
                -1
            }
            val trashedCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cursor.getColumnIndex(MediaStore.Video.Media.IS_TRASHED)
            } else {
                -1
            }

            while (cursor.moveToNext()) {
                // v3.7: never list pending/trashed rows or broken
                // leftover rows whose file is gone (blank thumbnail,
                // will not play — the Privacy-move leftover entry).
                if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue
                if (trashedCol >= 0 && cursor.getInt(trashedCol) != 0) continue
                val sizeBytes = cursor.getLong(sizeCol)
                if (isBrokenRow(sizeBytes, null)) continue
                val id = cursor.getLong(idCol)
                val title = cursor.getString(nameCol) ?: "Video $id"
                val relativePath = if (relativePathCol >= 0) {
                    cursor.getString(relativePathCol)
                } else {
                    null
                }
                videos.add(
                    VideoItem(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        title = title,
                        durationMs = cursor.getLong(durationCol),
                        sizeBytes = sizeBytes,
                        dateModifiedSec = cursor.getLong(dateCol),
                        bucketId = cursor.getLong(bucketIdCol),
                        bucketName = cursor.getString(bucketNameCol) ?: "Unknown folder",
                        width = cursor.getInt(widthCol),
                        height = cursor.getInt(heightCol),
                        dateAddedSec = cursor.getLong(addedCol),
                        hasSrt = srtKey(relativePath, title) in srtKeys,
                        relativePath = relativePath ?: "",
                        mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                    )
                )
            }
        }
        // v2.3: some containers (mkv/webm/ts/mov/avi/flv/wmv) are indexed
        // by MediaStore.Files but not always by MediaStore.Video, so they
        // never appeared in the gallery. Merge them in, de-duplicated.
        // Whether each one plays depends on its codec (AVI/FLV/WMV are
        // limited in ExoPlayer); listing them is still better than hiding.
        videos.addAll(queryExtraVideoFiles(resolver, videos))
        return videos
    }

    /**
     * v3.7 broken-row check. File stat only when a path is known;
     * parent-folder check keeps unmounted-SD videos listed.
     */
    fun isBrokenRow(sizeBytes: Long, dataPath: String?): Boolean {
        if (sizeBytes <= 0L) return true
        if (dataPath.isNullOrBlank()) return false
        val file = File(dataPath)
        val exists = try { file.exists() } catch (e: Exception) { null }
        if (exists != false) return false
        val parentExists = try {
            file.parentFile?.exists()
        } catch (e: Exception) {
            null
        }
        return VaultLogic.isBrokenListRow(
            sizeBytes, dataPath, exists, parentExists
        )
    }

    /**
     * MediaStore generation (Android 11+): changes whenever media is
     * added/removed, so returning from Privacy/player reloads the
     * list only when something actually changed (speed + no stale
     * leftover entries). -1 when unavailable.
     */
    fun mediaGeneration(context: Context): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return -1L
        return try {
            MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL)
        } catch (e: Exception) {
            -1L
        }
    }

    private val EXTRA_VIDEO_EXTENSIONS =
        listOf("mkv", "webm", "ts", "mov", "avi", "flv", "wmv", "3gp", "m4v", "mpg", "mpeg")

    private fun queryExtraVideoFiles(
        resolver: ContentResolver,
        existing: List<VideoItem>
    ): List<VideoItem> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val seen = existing.map { it.title.lowercase() + "|" + it.sizeBytes }.toHashSet()
        val extras = mutableListOf<VideoItem>()
        try {
            val selection = EXTRA_VIDEO_EXTENSIONS.joinToString(" OR ") {
                MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ?"
            }
            val args = EXTRA_VIDEO_EXTENSIONS.map { "%.$it" }.toTypedArray()
            val collection = MediaStore.Files.getContentUri("external")
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED,
                    MediaStore.Files.FileColumns.DATE_ADDED,
                    MediaStore.Files.FileColumns.RELATIVE_PATH,
                    MediaStore.Files.FileColumns.MIME_TYPE
                ),
                selection,
                args,
                MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val title = cursor.getString(1) ?: continue
                    val size = cursor.getLong(2)
                    if (isBrokenRow(size, null)) continue
                    if (!seen.add(title.lowercase() + "|" + size)) continue
                    val relativePath = cursor.getString(5)?.trim('/') ?: ""
                    val bucket = relativePath.substringAfterLast('/', relativePath)
                        .ifEmpty { "Unknown folder" }
                    extras.add(
                        VideoItem(
                            id = cursor.getLong(0),
                            uri = ContentUris.withAppendedId(collection, cursor.getLong(0)),
                            title = title,
                            durationMs = 0L,
                            sizeBytes = size,
                            dateModifiedSec = cursor.getLong(3),
                            bucketId = bucket.hashCode().toLong(),
                            bucketName = bucket,
                            width = 0,
                            height = 0,
                            dateAddedSec = cursor.getLong(4),
                            hasSrt = false,
                            relativePath = relativePath,
                            mimeType = cursor.getString(6) ?: ""
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // Best effort only; the main video query already succeeded.
        }
        return extras
    }

    private fun srtKey(relativePath: String?, displayName: String): String {
        val base = displayName.substringBeforeLast('.', displayName).lowercase()
        return (relativePath ?: "").lowercase() + "|" + base
    }

    /**
     * All ".srt" files known to MediaStore, as "relativePath|basename"
     * keys, fetched in ONE query. Best effort: scoped storage may hide
     * some files, in which case the SRT badge simply does not show.
     */
    private fun querySrtKeys(resolver: ContentResolver): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptySet()
        val keys = HashSet<String>()
        try {
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.RELATIVE_PATH
                ),
                MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ?",
                arrayOf("%.srt"),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    keys.add(srtKey(cursor.getString(1), name))
                }
            }
        } catch (e: Exception) {
            // Badge is cosmetic; never fail the video query for it.
        }
        return keys
    }

    /** Queries all audio files visible through MediaStore. Call from a background thread. */
    fun queryAllAudio(resolver: ContentResolver): List<AudioItem> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
            projection.add(MediaStore.Audio.Media.IS_PENDING)
            projection.add(MediaStore.Audio.Media.IS_TRASHED)
        }
        val audio = mutableListOf<AudioItem>()
        resolver.query(
            collection,
            projection.toTypedArray(),
            MediaStore.Audio.Media.IS_MUSIC + " != 0",
            null,
            MediaStore.Audio.Media.DATE_MODIFIED + " DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else -1
            val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Audio.Media.IS_PENDING)
            } else -1
            val trashedCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cursor.getColumnIndex(MediaStore.Audio.Media.IS_TRASHED)
            } else -1

            while (cursor.moveToNext()) {
                if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue
                if (trashedCol >= 0 && cursor.getInt(trashedCol) != 0) continue
                if (cursor.getLong(sizeCol) <= 0L) continue
                val id = cursor.getLong(idCol)
                audio.add(
                    AudioItem(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        title = cursor.getString(titleCol)
                            ?: cursor.getString(nameCol)
                            ?: "Audio $id",
                        artist = cursor.getString(artistCol) ?: "",
                        durationMs = cursor.getLong(durationCol),
                        sizeBytes = cursor.getLong(sizeCol),
                        dateModifiedSec = cursor.getLong(dateCol),
                        album = if (albumCol >= 0) {
                            cursor.getString(albumCol) ?: ""
                        } else "",
                        relativePath = if (relCol >= 0) {
                            cursor.getString(relCol) ?: ""
                        } else "",
                        mimeType = if (mimeCol >= 0) {
                            cursor.getString(mimeCol) ?: ""
                        } else "",
                        displayName = cursor.getString(nameCol) ?: ""
                    )
                )
            }
        }
        return audio
    }

    fun queryTitle(resolver: ContentResolver, id: Long): String? {
        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
        resolver.query(
            uri,
            arrayOf(MediaStore.Video.Media.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    fun queryAudioTitle(resolver: ContentResolver, id: Long): String? {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        resolver.query(
            uri,
            arrayOf(MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0) ?: cursor.getString(1)
        }
        return null
    }
}
