package com.asazex.player.ui

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.graphics.Color
import android.os.Build
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.asazex.player.MoveCopyActivity
import com.asazex.player.R
import com.asazex.player.data.FileTransferManager
import com.asazex.player.data.TransferClipboard
import com.asazex.player.data.TransferDestination
import com.asazex.player.data.TransferItem
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.MovePickerLogic
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Copy/Cut/Paste + selection UI shared by MainActivity (video
 * folders, video list, Photos, Music), VaultActivity (Privacy) and
 * MoveCopyActivity (the destination screen).
 *
 * v3.9 reference-video system: selection mode is a top bar
 * (X, "1 / 26 Selected", play, info, 3-dot) plus a bottom toolbar
 * (select-all, Move, Copy, playlist, Lock in Private, Rename,
 * Delete). Move/Copy open the Move/Copy destination screen
 * (Phone Storage breadcrumb, CREATE, MOVE HERE/COPY HERE) with a
 * "Moving items" progress dialog and "1 Item Moved." toast.
 * The paste bar remains as a fallback when the picker is cancelled.
 * A CUT source is deleted only after its copy verified, gallery
 * sources through the system delete consent of the host activity.
 */
class TransferController(
    private val activity: Activity,
    private val executor: ExecutorService,
    private val launchDeleteConsent: (IntentSender) -> Unit,
    private val currentDestination: () -> TransferDestination?,
    private val onChanged: () -> Unit,
    /** Host hook before the picker opens (Vault: do not auto-lock). */
    private val onPickerLaunching: () -> Unit = {}
) {

    /** Everything the selection top bar + bottom toolbar can do. */
    data class SelectionActions(
        val onPlay: () -> Unit,
        val onInfo: () -> Unit,
        val onOverflow: (View) -> Unit,
        val onSelectAll: () -> Unit,
        val onMove: () -> Unit,
        val onCopy: () -> Unit,
        val onPlaylist: () -> Unit,
        val onLockPrivate: () -> Unit,
        val onRename: () -> Unit,
        val onDelete: () -> Unit,
        val onClose: () -> Unit,
        val renameEnabled: Boolean = true,
        val lockPrivateLabel: String = "Private"
    )
    private val manager = FileTransferManager(activity)
    private val vaultRoot: File get() = File(activity.filesDir, "vault")

    private var pasteBar: LinearLayout? = null
    private var pasteLabel: TextView? = null
    private var pasteHereButton: TextView? = null
    private var selectionBar: LinearLayout? = null
    private var selectionLabel: TextView? = null
    private var selectionBottom: LinearLayout? = null

    private val cancelFlag = AtomicBoolean(false)
    private var pasting = false
    // CUT gallery sources waiting for the system consent result.
    private var pendingConsentItems: List<TransferItem> = emptyList()
    private var pendingSummary: String = ""
    private var pendingVerified: Int = 0
    private var pendingClean: Boolean = false
    private var pendingMxStyle: Boolean = false
    private var pendingOnFinished: ((Boolean) -> Unit)? = null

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

        // v3.9 selection top bar: X, "1 / 26 Selected", play, info, 3-dot.
        val selection = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#101A28"))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        selectionLabel = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        selection.addView(selectionLabel)
        root.addView(selection)
        selectionBar = selection

        // v3.9 selection bottom toolbar.
        val bottom = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#101A28"))
            setPadding(dp(4), dp(6), dp(4), dp(6))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        root.addView(bottom)
        selectionBottom = bottom
        refreshPasteBar()
    }

    // ----- Selection bar -----

    private fun iconButton(
        iconRes: Int,
        label: String?,
        enabled: Boolean = true,
        onClick: (View) -> Unit
    ): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = enabled
        isFocusable = enabled
        alpha = if (enabled) 1f else 0.35f
        setPadding(dp(6), dp(4), dp(6), dp(4))
        addView(ImageView(activity).apply {
            setImageResource(iconRes)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })
        if (label != null) {
            addView(TextView(activity).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
            })
        }
        if (enabled) setOnClickListener { onClick(it) }
    }

    fun showSelection(count: Int, total: Int, actions: SelectionActions) {
        val bar = selectionBar ?: return
        val bottom = selectionBottom ?: return
        bar.removeAllViews()
        bar.addView(iconButton(R.drawable.ic_close, null) { actions.onClose() })
        selectionLabel?.text = MovePickerLogic.selectionTitle(count, total)
        selectionLabel?.let { label ->
            (label.parent as? android.view.ViewGroup)?.removeView(label)
            bar.addView(label)
        }
        bar.addView(iconButton(R.drawable.ic_play, null) { actions.onPlay() })
        bar.addView(iconButton(R.drawable.ic_info, null) { actions.onInfo() })
        bar.addView(
            iconButton(R.drawable.ic_more_vert, null) { anchor ->
                actions.onOverflow(anchor)
            }
        )
        bar.visibility = View.VISIBLE

        bottom.removeAllViews()
        val tools: List<LinearLayout> = listOf(
            iconButton(R.drawable.ic_select_all, "All") { actions.onSelectAll() },
            iconButton(R.drawable.ic_move_arrows, "Move") { actions.onMove() },
            iconButton(R.drawable.ic_copy_pages, "Copy") { actions.onCopy() },
            iconButton(R.drawable.ic_playlist, "Playlist") { actions.onPlaylist() },
            iconButton(R.drawable.ic_tag_private, actions.lockPrivateLabel) {
                actions.onLockPrivate()
            },
            iconButton(
                R.drawable.ic_rename, "Rename",
                enabled = actions.renameEnabled
            ) { actions.onRename() },
            iconButton(R.drawable.ic_delete, "Delete") { actions.onDelete() }
        )
        tools.forEach { tool ->
            tool.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            bottom.addView(tool)
        }
        bottom.visibility = View.VISIBLE
        pasteBar?.visibility = View.GONE
    }

    fun hideSelection() {
        selectionBar?.visibility = View.GONE
        selectionBottom?.visibility = View.GONE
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
        openPicker()
    }

    /** Open the Move/Copy destination screen for the clipboard. */
    fun openPicker() {
        if (!TransferClipboard.hasItems) return
        val items = TransferClipboard.items
        val sourceLabel = currentDestination()?.label
            ?: MovePickerLogic.sourceLabel(
                items.map { it.relativePath },
                fromVault = items.any { it.isVault },
                fallback = MovePickerLogic.ROOT_LABEL
            )
        onPickerLaunching()
        activity.startActivity(
            Intent(activity, MoveCopyActivity::class.java).apply {
                putExtra(MoveCopyActivity.EXTRA_SOURCE_LABEL, sourceLabel)
            }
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

    /** v3.9: the destination choice is the Move/Copy screen. */
    fun showDestinationPicker() = openPicker()

    // ----- Paste -----

    /**
     * Paste the clipboard into [destination]. [mxStyle] shows the
     * reference dialog ("Moving items", green bar, %) and the
     * "1 Item Moved." toast on a clean finish; anything partial or
     * failed still gets the honest Bengali summary dialog.
     * [onFinished] receives true only on that clean finish.
     */
    fun pasteTo(
        destination: TransferDestination,
        mxStyle: Boolean = false,
        sourceLabel: String = "",
        onFinished: ((Boolean) -> Unit)? = null
    ) {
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
        ).apply {
            max = 100
            if (mxStyle) {
                progressDrawable = activity.getDrawable(R.drawable.progress_move)
            }
        }
        val progressLabel = TextView(activity).apply {
            textSize = 15f
            if (mxStyle) {
                text = MovePickerLogic.progressMessage(
                    mode, items.size,
                    sourceLabel.ifBlank { MovePickerLogic.ROOT_LABEL },
                    destination.label
                )
            }
        }
        val percentLabel = TextView(activity).apply {
            textSize = 14f
            gravity = Gravity.END
            text = "0%"
            visibility = if (mxStyle) View.VISIBLE else View.GONE
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(progressLabel)
            addView(progressBar)
            addView(percentLabel)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(
                if (mxStyle) {
                    MovePickerLogic.progressTitle(mode)
                } else if (mode == FileTransferLogic.Mode.COPY) {
                    "কপি হচ্ছে…"
                } else {
                    "সরানো হচ্ছে (কাট-পেস্ট)…"
                }
            )
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(if (mxStyle) "Cancel" else "বাতিল") { _, _ ->
                cancelFlag.set(true)
            }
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
                if (!mxStyle) {
                    activity.runOnUiThread {
                        progressLabel.text =
                            "পেস্ট হচ্ছে ${index + 1}/${items.size}: ${item.displayName}"
                    }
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
                        val percent = FileTransferLogic.progressPercent(
                            overall, totalBytes
                        )
                        progressBar.progress = percent
                        percentLabel.text = "$percent%"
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
            var vaultDeleteFailed = 0
            val galleryToDelete = mutableListOf<TransferItem>()
            if (mode == FileTransferLogic.Mode.CUT && !cancelled) {
                deletable.forEach { item ->
                    if (item.isVault) {
                        if (manager.deleteVaultSource(item)) {
                            vaultDeleted++
                        } else {
                            vaultDeleteFailed++
                        }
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

            val cleanSoFar = !cancelled && verifiedItems.isNotEmpty() &&
                skipped == 0 && failed == 0 && errors.isEmpty() &&
                vaultDeleteFailed == 0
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
                    pendingVerified = verifiedItems.size
                    pendingClean = cleanSoFar
                    pendingMxStyle = mxStyle
                    pendingOnFinished = onFinished
                    try {
                        val request = MediaStore.createDeleteRequest(
                            activity.contentResolver,
                            manager.gallerySourceUris(galleryToDelete)
                        )
                        launchDeleteConsent(request.intentSender)
                    } catch (e: Exception) {
                        finishPaste(
                            summary + "\nআসল ফাইল মোছা যায়নি — দুই জায়গাতেই আছে।",
                            mode, cancelled, verifiedItems.size,
                            clean = false, mxStyle = mxStyle,
                            onFinished = onFinished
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
                            finishPaste(
                                summary + extra, mode, cancelled,
                                verifiedItems.size,
                                clean = cleanSoFar &&
                                    deleted == galleryToDelete.size,
                                mxStyle = mxStyle, onFinished = onFinished
                            )
                        }
                    }
                } else {
                    finishPaste(
                        summary, mode, cancelled, verifiedItems.size,
                        clean = cleanSoFar, mxStyle = mxStyle,
                        onFinished = onFinished
                    )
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
        val verified = pendingVerified
        val clean = pendingClean && granted
        val mxStyle = pendingMxStyle
        val onFinished = pendingOnFinished
        pendingConsentItems = emptyList()
        pendingSummary = ""
        pendingVerified = 0
        pendingClean = false
        pendingMxStyle = false
        pendingOnFinished = null
        if (items.isEmpty()) return
        val message = if (granted) {
            summary
        } else {
            summary + "\nআসল ফাইল মোছার অনুমতি দেওয়া হয়নি — " +
                "ফাইল দুই জায়গাতেই আছে, কিছু হারায়নি।"
        }
        finishPaste(
            message, FileTransferLogic.Mode.CUT, cancelled = false,
            verifiedCount = verified, clean = clean,
            mxStyle = mxStyle, onFinished = onFinished
        )
    }

    private fun finishPaste(
        summary: String,
        mode: FileTransferLogic.Mode,
        cancelled: Boolean,
        verifiedCount: Int = 0,
        clean: Boolean = false,
        mxStyle: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null
    ) {
        pasting = false
        // COPY keeps the clipboard (paste again elsewhere); CUT and
        // cancelled pastes clear it so nothing is pasted twice by
        // accident. The ✕ on the paste bar clears it any time.
        if (mode == FileTransferLogic.Mode.CUT || cancelled) {
            TransferClipboard.clear()
        }
        FileTransferManager.invalidateFolderCache()
        refreshPasteBar()
        onChanged()
        if (mxStyle && clean) {
            // Reference finish: "1 Item Moved." / "1 Item Copied."
            Toast.makeText(
                activity, MovePickerLogic.doneToast(mode, verifiedCount),
                Toast.LENGTH_SHORT
            ).show()
            onFinished?.invoke(true)
        } else {
            AlertDialog.Builder(activity)
                .setTitle("হয়ে গেছে")
                .setMessage(summary)
                .setPositiveButton("ঠিক আছে") { _, _ ->
                    onFinished?.invoke(clean)
                }
                .setOnCancelListener { onFinished?.invoke(clean) }
                .show()
        }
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
