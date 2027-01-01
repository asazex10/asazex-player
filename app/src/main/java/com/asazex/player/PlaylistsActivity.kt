package com.asazex.player

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PlaylistStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.model.VideoItem
import com.asazex.player.ui.PersonalizeUi
import com.asazex.player.ui.PlainDialogs
import com.asazex.player.util.MediaFileOps
import com.asazex.player.util.ThumbnailLoader
import java.util.concurrent.Executors

/**
 * v5.0 real Playlists screen. Before this, the 'Video Playlist'
 * chip showed a dead-end dialog ("No playlists yet…") with no way
 * to create or open anything. Now:
 *
 *  - List: every playlist with its video count, '+ নতুন
 *    প্লেলিস্ট' create button, ⋮ rename/delete per playlist.
 *    Empty state lives on the screen with the create button.
 *  - Detail: the playlist's videos (thumbnail/title/duration),
 *    tap plays the whole playlist from that video, ⋮ or
 *    long-press removes a video from the playlist (the file
 *    itself is never touched), header ⋮ rename/delete.
 *
 * Storage is the existing PlaylistStore (name + MediaStore ids),
 * so playlists from older versions show up here. Videos deleted
 * from the phone simply stop appearing in the list.
 */
class PlaylistsActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var menuButton: View
    private val store by lazy { PlaylistStore(this) }
    private val executor = Executors.newSingleThreadExecutor()

    /** Open playlist name, or null on the list screen. */
    private var openName: String? = null
    private var allVideos: List<VideoItem> = emptyList()
    private var videosLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)
        PersonalizeUi.tintAccentButtons(findViewById(android.R.id.content), this)
        content = findViewById(R.id.playlistsContent)
        titleView = findViewById(R.id.playlistsTitle)
        subtitleView = findViewById(R.id.playlistsSubtitle)
        menuButton = findViewById(R.id.playlistsMenu)
        findViewById<View>(R.id.playlistsBack).setOnClickListener { goBack() }
        menuButton.setOnClickListener {
            openName?.let { showPlaylistMenu(it) }
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = goBack()
            }
        )
        applyThemeBackground()
        loadVideos()
        render()
    }

    override fun onResume() {
        super.onResume()
        // Playlists/videos may have changed while in the player.
        if (videosLoaded) render()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun goBack() {
        if (openName != null) {
            openName = null
            render()
        } else {
            finish()
        }
    }

    private fun applyThemeBackground() {
        val root = findViewById<View>(R.id.playlistsRoot)
        when (AppSettings(this).theme) {
            "light" -> root.setBackgroundColor(Color.parseColor("#EEF2F6"))
            "black" -> root.setBackgroundColor(Color.BLACK)
            else -> root.setBackgroundResource(R.drawable.bg_home_gradient)
        }
    }

    private fun loadVideos() {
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
                if (isFinishing || isDestroyed) return@runOnUiThread
                allVideos = videos
                videosLoaded = true
                render()
            }
        }
    }

    private fun render() {
        val name = openName
        if (name == null) renderList() else renderDetail(name)
    }

    // ----- List screen -----

    private fun renderList() {
        titleView.text = "Playlists"
        subtitleView.text = "প্লেলিস্ট"
        menuButton.visibility = View.GONE
        content.removeAllViews()
        content.addView(createButton())
        val playlists = store.playlists()
        if (playlists.isEmpty()) {
            content.addView(messageView(
                "এখনো কোনো প্লেলিস্ট নেই।\n" +
                    "উপরের বোতামে চেপে প্রথম প্লেলিস্ট বানাও, " +
                    "তারপর যেকোনো ভিডিওর ⋮ মেনু থেকে " +
                    "\"Add To Playlist\" দিয়ে ভিডিও যোগ করো।"
            ))
            return
        }
        val byId = allVideos.associateBy { it.id }
        playlists.forEach { playlist ->
            val present = playlist.videoIds.count { it in byId }
            val countText = if (!videosLoaded) {
                "${playlist.videoIds.size} videos"
            } else {
                "$present videos • ${present}টি ভিডিও"
            }
            content.addView(playlistRow(playlist, countText))
        }
    }

    private fun createButton(): View = TextView(this).apply {
        text = "+ নতুন প্লেলিস্ট"
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_button_blue)
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(20), dp(14), dp(20), dp(10))
        }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        setOnClickListener { showCreateDialog() }
    }

    private fun playlistRow(
        playlist: MediaFileOps.Playlist,
        countText: String
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(8), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                openName = playlist.name
                render()
            }
            setOnLongClickListener {
                showPlaylistMenu(playlist.name)
                true
            }
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_playlist)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(14) }
        }
        texts.addView(TextView(this).apply {
            text = playlist.name
            textSize = 17f
            setTextColor(Color.parseColor("#F5F8FB"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = countText
            textSize = 13f
            setTextColor(Color.parseColor("#93A1B0"))
        })
        row.addView(texts)
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            contentDescription = "Menu"
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { showPlaylistMenu(playlist.name) }
        })
        return row
    }

    // ----- Detail screen -----

    private fun renderDetail(name: String) {
        val playlist = store.playlists()
            .firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (playlist == null) {
            openName = null
            renderList()
            return
        }
        titleView.text = playlist.name
        menuButton.visibility = View.VISIBLE
        content.removeAllViews()
        if (!videosLoaded) {
            subtitleView.text = "প্লেলিস্ট"
            content.addView(messageView("ভিডিও খোঁজা হচ্ছে…"))
            return
        }
        val byId = allVideos.associateBy { it.id }
        val videos = playlist.videoIds.mapNotNull { byId[it] }
        subtitleView.text = "${videos.size}টি ভিডিও"
        if (videos.isEmpty()) {
            content.addView(messageView(
                "এই প্লেলিস্টে এখনো ভিডিও নেই।\n" +
                    "হোমে যেকোনো ভিডিওর ⋮ মেনু থেকে " +
                    "\"Add To Playlist\" চেপে এই প্লেলিস্ট বাছলেই " +
                    "ভিডিও এখানে আসবে।"
            ))
            return
        }
        videos.forEachIndexed { index, video ->
            content.addView(videoRow(playlist.name, videos, index, video))
        }
    }

    private fun videoRow(
        playlistName: String,
        videos: List<VideoItem>,
        index: Int,
        video: VideoItem
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(8), dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { openPlayer(videos, index) }
            setOnLongClickListener {
                showVideoMenu(playlistName, video)
                true
            }
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(56))
            setBackgroundColor(Color.parseColor("#22303D"))
        }
        ThumbnailLoader.load(contentResolver, video, thumb)
        row.addView(thumb)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(14) }
        }
        texts.addView(TextView(this).apply {
            text = video.title
            textSize = 15f
            setTextColor(Color.parseColor("#F5F8FB"))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = video.durationText + "  •  " + video.subtitleText
            textSize = 12.5f
            setTextColor(Color.parseColor("#93A1B0"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(texts)
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            contentDescription = "Menu"
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { showVideoMenu(playlistName, video) }
        })
        return row
    }

    private fun openPlayer(videos: List<VideoItem>, index: Int) {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_VIDEO_IDS, videos.map { it.id }.toLongArray())
            putExtra(
                PlayerActivity.EXTRA_URIS,
                videos.map { it.uri.toString() }.toTypedArray()
            )
            putExtra(PlayerActivity.EXTRA_TITLES, videos.map { it.title }.toTypedArray())
            putExtra(
                PlayerActivity.EXTRA_PATHS,
                videos.map { it.relativePath }.toTypedArray()
            )
            putExtra(PlayerActivity.EXTRA_INDEX, index)
            putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_VIDEO)
        })
    }

    // ----- Dialogs (plain, always-visible buttons) -----

    private fun nameInput(initial: String): EditText = EditText(this).apply {
        setText(initial)
        setSelection(text.length)
        hint = "প্লেলিস্টের নাম"
        inputType = InputType.TYPE_CLASS_TEXT
        setTextColor(Color.parseColor("#F5F8FB"))
        setHintTextColor(Color.parseColor("#93A1B0"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
    }

    private fun showCreateDialog() {
        val input = nameInput("")
        PlainDialogs.show(
            this,
            title = "নতুন প্লেলিস্ট",
            message = "প্লেলিস্টের একটা নাম দাও।",
            content = input,
            actions = listOf(
                PlainDialogs.Action("বানাও", primary = true) {
                    val name = input.text.toString().trim()
                    when {
                        name.isEmpty() -> toast("নাম দাও আগে")
                        store.create(name) -> {
                            toast("\"$name\" প্লেলিস্ট তৈরি হয়েছে")
                            openName = name
                            render()
                        }
                        else -> toast("এই নামে প্লেলিস্ট আগেই আছে")
                    }
                },
                PlainDialogs.Action("Cancel")
            )
        )
    }

    private fun showPlaylistMenu(name: String) {
        PlainDialogs.show(
            this,
            title = name,
            items = listOf("নাম বদলাও", "প্লেলিস্ট মুছে ফেলো"),
            onItem = { which ->
                if (which == 0) showRenameDialog(name)
                else confirmDeletePlaylist(name)
            },
            actions = listOf(PlainDialogs.Action("Cancel"))
        )
    }

    private fun showRenameDialog(oldName: String) {
        val input = nameInput(oldName)
        PlainDialogs.show(
            this,
            title = "নাম বদলাও",
            message = "নতুন নাম দাও। ভিডিওগুলো আগের মতোই থাকবে।",
            content = input,
            actions = listOf(
                PlainDialogs.Action("নাম বদলাও", primary = true) {
                    val newName = input.text.toString().trim()
                    when {
                        newName.isEmpty() -> toast("নাম দাও আগে")
                        store.rename(oldName, newName) -> {
                            if (openName.equals(oldName, ignoreCase = true)) {
                                openName = newName
                            }
                            toast("নাম বদলে \"$newName\" হয়েছে")
                            render()
                        }
                        else -> toast("এই নামে প্লেলিস্ট আগেই আছে")
                    }
                },
                PlainDialogs.Action("Cancel")
            )
        )
    }

    private fun confirmDeletePlaylist(name: String) {
        PlainDialogs.show(
            this,
            title = "প্লেলিস্ট মুছে ফেলো",
            message = "\"$name\" প্লেলিস্ট মুছে যাবে। " +
                "ভিডিওগুলো ফোনে আগের মতোই থাকবে, শুধু তালিকাটা যাবে।",
            actions = listOf(
                PlainDialogs.Action("মুছে ফেলো", primary = true) {
                    store.delete(name)
                    if (openName.equals(name, ignoreCase = true)) {
                        openName = null
                    }
                    toast("\"$name\" মুছে ফেলা হয়েছে")
                    render()
                },
                PlainDialogs.Action("Cancel")
            )
        )
    }

    private fun showVideoMenu(playlistName: String, video: VideoItem) {
        PlainDialogs.show(
            this,
            title = video.title,
            items = listOf("প্লেলিস্ট থেকে সরাও"),
            onItem = {
                store.removeVideo(playlistName, video.id)
                toast("প্লেলিস্ট থেকে সরানো হয়েছে — ভিডিওটা ফোনে আছে")
                render()
            },
            actions = listOf(PlainDialogs.Action("Cancel"))
        )
    }

    // ----- Small helpers -----

    private fun messageView(text: String): View = TextView(this).apply {
        this.text = text
        textSize = 15.5f
        setTextColor(Color.parseColor("#D7E1EA"))
        setLineSpacing(0f, 1.3f)
        setPadding(dp(24), dp(28), dp(24), dp(12))
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
