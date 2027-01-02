package com.asazex.player.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.VideoItem
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.util.ThumbnailLoader

class VideoAdapter(
    private val onClick: (videos: List<VideoItem>, index: Int) -> Unit,
    private val onMenu: (video: VideoItem, anchor: View) -> Unit = { _, _ -> },
    private val resumeFraction: (video: VideoItem) -> Float = { 0f },
    private val onLongClick: (video: VideoItem) -> Unit = {},
    private val onToggleSelect: (video: VideoItem) -> Unit = {}
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    /** v3.8 multi-select (Copy/Cut many files together). */
    var selectionMode: Boolean = false
    var selectedKeys: Set<String> = emptySet()

    var gridMode: Boolean = false
    /** v3.1 View/Sort Fields/Advanced toggles. */
    var showDuration: Boolean = true
    var showNewLabel: Boolean = true
    var showInfo: Boolean = true
    var showSrtBadge: Boolean = true
    var showResumeBar: Boolean = true

    // v4.7 accent, opt-in; default blue = v4.6 colours exactly.
    var accent: PersonalizeLogic.AccentTheme =
        PersonalizeLogic.accentFor(null)
        set(value) {
            if (field != value) {
                field = value
                // Whole range: only existing holders rebind.
                if (itemCount > 0) {
                    notifyItemRangeChanged(0, itemCount)
                }
            }
        }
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
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o] == list[n] && old[o].watched == list[n].watched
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

    override fun onBindViewHolder(
        holder: VideoViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            // Selection toggle: check/title/background/NEW only,
            // thumbnail and text are not reloaded (v5.1).
            if (position in videos.indices) {
                bindSelection(holder, videos[position])
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindSelection(holder: VideoViewHolder, video: VideoItem) {
        // v3.9 selection: blue-grey row, cyan title, check on thumb.
        val selected = "v${video.id}" in selectedKeys
        holder.title.setTextColor(
            if (selected) {
                Color.parseColor(accent.highlightHex)
            } else {
                holder.titleColor
            }
        )
        holder.itemView.setBackgroundColor(
            if (selected) Color.parseColor("#2A3F55") else Color.TRANSPARENT
        )
        holder.newLabel.visibility =
            if (showNewLabel && video.isNew && !selectionMode) {
                View.VISIBLE
            } else {
                View.GONE
            }
        holder.selectCheck?.visibility =
            if (selectionMode) View.VISIBLE else View.GONE
        holder.selectCheck?.isChecked = selected
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        val video = videos[position]
        val context = holder.itemView.context
        holder.title.text = video.title
        bindSelection(holder, video)
        holder.duration.text = video.durationText
        holder.duration.visibility = if (showDuration) View.VISIBLE else View.GONE
        // v4.7: NEW label + resume bar follow the accent; the
        // default blue keeps pink NEW and the blue bar as before.
        val accentTint = if (accent.isDefault) {
            null
        } else {
            android.content.res.ColorStateList.valueOf(
                Color.parseColor(accent.accentHex)
            )
        }
        holder.newLabel.backgroundTintList = accentTint
        holder.resumeProgress.progressTintList = accentTint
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
            if (selectionMode) {
                onToggleSelect(video)
            } else {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) onClick(videos, index)
            }
        }
        holder.itemView.setOnLongClickListener {
            onLongClick(video); true
        }
        holder.menuButton?.setOnClickListener { onMenu(video, it) }
    }

    override fun getItemCount(): Int = videos.size

    class VideoViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        // Resolved once per holder, not on every bind (v1.9).
        // v3.3: video titles are white like the original screenshots.
        val titleColor: Int =
            ContextCompat.getColor(itemView.context, R.color.text_primary)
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
        val selectCheck: CheckBox? = itemView.findViewById(R.id.selectCheck)
    }

    companion object {
        private const val VIEW_GRID = 0
        private const val VIEW_LIST = 1
        // Must match MainActivity.SELECTION_PAYLOAD.
        const val PAYLOAD_SELECTION = "selection"
    }
}
