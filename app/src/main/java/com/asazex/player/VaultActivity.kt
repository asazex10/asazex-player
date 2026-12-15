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
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.databinding.ActivityVaultBinding
import com.asazex.player.model.VaultItem
import com.asazex.player.ui.VaultAdapter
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

    private val adapter = VaultAdapter(
        onClick = { item -> openItem(item) },
        onMenu = { item, anchor -> showItemMenu(item, anchor) }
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
        binding.vaultBack.setOnClickListener { finish() }
        binding.lockButton.setOnClickListener { lock() }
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
        binding.authContainer.visibility = View.VISIBLE
        binding.vaultContainer.visibility = View.GONE
        binding.addButton.visibility = View.GONE
        binding.authError.visibility = View.GONE
        binding.passwordInput.text?.clear()
        binding.confirmInput.text?.clear()
        if (account.hasAccount) {
            binding.authTitle.setText(R.string.vault_login_title)
            binding.authButton.setText(R.string.vault_login)
            binding.confirmInput.visibility = View.GONE
            account.email?.let { binding.emailInput.setText(it) }
        } else {
            binding.authTitle.setText(R.string.vault_register_title)
            binding.authButton.setText(R.string.vault_create_account)
            binding.confirmInput.visibility = View.VISIBLE
        }
    }

    private fun submitAuth() {
        val email = binding.emailInput.text?.toString()?.trim().orEmpty()
        val password = binding.passwordInput.text?.toString().orEmpty()
        when {
            !Patterns.EMAIL_ADDRESS.matcher(email).matches() ->
                showError(getString(R.string.vault_invalid_email))
            password.length < 6 ->
                showError(getString(R.string.vault_short_password))
            account.hasAccount -> {
                if (account.verify(email, password)) unlock()
                else showError(getString(R.string.vault_wrong_login))
            }
            else -> {
                val confirm = binding.confirmInput.text?.toString().orEmpty()
                if (password != confirm) {
                    showError(getString(R.string.vault_password_mismatch))
                } else {
                    account.register(email, password)
                    unlock()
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
        adapter.submitList(items)
        showAuth()
    }

    // ----- Vault contents -----

    private fun refresh() {
        val files = vaultDir.listFiles()?.filter { it.isFile } ?: emptyList()
        items = files.map { file ->
            VaultItem(file, displayName(file), isVideoFile(file.name))
        }.sortedByDescending { it.file.lastModified() }
        adapter.submitList(items)
        binding.vaultEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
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
                R.id.menu_restore -> { restore(item); true }
                R.id.menu_delete -> { confirmDelete(item); true }
                else -> false
            }
        }
        popup.show()
    }

    // ----- Import -----

    private fun importItems(uris: List<Uri>) {
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            var imported = 0
            for (uri in uris) {
                try {
                    val name = queryDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
                    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(vaultDir, "${System.currentTimeMillis()}_$safe")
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
