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
import com.asazex.player.util.ThumbnailLoader

class VideoAdapter(
    private val onClick: (videos: List<VideoItem>, index: Int) -> Unit,
    private val onMenu: (video: VideoItem, anchor: View) -> Unit = { _, _ -> },
    private val resumeFraction: (video: VideoItem) -> Float = { 0f }
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    var gridMode: Boolean = false
    /** v3.1 View/Sort Fields/Advanced toggles + badge period. */
    var newBadgeDays: Int = 7
    var showDuration: Boolean = true
    var showNewLabel: Boolean = true
    var showInfo: Boolean = true
    var showSrtBadge: Boolean = true
    var showResumeBar: Boolean = true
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
        holder.title.setTextColor(holder.titleColor)
        holder.duration.text = video.durationText
        holder.duration.visibility = if (showDuration) View.VISIBLE else View.GONE
        holder.newLabel.visibility =
            if (showNewLabel && video.isNewWithinDays(newBadgeDays)) {
                View.VISIBLE
            } else {
                View.GONE
            }
        holder.subtitle.text = video.subtitleText
        holder.subtitle.visibility =
            if (showInfo || gridMode) View.VISIBLE else View.GONE
        holder.srtBadge.visibility =
            if (showSrtBadge && video.hasSrt) View.VISIBLE else View.GONE
        val fraction = resumeFraction(video)
        if (showResumeBar && fraction > 0.01f && fraction < 0.99f) {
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
        // Resolved once per holder, not on every bind (v1.9).
        // v3.2: video titles are cyan like the reference (list + grid).
        val titleColor: Int =
            ContextCompat.getColor(itemView.context, R.color.video_title_cyan)
        val newTitleColor: Int =
            ContextCompat.getColor(itemView.context, R.color.title_new_blue)
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val title: TextView = itemView.findViewById(R.id.title)
        val subtitle: TextView = itemView.findViewById(R.id.subtitle)
        val duration: TextView = itemView.findViewById(R.id.duration)
        val newLabel: TextView = itemView.findViewById(R.id.newLabel)
        val srtBadge: TextView = itemView.findViewById(R.id.srtBadge)
        val resumeProgress: ProgressBar = itemView.findViewById(R.id.resumeProgress)
        val menuButton: ImageButton? = itemView.findViewById(R.id.menuButton)
    }

    companion object {
        private const val VIEW_GRID = 0
        private const val VIEW_LIST = 1
    }
}
