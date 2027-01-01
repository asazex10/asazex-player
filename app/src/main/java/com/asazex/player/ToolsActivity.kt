package com.asazex.player

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.system.Os
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.asazex.player.ui.PlainDialogs
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PhotoRepository
import com.asazex.player.data.VideoRepository
import com.asazex.player.util.DuplicateLogic
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.SettingsLogic
import com.asazex.player.util.StorageLogic
import com.asazex.player.util.ThumbnailLoader
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * v4.1 two added tools, in the existing design (same gradient,
 * rows, colours and dialogs as Settings — nothing rearranged):
 *
 *  - MODE_DUPLICATES "একই ফাইল দুইবার": same-size candidates from
 *    MediaStore (videos + photos + audio) are sample-hashed, then
 *    fully hashed; identical files are listed in groups with
 *    thumbnails. Nothing is pre-checked and nothing auto-deletes:
 *    the user ticks copies, confirms, and Android 11+ shows the
 *    system delete consent. A group can never be fully selected,
 *    so at least one copy always stays.
 *  - MODE_STORAGE "জায়গা কত বাকি": phone total/free/used bar plus
 *    per-folder media sizes, biggest first; tapping a folder opens
 *    it in MainActivity.
 */
class ToolsActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var bottomText: TextView
    private var mode: String = MODE_DUPLICATES

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false
    @Volatile private var scanning = false

    // Duplicate state (main thread only, except scan inputs).
    private var groups: List<DuplicateLogic.DupGroup> = emptyList()
    private val uriByKey = mutableMapOf<String, Uri>()
    private val idByKey = mutableMapOf<String, Long>()
    private val selectedKeys = mutableSetOf<String>()
    private var skippedKindsNote: String = ""

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { startScan() }

    private val deleteLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                Toast.makeText(
                    this, "মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT
                ).show()
                VideoRepository.invalidateCache()
                selectedKeys.clear()
                startScan()
            } else {
                Toast.makeText(
                    this,
                    "মোছা হয়নি — ফাইলগুলো আগের মতোই আছে",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tools)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_DUPLICATES
        content = findViewById(R.id.toolsContent)
        bottomBar = findViewById(R.id.toolsBottomBar)
        bottomText = findViewById(R.id.toolsBottomText)
        findViewById<TextView>(R.id.toolsTitle).text =
            if (mode == MODE_STORAGE) "জায়গা কত বাকি" else "একই ফাইল দুইবার"
        findViewById<View>(R.id.toolsBack).setOnClickListener { finish() }
        findViewById<View>(R.id.toolsDeleteButton)
            .setOnClickListener { confirmDeleteSelected() }
        applyThemeBackground()
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) !=
                PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startScan()
        } else {
            showMessage(
                "ভিডিও, ছবি আর গান দেখার অনুমতি লাগবে। " +
                    "অনুমতি না দিলে যেগুলোর অনুমতি আছে শুধু সেগুলোই দেখা হবে।"
            )
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onDestroy() {
        cancelled = true
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun applyThemeBackground() {
        val root = findViewById<View>(R.id.toolsRoot)
        when (AppSettings(this).theme) {
            SettingsLogic.THEME_BLACK -> root.setBackgroundColor(Color.BLACK)
            SettingsLogic.THEME_BLUE -> root.setBackgroundColor(
                Color.parseColor("#0A1F44")
            )
            else -> root.setBackgroundResource(R.drawable.bg_home_gradient)
        }
    }

    private fun neededPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED

    private fun canReadVideos(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun canReadPhotos(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun canReadAudio(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    // ----- Scanning (background; progress + cancel on screen) -----

    private data class ScannedFile(
        val file: DuplicateLogic.DupFile,
        val uri: Uri,
        val mediaId: Long,
        val folderName: String,
        val bucketId: Long
    )

    private fun startScan() {
        if (scanning) return
        scanning = true
        cancelled = false
        bottomBar.visibility = View.GONE
        val progressText = showProgress()
        executor.execute {
            val scanned = try {
                collectFiles()
            } catch (e: Exception) {
                emptyList()
            }
            if (mode == MODE_STORAGE) {
                val folders = StorageLogic.folderSizes(
                    scanned.map {
                        StorageLogic.FolderEntry(
                            name = it.folderName,
                            path = it.file.path,
                            kind = it.file.kind,
                            sizeBytes = it.file.sizeBytes
                        )
                    }
                )
                val bucketByFolder = scanned.associate {
                    Triple(it.file.kind, it.file.path.trim('/'), it.folderName) to
                        it.bucketId
                }
                runOnUiThread {
                    scanning = false
                    if (!isDestroyed) showStorage(folders, bucketByFolder)
                }
            } else {
                scanDuplicates(scanned, progressText)
            }
        }
    }

    private fun collectFiles(): List<ScannedFile> {
        val result = mutableListOf<ScannedFile>()
        val skipped = mutableListOf<String>()
        if (canReadVideos()) {
            try {
                VideoRepository.queryAllVideos(contentResolver).forEach { v ->
                    val key = "v${v.id}"
                    result.add(
                        ScannedFile(
                            DuplicateLogic.DupFile(
                                key, v.title, v.relativePath,
                                v.sizeBytes, v.dateModifiedSec,
                                DuplicateLogic.KIND_VIDEO
                            ),
                            v.uri, v.id, v.bucketName, v.bucketId
                        )
                    )
                }
            } catch (e: Exception) {
                skipped.add("ভিডিও")
            }
        } else {
            skipped.add("ভিডিও")
        }
        if (canReadPhotos()) {
            try {
                PhotoRepository.queryAllPhotos(contentResolver).forEach { p ->
                    val key = "p${p.id}"
                    result.add(
                        ScannedFile(
                            DuplicateLogic.DupFile(
                                key, p.title, p.relativePath,
                                p.sizeBytes, p.dateModifiedSec,
                                DuplicateLogic.KIND_PHOTO
                            ),
                            p.uri, p.id, p.bucketName, p.bucketId
                        )
                    )
                }
            } catch (e: Exception) {
                skipped.add("ছবি")
            }
        } else {
            skipped.add("ছবি")
        }
        if (canReadAudio()) {
            try {
                VideoRepository.queryAllAudio(contentResolver).forEach { a ->
                    val key = "a${a.id}"
                    result.add(
                        ScannedFile(
                            DuplicateLogic.DupFile(
                                key,
                                a.displayName.ifBlank { a.title },
                                a.relativePath,
                                a.sizeBytes, a.dateModifiedSec,
                                DuplicateLogic.KIND_AUDIO
                            ),
                            a.uri, a.id,
                            a.folderName.ifBlank { "Music" }, 0L
                        )
                    )
                }
            } catch (e: Exception) {
                skipped.add("গান")
            }
        } else {
            skipped.add("গান")
        }
        skippedKindsNote = if (skipped.isEmpty()) {
            ""
        } else {
            "অনুমতি না থাকায় ${skipped.joinToString(", ")} দেখা হয়নি।"
        }
        return result
    }

    private fun scanDuplicates(
        scanned: List<ScannedFile>,
        progressText: TextView
    ) {
        val byKey = scanned.associateBy { it.file.key }
        val candidates = DuplicateLogic.candidateGroups(
            scanned.map { it.file }
        ).flatten()
        val total = candidates.size
        val sampleHashes = mutableMapOf<String, String?>()
        var done = 0
        for (file in candidates) {
            if (cancelled) break
            val uri = byKey[file.key]?.uri
            sampleHashes[file.key] =
                if (uri == null) null else sampleHash(uri, file.sizeBytes)
            done++
            if (done % 5 == 0 || done == total) {
                postProgress(
                    progressText,
                    "একই মাপের ফাইল মিলিয়ে দেখছি… $done/$total",
                    if (total == 0) 100 else done * 70 / total
                )
            }
        }
        if (cancelled) {
            runOnUiThread {
                scanning = false
                if (!isDestroyed) showMessage("খোঁজা বন্ধ করা হয়েছে।")
            }
            return
        }
        // Only sample-equal files need the full hash.
        val sampleGroups = DuplicateLogic.groupsByHash(candidates) {
            sampleHashes[it.key]
        }
        val toHashFully = sampleGroups.flatMap { it.files }
        val fullHashes = mutableMapOf<String, String?>()
        done = 0
        for (file in toHashFully) {
            if (cancelled) break
            val uri = byKey[file.key]?.uri
            fullHashes[file.key] =
                if (uri == null) null else fullHash(uri)
            done++
            postProgress(
                progressText,
                "পুরো ফাইল মিলিয়ে নিশ্চিত হচ্ছি… $done/${toHashFully.size}",
                70 + if (toHashFully.isEmpty()) 30
                else done * 30 / toHashFully.size
            )
        }
        if (cancelled) {
            runOnUiThread {
                scanning = false
                if (!isDestroyed) showMessage("খোঁজা বন্ধ করা হয়েছে।")
            }
            return
        }
        val found = DuplicateLogic.groupsByHash(toHashFully) {
            fullHashes[it.key]
        }
        runOnUiThread {
            scanning = false
            if (isDestroyed) return@runOnUiThread
            groups = found
            uriByKey.clear()
            idByKey.clear()
            scanned.forEach {
                uriByKey[it.file.key] = it.uri
                idByKey[it.file.key] = it.mediaId
            }
            selectedKeys.clear()
            showDuplicates()
        }
    }

    private fun postProgress(label: TextView, text: String, percent: Int) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            label.text = text
            (label.tag as? ProgressBar)?.progress = percent.coerceIn(0, 100)
        }
    }

    /** Head + middle + tail sample hash (full read for small files). */
    private fun sampleHash(uri: Uri, sizeBytes: Long): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(sizeBytes.toString().toByteArray())
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val chunk = 64 * 1024
                if (sizeBytes <= chunk * 3L) {
                    readInto(pfd.fileDescriptor, 0L, sizeBytes, digest)
                } else {
                    readInto(pfd.fileDescriptor, 0L, chunk.toLong(), digest)
                    readInto(
                        pfd.fileDescriptor,
                        (sizeBytes - chunk) / 2, chunk.toLong(), digest
                    )
                    readInto(
                        pfd.fileDescriptor,
                        sizeBytes - chunk, chunk.toLong(), digest
                    )
                }
            } ?: return null
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }

    private fun readInto(
        fd: java.io.FileDescriptor,
        offset: Long,
        length: Long,
        digest: MessageDigest
    ) {
        Os.lseek(fd, offset, android.system.OsConstants.SEEK_SET)
        val buffer = ByteBuffer.allocate(64 * 1024)
        var remaining = length
        while (remaining > 0 && !cancelled) {
            buffer.clear()
            if (remaining < buffer.capacity()) {
                buffer.limit(remaining.toInt())
            }
            val read = Os.read(fd, buffer)
            if (read <= 0) break
            buffer.flip()
            digest.update(buffer)
            remaining -= read
        }
    }

    private fun fullHash(uri: Uri): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(128 * 1024)
                while (!cancelled) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            } ?: return null
            if (cancelled) null
            else digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }

    // ----- Duplicate list UI (existing row style) -----

    private fun showDuplicates() {
        content.removeAllViews()
        if (skippedKindsNote.isNotEmpty()) {
            content.addView(noteText(skippedKindsNote))
        }
        if (groups.isEmpty()) {
            content.addView(
                noteText(
                    "একই ফাইল দুইবার পাওয়া যায়নি। " +
                        "ভিডিও, ছবি আর গান মিলিয়ে দেখা হয়েছে।"
                )
            )
            bottomBar.visibility = View.GONE
            return
        }
        val wasted = DuplicateLogic.totalWastedBytes(groups)
        val copies = DuplicateLogic.totalDuplicateFiles(groups)
        sectionHeader(
            "${groups.size} রকম ফাইল দুইবার আছে — " +
                "বাড়তি ${copies}টি কপি, মোট ${FormatUtils.fileSize(wasted)} জায়গা নিচ্ছে"
        )
        content.addView(
            noteText(
                "যেগুলো মুছতে চাও টিক দাও। নতুন কপিটা রেখে দেওয়ার " +
                    "পরামর্শ রইল — নিজে থেকে কিছু মুছবে না।"
            )
        )
        actionText("নতুনটা রেখে বাকিগুলো বাছো") {
            selectedKeys.clear()
            groups.forEach { selectedKeys.addAll(it.suggestedDeleteKeys) }
            showDuplicates()
        }
        actionText("সব বাছাই তুলে দাও") {
            selectedKeys.clear()
            showDuplicates()
        }
        for (group in groups) {
            sectionHeader(
                "${FormatUtils.fileSize(group.sizeBytes)} করে " +
                    "${group.files.size}টি কপি — বাড়তি " +
                    FormatUtils.fileSize(group.wastedBytes)
            )
            group.files.forEachIndexed { index, file ->
                content.addView(duplicateRow(file, isKeeper = index == 0))
            }
        }
        updateBottomBar()
    }

    private fun duplicateRow(
        file: DuplicateLogic.DupFile,
        isKeeper: Boolean
    ): View {
        val row = rowShell()
        val thumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(52)).apply {
                marginEnd = dp(14)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.drawable.bg_thumbnail_placeholder)
        }
        row.addView(thumb)
        val uri = uriByKey[file.key]
        if (uri != null) {
            ThumbnailLoader.loadAny(
                contentResolver, uri, file.key,
                idByKey[file.key] ?: 0L, thumb,
                isImage = file.kind == DuplicateLogic.KIND_PHOTO
            )
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        texts.addView(TextView(this).apply {
            text = file.name
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 15f
            maxLines = 2
        })
        val kindLabel = when (file.kind) {
            DuplicateLogic.KIND_VIDEO -> "ভিডিও"
            DuplicateLogic.KIND_PHOTO -> "ছবি"
            else -> "গান"
        }
        val date = FormatUtils.date(file.dateModifiedSec)
        texts.addView(TextView(this).apply {
            text = buildString {
                append(kindLabel).append("  •  ")
                append(FormatUtils.fileSize(file.sizeBytes))
                if (date.isNotEmpty()) append("  •  ").append(date)
                if (isKeeper) append("  •  নতুন কপি (রাখার পরামর্শ)")
            }
            setTextColor(
                if (isKeeper) Color.parseColor("#55A7FF")
                else Color.parseColor("#93A1B0")
            )
            textSize = 13f
        })
        texts.addView(TextView(this).apply {
            text = file.path.trim('/').ifBlank { "Phone Storage" }
            setTextColor(Color.parseColor("#93A1B0"))
            textSize = 12f
            maxLines = 1
        })
        row.addView(texts)
        val check = CheckBox(this).apply {
            isChecked = file.key in selectedKeys
            setOnCheckedChangeListener { _, checked ->
                if (checked) selectedKeys.add(file.key)
                else selectedKeys.remove(file.key)
                updateBottomBar()
            }
        }
        row.addView(check)
        row.setOnClickListener { check.isChecked = !check.isChecked }
        return row
    }

    private fun updateBottomBar() {
        if (groups.isEmpty()) {
            bottomBar.visibility = View.GONE
            return
        }
        bottomBar.visibility = View.VISIBLE
        val bytes = DuplicateLogic.selectedBytes(groups, selectedKeys)
        bottomText.text = if (selectedKeys.isEmpty()) {
            "কিছু বাছাই করা হয়নি"
        } else {
            "${selectedKeys.size}টি বাছাই — " +
                "${FormatUtils.fileSize(bytes)} জায়গা খালি হবে"
        }
    }

    private fun confirmDeleteSelected() {
        if (selectedKeys.isEmpty()) {
            Toast.makeText(
                this, "আগে মুছতে চাওয়া কপিগুলোতে টিক দাও",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val fully = DuplicateLogic.fullySelectedGroups(groups, selectedKeys)
        if (fully.isNotEmpty()) {
            PlainDialogs.show(
                this, "একটা কপি রাখতেই হবে",
                message = "${fully.size} রকম ফাইলের সব কপিই বাছাই করা হয়েছে। " +
                    "সব মুছলে ফাইলটা পুরোপুরি চলে যাবে। " +
                    "প্রতিটার অন্তত একটা কপির টিক তুলে দাও।",
                actions = listOf(
                    PlainDialogs.Action("ঠিক আছে", primary = true)
                )
            )
            return
        }
        val bytes = DuplicateLogic.selectedBytes(groups, selectedKeys)
        PlainDialogs.show(
            this, "মুছে ফেলবে?",
            message = "${selectedKeys.size}টি বাড়তি কপি মুছে যাবে, " +
                "${FormatUtils.fileSize(bytes)} জায়গা খালি হবে। " +
                "রেখে দেওয়া কপিগুলো থাকবে। " +
                "ফোন অনুমতি চাইলে Allow/Delete চাপো।",
            actions = listOf(
                PlainDialogs.Action("মুছে ফেলো", primary = true) {
                    deleteSelected()
                },
                PlainDialogs.Action(getString(R.string.cancel))
            )
        )
    }

    private fun deleteSelected() {
        val uris = selectedKeys.mapNotNull { uriByKey[it] }
        if (uris.isEmpty()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = MediaStore.createDeleteRequest(
                    contentResolver, uris
                )
                deleteLauncher.launch(
                    IntentSenderRequest.Builder(pending.intentSender).build()
                )
            } else {
                executor.execute {
                    var deleted = 0
                    for (uri in uris) {
                        try {
                            deleted += contentResolver.delete(uri, null, null)
                        } catch (e: Exception) {
                            // Keep going; rescan shows the real state.
                        }
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        Toast.makeText(
                            this,
                            if (deleted > 0) "মুছে ফেলা হয়েছে"
                            else "মোছা যায়নি",
                            Toast.LENGTH_LONG
                        ).show()
                        VideoRepository.invalidateCache()
                        selectedKeys.clear()
                        startScan()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(
                this, "মোছা যায়নি, আবার চেষ্টা করো", Toast.LENGTH_LONG
            ).show()
        }
    }

    // ----- Storage UI -----

    private fun showStorage(
        folders: List<StorageLogic.FolderSize>,
        bucketByFolder: Map<Triple<String, String, String>, Long>
    ) {
        content.removeAllViews()
        bottomBar.visibility = View.GONE
        val stat = try {
            StatFs(Environment.getDataDirectory().path)
        } catch (e: Exception) {
            null
        }
        val total = stat?.totalBytes ?: 0L
        val free = stat?.availableBytes ?: 0L
        val used = StorageLogic.usedBytes(total, free)
        val percent = StorageLogic.usedPercent(total, free)

        sectionHeader("ফোনের জায়গা")
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), dp(12))
        }
        summary.addView(TextView(this).apply {
            text = "মোট ${FormatUtils.fileSize(total)} — " +
                "ব্যবহার হয়েছে ${FormatUtils.fileSize(used)} ($percent%), " +
                "বাকি আছে ${FormatUtils.fileSize(free)}"
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 16f
        })
        // Used-space bar in the existing track/blue style.
        val barOuter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10)
            ).apply { topMargin = dp(12) }
            background = GradientDrawable().apply {
                cornerRadius = dp(5).toFloat()
                setColor(Color.parseColor("#3A4654"))
            }
        }
        val fraction = StorageLogic.usedFraction(total, free)
        if (fraction > 0f) {
            barOuter.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, fraction
                )
                background = GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat()
                    setColor(Color.parseColor("#2B8FFF"))
                }
            })
            barOuter.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT,
                    (1f - fraction).coerceAtLeast(0.0001f)
                )
            })
        }
        summary.addView(barOuter)
        content.addView(summary)
        if (skippedKindsNote.isNotEmpty()) {
            content.addView(noteText(skippedKindsNote))
        }

        sectionHeader(
            "কোন ফোল্ডার কত জায়গা নিচ্ছে — ভিডিও, ছবি, গান মিলিয়ে " +
                FormatUtils.fileSize(StorageLogic.totalBytes(folders))
        )
        if (folders.isEmpty()) {
            content.addView(noteText("কোনো ভিডিও, ছবি বা গান পাওয়া যায়নি।"))
            return
        }
        for (folder in folders) {
            val row = rowShell()
            row.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_folder)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(32))
                    .apply { marginEnd = dp(16) }
            })
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            texts.addView(TextView(this).apply {
                text = folder.name
                setTextColor(Color.parseColor("#F5F8FB"))
                textSize = 16f
                maxLines = 1
            })
            val kindLabel = when (folder.kind) {
                DuplicateLogic.KIND_VIDEO -> "ভিডিও"
                DuplicateLogic.KIND_PHOTO -> "ছবি"
                else -> "গান"
            }
            texts.addView(TextView(this).apply {
                text = "$kindLabel ${folder.fileCount}টি" +
                    if (folder.path.isNotBlank()) "  •  ${folder.path}" else ""
                setTextColor(Color.parseColor("#93A1B0"))
                textSize = 13f
                maxLines = 1
            })
            row.addView(texts)
            row.addView(TextView(this).apply {
                text = FormatUtils.fileSize(folder.bytes)
                setTextColor(Color.parseColor("#55A7FF"))
                textSize = 15f
                gravity = Gravity.END
            })
            val bucketId = bucketByFolder[
                Triple(folder.kind, folder.path, folder.name)
            ] ?: 0L
            row.setOnClickListener { openFolder(folder, bucketId) }
            content.addView(row)
        }
        content.addView(
            noteText("ফোল্ডারে চাপ দিলে সেই ফোল্ডার খুলবে।")
        )
    }

    private fun openFolder(folder: StorageLogic.FolderSize, bucketId: Long) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_KIND, folder.kind)
            putExtra(MainActivity.EXTRA_OPEN_BUCKET_ID, bucketId)
            putExtra(MainActivity.EXTRA_OPEN_PATH, folder.path)
            putExtra(MainActivity.EXTRA_OPEN_NAME, folder.name)
        }
        startActivity(intent)
    }

    // ----- Shared row builders (copied style from Settings) -----

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun rowShell(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(
                android.R.attr.selectableItemBackground, ripple, true
            )
            setBackgroundResource(ripple.resourceId)
        }
    }

    private fun sectionHeader(text: String) {
        content.addView(TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#55A7FF"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(26), dp(20), dp(6))
        })
    }

    private fun noteText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#93A1B0"))
        textSize = 14f
        setPadding(dp(20), dp(10), dp(20), dp(10))
    }

    private fun actionText(text: String, onClick: () -> Unit) {
        val row = rowShell()
        row.addView(TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#55A7FF"))
            textSize = 15f
        })
        row.setOnClickListener { onClick() }
        content.addView(row)
    }

    private fun showMessage(text: String) {
        content.removeAllViews()
        bottomBar.visibility = View.GONE
        content.addView(noteText(text))
        actionText("আবার খোঁজো") { startScan() }
    }

    /** Progress row + cancel; returns the label (tag = progress bar). */
    private fun showProgress(): TextView {
        content.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(26), dp(20), dp(12))
        }
        val label = TextView(this).apply {
            text = if (mode == MODE_STORAGE) {
                "জায়গার হিসাব করছি…"
            } else {
                "একই ফাইল খুঁজছি…"
            }
            setTextColor(Color.parseColor("#F5F8FB"))
            textSize = 16f
        }
        val bar = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            progressDrawable = getDrawable(R.drawable.progress_move)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(8)
            ).apply { topMargin = dp(14) }
        }
        label.tag = bar
        box.addView(label)
        box.addView(bar)
        content.addView(box)
        if (mode != MODE_STORAGE) {
            actionText("বন্ধ করো") {
                cancelled = true
                label.text = "বন্ধ করা হচ্ছে…"
            }
        }
        return label
    }

    companion object {
        const val EXTRA_MODE = "tools_mode"
        const val MODE_DUPLICATES = "duplicates"
        const val MODE_STORAGE = "storage"
    }
}
