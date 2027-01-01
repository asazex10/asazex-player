package com.asazex.player.util

/**
 * v4.8 ভিডিওর ভেতরে কথা খোঁজা — pure logic, no Android types,
 * so it is unit-tested on the JVM like the other *Logic files.
 *
 * Honest scope: dialogue is searched only where text already
 * exists — sidecar .srt/.vtt subtitle files next to the video and
 * embedded text subtitle tracks (text/mp4, application/x-subrip,
 * text/vtt). There is NO AI transcription: a video with no
 * subtitle text can only be found by its title. Privacy (vault)
 * videos are never indexed.
 */
object DialogueLogic {

    /** One subtitle line with its time in the video. */
    data class Cue(val startMs: Long, val endMs: Long, val text: String)

    /** Where a cue came from, for the honest result label. */
    enum class Source { SIDECAR, EMBEDDED, TITLE }

    /** One indexed video: identity plus its dialogue lines. */
    data class IndexedVideo(
        val id: Long,
        val uri: String,
        val title: String,
        val relativePath: String,
        val durationMs: Long,
        val source: Source,
        val cues: List<Cue>
    )

    /** One search hit. [matchStart]/[matchEnd] index into [line]. */
    data class Hit(
        val video: IndexedVideo,
        val startMs: Long,
        val line: String,
        val matchStart: Int,
        val matchEnd: Int,
        val isTitle: Boolean
    )

    const val MAX_CUES_PER_VIDEO = 6000
    const val MAX_HITS = 200

    // ---------- subtitle parsing ----------

    private val TIME_RE = Regex(
        """(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*""" +
            """(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val TIME_SHORT_RE = Regex(
        """(\d{1,3}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{2})[,.](\d{1,3})"""
    )
    private val TAG_RE = Regex("""<[^>]*>|\{\\[^}]*\}""")

    /** "00:01:23,456" / "01:23.456" -> ms, or -1 when unparsable. */
    fun parseTimestamp(text: String): Long {
        val t = text.trim()
        val parts = t.replace(',', '.').split(':')
        return try {
            when (parts.size) {
                3 -> {
                    val sec = parts[2].split('.')
                    parts[0].toLong() * 3_600_000L +
                        parts[1].toLong() * 60_000L +
                        sec[0].toLong() * 1_000L +
                        sec.getOrElse(1) { "0" }.padEnd(3, '0').take(3).toLong()
                }
                2 -> {
                    val sec = parts[1].split('.')
                    parts[0].toLong() * 60_000L +
                        sec[0].toLong() * 1_000L +
                        sec.getOrElse(1) { "0" }.padEnd(3, '0').take(3).toLong()
                }
                else -> -1L
            }
        } catch (e: NumberFormatException) {
            -1L
        }
    }

    /** Strip markup (<i>, <font...>, {\an8}) and collapse spaces. */
    fun cleanCueText(raw: String): String =
        raw.replace(TAG_RE, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /**
     * Parse SRT or WebVTT content (auto-detected by the WEBVTT
     * header; the cue timing syntax is shared). Blank/malformed
     * blocks are skipped, never fatal. Cues come back sorted by
     * start time, capped at [MAX_CUES_PER_VIDEO].
     */
    fun parseSubtitles(content: String): List<Cue> {
        val text = content.removePrefix("\uFEFF")
            .replace("\r\n", "\n").replace('\r', '\n')
        val cues = mutableListOf<Cue>()
        for (block in text.split(Regex("""\n\s*\n"""))) {
            val lines = block.lines().map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            // Skip WEBVTT header / NOTE / STYLE / REGION blocks.
            val head = lines[0].uppercase()
            if (head.startsWith("WEBVTT") || head.startsWith("NOTE") ||
                head == "STYLE" || head == "REGION"
            ) continue
            val timeIdx = lines.indexOfFirst {
                TIME_RE.containsMatchIn(it) || TIME_SHORT_RE.containsMatchIn(it)
            }
            if (timeIdx < 0) continue
            val timeLine = lines[timeIdx]
            val arrow = timeLine.split("-->")
            if (arrow.size < 2) continue
            val start = parseTimestamp(arrow[0])
            // VTT cue settings ("align:start position:0%") follow the
            // end time; keep only the timestamp token.
            val end = parseTimestamp(arrow[1].trim().split(' ', '\t')[0])
            if (start < 0) continue
            val body = cleanCueText(
                lines.drop(timeIdx + 1).joinToString(" ")
            )
            if (body.isEmpty()) continue
            cues.add(Cue(start, if (end > start) end else start, body))
            if (cues.size >= MAX_CUES_PER_VIDEO) break
        }
        return cues.sortedBy { it.startMs }
    }

    // ---------- embedded text tracks ----------

    /** Mime types whose samples carry readable subtitle text. */
    fun isEmbeddedTextMime(mime: String?): Boolean {
        val m = mime?.lowercase()?.trim() ?: return false
        return m == "text/mp4" || m == "application/x-subrip" ||
            m == "text/vtt" || m == "text/x-ssa" ||
            m == "application/x-ass" || m == "text/plain"
    }

    /**
     * Decode one embedded subtitle sample. text/mp4 (tx3g) samples
     * start with a 2-byte big-endian text length; the rest is raw
     * UTF-8 (SRT/VTT/ASS text may still carry tags, stripped by
     * [cleanCueText]). Returns "" for empty/unreadable samples.
     */
    fun decodeEmbeddedSample(mime: String?, bytes: ByteArray, length: Int): String {
        if (length <= 0) return ""
        val n = minOf(length, bytes.size)
        var offset = 0
        if (mime?.lowercase() == "text/mp4" && n >= 2) {
            val declared = ((bytes[0].toInt() and 0xFF) shl 8) or
                (bytes[1].toInt() and 0xFF)
            if (declared in 1..(n - 2)) offset = 2
        }
        val raw = try {
            String(bytes, offset, n - offset, Charsets.UTF_8)
        } catch (e: Exception) {
            return ""
        }
        // ASS dialogue lines carry comma fields before the text.
        val body = if (raw.startsWith("Dialogue:")) {
            raw.split(',', limit = 10).lastOrNull() ?: raw
        } else {
            raw
        }
        return cleanCueText(body.replace("\\N", " ").replace("\\n", " "))
    }

    // ---------- sidecar matching ----------

    /**
     * Keys a subtitle file can match a video by, all lowercase:
     * "folder|basename" for "movie.srt" and also for the common
     * "movie.bn.srt" / "movie.en.vtt" language-suffix form.
     */
    fun sidecarKeys(relativePath: String, subtitleName: String): List<String> {
        val lower = subtitleName.lowercase()
        if (!lower.endsWith(".srt") && !lower.endsWith(".vtt")) {
            return emptyList()
        }
        val folder = relativePath.trim('/').lowercase()
        val base = lower.substringBeforeLast('.')
        val keys = mutableListOf("$folder|$base")
        val stem = base.substringBeforeLast('.', "")
        // "movie.bn" -> also matches video basename "movie", but a
        // plain dotted title ("my.movie.srt") keeps its full key
        // first, so exact matches win in the caller.
        if (stem.isNotEmpty() && base.substringAfterLast('.').length <= 3) {
            keys.add("$folder|$stem")
        }
        return keys
    }

    /** The key a video looks its sidecar subtitle up by. */
    fun videoSidecarKey(relativePath: String, videoTitle: String): String {
        val folder = relativePath.trim('/').lowercase()
        val base = videoTitle.substringBeforeLast('.', videoTitle).lowercase()
        return "$folder|$base"
    }

    // ---------- search ----------

    /**
     * Normalise for matching: lowercase, Bengali digits to ASCII,
     * collapse whitespace. Bengali letters (including combining
     * vowel signs) are kept exactly as typed.
     */
    fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(
                when (ch) {
                    in '০'..'৯' -> '0' + (ch - '০')
                    else -> ch.lowercaseChar()
                }
            )
        }
        return sb.toString().replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Search dialogue lines first, then titles as the fallback for
     * videos with no subtitle text. Matching is a normalised
     * substring test, so Bengali and English queries both work.
     * The highlight range indexes into the original line; because
     * normalisation is length-preserving except whitespace runs,
     * the range is found by scanning the original text with the
     * same normalisation per character.
     */
    fun search(videos: List<IndexedVideo>, query: String): List<Hit> {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val hits = mutableListOf<Hit>()
        for (video in videos) {
            for (cue in video.cues) {
                val range = findRange(cue.text, q) ?: continue
                hits.add(
                    Hit(video, cue.startMs, cue.text, range.first, range.second, false)
                )
                if (hits.size >= MAX_HITS) return hits
            }
        }
        for (video in videos) {
            if (video.cues.isNotEmpty()) continue
            val range = findRange(video.title, q) ?: continue
            hits.add(Hit(video, 0L, video.title, range.first, range.second, true))
            if (hits.size >= MAX_HITS) break
        }
        return hits
    }

    /**
     * Find [normalizedQuery] inside [text], returning the range in
     * the original text. Per-character normalisation keeps indices
     * aligned even when the query typed Bengali digits.
     */
    fun findRange(text: String, normalizedQuery: String): Pair<Int, Int>? {
        if (normalizedQuery.isEmpty() || text.isEmpty()) return null
        val normChars = CharArray(text.length) { i ->
            val ch = text[i]
            when (ch) {
                in '০'..'৯' -> '0' + (ch - '০')
                else -> ch.lowercaseChar()
            }
        }
        val norm = String(normChars)
        var from = 0
        while (true) {
            val idx = norm.indexOf(normalizedQuery, from)
            if (idx < 0) return null
            // A query space may match a whitespace run in the line.
            return idx to (idx + normalizedQuery.length)
        }
    }

    /** Exact seek target for a hit, clamped inside the video. */
    fun seekTargetMs(hitStartMs: Long, durationMs: Long): Long {
        if (hitStartMs <= 0L) return 0L
        if (durationMs > 0 && hitStartMs >= durationMs) {
            return maxOf(0L, durationMs - 1000L)
        }
        return hitStartMs
    }

    /** "1:05" / "1:02:03" for the result row. */
    fun timeText(ms: Long): String {
        val totalSec = maxOf(0L, ms) / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%d:%02d".format(m, s)
        }
    }

    /** Honest source label shown on each result. */
    fun sourceLabel(source: Source): String = when (source) {
        Source.SIDECAR -> "সাবটাইটেল ফাইল থেকে"
        Source.EMBEDDED -> "ভিডিওর ভেতরের সাবটাইটেল থেকে"
        Source.TITLE -> "শুধু নামে মিলেছে"
    }

    // ---------- index cache encode/decode ----------

    /**
     * Cache format, one video per line, tab-separated with
     * backslash escaping; cues are "startMs\u0001text" joined by
     * \u0002. Plain text in app-private storage, no library.
     */
    fun encodeIndex(videos: List<IndexedVideo>): String {
        val sb = StringBuilder()
        for (v in videos) {
            sb.append(v.id).append('\t')
                .append(esc(v.uri)).append('\t')
                .append(esc(v.title)).append('\t')
                .append(esc(v.relativePath)).append('\t')
                .append(v.durationMs).append('\t')
                .append(v.source.name).append('\t')
                .append(
                    v.cues.joinToString("\u0002") {
                        "${it.startMs}\u0001${esc(it.text)}"
                    }
                )
                .append('\n')
        }
        return sb.toString()
    }

    fun decodeIndex(content: String): List<IndexedVideo> {
        val out = mutableListOf<IndexedVideo>()
        for (line in content.lineSequence()) {
            if (line.isBlank()) continue
            val f = line.split('\t')
            if (f.size < 7) continue
            val id = f[0].toLongOrNull() ?: continue
            val source = try {
                Source.valueOf(f[5])
            } catch (e: Exception) {
                Source.TITLE
            }
            val cues = if (f[6].isEmpty()) {
                emptyList()
            } else {
                f[6].split('\u0002').mapNotNull { part ->
                    val sep = part.indexOf('\u0001')
                    if (sep <= 0) {
                        null
                    } else {
                        val start = part.substring(0, sep).toLongOrNull()
                            ?: return@mapNotNull null
                        Cue(start, start, unesc(part.substring(sep + 1)))
                    }
                }
            }
            out.add(
                IndexedVideo(
                    id = id,
                    uri = unesc(f[1]),
                    title = unesc(f[2]),
                    relativePath = unesc(f[3]),
                    durationMs = f[4].toLongOrNull() ?: 0L,
                    source = source,
                    cues = cues
                )
            )
        }
        return out
    }

    private fun esc(s: String): String = s
        .replace("\\", "\\\\")
        .replace("\t", "\\t")
        .replace("\n", "\\n")
        .replace("\u0001", " ")
        .replace("\u0002", " ")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> { sb.append('\t'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(ch); i++ }
                }
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }
}
