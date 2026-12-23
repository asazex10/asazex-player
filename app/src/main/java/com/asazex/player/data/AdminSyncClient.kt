package com.asazex.player.data

import com.asazex.player.util.AdminSyncLogic
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Firebase REST client (Identity Toolkit auth + Firestore documents) using
 * only framework HttpURLConnection — no Firebase SDK dependency, so the
 * manual dex build stays intact. All calls are blocking: call from a
 * background thread. Passwords go only to the Firebase Auth endpoint over
 * HTTPS and are never logged or stored.
 */
class AdminSyncClient(private val apiKey: String, private val projectId: String) {

    class SyncException(message: String) : Exception(message)

    fun signIn(email: String, password: String): AdminSyncLogic.AuthResult =
        authCall(AdminSyncLogic.signInUrl(apiKey), email, password)

    fun signUp(email: String, password: String): AdminSyncLogic.AuthResult =
        authCall(AdminSyncLogic.signUpUrl(apiKey), email, password)

    /**
     * Anonymous device session: a consented phone signs in anonymously so
     * Firestore rules can let it write ONLY its own devices/{uid} document.
     * No Gmail/password is involved in the device session.
     */
    fun anonymousSignUp(): AdminSyncLogic.AuthResult {
        val body = AdminSyncLogic.writeJson(mapOf("returnSecureToken" to true))
        val (code, text) = request(
            "POST", AdminSyncLogic.anonymousSignUpUrl(apiKey), body, null
        )
        val auth = AdminSyncLogic.parseAuthResponse(text)
        if (code !in 200..299 || auth == null) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
        return auth
    }

    private fun authCall(url: String, email: String, password: String): AdminSyncLogic.AuthResult {
        val body = AdminSyncLogic.writeJson(
            mapOf(
                "email" to email.trim().lowercase(),
                "password" to password,
                "returnSecureToken" to true
            )
        )
        val (code, text) = request("POST", url, body, null)
        val auth = AdminSyncLogic.parseAuthResponse(text)
        if (code !in 200..299 || auth == null) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
        return auth
    }

    fun refresh(refreshToken: String): AdminSyncLogic.AuthResult {
        val body = "grant_type=refresh_token&refresh_token=" +
            java.net.URLEncoder.encode(refreshToken, "UTF-8")
        val (code, text) = request(
            "POST", AdminSyncLogic.refreshUrl(apiKey), body, null,
            contentType = "application/x-www-form-urlencoded"
        )
        val auth = AdminSyncLogic.parseAuthResponse(text)
        if (code !in 200..299 || auth == null) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
        return auth
    }

    /** Create/replace this device's registry document devices/{anonUid}. */
    fun putDevice(idToken: String, deviceDocId: String, payload: Map<String, Any?>) {
        val url = AdminSyncLogic.deviceDocUrl(projectId, deviceDocId)
        val (code, text) = request(
            "PATCH", url, AdminSyncLogic.firestoreDocumentJson(payload), idToken
        )
        if (code !in 200..299) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
    }

    fun listDevices(idToken: String): List<AdminSyncLogic.DeviceSummary> {
        val (code, text) = request(
            "GET", AdminSyncLogic.devicesListUrl(projectId), null, idToken
        )
        if (code == 404) return emptyList()
        if (code !in 200..299) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
        return AdminSyncLogic.parseDevicesResponse(text)
    }

    fun getDevice(
        idToken: String, deviceDocId: String
    ): AdminSyncLogic.DeviceDetail? {
        val (code, text) = request(
            "GET", AdminSyncLogic.deviceDocUrl(projectId, deviceDocId), null, idToken
        )
        if (code == 404) return null
        if (code !in 200..299) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
        return AdminSyncLogic.parseDeviceDocument(text)
    }

    fun deleteDevice(idToken: String, deviceDocId: String) {
        val (code, text) = request(
            "DELETE", AdminSyncLogic.deviceDocUrl(projectId, deviceDocId), null, idToken
        )
        if (code !in 200..299 && code != 404) {
            throw SyncException(friendlyError(AdminSyncLogic.parseErrorMessage(text), code))
        }
    }

    private fun request(
        method: String,
        url: String,
        body: String?,
        bearer: String?,
        contentType: String = "application/json"
    ): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/json")
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType)
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyError(firebaseError: String, httpCode: Int): String = when {
        firebaseError.contains("EMAIL_NOT_FOUND") ||
            firebaseError.contains("INVALID_LOGIN_CREDENTIALS") ||
            firebaseError.contains("INVALID_PASSWORD") ->
            "Wrong Gmail or password. ভুল Gmail বা পাসওয়ার্ড।"
        firebaseError.contains("EMAIL_EXISTS") ->
            "This Gmail already has an admin account — sign in instead. " +
                "এই Gmail-এ অ্যাকাউন্ট আছে, লগইন করুন।"
        firebaseError.contains("WEAK_PASSWORD") ->
            "Password must be at least 6 characters. পাসওয়ার্ড কমপক্ষে ৬ অক্ষরের হতে হবে।"
        firebaseError.contains("INVALID_EMAIL") ->
            "Enter a valid Gmail address. সঠিক Gmail ঠিকানা দিন।"
        firebaseError.contains("PERMISSION_DENIED") || httpCode == 403 ->
            "Server permission denied — check Firestore rules (docs/ADMIN-SETUP-BN.md). " +
                "সার্ভারের অনুমতি মিলছে না, সেটআপ গাইড দেখুন।"
        firebaseError.isNotEmpty() -> firebaseError
        else -> "Network/server error ($httpCode). ইন্টারনেট সংযোগ দেখুন।"
    }
}
