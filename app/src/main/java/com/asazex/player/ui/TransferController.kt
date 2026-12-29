package com.asazex.player.ui

import android.app.Activity
import android.content.IntentSender
import android.graphics.Color
import android.os.Build
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.asazex.player.data.FileTransferManager
import com.asazex.player.data.TransferClipboard
import com.asazex.player.data.TransferDestination
import com.asazex.player.data.TransferItem
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.VaultLogic
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v3.8 Copy/Cut/Paste UI shared by MainActivity (video folders,
 * video list, Photos, Music) and VaultActivity (Privacy):
 *  - selection bar: count + সব সিলেক্ট + কপি + কাট + close,
 *  - paste bar: appears wherever the clipboard has files, with
 *    "পেস্ট এখানে", "ফোল্ডার বেছে পেস্ট" and a clear (✕) button,
 *  - destination picker: gallery folders + Privacy folders +
 *    new-folder choices,
 *  - conflict dialog (নতুন নাম / বাদ দাও / বদলে দাও), progress
 *    dialog with "n of total" + Cancel.
 * All labels Bengali. The paste itself runs on [executor]; a CUT
 * source is deleted only after its copy verified, gallery sources
 * through the system delete consent launched by the host activity.
 */
class TransferController(
    private val activity: Activity,
    private val executor: ExecutorService,
    private val launchDeleteConsent: (IntentSender) -> Unit,
    private val currentDestination: () -> TransferDestination?,
    private val onChanged: () -> Unit
) {
    private val manager = FileTransferManager(activity)
    private val vaultRoot: File get() = File(activity.filesDir, "vault")

    private var pasteBar: LinearLayout? = null
    private var pasteLabel: TextView? = null
    private var pasteHereButton: TextView? = null
    private var selectionBar: LinearLayout? = null
    private var selectionLabel: TextView? = null

    private val cancelFlag = AtomicBoolean(false)
    private var pasting = false
    // CUT gallery sources waiting for the system consent result.
    private var pendingConsentItems: List<TransferItem> = emptyList()
    private var pendingSummary: String = ""

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun barButton(text: String, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** Add the (hidden) bars to the activity root FrameLayout. */
    fun attach(root: FrameLayout) {
        val paste = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#123A5F"))
            setPadding(dp(12), dp(4), dp(4), dp(4))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { bottomMargin = dp(84) }
        }
        pasteLabel = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        pasteHereButton = barButton("পেস্ট এখানে") {
            currentDestination()?.let { pasteTo(it) }
                ?: showDestinationPicker()
        }
        paste.addView(pasteLabel)
        paste.addView(pasteHereButton)
        paste.addView(barButton("ফোল্ডার বেছে পেস্ট") { showDestinationPicker() })
        paste.addView(barButton("✕") {
            TransferClipboard.clear()
            refreshPasteBar()
            toast("কপি/কাট বাতিল করা হয়েছে")
        })
        root.addView(paste)
        pasteBar = paste

        val selection = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#123A5F"))
            setPadding(dp(12), dp(4), dp(4), dp(4))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        selectionLabel = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        selection.addView(selectionLabel)
        root.addView(selection)
        selectionBar = selection
        refreshPasteBar()
    }

    // ----- Selection bar -----

    fun showSelection(
        count: Int,
        onSelectAll: () -> Unit,
        onCopy: () -> Unit,
        onCut: () -> Unit,
        onClose: () -> Unit
    ) {
        val bar = selectionBar ?: return
        // Rebuild buttons each time so callbacks stay current.
        while (bar.childCount > 1) bar.removeViewAt(1)
        selectionLabel?.text = "${count}টি সিলেক্ট হয়েছে"
        bar.addView(barButton("সব সিলেক্ট") { onSelectAll() })
        bar.addView(barButton("কপি") { onCopy() })
        bar.addView(barButton("কাট") { onCut() })
        bar.addView(barButton("✕") { onClose() })
        bar.visibility = View.VISIBLE
        pasteBar?.visibility = View.GONE
    }

    fun hideSelection() {
        selectionBar?.visibility = View.GONE
        refreshPasteBar()
    }

    val selectionVisible: Boolean
        get() = selectionBar?.visibility == View.VISIBLE

    // ----- Clipboard entry points -----

    fun startCopyCut(mode: FileTransferLogic.Mode, items: List<TransferItem>) {
        if (items.isEmpty()) {
            toast("আগে ফাইল সিলেক্ট করুন")
            return
        }
        TransferClipboard.set(mode, items)
        hideSelection()
        refreshPasteBar()
        val verb = if (mode == FileTransferLogic.Mode.COPY) "কপি" else "কাট"
        toast(
            "${items.size}টি ফাইল $verb করা হয়েছে। " +
                "যে ফোল্ডারে রাখতে চান সেখানে গিয়ে পেস্ট চাপুন।"
        )
    }

    fun refreshPasteBar() {
        val bar = pasteBar ?: return
        if (!TransferClipboard.hasItems || pasting || selectionVisible) {
            bar.visibility = View.GONE
            return
        }
        val mode = TransferClipboard.mode
        val verb = if (mode == FileTransferLogic.Mode.COPY) "কপি" else "কাট"
        pasteLabel?.text =
            "$verb: ${TransferClipboard.items.size}টি ফাইল"
        pasteHereButton?.visibility =
            if (currentDestination() != null) View.VISIBLE else View.GONE
        bar.visibility = View.VISIBLE
    }

    fun hidePasteBar() {
        pasteBar?.visibility = View.GONE
    }

    // ----- Destination picker -----

    fun showDestinationPicker() {
        if (!TransferClipboard.hasItems) return
        val loading = AlertDialog.Builder(activity)
            .setTitle("কোথায় পেস্ট করবেন?")
            .setMessage("ফোল্ডারের তালিকা আসছে…")
            .setNegativeButton("বাতিল", null)
            .create()
        loading.show()
        executor.execute {
            val gallery = manager.galleryFolders()
            val vaultFolders = if (VaultAccountStore(activity).hasAccount) {
                VaultLogic.listFolders(vaultRoot)
            } else {
                emptyList()
            }
            val hasVaultAccount = VaultAccountStore(activity).hasAccount
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                loading.dismiss()
                val labels = mutableListOf<String>()
                val actions = mutableListOf<() -> Unit>()
                gallery.forEach { path ->
                    labels.add("📁 $path")
                    actions.add {
                        pasteTo(
                            TransferDestination.Gallery(
                                path, path.substringAfterLast('/')
                            )
                        )
                    }
                }
                if (hasVaultAccount) {
                    labels.add("🔒 Privacy (মূল ফোল্ডার)")
                    actions.add {
                        pasteTo(
                            TransferDestination.Vault(
                                vaultRoot.apply { mkdirs() }, "Privacy"
                            )
                        )
                    }
                    vaultFolders.forEach { folder ->
                        labels.add("🔒 Privacy / ${folder.name}")
                        actions.add {
                            pasteTo(
                                TransferDestination.Vault(
                                    folder.dir, "Privacy/${folder.name}"
                                )
                            )
                        }
                    }
                } else {
                    labels.add("🔒 Privacy (আগে অ্যাকাউন্ট খুলুন)")
                    actions.add {
                        toast("আগে Privacy খুলে অ্যাকাউন্ট তৈরি করুন, তারপর এখানে পেস্ট করা যাবে।")
                    }
                }
                labels.add("➕ গ্যালারিতে নতুন ফোল্ডার")
                actions.add { showNewGalleryFolderDialog() }
                if (hasVaultAccount) {
                    labels.add("➕ Privacy-তে নতুন ফোল্ডার")
                    actions.add { showNewVaultFolderDialog() }
                }
                AlertDialog.Builder(activity)
                    .setTitle("কোথায় পেস্ট করবেন?")
                    .setItems(labels.toTypedArray()) { _, which ->
                        actions[which]()
                    }
                    .setNegativeButton("বাতিল", null)
                    .show()
            }
        }
    }

    private fun showNewGalleryFolderDialog() {
        val bases = listOf("Movies", "Pictures", "Music", "Download", "DCIM")
        AlertDialog.Builder(activity)
            .setTitle("নতুন ফোল্ডার কোথায় হবে?")
            .setItems(bases.toTypedArray()) { _, which ->
                val input = EditText(activity).apply {
                    hint = "ফোল্ডারের নাম"
                    setSingleLine()
                }
                AlertDialog.Builder(activity)
                    .setTitle("নতুন ফোল্ডারের নাম")
                    .setView(input)
                    .setPositiveButton("পেস্ট করো") { _, _ ->
                        val name = VaultLogic.sanitizeFolderName(
                            input.text?.toString()
                        )
                        if (name == null) {
                            toast("ফোল্ডারের নাম ঠিক নয়")
                        } else {
                            pasteTo(
                                TransferDestination.Gallery(
                                    "${bases[which]}/$name", name
                                )
                            )
                        }
                    }
                    .setNegativeButton("বাতিল", null)
                    .show()
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    private fun showNewVaultFolderDialog() {
        val input = EditText(activity).apply {
            hint = "ফোল্ডারের নাম"
            setSingleLine()
        }
        AlertDialog.Builder(activity)
            .setTitle("Privacy-তে নতুন ফোল্ডার")
            .setView(input)
            .setPositiveButton("পেস্ট করো") { _, _ ->
                when (val result = VaultLogic.createFolder(
                    vaultRoot, input.text?.toString()
                )) {
                    is VaultLogic.FolderResult.Ok -> pasteTo(
                        TransferDestination.Vault(
                            result.folder.dir, "Privacy/${result.folder.name}"
                        )
                    )
                    VaultLogic.FolderResult.Duplicate -> {
                        val name = VaultLogic.sanitizeFolderName(
                            input.text?.toString()
                        )
                        if (name != null) {
                            pasteTo(
                                TransferDestination.Vault(
                                    VaultLogic.folderDir(vaultRoot, name),
                                    "Privacy/$name"
                                )
                            )
                        }
                    }
                    else -> toast("ফোল্ডারের নাম ঠিক নয়")
                }
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    // ----- Paste -----

    fun pasteTo(destination: TransferDestination) {
        if (pasting || !TransferClipboard.hasItems) return
        val mode = TransferClipboard.mode ?: return
        val items = TransferClipboard.items
        // Pasting a vault file back into its own folder (or a gallery
        // file into its own folder) is still allowed: conflict dialog
        // / rename handles it, CUT same-folder becomes a no-op copy
        // that must NOT delete the source (it is the same file).
        pasting = true
        cancelFlag.set(false)
        refreshPasteBar()

        val progressBar = ProgressBar(
            activity, null, android.R.attr.progressBarStyleHorizontal
        ).apply { max = 100 }
        val progressLabel = TextView(activity).apply { textSize = 15f }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(progressLabel)
            addView(progressBar)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(
                if (mode == FileTransferLogic.Mode.COPY) "কপি হচ্ছে…"
                else "সরানো হচ্ছে (কাট-পেস্ট)…"
            )
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("বাতিল") { _, _ -> cancelFlag.set(true) }
            .create()
        dialog.show()

        executor.execute {
            val existing = manager.existingNames(destination)
                .toMutableSet()
            var rememberedAction: FileTransferLogic.ConflictAction? = null
            val verifiedItems = mutableListOf<TransferItem>()
            var skipped = 0
            var failed = 0
            val errors = mutableListOf<String>()
            val totalBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0) }
            var doneBytes = 0L

            for ((index, item) in items.withIndex()) {
                if (!FileTransferLogic.canContinue(cancelFlag.get())) break
                activity.runOnUiThread {
                    progressLabel.text =
                        "পেস্ট হচ্ছে ${index + 1}/${items.size}: ${item.displayName}"
                }
                // CUT into the same folder: file is already there;
                // copying would only make a duplicate.
                if (mode == FileTransferLogic.Mode.CUT &&
                    isSameFolder(item, destination)
                ) {
                    skipped++
                    continue
                }
                var finalName = item.displayName
                var replace = false
                if (FileTransferLogic.hasConflict(finalName, existing)) {
                    val decision = rememberedAction
                        ?: askConflict(item.displayName).also { (action, applyAll) ->
                            if (applyAll) rememberedAction = action
                        }.first
                    when (decision) {
                        FileTransferLogic.ConflictAction.SKIP -> {
                            skipped++
                            continue
                        }
                        FileTransferLogic.ConflictAction.REPLACE ->
                            replace = true
                        FileTransferLogic.ConflictAction.RENAME ->
                            finalName = FileTransferLogic.renamedName(
                                finalName, existing
                            )
                    }
                }
                val itemBytesBase = doneBytes
                val outcome = manager.copyOne(
                    item, destination, finalName, replace,
                    isCancelled = { cancelFlag.get() }
                ) { copied, _ ->
                    val overall = itemBytesBase + copied
                    activity.runOnUiThread {
                        progressBar.progress =
                            FileTransferLogic.progressPercent(overall, totalBytes)
                    }
                }
                if (outcome.verified) {
                    verifiedItems.add(item)
                    existing.add(finalName.lowercase())
                    doneBytes += item.sizeBytes.coerceAtLeast(0)
                } else {
                    if (!cancelFlag.get()) {
                        failed++
                        if (outcome.errorBn.isNotBlank()) {
                            errors.add(outcome.errorBn)
                        }
                    }
                }
            }

            val cancelled = cancelFlag.get()
            // CUT: delete sources only for verified copies, and never
            // when the paste was cancelled (both copies stay then).
            val deletable = verifiedItems.filter { item ->
                FileTransferLogic.shouldDeleteSource(
                    mode, verified = true, cancelled = cancelled
                ) && !isSameFolder(item, destination)
            }
            var vaultDeleted = 0
            val galleryToDelete = mutableListOf<TransferItem>()
            if (mode == FileTransferLogic.Mode.CUT && !cancelled) {
                deletable.forEach { item ->
                    if (item.isVault) {
                        if (manager.deleteVaultSource(item)) vaultDeleted++
                    } else {
                        galleryToDelete.add(item)
                    }
                }
            }

            val summary = buildString {
                when {
                    cancelled -> append(
                        "বাতিল করা হয়েছে। ${verifiedItems.size}টি ফাইল " +
                            "পেস্ট হয়ে গেছে, বাকিগুলো হয়নি। আসল ফাইল মোছা হয়নি।"
                    )
                    mode == FileTransferLogic.Mode.COPY -> append(
                        "${verifiedItems.size}টি ফাইল কপি হয়ে গেছে " +
                            "(${destination.label})।"
                    )
                    else -> append(
                        "${verifiedItems.size}টি ফাইল সরানো হয়ে গেছে " +
                            "(${destination.label})।"
                    )
                }
                if (skipped > 0) append(" ${skipped}টি বাদ দেওয়া হয়েছে (একই নাম ছিল)।")
                if (failed > 0) append(" ${failed}টি করা যায়নি।")
                if (errors.isNotEmpty()) {
                    append("\n").append(errors.take(3).joinToString("\n"))
                }
            }

            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                dialog.dismiss()
                pasting = false
                if (mode == FileTransferLogic.Mode.CUT && !cancelled &&
                    galleryToDelete.isNotEmpty() &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ) {
                    // System consent deletes the gallery originals.
                    pendingConsentItems = galleryToDelete
                    pendingSummary = summary
                    try {
                        val request = MediaStore.createDeleteRequest(
                            activity.contentResolver,
                            manager.gallerySourceUris(galleryToDelete)
                        )
                        launchDeleteConsent(request.intentSender)
                    } catch (e: Exception) {
                        finishPaste(
                            summary + "\nআসল ফাইল মোছা যায়নি — দুই জায়গাতেই আছে।",
                            mode, cancelled
                        )
                    }
                } else if (mode == FileTransferLogic.Mode.CUT && !cancelled &&
                    galleryToDelete.isNotEmpty()
                ) {
                    executor.execute {
                        var deleted = 0
                        galleryToDelete.forEach { item ->
                            if (manager.deleteGallerySourceDirect(item)) deleted++
                        }
                        activity.runOnUiThread {
                            val extra = if (deleted < galleryToDelete.size) {
                                "\n${galleryToDelete.size - deleted}টি আসল ফাইল " +
                                    "মোছা যায়নি — দুই জায়গাতেই আছে।"
                            } else {
                                ""
                            }
                            finishPaste(summary + extra, mode, cancelled)
                        }
                    }
                } else {
                    finishPaste(summary, mode, cancelled)
                }
            }
        }
    }

    private fun isSameFolder(
        item: TransferItem,
        destination: TransferDestination
    ): Boolean = when (destination) {
        is TransferDestination.Vault ->
            item.vaultFile?.parentFile?.absolutePath ==
                destination.dir.absolutePath
        is TransferDestination.Gallery ->
            !item.isVault && FileTransferLogic.isSameLocation(
                item.relativePath, destination.relativePath
            )
    }

    /** Host activity forwards the system delete-consent result. */
    fun onDeleteConsentResult(granted: Boolean) {
        val items = pendingConsentItems
        val summary = pendingSummary
        pendingConsentItems = emptyList()
        pendingSummary = ""
        if (items.isEmpty()) return
        val message = if (granted) {
            summary
        } else {
            summary + "\nআসল ফাইল মোছার অনুমতি দেওয়া হয়নি — " +
                "ফাইল দুই জায়গাতেই আছে, কিছু হারায়নি।"
        }
        finishPaste(message, FileTransferLogic.Mode.CUT, cancelled = false)
    }

    private fun finishPaste(
        summary: String,
        mode: FileTransferLogic.Mode,
        cancelled: Boolean
    ) {
        pasting = false
        // COPY keeps the clipboard (paste again elsewhere); CUT and
        // cancelled pastes clear it so nothing is pasted twice by
        // accident. The ✕ on the paste bar clears it any time.
        if (mode == FileTransferLogic.Mode.CUT || cancelled) {
            TransferClipboard.clear()
        }
        refreshPasteBar()
        onChanged()
        AlertDialog.Builder(activity)
            .setTitle("হয়ে গেছে")
            .setMessage(summary)
            .setPositiveButton("ঠিক আছে", null)
            .show()
    }

    /** Conflict dialog from the paste thread; blocks until answered. */
    private fun askConflict(
        name: String
    ): Pair<FileTransferLogic.ConflictAction, Boolean> {
        val latch = CountDownLatch(1)
        var result = FileTransferLogic.ConflictAction.RENAME to false
        activity.runOnUiThread {
            val applyAll = CheckBox(activity).apply {
                text = "সবগুলোর জন্য একই সিদ্ধান্ত"
            }
            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(TextView(activity).apply {
                    text = "“$name” নামে একটা ফাইল ওই ফোল্ডারে already আছে। কী করবেন?"
                    textSize = 15f
                })
                addView(applyAll)
            }
            AlertDialog.Builder(activity)
                .setTitle("একই নামের ফাইল আছে")
                .setView(container)
                .setPositiveButton("নতুন নামে রাখো") { _, _ ->
                    result = FileTransferLogic.ConflictAction.RENAME to
                        applyAll.isChecked
                    latch.countDown()
                }
                .setNeutralButton("বাদ দাও") { _, _ ->
                    result = FileTransferLogic.ConflictAction.SKIP to
                        applyAll.isChecked
                    latch.countDown()
                }
                .setNegativeButton("আগেরটা বদলে দাও") { _, _ ->
                    result = FileTransferLogic.ConflictAction.REPLACE to
                        applyAll.isChecked
                    latch.countDown()
                }
                .setOnCancelListener {
                    result = FileTransferLogic.ConflictAction.SKIP to false
                    latch.countDown()
                }
                .show()
        }
        latch.await()
        return result
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }
}
