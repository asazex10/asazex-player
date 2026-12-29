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
    /** v3.3: true once watched; NEW label/badge mean unseen, not recent. */
    var watched: Boolean = false

    val extension: String
        get() = title.substringAfterLast('.', "").lowercase()
    /** v3.3: NEW = downloaded/added and not watched even once yet. */
    val isNew: Boolean get() = !watched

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

}

data class VideoFolder(
    val bucketId: Long,
    val name: String,
    val videos: List<VideoItem>
) {
    val cover: VideoItem get() = videos.first()
    /**
     * v3.3: red badge = unseen (never watched) videos in this folder.
     * v3.8 speed: counted once when the folder is built (single O(n)
     * pass), not re-mapped on every row bind / diff check.
     */
    val newCount: Int = videos.count { it.isNew }
}

data class AudioItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    // v3.8: album/folder for the music screen, path/mime/name for
    // Copy/Cut/Paste.
    val album: String = "",
    val relativePath: String = "",
    val mimeType: String = "",
    val displayName: String = ""
) {
    val folderName: String
        get() = relativePath.trim('/').substringAfterLast('/', "")
}
