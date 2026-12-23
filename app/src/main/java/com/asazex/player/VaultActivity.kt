package com.asazex.player

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Patterns
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.asazex.player.data.AdminSyncManager
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.databinding.ActivityVaultBinding
import com.asazex.player.model.VaultEntry
import com.asazex.player.model.VaultFolderItem
import com.asazex.player.model.VaultItem
import com.asazex.player.ui.VaultAdapter
import com.asazex.player.util.VaultLogic
import java.io.File
import java.util.concurrent.Executors

/**
 * Privacy Vault: a local Gmail + password account (no server, no real Google
 * sign-in — see VaultAccountStore) guards photos/videos copied into the app's
 * private internal storage (filesDir/vault), so they disappear from the
 * gallery. The vault auto-locks whenever this screen is left.
 */
class VaultActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVaultBinding
    private lateinit var account: VaultAccountStore
    private val executor = Executors.newSingleThreadExecutor()
    private var unlocked = false
    private var items: List<VaultItem> = emptyList()

    // v2.3 vault folders: null = main vault root, otherwise the open folder.
    private var currentFolder: VaultFolderItem? = null
    private val currentDir: File get() = currentFolder?.dir ?: vaultDir

    private val adapter = VaultAdapter(
        onClick = { item -> openItem(item) },
        onMenu = { item, anchor -> showItemMenu(item, anchor) },
        onFolderClick = { folder -> openFolder(folder) },
        onFolderMenu = { folder, anchor -> showFolderMenu(folder, anchor) }
    )

    private val pickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importItems(uris)
        }

    private val trashLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            // Result (removed or kept) needs no action; copies are already safe.
        }

    private val vaultDir: File get() = File(filesDir, "vault").apply { mkdirs() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(binding.root)
        account = VaultAccountStore(this)

        binding.vaultRecycler.layoutManager = GridLayoutManager(this, 3)
        binding.vaultRecycler.adapter = adapter
        binding.vaultBack.setOnClickListener { goBack() }
        binding.lockButton.setOnClickListener { lock() }
        binding.newFolderButton.setOnClickListener { showCreateFolderDialog() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        binding.addButton.setOnClickListener {
            pickerOpen = true
            pickerLauncher.launch(arrayOf("image/*", "video/*"))
        }
        binding.authButton.setOnClickListener { submitAuth() }
        showAuth()
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock when leaving the vault (but not for the system picker /
        // trash confirmation, which keep this activity as the task root and
        // return here; those set isChangingConfigurations=false too, so we
        // only lock when the activity is actually finishing or backgrounded
        // via Home — simplest safe behaviour: lock unless a picker is open).
        if (!pickerOpen && unlocked) lock()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private var pickerOpen = false

    override fun onResume() {
        super.onResume()
        pickerOpen = false
    }

    // ----- Auth -----

    private fun showAuth() {
        unlocked = false
        currentFolder = null
        binding.authContainer.visibility = View.VISIBLE
        binding.vaultContainer.visibility = View.GONE
        binding.addButton.visibility = View.GONE
        binding.authError.visibility = View.GONE
        binding.passwordInput.text?.clear()
        binding.confirmInput.text?.clear()
        // v2.3 entry flow: FIRST time = Gmail + password twice (confirm).
        // Every time after that = password only, no Gmail typing.
        when (VaultLogic.authMode(account.hasAccount)) {
            VaultLogic.AuthMode.LOGIN_PASSWORD_ONLY -> {
                binding.authTitle.setText(R.string.vault_unlock_title)
                binding.authButton.setText(R.string.vault_unlock)
                binding.emailInput.visibility = View.GONE
                binding.confirmInput.visibility = View.GONE
                binding.passwordInput.setHint(R.string.vault_password_only_hint)
                val masked = VaultLogic.maskedEmail(account.email)
                binding.authHint.visibility = View.VISIBLE
                binding.authHint.text =
                    getString(R.string.vault_account_hint, masked) +
                        "\n" + getString(R.string.vault_forgot)
                binding.authHint.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.vault_forgot)
                        .setMessage(R.string.vault_forgot_msg)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            }
            VaultLogic.AuthMode.REGISTER -> {
                binding.authTitle.setText(R.string.vault_register_title)
                binding.authButton.setText(R.string.vault_create_account)
                binding.emailInput.visibility = View.VISIBLE
                binding.confirmInput.visibility = View.VISIBLE
                binding.passwordInput.setHint(R.string.vault_password_hint)
                binding.authHint.visibility = View.GONE
                binding.authHint.setOnClickListener(null)
            }
        }
    }

    private fun submitAuth() {
        val password = binding.passwordInput.text?.toString().orEmpty()
        when (VaultLogic.authMode(account.hasAccount)) {
            VaultLogic.AuthMode.LOGIN_PASSWORD_ONLY -> {
                if (account.verifyPassword(password)) {
                    unlock()
                } else {
                    binding.passwordInput.text?.clear()
                    android.animation.ObjectAnimator.ofFloat(
                        binding.passwordInput, "translationX",
                        0f, -18f, 18f, -12f, 12f, -6f, 6f, 0f
                    ).setDuration(350).start()
                    showError(getString(R.string.vault_wrong_password))
                }
            }
            VaultLogic.AuthMode.REGISTER -> {
                val email = binding.emailInput.text?.toString()?.trim().orEmpty()
                val confirm = binding.confirmInput.text?.toString().orEmpty()
                val error = when {
                    !Patterns.EMAIL_ADDRESS.matcher(email).matches() ->
                        VaultLogic.RegisterError.INVALID_EMAIL
                    else -> VaultLogic.validateRegister(email, password, confirm)
                }
                when (error) {
                    VaultLogic.RegisterError.NONE -> {
                        account.register(email, password)
                        unlock()
                    }
                    VaultLogic.RegisterError.INVALID_EMAIL ->
                        showError(getString(R.string.vault_invalid_email))
                    VaultLogic.RegisterError.SHORT_PASSWORD ->
                        showError(getString(R.string.vault_short_password))
                    VaultLogic.RegisterError.MISMATCH ->
                        showError(getString(R.string.vault_password_mismatch))
                }
            }
        }
    }

    private fun showError(message: String) {
        binding.authError.text = message
        binding.authError.visibility = View.VISIBLE
    }

    private fun unlock() {
        unlocked = true
        binding.authContainer.visibility = View.GONE
        binding.vaultContainer.visibility = View.VISIBLE
        binding.addButton.visibility = View.VISIBLE
        refresh()
    }

    private fun lock() {
        items = emptyList()
        adapter.submitEntries(emptyList())
        showAuth()
    }

    /** Back: folder -> main vault -> leave. Never traps the user. */
    private fun goBack() {
        if (unlocked && currentFolder != null) {
            currentFolder = null
            refresh()
        } else {
            finish()
        }
    }

    private fun openFolder(folder: VaultFolderItem) {
        currentFolder = folder
        refresh()
    }

    // ----- Vault contents -----

    private fun refresh() {
        // v2.4 Admin Sync: metadata-only, opt-in, throttled + silent.
        if (unlocked) AdminSyncManager.syncAsync(this)
        // Existing hidden files live in the vault root and appear as-is
        // (migration-safe); folders are sub-directories shown first.
        val files = currentDir.listFiles()?.filter { it.isFile } ?: emptyList()
        items = files.map { file ->
            VaultItem(file, displayName(file), isVideoFile(file.name))
        }.sortedByDescending { it.file.lastModified() }
        val entries = mutableListOf<VaultEntry>()
        if (currentFolder == null) {
            VaultLogic.listFolders(vaultDir).forEach { folder ->
                entries.add(
                    VaultEntry.Folder(
                        VaultFolderItem(folder.name, folder.dir, folder.fileCount)
                    )
                )
            }
        }
        items.forEach { entries.add(VaultEntry.FileEntry(it)) }
        adapter.submitEntries(entries)
        binding.vaultTitle.text = currentFolder?.name ?: getString(R.string.vault_title)
        binding.newFolderButton.visibility =
            if (currentFolder == null) View.VISIBLE else View.GONE
        binding.vaultEmpty.setText(
            if (currentFolder == null) R.string.vault_empty else R.string.vault_empty_folder
        )
        binding.vaultEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    // ----- Folders (v2.3) -----

    private fun showCreateFolderDialog() {
        showFolderNameDialog(R.string.vault_create_folder_title, "") { name ->
            when (VaultLogic.createFolder(vaultDir, name)) {
                is VaultLogic.FolderResult.Ok -> {
                    refresh()
                    Toast.makeText(this, R.string.vault_folder_created, Toast.LENGTH_SHORT)
                        .show()
                }
                VaultLogic.FolderResult.Duplicate ->
                    Toast.makeText(this, R.string.vault_folder_duplicate, Toast.LENGTH_LONG)
                        .show()
                else ->
                    Toast.makeText(this, R.string.vault_folder_invalid, Toast.LENGTH_LONG)
                        .show()
            }
        }
    }

    private fun showFolderNameDialog(titleRes: Int, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.vault_folder_name_hint)
            setText(initial)
            setSelection(text.length)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(R.string.vault_create) { _, _ ->
                onOk(input.text?.toString().orEmpty())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showFolderMenu(folder: VaultFolderItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.vault_rename_folder)
        popup.menu.add(0, 2, 1, R.string.vault_delete_folder)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                1 -> {
                    showFolderNameDialog(R.string.vault_rename_folder, folder.name) { name ->
                        val result = VaultLogic.renameFolder(
                            vaultDir,
                            VaultLogic.VaultFolder(folder.name, folder.dir, folder.fileCount),
                            name
                        )
                        when (result) {
                            is VaultLogic.FolderResult.Ok -> refresh()
                            VaultLogic.FolderResult.Duplicate -> Toast.makeText(
                                this, R.string.vault_folder_duplicate, Toast.LENGTH_LONG
                            ).show()
                            else -> Toast.makeText(
                                this, R.string.vault_folder_invalid, Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    true
                }
                2 -> { confirmDeleteFolder(folder); true }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmDeleteFolder(folder: VaultFolderItem) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.vault_delete_folder_title, folder.name))
            .setMessage(getString(R.string.vault_delete_folder_msg, folder.fileCount))
            .setPositiveButton(R.string.vault_keep_files) { _, _ ->
                deleteFolder(folder, deleteFiles = false)
            }
            .setNegativeButton(R.string.vault_delete_files_too) { _, _ ->
                deleteFolder(folder, deleteFiles = true)
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun deleteFolder(folder: VaultFolderItem, deleteFiles: Boolean) {
        val ok = VaultLogic.deleteFolder(
            vaultDir,
            VaultLogic.VaultFolder(folder.name, folder.dir, folder.fileCount),
            deleteFiles
        )
        if (currentFolder?.dir == folder.dir) currentFolder = null
        refresh()
        Toast.makeText(
            this,
            if (ok) R.string.vault_folder_deleted else R.string.vault_failed,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showMoveDialog(item: VaultItem) {
        val folders = VaultLogic.listFolders(vaultDir)
        val targets = mutableListOf<Pair<String, File>>()
        if (currentFolder != null) {
            targets.add(getString(R.string.vault_main_vault) to vaultDir)
        }
        folders.filter { it.dir != currentDir }
            .forEach { targets.add(it.name to it.dir) }
        if (targets.isEmpty()) {
            Toast.makeText(this, R.string.vault_create_folder_title, Toast.LENGTH_LONG).show()
            if (currentFolder == null) showCreateFolderDialog()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_move_to_folder)
            .setItems(targets.map { it.first }.toTypedArray()) { _, which ->
                val moved = VaultLogic.moveFile(item.file, targets[which].second)
                refresh()
                Toast.makeText(
                    this,
                    if (moved != null) R.string.vault_moved else R.string.vault_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun displayName(file: File): String =
        file.name.substringAfter('_', file.name)

    private fun isVideoFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in VIDEO_EXTENSIONS
    }

    private fun openItem(item: VaultItem) {
        if (item.isVideo) {
            val videos = items.filter { it.isVideo }
            val index = videos.indexOf(item).coerceAtLeast(0)
            pickerOpen = true // returning from player should not re-lock mid-flow
            startActivity(
                Intent(this, PlayerActivity::class.java).apply {
                    putExtra(
                        PlayerActivity.EXTRA_URIS,
                        videos.map { Uri.fromFile(it.file).toString() }.toTypedArray()
                    )
                    putExtra(
                        PlayerActivity.EXTRA_TITLES,
                        videos.map { it.displayName }.toTypedArray()
                    )
                    putExtra(PlayerActivity.EXTRA_INDEX, index)
                    putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_VIDEO)
                }
            )
        } else {
            pickerOpen = true
            startActivity(
                Intent(this, PhotoViewActivity::class.java)
                    .putExtra(PhotoViewActivity.EXTRA_PATH, item.file.absolutePath)
            )
        }
    }

    private fun showItemMenu(item: VaultItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.vault_item_menu, popup.menu)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.menu_move -> { showMoveDialog(item); true }
                R.id.menu_restore -> { restore(item); true }
                R.id.menu_delete -> { confirmDelete(item); true }
                else -> false
            }
        }
        popup.show()
    }

    // ----- Import -----

    private fun importItems(uris: List<Uri>) {
        // Import into the folder that is open right now (or the main vault).
        val targetDir = currentDir
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            var imported = 0
            for (uri in uris) {
                try {
                    val name = queryDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
                    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(targetDir, "${System.currentTimeMillis()}_$safe")
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    } ?: continue
                    if (dest.length() > 0) imported++ else dest.delete()
                } catch (e: Exception) {
                    // Skip unreadable items, keep importing the rest.
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                refresh()
                if (imported > 0) {
                    Toast.makeText(
                        this, getString(R.string.vault_added, imported), Toast.LENGTH_SHORT
                    ).show()
                    offerRemoveOriginals(uris)
                } else {
                    Toast.makeText(this, R.string.vault_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0)
            }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun offerRemoveOriginals(uris: List<Uri>) {
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_remove_originals_title)
            .setMessage(R.string.vault_remove_originals_msg)
            .setPositiveButton(R.string.vault_remove) { _, _ -> removeOriginals(uris) }
            .setNegativeButton(R.string.vault_keep, null)
            .show()
    }

    private fun removeOriginals(uris: List<Uri>) {
        pickerOpen = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createTrashRequest(contentResolver, uris, true)
                trashLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } else {
                executor.execute {
                    uris.forEach { uri ->
                        try { contentResolver.delete(uri, null, null) } catch (e: Exception) { }
                    }
                }
            }
        } catch (e: Exception) {
            // Originals stay in the gallery; vault copies are unaffected.
            Toast.makeText(this, R.string.vault_failed, Toast.LENGTH_LONG).show()
        }
    }

    // ----- Restore / delete -----

    private fun restore(item: VaultItem) {
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            val ok = try {
                restoreToGallery(item)
            } catch (e: Exception) {
                false
            }
            if (ok) item.file.delete()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                refresh()
                Toast.makeText(
                    this,
                    if (ok) R.string.vault_restored else R.string.vault_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun restoreToGallery(item: VaultItem): Boolean {
        val mime = mimeFor(item.displayName, item.isVideo)
        val collection = if (item.isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (item.isVideo) {
                        Environment.DIRECTORY_MOVIES + "/NSPlayer"
                    } else {
                        Environment.DIRECTORY_PICTURES + "/NSPlayer"
                    }
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(collection, values) ?: return false
        val copied = contentResolver.openOutputStream(uri)?.use { output ->
            item.file.inputStream().use { it.copyTo(output) }
            true
        } ?: false
        if (!copied) {
            contentResolver.delete(uri, null, null)
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        }
        return true
    }

    private fun mimeFor(name: String, isVideo: Boolean): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            else -> if (isVideo) "video/*" else "image/*"
        }

    private fun confirmDelete(item: VaultItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_delete_title)
            .setMessage(getString(R.string.vault_delete_msg, item.displayName))
            .setPositiveButton(R.string.vault_delete) { _, _ ->
                item.file.delete()
                refresh()
                Toast.makeText(this, R.string.vault_deleted, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private val VIDEO_EXTENSIONS =
            setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv")
    }
}
