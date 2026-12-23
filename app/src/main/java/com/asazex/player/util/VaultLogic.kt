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

    /** All vault folders, name-sorted, with their hidden-file counts. */
    fun listFolders(vaultRoot: File): List<VaultFolder> {
        val dirs = vaultRoot.listFiles()?.filter { isFolderDir(it) } ?: return emptyList()
        return dirs.map { dir ->
            VaultFolder(
                name = folderDisplayName(dir),
                dir = dir,
                fileCount = dir.listFiles()?.count { it.isFile } ?: 0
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
        val files = folder.dir.listFiles()?.filter { it.isFile } ?: emptyList()
        if (!deleteFiles) {
            for (file in files) {
                if (moveFile(file, vaultRoot) == null) return false
            }
        } else {
            files.forEach { it.delete() }
        }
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
        if (file.renameTo(dest)) return dest
        // Cross-filesystem fallback (should not happen inside filesDir).
        return try {
            file.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            if (dest.length() == file.length()) {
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
}
