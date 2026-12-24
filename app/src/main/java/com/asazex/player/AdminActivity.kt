package com.asazex.player

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.data.AdminSyncClient
import com.asazex.player.data.AdminSyncManager
import com.asazex.player.data.AdminSyncStore
import com.asazex.player.data.VaultAccountStore
import android.content.Intent
import com.asazex.player.util.AdminSyncLogic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Admin Panel (v2.4), single-admin registry model: every phone has its OWN
 * vault Gmail. After the user accepts the Bengali consent notice on a
 * phone, that phone registers its metadata (model, vault Gmail, folder/file
 * names+counts) in the owner's registry. Only the admin account (signed in
 * here on the owner's main phone, or the web panel) can list/read all
 * phones. No password/hash/file content ever leaves a phone. UI is built
 * in code so the manual build needs no extra ViewBinding class.
 */
class AdminActivity : AppCompatActivity() {

    private lateinit var store: AdminSyncStore
    private lateinit var root: LinearLayout
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AdminSyncStore(this)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        scroll.addView(root)
        setContentView(scroll)
        render()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun render() {
        root.removeAllViews()
        root.addView(title(getString(R.string.admin_title)))
        root.addView(body(getString(R.string.admin_explain)))
        if (!store.configReady) {
            renderSetup()
            return
        }
        renderThisPhone()
        renderAdmin()
    }

    // ----- States -----

    private fun renderSetup() {
        root.addView(section(getString(R.string.admin_setup_needed)))
        root.addView(body(getString(R.string.admin_setup_steps)))
        val apiKey = input(getString(R.string.admin_api_key_hint), store.apiKey)
        val projectId = input(getString(R.string.admin_project_hint), store.projectId)
        root.addView(apiKey)
        root.addView(projectId)
        root.addView(button(getString(R.string.admin_save_setup)) {
            store.saveConfig(apiKey.text.toString(), projectId.text.toString())
            if (store.configReady) {
                toast("Saved. সেভ হয়েছে।")
                render()
            } else {
                toast("API key / project id ঠিকমতো দিন।")
            }
        })
    }

    /** This phone: consent to register in the admin registry. No admin
     *  Gmail is typed here — the phone uses its own vault Gmail. */
    private fun renderThisPhone() {
        root.addView(section(getString(R.string.admin_this_phone)))
        val vaultEmail = VaultAccountStore(this).email
        if (vaultEmail.isNullOrEmpty()) {
            root.addView(body(getString(R.string.admin_need_vault_first)))
            root.addView(button(getString(R.string.admin_open_privacy)) {
                startActivity(Intent(this, VaultActivity::class.java))
            })
            return
        }
        root.addView(body("Privacy Gmail: $vaultEmail\n" +
            "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"))
        if (!store.consented) {
            root.addView(body(getString(R.string.admin_consent_notice)))
            root.addView(button(getString(R.string.admin_consent_accept)) {
                store.consented = true
                syncNow()
            })
        } else {
            root.addView(body(getString(R.string.admin_consented) +
                "\nLast sync: ${formatTime(store.lastSyncMs)}"))
            root.addView(button(getString(R.string.admin_sync_now)) { syncNow() })
            root.addView(button(getString(R.string.admin_disconnect)) {
                confirmDisconnect(deleteServerData = false)
            })
            root.addView(button(getString(R.string.admin_disconnect_delete)) {
                confirmDisconnect(deleteServerData = true)
            })
        }
    }

    /** Admin login: only needed on the owner's main phone. */
    private fun renderAdmin() {
        root.addView(section(getString(R.string.admin_login_title)))
        if (!store.adminSignedIn) {
            root.addView(body(getString(R.string.admin_login_note)))
            val email = input(getString(R.string.vault_email_hint), "")
            email.inputType =
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            val password = input(getString(R.string.vault_password_only_hint), "")
            password.inputType =
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            root.addView(email)
            root.addView(password)
            root.addView(button(getString(R.string.admin_sign_in)) {
                authenticate(email.text.toString(), password.text.toString(), signUp = false)
            })
            root.addView(button(getString(R.string.admin_create_account)) {
                authenticate(email.text.toString(), password.text.toString(), signUp = true)
            })
            root.addView(body(getString(R.string.admin_change_setup)))
            root.addView(button(getString(R.string.admin_edit_setup)) {
                store.saveConfig("", "")
                render()
            })
        } else {
            root.addView(body("Admin: ${store.adminEmail ?: ""}"))
            val uidView = body(getString(R.string.admin_uid_note) + "\n" + (store.adminUid ?: ""))
            uidView.setTextIsSelectable(true)
            root.addView(uidView)
            root.addView(button(getString(R.string.admin_refresh_devices)) { loadDevices() })
            root.addView(button(getString(R.string.admin_sign_out)) {
                store.signOutAdmin()
                render()
            })
            val listTitle = section(getString(R.string.admin_my_phones))
            listTitle.tag = TAG_DEVICE_LIST_TITLE
            root.addView(listTitle)
            loadDevices()
        }
    }

    // ----- Actions -----

    private fun authenticate(email: String, password: String, signUp: Boolean) {
        if (email.isBlank() || password.length < 6) {
            toast("Gmail আর কমপক্ষে ৬ অক্ষরের পাসওয়ার্ড দিন।")
            return
        }
        toast("Please wait… অপেক্ষা করুন…")
        executor.execute {
            try {
                val client = AdminSyncClient(store.apiKey, store.projectId)
                val auth = if (signUp) client.signUp(email, password)
                else client.signIn(email, password)
                store.saveAdminAuth(auth, email)
                runOnUiThread {
                    toast("Admin signed in. অ্যাডমিন লগইন হয়েছে।")
                    render()
                }
            } catch (e: Exception) {
                runOnUiThread { toast(e.message ?: "Failed. আবার চেষ্টা করুন।") }
            }
        }
    }

    private fun syncNow() {
        toast("Syncing… সিঙ্ক হচ্ছে…")
        executor.execute {
            val status = try {
                AdminSyncManager.syncNow(this)
            } catch (e: Exception) {
                e.message ?: "Sync failed. আবার চেষ্টা করুন।"
            }
            runOnUiThread {
                toast(status)
                render()
            }
        }
    }

    private fun confirmDisconnect(deleteServerData: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_disconnect)
            .setMessage(
                if (deleteServerData) R.string.admin_disconnect_delete_msg
                else R.string.admin_disconnect_msg
            )
            .setPositiveButton(R.string.admin_disconnect) { _, _ ->
                executor.execute {
                    AdminSyncManager.disconnect(this, deleteServerData)
                    runOnUiThread {
                        toast("Disconnected. সংযোগ বন্ধ হয়েছে।")
                        render()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun loadDevices() {
        if (!store.adminSignedIn) return
        executor.execute {
            try {
                val client = AdminSyncClient(store.apiKey, store.projectId)
                val token = AdminSyncManager.validAdminToken(store, client)
                val devices = client.listDevices(token)
                runOnUiThread { showDevices(devices) }
            } catch (e: Exception) {
                runOnUiThread {
                    showDeviceMessage(e.message ?: "Could not load phones.")
                }
            }
        }
    }

    private fun showDevices(devices: List<AdminSyncLogic.DeviceSummary>) {
        clearBelowDeviceTitle()
        if (devices.isEmpty()) {
            root.addView(body(getString(R.string.admin_no_phones)))
            return
        }
        for (device in devices) {
            val isThis = device.deviceId == store.deviceId
            val label = buildString {
                append(if (isThis) "📱 " else "📱 ")
                append(device.manufacturer).append(' ').append(device.model)
                if (isThis) append(" (this phone / এই ফোন)")
                append("\nAndroid ").append(device.androidVersion)
                append(" • NS. Player v").append(device.appVersion)
                append("\nPrivacy Gmail: ")
                append(device.vaultEmail.ifEmpty { "—" })
                append("\nPrivacy: ").append(device.vaultFolderCount).append(" folders, ")
                append(device.vaultFileCount).append(" files")
                append(" • Gallery videos: ").append(device.galleryVideoCount)
                append(" • Photos: ").append(device.galleryPhotoCount)
                append("\nLast seen: ").append(formatTime(device.lastSeenMs))
            }
            root.addView(button(label) { loadDeviceDetail(device) })
        }
    }

    private fun showDeviceMessage(message: String) {
        clearBelowDeviceTitle()
        root.addView(body(message))
    }

    private fun clearBelowDeviceTitle() {
        val index = (0 until root.childCount).firstOrNull {
            root.getChildAt(it).tag == TAG_DEVICE_LIST_TITLE
        } ?: return
        while (root.childCount > index + 1) root.removeViewAt(root.childCount - 1)
    }

    private fun loadDeviceDetail(device: AdminSyncLogic.DeviceSummary) {
        toast("Loading… লোড হচ্ছে…")
        executor.execute {
            try {
                val client = AdminSyncClient(store.apiKey, store.projectId)
                val token = AdminSyncManager.validAdminToken(store, client)
                val detail = client.getDevice(token, device.docId.ifEmpty { device.deviceId })
                runOnUiThread {
                    if (detail == null) toast("No data for this phone yet.")
                    else showDeviceDetail(detail)
                }
            } catch (e: Exception) {
                runOnUiThread { toast(e.message ?: "Failed. আবার চেষ্টা করুন।") }
            }
        }
    }

    private fun showDeviceDetail(detail: AdminSyncLogic.DeviceDetail) {
        clearBelowDeviceTitle()
        val s = detail.summary
        root.addView(section("${s.manufacturer} ${s.model}"))
        root.addView(
            body(
                "Privacy Gmail: ${s.vaultEmail.ifEmpty { "—" }}\n" +
                    "Last seen: ${formatTime(s.lastSeenMs)}\n" +
                    getString(R.string.admin_metadata_note)
            )
        )
        root.addView(section("Privacy folders (${detail.vaultFolders.size})"))
        if (detail.vaultFolders.isEmpty()) root.addView(body("—"))
        for (folder in detail.vaultFolders) {
            root.addView(body("📁 ${folder.name} (${folder.fileCount})"))
        }
        root.addView(section("Privacy files (${detail.vaultFiles.size})"))
        if (detail.vaultFiles.isEmpty()) root.addView(body("—"))
        for (file in detail.vaultFiles) root.addView(body(fileLine(file)))
        root.addView(section("Gallery folders (${detail.galleryFolders.size})"))
        if (detail.galleryFolders.isEmpty()) root.addView(body("—"))
        for (folder in detail.galleryFolders) {
            root.addView(body("📁 ${folder.name} (${folder.fileCount})"))
        }
        root.addView(section("Gallery videos (${detail.galleryFiles.size})"))
        if (detail.galleryFiles.isEmpty()) root.addView(body("—"))
        for (file in detail.galleryFiles) root.addView(body(fileLine(file)))
        root.addView(section("Photo folders (${detail.photoFolders.size})"))
        if (detail.photoFolders.isEmpty()) root.addView(body("—"))
        for (folder in detail.photoFolders) {
            root.addView(body("📁 ${folder.name} (${folder.fileCount})"))
        }
        root.addView(section("Photos (${detail.photoFiles.size})"))
        if (detail.photoFiles.isEmpty()) root.addView(body("—"))
        for (file in detail.photoFiles) root.addView(body(fileLine(file)))
        root.addView(button(getString(R.string.admin_back_to_phones)) { loadDevices() })
    }

    // ----- Small UI helpers -----

    private fun fileLine(f: AdminSyncLogic.FileMeta): String {
        val icon = if (f.type == "photo") "🖼" else "🎬"
        val folder = if (f.folder.isEmpty()) "" else " • ${f.folder}"
        return "$icon ${f.name}$folder\n   ${formatSize(f.sizeBytes)} • ${formatTime(f.modifiedMs)}"
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
        else -> "$bytes B"
    }

    private fun formatTime(ms: Long): String =
        if (ms <= 0) "never" else SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US)
            .format(Date(ms))

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 24f
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(8))
    }

    private fun section(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTextColor(Color.parseColor("#55A7FF"))
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.parseColor("#D7E1EA"))
        setPadding(0, dp(2), 0, dp(6))
    }

    private fun input(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#8A97A5"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG_DEVICE_LIST_TITLE = "deviceListTitle"
    }
}
