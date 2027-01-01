package com.asazex.player.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.asazex.player.util.PersonalizeLogic
import java.io.File
import java.io.FileOutputStream

/**
 * v4.7 নিজের মতো সাজানো storage. Picked pictures are copied into
 * app-private storage (filesDir/personalize), downsampled, so the
 * background and folder covers keep working even if the original
 * photo is later deleted or moved, and nothing is uploaded
 * anywhere. The accent colour itself lives in AppSettings so it
 * rides settings export/import and reset like other settings;
 * the picture files are local only and never exported or synced.
 */
class PersonalizeStore(context: Context) {

    private val app = context.applicationContext
    private val prefs =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val dir = File(app.filesDir, "personalize")
    private val coversDir = File(dir, "covers")

    // ----- Background photo -----

    fun backgroundFile(): File? =
        File(dir, PersonalizeLogic.BACKGROUND_FILE_NAME)
            .takeIf { it.isFile && it.length() > 0 }

    val hasBackground: Boolean get() = backgroundFile() != null

    /** Copy [uri] in as the home background. True on success. */
    fun saveBackground(uri: Uri): Boolean {
        val bitmap = decodeSampled(uri, PersonalizeLogic.BACKGROUND_MAX_SIDE)
            ?: return false
        dir.mkdirs()
        val target = File(dir, PersonalizeLogic.BACKGROUND_FILE_NAME)
        val ok = writeJpeg(bitmap, target)
        bitmap.recycle()
        return ok
    }

    fun clearBackground() {
        File(dir, PersonalizeLogic.BACKGROUND_FILE_NAME).delete()
    }

    // ----- Folder covers -----

    private fun coverMap(): Map<String, String> =
        PersonalizeLogic.decodeCoverMap(prefs.getString(KEY_COVERS, null))

    private fun saveCoverMap(map: Map<String, String>) {
        prefs.edit()
            .putString(KEY_COVERS, PersonalizeLogic.encodeCoverMap(map))
            .apply()
    }

    fun coverFile(folderKey: String): File? {
        val name = coverMap()[folderKey] ?: return null
        return File(coversDir, name).takeIf { it.isFile && it.length() > 0 }
    }

    fun hasCover(folderKey: String): Boolean = coverFile(folderKey) != null

    /** All covers that exist on disk, key -> file (for list binding). */
    fun allCoverFiles(): Map<String, File> =
        coverMap().mapNotNull { (key, name) ->
            File(coversDir, name).takeIf { it.isFile && it.length() > 0 }
                ?.let { key to it }
        }.toMap()

    /** Copy [uri] in as this folder's cover. True on success. */
    fun saveFolderCover(folderKey: String, uri: Uri): Boolean {
        val bitmap = decodeSampled(uri, PersonalizeLogic.COVER_MAX_SIDE)
            ?: return false
        coversDir.mkdirs()
        val target = File(coversDir, PersonalizeLogic.coverFileName(folderKey))
        val ok = writeJpeg(bitmap, target)
        bitmap.recycle()
        if (ok) saveCoverMap(PersonalizeLogic.withCover(coverMap(), folderKey))
        return ok
    }

    fun removeFolderCover(folderKey: String) {
        val name = coverMap()[folderKey]
        if (name != null) File(coversDir, name).delete()
        saveCoverMap(PersonalizeLogic.withoutCover(coverMap(), folderKey))
    }

    // ----- Image copying -----

    private fun writeJpeg(bitmap: Bitmap, target: File): Boolean {
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
                    return false
                }
            }
            if (target.exists()) target.delete()
            temp.renameTo(target)
        } catch (e: Exception) {
            temp.delete()
            false
        }
    }

    /**
     * Decode a picked photo sampled to [maxSide], EXIF rotation
     * applied, never full-size into memory.
     */
    private fun decodeSampled(uri: Uri, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            app.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSide ||
                bounds.outHeight / (sample * 2) >= maxSide
            ) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
            }
            val decoded = app.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return null
            val rotated = applyExifRotation(uri, decoded)
            scaleDown(rotated, maxSide)
        } catch (e: Exception) {
            null
        }
    }

    private fun applyExifRotation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            val result = Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
            )
            if (result !== bitmap) bitmap.recycle()
            result
        } catch (e: Exception) {
            bitmap
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    companion object {
        private const val PREFS = "personalize"
        private const val KEY_COVERS = "folder_covers"
    }
}
