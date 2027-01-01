package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.PinLogic
import java.security.SecureRandom

/**
 * v4.6 বাচ্চা লক প্লাস storage, in its own private prefs file
 * ("kids_lock_plus") so it is never part of the settings export
 * (SettingsLogic whitelist) and never part of Admin Sync.
 *
 * The parent PIN is separate from the Privacy PIN and stored the
 * same way: own salt + salted SHA-256 hash (PinLogic), never plain.
 * Allowed videos are MediaStore ids; allowed folders are bucket
 * names. Nothing here leaves the phone.
 */
class KidsStore(context: Context) {

    private val prefs =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ----- Parent PIN (separate from the Privacy PIN) -----

    val hasPin: Boolean get() = prefs.contains(KEY_PIN_HASH)

    fun setPin(pin: String): Boolean {
        if (!PinLogic.isValidPin(pin)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(KEY_PIN_SALT, with(PinLogic) { salt.toHex() })
            .putString(KEY_PIN_HASH, PinLogic.hashPin(salt, pin))
            .apply()
        return true
    }

    fun verifyPin(pin: String): Boolean =
        PinLogic.verifyPin(
            prefs.getString(KEY_PIN_SALT, null),
            prefs.getString(KEY_PIN_HASH, null),
            pin
        )

    fun clearPin() {
        prefs.edit().remove(KEY_PIN_SALT).remove(KEY_PIN_HASH).apply()
    }

    // ----- Allowed videos / folders -----

    var allowedIds: Set<Long>
        get() = (prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet())
            .mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = prefs.edit()
            .putStringSet(KEY_IDS, v.map { it.toString() }.toSet()).apply()

    var allowedFolders: Set<String>
        get() = prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet(KEY_FOLDERS, v).apply()

    companion object {
        private const val PREFS = "kids_lock_plus"
        private const val KEY_PIN_SALT = "kids_pin_salt"
        private const val KEY_PIN_HASH = "kids_pin_hash"
        private const val KEY_IDS = "kids_allowed_ids"
        private const val KEY_FOLDERS = "kids_allowed_folders"
    }
}
