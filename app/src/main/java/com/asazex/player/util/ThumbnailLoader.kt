package com.asazex.player.util

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import com.asazex.player.model.PhotoItem
import com.asazex.player.model.VideoItem
import java.util.concurrent.Executors

/**
 * Loads video/audio thumbnails off the main thread.
 * - Decodes at (roughly) the size the ImageView actually shows, not full size.
 * - Memory cache sized to the device heap; recycled holders are protected by
 *   a tag check, and in-flight duplicate requests for the same item are merged.
 */
object ThumbnailLoader {

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val cache = object : LruCache<String, Bitmap>(cacheSizeKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    // cacheKey -> views waiting for that bitmap (main thread only)
    private val pending = mutableMapOf<String, MutableList<ImageView>>()

    // v3.7 speed: remember failed thumbnails briefly so scrolling
    // past a broken/orphan entry does not re-decode (and stall) on
    // every bind. Main thread only.
    private val failedAt = mutableMapOf<String, Long>()
    private const val FAILED_TTL_MS = 60_000L

    private fun cacheSizeKb(): Int {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024).toInt()
        return (maxKb / 8).coerceIn(8 * 1024, 48 * 1024)
    }

    fun load(resolver: ContentResolver, video: VideoItem, imageView: ImageView) {
        load(resolver, video.uri, "v${video.id}", video.id, imageView)
    }

    fun loadAudio(resolver: ContentResolver, uri: Uri, id: Long, imageView: ImageView) {
        load(resolver, uri, "a$id", id, imageView)
    }

    /**
     * Photo thumbnail (v2.6): exact-size decode capped at 384px, shared
     * cache/dedupe with video thumbnails. Never a full-size decode, so a
     * grid of thousands of photos scrolls smoothly.
     */
    fun loadPhoto(resolver: ContentResolver, photo: PhotoItem, imageView: ImageView) {
        load(resolver, photo.uri, "p${photo.id}", photo.id, imageView, isImage = true)
    }

    /** Forget a view that is being recycled so stale results are dropped. */
    fun cancel(imageView: ImageView) {
        imageView.tag = null
    }

    private fun load(
        resolver: ContentResolver,
        uri: Uri,
        cacheKey: String,
        mediaId: Long,
        imageView: ImageView,
        isImage: Boolean = false
    ) {
        imageView.tag = cacheKey
        val cached = cache.get(cacheKey)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        val failed = failedAt[cacheKey]
        if (failed != null &&
            System.currentTimeMillis() - failed < FAILED_TTL_MS
        ) {
            imageView.setImageDrawable(null)
            return
        }
        // Layout background is already the placeholder; just clear the
        // old bitmap instead of decoding a drawable on every bind.
        imageView.setImageDrawable(null)

        val waiters = pending[cacheKey]
        if (waiters != null) {
            waiters.add(imageView)
            return
        }
        pending[cacheKey] = mutableListOf(imageView)

        // Target size: the view's laid-out size if known, else a sane default
        // for the list thumbnail (112x64dp) / grid cell.
        val density = imageView.resources.displayMetrics.density
        // List thumbnail is 112x64dp; cap decode size so a big grid cell
        // never triggers a huge bitmap decode (v1.9).
        val defaultW = if (isImage) 128 else 112
        val defaultH = if (isImage) 128 else 64
        val targetW = (if (imageView.width > 0) imageView.width
            else (defaultW * density).toInt()).coerceAtMost(384)
        val targetH = (if (imageView.height > 0) imageView.height
            else (defaultH * density).toInt()).coerceAtMost(384)

        executor.execute {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(uri, Size(targetW, targetH), null)
                } else if (isImage) {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Thumbnails.getThumbnail(
                        resolver,
                        mediaId,
                        MediaStore.Images.Thumbnails.MINI_KIND,
                        null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        resolver,
                        mediaId,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                }
            } catch (e: Exception) {
                null
            }
            if (bitmap != null) cache.put(cacheKey, bitmap)
            mainHandler.post {
                if (bitmap == null) {
                    failedAt[cacheKey] = System.currentTimeMillis()
                } else {
                    failedAt.remove(cacheKey)
                }
                val views = pending.remove(cacheKey).orEmpty()
                if (bitmap != null) {
                    for (view in views) {
                        if (view.tag == cacheKey) view.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }
}
