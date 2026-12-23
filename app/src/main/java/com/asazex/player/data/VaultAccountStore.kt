package com.asazex.player.data

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Local Privacy Vault account. There is NO server and NO real Google sign-in:
 * the Gmail address is only a username stored on this phone, and the password
 * is stored as a salted SHA-256 hash (never in plain text) in private
 * SharedPreferences. The account cannot be recovered if the password is lost.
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
            .apply()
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
    }
}
