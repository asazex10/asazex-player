package com.asazex.player.util

/**
 * v4.1 duplicate finder — pure grouping logic (unit tested).
 *
 * Files are first grouped by exact size (cheap, from MediaStore).
 * Only same-size candidates are hashed by the caller (sample hash,
 * then a full hash for sample-equal files); this object then groups
 * by the final hash. Nothing is ever auto-deleted: the newest copy
 * is the suggested keeper and every checkbox starts unchecked.
 */
object DuplicateLogic {

    const val KIND_VIDEO = "video"
    const val KIND_PHOTO = "photo"
    const val KIND_AUDIO = "audio"

    data class DupFile(
        val key: String,
        val name: String,
        val path: String,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val kind: String
    )

    data class DupGroup(
        val sizeBytes: Long,
        /** Newest first; the first file is the suggested keeper. */
        val files: List<DupFile>
    ) {
        val keeper: DupFile get() = files.first()
        /** Space freed if every copy except the keeper is deleted. */
        val wastedBytes: Long get() = sizeBytes * (files.size - 1)
        val suggestedDeleteKeys: List<String>
            get() = files.drop(1).map { it.key }
    }

    /**
     * Same-size candidate groups (size > 0, at least two files),
     * biggest potential waste first so hashing starts where it pays.
     */
    fun candidateGroups(files: List<DupFile>): List<List<DupFile>> =
        files.filter { it.sizeBytes > 0L }
            .groupBy { it.sizeBytes }
            .values
            .filter { it.size > 1 }
            .sortedByDescending { group ->
                group.first().sizeBytes * (group.size - 1)
            }

    /**
     * Final duplicate groups from candidate files and their final
     * (full) hashes. Files with a null/blank hash (unreadable) never
     * group. Groups are sorted by wasted space, biggest first; files
     * inside a group are newest first (keeper = newest, ties broken
     * by path then name so the order is stable).
     */
    fun groupsByHash(
        files: List<DupFile>,
        hashOf: (DupFile) -> String?
    ): List<DupGroup> =
        files.groupBy { file ->
            val hash = hashOf(file)
            if (hash.isNullOrBlank()) null else file.sizeBytes to hash
        }.entries
            .filter { (key, group) -> key != null && group.size > 1 }
            .map { (_, group) ->
                DupGroup(
                    sizeBytes = group.first().sizeBytes,
                    files = group.sortedWith(
                        compareByDescending<DupFile> { it.dateModifiedSec }
                            .thenBy { it.path.lowercase() }
                            .thenBy { it.name.lowercase() }
                            .thenBy { it.key }
                    )
                )
            }
            .sortedWith(
                compareByDescending<DupGroup> { it.wastedBytes }
                    .thenByDescending { it.sizeBytes }
            )

    fun totalWastedBytes(groups: List<DupGroup>): Long =
        groups.sumOf { it.wastedBytes }

    fun totalDuplicateFiles(groups: List<DupGroup>): Int =
        groups.sumOf { it.files.size - 1 }

    /** Bytes the current selection would free. */
    fun selectedBytes(
        groups: List<DupGroup>,
        selectedKeys: Set<String>
    ): Long = groups.sumOf { group ->
        group.files.count { it.key in selectedKeys } * group.sizeBytes
    }

    /**
     * Safety: groups where EVERY copy is selected. Deleting those
     * would remove the file completely, so the UI blocks it and
     * asks the user to keep at least one copy.
     */
    fun fullySelectedGroups(
        groups: List<DupGroup>,
        selectedKeys: Set<String>
    ): List<DupGroup> = groups.filter { group ->
        group.files.all { it.key in selectedKeys }
    }
}
