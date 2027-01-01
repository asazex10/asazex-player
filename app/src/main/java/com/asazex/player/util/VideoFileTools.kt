package com.asazex.player.util

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.asazex.player.model.VideoItem
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Real file operations behind the video bottom-sheet menu:
 * MP3 / শব্দ বের করো (audio extraction), GIF বানাও, Cut (trim),
 * Properties, and local
 * subtitle search. All heavy work must be called from a background thread.
 */
object VideoFileTools {

    data class SubtitleCandidate(val name: String, val uri: Uri, val score: Int)

    data class ConvertResult(val displayName: String, val isMp3: Boolean)

    // ----- MP3 / শব্দ বের করো (honest audio extraction) -----

    /**
     * v4.5: extracts the first audio track into Music/NSPlayer at
     * original quality. Android has no built-in MP3 encoder and a
     * correct pure-Kotlin MP3 encoder is not feasible reliably, so
     * this never fakes MP3: a track that already is MP3 is saved
     * as a real .mp3 (exact bytes), AAC is remuxed losslessly as
     * .m4a, and other codecs fail with a plain Bengali message.
     * The menu/dialog tell the user this before it runs.
     */
    fun extractAudio(
        context: Context,
        video: VideoItem,
        onProgress: (Int) -> Unit
    ): ConvertResult {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video.uri, null)
            var audioTrack = -1
            var audioFormat: MediaFormat? = null
            var audioMime: String? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    audioFormat = format
                    audioMime = mime
                    break
                }
            }
            if (audioTrack < 0 || audioFormat == null) {
                throw IllegalStateException("এই ভিডিওতে কোনো শব্দ নেই।")
            }
            val plan = GifLogic.audioPlan(audioMime)
            if (plan.kind == GifLogic.AudioKind.UNSUPPORTED) {
                throw IllegalStateException(
                    "এই ভিডিওর শব্দের ধরন ($audioMime) আলাদা করা যাচ্ছে না। " +
                        "আসল ভিডিও ঠিক আছে।"
                )
            }
            extractor.selectTrack(audioTrack)
            val baseName = video.title.substringBeforeLast('.', video.title)
                .replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "audio" }
            val displayName = "$baseName.${plan.extension}"
            val output = createMediaStoreOutput(
                context, displayName, plan.mimeType,
                Environment.DIRECTORY_MUSIC + "/NSPlayer", isAudio = true
            )
            try {
                if (plan.kind == GifLogic.AudioKind.MP3_RAW) {
                    copyRawSamples(extractor, output, video.durationMs, onProgress)
                } else {
                    copySamples(extractor, listOf(audioTrack to audioFormat), output, 0L,
                        Long.MAX_VALUE, video.durationMs, onProgress)
                }
                finishMediaStoreOutput(context, output)
            } catch (e: Exception) {
                deleteMediaStoreOutput(context, output)
                throw e
            }
            return ConvertResult(
                displayName, isMp3 = plan.kind == GifLogic.AudioKind.MP3_RAW
            )
        } finally {
            extractor.release()
        }
    }

    /** Copies compressed samples byte-for-byte (real MP3 track). */
    private fun copyRawSamples(
        extractor: MediaExtractor,
        output: Output,
        totalMs: Long,
        onProgress: (Int) -> Unit
    ) {
        val stream = android.os.ParcelFileDescriptor.AutoCloseOutputStream(output.fd)
        val buffer = ByteBuffer.allocate(1024 * 1024)
        var wroteAny = false
        var lastProgress = -1
        while (true) {
            if (extractor.sampleTrackIndex < 0) break
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            stream.write(buffer.array(), 0, size)
            wroteAny = true
            if (totalMs > 0) {
                val percent = ((extractor.sampleTime / 1000) * 100 / totalMs)
                    .toInt().coerceIn(0, 100)
                if (percent != lastProgress) {
                    lastProgress = percent
                    onProgress(percent)
                }
            }
            extractor.advance()
        }
        stream.flush()
        // The fd is closed by finishMediaStoreOutput via output.fd;
        // AutoCloseOutputStream shares it, so do not close here.
        if (!wroteAny) throw IllegalStateException("শব্দ বের করা যায়নি।")
        onProgress(100)
    }

    // ----- GIF বানাও (v4.5) -----

    data class GifResult(val displayName: String, val uri: Uri, val sizeBytes: Long)
    data class VideoInfo(val durationMs: Long, val width: Int, val height: Int)

    /** Duration/size for the GIF screen (vault file or gallery URI). */
    fun videoInfo(context: Context, uri: Uri): VideoInfo {
        val retriever = MediaMetadataRetriever()
        try {
            setRetrieverSource(context, retriever, uri)
            val duration = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            var w = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: 0
            var h = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
            )?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                val t = w; w = h; h = t
            }
            return VideoInfo(duration, w, h)
        } finally {
            try { retriever.release() } catch (e: Exception) { }
        }
    }

    /** One preview frame at [timeMs], scaled to [width]. Null on failure. */
    fun gifPreviewFrame(
        context: Context, uri: Uri, timeMs: Long, width: Int
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            setRetrieverSource(context, retriever, uri)
            val info = videoInfoFrom(retriever)
            val (w, h) = GifLogic.outputSize(info.width, info.height, width)
            return frameAt(retriever, timeMs, w, h)
        } catch (e: Exception) {
            return null
        } finally {
            try { retriever.release() } catch (e: Exception) { }
        }
    }

    private fun videoInfoFrom(retriever: MediaMetadataRetriever): VideoInfo {
        val duration = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_DURATION
        )?.toLongOrNull() ?: 0L
        var w = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
        )?.toIntOrNull() ?: 0
        var h = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
        )?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
        )?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) {
            val t = w; w = h; h = t
        }
        return VideoInfo(duration, w, h)
    }

    private fun setRetrieverSource(
        context: Context, retriever: MediaMetadataRetriever, uri: Uri
    ) {
        if (uri.scheme == "file") {
            retriever.setDataSource(uri.path ?: throw IllegalStateException("File not found."))
        } else {
            retriever.setDataSource(context, uri)
        }
    }

    private fun frameAt(
        retriever: MediaMetadataRetriever, timeMs: Long, w: Int, h: Int
    ): Bitmap? {
        val timeUs = timeMs * 1000
        val raw: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h
            )
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        }
        if (raw == null) return null
        if (raw.width == w && raw.height == h) return raw
        val scaled = Bitmap.createScaledBitmap(raw, w, h, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    /**
     * Builds an animated GIF (8 fps, looping) from [startMs] for
     * [lengthSec] seconds at [width] px wide, saved to
     * Pictures/NS Player GIFs. Pure-Kotlin encoder (GifLogic);
     * frames come from MediaMetadataRetriever. Two passes: sample
     * colours for one global palette, then encode frame by frame
     * so memory stays flat. Original video untouched; on failure
     * nothing is saved.
     */
    fun makeGif(
        context: Context,
        uri: Uri,
        title: String,
        startMs: Long,
        lengthSec: Int,
        width: Int,
        onProgress: (Int) -> Unit
    ): GifResult {
        val retriever = MediaMetadataRetriever()
        try {
            setRetrieverSource(context, retriever, uri)
            val info = videoInfoFrom(retriever)
            val start = GifLogic.clampStartMs(startMs, info.durationMs)
            val lengthMs = GifLogic.effectiveLengthMs(start, lengthSec, info.durationMs)
            if (lengthMs < 500) {
                throw IllegalStateException("GIF বানানোর মতো অংশ পাওয়া যায়নি।")
            }
            val (w, h) = GifLogic.outputSize(info.width, info.height, width)
            val times = GifLogic.frameTimesMs(start, lengthMs, info.durationMs)

            // Pass 1: sample colours across frames for the palette.
            val samples = ArrayList<Int>(60_000)
            for ((index, timeMs) in times.withIndex()) {
                if (index % 2 != 0 && times.size > 8) continue
                val frame = frameAt(retriever, timeMs, w, h) ?: continue
                try {
                    val pixels = IntArray(w * h)
                    frame.getPixels(pixels, 0, w, 0, 0, w, h)
                    val stride = maxOf(1, pixels.size / 1500)
                    var i = 0
                    while (i < pixels.size && samples.size < 60_000) {
                        samples.add(pixels[i] and 0xFFFFFF)
                        i += stride
                    }
                } finally {
                    frame.recycle()
                }
                onProgress((index + 1) * 20 / times.size)
            }
            if (samples.isEmpty()) {
                throw IllegalStateException("এই ভিডিও থেকে ছবি নেওয়া যাচ্ছে না।")
            }
            val palette = GifLogic.medianCutPalette(
                samples.toIntArray(), 256
            )
            val quantizer = GifLogic.Quantizer(palette)

            val displayName = GifLogic.gifFileName(title, start, lengthSec, w)
            val output = createImageOutput(context, displayName)
            try {
                val counting = CountingOutputStream(
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(output.fd)
                )
                val writer = GifLogic.GifWriter(counting, w, h, palette)
                var written = 0
                for ((index, timeMs) in times.withIndex()) {
                    val frame = frameAt(retriever, timeMs, w, h) ?: continue
                    try {
                        val pixels = IntArray(w * h)
                        frame.getPixels(pixels, 0, w, 0, 0, w, h)
                        for (i in pixels.indices) pixels[i] = pixels[i] and 0xFFFFFF
                        writer.writeFrame(quantizer.indicesFor(pixels))
                        written++
                    } finally {
                        frame.recycle()
                    }
                    onProgress(20 + (index + 1) * 80 / times.size)
                }
                if (written == 0) {
                    throw IllegalStateException("এই ভিডিও থেকে ছবি নেওয়া যাচ্ছে না।")
                }
                writer.finish()
                counting.flush()
                val sizeBytes = counting.count
                finishMediaStoreOutput(context, output)
                onProgress(100)
                return GifResult(displayName, output.uri, sizeBytes)
            } catch (e: Exception) {
                deleteMediaStoreOutput(context, output)
                throw e
            }
        } finally {
            try { retriever.release() } catch (e: Exception) { }
        }
    }

    private class CountingOutputStream(private val inner: OutputStream) :
        OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) { inner.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) {
            inner.write(b, off, len); count += len
        }
        override fun flush() = inner.flush()
        override fun close() = inner.close()
    }

    private fun createImageOutput(context: Context, displayName: String): Output {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/NS Player GIFs"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the GIF file.")
        val fd = resolver.openFileDescriptor(uri, "w")
            ?: throw IllegalStateException("Could not open the GIF file.")
        return Output(uri, fd)
    }

    // ----- Cut (trim) -----

    data class ClipResult(val displayName: String, val uri: Uri)

    /**
     * v4.2: trims [startMs, endMs] of any video [uri] (gallery
     * MediaStore URI or a Privacy vault file URI) into
     * Movies/NS Player Clips by copying compressed samples with
     * MediaMuxer/MediaExtractor — no re-encode, so it is fast and
     * free. The original file is never touched. The clip starts at
     * the keyframe at or before [startMs], so the real start can be
     * a little earlier than chosen; the caller tells the user.
     * Codecs the MP4 muxer cannot hold (e.g. some MKV/AVI tracks)
     * fail with an exception and nothing is saved.
     */
    fun trimClip(
        context: Context,
        uri: Uri,
        title: String,
        startMs: Long,
        endMs: Long,
        onProgress: (Int) -> Unit
    ): ClipResult {
        val extractor = MediaExtractor()
        try {
            setExtractorSource(context, extractor, uri)
            val tracks = mutableListOf<Pair<Int, MediaFormat>>()
            var hasVideo = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && !hasVideo) {
                    tracks.add(i to format)
                    hasVideo = true
                } else if (mime.startsWith("audio/") && tracks.none {
                        it.second.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    }
                ) {
                    tracks.add(i to format)
                }
            }
            if (!hasVideo) throw IllegalStateException("No video track found in this file.")
            tracks.forEach { extractor.selectTrack(it.first) }
            val displayName = ClipLogic.clipFileName(
                title, ClipLogic.Range(startMs, endMs)
            )
            val output = createMediaStoreOutput(
                context, displayName, "video/mp4",
                Environment.DIRECTORY_MOVIES + "/NS Player Clips", isAudio = false
            )
            try {
                copySamples(extractor, tracks, output, startMs, endMs,
                    endMs - startMs, onProgress)
                finishMediaStoreOutput(context, output)
            } catch (e: Exception) {
                deleteMediaStoreOutput(context, output)
                throw e
            }
            return ClipResult(displayName, output.uri)
        } finally {
            extractor.release()
        }
    }

    /** Kept for the old typed-time Cut dialog path. */
    fun trimVideo(
        context: Context,
        video: VideoItem,
        startMs: Long,
        endMs: Long,
        onProgress: (Int) -> Unit
    ): String = trimClip(context, video.uri, video.title, startMs, endMs, onProgress)
        .displayName

    /** MediaExtractor takes a plain path for vault files (file://),
     *  the content resolver for everything else. */
    private fun setExtractorSource(context: Context, extractor: MediaExtractor, uri: Uri) {
        if (uri.scheme == "file") {
            extractor.setDataSource(uri.path ?: throw IllegalStateException("File not found."))
        } else {
            extractor.setDataSource(context, uri, null)
        }
    }

    private class Output(val uri: Uri, val fd: android.os.ParcelFileDescriptor)

    private fun createMediaStoreOutput(
        context: Context,
        displayName: String,
        mimeType: String,
        relativePath: String,
        isAudio: Boolean
    ): Output {
        val resolver = context.contentResolver
        val collection = if (isAudio) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("Could not create the output file.")
        val fd = resolver.openFileDescriptor(uri, "w")
            ?: throw IllegalStateException("Could not open the output file.")
        return Output(uri, fd)
    }

    private fun finishMediaStoreOutput(context: Context, output: Output) {
        output.fd.close()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            context.contentResolver.update(output.uri, values, null, null)
        }
    }

    private fun deleteMediaStoreOutput(context: Context, output: Output) {
        try { output.fd.close() } catch (e: Exception) { /* already closed */ }
        try { context.contentResolver.delete(output.uri, null, null) } catch (e: Exception) { }
    }

    /**
     * Copies selected extractor tracks into an MP4 muxer between
     * [startMs] and [endMs], normalising timestamps to start near zero.
     */
    private fun copySamples(
        extractor: MediaExtractor,
        tracks: List<Pair<Int, MediaFormat>>,
        output: Output,
        startMs: Long,
        endMs: Long,
        totalMs: Long,
        onProgress: (Int) -> Unit
    ) {
        val muxer = MediaMuxer(output.fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val trackMap = HashMap<Int, Int>()
            var maxSampleBytes = 1024 * 1024
            for ((index, format) in tracks) {
                // Muxer rejects some format keys; pass a clean copy.
                trackMap[index] = muxer.addTrack(sanitizedFormat(format))
                // Portrait phone videos carry rotation in the track
                // format; the muxer wants it as an orientation hint.
                if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                    try {
                        val rotation = format.getInteger(MediaFormat.KEY_ROTATION)
                        if (rotation == 90 || rotation == 180 || rotation == 270) {
                            muxer.setOrientationHint(rotation)
                        }
                    } catch (e: Exception) { /* hint only */ }
                }
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    try {
                        maxSampleBytes = maxOf(
                            maxSampleBytes, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        )
                    } catch (e: Exception) { /* keep default */ }
                }
            }
            if (startMs > 0) {
                extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            muxer.start()
            // A 4K keyframe can exceed 1 MB; size for the biggest sample.
            val buffer = ByteBuffer.allocate(maxSampleBytes.coerceAtMost(32 * 1024 * 1024))
            val info = android.media.MediaCodec.BufferInfo()
            var firstPtsUs = -1L
            val lastPtsByTrack = HashMap<Int, Long>()
            var lastProgress = -1
            var wroteAny = false
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                val sampleTimeUs = extractor.sampleTime
                if (sampleTimeUs < 0) break
                if (endMs != Long.MAX_VALUE && sampleTimeUs > endMs * 1000) break
                val muxerTrack = trackMap[trackIndex]
                if (muxerTrack == null) {
                    extractor.advance()
                    continue
                }
                if (firstPtsUs < 0) firstPtsUs = sampleTimeUs
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                // Audio can start a touch before the video keyframe;
                // keep every track's timestamps strictly increasing,
                // which the muxer requires.
                var ptsUs = (sampleTimeUs - firstPtsUs).coerceAtLeast(0)
                val lastPts = lastPtsByTrack[muxerTrack]
                if (lastPts != null && ptsUs <= lastPts) ptsUs = lastPts + 1
                lastPtsByTrack[muxerTrack] = ptsUs
                info.presentationTimeUs = ptsUs
                info.flags = if (extractor.sampleFlags and
                    MediaExtractor.SAMPLE_FLAG_SYNC != 0
                ) {
                    android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(muxerTrack, buffer, info)
                wroteAny = true
                if (totalMs > 0) {
                    val doneMs = (sampleTimeUs / 1000) - startMs
                    val percent = (doneMs * 100 / totalMs).toInt().coerceIn(0, 100)
                    if (percent != lastProgress) {
                        lastProgress = percent
                        onProgress(percent)
                    }
                }
                extractor.advance()
            }
            if (!wroteAny) throw IllegalStateException("Nothing could be copied from this file.")
            onProgress(100)
        } finally {
            try { muxer.stop() } catch (e: Exception) { /* nothing written */ }
            muxer.release()
        }
    }

    /** MediaMuxer.addTrack rejects formats carrying decoder-only keys. */
    private fun sanitizedFormat(format: MediaFormat): MediaFormat {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: "video/mp4"
        val clean = MediaFormat()
        clean.setString(MediaFormat.KEY_MIME, mime)
        val intKeys = listOf(
            MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT,
            MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT,
            MediaFormat.KEY_BIT_RATE, MediaFormat.KEY_FRAME_RATE,
            MediaFormat.KEY_ROTATION, MediaFormat.KEY_MAX_INPUT_SIZE
        )
        for (key in intKeys) {
            if (format.containsKey(key)) {
                try { clean.setInteger(key, format.getInteger(key)) } catch (e: Exception) { }
            }
        }
        // Codec-specific data (csd-0, csd-1) is required for AAC/H.264.
        for (key in listOf("csd-0", "csd-1", "csd-2")) {
            if (format.containsKey(key)) {
                try {
                    format.getByteBuffer(key)?.let { clean.setByteBuffer(key, it) }
                } catch (e: Exception) { }
            }
        }
        return clean
    }

    // ----- Properties -----

    fun propertiesText(context: Context, video: VideoItem): String {
        val lines = mutableListOf<String>()
        lines.add("Name: ${video.title}")
        lines.add("Folder: ${video.bucketName}")
        lines.add("Duration: ${FormatUtils.duration(video.durationMs)}")
        lines.add("Size: ${FormatUtils.fileSize(video.sizeBytes)}")
        if (video.width > 0 && video.height > 0) {
            lines.add("Resolution: ${video.width} × ${video.height}")
        }
        if (video.dateAddedSec > 0) lines.add("Added: ${FormatUtils.date(video.dateAddedSec)}")
        if (video.dateModifiedSec > 0) {
            lines.add("Modified: ${FormatUtils.date(video.dateModifiedSec)}")
        }
        // Codec details from the container, best effort.
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video.uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val kind = when {
                    mime.startsWith("video/") -> "Video codec"
                    mime.startsWith("audio/") -> "Audio codec"
                    mime.startsWith("text/") -> "Subtitle track"
                    else -> "Track"
                }
                val extra = StringBuilder()
                if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    extra.append(", ${format.getInteger(MediaFormat.KEY_BIT_RATE) / 1000} kbps")
                }
                if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    extra.append(", ${format.getInteger(MediaFormat.KEY_SAMPLE_RATE)} Hz")
                }
                if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    extra.append(", ${format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)} ch")
                }
                lines.add("$kind: $mime$extra")
            }
        } catch (e: Exception) {
            // Properties still useful without codec lines.
        } finally {
            extractor.release()
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, video.uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.takeIf { it != "0" }
                ?.let { lines.add("Rotation: $it°") }
        } catch (e: Exception) {
            // ignore
        } finally {
            try { retriever.release() } catch (e: Exception) { }
        }
        lines.add("Path: ${video.uri}")
        return lines.joinToString("\n")
    }

    // ----- Local subtitle search -----

    /**
     * Searches the device for subtitle files matching this video: same-folder
     * files (best effort under scoped storage), common folders, and the
     * MediaStore files index. No online search (no API key / no internet
     * permission in the app).
     */
    fun searchLocalSubtitles(context: Context, video: VideoItem): List<SubtitleCandidate> {
        val found = LinkedHashMap<String, SubtitleCandidate>()

        fun consider(name: String, uri: Uri) {
            val score = MediaFileOps.subtitleMatchScore(video.title, name)
            if (score > 0) {
                val key = uri.toString()
                val existing = found[key]
                if (existing == null || score > existing.score) {
                    found[key] = SubtitleCandidate(name, uri, score)
                }
            }
        }

        // 1) MediaStore files index (may be empty for subtitle files under
        //    scoped storage, but costs nothing to try).
        try {
            val collection = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME
            )
            val selection = MediaFileOps.SUBTITLE_EXTENSIONS.joinToString(" OR ") {
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
            }
            val args = MediaFileOps.SUBTITLE_EXTENSIONS.map { "%.$it" }.toTypedArray()
            context.contentResolver.query(collection, projection, selection, args, null)
                ?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol =
                        cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol) ?: continue
                        val uri = android.content.ContentUris.withAppendedId(
                            collection, cursor.getLong(idCol)
                        )
                        consider(name, uri)
                    }
                }
        } catch (e: Exception) {
            // Scoped storage may block this; folder scan below still runs.
        }

        // 2) Common folders on shared storage (visible only where Android
        //    still allows direct file access; failures are silent).
        val roots = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            Environment.getExternalStorageDirectory()
        )
        for (root in roots) {
            scanFolder(root, depth = 1) { file -> consider(file.name, Uri.fromFile(file)) }
        }

        return found.values.sortedByDescending { it.score }
    }

    private fun scanFolder(dir: File?, depth: Int, onFile: (File) -> Unit) {
        if (dir == null || depth < 0) return
        val children = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return
        for (child in children) {
            try {
                if (child.isFile && MediaFileOps.isSubtitleFile(child.name)) {
                    onFile(child)
                } else if (child.isDirectory && depth > 0 && !child.name.startsWith(".")) {
                    scanFolder(child, depth - 1, onFile)
                }
            } catch (e: Exception) {
                // Skip unreadable entries.
            }
        }
    }
}
