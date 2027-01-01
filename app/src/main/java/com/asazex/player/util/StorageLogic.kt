package com.asazex.player.util

/**
 * v4.1 storage view — pure aggregation/formatting logic (unit
 * tested). The activity supplies StatFs numbers and MediaStore
 * file sizes; everything here is plain arithmetic.
 */
object StorageLogic {

    data class FolderEntry(
        val name: String,
        val path: String,
        val kind: String,
        val sizeBytes: Long
    )

    data class FolderSize(
        val name: String,
        val path: String,
        val kind: String,
        val bytes: Long,
        val fileCount: Int
    )

    /** Used bytes, never negative and never above the total. */
    fun usedBytes(totalBytes: Long, freeBytes: Long): Long {
        if (totalBytes <= 0L) return 0L
        return (totalBytes - freeBytes).coerceIn(0L, totalBytes)
    }

    /** 0..100 used percent (rounded), 0 when the total is unknown. */
    fun usedPercent(totalBytes: Long, freeBytes: Long): Int {
        if (totalBytes <= 0L) return 0
        val used = usedBytes(totalBytes, freeBytes).toDouble()
        return Math.round(used * 100.0 / totalBytes.toDouble())
            .toInt().coerceIn(0, 100)
    }

    /** 0f..1f fraction for the used-space bar. */
    fun usedFraction(totalBytes: Long, freeBytes: Long): Float {
        if (totalBytes <= 0L) return 0f
        return (usedBytes(totalBytes, freeBytes).toDouble() /
            totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Per-folder totals (same kind + same path merged), biggest
     * folder first. Zero/negative sizes are ignored; a blank path
     * falls back to the folder name so the row still opens.
     */
    fun folderSizes(entries: List<FolderEntry>): List<FolderSize> =
        entries.filter { it.sizeBytes > 0L }
            .groupBy { Triple(it.kind, it.path.trim('/'), it.name) }
            .map { (key, group) ->
                FolderSize(
                    name = key.third.ifBlank { "Unknown folder" },
                    path = key.second,
                    kind = key.first,
                    bytes = group.sumOf { it.sizeBytes },
                    fileCount = group.size
                )
            }
            .sortedWith(
                compareByDescending<FolderSize> { it.bytes }
                    .thenBy { it.name.lowercase() }
            )

    fun totalBytes(folders: List<FolderSize>): Long =
        folders.sumOf { it.bytes }
}
