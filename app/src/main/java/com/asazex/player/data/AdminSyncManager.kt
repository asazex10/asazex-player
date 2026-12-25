package com.asazex.player.data

import android.content.Context
import android.os.Build
import com.asazex.player.util.AdminSyncLogic
import com.asazex.player.util.VaultLogic
import java.io.File
import java.util.concurrent.Executors

/**
 * Collects this phone's gallery + Privacy Vault METADATA (names, folders,
 * counts, sizes, dates — never file contents, never passwords/hashes) and
 * syncs it to the owner's admin account, only when he explicitly connected
 * this phone. Failures are silent and retried on the next trigger; sync
 * never blocks playback or the vault.
 */
object AdminSyncManager {

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var lastAttemptMs = 0L
    private const val MIN_INTERVAL_MS = 30_000L

    /** Fire-and-forget sync (app start / vault change). Throttled, silent. */
    fun syncAsync(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastAttemptMs < MIN_INTERVAL_MS) return
        lastAttemptMs = now
        executor.execute {
            try {
                syncNow(appContext)
            } catch (e: Exception) {
                // Offline / server error: retry on next trigger, never crash.
            }
        }
    }

    /** Blocking sync. Returns a Bengali/English status line. Background thread only. */
    fun syncNow(context: Context): String {
        val store = AdminSyncStore(context)
        if (!store.configReady) return "Firebase setup needed. সেটআপ বাকি আছে।"
        if (!store.consented) {
            return "Consent not given on this phone. এই ফোনে অনুমতি দেওয়া হয়নি।"
        }
        val client = AdminSyncClient(store.apiKey, store.projectId)
        val token = validDeviceToken(store, client)
        val snapshot = collectSnapshot(context, store)
        // Registry document id = this phone's anonymous auth uid, so
        // Firestore rules can allow writing only its own document.
        client.putDevice(token, store.deviceUid!!, AdminSyncLogic.buildPayload(snapshot))
        store.markSynced()
        return "Synced. সিঙ্ক হয়ে গেছে।"
    }

    /** Device token: anonymous sign-in on first sync, refresh after that. */
    fun validDeviceToken(store: AdminSyncStore, client: AdminSyncClient): String {
        val token = store.deviceIdToken
        if (!token.isNullOrEmpty() && store.deviceUid != null &&
            System.currentTimeMillis() < store.deviceIdTokenExpiryMs - 60_000L
        ) {
            return token
        }
        val refresh = store.deviceRefreshToken
        val auth = if (refresh.isNullOrEmpty()) {
            client.anonymousSignUp()
        } else {
            try {
                client.refresh(refresh)
            } catch (e: Exception) {
                client.anonymousSignUp()
            }
        }
        store.saveDeviceAuth(auth)
        return auth.idToken
    }

    /** Admin token for listing/reading all devices (owner's main phone). */
    fun validAdminToken(store: AdminSyncStore, client: AdminSyncClient): String {
        val token = store.adminIdToken
        if (!token.isNullOrEmpty() &&
            System.currentTimeMillis() < store.adminIdTokenExpiryMs - 60_000L
        ) {
            return token
        }
        val refresh = store.adminRefreshToken
            ?: throw AdminSyncClient.SyncException("Please sign in again. আবার লগইন করুন।")
        val auth = client.refresh(refresh)
        store.saveAdminAuth(auth, store.adminEmail ?: auth.email)
        return auth.idToken
    }

    /**
     * Withdraw consent on this phone. When [deleteServerData] is true, also
     * deletes this phone's registry document first (best effort).
     * Blocking: background thread only.
     */
    fun disconnect(context: Context, deleteServerData: Boolean) {
        val store = AdminSyncStore(context)
        if (deleteServerData && store.configReady && store.deviceUid != null) {
            try {
                val client = AdminSyncClient(store.apiKey, store.projectId)
                val token = validDeviceToken(store, client)
                client.deleteDevice(token, store.deviceUid!!)
            } catch (e: Exception) {
                // Still disconnect locally even if the server delete fails.
            }
        }
        store.disconnectDevice()
    }

    fun collectSnapshot(context: Context, store: AdminSyncStore): AdminSyncLogic.DeviceSnapshot {
        val vaultRoot = File(context.filesDir, "vault")
        val vaultFolders = try {
            VaultLogic.listFolders(vaultRoot)
        } catch (e: Exception) {
            emptyList()
        }
        val vaultFiles = mutableListOf<AdminSyncLogic.FileMeta>()
        fun addVaultFiles(dir: File, folderName: String) {
            val files = try {
                dir.listFiles()?.filter { it.isFile } ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            for (f in files.sortedByDescending { it.lastModified() }) {
                vaultFiles.add(
                    AdminSyncLogic.FileMeta(
                        name = f.name,
                        folder = folderName,
                        sizeBytes = f.length(),
                        modifiedMs = f.lastModified(),
                        type = AdminSyncLogic.fileTypeFor(f.name)
                    )
                )
            }
        }
        addVaultFiles(vaultRoot, "")
        for (folder in vaultFolders) addVaultFiles(folder.dir, folder.name)

        // Gallery metadata (best effort: needs the video permission the
        // user already granted for the gallery; empty list otherwise).
        val galleryFiles = mutableListOf<AdminSyncLogic.FileMeta>()
        val galleryFolderCounts = linkedMapOf<String, Int>()
        try {
            val videos = VideoRepository.queryAllVideos(context.contentResolver)
            for (v in videos) {
                galleryFolderCounts[v.bucketName] =
                    (galleryFolderCounts[v.bucketName] ?: 0) + 1
                galleryFiles.add(
                    AdminSyncLogic.FileMeta(
                        name = v.title,
                        folder = v.bucketName,
                        sizeBytes = v.sizeBytes,
                        modifiedMs = v.dateModifiedSec * 1000L,
                        type = "video"
                    )
                )
            }
        } catch (e: Exception) {
            // No permission / query failure: sync vault metadata only.
        }

        // Photo metadata (v2.6, best effort: needs READ_MEDIA_IMAGES;
        // names/counts only, never contents).
        val photoFiles = mutableListOf<AdminSyncLogic.FileMeta>()
        val photoFolderCounts = linkedMapOf<String, Int>()
        try {
            val photos = PhotoRepository.queryAllPhotos(context.contentResolver)
            for (p in photos) {
                photoFolderCounts[p.bucketName] =
                    (photoFolderCounts[p.bucketName] ?: 0) + 1
                photoFiles.add(
                    AdminSyncLogic.FileMeta(
                        name = p.title,
                        folder = p.bucketName,
                        sizeBytes = p.sizeBytes,
                        modifiedMs = p.dateModifiedSec * 1000L,
                        type = "photo"
                    )
                )
            }
        } catch (e: Exception) {
            // No photo permission: sync without photo metadata.
        }

        val appVersion = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "2.7"
        } catch (e: Exception) {
            "2.7"
        }
        return AdminSyncLogic.DeviceSnapshot(
            deviceId = store.deviceId,
            model = Build.MODEL ?: "Android phone",
            manufacturer = Build.MANUFACTURER ?: "",
            androidVersion = Build.VERSION.RELEASE ?: "",
            appVersion = appVersion,
            // Local vault username email only — never its password or hash.
            vaultEmail = VaultAccountStore(context).email ?: "",
            lastSeenMs = System.currentTimeMillis(),
            vaultFolders = vaultFolders.map {
                AdminSyncLogic.FolderMeta(it.name, it.fileCount)
            },
            vaultFiles = vaultFiles,
            galleryFolders = galleryFolderCounts.entries
                .map { AdminSyncLogic.FolderMeta(it.key, it.value) }
                .sortedBy { it.name.lowercase() },
            galleryFiles = galleryFiles,
            photoFolders = photoFolderCounts.entries
                .map { AdminSyncLogic.FolderMeta(it.key, it.value) }
                .sortedBy { it.name.lowercase() },
            photoFiles = photoFiles
        )
    }
}
