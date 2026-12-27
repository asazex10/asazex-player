package com.asazex.player.model

import android.net.Uri
import com.asazex.player.util.FormatUtils

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val bucketId: Long,
    val bucketName: String,
    val width: Int,
    val height: Int,
    val dateAddedSec: Long = 0L,
    val hasSrt: Boolean = false,
    /** v3.1: MediaStore RELATIVE_PATH, for Path sorting. */
    val relativePath: String = "",
    /** v3.1: MIME type, for Type sorting. */
    val mimeType: String = ""
) {
    val extension: String
        get() = title.substringAfterLast('.', "").lowercase()
    /** True when the video was added to the device within the last 7 days.
     *  Computed once at construction (background query thread), not per
     *  list bind (v1.9 performance). */
    val isNew: Boolean get() = isNewWithinDays(7)

    /** v2.9: 'New' badge period is a Settings choice (3/7/14/30 days). */
    fun isNewWithinDays(days: Int): Boolean {
        val added = if (dateAddedSec > 0) dateAddedSec else dateModifiedSec
        return com.asazex.player.util.SettingsLogic.isNew(
            added, System.currentTimeMillis() / 1000, days
        )
    }

    /** Precomputed row strings so binding a row does no formatting. */
    val durationText: String = FormatUtils.duration(durationMs)
    val subtitleText: String = buildString {
        append(FormatUtils.fileSize(sizeBytes))
        val date = FormatUtils.date(dateModifiedSec)
        if (date.isNotEmpty()) append("  \u2022  ").append(date)
        if (width > 0 && height > 0) {
            append("  \u2022  ").append(width).append("\u00d7").append(height)
        }
    }

    companion object {
        const val NEW_WINDOW_SEC = 7L * 24 * 60 * 60
    }
}

data class VideoFolder(
    val bucketId: Long,
    val name: String,
    val videos: List<VideoItem>
) {
    val cover: VideoItem get() = videos.first()
    val newCount: Int get() = newCountWithinDays(7)

    fun newCountWithinDays(days: Int): Int =
        videos.count { it.isNewWithinDays(days) }
}

data class AudioItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long
)
