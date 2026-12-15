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
import com.asazex.player.model.VideoItem
import java.util.concurrent.Executors

/** Loads video/audio thumbnails off the main thread with a small in-memory cache. */
object ThumbnailLoader {

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(64 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(resolver: ContentResolver, video: VideoItem, imageView: ImageView) {
        load(resolver, video.uri, "v${video.id}", video.id, imageView)
    }

    fun loadAudio(resolver: ContentResolver, uri: Uri, id: Long, imageView: ImageView) {
        load(resolver, uri, "a$id", id, imageView)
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
        imageView.setImageBitmap(null)
        executor.execute {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(uri, Size(384, 384), null)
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
            if (bitmap != null) {
                cache.put(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == cacheKey) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }
}
