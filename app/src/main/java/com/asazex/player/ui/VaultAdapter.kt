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
import com.asazex.player.model.VaultItem
import java.util.concurrent.Executors

class VaultAdapter(
    private val onClick: (VaultItem) -> Unit,
    private val onMenu: (VaultItem, View) -> Unit
) : RecyclerView.Adapter<VaultAdapter.Holder>() {

    private var items: List<VaultItem> = emptyList()

    fun submitList(list: List<VaultItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_vault, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.title.text = item.displayName
        holder.playGlyph.visibility = if (item.isVideo) View.VISIBLE else View.GONE
        loadThumb(item, holder.thumbnail)
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener { onMenu(item, holder.menuButton); true }
        holder.menuButton.setOnClickListener { onMenu(item, it) }
    }

    override fun getItemCount(): Int = items.size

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
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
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
