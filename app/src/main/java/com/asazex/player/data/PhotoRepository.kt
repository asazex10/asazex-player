package com.asazex.player.data

import android.content.ContentResolver
import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import com.asazex.player.model.PhotoItem
import com.asazex.player.util.PhotoLogic

object PhotoRepository {

    /**
     * Queries all photos visible through MediaStore.Images (v2.6 Photos
     * section). Call from a background thread; needs READ_MEDIA_IMAGES
     * (Android 13+) or READ_EXTERNAL_STORAGE (older).
     */
    fun queryAllPhotos(resolver: ContentResolver): List<PhotoItem> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Images.Media.RELATIVE_PATH)
            projection.add(MediaStore.Images.Media.IS_PENDING)
            projection.add(MediaStore.Images.Media.IS_TRASHED)
            // v3.8 speed: no DATA / per-row File.exists() (see
            // VideoRepository) — that stat per photo made Photos slow.
        }
        val photos = mutableListOf<PhotoItem>()
        resolver.query(
            collection,
            projection.toTypedArray(),
            null,
            null,
            MediaStore.Images.Media.DATE_MODIFIED + " DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
            val bucketNameCol =
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)

            val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
            } else {
                -1
            }
            val trashedCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cursor.getColumnIndex(MediaStore.Images.Media.IS_TRASHED)
            } else {
                -1
            }
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                -1
            }
            while (cursor.moveToNext()) {
                if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue
                if (trashedCol >= 0 && cursor.getInt(trashedCol) != 0) continue
                if (VideoRepository.isBrokenRow(
                        cursor.getLong(sizeCol), null
                    )
                ) continue
                val id = cursor.getLong(idCol)
                photos.add(
                    PhotoItem(
                        meta = PhotoLogic.PhotoMeta(
                            id = id,
                            title = cursor.getString(nameCol) ?: "Photo $id",
                            bucketId = cursor.getLong(bucketIdCol),
                            bucketName = cursor.getString(bucketNameCol)
                                ?: "Unknown folder",
                            sizeBytes = cursor.getLong(sizeCol),
                            dateModifiedSec = cursor.getLong(dateCol),
                            width = cursor.getInt(widthCol),
                            height = cursor.getInt(heightCol),
                            mimeType = cursor.getString(mimeCol) ?: "",
                            dateAddedSec = cursor.getLong(addedCol),
                            relativePath = if (relCol >= 0) {
                                cursor.getString(relCol) ?: ""
                            } else ""
                        ),
                        uri = ContentUris.withAppendedId(collection, id)
                    )
                )
            }
        }
        return photos
    }
}
