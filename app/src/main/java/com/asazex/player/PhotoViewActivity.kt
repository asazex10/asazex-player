package com.asazex.player

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.data.PhotoRepository
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.databinding.ActivityPhotoBinding
import com.asazex.player.model.PhotoItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.PhotoLogic
import com.asazex.player.util.ZoomEngine
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Full-screen photo viewer (v2.6).
 *
 * Two modes:
 *  - Gallery mode: bucket id + sort + search query + start photo id are
 *    passed in; the same list the grid showed is rebuilt from MediaStore
 *    on a background thread. Swipe left/right moves between photos,
 *    pinch zooms (ZoomEngine, same math as the video player), double-tap
 *    toggles zoom, single tap shows/hides the bars.
 *  - Vault mode (legacy EXTRA_PATH): one hidden file, tap closes.
 */
class PhotoViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPhotoBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val zoomEngine = ZoomEngine()

    private var photos: List<PhotoItem> = emptyList()
    private var index: Int = 0
    private var barsVisible: Boolean = true
    private var vaultMode: Boolean = false
    private var loadToken: Int = 0

    private val trashLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                photosChanged = true
                Toast.makeText(this, R.string.photo_deleted, Toast.LENGTH_SHORT).show()
                removeCurrentPhoto()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.photoBack.setOnClickListener { finish() }
        binding.photoShare.setOnClickListener { currentPhoto()?.let { sharePhoto(it) } }
        binding.photoMore.setOnClickListener { showMoreMenu(it) }

        val path = intent.getStringExtra(EXTRA_PATH)
        if (!path.isNullOrEmpty()) {
            vaultMode = true
            showVaultPhoto(path)
            return
        }

        setupTouch()
        val bucketId = intent.getLongExtra(
            EXTRA_BUCKET_ID, PhotoLogic.ALL_PHOTOS_BUCKET_ID
        )
        val sort = PhotoLogic.Sort.values()
            .getOrElse(intent.getIntExtra(EXTRA_SORT, 0)) { PhotoLogic.Sort.DATE }
        val query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        val startId = intent.getLongExtra(EXTRA_START_ID, -1L)
        binding.photoProgress.visibility = View.VISIBLE
        executor.execute {
            val all = try {
                PhotoRepository.queryAllPhotos(contentResolver)
            } catch (e: Exception) {
                emptyList()
            }
            val inBucket = if (bucketId == PhotoLogic.ALL_PHOTOS_BUCKET_ID) {
                all
            } else {
                all.filter { it.bucketId == bucketId }
            }
            val byId = inBucket.associateBy { it.id }
            val sorted = PhotoLogic.sortPhotos(inBucket.map { it.meta }, sort)
                .mapNotNull { byId[it.id] }
            val filtered = if (query.isBlank()) sorted
            else sorted.filter { it.title.contains(query, ignoreCase = true) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.photoProgress.visibility = View.GONE
                photos = filtered
                if (photos.isEmpty()) {
                    finish()
                    return@runOnUiThread
                }
                index = photos.indexOfFirst { it.id == startId }.coerceAtLeast(0)
                showPhoto(index)
            }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun currentPhoto(): PhotoItem? = photos.getOrNull(index)

    // ----- Vault mode (unchanged behaviour) -----

    private fun showVaultPhoto(path: String) {
        val file = File(path)
        if (!file.exists()) {
            finish()
            return
        }
        binding.photoShare.visibility = View.GONE
        binding.photoMore.visibility = View.GONE
        binding.photoTitle.text = file.name
        binding.photoInfo.text = FormatUtils.fileSize(file.length())
        binding.photoCounter.visibility = View.GONE
        executor.execute {
            val bitmap = decodeSampledFile(file)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bitmap != null) {
                    binding.photoView.setImageBitmap(bitmap)
                } else {
                    showError()
                }
            }
        }
        binding.photoView.setOnClickListener { finish() }
    }

    // ----- Gallery mode display -----

    private fun showPhoto(newIndex: Int) {
        if (photos.isEmpty()) {
            finish()
            return
        }
        index = newIndex.coerceIn(0, photos.lastIndex)
        val photo = photos[index]
        zoomEngine.reset()
        applyZoom()
        binding.photoTitle.text = photo.title
        binding.photoInfo.text = photo.infoText +
            if (photo.bucketName.isNotEmpty()) "  \u2022  ${photo.bucketName}" else ""
        binding.photoCounter.text =
            getString(R.string.photo_counter, index + 1, photos.size)
        binding.photoError.visibility = View.GONE
        binding.photoProgress.visibility = View.VISIBLE
        val token = ++loadToken
        executor.execute {
            // GIF: animated drawable on Android 9+; static frame otherwise.
            if (photo.isGif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val drawable = try {
                    val source = ImageDecoder.createSource(contentResolver, photo.uri)
                    ImageDecoder.decodeDrawable(source)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    if (isDestroyed || token != loadToken) return@runOnUiThread
                    binding.photoProgress.visibility = View.GONE
                    if (drawable != null) {
                        binding.photoView.setImageDrawable(drawable)
                        (drawable as? AnimatedImageDrawable)?.start()
                    } else {
                        showError()
                    }
                }
                return@execute
            }
            val bitmap = decodeSampled(photo)
            runOnUiThread {
                if (isDestroyed || token != loadToken) return@runOnUiThread
                binding.photoProgress.visibility = View.GONE
                if (bitmap != null) {
                    binding.photoView.setImageBitmap(bitmap)
                } else {
                    // HEIC/RAW/etc. the phone cannot decode.
                    binding.photoView.setImageDrawable(null)
                    showError()
                }
            }
        }
    }

    private fun showError() {
        binding.photoError.text = getString(R.string.photo_cannot_show)
        binding.photoError.visibility = View.VISIBLE
    }

    /** Bounded decode: long side near 2048px, EXIF rotation applied. */
    private fun decodeSampled(photo: PhotoItem): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(photo.uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = PhotoLogic.sampleSize(
                    bounds.outWidth, bounds.outHeight, MAX_DECODE_DIM
                )
            }
            val bitmap = contentResolver.openInputStream(photo.uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return null
            rotateByExif(bitmap) {
                contentResolver.openInputStream(photo.uri)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeSampledFile(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val options = BitmapFactory.Options().apply {
                inSampleSize = PhotoLogic.sampleSize(
                    bounds.outWidth, bounds.outHeight, MAX_DECODE_DIM
                )
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
                ?: return null
            rotateByExif(bitmap) { file.inputStream() }
        } catch (e: Exception) {
            null
        }
    }

    private fun rotateByExif(
        bitmap: Bitmap,
        openStream: () -> java.io.InputStream?
    ): Bitmap {
        val orientation = try {
            openStream()?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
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
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (e: Exception) {
            bitmap
        }
    }

    // ----- Touch: swipe / pinch / double-tap / tap -----

    private fun setupTouch() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val view = binding.photoView
                    zoomEngine.pinch(
                        detector.focusX, detector.focusY, detector.scaleFactor,
                        view.width.toFloat(), view.height.toFloat()
                    )
                    applyZoom()
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    if (zoomEngine.snapToFitIfClose()) applyZoom()
                }
            }
        )
        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    toggleBars()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val view = binding.photoView
                    if (zoomEngine.isZoomed) {
                        zoomEngine.reset()
                    } else {
                        zoomEngine.pinch(
                            e.x, e.y, 2.5f,
                            view.width.toFloat(), view.height.toFloat()
                        )
                    }
                    applyZoom()
                    return true
                }
            }
        )
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var swiping = false
        binding.photoView.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    swiping = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1) {
                        if (zoomEngine.isZoomed) {
                            zoomEngine.pan(
                                event.x - lastX, event.y - lastY,
                                view.width.toFloat(), view.height.toFloat()
                            )
                            applyZoom()
                        } else if (abs(event.x - downX) > SWIPE_MIN_PX &&
                            abs(event.x - downX) > abs(event.y - downY)
                        ) {
                            swiping = true
                        }
                    }
                    lastX = event.x
                    lastY = event.y
                }
                MotionEvent.ACTION_UP -> {
                    if (swiping && !zoomEngine.isZoomed && photos.size > 1) {
                        val dx = event.x - downX
                        if (abs(dx) > SWIPE_THRESHOLD_PX) {
                            // Swipe left = next, swipe right = previous.
                            val next = PhotoLogic.steppedIndex(
                                index, if (dx < 0) 1 else -1, photos.size
                            )
                            if (next >= 0) showPhoto(next)
                        }
                    }
                    swiping = false
                }
                MotionEvent.ACTION_CANCEL -> swiping = false
            }
            true
        }
    }

    private fun applyZoom() {
        val view = binding.photoView
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = zoomEngine.scale
        view.scaleY = zoomEngine.scale
        view.translationX = zoomEngine.translationX
        view.translationY = zoomEngine.translationY
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        val visibility = if (barsVisible) View.VISIBLE else View.GONE
        binding.photoTopBar.visibility = visibility
        binding.photoBottomBar.visibility = visibility
    }

    // ----- Actions -----

    private fun showMoreMenu(anchor: View) {
        val photo = currentPhoto() ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, MENU_LOCK, 0, R.string.menu_lock_private)
        popup.menu.add(0, MENU_WALLPAPER, 1, R.string.photo_wallpaper)
        popup.menu.add(0, MENU_PROPERTIES, 2, R.string.menu_properties)
        popup.menu.add(0, MENU_DELETE, 3, R.string.menu_delete)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_LOCK -> lockInPrivateFolder(photo)
                MENU_WALLPAPER -> setWallpaper(photo)
                MENU_PROPERTIES -> showProperties(photo)
                MENU_DELETE -> confirmDelete(photo)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun sharePhoto(photo: PhotoItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (photo.mimeType.isNotEmpty()) photo.mimeType else "image/*"
            putExtra(Intent.EXTRA_STREAM, photo.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun lockInPrivateFolder(photo: PhotoItem) {
        if (!VaultAccountStore(this).hasAccount) {
            Toast.makeText(this, R.string.photo_lock_no_account, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, VaultActivity::class.java))
            return
        }
        executor.execute {
            var ok = false
            try {
                val vaultDir = File(filesDir, "vault").apply { mkdirs() }
                val safe = photo.title.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dest = File(vaultDir, "${System.currentTimeMillis()}_$safe")
                contentResolver.openInputStream(photo.uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                ok = dest.length() > 0
                if (!ok) dest.delete()
            } catch (e: Exception) {
                ok = false
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (ok) {
                    Toast.makeText(this, R.string.photo_lock_done, Toast.LENGTH_SHORT).show()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.vault_remove_originals_title)
                        .setMessage(R.string.vault_remove_originals_msg)
                        .setPositiveButton(R.string.vault_remove) { _, _ ->
                            trashPhoto(photo)
                        }
                        .setNegativeButton(R.string.vault_keep, null)
                        .show()
                } else {
                    Toast.makeText(this, R.string.vault_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setWallpaper(photo: PhotoItem) {
        executor.execute {
            val ok = try {
                val bitmap = decodeSampled(photo)
                if (bitmap == null) {
                    false
                } else {
                    WallpaperManager.getInstance(this).setBitmap(bitmap)
                    true
                }
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(
                    this,
                    if (ok) R.string.photo_wallpaper_done
                    else R.string.photo_wallpaper_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showProperties(photo: PhotoItem) {
        val text = buildString {
            append(photo.title)
            append("\nFolder: ").append(photo.bucketName)
            append("\nSize: ").append(FormatUtils.fileSize(photo.sizeBytes))
            if (photo.width > 0 && photo.height > 0) {
                append("\nResolution: ").append(photo.width)
                    .append("\u00d7").append(photo.height)
            }
            val date = FormatUtils.date(photo.dateModifiedSec)
            if (date.isNotEmpty()) append("\nDate: ").append(date)
            if (photo.mimeType.isNotEmpty()) append("\nType: ").append(photo.mimeType)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.properties_title)
            .setMessage(text)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun confirmDelete(photo: PhotoItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_photo_title)
            .setMessage(getString(R.string.delete_photo_msg, photo.title))
            .setPositiveButton(R.string.menu_delete) { _, _ -> trashPhoto(photo) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun trashPhoto(photo: PhotoItem) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent =
                    MediaStore.createTrashRequest(contentResolver, listOf(photo.uri), true)
                trashLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } else {
                executor.execute {
                    val deleted = try {
                        contentResolver.delete(photo.uri, null, null)
                    } catch (e: Exception) {
                        0
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (deleted > 0) {
                            photosChanged = true
                            Toast.makeText(
                                this, R.string.photo_deleted, Toast.LENGTH_SHORT
                            ).show()
                            removeCurrentPhoto()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, R.string.vault_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun removeCurrentPhoto() {
        if (photos.isEmpty()) {
            finish()
            return
        }
        photos = photos.toMutableList().apply { removeAt(index) }
        if (photos.isEmpty()) {
            finish()
        } else {
            showPhoto(index.coerceAtMost(photos.lastIndex))
        }
    }

    companion object {
        const val EXTRA_PATH = "extra_photo_path"
        const val EXTRA_BUCKET_ID = "extra_photo_bucket_id"
        const val EXTRA_SORT = "extra_photo_sort"
        const val EXTRA_QUERY = "extra_photo_query"
        const val EXTRA_START_ID = "extra_photo_start_id"

        /** Set when the viewer deleted a photo; MainActivity reloads. */
        @Volatile
        var photosChanged: Boolean = false

        private const val MAX_DECODE_DIM = 2048
        private const val SWIPE_MIN_PX = 40f
        private const val SWIPE_THRESHOLD_PX = 90f
        private const val MENU_LOCK = 1
        private const val MENU_WALLPAPER = 2
        private const val MENU_PROPERTIES = 3
        private const val MENU_DELETE = 4
    }
}
