package com.asazex.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityMainBinding
import com.asazex.player.model.VideoFolder
import com.asazex.player.model.VideoItem
import com.asazex.player.ui.FolderAdapter
import com.asazex.player.ui.VideoAdapter
import com.google.android.material.tabs.TabLayout
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Tab { FOLDERS, ALL, RECENT }
    private enum class Sort { DATE, NAME, SIZE }

    private lateinit var binding: ActivityMainBinding
    private lateinit var playbackStore: PlaybackStore
    private val executor = Executors.newSingleThreadExecutor()

    private var allVideos: List<VideoItem> = emptyList()
    private var currentTab = Tab.FOLDERS
    private var selectedFolder: VideoFolder? = null
    private var query: String = ""
    private var sort: Sort = Sort.DATE
    private var gridMode: Boolean = true
    private var permissionGranted: Boolean = false
    private var loading: Boolean = false

    private val videoAdapter = VideoAdapter { videos, index -> openPlayer(videos, index) }
    private val folderAdapter = FolderAdapter { folder ->
        selectedFolder = folder
        render()
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) loadVideos() else render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        playbackStore = PlaybackStore(this)

        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        gridMode = prefs.getBoolean(KEY_GRID, true)
        sort = Sort.values().getOrElse(prefs.getInt(KEY_SORT, 0)) { Sort.DATE }
        videoAdapter.gridMode = gridMode

        setSupportActionBar(binding.toolbar)
        binding.toolbar.title = getString(R.string.app_name)
        binding.toolbar.setNavigationOnClickListener {
            if (selectedFolder != null) {
                selectedFolder = null
                render()
            }
        }

        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.tab_folders))
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.tab_all_videos))
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.tab_recent))
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = when (tab.position) {
                    1 -> Tab.ALL
                    2 -> Tab.RECENT
                    else -> Tab.FOLDERS
                }
                selectedFolder = null
                render()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        binding.grantButton.setOnClickListener { requestVideoPermission() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectedFolder != null) {
                    selectedFolder = null
                    render()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        permissionGranted = hasVideoPermission()
        if (permissionGranted) loadVideos() else requestVideoPermission()
        render()
    }

    override fun onResume() {
        super.onResume()
        // Refresh the Recent tab after returning from the player.
        if (permissionGranted && currentTab == Tab.RECENT) render()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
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
                loading = false
                binding.progress.visibility = View.GONE
                render()
            }
        }
    }

    private fun folders(): List<VideoFolder> =
        allVideos.groupBy { it.bucketId }
            .map { (bucketId, videos) ->
                VideoFolder(bucketId, videos.first().bucketName, sorted(videos))
            }
            .sortedBy { it.name.lowercase() }

    private fun sorted(videos: List<VideoItem>): List<VideoItem> = when (sort) {
        Sort.DATE -> videos.sortedByDescending { it.dateModifiedSec }
        Sort.NAME -> videos.sortedBy { it.title.lowercase() }
        Sort.SIZE -> videos.sortedByDescending { it.sizeBytes }
    }

    private fun filtered(videos: List<VideoItem>): List<VideoItem> =
        if (query.isBlank()) videos
        else videos.filter { it.title.contains(query, ignoreCase = true) }

    // ----- Rendering -----

    private fun render() {
        if (!permissionGranted) {
            showEmpty(getString(R.string.permission_needed), showGrant = true)
            binding.toolbar.title = getString(R.string.app_name)
            binding.toolbar.navigationIcon = null
            return
        }
        if (loading) {
            binding.emptyContainer.visibility = View.GONE
            return
        }

        val folder = selectedFolder
        if (currentTab == Tab.FOLDERS && folder == null) {
            binding.toolbar.title = getString(R.string.app_name)
            binding.toolbar.navigationIcon = null
            val list = folders().filter {
                query.isBlank() || it.name.contains(query, ignoreCase = true)
            }
            binding.recycler.layoutManager =
                if (gridMode) GridLayoutManager(this, 2) else LinearLayoutManager(this)
            binding.recycler.adapter = folderAdapter
            folderAdapter.submitList(list)
            if (list.isEmpty()) {
                showEmpty(
                    getString(if (query.isBlank()) R.string.no_videos else R.string.no_results),
                    showGrant = false
                )
            } else {
                hideEmpty()
            }
            return
        }

        val base: List<VideoItem> = when {
            folder != null -> folder.videos
            currentTab == Tab.RECENT -> {
                val byId = allVideos.associateBy { it.id }
                playbackStore.getRecentIds().mapNotNull { byId[it] }
            }
            else -> allVideos
        }
        val list = if (currentTab == Tab.RECENT && folder == null) {
            filtered(base) // keep recency order
        } else {
            sorted(filtered(base))
        }

        if (folder != null) {
            binding.toolbar.title = folder.name
            binding.toolbar.setNavigationIcon(android.R.drawable.ic_menu_revert)
        } else {
            binding.toolbar.title = getString(R.string.app_name)
            binding.toolbar.navigationIcon = null
        }
        binding.recycler.layoutManager =
            if (gridMode) GridLayoutManager(this, 3) else LinearLayoutManager(this)
        binding.recycler.adapter = videoAdapter
        videoAdapter.gridMode = gridMode
        videoAdapter.submitList(list)

        if (list.isEmpty()) {
            val message = when {
                query.isNotBlank() -> R.string.no_results
                currentTab == Tab.RECENT -> R.string.no_recent
                else -> R.string.no_videos
            }
            showEmpty(getString(message), showGrant = false)
        } else {
            hideEmpty()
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
        }
        startActivity(intent)
    }

    // ----- Menu -----

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        val searchItem = menu.findItem(R.id.action_search)
        val searchView = searchItem.actionView as? SearchView
        searchView?.queryHint = getString(R.string.search_hint)
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(text: String?): Boolean = false
            override fun onQueryTextChange(text: String?): Boolean {
                query = text.orEmpty()
                render()
                return true
            }
        })
        searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                query = ""
                render()
                return true
            }
        })
        when (sort) {
            Sort.DATE -> menu.findItem(R.id.sort_date)?.isChecked = true
            Sort.NAME -> menu.findItem(R.id.sort_name)?.isChecked = true
            Sort.SIZE -> menu.findItem(R.id.sort_size)?.isChecked = true
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        return when (item.itemId) {
            R.id.action_toggle_layout -> {
                gridMode = !gridMode
                prefs.edit().putBoolean(KEY_GRID, gridMode).apply()
                render()
                true
            }
            R.id.sort_date, R.id.sort_name, R.id.sort_size -> {
                item.isChecked = true
                sort = when (item.itemId) {
                    R.id.sort_name -> Sort.NAME
                    R.id.sort_size -> Sort.SIZE
                    else -> Sort.DATE
                }
                prefs.edit().putInt(KEY_SORT, sort.ordinal).apply()
                render()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val PREFS_UI = "ui"
        private const val KEY_GRID = "grid_mode"
        private const val KEY_SORT = "sort"
    }
}
