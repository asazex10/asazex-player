package com.asazex.player.util

import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Pure logic for the v2.9 Settings screen. No Android types,
 * so every rule here is unit-tested on the JVM (SettingsLogicTest).
 */
object SettingsLogic {

    // Resume modes (Player section)
    const val RESUME_ASK = "ask"
    const val RESUME_ALWAYS = "always"
    const val RESUME_NEVER = "never"
    val RESUME_MODES = listOf(RESUME_ASK, RESUME_ALWAYS, RESUME_NEVER)

    // Default aspect (Player section)
    const val ASPECT_FIT = "fit"
    const val ASPECT_CROP = "crop"
    const val ASPECT_STRETCH = "stretch"
    val ASPECTS = listOf(ASPECT_FIT, ASPECT_CROP, ASPECT_STRETCH)

    // Default orientation (Player section): 0 auto, 1 portrait, 2 landscape
    val ORIENTATIONS = listOf(0, 1, 2)

    // Themes (General section)
    const val THEME_NAVY = "navy"
    const val THEME_BLACK = "black"
    const val THEME_BLUE = "blue"
    val THEMES = listOf(THEME_NAVY, THEME_BLACK, THEME_BLUE)

    val NEW_BADGE_DAYS = listOf(3, 7, 14, 30)
    val FAST_SEEK_SECONDS = listOf(5, 10, 15, 30)
    val DECODERS = listOf("HW", "HW+", "SW")

    /** Languages offered for preferred audio / subtitle track. "" = no preference. */
    val LANGUAGES = listOf(
        "" to "No preference",
        "bn" to "বাংলা (Bengali)",
        "en" to "English",
        "hi" to "हिन्दी (Hindi)",
        "ur" to "اردو (Urdu)",
        "ar" to "العربية (Arabic)"
    )

    fun validResumeMode(value: String?): String =
        if (value in RESUME_MODES) value!! else RESUME_ASK

    fun validAspect(value: String?): String =
        if (value in ASPECTS) value!! else ASPECT_FIT

    fun validTheme(value: String?): String =
        if (value in THEMES) value!! else THEME_NAVY

    fun validDecoder(value: String?): String =
        if (value in DECODERS) value!! else "HW"

    fun validNewBadgeDays(days: Int): Int =
        if (days in NEW_BADGE_DAYS) days else 7

    fun validFastSeekSeconds(seconds: Int): Int =
        if (seconds in FAST_SEEK_SECONDS) seconds else 10

    fun validOrientation(value: Int): Int =
        if (value in ORIENTATIONS) value else 0

    fun validLanguage(code: String?): String =
        if (LANGUAGES.any { it.first == code }) code!! else ""

    fun languageLabel(code: String?): String =
        LANGUAGES.firstOrNull { it.first == code }?.second ?: "No preference"

    /**
     * What the player does with a saved resume position.
     * ask = resume + show the START OVER pill (the pre-v2.9 behaviour),
     * always = resume silently, never = start from 0.
     */
    enum class ResumeAction { START_OVER, RESUME_WITH_PILL, RESUME_SILENT }

    fun resumeAction(mode: String?, resumeMs: Long): ResumeAction {
        if (resumeMs <= 5_000L) return ResumeAction.START_OVER
        return when (validResumeMode(mode)) {
            RESUME_NEVER -> ResumeAction.START_OVER
            RESUME_ALWAYS -> ResumeAction.RESUME_SILENT
            else -> ResumeAction.RESUME_WITH_PILL
        }
    }

    /** Effective start position for a media item under the resume mode. */
    fun effectiveResumeMs(mode: String?, resumeMs: Long): Long =
        if (resumeAction(mode, resumeMs) == ResumeAction.START_OVER) 0L else resumeMs

    /** True when [addedSec] is within the last [days] days of [nowSec]. */
    fun isNew(addedSec: Long, nowSec: Long, days: Int): Boolean {
        if (addedSec <= 0L) return false
        val window = validNewBadgeDays(days).toLong() * 24L * 60L * 60L
        return (nowSec - addedSec) in 0..window
    }

    /** Count of new items in a folder under the chosen badge period. */
    fun newCount(addedSecs: List<Long>, nowSec: Long, days: Int): Int =
        addedSecs.count { isNew(it, nowSec, days) }

    /**
     * LoudnessEnhancer target gain in millibels for a boost level given as
     * a percentage of normal volume (100 = no boost, 200 = double).
     * gain dB = 20*log10(percent/100); millibels = dB*100.
     */
    fun boostGainMb(percent: Int): Int {
        val p = percent.coerceIn(100, 200)
        if (p <= 100) return 0
        return (2000.0 * log10(p / 100.0)).roundToInt()
    }

    fun validBoostPercent(percent: Int): Int = percent.coerceIn(100, 200)

    /** Folder names are hidden case-insensitively, trimmed. */
    fun normalizeFolderName(name: String): String = name.trim().lowercase()

    fun isFolderHidden(name: String, hidden: Set<String>): Boolean =
        normalizeFolderName(name) in hidden.map { normalizeFolderName(it) }.toSet()

    fun <T> filterHiddenFolders(
        folders: List<T>,
        hidden: Set<String>,
        nameOf: (T) -> String
    ): List<T> = if (hidden.isEmpty()) folders
    else folders.filter { !isFolderHidden(nameOf(it), hidden) }

    // ----- Export / Import (flat JSON object, hand-rolled) -----

    /** Keys that may travel in an exported settings file. Nothing else. */
    val EXPORT_KEYS = setOf(
        "show_fab", "new_badge_days", "grid_mode", "sort",
        "resume_mode", "background", "pip_enabled", "rotation",
        "default_aspect", "gesture_brightness", "gesture_volume",
        "gesture_seek", "gesture_double_tap", "kids_lock",
        "fast_seek_seconds", "decoder", "volume_boost_on",
        "volume_boost_percent", "preferred_audio_lang", "fade_on_seek",
        "subtitle_enabled", "sub_text_size", "sub_text_color",
        "sub_panel", "preferred_sub_lang", "theme", "quit_button",
        "hidden_folders"
    )

    /**
     * Serialize a flat settings map to JSON. Values may be Boolean, Int,
     * Long, Float, Double, String or List<String> (hidden folders).
     * Unknown keys are dropped so exports never carry tokens/passwords.
     */
    fun exportJson(values: Map<String, Any?>): String {
        val sb = StringBuilder()
        sb.append("{\n  \"app\": \"NS. Player\",\n  \"settingsVersion\": 1")
        for ((key, value) in values.toSortedMap()) {
            if (key !in EXPORT_KEYS || value == null) continue
            sb.append(",\n  \"").append(escape(key)).append("\": ")
            when (value) {
                is Boolean -> sb.append(value)
                is Int, is Long -> sb.append(value)
                is Float, is Double -> sb.append(value.toString())
                is String -> sb.append('"').append(escape(value)).append('"')
                is List<*> -> {
                    sb.append('[')
                    sb.append(value.filterIsInstance<String>()
                        .joinToString(", ") { "\"" + escape(it) + "\"" })
                    sb.append(']')
                }
                is Set<*> -> {
                    sb.append('[')
                    sb.append(value.filterIsInstance<String>().sorted()
                        .joinToString(", ") { "\"" + escape(it) + "\"" })
                    sb.append(']')
                }
                else -> sb.append('"').append(escape(value.toString())).append('"')
            }
        }
        sb.append("\n}\n")
        return sb.toString()
    }

    /**
     * Parse an exported settings file back into a flat map. Only
     * [EXPORT_KEYS] survive; anything unparseable yields an empty map.
     * Numbers come back as Long/Double, arrays as List<String>.
     */
    fun importJson(text: String): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        val body = text.trim()
        if (!body.startsWith("{") || !body.endsWith("}")) return result
        var i = 1
        val n = body.length
        fun skipWs() { while (i < n && body[i].isWhitespace()) i++ }
        fun readString(): String? {
            if (i >= n || body[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = body[i]
                when {
                    c == '\\' && i + 1 < n -> {
                        when (body[i + 1]) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'u' -> {
                                val hex = body.substring(i + 2, minOf(i + 6, n))
                                hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                i += 4
                            }
                            else -> sb.append(body[i + 1])
                        }
                        i += 2
                    }
                    c == '"' -> { i++; return sb.toString() }
                    else -> { sb.append(c); i++ }
                }
            }
            return null
        }
        while (i < n) {
            skipWs()
            if (i < n && body[i] == '}') break
            if (i < n && body[i] == ',') { i++; continue }
            val key = readString() ?: break
            skipWs()
            if (i >= n || body[i] != ':') break
            i++
            skipWs()
            if (i >= n) break
            val value: Any? = when {
                body[i] == '"' -> readString()
                body[i] == '[' -> {
                    i++
                    val list = mutableListOf<String>()
                    while (i < n) {
                        skipWs()
                        if (i < n && body[i] == ']') { i++; break }
                        if (i < n && body[i] == ',') { i++; continue }
                        val item = readString() ?: break
                        list.add(item)
                    }
                    list
                }
                body.startsWith("true", i) -> { i += 4; true }
                body.startsWith("false", i) -> { i += 5; false }
                body.startsWith("null", i) -> { i += 4; null }
                else -> {
                    val start = i
                    while (i < n && (body[i].isDigit() || body[i] in "-+.eE")) i++
                    val num = body.substring(start, i)
                    num.toLongOrNull() ?: num.toDoubleOrNull()
                }
            }
            if (key in EXPORT_KEYS && value != null) result[key] = value
        }
        return result
    }

    private fun escape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) {
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else append(c)
            }
        }
    }
}
