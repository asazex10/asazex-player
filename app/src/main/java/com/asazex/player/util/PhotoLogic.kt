package com.asazex.player.util

/**
 * Pure (Android-free) photo grouping / sorting / filtering logic for the
 * v2.6 Photos section, unit-tested on the JVM. The Android layer
 * (PhotoItem / PhotoRepository) wraps [PhotoMeta] with a content Uri.
 */
object PhotoLogic {

    /** Bucket id used for the synthetic "All Photos" folder row. */
    const val ALL_PHOTOS_BUCKET_ID = -999L

    enum class Sort { DATE, NAME, SIZE }

    data class PhotoMeta(
        val id: Long,
        val title: String,
        val bucketId: Long,
        val bucketName: String,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val width: Int,
        val height: Int,
        val mimeType: String = "",
        val dateAddedSec: Long = 0L,
        val relativePath: String = ""
    ) {
        val isGif: Boolean
            get() = mimeType.equals("image/gif", ignoreCase = true) ||
                title.endsWith(".gif", ignoreCase = true)

        val isNew: Boolean
            get() {
                val added = if (dateAddedSec > 0) dateAddedSec else dateModifiedSec
                return added > 0 &&
                    (System.currentTimeMillis() / 1000 - added) in 0..NEW_WINDOW_SEC
            }
    }

    data class PhotoFolderMeta(
        val bucketId: Long,
        val name: String,
        val photos: List<PhotoMeta>
    ) {
        val cover: PhotoMeta get() = photos.first()
        val newCount: Int get() = photos.count { it.isNew }
    }

    const val NEW_WINDOW_SEC = 7L * 24 * 60 * 60

    fun sortPhotos(photos: List<PhotoMeta>, sort: Sort): List<PhotoMeta> =
        when (sort) {
            Sort.DATE -> photos.sortedByDescending { it.dateModifiedSec }
            Sort.NAME -> photos.sortedBy { it.title.lowercase() }
            Sort.SIZE -> photos.sortedByDescending { it.sizeBytes }
        }

    /**
     * Group photos into folders by MediaStore bucket. Photos inside each
     * folder are sorted with [sort]; folders are ordered by name (A-Z),
     * matching the video Folders screen. Blank bucket names fall back to
     * "Unknown folder".
     */
    fun groupFolders(photos: List<PhotoMeta>, sort: Sort): List<PhotoFolderMeta> =
        photos.groupBy { it.bucketId }
            .map { (bucketId, inBucket) ->
                PhotoFolderMeta(
                    bucketId = bucketId,
                    name = inBucket.first().bucketName.ifBlank { "Unknown folder" },
                    photos = sortPhotos(inBucket, sort)
                )
            }
            .sortedBy { it.name.lowercase() }

    /** Synthetic "All Photos" folder (cover = first after sorting). */
    fun allPhotosFolder(
        photos: List<PhotoMeta>,
        sort: Sort,
        name: String = "All Photos"
    ): PhotoFolderMeta? =
        if (photos.isEmpty()) null
        else PhotoFolderMeta(ALL_PHOTOS_BUCKET_ID, name, sortPhotos(photos, sort))

    fun filterByQuery(photos: List<PhotoMeta>, query: String): List<PhotoMeta> =
        if (query.isBlank()) photos
        else photos.filter { it.title.contains(query, ignoreCase = true) }

    fun filterFoldersByQuery(
        folders: List<PhotoFolderMeta>,
        query: String
    ): List<PhotoFolderMeta> =
        if (query.isBlank()) folders
        else folders.filter { it.name.contains(query, ignoreCase = true) }

    /**
     * BitmapFactory inSampleSize (power of two) so a full-screen decode
     * never loads a huge photo at native resolution: the decoded size
     * stays >= [maxDim] on the long side where possible, but bounded.
     */
    fun sampleSize(width: Int, height: Int, maxDim: Int): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        var sample = 1
        var w = width
        var h = height
        // Halve while the long side is above maxDim and halving still
        // leaves at least maxDim/2, so the result lands near maxDim
        // without ever decoding a huge photo at native size.
        while (maxOf(w, h) > maxDim && maxOf(w, h) / 2 >= maxDim / 2) {
            w /= 2
            h /= 2
            sample *= 2
            if (sample >= 64) break
        }
        return sample
    }

    /** Next/previous index with wrap-around; -1 when the list is empty. */
    fun steppedIndex(current: Int, delta: Int, size: Int): Int {
        if (size <= 0) return -1
        val next = (current + delta) % size
        return if (next < 0) next + size else next
    }
}
