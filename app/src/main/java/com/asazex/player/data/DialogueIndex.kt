package com.asazex.player.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.asazex.player.model.VideoItem
import com.asazex.player.util.DialogueLogic
import java.io.File
import java.nio.ByteBuffer

/**
 * v4.8 ভিডিওর ভেতরে কথা খোঁজা — builds and caches the dialogue
 * index in app-private storage. Sources, in order per video:
 *  (a) a sidecar .srt/.vtt next to the video (same folder, same
 *      basename, optional ".bn"/".en" language suffix),
 *  (b) an embedded text subtitle track read with MediaExtractor
 *      (text/mp4, application/x-subrip, text/vtt, ASS),
 *  (c) nothing — the video is indexed by title only.
 * Privacy (vault) videos are never scanned: they are not in
 * MediaStore and this index only reads MediaStore videos.
 * No AI transcription anywhere; callers say so in the UI.
 */
object DialogueIndex {

    private const val CACHE_FILE = "dialogue_index.tsv"
    private const val META_FILE = "dialogue_index.meta"
    private const val MAX_SUBTITLE_BYTES = 4 * 1024 * 1024

    data class Stats(
        val videos: Int,
        val withDialogue: Int,
        val lines: Int
    )

    /** Cache is fresh when the MediaStore generation is unchanged. */
    fun loadCached(context: Context): List<DialogueLogic.IndexedVideo>? {
        return try {
            val meta = File(context.filesDir, META_FILE)
            val cache = File(context.filesDir, CACHE_FILE)
            if (!meta.exists() || !cache.exists()) return null
            val savedGen = meta.readText().trim().toLongOrNull() ?: return null
            val nowGen = VideoRepository.mediaGeneration(context)
            if (nowGen > 0 && savedGen != nowGen) return null
            val videos = DialogueLogic.decodeIndex(cache.readText())
            videos.ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    fun statsOf(videos: List<DialogueLogic.IndexedVideo>): Stats = Stats(
        videos = videos.size,
        withDialogue = videos.count { it.cues.isNotEmpty() },
        lines = videos.sumOf { it.cues.size }
    )

    /**
     * Full scan on the caller's background thread. [onProgress]
     * reports (done, total) so the screen can show a bar; returns
     * null when [isCancelled] turns true mid-scan.
     */
    fun build(
        context: Context,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean
    ): List<DialogueLogic.IndexedVideo>? {
        val resolver = context.contentResolver
        val videos = VideoRepository.queryAllVideos(
            resolver, VideoRepository.mediaGeneration(context)
        )
        val sidecars = querySidecars(context)
        val out = ArrayList<DialogueLogic.IndexedVideo>(videos.size)
        videos.forEachIndexed { index, video ->
            if (isCancelled()) return null
            onProgress(index, videos.size)
            out.add(indexOne(context, video, sidecars))
        }
        onProgress(videos.size, videos.size)
        try {
            File(context.filesDir, CACHE_FILE)
                .writeText(DialogueLogic.encodeIndex(out))
            File(context.filesDir, META_FILE)
                .writeText(VideoRepository.mediaGeneration(context).toString())
        } catch (e: Exception) {
            // Cache write failure only means the next open rescans.
        }
        return out
    }

    private fun indexOne(
        context: Context,
        video: VideoItem,
        sidecars: Map<String, Uri>
    ): DialogueLogic.IndexedVideo {
        val key = DialogueLogic.videoSidecarKey(video.relativePath, video.title)
        val sidecarUri = sidecars[key]
        if (sidecarUri != null) {
            val cues = readSidecar(context, sidecarUri)
            if (cues.isNotEmpty()) {
                return indexed(video, DialogueLogic.Source.SIDECAR, cues)
            }
        }
        val embedded = readEmbedded(context, video.uri)
        if (embedded.isNotEmpty()) {
            return indexed(video, DialogueLogic.Source.EMBEDDED, embedded)
        }
        return indexed(video, DialogueLogic.Source.TITLE, emptyList())
    }

    private fun indexed(
        video: VideoItem,
        source: DialogueLogic.Source,
        cues: List<DialogueLogic.Cue>
    ) = DialogueLogic.IndexedVideo(
        id = video.id,
        uri = video.uri.toString(),
        title = video.title,
        relativePath = video.relativePath,
        durationMs = video.durationMs,
        source = source,
        cues = cues
    )

    /** All .srt/.vtt files MediaStore can see, by match key. */
    private fun querySidecars(context: Context): Map<String, Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyMap()
        val map = HashMap<String, Uri>()
        try {
            val collection = MediaStore.Files.getContentUri("external")
            context.contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.RELATIVE_PATH
                ),
                MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ? OR " +
                    MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ?",
                arrayOf("%.srt", "%.vtt"),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    val uri = ContentUris.withAppendedId(
                        collection, cursor.getLong(0)
                    )
                    // Exact-basename key first; a language-suffix
                    // key never overwrites an exact match.
                    for (key in DialogueLogic.sidecarKeys(
                        cursor.getString(2) ?: "", name
                    )) {
                        if (key !in map) map[key] = uri
                    }
                }
            }
        } catch (e: Exception) {
            // Scoped storage may hide subtitle files; embedded and
            // title search still work.
        }
        return map
    }

    private fun readSidecar(
        context: Context,
        uri: Uri
    ): List<DialogueLogic.Cue> {
        return try {
            val bytes = context.contentResolver.openInputStream(uri)?.use {
                it.readBytes()
            } ?: return emptyList()
            if (bytes.size > MAX_SUBTITLE_BYTES) return emptyList()
            DialogueLogic.parseSubtitles(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Embedded text subtitle track via MediaExtractor. Only the
     * first text track is read; bitmap subtitle tracks (PGS/VobSub)
     * have no readable text and are skipped honestly.
     */
    private fun readEmbedded(
        context: Context,
        uri: Uri
    ): List<DialogueLogic.Cue> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var mime: String? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val m = format.getString(MediaFormat.KEY_MIME)
                if (DialogueLogic.isEmbeddedTextMime(m)) {
                    track = i
                    mime = m
                    break
                }
            }
            if (track < 0) return emptyList()
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocate(64 * 1024)
            val cues = mutableListOf<DialogueLogic.Cue>()
            while (cues.size < DialogueLogic.MAX_CUES_PER_VIDEO) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val timeUs = extractor.sampleTime
                val bytes = ByteArray(size)
                buffer.rewind()
                buffer.get(bytes, 0, size)
                val text = DialogueLogic.decodeEmbeddedSample(mime, bytes, size)
                if (text.isNotEmpty() && timeUs >= 0) {
                    val startMs = timeUs / 1000
                    // Some containers repeat the same cue; keep one.
                    if (cues.lastOrNull()?.let {
                            it.startMs == startMs && it.text == text
                        } != true
                    ) {
                        cues.add(DialogueLogic.Cue(startMs, startMs, text))
                    }
                }
                if (!extractor.advance()) break
            }
            cues.sortedBy { it.startMs }
        } catch (e: Exception) {
            emptyList()
        } finally {
            try {
                extractor.release()
            } catch (e: Exception) {
                // Nothing to release cleanly; ignore.
            }
        }
    }
}
