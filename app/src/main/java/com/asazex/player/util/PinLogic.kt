package com.asazex.player.util

import java.security.MessageDigest

/**
 * Pure (Android-free) Private Folder PIN logic so it can be unit-tested
 * on the JVM (PinLogicTest):
 *  - a PIN is exactly 4 ASCII digits (0-9),
 *  - it is stored only as a salted SHA-256 hash (same style as the vault
 *    password in VaultAccountStore) — never in plain text, never exported
 *    in settings, never sent in the Admin Sync payload,
 *  - the PIN screen is shown first only when a vault account exists AND
 *    a PIN is set; otherwise the existing Gmail/password screen is used
 *    (and "Forgot PIN?" falls back to that password screen).
 */
object PinLogic {

    const val PIN_LENGTH = 4

    enum class PinError { NONE, WRONG_LENGTH, NON_DIGIT, MISMATCH }

    /** Format check for a single PIN entry. Only ASCII 0-9 count. */
    fun validateFormat(pin: String?): PinError {
        val p = pin.orEmpty()
        return when {
            p.any { it !in '0'..'9' } -> PinError.NON_DIGIT
            p.length != PIN_LENGTH -> PinError.WRONG_LENGTH
            else -> PinError.NONE
        }
    }

    fun isValidPin(pin: String?): Boolean = validateFormat(pin) == PinError.NONE

    /** Setting a PIN: format first, then the two entries must match. */
    fun validateNewPin(pin: String?, confirm: String?): PinError {
        val format = validateFormat(pin)
        if (format != PinError.NONE) return format
        return if (pin == confirm) PinError.NONE else PinError.MISMATCH
    }

    /** Keep only ASCII digits, at most [PIN_LENGTH] (PIN box input). */
    fun sanitizeInput(raw: String?): String =
        raw.orEmpty().filter { it in '0'..'9' }.take(PIN_LENGTH)

    /**
     * Which of the 4 boxes show a dot for [enteredLength] typed digits.
     * Length is clamped, so a stray longer value can never break the row.
     */
    fun boxStates(enteredLength: Int): List<Boolean> {
        val filled = enteredLength.coerceIn(0, PIN_LENGTH)
        return List(PIN_LENGTH) { index -> index < filled }
    }

    /** PIN screen first only with an account + a PIN set. */
    fun shouldShowPinFirst(hasAccount: Boolean, hasPin: Boolean): Boolean =
        hasAccount && hasPin

    // ----- Salted SHA-256 hash (same style as the vault password) -----

    /** Hex SHA-256 of salt bytes followed by the PIN's UTF-8 bytes. */
    fun hashPin(salt: ByteArray, pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(pin.toByteArray(Charsets.UTF_8)).toHex()
    }

    /**
     * Constant-time verify against a stored salt/hash hex pair.
     * Malformed stored values simply fail — they never throw and never pass.
     */
    fun verifyPin(saltHex: String?, savedHashHex: String?, pin: String?): Boolean {
        if (!isValidPin(pin)) return false
        val salt = saltHex?.fromHexOrNull() ?: return false
        if (salt.isEmpty() || savedHashHex.isNullOrEmpty()) return false
        val candidate = hashPin(salt, pin.orEmpty())
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            savedHashHex.toByteArray(Charsets.UTF_8)
        )
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** Parse even-length hex, or null if it is not valid hex. */
    fun String.fromHexOrNull(): ByteArray? {
        if (length % 2 != 0) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
