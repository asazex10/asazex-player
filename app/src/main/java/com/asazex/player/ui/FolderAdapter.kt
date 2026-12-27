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

class FolderAdapter(
    private val onClick: (folder: VideoFolder) -> Unit,
    private val onLongClick: (folder: VideoFolder) -> Unit = {}
) : RecyclerView.Adapter<FolderAdapter.FolderViewHolder>() {

    /** v2.9 Settings: 'New' badge period in days. */
    var newBadgeDays: Int = 7

    /** v3.1: bucket of the last-played video; its name shows cyan. */
    var highlightBucketId: Long? = null
        set(value) {
            if (field != value) {
                field = value
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }
        }

    private var folders: List<VideoFolder> = emptyList()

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
                    old[o].newCountWithinDays(newBadgeDays) ==
                        list[n].newCountWithinDays(newBadgeDays)
        })
        folders = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FolderViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_folder, parent, false)
        return FolderViewHolder(view)
    }

    override fun onBindViewHolder(holder: FolderViewHolder, position: Int) {
        val folder = folders[position]
        holder.title.text = folder.name
        holder.title.setTextColor(
            if (folder.bucketId == highlightBucketId) Color.parseColor("#4FC3F7")
            else Color.parseColor("#F5F8FB")
        )
        holder.count.text = if (folder.videos.size == 1) {
            holder.itemView.context.getString(R.string.video_count_one)
        } else {
            holder.itemView.context.getString(R.string.video_count, folder.videos.size)
        }
        val newCount = folder.newCountWithinDays(newBadgeDays)
        if (newCount > 0) {
            holder.newBadge.text = newCount.toString()
            holder.newBadge.visibility = View.VISIBLE
        } else {
            holder.newBadge.visibility = View.GONE
        }
        val isCamera = folder.name.equals("Camera", ignoreCase = true) ||
            folder.name.equals("DCIM", ignoreCase = true)
        holder.cameraGlyph.visibility = if (isCamera) View.VISIBLE else View.GONE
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
    }
}
