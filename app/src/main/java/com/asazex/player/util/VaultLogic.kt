package com.asazex.player.util

import java.io.File

/**
 * Pure (Android-free) Privacy Vault logic so it can be unit-tested on the JVM:
 *  - the entry flow (first time = Gmail + password twice, after that =
 *    password only), and
 *  - vault folders (create / rename / move / delete) stored as physical
 *    sub-directories of the vault root.
 *
 * Storage layout (migration-safe): hidden files that already exist sit
 * directly in the vault root (filesDir/vault) and keep working untouched.
 * A vault folder is a sub-directory named "folder_<display name>"; the
 * prefix keeps folder directories from ever colliding with hidden files.
 */
object VaultLogic {

    // ----- Entry flow -----

    enum class AuthMode { REGISTER, LOGIN_PASSWORD_ONLY }

    /** First time (no account yet) register; afterwards password only. */
    fun authMode(hasAccount: Boolean): AuthMode =
        if (hasAccount) AuthMode.LOGIN_PASSWORD_ONLY else AuthMode.REGISTER

    /** "asazex10@gmail.com" -> "a***@gmail.com" (account hint on lock screen). */
    fun maskedEmail(email: String?): String {
        val e = email?.trim().orEmpty()
        val at = e.indexOf('@')
        if (at <= 0) return ""
        return e.substring(0, 1) + "***" + e.substring(at)
    }

    enum class RegisterError { NONE, INVALID_EMAIL, SHORT_PASSWORD, MISMATCH }

    fun validateRegister(email: String, password: String, confirm: String): RegisterError {
        val e = email.trim()
        val at = e.indexOf('@')
        val validEmail = at > 0 && e.indexOf('.', at) > at + 1 &&
            e.none { it.isWhitespace() } && e.length <= 254
        return when {
            !validEmail -> RegisterError.INVALID_EMAIL
            password.length < 6 -> RegisterError.SHORT_PASSWORD
            password != confirm -> RegisterError.MISMATCH
            else -> RegisterError.NONE
        }
    }

    // ----- Folders -----

    const val FOLDER_PREFIX = "folder_"
    const val MAX_FOLDER_NAME = 40

    data class VaultFolder(val name: String, val dir: File, val fileCount: Int)

    /**
     * Clean a user-typed folder name, or null if it cannot be used.
     * Keeps Bengali/Unicode letters; strips path separators and control
     * characters so a folder can never escape the vault directory.
     */
    fun sanitizeFolderName(raw: String?): String? {
        val cleaned = raw.orEmpty()
            .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
        return cleaned.take(MAX_FOLDER_NAME).trim().ifEmpty { null }
    }

    fun folderDir(vaultRoot: File, name: String): File =
        File(vaultRoot, FOLDER_PREFIX + name)

    fun isFolderDir(dir: File): Boolean =
        dir.isDirectory && dir.name.startsWith(FOLDER_PREFIX)

    fun folderDisplayName(dir: File): String =
        dir.name.removePrefix(FOLDER_PREFIX)

    /**
     * Folder name+dir only, no file counting (v3.8 speed): callers
     * that list each folder's files anyway count from that one scan
     * instead of listing every folder twice per refresh.
     */
    fun listFolderDirs(vaultRoot: File): List<Pair<String, File>> =
        (vaultRoot.listFiles()?.filter { isFolderDir(it) } ?: emptyList())
            .map { folderDisplayName(it) to it }
            .sortedBy { it.first.lowercase() }

    /** All vault folders, name-sorted, with their hidden-file counts. */
    fun listFolders(vaultRoot: File): List<VaultFolder> {
        val dirs = vaultRoot.listFiles()?.filter { isFolderDir(it) } ?: return emptyList()
        return dirs.map { dir ->
            VaultFolder(
                name = folderDisplayName(dir),
                dir = dir,
                fileCount = vaultFiles(dir).size
            )
        }.sortedBy { it.name.lowercase() }
    }

    sealed class FolderResult {
        data class Ok(val folder: VaultFolder) : FolderResult()
        object InvalidName : FolderResult()
        object Duplicate : FolderResult()
        object Failed : FolderResult()
    }

    fun createFolder(vaultRoot: File, rawName: String?): FolderResult {
        val name = sanitizeFolderName(rawName) ?: return FolderResult.InvalidName
        if (listFolders(vaultRoot).any { it.name.equals(name, ignoreCase = true) }) {
            return FolderResult.Duplicate
        }
        val dir = folderDir(vaultRoot, name)
        if (!isInsideVault(vaultRoot, dir)) return FolderResult.InvalidName
        if (!dir.mkdirs() && !dir.isDirectory) return FolderResult.Failed
        return FolderResult.Ok(VaultFolder(name, dir, 0))
    }

    fun renameFolder(vaultRoot: File, folder: VaultFolder, rawName: String?): FolderResult {
        val name = sanitizeFolderName(rawName) ?: return FolderResult.InvalidName
        if (name.equals(folder.name, ignoreCase = true)) {
            return FolderResult.Ok(folder.copy(name = folder.name))
        }
        if (listFolders(vaultRoot).any {
                it.name.equals(name, ignoreCase = true) && it.dir != folder.dir
            }
        ) {
            return FolderResult.Duplicate
        }
        val dest = folderDir(vaultRoot, name)
        if (!isInsideVault(vaultRoot, dest)) return FolderResult.InvalidName
        if (!folder.dir.renameTo(dest)) return FolderResult.Failed
        return FolderResult.Ok(VaultFolder(name, dest, folder.fileCount))
    }

    /**
     * Delete a folder. If [deleteFiles] is false its files are first moved
     * back to the vault root (nothing is lost); if true they are deleted
     * with the folder. Returns true on success.
     */
    fun deleteFolder(vaultRoot: File, folder: VaultFolder, deleteFiles: Boolean): Boolean {
        if (!isInsideVault(vaultRoot, folder.dir) || !isFolderDir(folder.dir)) return false
        val files = vaultFiles(folder.dir)
        if (!deleteFiles) {
            for (file in files) {
                if (moveFile(file, vaultRoot) == null) return false
            }
        } else {
            files.forEach { deleteVaultFile(it) }
        }
        folder.dir.listFiles()?.forEach { it.delete() }
        return folder.dir.delete()
    }

    /**
     * Move [file] into [targetDir] (vault root or a folder dir), keeping its
     * name; on a name clash a " (2)", " (3)"… suffix is added. Returns the
     * new file, or null if the move failed. Same-directory move is a no-op.
     */
    fun moveFile(file: File, targetDir: File): File? {
        if (!file.isFile) return null
        targetDir.mkdirs()
        if (file.parentFile?.canonicalFile == targetDir.canonicalFile) return file
        var dest = File(targetDir, file.name)
        if (dest.exists()) {
            val base = file.name.substringBeforeLast('.', file.name)
            val ext = file.name.substringAfterLast('.', "")
            var n = 2
            while (dest.exists()) {
                dest = File(targetDir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
                n++
            }
        }
        if (file.renameTo(dest)) {
            val sidecar = sidecarFor(file)
            if (sidecar.isFile) sidecar.renameTo(sidecarFor(dest))
            return dest
        }
        // Cross-filesystem fallback (should not happen inside filesDir).
        return try {
            file.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            if (dest.length() == file.length()) {
                val sidecar = sidecarFor(file)
                if (sidecar.isFile) {
                    sidecar.copyTo(sidecarFor(dest), overwrite = true)
                    sidecar.delete()
                }
                file.delete()
                dest
            } else {
                dest.delete()
                null
            }
        } catch (e: Exception) {
            dest.delete()
            null
        }
    }

    /** Path-traversal guard: [dir] must be a direct child of the vault root. */
    fun isInsideVault(vaultRoot: File, dir: File): Boolean = try {
        dir.canonicalFile.parentFile == vaultRoot.canonicalFile
    } catch (e: Exception) {
        false
    }

// ----- True move into vault (v3.0) -----
    // A hidden file must disappear from every other gallery/player: the
    // vault copy is verified (size + SHA-256), then the original is
    // deleted from MediaStore. If deletion is declined or fails, the
    // vault copy is rolled back so nothing looks hidden while the
    // original is still visible — unless the user explicitly chose to
    // keep the original (copy), knowing it stays visible.

    enum class MoveChoice { MOVE, COPY_KEEP_ORIGINAL, CANCEL }

    enum class DeleteOutcome { DELETED, DECLINED, FAILED, NOT_NEEDED_COPY }

    enum class MoveResult { HIDDEN, KEPT_COPY_VISIBLE, ROLLED_BACK_NOT_HIDDEN }

    fun decideAfterDelete(choice: MoveChoice, outcome: DeleteOutcome): MoveResult =
        when {
            choice == MoveChoice.COPY_KEEP_ORIGINAL -> MoveResult.KEPT_COPY_VISIBLE
            outcome == DeleteOutcome.DELETED -> MoveResult.HIDDEN
            else -> MoveResult.ROLLED_BACK_NOT_HIDDEN
        }

    /** Copy is trusted only when size and checksum both match the source. */
    fun verifyCopy(
        expectedSize: Long,
        actualSize: Long,
        expectedSha256: String?,
        actualSha256: String?
    ): Boolean {
        if (actualSize <= 0) return false
        if (expectedSize > 0 && expectedSize != actualSize) return false
        if (!expectedSha256.isNullOrEmpty() && !actualSha256.isNullOrEmpty() &&
            !expectedSha256.equals(actualSha256, ignoreCase = true)
        ) return false
        return true
    }

    fun sha256Hex(file: File): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }

    // ----- Vault metadata sidecars -----
    // Each hidden file may have "<file>.nsmeta" beside it holding the
    // original display name / mime / relative path / size / checksum so
    // Restore can put it back faithfully. Sidecars are never listed as
    // vault files and travel with their file on move/delete.

    const val SIDECAR_SUFFIX = ".nsmeta"

    fun isSidecarName(name: String): Boolean =
        name.lowercase().endsWith(SIDECAR_SUFFIX)

    fun sidecarFor(file: File): File = File(file.parentFile, file.name + SIDECAR_SUFFIX)

    /** Real hidden files in a vault directory (sidecars excluded). */
    fun vaultFiles(dir: File): List<File> =
        dir.listFiles()?.filter { it.isFile && !isSidecarName(it.name) } ?: emptyList()

    data class VaultMeta(
        val displayName: String,
        val mimeType: String,
        val relativePath: String,
        val sizeBytes: Long,
        val sha256: String,
        // v3.6: where the original lived, so a copy-hidden file whose
        // original is still outside can be found and cleaned up.
        val originalUri: String = "",
        val originalPath: String = ""
    )

    fun encodeMeta(meta: VaultMeta): String {
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
        return listOf(
            "name=" + enc(meta.displayName),
            "mime=" + enc(meta.mimeType),
            "path=" + enc(meta.relativePath),
            "size=" + meta.sizeBytes,
            "sha256=" + enc(meta.sha256),
            "ouri=" + enc(meta.originalUri),
            "opath=" + enc(meta.originalPath)
        ).joinToString("\n")
    }

    fun decodeMeta(text: String?): VaultMeta? {
        if (text.isNullOrBlank()) return null
        val map = mutableMapOf<String, String>()
        for (line in text.lines()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val value = try {
                java.net.URLDecoder.decode(line.substring(eq + 1), "UTF-8")
            } catch (e: Exception) {
                line.substring(eq + 1)
            }
            map[line.substring(0, eq).trim()] = value
        }
        val name = map["name"].orEmpty()
        if (name.isEmpty()) return null
        return VaultMeta(
            displayName = name,
            mimeType = map["mime"].orEmpty(),
            relativePath = map["path"].orEmpty(),
            sizeBytes = map["size"]?.toLongOrNull() ?: 0L,
            sha256 = map["sha256"].orEmpty(),
            originalUri = map["ouri"].orEmpty(),
            originalPath = map["opath"].orEmpty()
        )
    }

    fun writeMeta(file: File, meta: VaultMeta): Boolean = try {
        sidecarFor(file).writeText(encodeMeta(meta))
        true
    } catch (e: Exception) {
        false
    }

    fun readMeta(file: File): VaultMeta? = try {
        val sidecar = sidecarFor(file)
        if (sidecar.isFile) decodeMeta(sidecar.readText()) else null
    } catch (e: Exception) {
        null
    }

    /** Delete a hidden file together with its sidecar. */
    fun deleteVaultFile(file: File): Boolean {
        sidecarFor(file).delete()
        return file.delete() || !file.exists()
    }

    // ----- Restore destination -----

    enum class RestoreKind { VIDEO, IMAGE, AUDIO, OTHER }

    fun restoreKind(mimeType: String?, displayName: String): RestoreKind {
        val mime = mimeType.orEmpty().lowercase()
        val ext = displayName.substringAfterLast('.', "").lowercase()
        return when {
            mime.startsWith("video/") || ext in
                setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv") ->
                RestoreKind.VIDEO
            mime.startsWith("image/") || ext in
                setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif") ->
                RestoreKind.IMAGE
            mime.startsWith("audio/") || ext in
                setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus") ->
                RestoreKind.AUDIO
            else -> RestoreKind.OTHER
        }
    }

    fun defaultRelativePath(kind: RestoreKind): String = when (kind) {
        RestoreKind.VIDEO -> "Movies/NSPlayer"
        RestoreKind.IMAGE -> "Pictures/NSPlayer"
        RestoreKind.AUDIO -> "Music/NSPlayer"
        RestoreKind.OTHER -> "Download/NSPlayer"
    }

    /**
     * Accept an original relative path only if it is a plain relative
     * folder path (no absolute path, no ".." escape); otherwise null so
     * the caller falls back to the default NSPlayer folder.
     */
    fun sanitizeRelativePath(raw: String?): String? {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.startsWith("/") || trimmed.contains('\\')) return null
        val path = trimmed.trim('/')
        if (path.isEmpty()) return null
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }


    // ----- v3.6 true-move verification + outside cleanup -----

    enum class OriginalState { GONE, STILL_EXISTS, UNKNOWN }

    /**
     * Decide whether the original is really gone after a delete.
     * [mediaRowFound] = MediaStore still has the row (null = could not
     * query), [fileExists] = the file is still on disk (null = unknown
     * path). Either one saying "still there" wins: never claim hidden
     * while any evidence says the original is visible outside.
     */
    fun decideOriginalState(mediaRowFound: Boolean?, fileExists: Boolean?): OriginalState =
        when {
            mediaRowFound == true || fileExists == true -> OriginalState.STILL_EXISTS
            mediaRowFound == false || fileExists == false -> OriginalState.GONE
            else -> OriginalState.UNKNOWN
        }

    /** A vault file needs outside cleanup when its original still exists. */
    fun needsOutsideCleanup(meta: VaultMeta?, originalState: OriginalState): Boolean =
        meta != null && originalState == OriginalState.STILL_EXISTS

    /** Retry the delete at most twice, then roll back honestly. */
    fun shouldRetryDelete(attemptsSoFar: Int): Boolean = attemptsSoFar < 2

    // ----- v3.6 Privacy sections / sort (home parity) -----

    enum class VaultSection { ALL, VIDEOS, PHOTOS, MUSIC, FILES }

    fun sectionOf(kind: RestoreKind): VaultSection = when (kind) {
        RestoreKind.VIDEO -> VaultSection.VIDEOS
        RestoreKind.IMAGE -> VaultSection.PHOTOS
        RestoreKind.AUDIO -> VaultSection.MUSIC
        RestoreKind.OTHER -> VaultSection.FILES
    }

    fun inSection(section: VaultSection, kind: RestoreKind): Boolean =
        section == VaultSection.ALL || sectionOf(kind) == section

    enum class VaultSort { NAME, DATE_NEW, DATE_OLD, SIZE_BIG, SIZE_SMALL }

    data class SortKey(val name: String, val modifiedMs: Long, val sizeBytes: Long)

    fun sortComparator(sort: VaultSort): Comparator<SortKey> = when (sort) {
        VaultSort.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        VaultSort.DATE_NEW -> compareByDescending { it.modifiedMs }
        VaultSort.DATE_OLD -> compareBy { it.modifiedMs }
        VaultSort.SIZE_BIG -> compareByDescending { it.sizeBytes }
        VaultSort.SIZE_SMALL -> compareBy { it.sizeBytes }
    }

    /** Watched-store key for a vault video (NEW label / folder badge). */
    fun vaultWatchedKey(filePath: String): String = "vault:$filePath"

    /** Folder red badge = unseen videos in the folder, 0 = no badge. */
    fun unseenBadgeCount(videoPaths: List<String>, watchedKeys: Set<String>): Int =
        videoPaths.count { vaultWatchedKey(it) !in watchedKeys }

    /** Resolution quality label for a video height (240p … 4K). */
    fun qualityLabel(width: Int, height: Int): String {
        val h = minOf(width, height).takeIf { it > 0 } ?: maxOf(width, height)
        return when {
            h <= 0 -> ""
            h <= 240 -> "240p"
            h <= 360 -> "360p"
            h <= 480 -> "480p"
            h <= 720 -> "720p"
            h <= 1080 -> "1080p"
            h <= 1440 -> "2K"
            else -> "4K"
        }
    }

    // ----- v3.7 orphan rows + restore outcome -----

    /**
     * A MediaStore row whose file is already deleted (blank thumbnail,
     * will not play). Happens when the file was deleted through a
     * document provider but the media row was left behind. The row
     * itself must be removed, or the entry keeps showing outside
     * Privacy even though the file is hidden.
     */
    fun isOrphanRow(mediaRowFound: Boolean?, fileExists: Boolean?): Boolean =
        mediaRowFound == true && fileExists == false

    /**
     * Should a listed row be hidden from our own lists as a broken
     * leftover? Only when confident: zero/negative size, or the file
     * is missing while its parent folder still exists (so an
     * unmounted SD card does not hide real videos).
     */
    fun isBrokenListRow(
        sizeBytes: Long,
        dataPath: String?,
        fileExists: Boolean?,
        parentExists: Boolean?
    ): Boolean = when {
        sizeBytes <= 0L -> true
        dataPath.isNullOrBlank() -> false
        fileExists == false && parentExists == true -> true
        else -> false
    }

    enum class RestoreFailure {
        NONE, INSERT_REFUSED, WRITE_FAILED, VERIFY_FAILED,
        STILL_PENDING, NOT_VISIBLE, EXCEPTION
    }

    data class RestoreOutcome(
        val success: Boolean,
        val failure: RestoreFailure = RestoreFailure.NONE,
        val restoredName: String = "",
        val restoredPath: String = ""
    )

    /** Bengali reason shown when Restore fails; vault copy is kept. */
    fun restoreFailureMessageBn(failure: RestoreFailure): String = when (failure) {
        RestoreFailure.NONE -> ""
        RestoreFailure.INSERT_REFUSED ->
            "গ্যালারিতে জায়গা তৈরি করা যায়নি। ফোনে জায়গা (storage) আছে কিনা দেখে আবার চেষ্টা করুন। ফাইলটা Privacy-তেই আছে।"
        RestoreFailure.WRITE_FAILED ->
            "ফাইলটা বাইরে লেখা যায়নি। আবার চেষ্টা করুন। ফাইলটা Privacy-তেই আছে, হারায়নি।"
        RestoreFailure.VERIFY_FAILED ->
            "বাইরে বের করা ফাইলটা ঠিকমতো মেলেনি, তাই বাতিল করা হয়েছে। ফাইলটা Privacy-তেই আছে।"
        RestoreFailure.STILL_PENDING ->
            "ফাইলটা বাইরে গেছে কিন্তু গ্যালারিতে দেখানোর অনুমতি শেষ হয়নি। আবার চেষ্টা করুন। ফাইলটা Privacy-তেও আছে।"
        RestoreFailure.NOT_VISIBLE ->
            "ফাইলটা বাইরে বের হলেও গ্যালারিতে দেখা যাচ্ছে না। আবার চেষ্টা করুন। ফাইলটা Privacy-তেও আছে।"
        RestoreFailure.EXCEPTION ->
            "Restore করতে সমস্যা হয়েছে। আবার চেষ্টা করুন। ফাইলটা Privacy-তেই আছে, হারায়নি।"
    }
}
