package com.asazex.player

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.data.FileTransferManager
import com.asazex.player.data.TransferClipboard
import com.asazex.player.data.TransferDestination
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.ui.TransferController
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.MovePickerLogic
import com.asazex.player.util.VaultLogic
import java.io.File
import java.util.concurrent.Executors

/**
 * v3.9 Move/Copy destination screen, reference-video system:
 * back + "Move"/"Copy" + X, grey "1 item selected" strip,
 * "Phone Storage" breadcrumb that navigates into sub-folders,
 * flat folder rows with sub-folder counts, "No Folders" empty
 * state, CREATE (new folder) and the big blue MOVE HERE /
 * COPY HERE button. Privacy is a top-level entry beside the
 * gallery folders. The paste itself (verified copy, CUT source
 * deleted only after verification, progress dialog, toast) runs
 * through [TransferController] in MX style.
 */
class MoveCopyActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var transferController: TransferController

    private var mode: FileTransferLogic.Mode = FileTransferLogic.Mode.CUT
    private var sourceLabel: String = MovePickerLogic.ROOT_LABEL

    /** Where the picker is looking: gallery path or Privacy folder. */
    private sealed class Location {
        data class Gallery(val path: String) : Location()
        /** null folder = Privacy root. */
        data class Privacy(val folderName: String?) : Location()
    }

    private var location: Location = Location.Gallery("")
    private var galleryPaths: List<String> = emptyList()
    private var vaultFolderNames: List<String> = emptyList()
    private var hasVaultAccount: Boolean = false
    private var loaded: Boolean = false
    private var pasting: Boolean = false

    private val vaultRoot: File get() = File(filesDir, "vault")

    private lateinit var titleView: TextView
    private lateinit var stripView: TextView
    private lateinit var breadcrumbView: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var progressView: View
    private lateinit var hereButton: TextView

    private data class Row(
        val name: String,
        val subtitle: String,
        val isPrivacy: Boolean,
        val onOpen: () -> Unit
    )

    private var rows: List<Row> = emptyList()

    private val adapter = object : RecyclerView.Adapter<RowHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_move_folder, parent, false)
            return RowHolder(view)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val row = rows[position]
            holder.name.text = row.name
            holder.count.text = row.subtitle
            holder.icon.setImageResource(
                if (row.isPrivacy) R.drawable.ic_home_privacy
                else R.drawable.ic_folder_flat
            )
            holder.itemView.setOnClickListener { row.onOpen() }
        }

        override fun getItemCount(): Int = rows.size
    }

    private class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.folderIcon)
        val name: TextView = view.findViewById(R.id.folderName)
        val count: TextView = view.findViewById(R.id.folderCount)
    }

    private val transferDeleteLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            transferController.onDeleteConsentResult(
                result.resultCode == Activity.RESULT_OK
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_move_copy)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )

        mode = TransferClipboard.mode ?: FileTransferLogic.Mode.CUT
        sourceLabel = intent.getStringExtra(EXTRA_SOURCE_LABEL)
            ?.takeIf { it.isNotBlank() } ?: MovePickerLogic.ROOT_LABEL
        if (!TransferClipboard.hasItems) {
            finish()
            return
        }

        titleView = findViewById(R.id.moveTitle)
        stripView = findViewById(R.id.moveItemStrip)
        breadcrumbView = findViewById(R.id.moveBreadcrumb)
        recycler = findViewById(R.id.moveRecycler)
        emptyView = findViewById(R.id.moveEmpty)
        progressView = findViewById(R.id.moveProgress)
        hereButton = findViewById(R.id.moveHereButton)

        titleView.text = MovePickerLogic.screenTitle(mode)
        stripView.text = MovePickerLogic.itemStrip(TransferClipboard.items.size)
        hereButton.text = MovePickerLogic.actionButton(mode)

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
        recycler.setHasFixedSize(true)
        recycler.itemAnimator = null

        transferController = TransferController(
            activity = this,
            executor = executor,
            launchDeleteConsent = { sender ->
                transferDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            currentDestination = { null },
            onChanged = { }
        )

        findViewById<View>(R.id.moveBack).setOnClickListener { goUpOrFinish() }
        findViewById<View>(R.id.moveClose).setOnClickListener { if (!pasting) finish() }
        findViewById<View>(R.id.moveCreate).setOnClickListener { createFolder() }
        hereButton.setOnClickListener { pasteHere() }
        onBackPressedDispatcher.addCallback(
            this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = goUpOrFinish()
            }
        )

        loadFolders()
        render()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    /** Folder lists load off the main thread; gallery list is cached. */
    private fun loadFolders() {
        progressView.visibility = View.VISIBLE
        executor.execute {
            val manager = FileTransferManager(this)
            val paths = manager.galleryFolders()
            val account = VaultAccountStore(this).hasAccount
            val vaultNames = if (account) {
                VaultLogic.listFolders(vaultRoot).map { it.name }
            } else {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                galleryPaths = paths
                hasVaultAccount = account
                vaultFolderNames = vaultNames
                loaded = true
                progressView.visibility = View.GONE
                render()
            }
        }
    }

    private fun render() {
        renderBreadcrumb()
        rows = when (val loc = location) {
            is Location.Gallery -> {
                val children = MovePickerLogic.childrenOf(galleryPaths, loc.path)
                    .map { node ->
                        Row(
                            name = node.name,
                            subtitle = MovePickerLogic.subfolderLabel(
                                node.subfolderCount
                            ),
                            isPrivacy = false,
                            onOpen = {
                                location = Location.Gallery(node.path)
                                render()
                            }
                        )
                    }
                if (loc.path.isEmpty()) {
                    // Privacy sits beside the gallery folders at root.
                    val privacyRow = Row(
                        name = MovePickerLogic.PRIVACY_LABEL,
                        subtitle = if (hasVaultAccount) {
                            MovePickerLogic.subfolderLabel(vaultFolderNames.size)
                        } else {
                            "আগে Privacy অ্যাকাউন্ট খুলুন"
                        },
                        isPrivacy = true,
                        onOpen = {
                            if (hasVaultAccount) {
                                location = Location.Privacy(null)
                                render()
                            } else {
                                Toast.makeText(
                                    this,
                                    "আগে Privacy খুলে অ্যাকাউন্ট তৈরি করুন, " +
                                        "তারপর এখানে রাখা যাবে।",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                    listOf(privacyRow) + children
                } else {
                    children
                }
            }
            is Location.Privacy -> {
                if (loc.folderName == null) {
                    vaultFolderNames.sortedBy { it.lowercase() }.map { name ->
                        Row(
                            name = name,
                            subtitle = MovePickerLogic.subfolderLabel(0),
                            isPrivacy = false,
                            onOpen = {
                                location = Location.Privacy(name)
                                render()
                            }
                        )
                    }
                } else {
                    emptyList()
                }
            }
        }
        adapter.notifyDataSetChanged()
        emptyView.visibility =
            if (loaded && rows.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun renderBreadcrumb() {
        breadcrumbView.removeAllViews()
        val crumbs: List<Pair<String, () -> Unit>> = when (val loc = location) {
            is Location.Gallery ->
                MovePickerLogic.breadcrumb(loc.path).map { crumb ->
                    crumb.label to {
                        location = Location.Gallery(crumb.path)
                        render()
                    }
                }
            is Location.Privacy -> {
                val list = mutableListOf<Pair<String, () -> Unit>>(
                    MovePickerLogic.ROOT_LABEL to {
                        location = Location.Gallery("")
                        render()
                    },
                    MovePickerLogic.PRIVACY_LABEL to {
                        location = Location.Privacy(null)
                        render()
                    }
                )
                loc.folderName?.let { name ->
                    list.add(name to {
                        location = Location.Privacy(name)
                        render()
                    })
                }
                list
            }
        }
        crumbs.forEachIndexed { index, (label, action) ->
            if (index > 0) {
                breadcrumbView.addView(TextView(this).apply {
                    text = " > "
                    setTextColor(Color.parseColor("#8B98A8"))
                    textSize = 15f
                })
            }
            val isLast = index == crumbs.lastIndex
            breadcrumbView.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTypeface(
                    typeface,
                    if (isLast) android.graphics.Typeface.BOLD
                    else android.graphics.Typeface.NORMAL
                )
                // Reference: the storage crumb is blue.
                setTextColor(
                    Color.parseColor(if (index == 0) "#4FC3F7" else "#E8EEF4")
                )
                setPadding(dp(2), dp(6), dp(2), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            })
        }
    }

    private fun goUpOrFinish() {
        if (pasting) return
        when (val loc = location) {
            is Location.Gallery -> {
                if (loc.path.isEmpty()) {
                    finish()
                } else {
                    location = Location.Gallery(
                        MovePickerLogic.parentPath(loc.path)
                    )
                    render()
                }
            }
            is Location.Privacy -> {
                location = if (loc.folderName != null) {
                    Location.Privacy(null)
                } else {
                    Location.Gallery("")
                }
                render()
            }
        }
    }

    private fun createFolder() {
        if (pasting) return
        val input = EditText(this).apply {
            hint = "ফোল্ডারের নাম"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("নতুন ফোল্ডার")
            .setView(input)
            .setPositiveButton("CREATE") { _, _ ->
                val name = VaultLogic.sanitizeFolderName(input.text?.toString())
                if (name == null) {
                    Toast.makeText(
                        this, "ফোল্ডারের নাম ঠিক নয়", Toast.LENGTH_LONG
                    ).show()
                    return@setPositiveButton
                }
                when (val loc = location) {
                    is Location.Gallery -> {
                        // Gallery folders materialise on paste (MediaStore
                        // has no empty folders); navigate into the new
                        // path so MOVE HERE lands there.
                        val path = MovePickerLogic.joinPath(loc.path, name)
                        if (path !in galleryPaths) {
                            galleryPaths = galleryPaths + path
                        }
                        location = Location.Gallery(path)
                        render()
                    }
                    is Location.Privacy -> {
                        if (loc.folderName != null) {
                            Toast.makeText(
                                this,
                                "Privacy ফোল্ডারের ভেতরে আর ফোল্ডার হয় না",
                                Toast.LENGTH_LONG
                            ).show()
                            return@setPositiveButton
                        }
                        when (val result = VaultLogic.createFolder(vaultRoot, name)) {
                            is VaultLogic.FolderResult.Ok -> {
                                vaultFolderNames = vaultFolderNames + result.folder.name
                                location = Location.Privacy(result.folder.name)
                                render()
                            }
                            VaultLogic.FolderResult.Duplicate -> {
                                location = Location.Privacy(name)
                                render()
                            }
                            else -> Toast.makeText(
                                this, "ফোল্ডারের নাম ঠিক নয়", Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    private fun pasteHere() {
        if (pasting || !TransferClipboard.hasItems) return
        val destination: TransferDestination = when (val loc = location) {
            is Location.Gallery -> {
                if (loc.path.isEmpty()) {
                    Toast.makeText(
                        this,
                        "একটা ফোল্ডার বেছে নিন, তারপর ${MovePickerLogic.actionButton(mode)} চাপুন",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                TransferDestination.Gallery(
                    loc.path, MovePickerLogic.folderName(loc.path)
                )
            }
            is Location.Privacy -> {
                if (!hasVaultAccount) {
                    Toast.makeText(
                        this, "আগে Privacy অ্যাকাউন্ট খুলুন", Toast.LENGTH_LONG
                    ).show()
                    return
                }
                val dir = loc.folderName?.let { name ->
                    VaultLogic.folderDir(vaultRoot, name)
                } ?: vaultRoot.apply { mkdirs() }
                TransferDestination.Vault(
                    dir,
                    loc.folderName?.let { "Privacy/$it" } ?: "Privacy"
                )
            }
        }
        pasting = true
        hereButton.isEnabled = false
        hereButton.alpha = 0.5f
        transferController.pasteTo(
            destination,
            mxStyle = true,
            sourceLabel = sourceLabel
        ) {
            // Clean finish shows the toast; partial shows the summary
            // dialog first. Either way the picker closes after it.
            if (!isDestroyed) finish()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_SOURCE_LABEL = "source_label"
    }
}
