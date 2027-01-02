package com.asazex.player.util

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Loads video/audio thumbnails off the main thread.
 * - Decodes at (roughly) the size the ImageView actually shows, not full size.
 * - Memory cache sized to the device heap; recycled holders are protected by
 *   a tag check, and in-flight duplicate requests for the same item are merged.
 */
object ThumbnailLoader {

    // v5.1: newest request first. During a fast fling the rows now
    // on screen were requested last, so they decode before stale
    // queued rows that already scrolled past (those are also
    // skipped entirely once every waiter has cancelled, below).
    private class PrioritizedTask(
        private val sequence: Long,
        private val task: Runnable
    ) : Runnable, Comparable<PrioritizedTask> {
        override fun run() = task.run()
        override fun compareTo(other: PrioritizedTask): Int =
            other.sequence.compareTo(sequence)
    }

    private val sequence = AtomicLong(0)
    private val executor = ThreadPoolExecutor(
        4, 4, 0L, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>()
    )

    private fun enqueue(task: Runnable) {
        executor.execute(
            PrioritizedTask(sequence.incrementAndGet(), task)
        )
    }

    /** Run before queued thumbnails (disk-cache setup). */
    private fun enqueueFirst(task: Runnable) {
        executor.execute(PrioritizedTask(Long.MAX_VALUE, task))
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // Keys whose waiters all cancelled before decode started.
    // Written on the main thread, read on worker threads.
    private val cancelledKeys: MutableSet<String> =
        ConcurrentHashMap.newKeySet()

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

    /** v4.1 duplicate finder rows: any media kind by uri + key. */
    fun loadAny(
        resolver: ContentResolver,
        uri: Uri,
        cacheKey: String,
        mediaId: Long,
        imageView: ImageView,
        isImage: Boolean = false
    ) {
        load(resolver, uri, cacheKey, mediaId, imageView, isImage)
    }

    /**
     * v4.7 folder cover: a picture copied into app-private storage.
     * Same memory cache and tag guard as media thumbnails; the key
     * carries the file's modified time so a replaced cover reloads.
     */
    fun loadLocalFile(file: File, imageView: ImageView) {
        val cacheKey = "cover|" + file.absolutePath + "|" +
            file.lastModified()
        detachView(imageView, cacheKey)
        imageView.tag = cacheKey
        cache.get(cacheKey)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.setImageDrawable(null)
        // Live request again (an older queued task for the same
        // cover may then also decode; harmless duplicate).
        cancelledKeys.remove(cacheKey)
        enqueue {
            if (cancelledKeys.remove(cacheKey)) return@enqueue
            val bitmap = try {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 192 &&
                    bounds.outHeight / (sample * 2) >= 192
                ) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } catch (e: Exception) {
                null
            }
            if (bitmap != null) cache.put(cacheKey, bitmap)
            mainHandler.post {
                if (imageView.tag == cacheKey && bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
    }

    /**
     * Forget a view that is being recycled: stale results are dropped
     * and the view leaves the waiter list, so off-screen loads do not
     * keep recycled holders (or deliver to them) — v3.8 speed.
     */
    fun cancel(imageView: ImageView) {
        val key = imageView.tag as? String
        imageView.tag = null
        if (key != null) {
            val waiters = pending[key]
            if (waiters != null) {
                waiters.remove(imageView)
                if (waiters.isEmpty()) {
                    // v5.1: nobody wants this bitmap any more; if
                    // the decode has not started it is skipped
                    // instead of blocking visible rows. The pending
                    // entry stays so a quick rebind of the same item
                    // rejoins (and un-cancels) the same request.
                    cancelledKeys.add(key)
                }
            } else if (key.startsWith("cover|")) {
                cancelledKeys.add(key)
            }
        }
    }

    /**
     * A holder rebound to a different item without a recycle
     * callback: leave the old key's waiter list so its decode can
     * be skipped when nobody else waits for it. Main thread only.
     */
    private fun detachView(imageView: ImageView, newKey: String) {
        val oldKey = imageView.tag as? String ?: return
        if (oldKey == newKey) return
        val waiters = pending[oldKey]
        if (waiters != null) {
            waiters.remove(imageView)
            if (waiters.isEmpty()) cancelledKeys.add(oldKey)
        } else if (oldKey.startsWith("cover|")) {
            cancelledKeys.add(oldKey)
        }
    }

    // v3.8 disk cache: thumbnails survive app restarts, so scrolling
    // the folder/video/photo lists after reopening does not re-decode
    // everything through MediaStore again.
    @Volatile private var diskDir: File? = null

    fun initDiskCache(cacheDir: File) {
        if (diskDir != null) return
        enqueueFirst {
            try {
                val dir = File(cacheDir, "thumbs").apply { mkdirs() }
                // Bound the cache: drop oldest files past ~24MB.
                val files = dir.listFiles()?.sortedBy { it.lastModified() }
                    ?: emptyList()
                var total = files.sumOf { it.length() }
                for (file in files) {
                    if (total <= 24L * 1024 * 1024) break
                    total -= file.length()
                    file.delete()
                }
                diskDir = dir
            } catch (e: Exception) {
                // Disk cache is best-effort.
            }
        }
    }

    private fun diskFile(cacheKey: String): File? {
        val dir = diskDir ?: return null
        val hash = MessageDigest.getInstance("MD5")
            .digest(cacheKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.jpg")
    }

    private fun readDisk(cacheKey: String, targetW: Int, targetH: Int): Bitmap? {
        val file = diskFile(cacheKey) ?: return null
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetW &&
                bounds.outHeight / (sample * 2) >= targetH
            ) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun writeDisk(cacheKey: String, bitmap: Bitmap) {
        try {
            val file = diskFile(cacheKey) ?: return
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
        } catch (e: Exception) {
            // Best effort.
        }
    }

    private fun load(
        resolver: ContentResolver,
        uri: Uri,
        cacheKey: String,
        mediaId: Long,
        imageView: ImageView,
        isImage: Boolean = false
    ) {
        detachView(imageView, cacheKey)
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
            // A live waiter again: do not skip this decode.
            cancelledKeys.remove(cacheKey)
            return
        }
        pending[cacheKey] = mutableListOf(imageView)
        cancelledKeys.remove(cacheKey)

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

        enqueueDecode(
            resolver, uri, cacheKey, mediaId, isImage, targetW, targetH
        )
    }

    private fun enqueueDecode(
        resolver: ContentResolver,
        uri: Uri,
        cacheKey: String,
        mediaId: Long,
        isImage: Boolean,
        targetW: Int,
        targetH: Int
    ) {
        enqueue {
            if (cancelledKeys.remove(cacheKey)) {
                // Every waiter cancelled before decode started.
                // Decide on the main thread (pending lives there):
                // a waiter that rejoined in the meantime re-queues
                // the decode, otherwise the request is dropped
                // without marking the thumbnail as failed.
                mainHandler.post {
                    val waiters = pending[cacheKey]
                    if (waiters != null &&
                        waiters.any { it.tag == cacheKey }
                    ) {
                        enqueueDecode(
                            resolver, uri, cacheKey, mediaId,
                            isImage, targetW, targetH
                        )
                    } else {
                        pending.remove(cacheKey)
                    }
                }
                return@enqueue
            }
            val bitmap = readDisk(cacheKey, targetW, targetH) ?: try {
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
            if (bitmap != null) {
                cache.put(cacheKey, bitmap)
                writeDisk(cacheKey, bitmap)
            }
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
