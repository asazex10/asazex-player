package com.asazex.player.util

import android.content.ContentValues
import android.content.Context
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
import java.nio.ByteBuffer

/**
 * Real file operations behind the video bottom-sheet menu:
 * Convert to MP3 (audio extraction), Cut (trim), Properties, and local
 * subtitle search. All heavy work must be called from a background thread.
 */
object VideoFileTools {

    data class SubtitleCandidate(val name: String, val uri: Uri, val score: Int)

    data class ConvertResult(val displayName: String, val isMp3: Boolean)

    // ----- Convert to MP3 (audio extraction) -----

    /**
     * Extracts the first audio track into Music/NSPlayer.
     * Android has no built-in MP3 encoder, so the audio is copied losslessly
     * into an .m4a file (same quality, plays everywhere). The caller must
     * tell the user honestly that the result is M4A, not MP3.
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
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    audioFormat = format
                    break
                }
            }
            if (audioTrack < 0 || audioFormat == null) {
                throw IllegalStateException("This video has no audio track to convert.")
            }
            extractor.selectTrack(audioTrack)
            val baseName = video.title.substringBeforeLast('.', video.title)
                .replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "audio" }
            val displayName = "$baseName.m4a"
            val output = createMediaStoreOutput(
                context, displayName, "audio/mp4",
                Environment.DIRECTORY_MUSIC + "/NSPlayer", isAudio = true
            )
            try {
                copySamples(extractor, listOf(audioTrack to audioFormat), output, 0L,
                    Long.MAX_VALUE, video.durationMs, onProgress)
                finishMediaStoreOutput(context, output)
            } catch (e: Exception) {
                deleteMediaStoreOutput(context, output)
                throw e
            }
            return ConvertResult(displayName, isMp3 = false)
        } finally {
            extractor.release()
        }
    }

    // ----- Cut (trim) -----

    /**
     * Trims [startMs, endMs] into Movies/NSPlayer by copying compressed
     * samples (no re-encode, so it is fast). The clip starts at the keyframe
     * at or before [startMs], so the real start can be a little earlier.
     */
    fun trimVideo(
        context: Context,
        video: VideoItem,
        startMs: Long,
        endMs: Long,
        onProgress: (Int) -> Unit
    ): String {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video.uri, null)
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
            val baseName = video.title.substringBeforeLast('.', video.title)
                .replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "clip" }
            val displayName = "${baseName}_cut.mp4"
            val output = createMediaStoreOutput(
                context, displayName, "video/mp4",
                Environment.DIRECTORY_MOVIES + "/NSPlayer", isAudio = false
            )
            try {
                copySamples(extractor, tracks, output, startMs, endMs,
                    endMs - startMs, onProgress)
                finishMediaStoreOutput(context, output)
            } catch (e: Exception) {
                deleteMediaStoreOutput(context, output)
                throw e
            }
            return displayName
        } finally {
            extractor.release()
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
            for ((index, format) in tracks) {
                // Muxer rejects some format keys; pass a clean copy.
                trackMap[index] = muxer.addTrack(sanitizedFormat(format))
            }
            if (startMs > 0) {
                extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            muxer.start()
            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            var firstPtsUs = -1L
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
                info.presentationTimeUs = (sampleTimeUs - firstPtsUs).coerceAtLeast(0)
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
