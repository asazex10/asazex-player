package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.AdminConfig
import com.asazex.player.util.AdminSyncLogic
import java.util.UUID

/**
 * Admin registry state, in private SharedPreferences. Two separate sessions:
 *  - DEVICE session (every phone): consent flag + anonymous Firebase auth
 *    used only to write this phone's own devices/{uid} registry document.
 *    The phone's own vault Gmail is synced as a label; its password/hash
 *    never leaves the phone.
 *  - ADMIN session (owner's main phone only): his admin Gmail sign-in,
 *    used to list/read all registered devices.
 * No password is ever stored. Sync/consent is OFF by default.
 */
class AdminSyncStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val deviceId: String
        get() {
            val id = AdminSyncLogic.ensureDeviceId(prefs.getString(KEY_DEVICE_ID, null)) {
                UUID.randomUUID().toString()
            }
            if (prefs.getString(KEY_DEVICE_ID, null) != id) {
                prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            }
            return id
        }

    /** User accepted the Bengali consent notice on THIS phone. */
    var consented: Boolean
        get() = prefs.getBoolean(KEY_CONSENTED, false)
        set(value) = prefs.edit().putBoolean(KEY_CONSENTED, value).apply()

    // Device anonymous session
    val deviceUid: String? get() = prefs.getString(KEY_DEVICE_UID, null)
    val deviceRefreshToken: String? get() = prefs.getString(KEY_DEVICE_REFRESH, null)
    val deviceIdToken: String? get() = prefs.getString(KEY_DEVICE_ID_TOKEN, null)
    val deviceIdTokenExpiryMs: Long get() = prefs.getLong(KEY_DEVICE_ID_EXPIRY, 0L)
    val lastSyncMs: Long get() = prefs.getLong(KEY_LAST_SYNC, 0L)

    // Admin session (main phone / owner only)
    val adminUid: String? get() = prefs.getString(KEY_ADMIN_UID, null)
    val adminEmail: String? get() = prefs.getString(KEY_ADMIN_EMAIL, null)
    val adminRefreshToken: String? get() = prefs.getString(KEY_ADMIN_REFRESH, null)
    val adminIdToken: String? get() = prefs.getString(KEY_ADMIN_ID_TOKEN, null)
    val adminIdTokenExpiryMs: Long get() = prefs.getLong(KEY_ADMIN_ID_EXPIRY, 0L)
    val adminSignedIn: Boolean get() = adminUid != null

    val apiKey: String
        get() = prefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }
            ?: AdminConfig.FIREBASE_API_KEY

    val projectId: String
        get() = prefs.getString(KEY_PROJECT_ID, null)?.takeIf { it.isNotBlank() }
            ?: AdminConfig.FIREBASE_PROJECT_ID

    val configReady: Boolean get() = AdminSyncLogic.configReady(apiKey, projectId)

    fun saveConfig(apiKey: String, projectId: String) {
        prefs.edit()
            .putString(KEY_API_KEY, apiKey.trim())
            .putString(KEY_PROJECT_ID, projectId.trim())
            .apply()
    }

    fun saveDeviceAuth(auth: AdminSyncLogic.AuthResult) {
        prefs.edit()
            .putString(KEY_DEVICE_UID, auth.uid)
            .putString(KEY_DEVICE_REFRESH, auth.refreshToken)
            .putString(KEY_DEVICE_ID_TOKEN, auth.idToken)
            .putLong(KEY_DEVICE_ID_EXPIRY, System.currentTimeMillis() + auth.expiresInSec * 1000L)
            .apply()
    }

    fun saveAdminAuth(auth: AdminSyncLogic.AuthResult, email: String) {
        prefs.edit()
            .putString(KEY_ADMIN_UID, auth.uid)
            .putString(KEY_ADMIN_EMAIL, email.trim().lowercase())
            .putString(KEY_ADMIN_REFRESH, auth.refreshToken)
            .putString(KEY_ADMIN_ID_TOKEN, auth.idToken)
            .putLong(KEY_ADMIN_ID_EXPIRY, System.currentTimeMillis() + auth.expiresInSec * 1000L)
            .apply()
    }

    fun markSynced() {
        prefs.edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).apply()
    }

    /** Withdraw consent on this phone and forget its device session. */
    fun disconnectDevice() {
        prefs.edit()
            .putBoolean(KEY_CONSENTED, false)
            .remove(KEY_DEVICE_UID)
            .remove(KEY_DEVICE_REFRESH)
            .remove(KEY_DEVICE_ID_TOKEN)
            .remove(KEY_DEVICE_ID_EXPIRY)
            .apply()
    }

    fun signOutAdmin() {
        prefs.edit()
            .remove(KEY_ADMIN_UID)
            .remove(KEY_ADMIN_EMAIL)
            .remove(KEY_ADMIN_REFRESH)
            .remove(KEY_ADMIN_ID_TOKEN)
            .remove(KEY_ADMIN_ID_EXPIRY)
            .apply()
    }

    companion object {
        private const val PREFS = "admin_sync"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_CONSENTED = "consented"
        private const val KEY_DEVICE_UID = "device_uid"
        private const val KEY_DEVICE_REFRESH = "device_refresh_token"
        private const val KEY_DEVICE_ID_TOKEN = "device_id_token"
        private const val KEY_DEVICE_ID_EXPIRY = "device_id_token_expiry_ms"
        private const val KEY_ADMIN_UID = "admin_uid"
        private const val KEY_ADMIN_EMAIL = "admin_email"
        private const val KEY_ADMIN_REFRESH = "admin_refresh_token"
        private const val KEY_ADMIN_ID_TOKEN = "admin_id_token"
        private const val KEY_ADMIN_ID_EXPIRY = "admin_id_token_expiry_ms"
        private const val KEY_LAST_SYNC = "last_sync_ms"
        private const val KEY_API_KEY = "firebase_api_key"
        private const val KEY_PROJECT_ID = "firebase_project_id"
    }
}
