package com.asazex.player.ui

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VaultEntry
import com.asazex.player.model.VaultFolderItem
import com.asazex.player.model.VaultItem
import com.asazex.player.util.FormatUtils
import java.util.concurrent.Executors

/**
 * v3.6 Privacy home parity: folder rows like the home Folders list
 * (flat folder, name, count, red unseen badge), file rows like the
 * video list (thumbnail, duration, pink NEW, 3-dot menu), and a photo
 * grid cell. Thumbnails/durations load downsampled off the main thread.
 */
class VaultAdapter(
    private val onClick: (VaultItem) -> Unit,
    private val onMenu: (VaultItem, View) -> Unit,
    private val onFolderClick: (VaultFolderItem) -> Unit = {},
    private val onFolderMenu: (VaultFolderItem, View) -> Unit = { _, _ -> },
    private val onLongClick: (VaultItem) -> Unit = {},
    private val onToggleSelect: (VaultItem) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var selectionMode: Boolean = false
    var selectedKeys: Set<String> = emptySet()

    private fun bindSelection(check: CheckBox?, item: VaultItem) {
        check?.visibility = if (selectionMode) View.VISIBLE else View.GONE
        check?.isChecked = item.file.absolutePath in selectedKeys
    }

    /** v3.9 selection: blue-grey row + cyan title. */
    private fun bindSelectedStyle(holder: RecyclerView.ViewHolder, title: TextView, item: VaultItem) {
        val selected = item.file.absolutePath in selectedKeys
        title.setTextColor(
            Color.parseColor(if (selected) "#4FC3F7" else "#F5F8FB")
        )
        holder.itemView.setBackgroundColor(
            if (selected) Color.parseColor("#2A3F55") else Color.TRANSPARENT
        )
    }

    private var entries: List<VaultEntry> = emptyList()

    /** Photo section shows grid cells; everything else rows. */
    var gridMode: Boolean = false

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = when (val e = entries[position]) {
        is VaultEntry.Folder -> e.folder.dir.absolutePath.hashCode().toLong()
        is VaultEntry.FileEntry -> e.item.file.absolutePath.hashCode().toLong()
    }

    private fun entryKey(e: VaultEntry): String = when (e) {
        is VaultEntry.Folder -> "folder:" + e.folder.dir.absolutePath
        is VaultEntry.FileEntry -> "file:" + e.item.file.absolutePath
    }

    fun submitEntries(list: List<VaultEntry>) {
        val old = entries
        if (old === list) return
        // v3.8 speed: DiffUtil instead of notifyDataSetChanged, so
        // refresh/search does not rebind (and re-thumbnail) every row.
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) =
                entryKey(old[o]) == entryKey(list[n])
            override fun areContentsTheSame(o: Int, n: Int): Boolean {
                val a = old[o]; val b = list[n]
                return when {
                    a is VaultEntry.Folder && b is VaultEntry.Folder ->
                        a.folder.name == b.folder.name &&
                            a.folder.fileCount == b.folder.fileCount &&
                            a.folder.unseenCount == b.folder.unseenCount
                    a is VaultEntry.FileEntry && b is VaultEntry.FileEntry ->
                        a.item.displayName == b.item.displayName &&
                            a.item.unseen == b.item.unseen &&
                            a.item.outsideExists == b.item.outsideExists &&
                            a.item.sizeBytes == b.item.sizeBytes
                    else -> false
                }
            }
        })
        entries = list
        diff.dispatchUpdatesTo(this)
    }

    fun submitList(list: List<VaultItem>) =
        submitEntries(list.map { VaultEntry.FileEntry(it) })

    override fun getItemViewType(position: Int): Int = when (entries[position]) {
        is VaultEntry.Folder -> TYPE_FOLDER
        is VaultEntry.FileEntry -> if (gridMode) TYPE_GRID else TYPE_ROW
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_FOLDER -> FolderHolder(
                inflater.inflate(R.layout.item_folder, parent, false)
            )
            TYPE_GRID -> GridHolder(
                inflater.inflate(R.layout.item_vault, parent, false)
            )
            else -> RowHolder(
                inflater.inflate(R.layout.item_vault_row, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = entries[position]) {
            is VaultEntry.Folder -> bindFolder(holder as FolderHolder, entry.folder)
            is VaultEntry.FileEntry -> when (holder) {
                is GridHolder -> bindGrid(holder, entry.item)
                is RowHolder -> bindRow(holder, entry.item)
                else -> Unit
            }
        }
    }

    override fun getItemCount(): Int = entries.size

    private fun bindFolder(holder: FolderHolder, folder: VaultFolderItem) {
        holder.itemView.setBackgroundColor(Color.TRANSPARENT)
        val ctx = holder.itemView.context
        holder.title.text = folder.name
        holder.title.setTextColor(ctx.getColor(R.color.text_primary))
        holder.count.text = if (folder.fileCount == 1) {
            ctx.getString(R.string.vault_one_file)
        } else {
            ctx.getString(R.string.vault_files_count, folder.fileCount)
        }
        holder.cameraGlyph.visibility = View.GONE
        if (folder.unseenCount > 0) {
            holder.newBadge.visibility = View.VISIBLE
            holder.newBadge.text = folder.unseenCount.toString()
        } else {
            holder.newBadge.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onFolderClick(folder) }
        holder.itemView.setOnLongClickListener {
            onFolderMenu(folder, holder.itemView); true
        }
    }

    private fun bindRow(holder: RowHolder, item: VaultItem) {
        holder.title.text = item.displayName
        holder.newLabel.visibility =
            if (item.unseen && item.isVideo) View.VISIBLE else View.GONE
        holder.srtBadge.visibility = View.GONE
        holder.resumeProgress.visibility = View.GONE
        val ctx = holder.itemView.context
        val sizeText = FormatUtils.fileSize(item.sizeBytes)
        holder.subtitle.visibility = View.VISIBLE
        holder.subtitle.text = if (item.outsideExists) {
            ctx.getString(R.string.vault_outside_exists_warn) + "  •  " + sizeText
        } else {
            sizeText
        }
        holder.subtitle.setTextColor(
            ctx.getColor(
                if (item.outsideExists) R.color.badge_red
                else R.color.text_secondary
            )
        )
        bindThumbAndDuration(item, holder.thumbnail, holder.duration)
        bindSelection(holder.selectCheck, item)
        bindSelectedStyle(holder, holder.title, item)
        holder.itemView.setOnClickListener {
            if (selectionMode) onToggleSelect(item) else onClick(item)
        }
        holder.itemView.setOnLongClickListener { onLongClick(item); true }
        holder.menuButton.setOnClickListener { onMenu(item, it) }
    }

    private fun bindGrid(holder: GridHolder, item: VaultItem) {
        holder.title.text = item.displayName
        holder.playGlyph.visibility = if (item.isVideo) View.VISIBLE else View.GONE
        holder.newLabel.visibility =
            if (item.unseen && item.isVideo) View.VISIBLE else View.GONE
        bindThumbAndDuration(item, holder.thumbnail, null)
        bindSelection(holder.selectCheck, item)
        bindSelectedStyle(holder, holder.title, item)
        holder.itemView.setOnClickListener {
            if (selectionMode) onToggleSelect(item) else onClick(item)
        }
        holder.itemView.setOnLongClickListener { onLongClick(item); true }
        holder.menuButton.setOnClickListener { onMenu(item, it) }
    }

    private fun bindThumbAndDuration(
        item: VaultItem,
        imageView: ImageView,
        durationView: TextView?
    ) {
        if (item.isVideo || item.isImage) {
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            imageView.setPadding(0, 0, 0, 0)
            loadThumb(item, imageView)
        } else {
            imageView.tag = "file:" + item.file.absolutePath
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageView.setPadding(28, 28, 28, 28)
            imageView.setImageResource(
                if (item.isAudio) R.drawable.ic_music else R.drawable.ic_open_file
            )
        }
        if (durationView != null) {
            when {
                item.durationMs > 0 -> {
                    durationView.visibility = View.VISIBLE
                    durationView.text = FormatUtils.duration(item.durationMs)
                }
                item.isVideo || item.isAudio -> {
                    durationView.visibility = View.GONE
                    loadDuration(item, durationView)
                }
                else -> durationView.visibility = View.GONE
            }
        }
    }

    private fun loadDuration(item: VaultItem, durationView: TextView) {
        val key = "dur:" + item.file.absolutePath
        durationView.tag = key
        durationCache.get(key)?.let { ms ->
            if (ms > 0) {
                durationView.visibility = View.VISIBLE
                durationView.text = FormatUtils.duration(ms)
            }
            return
        }
        if (!durationInFlight.add(key)) return
        executor.execute {
            val ms = try {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(item.file.absolutePath)
                val value = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
                retriever.release()
                value
            } catch (e: Exception) {
                0L
            }
            durationCache.put(key, ms)
            durationInFlight.remove(key)
            if (ms > 0) {
                mainHandler.post {
                    if (durationView.tag == key) {
                        durationView.visibility = View.VISIBLE
                        durationView.text = FormatUtils.duration(ms)
                    }
                }
            }
        }
    }

    private fun loadThumb(item: VaultItem, imageView: ImageView) {
        val key = item.file.absolutePath
        imageView.tag = key
        cache.get(key)?.let { imageView.setImageBitmap(it); return }
        imageView.setImageBitmap(null)
        executor.execute {
            val bitmap = try {
                if (item.isVideo) {
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(
                        item.file.absolutePath, MediaStore.Video.Thumbnails.MINI_KIND
                    )
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.file.absolutePath, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeFile(item.file.absolutePath, opts)
                }
            } catch (e: Exception) {
                null
            }
            if (bitmap != null) {
                cache.put(key, bitmap)
                mainHandler.post {
                    if (imageView.tag == key) imageView.setImageBitmap(bitmap)
                }
            }
        }
    }

    class FolderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.title)
        val count: TextView = view.findViewById(R.id.count)
        val newBadge: TextView = view.findViewById(R.id.newBadge)
        val cameraGlyph: ImageView = view.findViewById(R.id.cameraGlyph)
    }

    class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
        val newLabel: TextView = view.findViewById(R.id.newLabel)
        val duration: TextView = view.findViewById(R.id.duration)
        val resumeProgress: View = view.findViewById(R.id.resumeProgress)
        val title: TextView = view.findViewById(R.id.title)
        val srtBadge: TextView = view.findViewById(R.id.srtBadge)
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val menuButton: ImageButton = view.findViewById(R.id.menuButton)
        val selectCheck: CheckBox? = view.findViewById(R.id.selectCheck)
    }

    class GridHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
        val playGlyph: ImageView = view.findViewById(R.id.playGlyph)
        val newLabel: TextView = view.findViewById(R.id.newLabel)
        val menuButton: ImageButton = view.findViewById(R.id.menuButton)
        val title: TextView = view.findViewById(R.id.title)
        val selectCheck: CheckBox? = view.findViewById(R.id.selectCheck)
    }

    companion object {
        private const val TYPE_FOLDER = 1
        private const val TYPE_ROW = 2
        private const val TYPE_GRID = 3
        private val executor = Executors.newFixedThreadPool(3)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val cache = object : LruCache<String, android.graphics.Bitmap>(32 * 1024) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap): Int =
                value.byteCount / 1024
        }
        private val durationCache = LruCache<String, Long>(256)
        private val durationInFlight =
            java.util.Collections.synchronizedSet(mutableSetOf<String>())
    }
}
