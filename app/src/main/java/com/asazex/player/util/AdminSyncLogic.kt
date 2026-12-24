package com.asazex.player.util

/**
 * Pure (Android-free) logic for the v2.4 Admin Sync feature, unit-tested on
 * the JVM. Design rules that must never change:
 *  - Each phone has its OWN vault Gmail; after a clear consent tap it
 *    registers itself in the owner's admin registry (devices/{id}).
 *    Only the admin account can list/read all devices.
 *  - Sync is opt-in per phone, metadata only (names/counts/sizes/dates).
 *  - NO password, password hash, salt or token is ever put in a sync
 *    payload. [containsSecretKey] + the unit tests guard this.
 *  - No Firebase SDK: Identity Toolkit + Firestore REST over HTTPS.
 */
object AdminSyncLogic {

    const val SCHEMA_VERSION = 1
    const val MAX_SYNC_FILES = 1000

    data class FileMeta(
        val name: String,
        val folder: String,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val type: String // "video" | "photo" | "other"
    )

    data class FolderMeta(val name: String, val fileCount: Int)

    data class DeviceSnapshot(
        val deviceId: String,
        val model: String,
        val manufacturer: String,
        val androidVersion: String,
        val appVersion: String,
        val vaultEmail: String,
        val lastSeenMs: Long,
        val vaultFolders: List<FolderMeta>,
        val vaultFiles: List<FileMeta>,
        val galleryFolders: List<FolderMeta>,
        val galleryFiles: List<FileMeta>,
        // v2.6: photo folder/file metadata (names/counts only).
        val photoFolders: List<FolderMeta> = emptyList(),
        val photoFiles: List<FileMeta> = emptyList()
    )

    data class DeviceSummary(
        val deviceId: String,
        val docId: String = "",
        val model: String,
        val manufacturer: String,
        val androidVersion: String,
        val appVersion: String,
        val vaultEmail: String,
        val lastSeenMs: Long,
        val vaultFileCount: Int,
        val vaultFolderCount: Int,
        val galleryVideoCount: Int,
        val galleryPhotoCount: Int = 0
    )

    data class DeviceDetail(
        val summary: DeviceSummary,
        val vaultFolders: List<FolderMeta>,
        val vaultFiles: List<FileMeta>,
        val galleryFolders: List<FolderMeta>,
        val galleryFiles: List<FileMeta>,
        val photoFolders: List<FolderMeta> = emptyList(),
        val photoFiles: List<FileMeta> = emptyList()
    )

    data class AuthResult(
        val uid: String,
        val email: String,
        val idToken: String,
        val refreshToken: String,
        val expiresInSec: Long
    )

    // ----- Config / device id -----

    fun configReady(apiKey: String?, projectId: String?): Boolean {
        val key = apiKey?.trim().orEmpty()
        val project = projectId?.trim().orEmpty()
        if (key.length < 10 || key.any { it.isWhitespace() }) return false
        if (project.isEmpty() || !project.all { it.isLowerCase() || it.isDigit() || it == '-' }) {
            return false
        }
        return true
    }

    private val UUID_RE = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    )

    /** Stable per-phone id: keep the stored one, generate only if missing/bad. */
    fun ensureDeviceId(existing: String?, generate: () -> String): String {
        val e = existing?.trim().orEmpty()
        return if (UUID_RE.matches(e)) e else generate()
    }

    // ----- Endpoints -----

    fun signInUrl(apiKey: String) =
        "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${enc(apiKey)}"

    fun signUpUrl(apiKey: String) =
        "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=${enc(apiKey)}"

    fun refreshUrl(apiKey: String) =
        "https://securetoken.googleapis.com/v1/token?key=${enc(apiKey)}"

    fun anonymousSignUpUrl(apiKey: String) =
        "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=${enc(apiKey)}"

    // Single-admin registry: every consented phone registers ONE document
    // under devices/{its anonymous auth uid}. Only the admin uid (set in
    // Firestore rules) can list/read them all. See docs/firestore.rules.
    fun deviceDocUrl(projectId: String, deviceDocId: String) =
        "https://firestore.googleapis.com/v1/projects/${enc(projectId)}" +
            "/databases/(default)/documents/devices/${enc(deviceDocId)}"

    fun devicesListUrl(projectId: String) =
        "https://firestore.googleapis.com/v1/projects/${enc(projectId)}" +
            "/databases/(default)/documents/devices?pageSize=100"

    private fun enc(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ----- Payload (metadata only, never secrets) -----

    private val SECRET_KEYS = setOf(
        "password", "passwd", "pwd", "hash", "salt", "token", "refreshtoken",
        "idtoken", "secret", "credential", "credentials"
    )

    /** True if any nested key looks like a secret. Payloads must return false. */
    fun containsSecretKey(value: Any?): Boolean = when (value) {
        is Map<*, *> -> value.entries.any { (k, v) ->
            k.toString().lowercase().replace("_", "").replace("-", "") in SECRET_KEYS ||
                containsSecretKey(v)
        }
        is List<*> -> value.any { containsSecretKey(it) }
        else -> false
    }

    fun buildPayload(s: DeviceSnapshot): Map<String, Any?> {
        val vaultFiles = s.vaultFiles.take(MAX_SYNC_FILES)
        val galleryFiles = s.galleryFiles.take(MAX_SYNC_FILES)
        val photoFiles = s.photoFiles.take(MAX_SYNC_FILES)
        val payload = linkedMapOf<String, Any?>(
            "schemaVersion" to SCHEMA_VERSION.toLong(),
            "metadataOnly" to true,
            "deviceId" to s.deviceId,
            "model" to s.model,
            "manufacturer" to s.manufacturer,
            "androidVersion" to s.androidVersion,
            "appVersion" to s.appVersion,
            "vaultGmail" to s.vaultEmail,
            "lastSeenMs" to s.lastSeenMs,
            "vaultFileCount" to s.vaultFiles.size.toLong(),
            "vaultFolderCount" to s.vaultFolders.size.toLong(),
            "galleryVideoCount" to s.galleryFiles.size.toLong(),
            "galleryPhotoCount" to s.photoFiles.size.toLong(),
            "vaultFolders" to s.vaultFolders.map { folderMap(it) },
            "vaultFiles" to vaultFiles.map { fileMap(it) },
            "galleryFolders" to s.galleryFolders.map { folderMap(it) },
            "galleryFiles" to galleryFiles.map { fileMap(it) },
            "photoFolders" to s.photoFolders.map { folderMap(it) },
            "photoFiles" to photoFiles.map { fileMap(it) }
        )
        check(!containsSecretKey(payload)) { "sync payload must never contain secrets" }
        return payload
    }

    private fun folderMap(f: FolderMeta): Map<String, Any?> = linkedMapOf(
        "name" to f.name, "fileCount" to f.fileCount.toLong()
    )

    private fun fileMap(f: FileMeta): Map<String, Any?> = linkedMapOf(
        "name" to f.name,
        "folder" to f.folder,
        "sizeBytes" to f.sizeBytes,
        "modifiedMs" to f.modifiedMs,
        "type" to f.type
    )

    fun fileTypeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv",
            "mpg", "mpeg" -> "video"
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif" -> "photo"
            else -> "other"
        }
    }

    // ----- Firestore REST encoding -----

    /** {"fields": {...typed values...}} JSON body for a PATCH document write. */
    fun firestoreDocumentJson(payload: Map<String, Any?>): String =
        writeJson(mapOf("fields" to payload.mapValues { firestoreValue(it.value) }))

    private fun firestoreValue(v: Any?): Any? = when (v) {
        null -> mapOf("nullValue" to null)
        is Boolean -> mapOf("booleanValue" to v)
        is Int -> mapOf("integerValue" to v.toString())
        is Long -> mapOf("integerValue" to v.toString())
        is Double -> mapOf("doubleValue" to v)
        is String -> mapOf("stringValue" to v)
        is List<*> -> mapOf("arrayValue" to mapOf("values" to v.map { firestoreValue(it) }))
        is Map<*, *> -> mapOf(
            "mapValue" to mapOf(
                "fields" to v.entries.associate { it.key.toString() to firestoreValue(it.value) }
            )
        )
        else -> mapOf("stringValue" to v.toString())
    }

    private fun decodeFirestoreValue(v: Any?): Any? {
        val m = v as? Map<*, *> ?: return null
        return when {
            m.containsKey("stringValue") -> m["stringValue"]?.toString() ?: ""
            m.containsKey("integerValue") -> m["integerValue"]?.toString()?.toLongOrNull() ?: 0L
            m.containsKey("doubleValue") -> (m["doubleValue"] as? Number)?.toDouble() ?: 0.0
            m.containsKey("booleanValue") -> m["booleanValue"] as? Boolean ?: false
            m.containsKey("nullValue") -> null
            m.containsKey("arrayValue") -> {
                val values = (m["arrayValue"] as? Map<*, *>)?.get("values") as? List<*>
                values?.map { decodeFirestoreValue(it) } ?: emptyList<Any?>()
            }
            m.containsKey("mapValue") -> {
                val fields = (m["mapValue"] as? Map<*, *>)?.get("fields") as? Map<*, *>
                fields?.entries?.associate { it.key.toString() to decodeFirestoreValue(it.value) }
                    ?: emptyMap<String, Any?>()
            }
            else -> null
        }
    }

    private fun decodeFields(doc: Map<*, *>): Map<String, Any?> {
        val fields = doc["fields"] as? Map<*, *> ?: return emptyMap()
        return fields.entries.associate { it.key.toString() to decodeFirestoreValue(it.value) }
    }

    // ----- Parsing server responses -----

    fun parseAuthResponse(json: String): AuthResult? {
        val root = parseJson(json) as? Map<*, *> ?: return null
        val uid = (root["localId"] ?: root["user_id"])?.toString().orEmpty()
        val idToken = (root["idToken"] ?: root["id_token"])?.toString().orEmpty()
        val refresh = (root["refreshToken"] ?: root["refresh_token"])?.toString().orEmpty()
        if (uid.isEmpty() || idToken.isEmpty()) return null
        val expires = (root["expiresIn"] ?: root["expires_in"])?.toString()?.toLongOrNull() ?: 3600L
        return AuthResult(
            uid = uid,
            email = root["email"]?.toString().orEmpty(),
            idToken = idToken,
            refreshToken = refresh,
            expiresInSec = expires
        )
    }

    /** Firebase error code/message, e.g. EMAIL_NOT_FOUND, or "" if none. */
    fun parseErrorMessage(json: String): String {
        val root = parseJson(json) as? Map<*, *> ?: return ""
        val error = root["error"] as? Map<*, *> ?: return ""
        return error["message"]?.toString().orEmpty()
    }

    fun parseDevicesResponse(json: String): List<DeviceSummary> {
        val root = parseJson(json) as? Map<*, *> ?: return emptyList()
        val docs = root["documents"] as? List<*> ?: return emptyList()
        return docs.mapNotNull { doc ->
            val d = doc as? Map<*, *> ?: return@mapNotNull null
            summaryFrom(decodeFields(d), docIdFromName(d["name"]?.toString()))
        }.sortedByDescending { it.lastSeenMs }
    }

    fun parseDeviceDocument(json: String): DeviceDetail? {
        val root = parseJson(json) as? Map<*, *> ?: return null
        if (root.containsKey("error")) return null
        val fields = decodeFields(root)
        if (fields.isEmpty()) return null
        return DeviceDetail(
            summary = summaryFrom(fields, docIdFromName(root["name"]?.toString())),
            vaultFolders = folderList(fields["vaultFolders"]),
            vaultFiles = fileList(fields["vaultFiles"]),
            galleryFolders = folderList(fields["galleryFolders"]),
            galleryFiles = fileList(fields["galleryFiles"]),
            photoFolders = folderList(fields["photoFolders"]),
            photoFiles = fileList(fields["photoFiles"])
        )
    }

    private fun docIdFromName(name: String?): String =
        name?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: ""

    private fun summaryFrom(f: Map<String, Any?>, fallbackId: String): DeviceSummary =
        DeviceSummary(
            deviceId = f["deviceId"]?.toString()?.ifEmpty { fallbackId } ?: fallbackId,
            docId = fallbackId,
            model = f["model"]?.toString().orEmpty(),
            manufacturer = f["manufacturer"]?.toString().orEmpty(),
            androidVersion = f["androidVersion"]?.toString().orEmpty(),
            appVersion = f["appVersion"]?.toString().orEmpty(),
            vaultEmail = (f["vaultGmail"] ?: f["vaultEmail"])?.toString().orEmpty(),
            lastSeenMs = (f["lastSeenMs"] as? Number)?.toLong() ?: 0L,
            vaultFileCount = (f["vaultFileCount"] as? Number)?.toInt() ?: 0,
            vaultFolderCount = (f["vaultFolderCount"] as? Number)?.toInt() ?: 0,
            galleryVideoCount = (f["galleryVideoCount"] as? Number)?.toInt() ?: 0,
            galleryPhotoCount = (f["galleryPhotoCount"] as? Number)?.toInt() ?: 0
        )

    private fun folderList(v: Any?): List<FolderMeta> =
        (v as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            FolderMeta(
                name = m["name"]?.toString().orEmpty(),
                fileCount = (m["fileCount"] as? Number)?.toInt() ?: 0
            )
        } ?: emptyList()

    private fun fileList(v: Any?): List<FileMeta> =
        (v as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            FileMeta(
                name = m["name"]?.toString().orEmpty(),
                folder = m["folder"]?.toString().orEmpty(),
                sizeBytes = (m["sizeBytes"] as? Number)?.toLong() ?: 0L,
                modifiedMs = (m["modifiedMs"] as? Number)?.toLong() ?: 0L,
                type = m["type"]?.toString().orEmpty()
            )
        } ?: emptyList()

    // ----- Minimal JSON writer/parser (no org.json dependency) -----

    fun writeJson(value: Any?): String {
        val sb = StringBuilder()
        writeJsonInto(sb, value)
        return sb.toString()
    }

    private fun writeJsonInto(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(value.toString())
            is Int, is Long -> sb.append(value.toString())
            is Double -> sb.append(if (value.isFinite()) value.toString() else "0")
            is String -> writeJsonString(sb, value)
            is List<*> -> {
                sb.append('[')
                value.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    writeJsonInto(sb, item)
                }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value.entries) {
                    if (!first) sb.append(',')
                    first = false
                    writeJsonString(sb, k.toString())
                    sb.append(':')
                    writeJsonInto(sb, v)
                }
                sb.append('}')
            }
            else -> writeJsonString(sb, value.toString())
        }
    }

    private fun writeJsonString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '' -> sb.append("\\f")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    /** Parses JSON into Map/List/String/Long/Double/Boolean/null; null on error. */
    fun parseJson(text: String): Any? = try {
        val p = JsonParser(text)
        val v = p.parseValue()
        p.skipWs()
        if (p.atEnd()) v else null
    } catch (e: Exception) {
        null
    }

    private class JsonParser(private val s: String) {
        private var i = 0
        fun atEnd() = i >= s.length
        fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun parseValue(): Any? {
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("eof")
            return when (s[i]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> parseNumber()
            }
        }

        private fun expect(word: String) {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("bad literal")
            i += word.length
        }

        private fun parseObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            i++ // {
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("expected :")
                i++
                map[key] = parseValue()
                skipWs()
                if (i >= s.length) throw IllegalArgumentException("eof in object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return map }
                    else -> throw IllegalArgumentException("expected , or }")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            val list = mutableListOf<Any?>()
            i++ // [
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return list }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (i >= s.length) throw IllegalArgumentException("eof in array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return list }
                    else -> throw IllegalArgumentException("expected , or ]")
                }
            }
        }

        private fun parseString(): String {
            if (s[i] != '"') throw IllegalArgumentException("expected string")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) throw IllegalArgumentException("bad escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("bad \\u")
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape $e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("unterminated string")
        }

        private fun parseNumber(): Any {
            val start = i
            while (i < s.length && s[i] in "-+0123456789.eE") i++
            val text = s.substring(start, i)
            if (text.isEmpty()) throw IllegalArgumentException("bad value")
            return text.toLongOrNull() ?: text.toDoubleOrNull()
                ?: throw IllegalArgumentException("bad number")
        }
    }
}
