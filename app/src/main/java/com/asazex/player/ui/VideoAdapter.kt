package com.asazex.player.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VideoItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.ThumbnailLoader

class VideoAdapter(
    private val onClick: (videos: List<VideoItem>, index: Int) -> Unit,
    private val onMenu: (video: VideoItem, anchor: View) -> Unit = { _, _ -> },
    private val resumeFraction: (video: VideoItem) -> Float = { 0f }
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    var gridMode: Boolean = false
    private var videos: List<VideoItem> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = videos[position].id

    fun submitList(list: List<VideoItem>) {
        val old = videos
        if (old === list) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int) = old[o] == list[n]
        })
        videos = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onViewRecycled(holder: VideoViewHolder) {
        ThumbnailLoader.cancel(holder.thumbnail)
        super.onViewRecycled(holder)
    }

    override fun getItemViewType(position: Int): Int =
        if (gridMode) VIEW_GRID else VIEW_LIST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val layout = if (viewType == VIEW_GRID) {
            R.layout.item_video_grid
        } else {
            R.layout.item_video_list
        }
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return VideoViewHolder(view)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        val video = videos[position]
        val context = holder.itemView.context
        holder.title.text = video.title
        holder.title.setTextColor(
            ContextCompat.getColor(
                context,
                if (video.isNew) R.color.title_new_blue else R.color.text_primary
            )
        )
        holder.duration.text = FormatUtils.duration(video.durationMs)
        holder.subtitle.text = buildString {
            append(FormatUtils.fileSize(video.sizeBytes))
            val date = FormatUtils.date(video.dateModifiedSec)
            if (date.isNotEmpty()) append("  \u2022  ").append(date)
            if (video.width > 0 && video.height > 0) {
                append("  \u2022  ").append(video.width).append("\u00d7").append(video.height)
            }
        }
        holder.srtBadge.visibility = if (video.hasSrt) View.VISIBLE else View.GONE
        val fraction = resumeFraction(video)
        if (fraction > 0.01f && fraction < 0.99f) {
            holder.resumeProgress.progress = (fraction * 100).toInt()
            holder.resumeProgress.visibility = View.VISIBLE
        } else {
            holder.resumeProgress.visibility = View.GONE
        }
        ThumbnailLoader.load(context.contentResolver, video, holder.thumbnail)
        holder.itemView.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onClick(videos, index)
        }
        holder.menuButton?.setOnClickListener { onMenu(video, it) }
    }

    override fun getItemCount(): Int = videos.size

    class VideoViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val title: TextView = itemView.findViewById(R.id.title)
        val subtitle: TextView = itemView.findViewById(R.id.subtitle)
        val duration: TextView = itemView.findViewById(R.id.duration)
        val srtBadge: TextView = itemView.findViewById(R.id.srtBadge)
        val resumeProgress: ProgressBar = itemView.findViewById(R.id.resumeProgress)
        val menuButton: ImageButton? = itemView.findViewById(R.id.menuButton)
    }

    companion object {
        private const val VIEW_GRID = 0
        private const val VIEW_LIST = 1
    }
}
