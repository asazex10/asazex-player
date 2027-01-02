package com.asazex.player

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.asazex.player.ui.PlainDialogs
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.asazex.player.data.AdminSyncManager
import com.asazex.player.data.AppSettings
import com.asazex.player.data.PersonalizeStore
import com.asazex.player.data.PhotoRepository
import com.asazex.player.data.PlaybackStore
import com.asazex.player.data.PlaylistStore
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.data.VaultMoveController
import com.asazex.player.util.VaultLogic
import com.asazex.player.data.TransferDestination
import com.asazex.player.data.TransferItem
import com.asazex.player.data.VideoRepository
import com.asazex.player.databinding.ActivityMainBinding
import com.asazex.player.model.AudioItem
import com.asazex.player.model.PhotoFolder
import com.asazex.player.model.PhotoItem
import com.asazex.player.model.VideoFolder
import com.asazex.player.model.VideoItem
import com.asazex.player.ui.AudioAdapter
import com.asazex.player.ui.FolderAdapter
import com.asazex.player.ui.PhotoAdapter
import com.asazex.player.ui.PhotoFolderAdapter
import com.asazex.player.ui.MiniAudioBar
import com.asazex.player.ui.TransferController
import com.asazex.player.ui.VoiceControl
import com.asazex.player.util.VoiceCommandLogic
import com.asazex.player.ui.PersonalizeUi
import com.asazex.player.ui.VideoAdapter
import com.asazex.player.ui.ViewSortDialog
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.MovePickerLogic
import com.asazex.player.util.FormatUtils
import com.asazex.player.util.PerfLog
import com.asazex.player.util.ThumbnailLoader
import com.asazex.player.util.MediaFileOps
import com.asazex.player.util.PersonalizeLogic
import com.asazex.player.util.PhotoLogic
import com.asazex.player.data.WatchedStore
import com.asazex.player.util.SettingsLogic
import com.asazex.player.util.VideoFileTools
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Screen {
        FOLDERS, FOLDER_VIDEOS, ALL_VIDEOS, RECENT, MUSIC,
        PHOTOS, PHOTO_FOLDER, ALL_PHOTOS
    }
    private enum class Sort { DATE, NAME, SIZE }

    private lateinit var binding: ActivityMainBinding
    private lateinit var playbackStore: PlaybackStore
    private val executor = Executors.newSingleThreadExecutor()

    private var allVideos: List<VideoItem> = emptyList()
    private var allAudio: List<AudioItem> = emptyList()
    private var audioLoaded: Boolean = false
    private var allPhotos: List<PhotoItem> = emptyList()
    private var photosLoaded: Boolean = false
    private var photoPermissionGranted: Boolean = false
    private var screen = Screen.FOLDERS
    // v4.1: folder asked for by the storage view, opened once the
    // matching list has loaded.
    private var pendingOpenKind: String? = null
    private var pendingOpenBucketId: Long = 0L
    private var pendingOpenPath: String = ""
    private var pendingOpenName: String = ""
    private var selectedFolder: VideoFolder? = null
    private var selectedPhotoFolder: PhotoFolder? = null
    private var cachedPhotoFolders: List<PhotoFolder> = emptyList()
    private var photoFoldersDirty: Boolean = true
    private var query: String = ""
    private var sort: Sort = Sort.DATE
    // v3.1 View/Sort state (persisted in AppSettings).
    private var sortField: String = AppSettings.SORT_DATE
    private var sortAscending: Boolean = false
    private var viewMode: String = AppSettings.VIEW_FOLDERS
    private var gridMode: Boolean = false
    private var permissionGranted: Boolean = false
    private var loading: Boolean = false
    // v3.7: MediaStore generation at last load; reload on return only
    // when media actually changed (Privacy move/restore/delete), so
    // no stale leftover entry and no full rescan every resume.
    private var lastMediaGeneration: Long = -1L
    private var videosLoadedOnce: Boolean = false
    private var cachedFolders: List<VideoFolder> = emptyList()
    private var foldersDirty: Boolean = true
    private var recyclerKey: String = ""
    private var lastHiddenFolders: Set<String>? = null
    private val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRunnable = Runnable { render() }

    // v5.1 smoothness: small render-list cache (max 6 entries). A cached
    // filtered/sorted list is reused only while its source list is
    // the identical object and screen/query/sort inputs match, so a
    // reload (which always installs a fresh source list) or a sort
    // change can never serve a stale list. renderDataVersion also
    // bumps whenever sortedAllCache is cleared (watched badges,
    // sort/view changes, reloads), covering in-place watched stamps.
    private var renderDataVersion: Int = 0
    // key -> (source list object, derived list); few entries only.
    private val renderCache =
        LinkedHashMap<String, Pair<Any, List<*>>>()
    // visibleTransferItems is rebuilt only for a new list object.
    private var transferCacheSource: List<*>? = null
    // Last chip-accent state applied, so render() does not reload
    // five chip drawables on every call.
    private var chipAccentState: String? = null

    @Suppress("UNCHECKED_CAST")
    private fun <T> cachedRenderList(
        source: Any,
        key: String,
        compute: () -> List<T>
    ): List<T> {
        val cached = renderCache[key]
        if (cached != null && cached.first === source) {
            return cached.second as List<T>
        }
        val list = compute()
        renderCache[key] = source to list
        while (renderCache.size > 6) {
            renderCache.remove(renderCache.keys.first())
        }
        return list
    }

    private fun <T> updateVisibleTransferItems(
        list: List<T>,
        itemOf: (T) -> TransferItem
    ) {
        if (transferCacheSource === list) return
        transferCacheSource = list
        visibleTransferItems = list.associate { item ->
            val transfer = itemOf(item)
            transfer.key to transfer
        }
    }

    private fun clearVisibleTransferItems() {
        transferCacheSource = null
        visibleTransferItems = emptyMap()
    }

    // v3.8 speed: one settings instance + preloaded resume map, so
    // render()/row binding does no prefs construction or per-row
    // SharedPreferences lookups.
    private val appSettings: AppSettings by lazy { AppSettings(this) }
    private var resumeMap: Map<Long, Long> = emptyMap()

    // v3.8 Copy/Cut/Paste + multi-select state.
    private lateinit var transferController: TransferController
    private var selectionMode: Boolean = false
    private var selectedKeys: Set<String> = emptySet()
    private var visibleTransferItems: Map<String, TransferItem> = emptyMap()
    private lateinit var miniAudioBar: MiniAudioBar

    // v4.4 ভয়েস দিয়ে চালাও (home): microphone permission is
    // asked only when the menu entry is tapped.
    private var voiceControl: VoiceControl? = null
    private val voicePermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                startVoiceControl()
            } else {
                Toast.makeText(
                    this,
                    "মাইক্রোফোনের অনুমতি না দিলে ভয়েস দিয়ে চালানো যাবে না",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val videoAdapter = VideoAdapter(
        onClick = { videos, index -> openPlayer(videos, index) },
        onMenu = { video, anchor -> showVideoMenu(video, anchor) },
        resumeFraction = { video ->
            if (video.durationMs > 0) {
                (resumeMap[video.id] ?: 0L).toFloat() / video.durationMs
            } else {
                0f
            }
        },
        onLongClick = { video -> enterSelection("v${video.id}") },
        onToggleSelect = { video -> toggleSelection("v${video.id}") }
    )
    private val folderAdapter = FolderAdapter(
        onClick = { folder ->
            selectedFolder = folder
            screen = Screen.FOLDER_VIDEOS
            render()
        },
        onLongClick = { folder -> showFolderLongPressMenu(folder) }
    )
    private val audioAdapter = AudioAdapter(
        onClick = { audio, index -> openAudioPlayer(audio, index) },
        onMenu = { item, _ -> showAudioMenu(item) },
        onLongClick = { item -> enterSelection("a${item.id}") },
        onToggleSelect = { item -> toggleSelection("a${item.id}") }
    )
    private val photoFolderAdapter = PhotoFolderAdapter(
        onClick = { folder ->
            selectedPhotoFolder = folder
            screen = if (folder.isAllPhotos) {
                Screen.ALL_PHOTOS
            } else {
                Screen.PHOTO_FOLDER
            }
            render()
        },
        onLongClick = { folder -> showPhotoFolderCoverMenu(folder) }
    )
    private val photoAdapter = PhotoAdapter(
        onClick = { photos, index -> openPhotoViewer(photos, index) },
        onLongClick = { photo -> enterSelection("p${photo.id}") },
        onMenu = { photo, _ -> showPhotoMenu(photo) },
        onToggleSelect = { photo -> toggleSelection("p${photo.id}") }
    )

    // v4.7 ফোল্ডারের ছবি: pending folder key awaiting the picker.
    private var lastCoverSignature: String? = null
    private var pendingCoverKey: String? = null
    private var pendingCoverName: String = ""
    private val coverLauncher =
        registerForActivityResult(
            ActivityResultContracts.GetContent()
        ) { uri ->
            val key = pendingCoverKey
            pendingCoverKey = null
            if (uri == null || key == null) return@registerForActivityResult
            val name = pendingCoverName
            executor.execute {
                val ok = PersonalizeStore(this).saveFolderCover(key, uri)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this,
                        if (ok) {
                            "$name ফোল্ডারের ছবি বসানো হয়েছে"
                        } else {
                            "ছবিটা বসানো যায়নি, অন্য ছবি দিয়ে চেষ্টা করো"
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    if (ok) applyPersonalize()
                }
            }
        }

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

    private val photoPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            photoPermissionGranted = granted
            if (granted) {
                screen = Screen.PHOTOS
                if (!photosLoaded) loadPhotos()
            }
            // Denied: stay on the Photos section, which shows the Bengali
            // explanation + grant button; videos keep working.
            render()
        }

    // Pending rename awaiting the system write-permission grant (API 30+).
    // v4.7: one path for video/photo/audio.
    private data class PendingRename(
        val uri: Uri, val currentName: String, val newName: String
    )
    private var pendingRename: PendingRename? = null
    private val writeRequestLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val pending = pendingRename
            pendingRename = null
            if (result.resultCode == Activity.RESULT_OK && pending != null) {
                applyRename(pending)
            } else if (pending != null) {
                Toast.makeText(this, R.string.rename_failed, Toast.LENGTH_LONG).show()
            }
        }

    // Trash/delete confirmation (API 30+); reload the list either way.
    private var pendingTrashIsPhoto: Boolean = false
    private val trashLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                Toast.makeText(
                    this,
                    if (pendingTrashIsPhoto) R.string.photo_deleted
                    else R.string.deleted_video,
                    Toast.LENGTH_SHORT
                ).show()
            }
            pendingTrashIsPhoto = false
            if (permissionGranted) loadVideos()
            if (photosLoaded && photoPermissionGranted) loadPhotos()
        }

    // v3.0 true Privacy move: verified copy, then original deleted.
    private var vaultProgress: AlertDialog? = null
    private val vaultDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            vaultMover.onConsentResult(result.resultCode == Activity.RESULT_OK)
        }
    private val vaultMover: VaultMoveController by lazy {
        VaultMoveController(
            activity = this,
            executor = executor,
            launchConsent = { sender ->
                vaultProgress?.dismiss()
                vaultProgress = null
                vaultDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            onBusy = { busy ->
                if (busy) {
                    if (vaultProgress == null) {
                        vaultProgress =
                            showProgressDialog(getString(R.string.vault_moving))
                    }
                } else {
                    vaultProgress?.dismiss()
                    vaultProgress = null
                }
            },
            onDone = {
                if (permissionGranted) loadVideos()
                if (photosLoaded && photoPermissionGranted) loadPhotos()
            }
        )
    }

    // v3.8 CUT paste: system consent deletes gallery originals only
    // after the pasted copies verified.
    private val transferDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            transferController.onDeleteConsentResult(
                result.resultCode == Activity.RESULT_OK
            )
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
        // v5.1: keep more recently-bound rows ready so short
        // back-and-forth scrolls rebind nothing. Selection and
        // resume refreshes notify the whole range (payload/full),
        // so cached rows can never show a stale check/NEW label.
        binding.recycler.setItemViewCacheSize(16)
        binding.recycler.recycledViewPool.setMaxRecycledViews(0, 24)
        binding.recycler.recycledViewPool.setMaxRecycledViews(1, 24)

        ThumbnailLoader.initDiskCache(cacheDir)
        transferController = TransferController(
            activity = this,
            executor = executor,
            launchDeleteConsent = { sender ->
                transferDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            currentDestination = { currentTransferDestination() },
            onChanged = {
                VideoRepository.invalidateCache()
                if (permissionGranted) loadVideos()
                if (photosLoaded && photoPermissionGranted) loadPhotos()
                if (audioLoaded) loadAudio()
            }
        )
        transferController.attach(binding.root)
        // v3.9 mini audio bar above the bottom edge / selection bar.
        miniAudioBar = MiniAudioBar(
            activity = this,
            bottomMarginDp = { if (transferController.selectionVisible) 72 else 0 },
            onVisibilityChanged = { visible ->
                val params = binding.resumeFab.layoutParams as
                    android.widget.FrameLayout.LayoutParams
                params.bottomMargin = ((if (visible) 76 else 16) *
                    resources.displayMetrics.density).toInt()
                binding.resumeFab.layoutParams = params
            }
        )
        miniAudioBar.attach(binding.root)
        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        gridMode = prefs.getBoolean(KEY_GRID, false)
        sort = Sort.values().getOrElse(prefs.getInt(KEY_SORT, 0)) { Sort.DATE }
        sortField = appSettings.sortField
        sortAscending = appSettings.sortAscending
        viewMode = appSettings.viewMode
        if (viewMode == AppSettings.VIEW_FILES) screen = Screen.ALL_VIDEOS
        videoAdapter.gridMode = gridMode
        applyAppSettings()

        setupTopBar()
        setupChips()
        binding.grantButton.setOnClickListener {
            if (isPhotoScreen()) requestPhotoPermission() else requestVideoPermission()
        }
        binding.resumeFab.setOnClickListener { resumeMostRecent() }
        binding.resumeFab.setOnLongClickListener {
            showPlaylists()
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selectionMode -> exitSelection()
                    binding.searchBar.visibility == View.VISIBLE -> closeSearch()
                    screen == Screen.PHOTO_FOLDER || screen == Screen.ALL_PHOTOS -> {
                        selectedPhotoFolder = null
                        screen = Screen.PHOTOS
                        render()
                    }
                    screen != Screen.FOLDERS -> goHome()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        // v2.4 Admin Sync: opt-in only, silent. v3.8: deferred a few
        // seconds so startup/first folder paint is never competing
        // with sync snapshot collection.
        binding.root.postDelayed({ AdminSyncManager.syncAsync(this) }, 2_500L)
        photoPermissionGranted = hasPhotoPermission()
        permissionGranted = hasVideoPermission()
        if (permissionGranted) loadVideos() else requestVideoPermission()
        render()
        // v4.1 storage view may have asked for a folder.
        handleOpenFolderIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenFolderIntent(intent)
    }

    /** v4.1: remember the storage-view folder, open it when loaded. */
    private fun handleOpenFolderIntent(intent: Intent?) {
        val kind = intent?.getStringExtra(EXTRA_OPEN_KIND) ?: return
        pendingOpenKind = kind
        pendingOpenBucketId =
            intent.getLongExtra(EXTRA_OPEN_BUCKET_ID, 0L)
        pendingOpenPath = intent.getStringExtra(EXTRA_OPEN_PATH) ?: ""
        pendingOpenName = intent.getStringExtra(EXTRA_OPEN_NAME) ?: ""
        tryOpenPendingFolder()
    }

    private fun tryOpenPendingFolder() {
        val kind = pendingOpenKind ?: return
        when (kind) {
            "video" -> {
                if (allVideos.isEmpty()) return
                val folder = folders().firstOrNull {
                    it.bucketId == pendingOpenBucketId
                } ?: folders().firstOrNull { folder ->
                    folder.videos.any {
                        it.relativePath.trim('/') ==
                            pendingOpenPath.trim('/')
                    }
                } ?: folders().firstOrNull { it.name == pendingOpenName }
                pendingOpenKind = null
                if (folder != null) {
                    if (selectionMode) exitSelection()
                    selectedFolder = folder
                    screen = Screen.FOLDER_VIDEOS
                    render()
                }
            }
            "photo" -> {
                if (!photosLoaded) {
                    openPhotos()
                    return
                }
                val folder = photoFolders().firstOrNull {
                    it.bucketId == pendingOpenBucketId
                } ?: photoFolders().firstOrNull { folder ->
                    folder.photos.any {
                        it.relativePath.trim('/') ==
                            pendingOpenPath.trim('/')
                    }
                } ?: photoFolders().firstOrNull {
                    it.name == pendingOpenName
                }
                pendingOpenKind = null
                if (folder != null) {
                    if (selectionMode) exitSelection()
                    selectedPhotoFolder = folder
                    screen = if (folder.isAllPhotos) {
                        Screen.ALL_PHOTOS
                    } else {
                        Screen.PHOTO_FOLDER
                    }
                    render()
                }
            }
            "audio" -> {
                pendingOpenKind = null
                openMusic()
            }
            else -> pendingOpenKind = null
        }
    }

    override fun onResume() {
        super.onResume()
        if (::miniAudioBar.isInitialized) miniAudioBar.onResume()
        resumeMap = playbackStore.resumeMap()
        if (::transferController.isInitialized) {
            transferController.refreshPasteBar()
        }
        // v2.9: Settings may have changed theme/FAB/badge/grid/hidden.
        applyAppSettings()
        // v3.3: returning from the player may have watched a video:
        // its NEW label and the folder badge must drop at once.
        if (allVideos.isNotEmpty()) applyWatched()
        // v3.7: returning from Privacy (move/restore) or another app
        // must not show a stale list with a leftover entry. Reload
        // only when the MediaStore generation changed.
        if (permissionGranted && !loading && videosLoadedOnce) {
            val generation = VideoRepository.mediaGeneration(this)
            if (generation >= 0 && generation != lastMediaGeneration) {
                loadVideos()
                if (photosLoaded && photoPermissionGranted) loadPhotos()
            } else if (allVideos.isNotEmpty()) {
                render()
            }
        }
        // Photo viewer deleted/locked a photo: refresh the photo lists.
        if (PhotoViewActivity.photosChanged) {
            PhotoViewActivity.photosChanged = false
            if (photosLoaded && photoPermissionGranted) loadPhotos()
        }
        // Refresh resume progress bars / recent state after returning from
        // the player, without rebuilding the whole list/layout.
        if (permissionGranted && !loading && allVideos.isNotEmpty()) {
            if (binding.recycler.adapter === videoAdapter &&
                videoAdapter.itemCount > 0
            ) {
                // v5.1: whole range, but RecyclerView only rebinds
                // holders that exist (visible + item-view cache), so
                // cached rows cannot keep a stale NEW/resume bar
                // after returning from the player. Far rows have no
                // holder and bind fresh when scrolled to.
                videoAdapter.notifyItemRangeChanged(
                    0, videoAdapter.itemCount
                )
            }
        }
    }

    override fun onPause() {
        if (::miniAudioBar.isInitialized) miniAudioBar.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        searchHandler.removeCallbacks(searchRunnable)
        voiceControl?.destroy()
        voiceControl = null
        executor.shutdown()
        super.onDestroy()
    }

    // ----- Top bar & chips -----

    private fun setupTopBar() {
        binding.backButton.setOnClickListener {
            if (screen == Screen.PHOTO_FOLDER || screen == Screen.ALL_PHOTOS) {
                selectedPhotoFolder = null
                screen = Screen.PHOTOS
                render()
            } else {
                goHome()
            }
        }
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
                searchHandler.removeCallbacks(searchRunnable)
                if (query.isBlank()) {
                    // Clearing restores the full list at once.
                    render()
                } else {
                    // Debounce: re-filter once typing pauses (150ms),
                    // not on every keystroke.
                    searchHandler.postDelayed(searchRunnable, 150L)
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                // Submit applies the search now, not after debounce.
                searchHandler.removeCallbacks(searchRunnable)
                render()
                true
            } else {
                false
            }
        }
        binding.toggleLayoutButton.setOnClickListener { showViewSortDialog() }
        // v3.1: profile icon opens Profile; long-press keeps the old
        // settings menu (sort / Settings / Playlists / Admin / About).
        binding.settingsButton.setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java))
        }
        binding.settingsButton.setOnLongClickListener {
            showSettingsMenu(it)
            true
        }
    }

    private fun setupChips() {
        binding.chipMusic.setOnClickListener { openMusic() }
        binding.chipPhotos.setOnClickListener { openPhotos() }
        binding.chipPrivacy.setOnClickListener {
            startActivity(Intent(this, VaultActivity::class.java))
        }
        binding.chipShare.setOnClickListener { shareApp() }
        // v3.1: chip is now Video Playlist. All Videos stays reachable
        // via View Mode > Files and the long-press profile menu.
        binding.chipVideos.setOnClickListener { showPlaylists() }
        binding.chipVideos.setOnLongClickListener {
            openAllVideos()
            true
        }
    }

    private fun openAllVideos() {
        selectedFolder = null
        screen = Screen.ALL_VIDEOS
        render()
    }

    /** v3.1 View / Sort dialog; Done persists and re-renders. */
    private fun showViewSortDialog() {
        val settings = appSettings
        ViewSortDialog.show(
            this,
            ViewSortDialog.State(
                viewMode = viewMode,
                gridMode = gridMode,
                sortField = sortField,
                ascending = sortAscending,
                showDuration = settings.showDuration,
                showNewLabel = settings.showNewLabel,
                showVideoInfo = settings.showVideoInfo,
                showSrtBadge = settings.showSrtBadge,
                showResumeBar = settings.showResumeBar
            )
        ) { state ->
            viewMode = state.viewMode
            gridMode = state.gridMode
            sortField = state.sortField
            sortAscending = state.ascending
            settings.viewMode = state.viewMode
            settings.gridMode = state.gridMode
            settings.sortField = state.sortField
            settings.sortAscending = state.ascending
            settings.showDuration = state.showDuration
            settings.showNewLabel = state.showNewLabel
            settings.showVideoInfo = state.showVideoInfo
            settings.showSrtBadge = state.showSrtBadge
            settings.showResumeBar = state.showResumeBar
            sort = when (sortField) {
                AppSettings.SORT_TITLE -> Sort.NAME
                AppSettings.SORT_SIZE -> Sort.SIZE
                else -> Sort.DATE
            }
            foldersDirty = true
            photoFoldersDirty = true
            sortedAllCache = null
            applyAppSettings()
            when {
                state.viewMode == AppSettings.VIEW_FILES &&
                    (screen == Screen.FOLDERS || screen == Screen.ALL_VIDEOS) ->
                    screen = Screen.ALL_VIDEOS
                state.viewMode != AppSettings.VIEW_FILES &&
                    screen == Screen.ALL_VIDEOS -> {
                    selectedFolder = null
                    screen = Screen.FOLDERS
                }
            }
            selectedFolder?.let { current ->
                selectedFolder = folders().firstOrNull {
                    it.bucketId == current.bucketId
                } ?: current
            }
            render()
        }
    }

    private fun closeSearch() {
        searchHandler.removeCallbacks(searchRunnable)
        binding.searchBar.visibility = View.GONE
        // Clearing fires the watcher, which renders immediately
        // for a blank query; query is already blank by then.
        binding.searchInput.text?.clear()
        query = ""
        render()
    }

    private fun goHome() {
        if (selectionMode) exitSelection()
        selectedFolder = null
        selectedPhotoFolder = null
        screen = Screen.FOLDERS
        render()
    }

    private fun isPhotoScreen(): Boolean =
        screen == Screen.PHOTOS || screen == Screen.PHOTO_FOLDER ||
            screen == Screen.ALL_PHOTOS

    /** v2.9 Settings applied to home: theme, badge period, grid default. */
    private fun applyAppSettings() {
        val settings = appSettings
        when (settings.theme) {
            SettingsLogic.THEME_BLACK ->
                binding.root.setBackgroundColor(Color.BLACK)
            SettingsLogic.THEME_BLUE ->
                binding.root.setBackgroundColor(Color.parseColor("#0A1F44"))
            else -> binding.root.setBackgroundResource(
                R.drawable.bg_home_gradient_v32
            )
        }
        videoAdapter.showDuration = settings.showDuration
        videoAdapter.showNewLabel = settings.showNewLabel
        videoAdapter.showInfo = settings.showVideoInfo
        videoAdapter.showSrtBadge = settings.showSrtBadge
        videoAdapter.showResumeBar = settings.showResumeBar
        updateFolderHighlight()
        if (lastHiddenFolders != settings.hiddenFolders) {
            lastHiddenFolders = settings.hiddenFolders
            foldersDirty = true
        }
        gridMode = settings.gridMode
        videoAdapter.gridMode = gridMode
        applyPersonalize()
        // Pick up View/Sort changes (incl. Settings reset) on resume.
        if (sortField != settings.sortField ||
            sortAscending != settings.sortAscending ||
            viewMode != settings.viewMode
        ) {
            sortField = settings.sortField
            sortAscending = settings.sortAscending
            viewMode = settings.viewMode
            foldersDirty = true
            sortedAllCache = null
        }
    }

    /**
     * v4.7 নিজের মতো সাজানো on home: background photo, accent
     * colour and folder covers. All opt-in; with defaults this
     * leaves the v4.6 screen pixel-identical (FAB tint is set to
     * the same #2F9BFF, chips keep their drawable, no photo).
     */
    private fun applyPersonalize() {
        if (!::binding.isInitialized) return
        val accent = appSettings.accent
        folderAdapter.accent = accent
        photoFolderAdapter.accent = accent
        videoAdapter.accent = accent
        val covers = PersonalizeStore(this).allCoverFiles()
        val signature = covers.entries
            .joinToString("|") { it.key + "@" + it.value.lastModified() }
        if (signature != lastCoverSignature) {
            lastCoverSignature = signature
            folderAdapter.coverFiles = covers
            photoFolderAdapter.coverFiles = covers
        }
        binding.resumeFab.backgroundTintList =
            android.content.res.ColorStateList.valueOf(
                Color.parseColor(accent.fabHex)
            )
        if (!accent.isDefault) {
            binding.grantButton.backgroundTintList =
                android.content.res.ColorStateList.valueOf(
                    Color.parseColor(accent.accentHex)
                )
        }
        PersonalizeUi.applyHomeBackground(binding.root)
        updateChipAccents()
    }

    /**
     * v4.7: with a non-default accent the chip of the open section
     * takes the accent colour; default blue keeps every chip's
     * original drawable exactly as v4.6.
     */
    private fun updateChipAccents() {
        if (!::binding.isInitialized) return
        // v5.1: render() calls this every time; reloading five
        // chip backgrounds each call is wasted main-thread work.
        // Accent or screen change is the only input that matters.
        val state = appSettings.accent.accentHex + "|" + screen
        if (state == chipAccentState) return
        chipAccentState = state
        val chips = listOf(
            binding.chipMusic, binding.chipPrivacy, binding.chipShare,
            binding.chipVideos, binding.chipPhotos
        )
        val accent = appSettings.accent
        if (accent.isDefault) {
            chips.forEach {
                it.setBackgroundResource(R.drawable.bg_home_chip)
            }
            return
        }
        val active = when (screen) {
            Screen.MUSIC -> binding.chipMusic
            Screen.PHOTOS, Screen.PHOTO_FOLDER, Screen.ALL_PHOTOS ->
                binding.chipPhotos
            Screen.ALL_VIDEOS, Screen.FOLDER_VIDEOS, Screen.RECENT ->
                binding.chipVideos
            Screen.FOLDERS -> null
        }
        val density = resources.displayMetrics.density
        chips.forEach { chip ->
            if (chip === active) {
                // Same accent colour/shape as PersonalizeUi, plus a
                // subtle pressed ripple like the default chips.
                val mask = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 20f * density
                    setColor(Color.WHITE)
                }
                chip.background = RippleDrawable(
                    ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
                    PersonalizeUi.chipBackground(this, density),
                    mask
                )
            } else {
                chip.setBackgroundResource(R.drawable.bg_home_chip)
            }
        }
    }

    /** Last-played folder name in cyan (reference home). */
    private fun updateFolderHighlight() {
        val recentId = playbackStore.getRecentIds().firstOrNull()
        folderAdapter.highlightBucketId =
            allVideos.firstOrNull { it.id == recentId }?.bucketId
    }

    /**
     * v4.0: long-press a folder — mark all its videos watched
     * (clears the red badge) or hide the folder, as before.
     */
    private fun showFolderLongPressMenu(folder: VideoFolder) {
        val unseen = folder.newCount
        val key = PersonalizeLogic.folderKey(
            folder.videos.firstOrNull()?.relativePath, folder.name
        )
        val hasCover = PersonalizeStore(this).hasCover(key)
        val items = mutableListOf(
            "সব ভিডিও দেখা হয়েছে ধরো" +
                if (unseen > 0) " (লাল সংখ্যা $unseen মুছবে)" else "",
            "ফোল্ডারের ছবি বসাও"
        )
        if (hasCover) items.add("ফোল্ডারের ছবি মুছো")
        items.add("ফোল্ডার লুকাও")
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "ফোল্ডারের ছবি বসাও" -> {
                        pendingCoverKey = key
                        pendingCoverName = folder.name
                        coverLauncher.launch("image/*")
                    }
                    "ফোল্ডারের ছবি মুছো" -> {
                        PersonalizeStore(this).removeFolderCover(key)
                        applyPersonalize()
                        Toast.makeText(
                            this,
                            "${folder.name} ফোল্ডারের ছবি মোছা হয়েছে",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    "ফোল্ডার লুকাও" -> confirmHideFolder(folder)
                    else -> markFolderWatched(folder)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** v4.7: long-press a photo folder to set/remove its cover. */
    private fun showPhotoFolderCoverMenu(folder: PhotoFolder) {
        val key = PersonalizeLogic.folderKey(
            folder.photos.firstOrNull()?.relativePath, folder.name
        )
        val hasCover = PersonalizeStore(this).hasCover(key)
        val items = mutableListOf("ফোল্ডারের ছবি বসাও")
        if (hasCover) items.add("ফোল্ডারের ছবি মুছো")
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    pendingCoverKey = key
                    pendingCoverName = folder.name
                    coverLauncher.launch("image/*")
                } else {
                    PersonalizeStore(this).removeFolderCover(key)
                    applyPersonalize()
                    Toast.makeText(
                        this,
                        "${folder.name} ফোল্ডারের ছবি মোছা হয়েছে",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun markFolderWatched(folder: VideoFolder) {
        WatchedStore(this).markAllWatched(
            folder.videos.map { Triple(it.id, it.relativePath, it.title) }
        )
        folder.videos.forEach { it.watched = true }
        foldersDirty = true
        sortedAllCache = null
        render()
        Toast.makeText(
            this,
            "${folder.name}-এর সব ভিডিও দেখা হয়েছে ধরা হলো",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun confirmHideFolder(folder: VideoFolder) {
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setMessage(
                "এই ফোল্ডারটা হোম থেকে লুকাবে? Settings > List > " +
                    "Hidden folders থেকে আবার দেখাতে পারবে।"
            )
            .setPositiveButton(R.string.hide_folder) { _, _ ->
                appSettings.hideFolder(folder.name)
                foldersDirty = true
                render()
                Toast.makeText(
                    this, "${folder.name} লুকানো হয়েছে", Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSettingsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.settings_menu, popup.menu)
        when (sort) {
            Sort.DATE -> popup.menu.findItem(R.id.sort_date)?.isChecked = true
            Sort.NAME -> popup.menu.findItem(R.id.sort_name)?.isChecked = true
            Sort.SIZE -> popup.menu.findItem(R.id.sort_size)?.isChecked = true
        }
        popup.menu.findItem(R.id.menu_quit)?.isVisible =
            appSettings.quitButton
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_all_videos -> {
                    openAllVideos()
                    true
                }
                R.id.sort_date, R.id.sort_name, R.id.sort_size -> {
                    foldersDirty = true
                    photoFoldersDirty = true
                    sort = when (item.itemId) {
                        R.id.sort_name -> Sort.NAME
                        R.id.sort_size -> Sort.SIZE
                        else -> Sort.DATE
                    }
                    getSharedPreferences(PREFS_UI, MODE_PRIVATE)
                        .edit().putInt(KEY_SORT, sort.ordinal).apply()
                    sortField = when (sort) {
                        Sort.NAME -> AppSettings.SORT_TITLE
                        Sort.SIZE -> AppSettings.SORT_SIZE
                        Sort.DATE -> AppSettings.SORT_DATE
                    }
                    sortAscending = sort == Sort.NAME
                    appSettings.also {
                        it.sortField = sortField
                        it.sortAscending = sortAscending
                    }
                    sortedAllCache = null
                    // Refresh the open folder so its list uses the new sort
                    selectedFolder?.let { current ->
                        selectedFolder = folders().firstOrNull {
                            it.bucketId == current.bucketId
                        } ?: current
                    }
                    selectedPhotoFolder?.let { current ->
                        selectedPhotoFolder = photoFolders().firstOrNull {
                            it.bucketId == current.bucketId
                        } ?: current
                    }
                    render()
                    true
                }
                R.id.menu_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                R.id.menu_quit -> {
                    finishAffinity()
                    true
                }
                R.id.menu_admin_panel -> {
                    startActivity(Intent(this, AdminActivity::class.java))
                    true
                }
                R.id.menu_playlists -> {
                    showPlaylists()
                    true
                }
                R.id.menu_duplicates -> {
                    startActivity(
                        Intent(this, ToolsActivity::class.java).putExtra(
                            ToolsActivity.EXTRA_MODE,
                            ToolsActivity.MODE_DUPLICATES
                        )
                    )
                    true
                }
                R.id.menu_storage -> {
                    startActivity(
                        Intent(this, ToolsActivity::class.java).putExtra(
                            ToolsActivity.EXTRA_MODE,
                            ToolsActivity.MODE_STORAGE
                        )
                    )
                    true
                }
                R.id.menu_voice -> {
                    openVoiceControl()
                    true
                }
                R.id.menu_dialogue -> {
                    startActivity(
                        Intent(this, DialogueSearchActivity::class.java)
                    )
                    true
                }
                R.id.menu_about -> {
                    val versionName = try {
                        packageManager.getPackageInfo(packageName, 0).versionName
                    } catch (e: Exception) {
                        null
                    }
                    AlertDialog.Builder(this)
                        .setTitle(R.string.about)
                        .setMessage(
                            "NS. Player v" + (versionName ?: "2.7") +
                                "\nA free Android video gallery and player app."
                        )
                        .setPositiveButton(R.string.ok, null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    // ----- v4.4 ভয়েস দিয়ে চালাও (home voice search / folder) -----

    private fun openVoiceControl() {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startVoiceControl()
        } else {
            voicePermissionLauncher.launch(
                Manifest.permission.RECORD_AUDIO
            )
        }
    }

    private fun startVoiceControl() {
        if (voiceControl == null) {
            voiceControl = VoiceControl(
                activity = this,
                hintText = "ভিডিওর নাম বলো, খুঁজে দেব। " +
                    "বা ফোল্ডারের নাম বলো, যেমন: Camera ফোল্ডার খোলো",
                onHeard = { heard -> executeHomeVoice(heard) }
            )
        }
        voiceControl?.start()
    }

    private fun executeHomeVoice(heard: String) {
        val parsed = VoiceCommandLogic.parse(heard)
        // A player command said on the home screen: say what to
        // say here instead of searching for the command word.
        if (parsed.command != VoiceCommandLogic.Command.UNKNOWN &&
            parsed.command != VoiceCommandLogic.Command.SEARCH
        ) {
            Toast.makeText(
                this,
                "শুনেছি: $heard\nহোমে ভিডিওর নাম বা ফোল্ডারের নাম বলো",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val queryText = parsed.query.ifBlank { heard.trim() }
        // Folder named? Open it.
        val folderList = folders()
        val folderIndex = VoiceCommandLogic.matchFolderIndex(
            queryText, folderList.map { it.name }
        )
        if (folderIndex >= 0) {
            val folder = folderList[folderIndex]
            closeSearch()
            selectedFolder = folder
            screen = Screen.FOLDER_VIDEOS
            render()
            Toast.makeText(
                this, "${folder.name} ফোল্ডার খোলা হলো",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        // Otherwise search video titles with the heard words, using
        // the existing search bar so the query stays visible.
        selectedFolder = null
        screen = Screen.ALL_VIDEOS
        binding.searchBar.visibility = View.VISIBLE
        binding.searchInput.setText(queryText)
        binding.searchInput.setSelection(queryText.length)
        query = queryText
        render()
        Toast.makeText(
            this, "খোঁজা হচ্ছে: $queryText", Toast.LENGTH_SHORT
        ).show()
    }

    private fun shareApp() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_text))
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    // ----- v3.8 multi-select + Copy/Cut/Paste -----

    private fun videoTransferItem(video: VideoItem) = TransferItem(
        key = "v${video.id}",
        displayName = video.title,
        mimeType = video.mimeType.ifBlank { "video/*" },
        sizeBytes = video.sizeBytes,
        galleryUri = video.uri,
        relativePath = video.relativePath
    )

    private fun photoTransferItem(photo: PhotoItem) = TransferItem(
        key = "p${photo.id}",
        displayName = photo.title,
        mimeType = photo.mimeType.ifBlank { "image/*" },
        sizeBytes = photo.sizeBytes,
        galleryUri = photo.uri,
        relativePath = photo.relativePath
    )

    private fun audioTransferItem(item: AudioItem) = TransferItem(
        key = "a${item.id}",
        displayName = item.displayName.ifBlank { item.title },
        mimeType = item.mimeType.ifBlank { "audio/*" },
        sizeBytes = item.sizeBytes,
        galleryUri = item.uri,
        relativePath = item.relativePath
    )

    private fun enterSelection(key: String) {
        selectionMode = true
        selectedKeys = setOf(key)
        syncSelectionUi()
    }

    private fun toggleSelection(key: String) {
        selectedKeys = FileTransferLogic.toggleSelection(selectedKeys, key)
        if (selectedKeys.isEmpty()) {
            exitSelection()
        } else {
            syncSelectionUi()
        }
    }

    /**
     * v5.1: selection visuals only. Whole-range payload notify:
     * RecyclerView rebinds only holders that exist (visible +
     * item-view cache) and adapters handle the payload by updating
     * check/title/background/new-label without reloading the
     * thumbnail, so toggling one item no longer rebinds every row.
     * Off-screen rows bind fresh with current selection on scroll.
     */
    private fun notifySelectionChanged() {
        val adapter = binding.recycler.adapter ?: return
        if (adapter.itemCount > 0) {
            adapter.notifyItemRangeChanged(
                0, adapter.itemCount, SELECTION_PAYLOAD
            )
        }
    }

    private fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
        if (::transferController.isInitialized) {
            transferController.hideSelection()
        }
        syncAdapterSelection()
        notifySelectionChanged()
    }

    private fun syncAdapterSelection() {
        videoAdapter.selectionMode = selectionMode
        videoAdapter.selectedKeys = selectedKeys
        photoAdapter.selectionMode = selectionMode
        photoAdapter.selectedKeys = selectedKeys
        audioAdapter.selectionMode = selectionMode
        audioAdapter.selectedKeys = selectedKeys
    }

    private fun syncSelectionUi() {
        syncAdapterSelection()
        notifySelectionChanged()
        if (selectionMode) {
            transferController.showSelection(
                count = selectedKeys.size,
                total = visibleTransferItems.size,
                actions = TransferController.SelectionActions(
                    onPlay = { playSelected() },
                    onInfo = { infoSelected() },
                    onOverflow = { anchor -> selectionOverflow(anchor) },
                    onSelectAll = {
                        selectedKeys = FileTransferLogic.selectAllKeys(
                            visibleTransferItems.keys.toList()
                        )
                        syncSelectionUi()
                    },
                    onMove = { copyCutSelected(FileTransferLogic.Mode.CUT) },
                    onCopy = { copyCutSelected(FileTransferLogic.Mode.COPY) },
                    onPlaylist = { playlistSelected() },
                    onLockPrivate = { lockSelectedInPrivate() },
                    onRename = { renameSelected() },
                    onDelete = { deleteSelected() },
                    onClose = { exitSelection() },
                    renameEnabled = MovePickerLogic.renameEnabled(selectedKeys.size)
                )
            )
        }
        if (::miniAudioBar.isInitialized) miniAudioBar.refresh()
    }

    private fun copyCutSelected(mode: FileTransferLogic.Mode) {
        val items = selectedKeys.mapNotNull { visibleTransferItems[it] }
        selectionMode = false
        selectedKeys = emptySet()
        syncAdapterSelection()
        notifySelectionChanged()
        transferController.startCopyCut(mode, items)
    }

    // ----- v3.9 selection toolbar actions -----

    private fun selectedVideos(): List<VideoItem> {
        val byId = allVideos.associateBy { it.id }
        return visibleTransferItems.keys
            .filter { it in selectedKeys && it.startsWith("v") }
            .mapNotNull { byId[it.drop(1).toLongOrNull()] }
    }

    private fun selectedPhotos(): List<PhotoItem> {
        val byId = allPhotos.associateBy { it.id }
        return visibleTransferItems.keys
            .filter { it in selectedKeys && it.startsWith("p") }
            .mapNotNull { byId[it.drop(1).toLongOrNull()] }
    }

    private fun selectedAudio(): List<AudioItem> {
        val byId = allAudio.associateBy { it.id }
        return visibleTransferItems.keys
            .filter { it in selectedKeys && it.startsWith("a") }
            .mapNotNull { byId[it.drop(1).toLongOrNull()] }
    }

    private fun playSelected() {
        val videos = selectedVideos()
        val audio = selectedAudio()
        val photos = selectedPhotos()
        exitSelection()
        when {
            videos.isNotEmpty() -> openPlayer(videos, 0)
            audio.isNotEmpty() -> openAudioPlayer(audio, 0)
            photos.isNotEmpty() -> openPhotoViewer(photos, 0)
        }
    }

    private fun infoSelected() {
        val videos = selectedVideos()
        when {
            selectedKeys.size == 1 && videos.isNotEmpty() ->
                showProperties(videos.first())
            selectedKeys.size == 1 && selectedPhotos().isNotEmpty() ->
                showPhotoProperties(selectedPhotos().first())
            else -> {
                val items = selectedKeys.mapNotNull { visibleTransferItems[it] }
                val totalSize = items.sumOf { it.sizeBytes.coerceAtLeast(0) }
                AlertDialog.Builder(this)
                    .setTitle(R.string.properties_title)
                    .setMessage(
                        "${items.size}টি ফাইল সিলেক্ট হয়েছে\n" +
                            "মোট সাইজ: ${FormatUtils.fileSize(totalSize)}"
                    )
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }
    }

    private fun selectionOverflow(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Select all")
        popup.menu.add(0, 2, 1, "Invert selection")
        popup.menu.add(0, 3, 2, getString(R.string.menu_share))
        popup.menu.add(0, 4, 3, getString(R.string.properties_title))
        // v4.3: exactly two videos selected opens split directly.
        if (com.asazex.player.util.SplitLogic.canOpenFromSelection(
                selectedVideos().size, selectedKeys.size
            )
        ) {
            popup.menu.add(0, 5, 4, getString(R.string.menu_split_two))
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    selectedKeys = FileTransferLogic.selectAllKeys(
                        visibleTransferItems.keys.toList()
                    )
                    syncSelectionUi()
                    true
                }
                2 -> {
                    selectedKeys = MovePickerLogic.invertSelection(
                        selectedKeys, visibleTransferItems.keys.toList()
                    )
                    if (selectedKeys.isEmpty()) exitSelection()
                    else syncSelectionUi()
                    true
                }
                3 -> { shareSelected(); true }
                4 -> { infoSelected(); true }
                5 -> {
                    val videos = selectedVideos()
                    if (videos.size == 2) {
                        exitSelection()
                        startActivity(
                            SplitActivity.intent(
                                this,
                                videos[0].uri, videos[0].title,
                                videos[0].durationMs,
                                videos[1].uri, videos[1].title,
                                videos[1].durationMs
                            )
                        )
                    }
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun shareSelected() {
        val uris = selectedKeys.mapNotNull { visibleTransferItems[it]?.galleryUri }
        if (uris.isEmpty()) return
        exitSelection()
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM, ArrayList(uris)
                )
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun playlistSelected() {
        val videos = selectedVideos()
        if (videos.isEmpty()) {
            Toast.makeText(
                this, "শুধু ভিডিও প্লেলিস্টে যোগ করা যায়", Toast.LENGTH_LONG
            ).show()
            return
        }
        showAddVideosToPlaylist(videos) { exitSelection() }
    }

    private fun lockSelectedInPrivate() {
        val uris = selectedKeys.mapNotNull { visibleTransferItems[it]?.galleryUri }
        if (uris.isEmpty()) return
        if (!VaultAccountStore(this).hasAccount) {
            Toast.makeText(this, R.string.lock_private_no_account, Toast.LENGTH_LONG)
                .show()
            startActivity(Intent(this, VaultActivity::class.java))
            return
        }
        exitSelection()
        val vaultDir = File(filesDir, "vault").apply { mkdirs() }
        vaultMover.start(uris, vaultDir)
    }

    private fun renameSelected() {
        if (!MovePickerLogic.renameEnabled(selectedKeys.size)) return
        val item = selectedKeys.mapNotNull { visibleTransferItems[it] }
            .firstOrNull() ?: return
        val uri = item.galleryUri ?: return
        exitSelection()
        showRenameDialog(uri, item.displayName)
    }

    private fun deleteSelected() {
        val items = selectedKeys.mapNotNull { visibleTransferItems[it] }
        val uris = items.mapNotNull { it.galleryUri }
        if (uris.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_delete)
            .setMessage("${items.size}টি ফাইল মুছে ফেলবেন?")
            .setPositiveButton(R.string.menu_delete) { _, _ ->
                pendingTrashIsPhoto = selectedPhotos().isNotEmpty()
                exitSelection()
                trashVideos(uris)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Folder the user is looking at now = "পেস্ট এখানে" target. */
    private fun currentTransferDestination(): TransferDestination? =
        when (screen) {
            Screen.FOLDER_VIDEOS -> selectedFolder?.let { folder ->
                val path = folder.videos.firstOrNull()?.relativePath
                    ?.trim('/')?.takeIf { it.isNotEmpty() }
                    ?: "Movies/${folder.name}"
                TransferDestination.Gallery(path, folder.name)
            }
            Screen.PHOTO_FOLDER -> selectedPhotoFolder?.let { folder ->
                val path = folder.photos.firstOrNull()?.relativePath
                    ?.trim('/')?.takeIf { it.isNotEmpty() }
                    ?: "Pictures/${folder.name}"
                TransferDestination.Gallery(path, folder.name)
            }
            Screen.MUSIC -> TransferDestination.Gallery("Music", "Music")
            Screen.ALL_VIDEOS -> TransferDestination.Gallery("Movies", "Movies")
            Screen.ALL_PHOTOS ->
                TransferDestination.Gallery("Pictures", "Pictures")
            else -> null
        }

    private fun showAudioMenu(item: AudioItem) {
        val labels = arrayOf("চালাও", "কপি", "কাট", "নাম বদলাও", "Properties")
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> openAudioPlayer(listOf(item), 0)
                    1 -> transferController.startCopyCut(
                        FileTransferLogic.Mode.COPY,
                        listOf(audioTransferItem(item))
                    )
                    2 -> transferController.startCopyCut(
                        FileTransferLogic.Mode.CUT,
                        listOf(audioTransferItem(item))
                    )
                    3 -> showRenameDialog(
                        item.uri,
                        item.displayName.ifBlank { item.title }
                    )
                    4 -> AlertDialog.Builder(this)
                        .setTitle(R.string.properties_title)
                        .setMessage(
                            "${item.title}\n${item.artist}\n" +
                                "${FormatUtils.fileSize(item.sizeBytes)}  •  " +
                                FormatUtils.duration(item.durationMs) +
                                if (item.relativePath.isNotBlank()) {
                                    "\n${item.relativePath}"
                                } else ""
                        )
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Bottom-sheet menu exactly like the reference video: title on top, then
     * icon+label rows — File Transfer, Lock in Private Folder, Convert to
     * MP3, Share, Rename, Cut, Search Subtitle, Properties, Add To
     * Playlist, Delete. Every row does real work.
     */
    private fun showVideoMenu(video: VideoItem, anchor: View) {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val sheet = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bottom_sheet)
            setPadding(0, dp(10), 0, dp(16))
        }
        // Drag handle
        container.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#3D5A76"))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        })
        // Title (video name, single line like the reference)
        container.addView(TextView(this).apply {
            text = video.title
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(20), dp(4), dp(20), dp(12))
        })

        val rows = listOf(
            Triple(R.drawable.ic_transfer, R.string.menu_copy) {
                transferController.startCopyCut(
                    FileTransferLogic.Mode.COPY, listOf(videoTransferItem(video))
                )
            },
            Triple(R.drawable.ic_cut, R.string.menu_cut_file) {
                transferController.startCopyCut(
                    FileTransferLogic.Mode.CUT, listOf(videoTransferItem(video))
                )
            },
            Triple(R.drawable.ic_transfer, R.string.menu_file_transfer) {
                shareVideoFile(video)
            },
            Triple(R.drawable.ic_lock, R.string.menu_lock_private) {
                lockInPrivateFolder(video)
            },
            Triple(R.drawable.ic_headphones, R.string.menu_convert_mp3) {
                // v4.5: honest name + explanation before running;
                // never fake MP3 (see VideoFileTools.extractAudio).
                showExtractAudioDialog(video)
            },
            Triple(R.drawable.ic_share, R.string.menu_share) {
                shareVideoFile(video)
            },
            Triple(R.drawable.ic_rename, R.string.menu_rename) {
                showRenameDialog(video)
            },
            Triple(R.drawable.ic_cut, R.string.menu_clip_cut) {
                // v4.2: clip screen with preview + sliders, same
                // menu row/icon as the old typed-time Cut.
                startActivity(
                    ClipActivity.intent(this, video.uri, video.title, video.durationMs)
                )
            },
            Triple(R.drawable.ic_split, R.string.menu_split_two) {
                // v4.3: two videos at once. This video is the
                // first; the picker chooses the second.
                startActivity(
                    SplitPickActivity.intent(
                        this, video.uri, video.title, video.durationMs
                    )
                )
            },
            Triple(R.drawable.ic_gif, R.string.menu_gif) {
                // v4.5: GIF maker in the existing menu style.
                startActivity(
                    GifActivity.intent(this, video.uri, video.title, video.durationMs)
                )
            },
            Triple(R.drawable.ic_subtitle, R.string.menu_search_subtitle) {
                searchSubtitle(video)
            },
            Triple(R.drawable.ic_info, R.string.menu_properties) {
                showProperties(video)
            },
            Triple(R.drawable.ic_playlist, R.string.menu_add_playlist) {
                showAddToPlaylist(video)
            },
            Triple(R.drawable.ic_delete, R.string.menu_delete) {
                confirmDeleteVideo(video)
            }
        )

        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((iconRes, labelRes, action) in rows) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(14))
                isClickable = true
                isFocusable = true
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(
                    android.R.attr.selectableItemBackground, outValue, true
                )
                setBackgroundResource(outValue.resourceId)
                setOnClickListener {
                    sheet.dismiss()
                    action()
                }
            }
            row.addView(ImageView(this).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    marginEnd = dp(18)
                }
            })
            row.addView(TextView(this).apply {
                setText(labelRes)
                setTextColor(Color.WHITE)
                textSize = 16f
            })
            list.addView(row)
        }
        scroll.addView(list)
        container.addView(scroll)
        sheet.setContentView(container)
        sheet.show()
    }

    private fun shareVideoFile(video: VideoItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(Intent.EXTRA_STREAM, video.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun lockInPrivateFolder(video: VideoItem) {
        if (!VaultAccountStore(this).hasAccount) {
            Toast.makeText(this, R.string.lock_private_no_account, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, VaultActivity::class.java))
            return
        }
        // v3.0: MOVE into Privacy — the original is deleted from the
        // gallery after a verified copy, or the copy is rolled back.
        val vaultDir = File(filesDir, "vault").apply { mkdirs() }
        vaultMover.start(listOf(video.uri), vaultDir)
    }

    /**
     * v4.5 "MP3 / শব্দ বের করো": explains honestly first. The phone
     * has no MP3 maker, so the sound is taken out at original
     * quality — a real .mp3 only when the video's own sound already
     * is MP3, otherwise .m4a, which plays everywhere. No fake MP3.
     */
    private fun showExtractAudioDialog(video: VideoItem) {
        PlainDialogs.show(
            this, getString(R.string.menu_convert_mp3),
            message = "ভিডিওর শব্দটা আলাদা করে Music/NSPlayer ফোল্ডারে সেভ হবে, " +
                "আসল মানেই থাকবে।\n\n" +
                "একটা কথা: ফোনে MP3 বানানোর ব্যবস্থা নেই, তাই মিথ্যা MP3 " +
                "বানাব না। ভিডিওর শব্দ নিজেই MP3 হলে .mp3 ফাইল পাবে, " +
                "না হলে .m4a ফাইল পাবে — .m4a সব প্লেয়ারেই চলে, মান একই।",
            actions = listOf(
                PlainDialogs.Action("শব্দ বের করো", primary = true) {
                    extractAudio(video)
                },
                PlainDialogs.Action(getString(R.string.cancel))
            )
        )
    }

    private fun extractAudio(video: VideoItem) {
        val progress = showProgressDialog(getString(R.string.converting_audio))
        executor.execute {
            try {
                val result = VideoFileTools.extractAudio(this, video) { percent ->
                    runOnUiThread { progress.updateProgress("${getString(R.string.converting_audio)} $percent%") }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    progress.dismiss()
                    Toast.makeText(
                        this,
                        getString(
                            if (result.isMp3) R.string.convert_done_mp3
                            else R.string.convert_done_m4a,
                            result.displayName
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                    audioLoaded = false
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    progress.dismiss()
                    Toast.makeText(
                        this,
                        getString(R.string.convert_failed, e.message ?: "error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showRenameDialog(video: VideoItem) {
        showRenameDialog(video.uri, video.title)
    }

    /**
     * v4.7 rename fix, one path for video/photo/audio: the typed
     * name is validated in Bengali before anything is touched,
     * the original extension is always kept, Android 11+ write
     * consent is asked first, MediaStore update is verified by
     * reading the name back, and a direct file rename is the
     * fallback when MediaStore refuses.
     */
    private fun showRenameDialog(uri: Uri, currentName: String) {
        val input = EditText(this).apply {
            setText(currentName)
            setSelection(
                PersonalizeLogic.baseNameOf(currentName).length
            )
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val ext = PersonalizeLogic.extensionOf(currentName)
        val dialog = AlertDialog.Builder(this)
            .setTitle("নাম বদলাও")
            .setMessage(
                if (ext.isNotEmpty()) {
                    "শেষে .$ext থাকবে, শুধু নামটা বদলাবে।"
                } else {
                    null
                }
            )
            .setView(input)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val plan = PersonalizeLogic.planRename(
                        currentName, input.text?.toString()
                    )
                    when {
                        !plan.ok -> Toast.makeText(
                            this, plan.errorBengali, Toast.LENGTH_LONG
                        ).show()
                        plan.unchanged -> dialog.dismiss()
                        else -> {
                            dialog.dismiss()
                            renameMedia(
                                PendingRename(
                                    uri, currentName, plan.displayName
                                )
                            )
                        }
                    }
                }
        }
        dialog.show()
    }

    private fun renameMedia(pending: PendingRename) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Scoped storage: ask the system for write access first.
            pendingRename = pending
            try {
                val pendingIntent = MediaStore.createWriteRequest(
                    contentResolver, listOf(pending.uri)
                )
                writeRequestLauncher.launch(
                    IntentSenderRequest.Builder(
                        pendingIntent.intentSender
                    ).build()
                )
            } catch (e: Exception) {
                pendingRename = null
                applyRename(pending)
            }
        } else {
            applyRename(pending)
        }
    }

    private fun applyRename(pending: PendingRename) {
        executor.execute {
            val actualName = renameOnDisk(pending)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (actualName != null) {
                    Toast.makeText(
                        this,
                        if (actualName == pending.newName) {
                            "নাম বদলে $actualName হয়েছে"
                        } else {
                            // Same name already existed; Android kept
                            // both by numbering the new one.
                            "ওই নামে আরেকটা ফাইল আছে, তাই নাম হলো $actualName"
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    VideoRepository.invalidateCache()
                    if (permissionGranted) loadVideos()
                    if (photosLoaded && photoPermissionGranted) loadPhotos()
                    if (audioLoaded) loadAudio()
                } else {
                    Toast.makeText(
                        this,
                        "নাম বদলানো যায়নি। ফোন এই ফাইলের নাম বদলাতে " +
                            "দিচ্ছে না, অন্য নাম দিয়ে চেষ্টা করো।",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /**
     * MediaStore rename verified by read-back; direct file rename
     * + rescan as fallback. Returns the name the file really has
     * afterwards, or null when neither path worked. Background.
     */
    private fun renameOnDisk(pending: PendingRename): String? {
        try {
            val values = ContentValues().apply {
                put(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    pending.newName
                )
            }
            if (contentResolver.update(
                    pending.uri, values, null, null
                ) > 0
            ) {
                val readBack = queryDisplayName(pending.uri)
                if (readBack != null &&
                    readBack != pending.currentName
                ) {
                    return readBack
                }
            }
        } catch (e: Exception) {
            // Fall through to the file rename.
        }
        // Fallback: rename the real file, then let MediaStore rescan.
        return try {
            val path = queryDataPath(pending.uri) ?: return null
            val source = File(path)
            if (!source.isFile) return null
            val dest = File(source.parentFile, pending.newName)
            if (dest.exists() || !source.renameTo(dest)) return null
            android.media.MediaScannerConnection.scanFile(
                this, arrayOf(dest.absolutePath), null, null
            )
            dest.name
        } catch (e: Exception) {
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    @Suppress("DEPRECATION")
    private fun queryDataPath(uri: Uri): String? = try {
        contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATA),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun searchSubtitle(video: VideoItem) {
        val progress = showProgressDialog(getString(R.string.subtitle_searching))
        executor.execute {
            val results = try {
                VideoFileTools.searchLocalSubtitles(this, video)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                progress.dismiss()
                if (results.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.menu_search_subtitle)
                        .setMessage(R.string.subtitle_none)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.subtitle_found_title)
                        .setItems(results.map { it.name }.toTypedArray()) { _, which ->
                            val chosen = results[which]
                            val intent = Intent(this, PlayerActivity::class.java).apply {
                                putExtra(
                                    PlayerActivity.EXTRA_VIDEO_IDS,
                                    longArrayOf(video.id)
                                )
                                putExtra(PlayerActivity.EXTRA_INDEX, 0)
                                putExtra(
                                    PlayerActivity.EXTRA_MEDIA_TYPE,
                                    PlayerActivity.MEDIA_VIDEO
                                )
                                putExtra(
                                    PlayerActivity.EXTRA_SUBTITLE_URI,
                                    chosen.uri.toString()
                                )
                                putExtra(PlayerActivity.EXTRA_SUBTITLE_NAME, chosen.name)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(intent)
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    private fun showProperties(video: VideoItem) {
        executor.execute {
            val text = try {
                VideoFileTools.propertiesText(this, video)
            } catch (e: Exception) {
                "${video.title}\n${FormatUtils.duration(video.durationMs)}"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle(R.string.properties_title)
                    .setMessage(text)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }
    }

    private fun showAddToPlaylist(video: VideoItem) {
        showAddVideosToPlaylist(listOf(video)) {}
    }

    /**
     * v5.0: Add To Playlist offers every existing playlist plus
     * '+ নতুন প্লেলিস্ট' (create and add in one go), deduped, in a
     * plain dialog whose buttons always show. Used by the video
     * menu and by multi-select.
     */
    private fun showAddVideosToPlaylist(
        videos: List<VideoItem>,
        onDone: () -> Unit
    ) {
        if (videos.isEmpty()) return
        val store = PlaylistStore(this)
        val playlists = store.playlists()
        val labels = playlists.map {
            "${it.name} (${it.videoIds.size}টি ভিডিও)"
        } + "+ নতুন প্লেলিস্ট"
        PlainDialogs.show(
            this,
            title = "Add To Playlist",
            message = "কোন প্লেলিস্টে যোগ করবে?",
            items = labels,
            onItem = { which ->
                if (which < playlists.size) {
                    val name = playlists[which].name
                    val added = store.addVideos(name, videos.map { it.id })
                    Toast.makeText(
                        this,
                        if (added > 0) {
                            "\"$name\" প্লেলিস্টে যোগ হয়েছে"
                        } else {
                            "আগেই \"$name\" প্লেলিস্টে আছে"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                    onDone()
                } else {
                    val input = EditText(this).apply {
                        hint = "প্লেলিস্টের নাম"
                        inputType = InputType.TYPE_CLASS_TEXT
                        setTextColor(android.graphics.Color.parseColor("#F5F8FB"))
                        setHintTextColor(
                            android.graphics.Color.parseColor("#93A1B0")
                        )
                    }
                    PlainDialogs.show(
                        this,
                        title = "নতুন প্লেলিস্ট",
                        message = "প্লেলিস্টের একটা নাম দাও। " +
                            "ভিডিওটা সাথে সাথে যোগ হয়ে যাবে।",
                        content = input,
                        actions = listOf(
                            PlainDialogs.Action("বানাও", primary = true) {
                                val name = input.text.toString().trim()
                                if (name.isEmpty()) {
                                    Toast.makeText(
                                        this, "নাম দাও আগে",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    store.addVideos(
                                        name, videos.map { it.id }
                                    )
                                    Toast.makeText(
                                        this,
                                        "\"$name\" প্লেলিস্টে যোগ হয়েছে",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    onDone()
                                }
                            },
                            PlainDialogs.Action("Cancel")
                        )
                    )
                }
            },
            actions = listOf(PlainDialogs.Action("Cancel"))
        )
    }

    /** v5.0: real Playlists screen, no dead-end dialog. */
    private fun showPlaylists() {
        startActivity(Intent(this, PlaylistsActivity::class.java))
    }

    private fun confirmDeleteVideo(video: VideoItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_video_title)
            .setMessage(getString(R.string.delete_video_msg, video.title))
            .setPositiveButton(R.string.menu_delete) { _, _ -> trashVideos(listOf(video.uri)) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ----- Photos (v2.6) -----

    private fun showPhotoMenu(photo: PhotoItem) {
        val labels = arrayOf(
            getString(R.string.menu_copy),
            getString(R.string.menu_cut_file),
            getString(R.string.menu_share),
            getString(R.string.menu_lock_private),
            "নাম বদলাও",
            getString(R.string.menu_properties),
            getString(R.string.menu_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(photo.title)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> transferController.startCopyCut(
                        FileTransferLogic.Mode.COPY,
                        listOf(photoTransferItem(photo))
                    )
                    1 -> transferController.startCopyCut(
                        FileTransferLogic.Mode.CUT,
                        listOf(photoTransferItem(photo))
                    )
                    2 -> sharePhotoFile(photo)
                    3 -> lockPhotoInPrivateFolder(photo)
                    4 -> showRenameDialog(photo.uri, photo.title)
                    5 -> showPhotoProperties(photo)
                    6 -> confirmDeletePhoto(photo)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun sharePhotoFile(photo: PhotoItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (photo.mimeType.isNotEmpty()) photo.mimeType else "image/*"
            putExtra(Intent.EXTRA_STREAM, photo.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun lockPhotoInPrivateFolder(photo: PhotoItem) {
        if (!VaultAccountStore(this).hasAccount) {
            Toast.makeText(this, R.string.photo_lock_no_account, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, VaultActivity::class.java))
            return
        }
        val vaultDir = File(filesDir, "vault").apply { mkdirs() }
        vaultMover.start(listOf(photo.uri), vaultDir)
    }

    private fun showPhotoProperties(photo: PhotoItem) {
        val text = buildString {
            append(photo.title)
            append("\nFolder: ").append(photo.bucketName)
            append("\nSize: ").append(FormatUtils.fileSize(photo.sizeBytes))
            if (photo.width > 0 && photo.height > 0) {
                append("\nResolution: ").append(photo.width)
                    .append("\u00d7").append(photo.height)
            }
            val date = FormatUtils.date(photo.dateModifiedSec)
            if (date.isNotEmpty()) append("\nDate: ").append(date)
            if (photo.mimeType.isNotEmpty()) append("\nType: ").append(photo.mimeType)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.properties_title)
            .setMessage(text)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun confirmDeletePhoto(photo: PhotoItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_photo_title)
            .setMessage(getString(R.string.delete_photo_msg, photo.title))
            .setPositiveButton(R.string.menu_delete) { _, _ ->
                pendingTrashIsPhoto = true
                trashVideos(listOf(photo.uri))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun trashVideos(uris: List<Uri>) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createTrashRequest(contentResolver, uris, true)
                trashLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } else {
                executor.execute {
                    var deleted = 0
                    for (uri in uris) {
                        try {
                            deleted += contentResolver.delete(uri, null, null)
                        } catch (e: Exception) {
                            // Keep going; reload shows the real state.
                        }
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (deleted > 0) {
                            Toast.makeText(
                                this,
                                if (pendingTrashIsPhoto) R.string.photo_deleted
                                else R.string.deleted_video,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        pendingTrashIsPhoto = false
                        if (permissionGranted) loadVideos()
                        if (photosLoaded && photoPermissionGranted) loadPhotos()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, R.string.vault_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun showProgressDialog(message: String): AlertDialog {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = (20 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        container.addView(ProgressBar(this))
        val label = TextView(this).apply {
            text = message
            setPadding((16 * density).toInt(), 0, 0, 0)
        }
        container.addView(label)
        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(false)
            .create()
        dialog.show()
        progressLabels[dialog] = label
        return dialog
    }

    private val progressLabels = mutableMapOf<AlertDialog, TextView>()

    private fun AlertDialog.updateProgress(text: String) {
        progressLabels[this]?.text = text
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

    private fun requiredPhotoPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasPhotoPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, requiredPhotoPermission()) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPhotoPermission() {
        photoPermissionLauncher.launch(requiredPhotoPermission())
    }

    /** Photos section (v2.6): separate section showing only photos. */
    private fun openPhotos() {
        if (selectionMode) exitSelection()
        screen = Screen.PHOTOS
        selectedPhotoFolder = null
        photoPermissionGranted = hasPhotoPermission()
        if (photoPermissionGranted) {
            if (!photosLoaded) loadPhotos()
            render()
        } else {
            render()
            requestPhotoPermission()
        }
    }

    private fun openMusic() {
        if (selectionMode) exitSelection()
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

    /** v3.3: stamp watched/unseen on every video from WatchedStore. */
    private fun applyWatched() {
        val keys = WatchedStore(this).watchedKeys()
        var changed = false
        allVideos.forEach { video ->
            val watched = com.asazex.player.util.UnseenLogic.isWatched(
                video.id, video.relativePath, video.title, keys
            )
            if (video.watched != watched) {
                video.watched = watched
                changed = true
            }
        }
        // v3.8 speed: regroup/re-sort folders only when a NEW badge
        // actually changed, not on every resume.
        if (changed) {
            foldersDirty = true
            sortedAllCache = null
        }
    }

    private fun loadVideos() {
        loading = true
        binding.progress.visibility = View.VISIBLE
        binding.emptyContainer.visibility = View.GONE
        executor.execute {
            val generation = VideoRepository.mediaGeneration(this)
            val videos = try {
                PerfLog.timed("loadVideos") {
                    VideoRepository.queryAllVideos(contentResolver, generation)
                }
            } catch (e: SecurityException) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                lastMediaGeneration = generation
                videosLoadedOnce = true
                allVideos = videos
                applyWatched()
                updateFolderHighlight()
                sortedAllCache = null
                foldersDirty = true
                loading = false
                binding.progress.visibility = View.GONE
                render()
                tryOpenPendingFolder()
            }
        }
    }

    private fun loadAudio() {
        loading = true
        binding.progress.visibility = View.VISIBLE
        executor.execute {
            val audio = try {
                PerfLog.timed("loadAudio") {
                    VideoRepository.queryAllAudio(contentResolver)
                }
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

    private fun loadPhotos() {
        loading = true
        binding.progress.visibility = View.VISIBLE
        binding.emptyContainer.visibility = View.GONE
        executor.execute {
            val photos = try {
                PerfLog.timed("loadPhotos") {
                    PhotoRepository.queryAllPhotos(contentResolver)
                }
            } catch (e: SecurityException) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allPhotos = photos
                photosLoaded = true
                photoFoldersDirty = true
                // Keep an open photo folder pointing at fresh data.
                selectedPhotoFolder?.let { current ->
                    selectedPhotoFolder = photoFolders().firstOrNull {
                        it.bucketId == current.bucketId
                    }
                    if (selectedPhotoFolder == null && isPhotoScreen() &&
                        screen != Screen.PHOTOS
                    ) {
                        screen = Screen.PHOTOS
                    }
                }
                loading = false
                binding.progress.visibility = View.GONE
                render()
                tryOpenPendingFolder()
            }
        }
    }

    private fun photoSort(): PhotoLogic.Sort = when (sort) {
        Sort.DATE -> PhotoLogic.Sort.DATE
        Sort.NAME -> PhotoLogic.Sort.NAME
        Sort.SIZE -> PhotoLogic.Sort.SIZE
    }

    /** Photo folders with the synthetic All Photos folder first. */
    private fun photoFolders(): List<PhotoFolder> {
        if (photoFoldersDirty) {
            val byId = allPhotos.associateBy { it.id }
            val grouped = PhotoLogic.groupFolders(
                allPhotos.map { it.meta }, photoSort()
            ).map { folder ->
                PhotoFolder(
                    bucketId = folder.bucketId,
                    name = folder.name,
                    photos = folder.photos.mapNotNull { byId[it.id] }
                )
            }
            val all = PhotoLogic.allPhotosFolder(
                allPhotos.map { it.meta }, photoSort(), getString(R.string.all_photos)
            )?.let { folder ->
                PhotoFolder(
                    bucketId = folder.bucketId,
                    name = folder.name,
                    photos = folder.photos.mapNotNull { byId[it.id] }
                )
            }
            cachedPhotoFolders = listOfNotNull(all) + grouped
            photoFoldersDirty = false
        }
        return cachedPhotoFolders
    }

    private fun folders(): List<VideoFolder> {
        if (foldersDirty) {
            val grouped = allVideos.groupBy { it.bucketId }
                .map { (bucketId, videos) ->
                    VideoFolder(
                        bucketId, videos.first().bucketName, sorted(videos)
                    )
                }
            // v3.1: All folders also shows hidden folders.
            val visible = if (viewMode == AppSettings.VIEW_ALL_FOLDERS) {
                grouped
            } else {
                SettingsLogic.filterHiddenFolders(
                    grouped, appSettings.hiddenFolders
                ) { it.name }
            }
            cachedFolders = sortedFolders(visible)
            foldersDirty = false
        }
        return cachedFolders
    }

    /**
     * Folder order stays alphabetical like the reference (even when
     * files sort by date); Title/Path/Type direction also flips folders.
     * Videos inside each folder follow the full View/Sort choice.
     */
    private fun sortedFolders(folders: List<VideoFolder>): List<VideoFolder> {
        val byName = compareBy<VideoFolder> { it.name.lowercase() }
        val flip = !sortAscending && sortField in listOf(
            AppSettings.SORT_TITLE, AppSettings.SORT_PATH, AppSettings.SORT_TYPE
        )
        return if (flip) folders.sortedWith(byName.reversed())
        else folders.sortedWith(byName)
    }

    /** Only swap LayoutManager/adapter when the screen shape actually changes. */
    private fun setRecycler(key: String, grid: Boolean, adapter: RecyclerView.Adapter<*>) {
        if (recyclerKey == key && binding.recycler.adapter === adapter) return
        recyclerKey = key
        // v5.1: prefetch a few rows/cells past the first screen so
        // the first fling binds from ready holders and thumbnails
        // start loading before they scroll into view.
        val layoutManager: LinearLayoutManager = if (grid) {
            GridLayoutManager(this, 3).apply {
                initialPrefetchItemCount = 12
            }
        } else {
            LinearLayoutManager(this).apply {
                initialPrefetchItemCount = 8
            }
        }
        layoutManager.isItemPrefetchEnabled = true
        binding.recycler.layoutManager = layoutManager
        binding.recycler.adapter = adapter
    }

    private var sortedAllCache: List<VideoItem>? = null
        set(value) {
            field = value
            // Every existing "data/sort changed" site clears this
            // cache; reuse that signal to invalidate render lists.
            if (value == null) renderDataVersion++
        }
    private var sortedAllCacheKey: String? = null

    private fun sortedAll(): List<VideoItem> {
        val key = "$sortField|$sortAscending"
        val cached = sortedAllCache
        if (cached != null && sortedAllCacheKey == key) return cached
        val result = sorted(allVideos)
        sortedAllCache = result
        sortedAllCacheKey = key
        return result
    }

    /**
     * v3.1 real sorting for every View/Sort field. Frame rate is not in
     * MediaStore, so it maps to resolution (told in the dialog).
     * Played time uses the recent-play order (no timestamps stored);
     * Status = new & unplayed first, then unplayed, then played.
     */
    private fun sorted(videos: List<VideoItem>): List<VideoItem> {
        val recentIndex: Map<Long, Int> =
            if (sortField == AppSettings.SORT_PLAYED ||
                sortField == AppSettings.SORT_STATUS
            ) {
                playbackStore.getRecentIds()
                    .withIndex().associate { (i, id) -> id to i }
            } else {
                emptyMap()
            }
        val playedIds: Set<Long> =
            if (sortField == AppSettings.SORT_STATUS) {
                videos.filter {
                    it.id in recentIndex ||
                        playbackStore.resumePosition(it.id) > 0L
                }.map { it.id }.toSet()
            } else {
                emptySet()
            }
        fun statusRank(video: VideoItem): Int {
            val played = video.id in playedIds
            return when {
                !played && video.isNew -> 0
                !played -> 1
                else -> 2
            }
        }
        if (sortField == AppSettings.SORT_PLAYED) {
            val played = videos.filter { it.id in recentIndex }
                .sortedBy { recentIndex[it.id] }
            val unplayed = videos.filter { it.id !in recentIndex }
                .sortedByDescending { it.dateModifiedSec }
            // Newest = most recently played first; unplayed always last.
            return (if (sortAscending) played.reversed() else played) + unplayed
        }
        val comparator: Comparator<VideoItem> = when (sortField) {
            AppSettings.SORT_TITLE -> compareBy { it.title.lowercase() }
            AppSettings.SORT_LENGTH -> compareBy { it.durationMs }
            AppSettings.SORT_SIZE -> compareBy { it.sizeBytes }
            AppSettings.SORT_RESOLUTION, AppSettings.SORT_FRAMERATE ->
                compareBy { it.width.toLong() * it.height }
            AppSettings.SORT_PATH -> compareBy {
                it.relativePath.lowercase() + it.title.lowercase()
            }
            AppSettings.SORT_TYPE ->
                compareBy<VideoItem> { it.extension.ifEmpty { it.mimeType } }
                    .thenBy { it.title.lowercase() }
            AppSettings.SORT_PLAYED ->
                // Smaller recent index = played more recently; unplayed last
                // when newest-first (descending on negative index).
                compareBy { -(recentIndex[it.id] ?: Int.MAX_VALUE) }
            AppSettings.SORT_STATUS ->
                // Negated so Newest-first puts new & unplayed on top.
                compareBy<VideoItem> { -statusRank(it) }
                    .thenBy { it.dateModifiedSec }
            else -> compareBy { it.dateModifiedSec }
        }
        val withTieBreak = comparator
            .thenByDescending { it.dateModifiedSec }
            .thenBy { it.title.lowercase() }
        return if (sortAscending) videos.sortedWith(withTieBreak)
        else videos.sortedWith(withTieBreak.reversed())
    }

    private fun sortedAudio(audio: List<AudioItem>): List<AudioItem> {
        val comparator: Comparator<AudioItem> = when (sortField) {
            AppSettings.SORT_TITLE, AppSettings.SORT_PATH,
            AppSettings.SORT_TYPE -> compareBy { it.title.lowercase() }
            AppSettings.SORT_LENGTH -> compareBy { it.durationMs }
            AppSettings.SORT_SIZE -> compareBy { it.sizeBytes }
            else -> compareBy { it.dateModifiedSec }
        }
        return if (sortAscending) audio.sortedWith(comparator)
        else audio.sortedWith(comparator.reversed())
    }

    private fun filtered(videos: List<VideoItem>): List<VideoItem> =
        if (query.isBlank()) videos
        else videos.filter { it.title.contains(query, ignoreCase = true) }

    // ----- Rendering -----

    private fun render() {
        // Any render already applies the latest query, so a pending
        // debounced search render would only repeat this work. This
        // also cancels it on screen change (every screen change
        // renders). The toggle icon never changes; the layout src
        // already sets it, so it is not reloaded per render.
        searchHandler.removeCallbacks(searchRunnable)
        // Files view mode makes All Videos the home screen (chips stay).
        val isHome = screen == Screen.FOLDERS ||
            (screen == Screen.ALL_VIDEOS &&
                viewMode == AppSettings.VIEW_FILES)
        binding.chipsScroll.visibility = if (isHome) View.VISIBLE else View.GONE
        updateChipAccents()
        binding.backButton.visibility = if (isHome) View.GONE else View.VISIBLE
        binding.screenTitle.text = when (screen) {
            Screen.FOLDERS -> getString(R.string.tab_folders)
            Screen.FOLDER_VIDEOS -> selectedFolder?.name ?: getString(R.string.tab_folders)
            Screen.ALL_VIDEOS -> getString(R.string.title_videos)
            Screen.RECENT -> getString(R.string.tab_recent)
            Screen.MUSIC -> getString(R.string.title_music)
            Screen.PHOTOS -> getString(R.string.title_photos)
            Screen.PHOTO_FOLDER, Screen.ALL_PHOTOS ->
                selectedPhotoFolder?.name ?: getString(R.string.title_photos)
        }
        binding.resumeFab.visibility =
            if (isPhotoScreen() || !appSettings.showFab) View.GONE
            else View.VISIBLE
        binding.searchInput.hint = getString(
            if (isPhotoScreen()) R.string.photo_search_hint else R.string.search_hint
        )

        if (isPhotoScreen() && !photoPermissionGranted) {
            showEmpty(getString(R.string.photo_permission_needed), showGrant = true)
            return
        }
        if (!isPhotoScreen() && screen != Screen.MUSIC && !permissionGranted) {
            showEmpty(getString(R.string.permission_needed), showGrant = true)
            return
        }
        if (loading) {
            binding.emptyContainer.visibility = View.GONE
            return
        }

        when (screen) {
            Screen.FOLDERS -> {
                clearVisibleTransferItems()
                val source = folders()
                val list = if (query.isBlank()) {
                    // Cached folder list itself: submitList sees the
                    // same object and skips diffing entirely.
                    source
                } else {
                    cachedRenderList(
                        source, "folders|$query|$renderDataVersion"
                    ) {
                        source.filter {
                            it.name.contains(query, ignoreCase = true)
                        }
                    }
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
                val list = cachedRenderList(
                    allAudio,
                    "music|$query|$sortField|$sortAscending"
                ) {
                    sortedAudio(
                        if (query.isBlank()) allAudio
                        else allAudio.filter {
                            it.title.contains(query, ignoreCase = true) ||
                                it.artist.contains(query, ignoreCase = true)
                        }
                    )
                }
                updateVisibleTransferItems(list) { audioTransferItem(it) }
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
            Screen.PHOTOS -> {
                clearVisibleTransferItems()
                // Photo folders only (All Photos first); search filters
                // folder names, and matching photo names open via All Photos.
                val source = photoFolders()
                val list = if (query.isBlank()) {
                    source
                } else {
                    cachedRenderList(source, "photo-folders|$query") {
                        source.filter { folder ->
                            folder.name.contains(query, ignoreCase = true) ||
                                folder.photos.any {
                                    it.title.contains(query, ignoreCase = true)
                                }
                        }
                    }
                }
                setRecycler("photo-folders", false, photoFolderAdapter)
                photoFolderAdapter.submitList(list)
                if (list.isEmpty()) {
                    showEmpty(
                        getString(
                            if (query.isBlank()) R.string.no_photos
                            else R.string.no_results
                        ),
                        showGrant = false
                    )
                } else {
                    hideEmpty()
                }
            }
            Screen.PHOTO_FOLDER, Screen.ALL_PHOTOS -> {
                val base = selectedPhotoFolder?.photos ?: emptyList()
                val list = if (query.isBlank()) base
                else cachedRenderList(base, "photos|$query") {
                    base.filter { it.title.contains(query, ignoreCase = true) }
                }
                updateVisibleTransferItems(list) { photoTransferItem(it) }
                setRecycler("photos-grid", true, photoAdapter)
                photoAdapter.submitList(list)
                if (list.isEmpty()) {
                    showEmpty(
                        getString(
                            if (query.isBlank()) R.string.no_photos
                            else R.string.no_results
                        ),
                        showGrant = false
                    )
                } else {
                    hideEmpty()
                }
            }
            else -> {
                val recentIds = if (screen == Screen.RECENT) {
                    playbackStore.getRecentIds()
                } else {
                    emptyList()
                }
                val base: List<VideoItem> = when (screen) {
                    Screen.FOLDER_VIDEOS -> selectedFolder?.videos ?: emptyList()
                    Screen.RECENT -> cachedRenderList(
                        allVideos,
                        "recent-base|${recentIds.joinToString(",")}" +
                            "|$renderDataVersion"
                    ) {
                        val byId = allVideos.associateBy { it.id }
                        recentIds.mapNotNull { byId[it] }
                    }
                    else -> allVideos
                }
                val list = when {
                    screen == Screen.RECENT && query.isBlank() -> base
                    screen == Screen.RECENT -> cachedRenderList(
                        base, "recent|$query|$renderDataVersion"
                    ) { filtered(base) }
                    // All Videos with no search: reuse cached sort (v1.9)
                    screen == Screen.ALL_VIDEOS && query.isBlank() -> sortedAll()
                    screen == Screen.FOLDER_VIDEOS && query.isBlank() -> base
                    else -> cachedRenderList(
                        base,
                        "videos|$screen|$query|$sortField" +
                            "|$sortAscending|$renderDataVersion"
                    ) { sorted(filtered(base)) }
                }
                if (videoAdapter.gridMode != gridMode) {
                    videoAdapter.gridMode = gridMode
                    recyclerKey = ""
                }
                updateVisibleTransferItems(list) { videoTransferItem(it) }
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
        afterRender()
    }

    private fun afterRender() {
        syncAdapterSelection()
        if (!selectionMode && ::transferController.isInitialized) {
            transferController.refreshPasteBar()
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
            // Exact URIs too (v2.3): mkv/ts/etc. may come from
            // MediaStore.Files, whose URI differs from MediaStore.Video.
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
        }
        startActivity(intent)
    }

    private fun openAudioPlayer(audio: List<AudioItem>, index: Int) {
        // v3.8: proper music screen, not the black video player.
        val intent = Intent(this, AudioPlayerActivity::class.java).apply {
            putExtra(
                AudioPlayerActivity.EXTRA_URIS,
                audio.map { it.uri.toString() }.toTypedArray()
            )
            putExtra(
                AudioPlayerActivity.EXTRA_TITLES,
                audio.map { it.title }.toTypedArray()
            )
            putExtra(
                AudioPlayerActivity.EXTRA_ARTISTS,
                audio.map { it.artist }.toTypedArray()
            )
            putExtra(
                AudioPlayerActivity.EXTRA_ALBUMS,
                audio.map { it.album }.toTypedArray()
            )
            putExtra(
                AudioPlayerActivity.EXTRA_FOLDERS,
                audio.map { it.folderName }.toTypedArray()
            )
            putExtra(AudioPlayerActivity.EXTRA_INDEX, index)
            putExtra(AudioPlayerActivity.EXTRA_IS_VAULT, false)
        }
        startActivity(intent)
    }

    private fun openPhotoViewer(photos: List<PhotoItem>, index: Int) {
        if (photos.isEmpty() || index !in photos.indices) return
        val intent = Intent(this, PhotoViewActivity::class.java).apply {
            putExtra(
                PhotoViewActivity.EXTRA_BUCKET_ID,
                selectedPhotoFolder?.bucketId ?: PhotoLogic.ALL_PHOTOS_BUCKET_ID
            )
            putExtra(PhotoViewActivity.EXTRA_SORT, sort.ordinal)
            putExtra(PhotoViewActivity.EXTRA_QUERY, query)
            putExtra(PhotoViewActivity.EXTRA_START_ID, photos[index].id)
        }
        startActivity(intent)
    }

    companion object {
        // Must match PAYLOAD_SELECTION in the home adapters.
        private const val SELECTION_PAYLOAD = "selection"
        private const val PREFS_UI = "ui"
        private const val KEY_GRID = "grid_mode"
        private const val KEY_SORT = "sort"

        // v4.1 storage view: tap a folder there, open it here.
        const val EXTRA_OPEN_KIND = "open_kind"
        const val EXTRA_OPEN_BUCKET_ID = "open_bucket_id"
        const val EXTRA_OPEN_PATH = "open_path"
        const val EXTRA_OPEN_NAME = "open_name"
    }
}
