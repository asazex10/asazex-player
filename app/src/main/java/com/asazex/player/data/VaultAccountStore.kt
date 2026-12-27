package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.PinLogic
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Local Privacy Vault account. There is NO server and NO real Google sign-in:
 * the Gmail address is only a username stored on this phone, and the password
 * is stored as a salted SHA-256 hash (never in plain text) in private
 * SharedPreferences. The account cannot be recovered if the password is lost.
 *
 * v3.2: an OPTIONAL 4-digit Private Folder PIN can be set as a quicker way
 * in. It is stored the same way — its own salt + salted SHA-256 hash, never
 * plain text — in this same private prefs file, so it is never part of the
 * settings export (SettingsLogic whitelist) and never part of the Admin
 * Sync payload. The password always still works ("Forgot PIN?" fallback).
 */
class VaultAccountStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val hasAccount: Boolean get() = prefs.contains(KEY_EMAIL)
    val email: String? get() = prefs.getString(KEY_EMAIL, null)

    fun register(email: String, password: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(KEY_EMAIL, email.trim().lowercase())
            .putString(KEY_SALT, salt.toHex())
            .putString(KEY_HASH, hash(salt, password))
            // A fresh account never inherits a PIN from an older one.
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .apply()
    }

    // ----- Optional 4-digit PIN (v3.2) -----

    val hasPin: Boolean
        get() = hasAccount && prefs.contains(KEY_PIN_HASH)

    /**
     * Set/replace the PIN. Callers must already be authenticated (inside
     * the unlocked vault, or after confirming the current PIN/password).
     * Returns false without storing anything if the format is invalid.
     */
    fun setPin(pin: String): Boolean {
        if (!hasAccount || !PinLogic.isValidPin(pin)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(KEY_PIN_SALT, salt.toHex())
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

    /** Remove the PIN; the password screen becomes the entry again. */
    fun clearPin() {
        prefs.edit().remove(KEY_PIN_SALT).remove(KEY_PIN_HASH).apply()
    }

    /**
     * Password-only unlock (v2.3): after the first registration the user
     * only types the password; the saved Gmail is used internally. Same
     * salt/hash as before, so existing accounts keep working.
     */
    fun verifyPassword(password: String): Boolean {
        val savedEmail = prefs.getString(KEY_EMAIL, null) ?: return false
        return verify(savedEmail, password)
    }

    fun verify(email: String, password: String): Boolean {
        val savedEmail = prefs.getString(KEY_EMAIL, null) ?: return false
        val saltHex = prefs.getString(KEY_SALT, null) ?: return false
        val savedHash = prefs.getString(KEY_HASH, null) ?: return false
        if (!savedEmail.equals(email.trim(), ignoreCase = true)) return false
        val candidate = hash(saltHex.fromHex(), password)
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            savedHash.toByteArray(Charsets.UTF_8)
        )
    }

    private fun hash(salt: ByteArray, password: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(password.toByteArray(Charsets.UTF_8)).toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        private const val PREFS = "vault_account"
        private const val KEY_EMAIL = "email"
        private const val KEY_SALT = "salt"
        private const val KEY_HASH = "hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
    }
}
