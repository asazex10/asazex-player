package com.asazex.player.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.R
import com.asazex.player.model.AudioItem
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.ThumbnailLoader

class AudioAdapter(
    private val onClick: (audio: List<AudioItem>, index: Int) -> Unit
) : RecyclerView.Adapter<AudioAdapter.AudioViewHolder>() {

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

    override fun onBindViewHolder(holder: AudioViewHolder, position: Int) {
        val item = audio[position]
        holder.title.text = item.title
        holder.subtitle.text = item.artist
        holder.subtitle.visibility =
            if (item.artist.isBlank() || item.artist == "<unknown>") View.GONE else View.VISIBLE
        holder.duration.text = FormatUtils.duration(item.durationMs)
        ThumbnailLoader.loadAudio(
            holder.itemView.context.contentResolver, item.uri, item.id, holder.thumbnail
        )
        holder.itemView.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onClick(audio, index)
        }
    }

    override fun getItemCount(): Int = audio.size

    class AudioViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ImageView = itemView.findViewById(R.id.thumbnail)
        val title: TextView = itemView.findViewById(R.id.title)
        val subtitle: TextView = itemView.findViewById(R.id.subtitle)
        val duration: TextView = itemView.findViewById(R.id.duration)
    }
}
