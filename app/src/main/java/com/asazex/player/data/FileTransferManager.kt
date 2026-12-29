package com.asazex.player.data

import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.VaultLogic
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * v3.8 Copy / Cut / Paste engine.
 *
 * One clipboard for the whole app session: copy/cut in the video
 * list, Photos, Music or Privacy, then paste in any other folder
 * (gallery folder or Privacy folder). Every paste is a streamed
 * copy verified by size + SHA-256 before it counts as done; a CUT
 * source is deleted only after that verification (see
 * FileTransferLogic.shouldDeleteSource), gallery sources through
 * the Android 11+ system delete consent where required. If the
 * user declines that consent, both copies stay and the UI says so
 * in Bengali — nothing is silently lost.
 */
object TransferClipboard {
    @Volatile var mode: FileTransferLogic.Mode? = null
        private set
    @Volatile var items: List<TransferItem> = emptyList()
        private set

    val hasItems: Boolean get() = mode != null && items.isNotEmpty()

    fun set(mode: FileTransferLogic.Mode, newItems: List<TransferItem>) {
        this.mode = mode
        items = newItems.distinctBy { it.key }
    }

    fun clear() {
        mode = null
        items = emptyList()
    }
}

/** One file on the clipboard: gallery (MediaStore) or Privacy vault. */
data class TransferItem(
    val key: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val galleryUri: Uri? = null,
    val vaultFile: File? = null,
    /** Gallery relative path of the source folder, "" for vault. */
    val relativePath: String = ""
) {
    val isVault: Boolean get() = vaultFile != null
    val kind: FileTransferLogic.MediaKind
        get() = FileTransferLogic.kindOf(mimeType, displayName)
}

/** Paste destination: a gallery folder or a Privacy folder. */
sealed class TransferDestination {
    abstract val label: String
    abstract val locationKey: String

    data class Gallery(
        val relativePath: String,
        override val label: String
    ) : TransferDestination() {
        override val locationKey: String get() = "gallery:$relativePath"
    }

    data class Vault(
        val dir: File,
        override val label: String
    ) : TransferDestination() {
        override val locationKey: String get() = "vault:${dir.absolutePath}"
    }
}

class FileTransferManager(private val activity: Activity) {

    companion object {
        private const val FOLDER_CACHE_MS = 60_000L

        @Volatile
        private var cachedFolders: Pair<Long, List<String>>? = null

        fun invalidateFolderCache() {
            cachedFolders = null
        }
    }

    data class CopyOutcome(
        val verified: Boolean,
        val destinationLabel: String = "",
        val errorBn: String = ""
    )

    private val resolver get() = activity.contentResolver

    // ----- Destination inspection -----

    /** Display names already present in [destination] (lowercase set). */
    fun existingNames(destination: TransferDestination): Set<String> =
        when (destination) {
            is TransferDestination.Vault -> vaultDisplayNames(destination.dir)
            is TransferDestination.Gallery -> galleryNames(destination.relativePath)
        }

    fun vaultDisplayNames(dir: File): Set<String> =
        VaultLogic.vaultFiles(dir).map { file ->
            (VaultLogic.readMeta(file)?.displayName
                ?: file.name.substringAfter('_', file.name)).lowercase()
        }.toSet()

    private fun galleryNames(relativePath: String): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptySet()
        val names = mutableSetOf<String>()
        val wanted = relativePath.trim('/') + "/"
        try {
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                arrayOf(wanted), null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { names.add(it.lowercase()) }
                }
            }
        } catch (e: Exception) {
            // Best effort: MediaStore itself renames on insert clash.
        }
        return names
    }

    /**
     * Distinct gallery folder relative paths (for the picker).
     * v3.9 speed: cached for a minute — the Move/Copy screen opens
     * instantly on repeat use; the cache is dropped after any paste.
     */
    fun galleryFolders(): List<String> {
        val now = System.currentTimeMillis()
        cachedFolders?.let { (at, folders) ->
            if (now - at < FOLDER_CACHE_MS) return folders
        }
        val folders = scanGalleryFolders()
        cachedFolders = now to folders
        return folders
    }

    private fun scanGalleryFolders(): List<String> {
        val defaults = listOf(
            "Movies", "DCIM/Camera", "Pictures", "Music", "Download",
            "Movies/NSPlayer", "Pictures/NSPlayer", "Music/NSPlayer",
            "Download/NSPlayer"
        )
        val found = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                resolver.query(
                    MediaStore.Files.getContentUri("external"),
                    arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                    null, null, null
                )?.use { cursor ->
                    while (cursor.moveToNext() && found.size < 400) {
                        val path = cursor.getString(0)?.trim('/').orEmpty()
                        if (path.isNotEmpty()) found.add(path)
                    }
                }
            } catch (e: Exception) {
                // Defaults still offered.
            }
        }
        return (found + defaults).distinct()
            .sortedBy { it.lowercase() }
    }

    // ----- Copy one file (verified) -----

    /**
     * Copy [item] into [destination] as [finalName]. When
     * [replaceExisting] the same-named destination file is removed
     * first (explicit user choice). [isCancelled] is polled between
     * chunks; a cancelled/failed copy removes its partial output.
     * Background thread only.
     */
    fun copyOne(
        item: TransferItem,
        destination: TransferDestination,
        finalName: String,
        replaceExisting: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (copied: Long, total: Long) -> Unit
    ): CopyOutcome {
        val safeName = FileTransferLogic.sanitizeFileName(finalName)
        return try {
            when (destination) {
                is TransferDestination.Vault -> copyToVault(
                    item, destination, safeName, replaceExisting,
                    isCancelled, onBytes
                )
                is TransferDestination.Gallery -> copyToGallery(
                    item, destination, safeName, replaceExisting,
                    isCancelled, onBytes
                )
            }
        } catch (e: Exception) {
            CopyOutcome(false, errorBn = "কপি করা যায়নি: ${item.displayName}")
        }
    }

    private fun openSource(item: TransferItem): InputStream? =
        if (item.vaultFile != null) {
            item.vaultFile.inputStream()
        } else {
            item.galleryUri?.let { resolver.openInputStream(it) }
        }

    private fun sourceSize(item: TransferItem): Long =
        if (item.vaultFile != null) item.vaultFile.length() else item.sizeBytes

    /** Stream copy computing SHA-256; returns (bytes, sha) or null. */
    private fun streamCopy(
        input: InputStream,
        output: OutputStream,
        total: Long,
        isCancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): Pair<Long, String>? {
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val buffer = ByteArray(128 * 1024)
        while (true) {
            if (isCancelled()) return null
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            copied += read
            onBytes(copied, total)
        }
        output.flush()
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        return copied to sha
    }

    private fun shaOfStream(input: InputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            total += read
        }
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyToVault(
        item: TransferItem,
        destination: TransferDestination.Vault,
        finalName: String,
        replaceExisting: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): CopyOutcome {
        destination.dir.mkdirs()
        if (replaceExisting) {
            VaultLogic.vaultFiles(destination.dir).forEach { file ->
                val name = VaultLogic.readMeta(file)?.displayName
                    ?: file.name.substringAfter('_', file.name)
                if (name.equals(finalName, ignoreCase = true) &&
                    file.absolutePath != item.vaultFile?.absolutePath
                ) {
                    VaultLogic.deleteVaultFile(file)
                }
            }
        }
        val safe = finalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(
            destination.dir, "${System.currentTimeMillis()}_$safe"
        )
        val total = sourceSize(item)
        val result = try {
            val input = openSource(item)
                ?: return CopyOutcome(false, errorBn = "ফাইলটা খোলা যায়নি: ${item.displayName}")
            input.use { stream ->
                dest.outputStream().use { output ->
                    streamCopy(stream, output, total, isCancelled, onBytes)
                }
            }
        } catch (e: Exception) {
            null
        }
        if (result == null) {
            VaultLogic.deleteVaultFile(dest)
            return CopyOutcome(
                false,
                errorBn = if (isCancelled()) "বাতিল করা হয়েছে"
                else "কপি করা যায়নি: ${item.displayName}"
            )
        }
        val (copied, sourceSha) = result
        val destSha = VaultLogic.sha256Hex(dest)
        if (!FileTransferLogic.verifyOk(total, dest.length(), sourceSha, destSha) ||
            copied != dest.length()
        ) {
            VaultLogic.deleteVaultFile(dest)
            return CopyOutcome(
                false,
                errorBn = "কপিটা ঠিকমতো মেলেনি, বাতিল করা হয়েছে: ${item.displayName}"
            )
        }
        // Sidecar: keep original-location info so Restore/cleanup and
        // the outside-copy warning keep working for pasted files.
        val meta = when {
            item.vaultFile != null -> {
                val old = VaultLogic.readMeta(item.vaultFile)
                VaultLogic.VaultMeta(
                    displayName = finalName,
                    mimeType = old?.mimeType?.takeIf { it.isNotBlank() }
                        ?: item.mimeType,
                    relativePath = old?.relativePath.orEmpty(),
                    sizeBytes = dest.length(),
                    sha256 = sourceSha,
                    originalUri = old?.originalUri.orEmpty(),
                    originalPath = old?.originalPath.orEmpty()
                )
            }
            item.galleryUri != null -> {
                val info = VaultMover.querySource(activity, item.galleryUri)
                VaultLogic.VaultMeta(
                    displayName = finalName,
                    mimeType = info.mimeType.ifBlank { item.mimeType },
                    relativePath = info.relativePath.ifBlank { item.relativePath },
                    sizeBytes = dest.length(),
                    sha256 = sourceSha,
                    originalUri = (VaultMover.resolveMediaStoreUri(
                        activity, item.galleryUri
                    ) ?: item.galleryUri).toString(),
                    originalPath = info.dataPath
                )
            }
            else -> VaultLogic.VaultMeta(
                finalName, item.mimeType, item.relativePath,
                dest.length(), sourceSha
            )
        }
        VaultLogic.writeMeta(dest, meta)
        return CopyOutcome(true, destinationLabel = destination.label)
    }

    private fun copyToGallery(
        item: TransferItem,
        destination: TransferDestination.Gallery,
        finalName: String,
        replaceExisting: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): CopyOutcome {
        val kind = item.kind
        val effectivePath = FileTransferLogic.effectiveRelativePath(
            destination.relativePath, kind
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return copyToGalleryLegacy(
                item, effectivePath, finalName, replaceExisting,
                isCancelled, onBytes
            )
        }
        // v3.9: try the exact folder the user picked first (a custom
        // top folder like "Apn" in the reference video); only when
        // MediaStore refuses that path fall back to the kind's own
        // top folder. Restore already works this way (v3.7).
        val exactPath = destination.relativePath.trim('/')
        val attempts = listOf(exactPath, effectivePath).distinct()
            .filter { it.isNotBlank() }
        var lastOutcome: CopyOutcome? = null
        for ((index, path) in attempts.withIndex()) {
            val (outcome, insertFailed) = copyToGalleryAt(
                item, path, finalName, replaceExisting, isCancelled, onBytes
            )
            if (outcome.verified || !insertFailed ||
                index == attempts.lastIndex
            ) {
                return outcome
            }
            lastOutcome = outcome
        }
        return lastOutcome ?: CopyOutcome(
            false, errorBn = "কপি করা যায়নি: ${item.displayName}"
        )
    }

    /** One gallery copy attempt; second value = insert refused. */
    private fun copyToGalleryAt(
        item: TransferItem,
        relativePath: String,
        finalName: String,
        replaceExisting: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): Pair<CopyOutcome, Boolean> {
        val kind = item.kind
        if (replaceExisting) {
            findGalleryFile(relativePath, finalName)?.let { existing ->
                if (existing != item.galleryUri) {
                    try {
                        resolver.delete(existing, null, null)
                    } catch (e: Exception) {
                        // Owned by another app: insert will rename;
                        // the summary still reports the real outcome.
                    }
                }
            }
        }
        val collection = when (kind) {
            FileTransferLogic.MediaKind.VIDEO ->
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            FileTransferLogic.MediaKind.IMAGE ->
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            FileTransferLogic.MediaKind.AUDIO ->
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            FileTransferLogic.MediaKind.OTHER ->
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val mime = item.mimeType.takeIf {
            it.isNotBlank() && it != "application/octet-stream"
        } ?: VaultMover.mimeForName(finalName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: Exception) {
            null
        } ?: return CopyOutcome(
            false, errorBn = "ওই ফোল্ডারে জায়গা তৈরি করা যায়নি: $relativePath"
        ) to true
        val total = sourceSize(item)
        val result = try {
            val input = openSource(item)
            val output = resolver.openOutputStream(uri)
            if (input == null || output == null) {
                input?.close(); output?.close(); null
            } else {
                input.use { stream ->
                    output.use { out ->
                        streamCopy(stream, out, total, isCancelled, onBytes)
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
        if (result == null) {
            try { resolver.delete(uri, null, null) } catch (e: Exception) { }
            return CopyOutcome(
                false,
                errorBn = if (isCancelled()) "বাতিল করা হয়েছে"
                else "কপি করা যায়নি: ${item.displayName}"
            ) to false
        }
        val (copied, sourceSha) = result
        // Verify the written file by reading it back (size + SHA-256).
        val verified = try {
            resolver.openInputStream(uri)?.use { stream ->
                val (size, sha) = shaOfStream(stream)
                FileTransferLogic.verifyOk(total, size, sourceSha, sha) &&
                    copied == size
            } ?: false
        } catch (e: Exception) {
            false
        }
        if (!verified) {
            try { resolver.delete(uri, null, null) } catch (e: Exception) { }
            return CopyOutcome(
                false,
                errorBn = "কপিটা ঠিকমতো মেলেনি, বাতিল করা হয়েছে: ${item.displayName}"
            ) to false
        }
        // Publish: clear IS_PENDING and confirm the row is visible,
        // the same guard Restore uses (v3.7).
        val publish = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        try { resolver.update(uri, publish, null, null) } catch (e: Exception) { }
        var visible = false
        var actualName = finalName
        try {
            resolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.DISPLAY_NAME
                ), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    visible = cursor.getInt(0) == 0
                    actualName = cursor.getString(1) ?: finalName
                }
            }
        } catch (e: Exception) { }
        if (!visible) {
            try { resolver.delete(uri, null, null) } catch (e: Exception) { }
            return CopyOutcome(
                false,
                errorBn = "ফাইলটা গ্যালারিতে দেখানো যায়নি, বাতিল করা হয়েছে: ${item.displayName}"
            ) to false
        }
        return CopyOutcome(
            true, destinationLabel = "$relativePath/$actualName"
        ) to false
    }

    @Suppress("DEPRECATION")
    private fun copyToGalleryLegacy(
        item: TransferItem,
        relativePath: String,
        finalName: String,
        replaceExisting: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): CopyOutcome {
        val dir = File(Environment.getExternalStorageDirectory(), relativePath)
        if (!dir.mkdirs() && !dir.isDirectory) {
            return CopyOutcome(false, errorBn = "ফোল্ডার তৈরি করা যায়নি: $relativePath")
        }
        var dest = File(dir, finalName)
        if (dest.exists() && !replaceExisting) {
            val existing = dir.list()?.toList().orEmpty()
            dest = File(dir, FileTransferLogic.renamedName(finalName, existing))
        }
        val total = sourceSize(item)
        val result = try {
            val input = openSource(item) ?: return CopyOutcome(
                false, errorBn = "ফাইলটা খোলা যায়নি: ${item.displayName}"
            )
            input.use { stream ->
                dest.outputStream().use { output ->
                    streamCopy(stream, output, total, isCancelled, onBytes)
                }
            }
        } catch (e: Exception) {
            null
        }
        if (result == null ||
            !FileTransferLogic.verifyOk(
                total, dest.length(), result.second, VaultLogic.sha256Hex(dest)
            )
        ) {
            dest.delete()
            return CopyOutcome(false, errorBn = "কপি করা যায়নি: ${item.displayName}")
        }
        MediaScannerConnection.scanFile(
            activity, arrayOf(dest.absolutePath), null, null
        )
        return CopyOutcome(true, destinationLabel = dest.absolutePath)
    }

    fun findGalleryFile(relativePath: String, displayName: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val collection = MediaStore.Files.getContentUri("external")
        return try {
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " +
                    MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                arrayOf(relativePath.trim('/') + "/", displayName), null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(collection, cursor.getLong(0))
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    // ----- CUT source deletion (only after verified copy) -----

    fun deleteVaultSource(item: TransferItem): Boolean {
        val file = item.vaultFile ?: return false
        return VaultLogic.deleteVaultFile(file)
    }

    /** Gallery sources that need the system delete consent (API 30+). */
    fun gallerySourceUris(items: List<TransferItem>): List<Uri> =
        items.mapNotNull { item ->
            item.galleryUri?.let {
                VaultMover.resolveMediaStoreUri(activity, it) ?: it
            }
        }

    /** Direct delete for pre-Android-11 / own files. */
    fun deleteGallerySourceDirect(item: TransferItem): Boolean {
        val uri = item.galleryUri ?: return false
        val mediaUri = VaultMover.resolveMediaStoreUri(activity, uri) ?: uri
        return try {
            resolver.delete(mediaUri, null, null) > 0 ||
                VaultMover.originalState(activity, mediaUri) ==
                VaultLogic.OriginalState.GONE
        } catch (e: Exception) {
            false
        }
    }
}
