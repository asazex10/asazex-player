package com.asazex.player.ui

import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VaultEntry
import com.asazex.player.model.VaultFolderItem
import com.asazex.player.model.VaultItem
import java.util.concurrent.Executors

/**
 * Vault grid: folders first (folder icon + name + count), then hidden
 * files with thumbnails. Thumbnails decode downsampled off the main
 * thread, so even 4K videos never decode at full size here.
 */
class VaultAdapter(
    private val onClick: (VaultItem) -> Unit,
    private val onMenu: (VaultItem, View) -> Unit,
    private val onFolderClick: (VaultFolderItem) -> Unit = {},
    private val onFolderMenu: (VaultFolderItem, View) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<VaultAdapter.Holder>() {

    private var entries: List<VaultEntry> = emptyList()

    fun submitEntries(list: List<VaultEntry>) {
        entries = list
        notifyDataSetChanged()
    }

    fun submitList(list: List<VaultItem>) =
        submitEntries(list.map { VaultEntry.FileEntry(it) })

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_vault, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        when (val entry = entries[position]) {
            is VaultEntry.Folder -> bindFolder(holder, entry.folder)
            is VaultEntry.FileEntry -> bindFile(holder, entry.item)
        }
    }

    private fun bindFolder(holder: Holder, folder: VaultFolderItem) {
        holder.thumbnail.tag = "folder:" + folder.dir.absolutePath
        holder.thumbnail.scaleType = ImageView.ScaleType.CENTER_INSIDE
        holder.thumbnail.setPadding(28, 28, 28, 28)
        holder.thumbnail.setImageResource(R.drawable.ic_folder)
        holder.playGlyph.visibility = View.GONE
        holder.title.text = holder.itemView.context.getString(
            R.string.vault_folder_count, folder.name, folder.fileCount
        )
        holder.itemView.setOnClickListener { onFolderClick(folder) }
        holder.itemView.setOnLongClickListener { onFolderMenu(folder, holder.menuButton); true }
        holder.menuButton.setOnClickListener { onFolderMenu(folder, it) }
    }

    private fun bindFile(holder: Holder, item: VaultItem) {
        holder.thumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
        holder.thumbnail.setPadding(0, 0, 0, 0)
        holder.title.text = item.displayName
        holder.playGlyph.visibility = if (item.isVideo) View.VISIBLE else View.GONE
        if (item.isVideo || item.isImage) {
            loadThumb(item, holder.thumbnail)
        } else {
            holder.thumbnail.tag = "file:" + item.file.absolutePath
            holder.thumbnail.scaleType = ImageView.ScaleType.CENTER_INSIDE
            holder.thumbnail.setPadding(28, 28, 28, 28)
            holder.thumbnail.setImageResource(
                if (item.isAudio) R.drawable.ic_music else R.drawable.ic_open_file
            )
        }
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener { onMenu(item, holder.menuButton); true }
        holder.menuButton.setOnClickListener { onMenu(item, it) }
    }

    override fun getItemCount(): Int = entries.size

    private fun loadThumb(item: VaultItem, imageView: ImageView) {
        val key = item.file.absolutePath
        imageView.tag = key
        cache.get(key)?.let { imageView.setImageBitmap(it); return }
        imageView.setImageBitmap(null)
        executor.execute {
            val bitmap = try {
                if (item.isVideo) {
                    // MINI_KIND is a small fixed-size thumbnail: a 4K file
                    // is never decoded at full resolution for the grid.
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(
                        item.file.absolutePath, MediaStore.Video.Thumbnails.MINI_KIND
                    )
                } else {
                    // Bounds first, then decode downsampled to ~512px max.
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.file.absolutePath, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) {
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

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
        val playGlyph: ImageView = view.findViewById(R.id.playGlyph)
        val menuButton: ImageButton = view.findViewById(R.id.menuButton)
        val title: TextView = view.findViewById(R.id.title)
    }

    companion object {
        private val executor = Executors.newFixedThreadPool(3)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val cache = object : LruCache<String, android.graphics.Bitmap>(32 * 1024) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap): Int =
                value.byteCount / 1024
        }
    }
}
