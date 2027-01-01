package com.asazex.player.util

import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v4.5 GIF maker + honest audio-extract planning, pure Kotlin so it
 * unit-tests on the JVM. No library: the GIF encoder below is a
 * compact GIF89a writer (global palette from median-cut quantizing,
 * LZW compression, NETSCAPE loop extension). Free, offline.
 *
 * Audio: Android ships no MP3 encoder and a correct pure-Kotlin MP3
 * encoder is a huge, error-prone codec, so we never fake it. The
 * plan is honest: if the video's own audio track already is MP3,
 * those exact MP3 bytes are saved as .mp3; AAC audio is remuxed
 * losslessly as .m4a (original quality, plays everywhere); other
 * codecs are refused with a plain message instead of a wrong file.
 */
object GifLogic {

    const val FPS = 8
    const val DELAY_CS = 13 // 100/8 = 12.5 -> 13 centiseconds
    const val MIN_LENGTH_SEC = 2
    const val MAX_LENGTH_SEC = 10
    const val WIDTH_SMALL = 320
    const val WIDTH_LARGE = 480
    const val MAX_HEIGHT = 960
    const val SLIDER_MAX = 10_000

    // ----- choice maths -----

    fun clampLengthSec(sec: Int): Int = sec.coerceIn(MIN_LENGTH_SEC, MAX_LENGTH_SEC)

    /** Start clamped so at least [MIN_LENGTH_SEC] (or the whole
     *  short video) remains after it. */
    fun clampStartMs(startMs: Long, totalMs: Long): Long {
        if (totalMs <= 0L) return 0L
        val room = totalMs - min(MIN_LENGTH_SEC * 1000L, totalMs)
        return startMs.coerceIn(0L, max(0L, room))
    }

    /** Effective GIF length: chosen seconds, cut at the video end. */
    fun effectiveLengthMs(startMs: Long, lengthSec: Int, totalMs: Long): Long {
        val want = clampLengthSec(lengthSec) * 1000L
        if (totalMs <= 0L) return want
        return min(want, max(0L, totalMs - startMs))
    }

    fun frameCount(lengthMs: Long): Int =
        max(1, (lengthMs * FPS / 1000L).toInt())

    /** Frame timestamps (ms) evenly spread from the start. */
    fun frameTimesMs(startMs: Long, lengthMs: Long, totalMs: Long): List<Long> {
        val count = frameCount(lengthMs)
        val step = 1000L / FPS
        return (0 until count).map { i ->
            val t = startMs + i * step
            if (totalMs > 0L) min(t, max(0L, totalMs - 1)) else t
        }
    }

    fun progressFor(ms: Long, totalMs: Long): Int {
        if (totalMs <= 0L) return 0
        return (ms.coerceIn(0L, totalMs) * SLIDER_MAX / totalMs).toInt()
            .coerceIn(0, SLIDER_MAX)
    }

    fun msForProgress(progress: Int, totalMs: Long): Long {
        if (totalMs <= 0L) return 0L
        return progress.coerceIn(0, SLIDER_MAX).toLong() * totalMs / SLIDER_MAX
    }

    /** Output size: chosen width, never upscale, aspect kept,
     *  height capped so a tall portrait GIF stays a sane size. */
    fun outputSize(srcW: Int, srcH: Int, targetW: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return targetW to (targetW * 9 / 16)
        var w = min(srcW, targetW)
        var h = max(2, (srcH.toDouble() * w / srcW).roundToInt())
        if (h > MAX_HEIGHT) {
            w = max(2, (w.toDouble() * MAX_HEIGHT / h).roundToInt())
            h = MAX_HEIGHT
        }
        return w to h
    }

    fun gifFileName(title: String, startMs: Long, lengthSec: Int, width: Int): String {
        val base = title.substringBeforeLast('.', title)
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trim().ifBlank { "video" }
        return "${base}_gif_${startMs / 1000}s_${clampLengthSec(lengthSec)}s_${width}.gif"
    }

    // ----- honest audio plan -----

    enum class AudioKind { MP3_RAW, M4A_REMUX, UNSUPPORTED }

    data class AudioPlan(val kind: AudioKind, val extension: String, val mimeType: String)

    fun audioPlan(mime: String?): AudioPlan = when (mime?.lowercase()) {
        "audio/mpeg", "audio/mp3" -> AudioPlan(AudioKind.MP3_RAW, "mp3", "audio/mpeg")
        "audio/mp4a-latm", "audio/aac", "audio/mp4" ->
            AudioPlan(AudioKind.M4A_REMUX, "m4a", "audio/mp4")
        else -> AudioPlan(AudioKind.UNSUPPORTED, "", mime ?: "")
    }

    // ----- median-cut palette -----

    /**
     * Builds up to [maxColors] palette colours (0xRRGGBB) from
     * sampled pixels (0xRRGGBB) by median-cut. Always returns at
     * least one colour.
     */
    fun medianCutPalette(samples: IntArray, maxColors: Int = 256): IntArray {
        if (samples.isEmpty()) return intArrayOf(0x000000)
        val distinct = samples.toHashSet()
        if (distinct.size <= maxColors) return distinct.toIntArray()

        class Box(val pixels: IntArray) {
            val rMin: Int; val rMax: Int
            val gMin: Int; val gMax: Int
            val bMin: Int; val bMax: Int
            init {
                var r0 = 255; var r1 = 0; var g0 = 255; var g1 = 0
                var b0 = 255; var b1 = 0
                for (p in pixels) {
                    val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    if (r < r0) r0 = r; if (r > r1) r1 = r
                    if (g < g0) g0 = g; if (g > g1) g1 = g
                    if (b < b0) b0 = b; if (b > b1) b1 = b
                }
                rMin = r0; rMax = r1; gMin = g0; gMax = g1; bMin = b0; bMax = b1
            }
            val range: Int get() = max(rMax - rMin, max(gMax - gMin, bMax - bMin))
            fun average(): Int {
                var r = 0L; var g = 0L; var b = 0L
                for (p in pixels) {
                    r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
                val n = max(1, pixels.size)
                return (((r / n).toInt()) shl 16) or
                    (((g / n).toInt()) shl 8) or (b / n).toInt()
            }
        }

        val boxes = mutableListOf(Box(samples))
        while (boxes.size < maxColors) {
            // Split the box with the widest colour range (then most pixels).
            var best = -1; var bestRange = 0; var bestCount = 0
            for (i in boxes.indices) {
                val b = boxes[i]
                if (b.pixels.size < 2 || b.range == 0) continue
                if (b.range > bestRange ||
                    (b.range == bestRange && b.pixels.size > bestCount)
                ) {
                    best = i; bestRange = b.range; bestCount = b.pixels.size
                }
            }
            if (best < 0) break
            val box = boxes.removeAt(best)
            val channel = when (box.range) {
                box.rMax - box.rMin -> 16
                box.gMax - box.gMin -> 8
                else -> 0
            }
            val sorted = box.pixels.sortedBy { (it shr channel) and 0xFF }
            val mid = sorted.size / 2
            boxes.add(Box(sorted.subList(0, mid).toIntArray()))
            boxes.add(Box(sorted.subList(mid, sorted.size).toIntArray()))
        }
        return boxes.map { it.average() }.toIntArray()
    }

    /** Nearest-palette-colour mapper with a 5-bit-per-channel cache. */
    class Quantizer(private val palette: IntArray) {
        private val cache = IntArray(32 * 32 * 32) { -1 }

        fun indexFor(rgb: Int): Int {
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
            val hit = cache[key]
            if (hit >= 0) return hit
            var best = 0; var bestDist = Int.MAX_VALUE
            for (i in palette.indices) {
                val p = palette[i]
                val dr = r - ((p shr 16) and 0xFF)
                val dg = g - ((p shr 8) and 0xFF)
                val db = b - (p and 0xFF)
                // Green weighs most to the eye.
                val dist = dr * dr * 3 + dg * dg * 6 + db * db
                if (dist < bestDist) { bestDist = dist; best = i }
            }
            cache[key] = best
            return best
        }

        fun indicesFor(pixelsRgb: IntArray): ByteArray {
            val out = ByteArray(pixelsRgb.size)
            for (i in pixelsRgb.indices) out[i] = indexFor(pixelsRgb[i]).toByte()
            return out
        }
    }

    // ----- GIF89a writer -----

    /**
     * Streaming GIF writer: header + loop extension on creation,
     * one [writeFrame] per frame (palette indices, width*height),
     * [finish] writes the trailer. Palette is padded to a power
     * of two as GIF requires.
     */
    class GifWriter(
        private val out: OutputStream,
        private val width: Int,
        private val height: Int,
        palette: IntArray,
        private val delayCs: Int = DELAY_CS
    ) {
        private val paletteSize: Int
        private val minCodeSize: Int

        init {
            require(width > 0 && height > 0) { "GIF size must be positive" }
            var size = 2
            while (size < palette.size && size < 256) size = size shl 1
            paletteSize = size
            minCodeSize = max(2, Integer.numberOfTrailingZeros(size))
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            writeShort(width); writeShort(height)
            // Global colour table, 8-bit colour resolution.
            val packed = 0x80 or 0x70 or (Integer.numberOfTrailingZeros(size) - 1)
            out.write(packed); out.write(0); out.write(0)
            for (i in 0 until size) {
                val c = if (i < palette.size) palette[i] else 0
                out.write((c shr 16) and 0xFF)
                out.write((c shr 8) and 0xFF)
                out.write(c and 0xFF)
            }
            // NETSCAPE2.0 looping extension, loop forever (0).
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        }

        fun writeFrame(indices: ByteArray) {
            require(indices.size == width * height) { "frame size mismatch" }
            // Graphic Control Extension: delay, disposal = leave.
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04))
            writeShort(delayCs)
            out.write(0); out.write(0)
            // Image descriptor, full frame at 0,0, no local palette.
            out.write(0x2C)
            writeShort(0); writeShort(0); writeShort(width); writeShort(height)
            out.write(0)
            out.write(minCodeSize)
            writeSubBlocks(lzwCompress(indices, minCodeSize))
            out.write(0) // block terminator
        }

        fun finish() {
            out.write(0x3B)
            out.flush()
        }

        private fun writeShort(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }

        private fun writeSubBlocks(data: ByteArray) {
            var i = 0
            while (i < data.size) {
                val n = min(255, data.size - i)
                out.write(n)
                out.write(data, i, n)
                i += n
            }
        }
    }

    /** Convenience one-shot encode (used by tests). */
    fun encodeGif(
        out: OutputStream, width: Int, height: Int,
        palette: IntArray, frames: List<ByteArray>, delayCs: Int = DELAY_CS
    ) {
        val writer = GifWriter(out, width, height, palette, delayCs)
        frames.forEach { writer.writeFrame(it) }
        writer.finish()
    }

    /**
     * GIF LZW compression. Dictionary keys are (prefix shl 8) or
     * pixel; codes are packed LSB-first. The code width grows as
     * the dictionary fills, and a clear code restarts it at 4096.
     */
    internal fun lzwCompress(indices: ByteArray, minCodeSize: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val sink = BitSink()
        var dict = HashMap<Int, Int>()
        var nextCode = eoiCode + 1
        var codeSize = minCodeSize + 1

        fun reset() {
            dict = HashMap()
            nextCode = eoiCode + 1
            codeSize = minCodeSize + 1
        }

        sink.write(clearCode, codeSize)
        if (indices.isEmpty()) {
            sink.write(eoiCode, codeSize)
            return sink.bytes()
        }
        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val pixel = indices[i].toInt() and 0xFF
            val key = (prefix shl 8) or pixel
            val existing = dict[key]
            if (existing != null) {
                prefix = existing
            } else {
                sink.write(prefix, codeSize)
                if (nextCode < 4096) {
                    dict[key] = nextCode
                    nextCode++
                    // Width grows once the next assignable code no
                    // longer fits the current width; the decoder
                    // adds its entry one code later, which this
                    // boundary matches.
                    if (nextCode - 1 == (1 shl codeSize) && codeSize < 12) {
                        codeSize++
                    }
                } else {
                    sink.write(clearCode, codeSize)
                    reset()
                }
                prefix = pixel
            }
        }
        sink.write(prefix, codeSize)
        sink.write(eoiCode, codeSize)
        return sink.bytes()
    }

    private class BitSink {
        private val buf = java.io.ByteArrayOutputStream()
        private var acc = 0
        private var bits = 0

        fun write(code: Int, size: Int) {
            acc = acc or (code shl bits)
            bits += size
            while (bits >= 8) {
                buf.write(acc and 0xFF)
                acc = acc ushr 8
                bits -= 8
            }
        }

        fun bytes(): ByteArray {
            if (bits > 0) buf.write(acc and 0xFF)
            return buf.toByteArray()
        }
    }
}
