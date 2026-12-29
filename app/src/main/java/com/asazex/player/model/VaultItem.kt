package com.asazex.player.model

import java.io.File

data class VaultItem(
    val file: File,
    val displayName: String,
    val isVideo: Boolean,
    val isImage: Boolean = false,
    val isAudio: Boolean = false,
    val mimeType: String = "",
    // v3.6 home parity: NEW label, outside-copy warning, duration.
    val unseen: Boolean = false,
    val outsideExists: Boolean = false,
    val durationMs: Long = 0L,
    // v3.8 speed: precomputed during the vault scan so row binding
    // and sorting never stat the file (length()/lastModified()).
    val sizeBytes: Long = 0L,
    val modifiedMs: Long = 0L
)

/** A user-created folder inside the Privacy Vault (v2.3). */
data class VaultFolderItem(
    val name: String,
    val dir: File,
    val fileCount: Int,
    val unseenCount: Int = 0
)

/** One cell in the vault grid: either a folder or a hidden file. */
sealed class VaultEntry {
    data class Folder(val folder: VaultFolderItem) : VaultEntry()
    data class FileEntry(val item: VaultItem) : VaultEntry()
}
