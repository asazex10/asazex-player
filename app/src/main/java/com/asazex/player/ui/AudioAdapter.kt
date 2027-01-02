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
import com.asazex.player.model.AudioItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.ThumbnailLoader

class AudioAdapter(
    private val onClick: (audio: List<AudioItem>, index: Int) -> Unit,
    private val onMenu: (item: AudioItem, anchor: View) -> Unit = { _, _ -> },
    private val onLongClick: (item: AudioItem) -> Unit = {},
    private val onToggleSelect: (item: AudioItem) -> Unit = {}
) : RecyclerView.Adapter<AudioAdapter.AudioViewHolder>() {

    var selectionMode: Boolean = false
    var selectedKeys: Set<String> = emptySet()

    private var audio: List<AudioItem> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = audio[position].id

    fun submitList(list: List<AudioItem>) {
        val old = audio
        if (old === list) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int) = old[o] == list[n]
        })
        audio = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onViewRecycled(holder: AudioViewHolder) {
        ThumbnailLoader.cancel(holder.thumbnail)
        super.onViewRecycled(holder)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AudioViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_audio, parent, false)
        return AudioViewHolder(view)
    }

    override fun onBindViewHolder(
        holder: AudioViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            if (position in audio.indices) {
                bindSelection(holder, audio[position])
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindSelection(holder: AudioViewHolder, item: AudioItem) {
        val selected = "a${item.id}" in selectedKeys
        holder.title.setTextColor(
            Color.parseColor(if (selected) "#4FC3F7" else "#F5F8FB")
        )
        holder.itemView.setBackgroundColor(
            if (selected) Color.parseColor("#2A3F55") else Color.TRANSPARENT
        )
        holder.selectCheck?.visibility =
            if (selectionMode) View.VISIBLE else View.GONE
        holder.selectCheck?.isChecked = selected
    }

    override fun onBindViewHolder(holder: AudioViewHolder, position: Int) {
        val item = audio[position]
        holder.title.text = item.title
        bindSelection(holder, item)
        holder.subtitle.text = item.artist
        holder.subtitle.visibility =
            if (item.artist.isBlank() || item.artist == "<unknown>") View.GONE else View.VISIBLE
        holder.duration.text = FormatUtils.duration(item.durationMs)
        ThumbnailLoader.loadAudio(
            holder.itemView.context.contentResolver, item.uri, item.id, holder.thumbnail
        )
        holder.itemView.setOnClickListener {
            if (selectionMode) {
                onToggleSelect(item)
            } else {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) onClick(audio, index)
            }
        }
        holder.itemView.setOnLongClickListener { onLongClick(item); true }
        holder.menuButton?.setOnClickListener { onMenu(item, it) }
    }

    override fun getItemCount(): Int = audio.size

    class AudioViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val title: TextView = itemView.findViewById(R.id.title)
        val subtitle: TextView = itemView.findViewById(R.id.subtitle)
        val duration: TextView = itemView.findViewById(R.id.duration)
        val menuButton: ImageButton? = itemView.findViewById(R.id.menuButton)
        val selectCheck: CheckBox? = itemView.findViewById(R.id.selectCheck)
    }

    companion object {
        // Must match MainActivity.SELECTION_PAYLOAD.
        const val PAYLOAD_SELECTION = "selection"
    }
}
