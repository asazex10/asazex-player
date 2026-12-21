package com.asazex.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityMainBinding
import com.asazex.player.model.AudioItem
import com.asazex.player.model.VideoFolder
import com.asazex.player.model.VideoItem
import com.asazex.player.ui.AudioAdapter
import com.asazex.player.ui.FolderAdapter
import com.asazex.player.ui.VideoAdapter
import com.asazex.player.util.FormatUtils
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Screen { FOLDERS, FOLDER_VIDEOS, ALL_VIDEOS, RECENT, MUSIC }
    private enum class Sort { DATE, NAME, SIZE }

    private lateinit var binding: ActivityMainBinding
    private lateinit var playbackStore: PlaybackStore
    private val executor = Executors.newSingleThreadExecutor()

    private var allVideos: List<VideoItem> = emptyList()
    private var allAudio: List<AudioItem> = emptyList()
    private var audioLoaded: Boolean = false
    private var screen = Screen.FOLDERS
    private var selectedFolder: VideoFolder? = null
    private var query: String = ""
    private var sort: Sort = Sort.DATE
    private var gridMode: Boolean = false
    private var permissionGranted: Boolean = false
    private var loading: Boolean = false
    private var cachedFolders: List<VideoFolder> = emptyList()
    private var foldersDirty: Boolean = true
    private var recyclerKey: String = ""
    private val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRunnable = Runnable { render() }

    private val videoAdapter = VideoAdapter(
        onClick = { videos, index -> openPlayer(videos, index) },
        onMenu = { video, anchor -> showVideoMenu(video, anchor) },
        resumeFraction = { video ->
            if (video.durationMs > 0) {
                playbackStore.resumePosition(video.id).toFloat() / video.durationMs
            } else {
                0f
            }
        }
    )
    private val folderAdapter = FolderAdapter { folder ->
        selectedFolder = folder
        screen = Screen.FOLDER_VIDEOS
        render()
    }
    private val audioAdapter = AudioAdapter { audio, index -> openAudioPlayer(audio, index) }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) loadVideos() else render()
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                screen = Screen.MUSIC
                loadAudio()
            } else {
                Toast.makeText(this, R.string.audio_permission_needed, Toast.LENGTH_LONG).show()
            }
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        playbackStore = PlaybackStore(this)
        // Smooth scrolling: fixed-size rows, no item animations, bigger
        // recycled-view pool so fast flings reuse holders instead of inflating.
        binding.recycler.setHasFixedSize(true)
        binding.recycler.itemAnimator = null
        binding.recycler.recycledViewPool.setMaxRecycledViews(0, 24)
        binding.recycler.recycledViewPool.setMaxRecycledViews(1, 24)

        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        gridMode = prefs.getBoolean(KEY_GRID, false)
        sort = Sort.values().getOrElse(prefs.getInt(KEY_SORT, 0)) { Sort.DATE }
        videoAdapter.gridMode = gridMode

        setupTopBar()
        setupChips()
        binding.grantButton.setOnClickListener { requestVideoPermission() }
        binding.resumeFab.setOnClickListener { resumeMostRecent() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    binding.searchBar.visibility == View.VISIBLE -> closeSearch()
                    screen != Screen.FOLDERS -> goHome()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        permissionGranted = hasVideoPermission()
        if (permissionGranted) loadVideos() else requestVideoPermission()
        render()
    }

    override fun onResume() {
        super.onResume()
        // Refresh resume progress bars / recent state after returning from
        // the player, without rebuilding the whole list/layout.
        if (permissionGranted && !loading && allVideos.isNotEmpty()) {
            if (binding.recycler.adapter === videoAdapter) {
                videoAdapter.notifyDataSetChanged()
            }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    // ----- Top bar & chips -----

    private fun setupTopBar() {
        binding.backButton.setOnClickListener { goHome() }
        binding.searchButton.setOnClickListener {
            if (binding.searchBar.visibility == View.VISIBLE) {
                closeSearch()
            } else {
                binding.searchBar.visibility = View.VISIBLE
                binding.searchInput.requestFocus()
            }
        }
        binding.searchClose.setOnClickListener { closeSearch() }
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                query = s?.toString().orEmpty()
                // Debounce: re-filter once typing pauses, not per keystroke.
                searchHandler.removeCallbacks(searchRunnable)
                searchHandler.postDelayed(searchRunnable, 150L)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            actionId == EditorInfo.IME_ACTION_SEARCH
        }
        binding.toggleLayoutButton.setOnClickListener {
            gridMode = !gridMode
            getSharedPreferences(PREFS_UI, MODE_PRIVATE)
                .edit().putBoolean(KEY_GRID, gridMode).apply()
            render()
        }
        binding.settingsButton.setOnClickListener { showSettingsMenu(it) }
    }

    private fun setupChips() {
        binding.chipMusic.setOnClickListener { openMusic() }
        binding.chipPrivacy.setOnClickListener {
            startActivity(Intent(this, VaultActivity::class.java))
        }
        binding.chipShare.setOnClickListener { shareApp() }
        binding.chipVideos.setOnClickListener {
            selectedFolder = null
            screen = Screen.ALL_VIDEOS
            render()
        }
    }

    private fun closeSearch() {
        binding.searchBar.visibility = View.GONE
        binding.searchInput.text?.clear()
        query = ""
        render()
    }

    private fun goHome() {
        selectedFolder = null
        screen = Screen.FOLDERS
        render()
    }

    private fun showSettingsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.settings_menu, popup.menu)
        when (sort) {
            Sort.DATE -> popup.menu.findItem(R.id.sort_date)?.isChecked = true
            Sort.NAME -> popup.menu.findItem(R.id.sort_name)?.isChecked = true
            Sort.SIZE -> popup.menu.findItem(R.id.sort_size)?.isChecked = true
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.sort_date, R.id.sort_name, R.id.sort_size -> {
                    foldersDirty = true
                    sort = when (item.itemId) {
                        R.id.sort_name -> Sort.NAME
                        R.id.sort_size -> Sort.SIZE
                        else -> Sort.DATE
                    }
                    getSharedPreferences(PREFS_UI, MODE_PRIVATE)
                        .edit().putInt(KEY_SORT, sort.ordinal).apply()
                    render()
                    true
                }
                R.id.menu_about -> {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.about)
                        .setMessage(R.string.about_message)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun shareApp() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_text))
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun showVideoMenu(video: VideoItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.video_item_menu, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_play -> {
                    openPlayer(listOf(video), 0)
                    true
                }
                R.id.menu_details -> {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.menu_details)
                        .setMessage(
                            getString(
                                R.string.video_details,
                                video.title,
                                FormatUtils.duration(video.durationMs),
                                FormatUtils.fileSize(video.sizeBytes),
                                video.bucketName
                            )
                        )
                        .setPositiveButton(R.string.ok, null)
                        .show()
                    true
                }
                R.id.menu_share -> {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "video/*"
                        putExtra(Intent.EXTRA_STREAM, video.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun resumeMostRecent() {
        if (allVideos.isEmpty()) {
            Toast.makeText(this, R.string.no_videos, Toast.LENGTH_SHORT).show()
            return
        }
        val byId = allVideos.associateBy { it.id }
        val recent = playbackStore.getRecentIds().mapNotNull { byId[it] }
        if (recent.isNotEmpty()) {
            openPlayer(recent, 0)
        } else {
            openPlayer(sorted(allVideos), 0)
        }
    }

    // ----- Permission -----

    private fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasVideoPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, requiredPermission()) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestVideoPermission() {
        permissionLauncher.launch(requiredPermission())
    }

    private fun openMusic() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            screen = Screen.MUSIC
            if (!audioLoaded) loadAudio()
            render()
        } else {
            audioPermissionLauncher.launch(permission)
        }
    }

    // ----- Data -----

    private fun loadVideos() {
        loading = true
        binding.progress.visibility = View.VISIBLE
        binding.emptyContainer.visibility = View.GONE
        executor.execute {
            val videos = try {
                VideoRepository.queryAllVideos(contentResolver)
            } catch (e: SecurityException) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allVideos = videos
                foldersDirty = true
                loading = false
                binding.progress.visibility = View.GONE
                render()
            }
        }
    }

    private fun loadAudio() {
        loading = true
        binding.progress.visibility = View.VISIBLE
        executor.execute {
            val audio = try {
                VideoRepository.queryAllAudio(contentResolver)
            } catch (e: SecurityException) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allAudio = audio
                audioLoaded = true
                loading = false
                binding.progress.visibility = View.GONE
                render()
            }
        }
    }

    private fun folders(): List<VideoFolder> {
        if (foldersDirty) {
            cachedFolders = allVideos.groupBy { it.bucketId }
                .map { (bucketId, videos) ->
                    VideoFolder(bucketId, videos.first().bucketName, sorted(videos))
                }
                .sortedBy { it.name.lowercase() }
            foldersDirty = false
        }
        return cachedFolders
    }

    /** Only swap LayoutManager/adapter when the screen shape actually changes. */
    private fun setRecycler(key: String, grid: Boolean, adapter: RecyclerView.Adapter<*>) {
        if (recyclerKey == key && binding.recycler.adapter === adapter) return
        recyclerKey = key
        binding.recycler.layoutManager =
            if (grid) GridLayoutManager(this, 3) else LinearLayoutManager(this)
        binding.recycler.adapter = adapter
    }

    private fun sorted(videos: List<VideoItem>): List<VideoItem> = when (sort) {
        Sort.DATE -> videos.sortedByDescending { it.dateModifiedSec }
        Sort.NAME -> videos.sortedBy { it.title.lowercase() }
        Sort.SIZE -> videos.sortedByDescending { it.sizeBytes }
    }

    private fun sortedAudio(audio: List<AudioItem>): List<AudioItem> = when (sort) {
        Sort.DATE -> audio.sortedByDescending { it.dateModifiedSec }
        Sort.NAME -> audio.sortedBy { it.title.lowercase() }
        Sort.SIZE -> audio.sortedByDescending { it.sizeBytes }
    }

    private fun filtered(videos: List<VideoItem>): List<VideoItem> =
        if (query.isBlank()) videos
        else videos.filter { it.title.contains(query, ignoreCase = true) }

    // ----- Rendering -----

    private fun render() {
        binding.toggleLayoutButton.setImageResource(
            if (gridMode) R.drawable.ic_list else R.drawable.ic_grid
        )
        val isHome = screen == Screen.FOLDERS
        binding.chipsScroll.visibility = if (isHome) View.VISIBLE else View.GONE
        binding.backButton.visibility = if (isHome) View.GONE else View.VISIBLE
        binding.screenTitle.text = when (screen) {
            Screen.FOLDERS -> getString(R.string.tab_folders)
            Screen.FOLDER_VIDEOS -> selectedFolder?.name ?: getString(R.string.tab_folders)
            Screen.ALL_VIDEOS -> getString(R.string.title_videos)
            Screen.RECENT -> getString(R.string.tab_recent)
            Screen.MUSIC -> getString(R.string.title_music)
        }

        if (!permissionGranted) {
            showEmpty(getString(R.string.permission_needed), showGrant = true)
            return
        }
        if (loading) {
            binding.emptyContainer.visibility = View.GONE
            return
        }

        when (screen) {
            Screen.FOLDERS -> {
                val list = folders().filter {
                    query.isBlank() || it.name.contains(query, ignoreCase = true)
                }
                setRecycler("folders", false, folderAdapter)
                folderAdapter.submitList(list)
                if (list.isEmpty()) {
                    showEmpty(
                        getString(
                            if (query.isBlank()) R.string.no_videos else R.string.no_results
                        ),
                        showGrant = false
                    )
                } else {
                    hideEmpty()
                }
            }
            Screen.MUSIC -> {
                val list = sortedAudio(
                    if (query.isBlank()) allAudio
                    else allAudio.filter {
                        it.title.contains(query, ignoreCase = true) ||
                            it.artist.contains(query, ignoreCase = true)
                    }
                )
                setRecycler("music", false, audioAdapter)
                audioAdapter.submitList(list)
                if (list.isEmpty()) {
                    showEmpty(
                        getString(
                            if (query.isBlank()) R.string.no_audio else R.string.no_results
                        ),
                        showGrant = false
                    )
                } else {
                    hideEmpty()
                }
            }
            else -> {
                val base: List<VideoItem> = when (screen) {
                    Screen.FOLDER_VIDEOS -> selectedFolder?.videos ?: emptyList()
                    Screen.RECENT -> {
                        val byId = allVideos.associateBy { it.id }
                        playbackStore.getRecentIds().mapNotNull { byId[it] }
                    }
                    else -> allVideos
                }
                val list = if (screen == Screen.RECENT) {
                    filtered(base)
                } else {
                    sorted(filtered(base))
                }
                if (videoAdapter.gridMode != gridMode) {
                    videoAdapter.gridMode = gridMode
                    recyclerKey = ""
                }
                setRecycler("videos-$gridMode", gridMode, videoAdapter)
                videoAdapter.submitList(list)
                if (list.isEmpty()) {
                    val message = when {
                        query.isNotBlank() -> R.string.no_results
                        screen == Screen.RECENT -> R.string.no_recent
                        else -> R.string.no_videos
                    }
                    showEmpty(getString(message), showGrant = false)
                } else {
                    hideEmpty()
                }
            }
        }
    }

    private fun showEmpty(message: String, showGrant: Boolean) {
        binding.emptyText.text = message
        binding.grantButton.visibility = if (showGrant) View.VISIBLE else View.GONE
        binding.emptyContainer.visibility = View.VISIBLE
        binding.recycler.visibility = View.GONE
    }

    private fun hideEmpty() {
        binding.emptyContainer.visibility = View.GONE
        binding.recycler.visibility = View.VISIBLE
    }

    private fun openPlayer(videos: List<VideoItem>, index: Int) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_VIDEO_IDS, videos.map { it.id }.toLongArray())
            putExtra(PlayerActivity.EXTRA_INDEX, index)
            putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_VIDEO)
        }
        startActivity(intent)
    }

    private fun openAudioPlayer(audio: List<AudioItem>, index: Int) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_VIDEO_IDS, audio.map { it.id }.toLongArray())
            putExtra(PlayerActivity.EXTRA_INDEX, index)
            putExtra(PlayerActivity.EXTRA_MEDIA_TYPE, PlayerActivity.MEDIA_AUDIO)
        }
        startActivity(intent)
    }

    companion object {
        private const val PREFS_UI = "ui"
        private const val KEY_GRID = "grid_mode"
        private const val KEY_SORT = "sort"
    }
}
