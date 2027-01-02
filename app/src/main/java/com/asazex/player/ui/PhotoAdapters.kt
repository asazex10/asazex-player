package com.asazex.player.ui

import android.graphics.Color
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
import com.asazex.player.model.PhotoFolder
import com.asazex.player.model.PhotoItem
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.util.ThumbnailLoader
import java.io.File

/** Photo folders list (v2.6): cover thumbnail + name + photo count. */
class PhotoFolderAdapter(
    private val onClick: (folder: PhotoFolder) -> Unit,
    private val onLongClick: (folder: PhotoFolder) -> Unit = {}
) : RecyclerView.Adapter<PhotoFolderAdapter.Holder>() {

    private var folders: List<PhotoFolder> = emptyList()

    // v4.7 নিজের মতো সাজানো, opt-in; defaults = v4.6 row.
    var accent: PersonalizeLogic.AccentTheme =
        PersonalizeLogic.accentFor(null)
        set(value) {
            if (field != value) {
                field = value
                if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
            }
        }

    var coverFiles: Map<String, File> = emptyMap()
        set(value) {
            field = value
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
        }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = folders[position].bucketId

    override fun onBindViewHolder(
        holder: Holder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        // Folder rows show no selection UI; nothing to update.
        if (!payloads.contains(PhotoAdapter.PAYLOAD_SELECTION)) {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    fun submitList(list: List<PhotoFolder>) {
        val old = folders
        if (old === list) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) =
                old[o].bucketId == list[n].bucketId
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o].name == list[n].name &&
                    old[o].photos.size == list[n].photos.size &&
                    old[o].newCount == list[n].newCount &&
                    old[o].cover.id == list[n].cover.id
        })
        folders = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_photo_folder, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val folder = folders[position]
        holder.title.text = folder.name
        holder.count.text = if (folder.photos.size == 1) {
            holder.itemView.context.getString(R.string.photo_count_one)
        } else {
            holder.itemView.context.getString(R.string.photo_count, folder.photos.size)
        }
        val newCount = folder.newCount
        if (newCount > 0) {
            holder.newBadge.text = newCount.toString()
            holder.newBadge.visibility = View.VISIBLE
            holder.newBadge.backgroundTintList = if (accent.isDefault) {
                null
            } else {
                android.content.res.ColorStateList.valueOf(
                    Color.parseColor(accent.accentHex)
                )
            }
        } else {
            holder.newBadge.visibility = View.GONE
        }
        // v4.7: user's folder cover wins over the first photo.
        val customCover = if (coverFiles.isEmpty() || folder.isAllPhotos) {
            null
        } else {
            coverFiles[
                PersonalizeLogic.folderKey(
                    folder.photos.firstOrNull()?.relativePath, folder.name
                )
            ]
        }
        if (customCover != null) {
            ThumbnailLoader.loadLocalFile(customCover, holder.cover)
        } else {
            ThumbnailLoader.loadPhoto(
                holder.itemView.context.contentResolver,
                folder.cover, holder.cover
            )
        }
        holder.itemView.setOnClickListener { onClick(folder) }
        holder.itemView.setOnLongClickListener {
            if (!folder.isAllPhotos) onLongClick(folder)
            true
        }
    }

    override fun onViewRecycled(holder: Holder) {
        ThumbnailLoader.cancel(holder.cover)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = folders.size

    class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val cover: ImageView = itemView.findViewById(R.id.cover)
        val title: TextView = itemView.findViewById(R.id.title)
        val count: TextView = itemView.findViewById(R.id.count)
        val newBadge: TextView = itemView.findViewById(R.id.newBadge)
    }
}

/** Photo grid (v2.6): square thumbnails only, GIF badge, long-press menu. */
class PhotoAdapter(
    private val onClick: (photos: List<PhotoItem>, index: Int) -> Unit,
    private val onLongClick: (photo: PhotoItem) -> Unit,
    private val onMenu: (photo: PhotoItem, anchor: View) -> Unit = { _, _ -> },
    private val onToggleSelect: (photo: PhotoItem) -> Unit = {}
) : RecyclerView.Adapter<PhotoAdapter.Holder>() {

    var selectionMode: Boolean = false
    var selectedKeys: Set<String> = emptySet()

    private var photos: List<PhotoItem> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = photos[position].id

    fun submitList(list: List<PhotoItem>) {
        val old = photos
        if (old === list) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o].title == list[n].title && old[o].isGif == list[n].isGif
        })
        photos = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_photo, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(
        holder: Holder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            if (position in photos.indices) {
                bindSelection(holder, photos[position])
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindSelection(holder: Holder, photo: PhotoItem) {
        val selected = "p${photo.id}" in selectedKeys
        holder.itemView.setBackgroundColor(
            if (selected) Color.parseColor("#2A3F55") else Color.TRANSPARENT
        )
        holder.selectCheck?.visibility =
            if (selectionMode) View.VISIBLE else View.GONE
        holder.selectCheck?.isChecked = selected
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val photo = photos[position]
        holder.gifBadge.visibility = if (photo.isGif) View.VISIBLE else View.GONE
        bindSelection(holder, photo)
        ThumbnailLoader.loadPhoto(
            holder.itemView.context.contentResolver, photo, holder.thumbnail
        )
        holder.itemView.setOnClickListener {
            if (selectionMode) {
                onToggleSelect(photo)
            } else {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) onClick(photos, index)
            }
        }
        holder.itemView.setOnLongClickListener {
            onLongClick(photo)
            true
        }
        holder.menuButton?.setOnClickListener { onMenu(photo, it) }
    }

    override fun onViewRecycled(holder: Holder) {
        ThumbnailLoader.cancel(holder.thumbnail)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = photos.size

    class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val gifBadge: TextView = itemView.findViewById(R.id.gifBadge)
        val menuButton: ImageButton? = itemView.findViewById(R.id.menuButton)
        val selectCheck: CheckBox? = itemView.findViewById(R.id.selectCheck)
    }

    companion object {
        // Must match MainActivity.SELECTION_PAYLOAD.
        const val PAYLOAD_SELECTION = "selection"
    }
}
