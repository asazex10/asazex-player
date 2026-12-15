package com.asazex.player.model

import android.net.Uri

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
    val hasSrt: Boolean = false
) {
    /** True when the video was added to the device within the last 7 days. */
    val isNew: Boolean
        get() {
            val added = if (dateAddedSec > 0) dateAddedSec else dateModifiedSec
            if (added <= 0) return false
            val nowSec = System.currentTimeMillis() / 1000
            return nowSec - added in 0..NEW_WINDOW_SEC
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
    val newCount: Int get() = videos.count { it.isNew }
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
