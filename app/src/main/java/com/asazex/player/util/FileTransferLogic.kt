package com.asazex.player.util

/**
 * v3.8 Copy / Cut / Paste pure logic (no Android), unit-tested on JVM.
 *
 * Rules that protect the user's files:
 *  - a CUT source is deleted ONLY after the copy is verified
 *    (size + SHA-256) and the paste was not cancelled;
 *  - a name conflict never silently overwrites: Rename picks
 *    "name (1).ext", Skip leaves both files alone, Replace is an
 *    explicit user choice;
 *  - pasting into a gallery folder whose top-level folder does not
 *    accept that media kind (e.g. a video into Pictures/...) lands
 *    in the same sub-folder under the kind's own top folder
 *    (Movies/...), because MediaStore rejects the insert otherwise.
 */
object FileTransferLogic {

    enum class Mode { COPY, CUT }

    enum class ConflictAction { RENAME, SKIP, REPLACE }

    enum class MediaKind { VIDEO, IMAGE, AUDIO, OTHER }

    fun kindOf(mimeType: String?, displayName: String): MediaKind =
        when (VaultLogic.restoreKind(mimeType, displayName)) {
            VaultLogic.RestoreKind.VIDEO -> MediaKind.VIDEO
            VaultLogic.RestoreKind.IMAGE -> MediaKind.IMAGE
            VaultLogic.RestoreKind.AUDIO -> MediaKind.AUDIO
            VaultLogic.RestoreKind.OTHER -> MediaKind.OTHER
        }

    /** "movie.mp4" -> ("movie", "mp4"); ".hidden" -> (".hidden", ""). */
    fun splitName(name: String): Pair<String, String> {
        val trimmed = name.trim()
        val dot = trimmed.lastIndexOf('.')
        return if (dot > 0 && dot < trimmed.length - 1) {
            trimmed.substring(0, dot) to trimmed.substring(dot + 1)
        } else {
            trimmed to ""
        }
    }

    fun joinName(stem: String, ext: String): String =
        if (ext.isEmpty()) stem else "$stem.$ext"

    /**
     * First free "name (n).ext" not in [existing] (case-insensitive).
     * Returns [name] itself when it does not conflict.
     */
    fun renamedName(name: String, existing: Collection<String>): String {
        val taken = existing.map { it.lowercase() }.toHashSet()
        if (name.lowercase() !in taken) return name
        val (stem, ext) = splitName(name)
        var n = 1
        while (true) {
            val candidate = joinName("$stem ($n)", ext)
            if (candidate.lowercase() !in taken) return candidate
            n++
        }
    }

    fun hasConflict(name: String, existing: Collection<String>): Boolean =
        existing.any { it.equals(name, ignoreCase = true) }

    data class PlanItem(
        val sourceName: String,
        /** Final destination name, or null when skipped. */
        val finalName: String?,
        val action: ConflictAction?
    ) {
        val skipped: Boolean get() = finalName == null
    }

    /**
     * Plan a whole paste up front. [existingNames] are the names
     * already in the destination; names planned earlier in the same
     * paste also count, so pasting two "a.mp4" never collides.
     * [actionFor] decides each conflict (RENAME when undecided).
     */
    fun planTransfer(
        sourceNames: List<String>,
        existingNames: Collection<String>,
        actionFor: (String) -> ConflictAction? = { null }
    ): List<PlanItem> {
        val taken = existingNames.map { it.lowercase() }.toMutableSet()
        val plannedNames = existingNames.toMutableList()
        return sourceNames.map { name ->
            if (name.lowercase() !in taken) {
                taken.add(name.lowercase())
                plannedNames.add(name)
                PlanItem(name, name, null)
            } else {
                when (actionFor(name) ?: ConflictAction.RENAME) {
                    ConflictAction.SKIP ->
                        PlanItem(name, null, ConflictAction.SKIP)
                    ConflictAction.REPLACE -> {
                        // Name stays; the old file is replaced on purpose.
                        PlanItem(name, name, ConflictAction.REPLACE)
                    }
                    ConflictAction.RENAME -> {
                        val renamed = renamedName(name, plannedNames)
                        taken.add(renamed.lowercase())
                        plannedNames.add(renamed)
                        PlanItem(name, renamed, ConflictAction.RENAME)
                    }
                }
            }
        }
    }

    /** Verified = same size and (when known) same SHA-256. */
    fun verifyOk(
        expectedSize: Long,
        actualSize: Long,
        expectedSha: String?,
        actualSha: String?
    ): Boolean {
        if (actualSize < 0) return false
        if (expectedSize > 0 && expectedSize != actualSize) return false
        if (!expectedSha.isNullOrBlank() && !actualSha.isNullOrBlank() &&
            !expectedSha.equals(actualSha, ignoreCase = true)
        ) return false
        return true
    }

    /**
     * The one gate for deleting a CUT source: cut mode, copy verified,
     * paste not cancelled. Anything else keeps the source.
     */
    fun shouldDeleteSource(mode: Mode, verified: Boolean, cancelled: Boolean): Boolean =
        mode == Mode.CUT && verified && !cancelled

    fun canContinue(cancelled: Boolean): Boolean = !cancelled

    /** Top-level shared folders MediaStore accepts per media kind. */
    fun allowedTopFolders(kind: MediaKind): Set<String> = when (kind) {
        MediaKind.VIDEO -> setOf("movies", "dcim", "pictures")
        MediaKind.IMAGE -> setOf("pictures", "dcim")
        MediaKind.AUDIO -> setOf(
            "music", "alarms", "notifications", "podcasts",
            "ringtones", "recordings", "audiobooks"
        )
        MediaKind.OTHER -> setOf("download", "documents")
    }

    fun defaultTopFolder(kind: MediaKind): String = when (kind) {
        MediaKind.VIDEO -> "Movies"
        MediaKind.IMAGE -> "Pictures"
        MediaKind.AUDIO -> "Music"
        MediaKind.OTHER -> "Download"
    }

    /**
     * Effective gallery relative path for [kind] pasted into
     * [destinationRelativePath]. Compatible destinations are kept
     * exactly; otherwise the sub-folder part is kept under the
     * kind's default top folder ("Pictures/Trip" + video ->
     * "Movies/Trip"). Blank destination -> "Movies/NSPlayer" style.
     */
    fun effectiveRelativePath(
        destinationRelativePath: String?,
        kind: MediaKind
    ): String {
        val clean = VaultLogic.sanitizeRelativePath(destinationRelativePath)
            ?: return defaultTopFolder(kind) + "/NSPlayer"
        val parts = clean.split('/')
        val top = parts.first().lowercase()
        if (top in allowedTopFolders(kind)) return clean
        val rest = parts.drop(1).joinToString("/")
        return if (rest.isEmpty()) {
            defaultTopFolder(kind) + "/NSPlayer"
        } else {
            defaultTopFolder(kind) + "/" + rest
        }
    }

    /** True when source and destination are the very same folder. */
    fun isSameLocation(sourceKey: String, destinationKey: String): Boolean =
        sourceKey.isNotBlank() &&
            sourceKey.trim('/').equals(destinationKey.trim('/'), ignoreCase = true)

    fun progressPercent(doneBytes: Long, totalBytes: Long): Int =
        if (totalBytes <= 0) 0
        else ((doneBytes.coerceIn(0, totalBytes) * 100) / totalBytes).toInt()

    // ----- Multi-select (v3.8: many files together) -----

    fun toggleSelection(selected: Set<String>, key: String): Set<String> =
        if (key in selected) selected - key else selected + key

    fun selectAllKeys(visibleKeys: List<String>): Set<String> =
        visibleKeys.toSet()

    fun allSelected(selected: Set<String>, visibleKeys: List<String>): Boolean =
        visibleKeys.isNotEmpty() && selected.containsAll(visibleKeys)

    /** Bengali count line for the selection / paste bars. */
    fun countLabelBn(count: Int, verb: String): String =
        "${count}টি ফাইল $verb"

    /** Safe single file name (no path separators / control chars). */
    fun sanitizeFileName(raw: String?): String {
        val cleaned = raw.orEmpty()
            .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .trim('.')
            .trim()
        return cleaned.ifEmpty { "file" }
    }
}
