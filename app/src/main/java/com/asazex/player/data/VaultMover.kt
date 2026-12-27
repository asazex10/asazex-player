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
        val sizeBytes: Long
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
        val mediaUri = mediaStoreUriFor(uri)
        if (mediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                resolver.query(
                    mediaUri,
                    arrayOf(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.MIME_TYPE,
                        MediaStore.MediaColumns.SIZE
                    ),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        relativePath = cursor.getString(0).orEmpty()
                        if (name.isNullOrEmpty()) name = cursor.getString(1)
                        if (size <= 0 && !cursor.isNull(3)) size = cursor.getLong(3)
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
        return SourceInfo(displayName, mime, relativePath, size)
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
                    sha256 = sourceSha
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
    fun restore(activity: Activity, file: File): Boolean {
        val meta = VaultLogic.readMeta(file)
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() }
            ?: file.name.substringAfter('_', file.name)
        val mime = meta?.mimeType?.takeIf { it.isNotBlank() } ?: mimeForName(displayName)
        val kind = VaultLogic.restoreKind(mime, displayName)
        val relativePath = VaultLogic.sanitizeRelativePath(meta?.relativePath)
            ?: VaultLogic.defaultRelativePath(kind)
        val expectedSha = meta?.sha256?.takeIf { it.isNotBlank() }
            ?: VaultLogic.sha256Hex(file)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                restoreViaMediaStore(
                    activity, file, displayName, mime, kind, relativePath, expectedSha
                )
            } else {
                restoreViaPublicDir(
                    activity, file, displayName, kind, relativePath, expectedSha
                )
            }
        } catch (e: Exception) {
            false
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
    ): Boolean {
        val resolver = activity.contentResolver
        val collection = when (kind) {
            VaultLogic.RestoreKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            VaultLogic.RestoreKind.OTHER -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        fun insertWith(path: String): Uri? {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return try {
                resolver.insert(collection, values)
            } catch (e: Exception) {
                null
            }
        }
        // Original folder first; if MediaStore refuses it (e.g. a path
        // that is not allowed for this collection), fall back to the
        // default NSPlayer folder.
        val uri = insertWith(relativePath)
            ?: insertWith(VaultLogic.defaultRelativePath(kind))
            ?: return false
        val copied = try {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { it.copyTo(output) }
            }
            true
        } catch (e: Exception) {
            false
        }
        if (!copied || !verifyRestored(activity, uri, file.length(), expectedSha)) {
            try { resolver.delete(uri, null, null) } catch (e: Exception) { }
            return false
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        resolver.update(uri, values, null, null)
        return true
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
    ): Boolean {
        val base = Environment.getExternalStorageDirectory()
        var dir = File(base, relativePath)
        if (!dir.mkdirs() && !dir.isDirectory) {
            dir = File(base, VaultLogic.defaultRelativePath(kind))
            if (!dir.mkdirs() && !dir.isDirectory) return false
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
            return false
        }
        MediaScannerConnection.scanFile(
            activity, arrayOf(dest.absolutePath), null, null
        )
        return true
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
        val mediaUris = uris.mapNotNull { VaultMover.mediaStoreUriFor(it) }
        val docUris = uris.filter { VaultMover.mediaStoreUriFor(it) == null }
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaUris.isNotEmpty() -> {
                consentBatch = uris.filter { VaultMover.mediaStoreUriFor(it) != null }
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
        val mediaUri = VaultMover.mediaStoreUriFor(uri)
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

    private fun finishDelete() {
        val allDeleted = pending.all { it.first in deletedSources }
        val anyDeleted = pending.any { it.first in deletedSources }
        // Roll back only copies whose original still exists — deleting a
        // copy whose original is already gone would lose the file.
        pending.filter { it.first !in deletedSources }
            .forEach { VaultLogic.deleteVaultFile(it.second) }
        val result = VaultLogic.decideAfterDelete(
            VaultLogic.MoveChoice.MOVE,
            if (allDeleted) VaultLogic.DeleteOutcome.DELETED
            else VaultLogic.DeleteOutcome.FAILED
        )
        pending = emptyList()
        onBusy(false)
        when {
            result == VaultLogic.MoveResult.HIDDEN -> Toast.makeText(
                activity, R.string.vault_hidden_done, Toast.LENGTH_LONG
            ).show()
            anyDeleted -> Toast.makeText(
                activity, R.string.vault_partially_hidden, Toast.LENGTH_LONG
            ).show()
            else -> AlertDialog.Builder(activity)
                .setTitle(R.string.vault_not_hidden_title)
                .setMessage(R.string.vault_not_hidden_msg)
                .setPositiveButton(R.string.ok, null)
                .show()
        }
        onDone(result)
    }
}
