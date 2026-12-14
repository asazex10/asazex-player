package com.asazex.player.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VideoItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.ThumbnailLoader

class VideoAdapter(
    private val onClick: (videos: List<VideoItem>, index: Int) -> Unit
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    var gridMode: Boolean = true
    private var videos: List<VideoItem> = emptyList()

    fun submitList(list: List<VideoItem>) {
        videos = list
        notifyDataSetChanged()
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
        holder.title.text = video.title
        holder.duration.text = FormatUtils.duration(video.durationMs)
        holder.subtitle.text = buildString {
            append(FormatUtils.fileSize(video.sizeBytes))
            val date = FormatUtils.date(video.dateModifiedSec)
            if (date.isNotEmpty()) append("  •  ").append(date)
            if (video.width > 0 && video.height > 0) {
                append("  •  ").append(video.width).append("×").append(video.height)
            }
        }
        ThumbnailLoader.load(holder.itemView.context.contentResolver, video, holder.thumbnail)
        holder.itemView.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onClick(videos, index)
        }
    }

    override fun getItemCount(): Int = videos.size

    class VideoViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val title: TextView = itemView.findViewById(R.id.title)
        val subtitle: TextView = itemView.findViewById(R.id.subtitle)
        val duration: TextView = itemView.findViewById(R.id.duration)
    }

    companion object {
        private const val VIEW_GRID = 0
        private const val VIEW_LIST = 1
    }
}
