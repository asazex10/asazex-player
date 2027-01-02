package com.asazex.player.ui

import android.view.LayoutInflater
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VideoFolder
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.util.ThumbnailLoader
import java.io.File

class FolderAdapter(
    private val onClick: (folder: VideoFolder) -> Unit,
    private val onLongClick: (folder: VideoFolder) -> Unit = {}
) : RecyclerView.Adapter<FolderAdapter.FolderViewHolder>() {


    /** v3.1: bucket of the last-played video; its name shows cyan. */
    var highlightBucketId: Long? = null
        set(value) {
            if (field != value) {
                field = value
                if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
            }
        }

    private var folders: List<VideoFolder> = emptyList()

    // v4.7 নিজের মতো সাজানো: accent + folder covers, opt-in only.
    // Defaults reproduce the v4.6 row exactly.
    var accent: PersonalizeLogic.AccentTheme =
        PersonalizeLogic.accentFor(null)
        set(value) {
            if (field != value) {
                field = value
                if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
            }
        }

    /**
     * Folder covers by folder key, supplied by MainActivity from
     * PersonalizeStore.allCoverFiles() so row binding does no
     * prefs or disk work (v3.8 speed rule).
     */
    var coverFiles: Map<String, File> = emptyMap()
        set(value) {
            field = value
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
        }

    private fun coverFileFor(folder: VideoFolder): File? {
        if (coverFiles.isEmpty()) return null
        val key = PersonalizeLogic.folderKey(
            folder.videos.firstOrNull()?.relativePath, folder.name
        )
        return coverFiles[key]
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = folders[position].bucketId

    fun submitList(list: List<VideoFolder>) {
        val old = folders
        if (old === list) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) =
                old[o].bucketId == list[n].bucketId
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o].name == list[n].name &&
                    old[o].videos.size == list[n].videos.size &&
                    old[o].newCount == list[n].newCount
        })
        folders = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FolderViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_folder, parent, false)
        return FolderViewHolder(view)
    }

    override fun onBindViewHolder(
        holder: FolderViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        // Folder rows show no selection UI; nothing to update.
        if (!payloads.contains("selection")) {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: FolderViewHolder, position: Int) {
        val folder = folders[position]
        holder.title.text = folder.name
        holder.title.setTextColor(
            if (folder.bucketId == highlightBucketId) {
                Color.parseColor(accent.highlightHex)
            }
            else Color.parseColor("#F5F8FB")
        )
        holder.count.text = if (folder.videos.size == 1) {
            holder.itemView.context.getString(R.string.video_count_one)
        } else {
            holder.itemView.context.getString(R.string.video_count, folder.videos.size)
        }
        val newCount = folder.newCount
        if (newCount > 0) {
            holder.newBadge.text = newCount.toString()
            holder.newBadge.visibility = View.VISIBLE
            // v4.7: badge follows the chosen accent; default blue
            // keeps the red badge exactly as before.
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
        // v4.7: the user's own folder cover replaces the folder
        // picture (same 58x44 box, badge stays on top).
        val cover = coverFileFor(folder)
        if (cover != null) {
            holder.folderIcon.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.folderIcon.clipToOutline = true
            holder.folderIcon.background =
                android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable
                        .RECTANGLE
                    cornerRadius = 8f *
                        holder.itemView.resources.displayMetrics.density
                    setColor(Color.parseColor("#232E3B"))
                }
            ThumbnailLoader.loadLocalFile(cover, holder.folderIcon)
            holder.cameraGlyph.visibility = View.GONE
        } else {
            ThumbnailLoader.cancel(holder.folderIcon)
            holder.folderIcon.clipToOutline = false
            holder.folderIcon.background = null
            holder.folderIcon.scaleType = ImageView.ScaleType.FIT_CENTER
            holder.folderIcon.setImageResource(R.drawable.ic_folder_flat)
            // v4.0: glyph only on the real Camera folder, not DCIM.
            val isCamera = com.asazex.player.util.UnseenLogic
                .isCameraFolder(folder.name)
            holder.cameraGlyph.visibility =
                if (isCamera) View.VISIBLE else View.GONE
        }
        holder.itemView.setOnClickListener { onClick(folder) }
        holder.itemView.setOnLongClickListener {
            onLongClick(folder)
            true
        }
    }

    override fun getItemCount(): Int = folders.size

    class FolderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val title: TextView = itemView.findViewById(R.id.title)
        val count: TextView = itemView.findViewById(R.id.count)
        val newBadge: TextView = itemView.findViewById(R.id.newBadge)
        val cameraGlyph: ImageView = itemView.findViewById(R.id.cameraGlyph)
        val folderIcon: ImageView = itemView.findViewById(R.id.folderIcon)
    }
}
