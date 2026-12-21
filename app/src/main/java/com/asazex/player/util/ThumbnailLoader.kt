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
import com.asazex.player.R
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

    /** Forget a view that is being recycled so stale results are dropped. */
    fun cancel(imageView: ImageView) {
        imageView.tag = null
    }

    private fun load(
        resolver: ContentResolver,
        uri: Uri,
        cacheKey: String,
        mediaId: Long,
        imageView: ImageView
    ) {
        imageView.tag = cacheKey
        val cached = cache.get(cacheKey)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageResource(R.drawable.bg_thumbnail_placeholder)

        val waiters = pending[cacheKey]
        if (waiters != null) {
            waiters.add(imageView)
            return
        }
        pending[cacheKey] = mutableListOf(imageView)

        // Target size: the view's laid-out size if known, else a sane default
        // for the list thumbnail (112x64dp) / grid cell.
        val density = imageView.resources.displayMetrics.density
        val targetW = if (imageView.width > 0) imageView.width else (160 * density).toInt()
        val targetH = if (imageView.height > 0) imageView.height else (96 * density).toInt()

        executor.execute {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(uri, Size(targetW, targetH), null)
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
