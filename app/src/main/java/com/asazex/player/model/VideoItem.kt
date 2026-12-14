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
    val height: Int
)

data class VideoFolder(
    val bucketId: Long,
    val name: String,
    val videos: List<VideoItem>
) {
    val cover: VideoItem get() = videos.first()
}
