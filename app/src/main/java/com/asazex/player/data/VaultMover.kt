package com.asazex.player.data

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.asazex.player.R
import com.asazex.player.util.VaultLogic
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService

/**
 * v3.0 true Privacy move.
 *
 * Hiding a file is a MOVE, not a copy: the file is copied into the
 * app-private vault, the copy is verified (size + SHA-256), and only
 * then is the original deleted from MediaStore so no other gallery or
 * player can see it. Android 11+ shows its own consent dialog for that
 * deletion (MediaStore.createDeleteRequest — a permanent delete, not
 * trash, so it does not linger in a trash folder). If the user declines
 * or deletion fails, the vault copy is rolled back and the user is told
 * plainly in Bengali that the file was NOT hidden — a vault copy is
 * never left behind looking hidden while the original stays visible,
 * unless the user explicitly chose "copy, keep original".
 */
object VaultMover {

    data class SourceInfo(
        val displayName: String,
        val mimeType: String,
        val relativePath: String,
        val sizeBytes: Long,
        val dataPath: String = ""
    )

    /** Resolve a picker/document URI to its MediaStore URI when possible. */
    fun mediaStoreUriFor(uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) return uri
        if (uri.authority == "com.android.providers.media.documents") {
            val docId = try {
                DocumentsContract.getDocumentId(uri)
            } catch (e: Exception) {
                return null
            }
            val parts = docId.split(":")
            if (parts.size != 2) return null
            val id = parts[1].toLongOrNull() ?: return null
            val collection = when (parts[0]) {
                "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> return null
            }
            return ContentUris.withAppendedId(collection, id)
        }
        return null
    }

    /**
     * v3.7: a file picked through the system picker often arrives as an
     * external-storage document URI ("primary:Movies/Ddddddd/x.mp4").
     * Deleting that document removes the file but can leave the
     * MediaStore row behind — a blank, unplayable entry still listed
     * outside Privacy (user screenshot). Resolve it to the real
     * MediaStore row so the delete request removes row + file together.
     */
    fun documentPathFor(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        val split = docId.indexOf(':')
        if (split < 0) return null
        val volume = docId.substring(0, split)
        val relative = docId.substring(split + 1).trim('/')
        if (relative.isEmpty()) return null
        return if (volume.equals("primary", ignoreCase = true)) {
            "/storage/emulated/0/$relative"
        } else {
            "/storage/$volume/$relative"
        }
    }

    /** MediaStore row for an absolute path, searching every collection. */
    fun mediaStoreUriForPath(activity: Activity, path: String): Uri? {
        if (path.isBlank()) return null
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external")
        )
        for (collection in collections) {
            try {
                activity.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA + "=?",
                    arrayOf(path), null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        return ContentUris.withAppendedId(
                            collection, cursor.getLong(0)
                        )
                    }
                }
            } catch (e: Exception) { }
        }
        return null
    }

    /** Best MediaStore URI for any source URI (document URIs included). */
    fun resolveMediaStoreUri(activity: Activity, uri: Uri): Uri? =
        mediaStoreUriFor(uri)
            ?: documentPathFor(uri)?.let { mediaStoreUriForPath(activity, it) }

    fun querySource(activity: Activity, uri: Uri): SourceInfo {
        val resolver = activity.contentResolver
        var name: String? = null
        var size = 0L
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0)
                    if (!cursor.isNull(1)) size = cursor.getLong(1)
                }
            }
        } catch (e: Exception) { }
        var relativePath = ""
        var dataPath = ""
        val mediaUri = resolveMediaStoreUri(activity, uri)
        if (mediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                resolver.query(
                    mediaUri,
                    arrayOf(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.MIME_TYPE,
                        MediaStore.MediaColumns.SIZE,
                        @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA
                    ),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        relativePath = cursor.getString(0).orEmpty()
                        if (name.isNullOrEmpty()) name = cursor.getString(1)
                        if (size <= 0 && !cursor.isNull(3)) size = cursor.getLong(3)
                        dataPath = cursor.getString(4).orEmpty()
                    }
                }
            } catch (e: Exception) { }
        }
        val mime = try {
            resolver.getType(uri).orEmpty()
        } catch (e: Exception) {
            ""
        }
        var displayName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "file_${System.currentTimeMillis()}"
        if (!displayName.contains('.') && mime.isNotEmpty()) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { ext ->
                displayName = "$displayName.$ext"
            }
        }
        return SourceInfo(displayName, mime, relativePath, size, dataPath)
    }

    /**
     * Copy [uri] into [targetDir] and verify size + SHA-256 against the
     * source stream. Writes the metadata sidecar. Returns the vault file,
     * or null (with any partial copy removed) on failure.
     */
    fun copyVerified(activity: Activity, uri: Uri, targetDir: File): File? {
        val info = querySource(activity, uri)
        targetDir.mkdirs()
        val safe = info.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(targetDir, "${System.currentTimeMillis()}_$safe")
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val input = activity.contentResolver.openInputStream(uri) ?: return null
            input.use { stream ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                    }
                }
            }
            val sourceSha = digest.digest().joinToString("") { "%02x".format(it) }
            val destSha = VaultLogic.sha256Hex(dest)
            if (!VaultLogic.verifyCopy(info.sizeBytes, dest.length(), sourceSha, destSha) ||
                copied != dest.length()
            ) {
                VaultLogic.deleteVaultFile(dest)
                return null
            }
            VaultLogic.writeMeta(
                dest,
                VaultLogic.VaultMeta(
                    displayName = info.displayName,
                    mimeType = info.mimeType,
                    relativePath = info.relativePath,
                    sizeBytes = dest.length(),
                    sha256 = sourceSha,
                    originalUri = (resolveMediaStoreUri(activity, uri) ?: uri).toString(),
                    originalPath = info.dataPath.ifBlank {
                        documentPathFor(uri) ?: if (info.relativePath.isNotBlank())
                            "/storage/emulated/0/" +
                                info.relativePath.trim('/') + "/" + info.displayName
                        else ""
                    }
                )
            )
            dest
        } catch (e: Exception) {
            VaultLogic.deleteVaultFile(dest)
            null
        }
    }

    /**
     * Restore a hidden file back to shared storage so galleries see it
     * again. The restored copy is verified (size + checksum) before the
     * caller removes the vault copy. Returns true only when verified.
     */
    fun restore(activity: Activity, file: File): Boolean =
        restoreDetailed(activity, file).success

    /**
     * v3.7 restore with a real outcome. Tries the original folder,
     * then the default NSPlayer folder. Success only when the file is
     * written, verified (size + checksum), IS_PENDING cleared AND the
     * row is queryable as visible — previously a silent IS_PENDING
     * update failure left the file invisible in the gallery while the
     * vault copy was deleted ("Restore করলে গ্যালারিতে আসে না").
     * The caller must keep the vault copy unless success is true.
     */
    fun restoreDetailed(
        activity: Activity,
        file: File
    ): VaultLogic.RestoreOutcome {
        val meta = VaultLogic.readMeta(file)
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() }
            ?: file.name.substringAfter('_', file.name)
        var mime = meta?.mimeType?.takeIf { it.isNotBlank() }
            ?: mimeForName(displayName)
        // A generic mime makes MediaStore reject/misfile the restore.
        if (mime == "application/octet-stream") {
            mime = mimeForName(displayName)
        }
        val kind = VaultLogic.restoreKind(mime, displayName)
        val relativePath = VaultLogic.sanitizeRelativePath(meta?.relativePath)
            ?: VaultLogic.defaultRelativePath(kind)
        val expectedSha = meta?.sha256?.takeIf { it.isNotBlank() }
            ?: VaultLogic.sha256Hex(file)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                restoreViaMediaStore(
                    activity, file, displayName, mime, kind,
                    relativePath, expectedSha
                )
            } else {
                restoreViaPublicDir(
                    activity, file, displayName, kind,
                    relativePath, expectedSha
                )
            }
        } catch (e: Exception) {
            VaultLogic.RestoreOutcome(
                false, VaultLogic.RestoreFailure.EXCEPTION
            )
        }
    }

    private fun restoreViaMediaStore(
        activity: Activity,
        file: File,
        displayName: String,
        mime: String,
        kind: VaultLogic.RestoreKind,
        relativePath: String,
        expectedSha: String?
    ): VaultLogic.RestoreOutcome {
        val resolver = activity.contentResolver
        val collection = when (kind) {
            VaultLogic.RestoreKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.OTHER -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val paths = listOf(relativePath, VaultLogic.defaultRelativePath(kind))
            .distinct()
        var lastFailure = VaultLogic.RestoreFailure.INSERT_REFUSED
        for (path in paths) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = try {
                resolver.insert(collection, values)
            } catch (e: Exception) {
                null
            }
            if (uri == null) {
                lastFailure = VaultLogic.RestoreFailure.INSERT_REFUSED
                continue
            }
            val copied = try {
                resolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                } != null
            } catch (e: Exception) {
                false
            }
            if (!copied) {
                try { resolver.delete(uri, null, null) } catch (e: Exception) { }
                lastFailure = VaultLogic.RestoreFailure.WRITE_FAILED
                continue
            }
            if (!verifyRestored(activity, uri, file.length(), expectedSha)) {
                try { resolver.delete(uri, null, null) } catch (e: Exception) { }
                lastFailure = VaultLogic.RestoreFailure.VERIFY_FAILED
                continue
            }
            val publish = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            val updated = try {
                resolver.update(uri, publish, null, null)
            } catch (e: Exception) {
                0
            }
            // Verify the row is really visible now, and learn the real
            // name/path MediaStore chose (duplicates get renamed).
            var visible = false
            var actualName = displayName
            var actualPath = ""
            try {
                resolver.query(
                    uri,
                    arrayOf(
                        MediaStore.MediaColumns.IS_PENDING,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        @Suppress("DEPRECATION")
                        MediaStore.MediaColumns.DATA
                    ),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        visible = cursor.getInt(0) == 0
                        actualName = cursor.getString(1) ?: displayName
                        actualPath = cursor.getString(2).orEmpty()
                    }
                }
            } catch (e: Exception) { }
            if (!visible) {
                // One more publish attempt before giving up on this path.
                try { resolver.update(uri, publish, null, null) }
                catch (e: Exception) { }
                try {
                    resolver.query(
                        uri,
                        arrayOf(MediaStore.MediaColumns.IS_PENDING),
                        null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            visible = cursor.getInt(0) == 0
                        }
                    }
                } catch (e: Exception) { }
            }
            if (!visible) {
                try { resolver.delete(uri, null, null) } catch (e: Exception) { }
                lastFailure = if (updated > 0) {
                    VaultLogic.RestoreFailure.NOT_VISIBLE
                } else {
                    VaultLogic.RestoreFailure.STILL_PENDING
                }
                continue
            }
            if (actualPath.isNotBlank()) {
                try {
                    MediaScannerConnection.scanFile(
                        activity, arrayOf(actualPath), null, null
                    )
                } catch (e: Exception) { }
            }
            return VaultLogic.RestoreOutcome(
                success = true,
                restoredName = actualName,
                restoredPath = actualPath.ifBlank { "$path/$actualName" }
            )
        }
        return VaultLogic.RestoreOutcome(false, lastFailure)
    }

    private fun verifyRestored(
        activity: Activity,
        uri: Uri,
        expectedSize: Long,
        expectedSha: String?
    ): Boolean {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            activity.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    total += read
                }
            } ?: return false
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            VaultLogic.verifyCopy(expectedSize, total, expectedSha, sha)
        } catch (e: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreViaPublicDir(
        activity: Activity,
        file: File,
        displayName: String,
        kind: VaultLogic.RestoreKind,
        relativePath: String,
        expectedSha: String?
    ): VaultLogic.RestoreOutcome {
        val base = Environment.getExternalStorageDirectory()
        var dir = File(base, relativePath)
        if (!dir.mkdirs() && !dir.isDirectory) {
            dir = File(base, VaultLogic.defaultRelativePath(kind))
            if (!dir.mkdirs() && !dir.isDirectory) {
                return VaultLogic.RestoreOutcome(
                    false, VaultLogic.RestoreFailure.INSERT_REFUSED
                )
            }
        }
        var dest = File(dir, displayName)
        if (dest.exists()) {
            val stem = displayName.substringBeforeLast('.', displayName)
            val ext = displayName.substringAfterLast('.', "")
            var n = 2
            while (dest.exists()) {
                dest = File(dir, if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext")
                n++
            }
        }
        file.inputStream().use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        if (!VaultLogic.verifyCopy(
                file.length(), dest.length(), expectedSha, VaultLogic.sha256Hex(dest)
            )
        ) {
            dest.delete()
            return VaultLogic.RestoreOutcome(
                false, VaultLogic.RestoreFailure.VERIFY_FAILED
            )
        }
        MediaScannerConnection.scanFile(
            activity, arrayOf(dest.absolutePath), null, null
        )
        return VaultLogic.RestoreOutcome(
            success = true,
            restoredName = dest.name,
            restoredPath = dest.absolutePath
        )
    }


    /**
     * v3.6: is the original really gone? Checks the MediaStore row AND
     * the file on disk. A granted delete consent is not trusted on its
     * own — some phones leave the row/file behind, and the user then
     * sees the file both in Privacy and in the gallery.
     */
    fun originalState(activity: Activity, uri: Uri): VaultLogic.OriginalState {
        val mediaUri = resolveMediaStoreUri(activity, uri)
        var rowFound: Boolean? = null
        var fileExists: Boolean? = null
        if (mediaUri != null) {
            try {
                activity.contentResolver.query(
                    mediaUri, arrayOf(MediaStore.MediaColumns._ID), null, null, null
                )?.use { cursor -> rowFound = cursor.moveToFirst() }
            } catch (e: Exception) {
                rowFound = null
            }
            try {
                activity.contentResolver.query(
                    mediaUri,
                    arrayOf(@Suppress("DEPRECATION") MediaStore.MediaColumns.DATA),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val path = cursor.getString(0).orEmpty()
                        if (path.isNotBlank()) fileExists = File(path).exists()
                    }
                }
            } catch (e: Exception) { }
        } else {
            // Document-provider file: still openable = still exists.
            fileExists = try {
                activity.contentResolver.openInputStream(uri)?.use { true } ?: false
            } catch (e: Exception) {
                false
            }
        }
        return VaultLogic.decideOriginalState(rowFound, fileExists)
    }


    /**
     * v3.7: remove a leftover MediaStore row whose file is already
     * gone (blank thumbnail outside Privacy). Tries a direct row
     * delete, then asks the media scanner to rescan the path (which
     * drops the row), then re-checks. Returns true when the entry is
     * really gone. A row whose file still exists is never touched here.
     */
    fun cleanupOrphanRow(activity: Activity, uri: Uri): Boolean {
        val mediaUri = resolveMediaStoreUri(activity, uri) ?: return false
        var rowFound: Boolean? = null
        var dataPath = ""
        try {
            activity.contentResolver.query(
                mediaUri,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA
                ),
                null, null, null
            )?.use { cursor ->
                rowFound = cursor.moveToFirst()
                if (rowFound == true) dataPath = cursor.getString(1).orEmpty()
            }
        } catch (e: Exception) { }
        if (rowFound != true) return true // already gone
        val fileExists = dataPath.takeIf { it.isNotBlank() }
            ?.let { File(it).exists() }
        if (!VaultLogic.isOrphanRow(rowFound, fileExists)) return false
        try {
            activity.contentResolver.delete(mediaUri, null, null)
        } catch (e: Exception) { }
        if (originalState(activity, mediaUri) ==
            VaultLogic.OriginalState.GONE
        ) return true
        if (dataPath.isNotBlank()) {
            try {
                MediaScannerConnection.scanFile(
                    activity, arrayOf(dataPath), null, null
                )
            } catch (e: Exception) { }
            // Scanner is async; give it a brief chance, then re-check.
            try { Thread.sleep(600) } catch (e: Exception) { }
        }
        return originalState(activity, mediaUri) ==
            VaultLogic.OriginalState.GONE
    }

    /** True when the outside entry is only a broken leftover row. */
    fun isOrphanOutside(activity: Activity, uri: Uri): Boolean {
        val mediaUri = resolveMediaStoreUri(activity, uri) ?: return false
        var rowFound: Boolean? = null
        var fileExists: Boolean? = null
        try {
            activity.contentResolver.query(
                mediaUri,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA
                ),
                null, null, null
            )?.use { cursor ->
                rowFound = cursor.moveToFirst()
                if (rowFound == true) {
                    val path = cursor.getString(1).orEmpty()
                    if (path.isNotBlank()) fileExists = File(path).exists()
                }
            }
        } catch (e: Exception) { }
        return VaultLogic.isOrphanRow(rowFound, fileExists)
    }

    /** Original state from a vault sidecar (old copy-hidden cleanup). */
    fun originalStateForMeta(
        activity: Activity,
        meta: VaultLogic.VaultMeta
    ): VaultLogic.OriginalState {
        if (meta.originalUri.isNotBlank()) {
            val state = originalState(activity, Uri.parse(meta.originalUri))
            if (state == VaultLogic.OriginalState.STILL_EXISTS) return state
            if (meta.originalPath.isNotBlank() && File(meta.originalPath).exists()) {
                return VaultLogic.OriginalState.STILL_EXISTS
            }
            return state
        }
        // Old sidecar without a uri: relative path + name on disk.
        val candidates = listOf(
            meta.originalPath,
            if (meta.relativePath.isNotBlank())
                "/storage/emulated/0/" + meta.relativePath.trim('/') +
                    "/" + meta.displayName
            else ""
        ).filter { it.isNotBlank() }
        if (candidates.isEmpty()) return VaultLogic.OriginalState.UNKNOWN
        return if (candidates.any { File(it).exists() }) {
            VaultLogic.OriginalState.STILL_EXISTS
        } else {
            VaultLogic.OriginalState.GONE
        }
    }

    /** Find the MediaStore uri for an outside original, for cleanup. */
    fun findOriginalUri(activity: Activity, meta: VaultLogic.VaultMeta): Uri? {
        if (meta.originalUri.isNotBlank()) {
            val uri = Uri.parse(meta.originalUri)
            if (originalState(activity, uri) ==
                VaultLogic.OriginalState.STILL_EXISTS
            ) return resolveMediaStoreUri(activity, uri) ?: uri
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val rel = meta.relativePath.trim('/')
        if (rel.isBlank() || meta.displayName.isBlank()) return null
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external")
        )
        for (collection in collections) {
            try {
                activity.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " +
                        MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    arrayOf("$rel/", meta.displayName), null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        return ContentUris.withAppendedId(
                            collection, cursor.getLong(0)
                        )
                    }
                }
            } catch (e: Exception) { }
        }
        return null
    }

    fun mimeForName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "mkv" -> "video/x-matroska"
                "ts" -> "video/mp2t"
                "flv" -> "video/x-flv"
                "wmv" -> "video/x-ms-wmv"
                "heic" -> "image/heic"
                else -> "application/octet-stream"
            }
    }
}

/**
 * Drives one hide operation for an activity: Bengali choice dialog
 * (Move is the default), verified copy, original deletion with the
 * system consent dialog when Android requires it, and rollback with a
 * plain Bengali explanation when deletion is declined or fails.
 *
 * The activity owns the ActivityResult launcher and forwards its result
 * to [onConsentResult]; [launchConsent] starts that launcher.
 */
class VaultMoveController(
    private val activity: Activity,
    private val executor: ExecutorService,
    private val launchConsent: (IntentSender) -> Unit,
    private val onBusy: (Boolean) -> Unit = {},
    private val onDone: (VaultLogic.MoveResult?) -> Unit = {}
) {
    // (source uri, vault copy) pairs for the operation in flight.
    private var pending: List<Pair<Uri, File>> = emptyList()
    private var deletedSources: MutableSet<Uri> = mutableSetOf()
    private var consentBatch: List<Uri> = emptyList()
    private var remainingAfterConsent: List<Uri> = emptyList()
    private var deleteAttempts = 0

    fun start(uris: List<Uri>, targetDir: File) {
        if (uris.isEmpty()) {
            onDone(null)
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.vault_move_title)
            .setMessage(R.string.vault_move_msg)
            .setPositiveButton(R.string.vault_move_do) { _, _ ->
                copyThenDelete(uris, targetDir, VaultLogic.MoveChoice.MOVE)
            }
            .setNeutralButton(R.string.vault_move_copy) { _, _ ->
                copyThenDelete(uris, targetDir, VaultLogic.MoveChoice.COPY_KEEP_ORIGINAL)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onDone(null) }
            .setOnCancelListener { onDone(null) }
            .show()
    }

    private fun copyThenDelete(
        uris: List<Uri>,
        targetDir: File,
        choice: VaultLogic.MoveChoice
    ) {
        onBusy(true)
        executor.execute {
            val copies = mutableListOf<Pair<Uri, File>>()
            var failed = false
            for (uri in uris) {
                val dest = VaultMover.copyVerified(activity, uri, targetDir)
                if (dest == null) {
                    failed = true
                    break
                }
                copies.add(uri to dest)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (failed) {
                    copies.forEach { VaultLogic.deleteVaultFile(it.second) }
                    onBusy(false)
                    Toast.makeText(activity, R.string.vault_failed, Toast.LENGTH_LONG).show()
                    onDone(VaultLogic.MoveResult.ROLLED_BACK_NOT_HIDDEN)
                    return@runOnUiThread
                }
                pending = copies
                deletedSources = mutableSetOf()
                deleteAttempts = 0
                when (choice) {
                    VaultLogic.MoveChoice.COPY_KEEP_ORIGINAL -> {
                        onBusy(false)
                        Toast.makeText(
                            activity, R.string.vault_move_copy_warn, Toast.LENGTH_LONG
                        ).show()
                        onDone(VaultLogic.MoveResult.KEPT_COPY_VISIBLE)
                    }
                    else -> deleteOriginals(uris)
                }
            }
        }
    }

    /**
     * Delete originals. MediaStore items on Android 11+ go through one
     * system consent request first (all-or-nothing); document-provider
     * items are deleted directly afterwards, so a declined consent can
     * never strand a file whose original is already gone.
     */
    private fun deleteOriginals(uris: List<Uri>) {
        // v3.7: resolve picker document URIs to their MediaStore rows
        // first, so row + file are deleted together and no blank
        // leftover entry stays outside Privacy.
        val mediaUris = uris.mapNotNull {
            VaultMover.resolveMediaStoreUri(activity, it)
        }
        val docUris = uris.filter {
            VaultMover.resolveMediaStoreUri(activity, it) == null
        }
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaUris.isNotEmpty() -> {
                consentBatch = uris.filter {
                    VaultMover.resolveMediaStoreUri(activity, it) != null
                }
                remainingAfterConsent = docUris
                try {
                    val request = MediaStore.createDeleteRequest(
                        activity.contentResolver, mediaUris
                    )
                    launchConsent(request.intentSender)
                } catch (e: Exception) {
                    finishDelete()
                }
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && mediaUris.isNotEmpty() -> {
                deleteSyncSequential(uris)
            }
            else -> deleteSyncAll(uris)
        }
    }

    /** Android 10: deleting others' media throws RecoverableSecurityException. */
    private fun deleteSyncSequential(uris: List<Uri>) {
        executor.execute {
            var consentSender: IntentSender? = null
            var consentUri: Uri? = null
            val rest = mutableListOf<Uri>()
            for (uri in uris) {
                if (consentSender != null) {
                    rest.add(uri)
                    continue
                }
                try {
                    if (deleteOneSync(uri)) deletedSources.add(uri)
                } catch (e: RecoverableSecurityException) {
                    consentSender = e.userAction.actionIntent.intentSender
                    consentUri = uri
                } catch (e: Exception) { }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (consentSender != null && consentUri != null) {
                    consentBatch = listOf(consentUri)
                    remainingAfterConsent = rest
                    launchConsent(consentSender)
                } else {
                    finishDelete()
                }
            }
        }
    }

    private fun deleteSyncAll(uris: List<Uri>) {
        executor.execute {
            for (uri in uris) {
                try {
                    if (deleteOneSync(uri)) deletedSources.add(uri)
                } catch (e: Exception) { }
            }
            activity.runOnUiThread {
                if (!activity.isDestroyed) finishDelete()
            }
        }
    }

    private fun deleteOneSync(uri: Uri): Boolean {
        val mediaUri = VaultMover.resolveMediaStoreUri(activity, uri)
        return if (mediaUri != null) {
            activity.contentResolver.delete(mediaUri, null, null) > 0
        } else if (DocumentsContract.isDocumentUri(activity, uri)) {
            DocumentsContract.deleteDocument(activity.contentResolver, uri)
        } else {
            activity.contentResolver.delete(uri, null, null) > 0
        }
    }

    /** Forward the system consent dialog result here. */
    fun onConsentResult(granted: Boolean) {
        if (granted) {
            deletedSources.addAll(consentBatch)
            val remaining = remainingAfterConsent
            consentBatch = emptyList()
            remainingAfterConsent = emptyList()
            if (remaining.isEmpty()) {
                finishDelete()
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                deleteSyncSequential(remaining)
            } else {
                deleteSyncAll(remaining)
            }
        } else {
            // Declined: nothing in this batch was deleted. Roll back the
            // copies whose originals still exist (all of them, normally).
            consentBatch = emptyList()
            remainingAfterConsent = emptyList()
            finishDelete()
        }
    }

    /**
     * v3.6: verify every original is really gone before claiming
     * hidden. Consent granted / delete returned >0 is not enough —
     * if the original is still outside, tell the user in Bengali and
     * offer to delete again; never silently leave a copy in Privacy
     * while the original stays in the gallery.
     */
    private fun finishDelete() {
        val snapshot = pending
        executor.execute {
            // v3.7: a leftover row with no file is not "still outside"
            // content — remove the broken entry, then verify again.
            snapshot.forEach { (uri, _) ->
                if (VaultMover.isOrphanOutside(activity, uri)) {
                    VaultMover.cleanupOrphanRow(activity, uri)
                }
            }
            val stillOutside = snapshot.filter { (uri, _) ->
                VaultMover.originalState(activity, uri) ==
                    VaultLogic.OriginalState.STILL_EXISTS
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when {
                    stillOutside.isEmpty() -> {
                        pending = emptyList()
                        onBusy(false)
                        Toast.makeText(
                            activity, R.string.vault_hidden_done, Toast.LENGTH_LONG
                        ).show()
                        onDone(VaultLogic.MoveResult.HIDDEN)
                    }
                    VaultLogic.shouldRetryDelete(deleteAttempts) -> {
                        deleteAttempts++
                        onBusy(false)
                        AlertDialog.Builder(activity)
                            .setTitle(R.string.vault_still_outside_title)
                            .setMessage(R.string.vault_still_outside_msg)
                            .setPositiveButton(R.string.vault_delete_again) { _, _ ->
                                onBusy(true)
                                // Keep only the still-outside pairs pending;
                                // already-gone ones stay hidden.
                                pending = stillOutside
                                deletedSources = mutableSetOf()
                                deleteOriginals(stillOutside.map { it.first })
                            }
                            .setNegativeButton(R.string.vault_give_up) { _, _ ->
                                rollbackStillOutside(stillOutside, snapshot)
                            }
                            .setOnCancelListener {
                                rollbackStillOutside(stillOutside, snapshot)
                            }
                            .show()
                    }
                    else -> rollbackStillOutside(stillOutside, snapshot)
                }
            }
        }
    }

    /** Roll back copies whose originals remain; keep truly hidden ones. */
    private fun rollbackStillOutside(
        stillOutside: List<Pair<Uri, File>>,
        snapshot: List<Pair<Uri, File>>
    ) {
        stillOutside.forEach { VaultLogic.deleteVaultFile(it.second) }
        val anyHidden = snapshot.size > stillOutside.size
        pending = emptyList()
        onBusy(false)
        if (anyHidden) {
            Toast.makeText(
                activity, R.string.vault_partially_hidden, Toast.LENGTH_LONG
            ).show()
        } else {
            AlertDialog.Builder(activity)
                .setTitle(R.string.vault_not_hidden_title)
                .setMessage(R.string.vault_not_hidden_msg)
                .setPositiveButton(R.string.ok, null)
                .show()
        }
        onDone(VaultLogic.MoveResult.ROLLED_BACK_NOT_HIDDEN)
    }
}
