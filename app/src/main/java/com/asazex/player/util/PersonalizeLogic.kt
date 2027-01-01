package com.asazex.player.util

/**
 * v4.7 নিজের মতো সাজানো (personalization) — pure logic.
 *
 * Everything here is opt-in: the default accent is exactly the blue
 * the app already used (accent #2B8FFF, light #55A7FF, highlight
 * #4FC3F7, FAB #2F9BFF), no background photo and no folder cover
 * exist until the user picks one, so a fresh v4.7 looks identical
 * to v4.6. Layout never changes; only accent colours and the
 * user-chosen pictures do.
 */
object PersonalizeLogic {

    // ----- Accent colour (রঙ বদলাও) -----

    data class AccentTheme(
        val key: String,
        val bengaliName: String,
        val englishName: String,
        /** Main accent: buttons, selected chip, badge. */
        val accentHex: String,
        /** Section headers / value text (was #55A7FF). */
        val lightHex: String,
        /** Selected / last-played title highlight (was #4FC3F7). */
        val highlightHex: String,
        /** Resume FAB (was #2F9BFF). */
        val fabHex: String
    ) {
        val isDefault: Boolean get() = key == DEFAULT_ACCENT_KEY
    }

    const val DEFAULT_ACCENT_KEY = "blue"

    val ACCENT_THEMES: List<AccentTheme> = listOf(
        AccentTheme(
            "blue", "নীল", "Blue",
            "#2B8FFF", "#55A7FF", "#4FC3F7", "#2F9BFF"
        ),
        AccentTheme(
            "green", "সবুজ", "Green",
            "#1DB954", "#4ADE80", "#69F0AE", "#22C55E"
        ),
        AccentTheme(
            "red", "লাল", "Red",
            "#FF3B5C", "#FF7A90", "#FF8FA3", "#FF3B5C"
        ),
        AccentTheme(
            "purple", "বেগুনি", "Purple",
            "#8B5CF6", "#B794FF", "#C4B5FD", "#9333EA"
        ),
        AccentTheme(
            "orange", "কমলা", "Orange",
            "#F97316", "#FFB020", "#FFCC80", "#FB923C"
        )
    )

    fun validAccentKey(key: String?): String =
        ACCENT_THEMES.firstOrNull { it.key == key }?.key
            ?: DEFAULT_ACCENT_KEY

    fun accentFor(key: String?): AccentTheme =
        ACCENT_THEMES.first { it.key == validAccentKey(key) }

    fun accentIndex(key: String?): Int =
        ACCENT_THEMES.indexOfFirst { it.key == validAccentKey(key) }

    // ----- Background photo (পিছনের ছবি) -----

    const val BACKGROUND_FILE_NAME = "background.jpg"

    /** Dark overlay over the photo so white text stays readable. */
    const val BACKGROUND_OVERLAY_ALPHA = 0.62f

    /** Longest side kept when copying a picked photo in. */
    const val BACKGROUND_MAX_SIDE = 1600
    const val COVER_MAX_SIDE = 512

    // ----- Folder cover (ফোল্ডারের ছবি) -----

    /**
     * Stable key for a folder: its MediaStore relative path,
     * normalised. Falls back to the folder name when a folder has
     * no path (some extra-container videos).
     */
    fun folderKey(relativePath: String?, folderName: String): String {
        val path = relativePath.orEmpty().trim().trim('/')
            .replace('\\', '/').lowercase()
        return if (path.isNotEmpty()) {
            "path:$path"
        } else {
            "name:" + folderName.trim().lowercase()
        }
    }

    /** Deterministic private file name for a folder's cover copy. */
    fun coverFileName(folderKey: String): String {
        // FNV-1a 64-bit: stable across runs, no crypto needed.
        var hash = -3750763034362895579L // 0xcbf29ce484222325
        for (byte in folderKey.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L // 0x100000001b3
        }
        return "cover_" + java.lang.Long.toHexString(hash) + ".jpg"
    }

    /**
     * Cover map persisted as one line per folder: key TAB fileName.
     * Keys are paths (slashes fine, never a tab or newline).
     */
    fun encodeCoverMap(map: Map<String, String>): String =
        map.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}\t${it.value}" }

    fun decodeCoverMap(text: String?): Map<String, String> {
        if (text.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (line in text.split('\n')) {
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab == line.length - 1) continue
            val key = line.substring(0, tab).trim()
            val file = line.substring(tab + 1).trim()
            // Only plain file names we wrote ourselves; never a path.
            if (key.isNotEmpty() && file.isNotEmpty() &&
                '/' !in file && '\\' !in file && ".." !in file
            ) {
                result[key] = file
            }
        }
        return result
    }

    fun withCover(
        map: Map<String, String>, folderKey: String
    ): Map<String, String> = map + (folderKey to coverFileName(folderKey))

    fun withoutCover(
        map: Map<String, String>, folderKey: String
    ): Map<String, String> = map - folderKey

    // ----- Rename (নাম বদলাও) -----

    data class RenamePlan(
        val ok: Boolean,
        /** Final display name, extension kept from the original. */
        val displayName: String,
        /** Bengali reason when [ok] is false; empty when ok. */
        val errorBengali: String,
        /** True when the final name equals the current name. */
        val unchanged: Boolean = false
    )

    private val INVALID_CHARS = charArrayOf(
        '/', '\\', ':', '*', '?', '"', '<', '>', '|'
    )

    const val MAX_BASE_LENGTH = 180

    private val KNOWN_MEDIA_EXTENSIONS = setOf(
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "3gpp", "m4v",
        "ts", "flv", "wmv", "mpg", "mpeg", "jpg", "jpeg", "png",
        "gif", "webp", "heic", "heif", "bmp", "mp3", "m4a", "aac",
        "wav", "ogg", "opus", "flac", "amr", "wma"
    )

    /** "movie.mp4" -> "mp4"; "movie" / ".hidden" -> "". */
    fun extensionOf(displayName: String): String {
        val name = displayName.trim()
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        val ext = name.substring(dot + 1)
        return if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() }) {
            ext.lowercase()
        } else {
            ""
        }
    }

    /** "movie.mp4" -> "movie"; "movie" -> "movie". */
    fun baseNameOf(displayName: String): String {
        val name = displayName.trim()
        val ext = extensionOf(name)
        return if (ext.isEmpty()) name
        else name.substring(0, name.length - ext.length - 1)
    }

    /**
     * Validate a typed new name against the current display name.
     * The original extension is always kept: typing "নতুন নাম",
     * "নতুন নাম.mp4" or even "নতুন নাম.mkv" for a .mp4 file all
     * save as "নতুন নাম.mp4", so a rename can never break the file
     * type. Invalid characters are refused with a Bengali reason
     * instead of failing silently in MediaStore.
     */
    fun planRename(currentDisplayName: String, typed: String?): RenamePlan {
        val current = currentDisplayName.trim()
        var base = typed.orEmpty().trim()
        if (base.isEmpty()) {
            return RenamePlan(false, current, "নাম খালি রাখা যাবে না")
        }
        if (base.any { it in INVALID_CHARS || it.code < 32 }) {
            return RenamePlan(
                false, current,
                "নামে / \\ : * ? \" < > | এই চিহ্নগুলো দেওয়া যাবে না"
            )
        }
        // Drop a typed extension when it is the original one or a
        // known media extension (same or different); the original
        // one is re-attached below. A dot that is part of the name
        // ("my.movie") is kept.
        val typedExt = extensionOf(base)
        if (typedExt.isNotEmpty() &&
            (typedExt == extensionOf(current) ||
                typedExt in KNOWN_MEDIA_EXTENSIONS)
        ) {
            base = baseNameOf(base).trim()
        }
        base = base.trimEnd('.', ' ').trim()
        if (base.isEmpty() || base == "." || base == "..") {
            return RenamePlan(false, current, "এই নামটা দেওয়া যাবে না")
        }
        if (base.length > MAX_BASE_LENGTH) {
            return RenamePlan(
                false, current,
                "নামটা অনেক লম্বা, ছোট করে দাও"
            )
        }
        val ext = extensionOf(current)
        val displayName = if (ext.isEmpty()) base else "$base.$ext"
        return RenamePlan(
            ok = true,
            displayName = displayName,
            errorBengali = "",
            unchanged = displayName == current
        )
    }
}
