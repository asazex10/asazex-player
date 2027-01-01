package com.asazex.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.data.VideoRepository
import com.asazex.player.model.VideoItem
import com.asazex.player.util.SplitLogic
import com.asazex.player.util.ThumbnailLoader
import java.util.concurrent.Executors

/**
 * v4.3 second-video picker for দুই ভিডিও একসাথে, reached from the
 * existing video menu and the player More list. The first video is
 * already chosen; this list (existing video row design) picks the
 * second one and opens the split screen. The same video may be
 * picked again. Design unchanged.
 */
class SplitPickActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private var firstUri: Uri? = null
    private var firstTitle: String = ""
    private var firstDurationMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_split_pick)
        // v4.7 accent colour for primary buttons (default = unchanged).
        com.asazex.player.ui.PersonalizeUi.tintAccentButtons(
            findViewById(android.R.id.content), this
        )

        firstUri = intent.getStringExtra(EXTRA_FIRST_URI)?.let { Uri.parse(it) }
        firstTitle = intent.getStringExtra(EXTRA_FIRST_TITLE).orEmpty()
        firstDurationMs = intent.getLongExtra(EXTRA_FIRST_DURATION_MS, 0L)
        if (firstUri == null) {
            Toast.makeText(this, "ভিডিও পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        findViewById<ImageButton>(R.id.splitPickBack)
            .setOnClickListener { finish() }
        findViewById<TextView>(R.id.splitPickFirstName).text =
            "প্রথম ভিডিও: " + firstTitle

        val list = findViewById<RecyclerView>(R.id.splitPickList)
        list.layoutManager = LinearLayoutManager(this)
        val empty = findViewById<TextView>(R.id.splitPickEmpty)
        empty.visibility = View.VISIBLE
        empty.text = "ভিডিও খুঁজছি…"

        executor.execute {
            val videos = try {
                VideoRepository.queryAllVideos(
                    contentResolver,
                    VideoRepository.mediaGeneration(this)
                )
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (videos.isEmpty()) {
                    empty.text =
                        "দ্বিতীয় ভিডিও পাওয়া যায়নি। ফোনে আরেকটা ভিডিও থাকলে এখানে আসবে।"
                } else {
                    empty.visibility = View.GONE
                    list.adapter = PickAdapter(videos) { picked ->
                        openSplit(picked)
                    }
                }
            }
        }
    }

    private fun openSplit(second: VideoItem) {
        val first = firstUri ?: return
        if (!SplitLogic.canPickSecond(first.toString(), second.uri.toString())) {
            Toast.makeText(this, "ভিডিও পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(
            SplitActivity.intent(
                this,
                first, firstTitle, firstDurationMs,
                second.uri, second.title, second.durationMs
            )
        )
        finish()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private inner class PickAdapter(
        private val videos: List<VideoItem>,
        private val onPick: (VideoItem) -> Unit
    ) : RecyclerView.Adapter<PickAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
            val duration: TextView = view.findViewById(R.id.duration)
            val title: TextView = view.findViewById(R.id.title)
            val subtitle: TextView = view.findViewById(R.id.subtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_video_list, parent, false)
            // Picker rows are plain: no menu, NEW, SRT or resume bar.
            view.findViewById<View>(R.id.menuButton).visibility = View.GONE
            view.findViewById<View>(R.id.newLabel).visibility = View.GONE
            view.findViewById<View>(R.id.srtBadge).visibility = View.GONE
            view.findViewById<View>(R.id.resumeProgress).visibility = View.GONE
            view.findViewById<View>(R.id.selectCheck).visibility = View.GONE
            return Holder(view)
        }

        override fun getItemCount(): Int = videos.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val video = videos[position]
            holder.title.text = video.title
            holder.duration.text = video.durationText
            holder.subtitle.visibility = View.VISIBLE
            holder.subtitle.text =
                if (video.bucketName.isNotBlank()) {
                    video.bucketName + "  •  " + video.subtitleText
                } else {
                    video.subtitleText
                }
            ThumbnailLoader.load(contentResolver, video, holder.thumbnail)
            holder.itemView.setOnClickListener { onPick(video) }
        }

        override fun onViewRecycled(holder: Holder) {
            ThumbnailLoader.cancel(holder.thumbnail)
            super.onViewRecycled(holder)
        }
    }

    companion object {
        const val EXTRA_FIRST_URI = "extra_split_first_uri"
        const val EXTRA_FIRST_TITLE = "extra_split_first_title"
        const val EXTRA_FIRST_DURATION_MS = "extra_split_first_duration_ms"

        fun intent(
            context: Context,
            firstUri: Uri,
            firstTitle: String,
            firstDurationMs: Long
        ): Intent = Intent(context, SplitPickActivity::class.java).apply {
            putExtra(EXTRA_FIRST_URI, firstUri.toString())
            putExtra(EXTRA_FIRST_TITLE, firstTitle)
            putExtra(EXTRA_FIRST_DURATION_MS, firstDurationMs)
        }
    }
}
