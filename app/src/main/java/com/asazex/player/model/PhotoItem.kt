package com.asazex.player.model

import android.net.Uri
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.PhotoLogic

/** A gallery photo: pure metadata plus its MediaStore content Uri. */
data class PhotoItem(
    val meta: PhotoLogic.PhotoMeta,
    val uri: Uri
) {
    val id: Long get() = meta.id
    val title: String get() = meta.title
    val bucketId: Long get() = meta.bucketId
    val bucketName: String get() = meta.bucketName
    val sizeBytes: Long get() = meta.sizeBytes
    val dateModifiedSec: Long get() = meta.dateModifiedSec
    val width: Int get() = meta.width
    val height: Int get() = meta.height
    val mimeType: String get() = meta.mimeType
    val isGif: Boolean get() = meta.isGif
    val isNew: Boolean get() = meta.isNew
    val relativePath: String get() = meta.relativePath

    /** Precomputed info line so binding/viewing does no formatting. */
    val infoText: String = buildString {
        val date = FormatUtils.date(dateModifiedSec)
        if (date.isNotEmpty()) append(date).append("  \u2022  ")
        append(FormatUtils.fileSize(sizeBytes))
        if (width > 0 && height > 0) {
            append("  \u2022  ").append(width).append("\u00d7").append(height)
        }
    }
}

data class PhotoFolder(
    val bucketId: Long,
    val name: String,
    val photos: List<PhotoItem>
) {
    val cover: PhotoItem get() = photos.first()
    /** v3.8 speed: counted once at build, not per bind. */
    val newCount: Int = photos.count { it.isNew }
    val isAllPhotos: Boolean get() = bucketId == PhotoLogic.ALL_PHOTOS_BUCKET_ID
}
