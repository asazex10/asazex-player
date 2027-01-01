package com.asazex.player

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PlaylistStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.model.VideoItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.SettingsLogic
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Profile page: one dark grid card + row cards, NS. Player's
 * own design (v3.2 matched to the reference screenshots).
 * Real actions where the phone allows them; Local Network / Cloud
 * Drive honestly say they are not available yet (Bengali).
 *
 * NOTE for integration: needs a manifest entry
 *   <activity android:name=".ProfileActivity" android:exported="false" />
 * Network Stream launches PlayerActivity with extra "stream_url"
 * (and "stream_title"); the player side reads those.
 */
class ProfileActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var settings: AppSettings

    private val mediaPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { grants ->
            if (grants.values.any { it }) {
                scanWhatsappStatuses()
            } else {
                Toast.makeText(
                    this,
                    "অনুমতি না দিলে WhatsApp Status দেখা যাবে না।",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        settings = AppSettings(this)
        applyThemeBackground()
        findViewById<View>(R.id.profileBack).setOnClickListener { finish() }

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
        findViewById<TextView>(R.id.profileVersion).text =
            "NS. Player v" + (versionName ?: "")
        updateThemeValue()

        findViewById<View>(R.id.cardFileTransfer).setOnClickListener {
            shareApp()
        }
        findViewById<View>(R.id.cardPrivateFolder).setOnClickListener {
            startActivity(Intent(this, VaultActivity::class.java))
        }
        findViewById<View>(R.id.cardPlaylists).setOnClickListener {
            showPlaylists()
        }
        findViewById<View>(R.id.cardNetworkStream).setOnClickListener {
            showNetworkStreamDialog()
        }
        findViewById<View>(R.id.cardLocalNetwork).setOnClickListener {
            notAvailable(
                "Local Network",
                "একই Wi-Fi-তে থাকা অন্য ফোন/কম্পিউটারের ভিডিও দেখার " +
                    "সুবিধাটা এখনো NS. Player-এ আসেনি। পরে যোগ করা হবে।"
            )
        }
        findViewById<View>(R.id.cardMediaManager).setOnClickListener {
            showMediaManager()
        }
        findViewById<View>(R.id.cardCloudDrive).setOnClickListener {
            notAvailable(
                "Cloud Drive",
                "Google Drive-এর মতো ক্লাউড থেকে ভিডিও চালানোর সুবিধাটা " +
                    "এখনো NS. Player-এ আসেনি। পরে যোগ করা হবে।"
            )
        }
        findViewById<View>(R.id.rowWhatsappSaver).setOnClickListener {
            openWhatsappSaver()
        }
        findViewById<View>(R.id.rowAppTheme).setOnClickListener {
            showThemeChooser()
        }
        findViewById<View>(R.id.rowSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.rowLegal).setOnClickListener { showLegal() }
        findViewById<View>(R.id.rowHelp).setOnClickListener { showHelp() }
    }

    override fun onResume() {
        super.onResume()
        settings = AppSettings(this)
        applyThemeBackground()
        updateThemeValue()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun applyThemeBackground() {
        val root = findViewById<View>(R.id.profileRoot)
        when (settings.theme) {
            SettingsLogic.THEME_BLACK -> root.setBackgroundColor(Color.BLACK)
            SettingsLogic.THEME_BLUE ->
                root.setBackgroundColor(Color.parseColor("#0A1F44"))
            else -> root.setBackgroundResource(R.drawable.bg_profile_gradient)
        }
    }

    private fun themeLabel(theme: String): String = when (theme) {
        SettingsLogic.THEME_BLACK -> "Black"
        SettingsLogic.THEME_BLUE -> "Blue"
        else -> "Dark navy"
    }

    private fun updateThemeValue() {
        findViewById<TextView>(R.id.themeValue).text = themeLabel(settings.theme)
    }

    private fun shareApp() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_text))
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun notAvailable(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    // ----- Video Playlists (PlaylistStore, plays through PlayerActivity) -----

    private fun showPlaylists() {
        val playlists = PlaylistStore(this).playlists()
        if (playlists.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.menu_playlists)
                .setMessage(R.string.playlist_empty)
                .setPositiveButton(R.string.ok, null)
                .show()
            return
        }
        val labels = playlists.map {
            getString(R.string.playlist_count, it.name, it.videoIds.size)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_playlists)
            .setItems(labels.toTypedArray()) { _, which ->
                playPlaylist(playlists[which].videoIds)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun playPlaylist(videoIds: List<Long>) {
        executor.execute {
            val videos = try {
                val byId = VideoRepository.queryAllVideos(contentResolver)
                    .associateBy { it.id }
                videoIds.mapNotNull { byId[it] }
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (videos.isEmpty()) {
                    Toast.makeText(
                        this, R.string.no_videos, Toast.LENGTH_SHORT
                    ).show()
                } else {
                    openPlayer(videos, 0)
                }
            }
        }
    }

    private fun openPlayer(videos: List<VideoItem>, index: Int) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(
                PlayerActivity.EXTRA_VIDEO_IDS,
                videos.map { it.id }.toLongArray()
            )
            putExtra(
                PlayerActivity.EXTRA_URIS,
                videos.map { it.uri.toString() }.toTypedArray()
            )
            putExtra(
                PlayerActivity.EXTRA_TITLES,
                videos.map { it.title }.toTypedArray()
            )
            putExtra(
                PlayerActivity.EXTRA_PATHS,
                videos.map { it.relativePath }.toTypedArray()
            )
            putExtra(PlayerActivity.EXTRA_INDEX, index)
            putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_VIDEO)
        }
        startActivity(intent)
    }

    // ----- Network Stream -----

    private fun showNetworkStreamDialog() {
        val input = EditText(this).apply {
            hint = "https://… / rtsp://…"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Network Stream")
            .setMessage("ভিডিওর লিংক (URL) বসাও, তারপর Play চাপো।")
            .setView(input)
            .setPositiveButton("Play") { _, _ ->
                val url = input.text.toString().trim()
                val lower = url.lowercase()
                if (lower.startsWith("http://") ||
                    lower.startsWith("https://") ||
                    lower.startsWith("rtsp://")
                ) {
                    val title = url.substringBefore('?')
                        .substringAfterLast('/').ifEmpty { "Network Stream" }
                    val intent = Intent(this, PlayerActivity::class.java).apply {
                        // Player side reads "stream_url" / "stream_title".
                        putExtra(EXTRA_STREAM_URL, url)
                        putExtra(EXTRA_STREAM_TITLE, title)
                        putExtra(
                            PlayerActivity.EXTRA_TITLES, arrayOf(title)
                        )
                        putExtra(PlayerActivity.EXTRA_INDEX, 0)
                        putExtra(
                            PlayerActivity.EXTRA_MEDIA_TYPE,
                            PlayerActivity.MEDIA_VIDEO
                        )
                    }
                    startActivity(intent)
                } else {
                    Toast.makeText(
                        this,
                        "সঠিক লিংক দাও — http://, https:// বা rtsp:// দিয়ে শুরু হতে হবে।",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ----- Media Manager -----

    private fun showMediaManager() {
        executor.execute {
            val videos = try {
                VideoRepository.queryAllVideos(contentResolver)
            } catch (e: Exception) {
                emptyList()
            }
            val totalBytes = videos.sumOf { it.sizeBytes }
            val largest = videos.sortedByDescending { it.sizeBytes }.take(10)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (videos.isEmpty()) {
                    notAvailable(
                        "Media Manager",
                        "ফোনে কোনো ভিডিও পাওয়া যায়নি। হোম থেকে অনুমতি " +
                            "দেওয়া আছে কিনা দেখো।"
                    )
                    return@runOnUiThread
                }
                val labels = largest.map {
                    "${it.title}\n${FormatUtils.fileSize(it.sizeBytes)} • " +
                        FormatUtils.duration(it.durationMs)
                }
                AlertDialog.Builder(this)
                    .setTitle(
                        "Media Manager — ${videos.size}টি ভিডিও, " +
                            FormatUtils.fileSize(totalBytes) +
                            " (বড়গুলো, চাপ দিলে চলবে)"
                    )
                    .setItems(labels.toTypedArray()) { _, which ->
                        openPlayer(largest, which)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // ----- WhatsApp Status Saver -----

    private data class StatusItem(
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val isVideo: Boolean,
        val mimeType: String
    )

    private fun openWhatsappSaver() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) !=
                PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            scanWhatsappStatuses()
        } else {
            mediaPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun scanWhatsappStatuses() {
        executor.execute {
            val items = queryWhatsappStatuses()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (items.isEmpty()) {
                    notAvailable(
                        "WhatsApp Status Saver",
                        "কোনো WhatsApp Status পাওয়া যায়নি। আগে WhatsApp-এ " +
                            "Status-টা দেখে নাও, তারপর এখানে এসো — দেখা " +
                            "Status-গুলোই এখানে আসে।"
                    )
                    return@runOnUiThread
                }
                val labels = items.map {
                    (if (it.isVideo) "🎬 " else "🖼 ") + it.name +
                        "\n" + FormatUtils.fileSize(it.sizeBytes) +
                        " — চাপ দিলে সেভ হবে"
                }
                AlertDialog.Builder(this)
                    .setTitle("WhatsApp Status Saver")
                    .setItems(labels.toTypedArray()) { _, which ->
                        saveStatus(items[which])
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /** Images/videos whose path is a WhatsApp .Statuses folder. */
    private fun queryWhatsappStatuses(): List<StatusItem> {
        val result = mutableListOf<StatusItem>()
        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true
        )
        for ((collection, isVideo) in collections) {
            try {
                val pathColumn = if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.Q
                ) {
                    MediaStore.MediaColumns.RELATIVE_PATH
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.MediaColumns.DATA
                }
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.MIME_TYPE,
                    pathColumn
                )
                // .Statuses under WhatsApp / WhatsApp Business, any case
                // variant MediaStore kept.
                val selection = "$pathColumn LIKE ? OR $pathColumn LIKE ?"
                val args = arrayOf("%WhatsApp%Statuses%", "%whatsapp%statuses%")
                contentResolver.query(
                    collection, projection, selection, args,
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        result.add(
                            StatusItem(
                                uri = Uri.withAppendedPath(
                                    collection, id.toString()
                                ),
                                name = cursor.getString(1) ?: "status_$id",
                                sizeBytes = cursor.getLong(2),
                                isVideo = isVideo,
                                mimeType = cursor.getString(3) ?: ""
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // Best effort: one collection failing must not hide the other.
            }
        }
        return result.sortedByDescending { it.sizeBytes }
            .distinctBy { it.uri }
    }

    /** Copy a status into Pictures/NSPlayer (or Movies/NSPlayer). */
    private fun saveStatus(item: StatusItem) {
        executor.execute {
            val savedName = try {
                copyStatusToGallery(item)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(
                    this,
                    if (savedName != null) {
                        "সেভ হয়েছে: $savedName (গ্যালারির NSPlayer ফোল্ডারে)"
                    } else {
                        "সেভ করা যায়নি। আবার চেষ্টা করো।"
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun copyStatusToGallery(item: StatusItem): String? {
        val mime = item.mimeType.ifEmpty {
            if (item.isVideo) "video/mp4" else "image/jpeg"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (item.isVideo) {
                MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY
                )
            } else {
                MediaStore.Images.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY
                )
            }
            val folder = if (item.isVideo) {
                Environment.DIRECTORY_MOVIES
            } else {
                Environment.DIRECTORY_PICTURES
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "$folder/NSPlayer"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = contentResolver.insert(collection, values)
                ?: return null
            try {
                val input = contentResolver.openInputStream(item.uri)
                    ?: throw IllegalStateException("no input")
                input.use { stream ->
                    contentResolver.openOutputStream(target)?.use { out ->
                        stream.copyTo(out)
                    } ?: throw IllegalStateException("no output")
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(target, values, null, null)
                return item.name
            } catch (e: Exception) {
                contentResolver.delete(target, null, null)
                throw e
            }
        }
        // Pre-Android 10: write the file, then let MediaScanner index it.
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(
            if (item.isVideo) {
                Environment.DIRECTORY_MOVIES
            } else {
                Environment.DIRECTORY_PICTURES
            }
        )
        val dir = File(base, "NSPlayer").apply { mkdirs() }
        var target = File(dir, item.name)
        var counter = 1
        while (target.exists()) {
            val stem = item.name.substringBeforeLast('.', item.name)
            val ext = item.name.substringAfterLast('.', "")
            target = File(
                dir,
                if (ext.isEmpty()) "${stem}_$counter"
                else "${stem}_$counter.$ext"
            )
            counter++
        }
        val input = contentResolver.openInputStream(item.uri) ?: return null
        input.use { stream ->
            FileOutputStream(target).use { out -> stream.copyTo(out) }
        }
        MediaScannerConnection.scanFile(
            this, arrayOf(target.absolutePath), arrayOf(mime), null
        )
        return target.name
    }

    // ----- Theme / Legal / Help -----

    private fun showThemeChooser() {
        val labels = listOf("Dark navy", "Black", "Blue")
        val current = SettingsLogic.THEMES.indexOf(settings.theme)
            .coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("App Theme")
            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                settings.theme = SettingsLogic.THEMES[which]
                applyThemeBackground()
                updateThemeValue()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showLegal() {
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
        AlertDialog.Builder(this)
            .setTitle("Legal")
            .setMessage(
                "NS. Player v" + (versionName ?: "") + "\n\n" +
                    "এটা একটা ফ্রি অ্যাপ। তোমার ভিডিও, ছবি আর Privacy " +
                    "ফোল্ডারের ফাইল তোমার ফোনেই থাকে — NS. Player " +
                    "সেগুলো কোথাও পাঠায় না।\n\n" +
                    "Privacy ফোল্ডারের পাসওয়ার্ড ভুলে গেলে ফাইল ফেরত " +
                    "পাওয়া যাবে না, আর অ্যাপ Uninstall করলে Privacy-র " +
                    "ফাইল মুছে যাবে। দরকারি ফাইল Restore করে আগে " +
                    "গ্যালারিতে ফিরিয়ে নাও।"
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("Help")
            .setMessage(
                "• ফোল্ডারে চাপ দিলে সেই ফোল্ডারের ভিডিও আসবে।\n" +
                    "• উপরের সাজানোর আইকনে চাপ দিলে View / Sort খুলবে — " +
                    "নাম, তারিখ, আকার অনুযায়ী সাজানো যাবে।\n" +
                    "• Video Playlist চিপে তোমার বানানো প্লেলিস্ট পাবে; " +
                    "সব ভিডিও একসাথে দেখতে View Mode > Files বেছে নাও।\n" +
                    "• Privacy-তে ফাইল লুকালে অন্য গ্যালারিতে আর দেখা " +
                    "যাবে না; Restore করলে ফিরে আসবে।\n" +
                    "• নীল Play বোতামে শেষ দেখা ভিডিও চলবে।\n" +
                    "• প্রোফাইল আইকনে লম্বা চাপ দিলে পুরনো মেনু আসবে।"
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    companion object {
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_STREAM_TITLE = "stream_title"
    }
}
