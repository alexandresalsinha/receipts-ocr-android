package com.example.receiptsocr.data.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.receiptsocr.data.model.ReceiptEntity
import com.example.receiptsocr.data.model.ReceiptItem
import com.example.receiptsocr.data.model.decodeTags
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One receipt as stored in the Drive backup file (image omitted — it's a device-local path). */
@Serializable
data class ReceiptBackupEntry(
    val id: String,
    val merchantName: String?,
    val date: String?,
    val totalAmount: Double?,
    val currency: String,
    val category: String,
    val items: List<ReceiptItem>,
    val rawText: String,
    val timestamp: Long,
    val tags: List<String> = emptyList()
)

@Serializable
data class ReceiptsBackup(
    val exportedAt: String,
    val receiptCount: Int,
    val receipts: List<ReceiptBackupEntry>
)

/**
 * Backs up all receipts as JSON to the user's Google Drive, in "My Drive/Receipts backups/
 * receipts_backup.json". Uses the Google Identity Authorization API for OAuth (drive.file scope:
 * the app can only see files it created) and the plain Drive REST API over HttpURLConnection,
 * so no Drive SDK is needed.
 *
 * Requires a one-time OAuth setup in Google Cloud Console (Drive API + consent screen + an
 * Android OAuth client for this package/SHA-1) — see GOOGLE_DRIVE_SETUP.md at the repo root.
 * No client ID or google-services.json is needed in the code.
 */
class DriveBackupManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("drive_backup", Context.MODE_PRIVATE)
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val itemsCodec = Json { ignoreUnknownKeys = true }
    private val backupMutex = Mutex()

    /** Outcome of asking for Drive authorization. */
    sealed interface AuthOutcome {
        data class Authorized(val accessToken: String) : AuthOutcome
        /** The user must approve access; launch [pendingIntent] and feed the result to [handleConsentResult]. */
        data class ConsentRequired(val pendingIntent: PendingIntent) : AuthOutcome
    }

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        private set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /**
     * Requests an access token for the Drive scope. Returns silently with a token once the user
     * has granted access before; otherwise returns a consent PendingIntent for the UI to launch.
     */
    suspend fun requestAuthorization(): AuthOutcome {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
        val result = Identity.getAuthorizationClient(appContext).authorize(request).await()
        return if (result.hasResolution()) {
            AuthOutcome.ConsentRequired(result.pendingIntent!!)
        } else {
            isEnabled = true
            AuthOutcome.Authorized(result.accessToken ?: throw IOException("Google returned no access token."))
        }
    }

    /** Parses the consent activity result. Returns the access token, or null if the user declined. */
    fun handleConsentResult(data: Intent?): String? {
        if (data == null) return null
        return try {
            val result = Identity.getAuthorizationClient(appContext).getAuthorizationResultFromIntent(data)
            result.accessToken?.also { isEnabled = true }
        } catch (e: Exception) {
            null
        }
    }

    /** Turns backup off locally (the Drive folder and its content are left untouched). */
    fun disconnect() {
        isEnabled = false
        prefs.edit().remove(KEY_FOLDER_ID).remove(KEY_FILE_ID).apply()
    }

    /**
     * Writes [receipts] to receipts_backup.json in the "Receipts backups" folder, creating the
     * folder and file on first run. Must only be called when authorized (silent token refresh is
     * handled internally). @throws IOException when the network or Drive API fails.
     */
    suspend fun backup(receipts: List<ReceiptEntity>): Unit = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val token = when (val outcome = requestAuthorization()) {
                is AuthOutcome.Authorized -> outcome.accessToken
                is AuthOutcome.ConsentRequired ->
                    throw IOException("Google Drive access expired. Reconnect from the dashboard.")
            }

            val folderId = ensureFolder(token)
            val fileId = findBackupFile(token, folderId)
            val content = buildBackupJson(receipts)

            if (fileId == null) {
                createBackupFile(token, folderId, content)
            } else {
                updateBackupFile(token, fileId, content)
            }
        }
    }

    private fun buildBackupJson(receipts: List<ReceiptEntity>): String {
        val entries = receipts.map { receipt ->
            ReceiptBackupEntry(
                id = receipt.id,
                merchantName = receipt.merchantName,
                date = receipt.date,
                totalAmount = receipt.totalAmount,
                currency = receipt.currency,
                category = receipt.category,
                items = decodeItems(receipt.itemsJson),
                rawText = receipt.rawText,
                timestamp = receipt.timestamp,
                tags = receipt.decodeTags()
            )
        }
        return json.encodeToString(
            ReceiptsBackup(exportedAt = nowIso(), receiptCount = entries.size, receipts = entries)
        )
    }

    private fun decodeItems(itemsJson: String): List<ReceiptItem> {
        return try {
            itemsCodec.decodeFromString(itemsJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun nowIso(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    // ---- Drive REST calls -------------------------------------------------------------------

    /** Returns the id of the "Receipts backups" folder in My Drive, creating it if missing. */
    private fun ensureFolder(token: String): String {
        // Try the cached id first; it may have been trashed/removed since.
        prefs.getString(KEY_FOLDER_ID, null)?.let { cached ->
            if (fileExists(token, cached)) return cached
        }

        val query = "name='$FOLDER_NAME' and mimeType='$FOLDER_MIME' and 'root' in parents and trashed=false"
        val existing = searchFirstFileId(token, query)
        val folderId = existing ?: createFolder(token)
        prefs.edit().putString(KEY_FOLDER_ID, folderId).apply()
        return folderId
    }

    private fun findBackupFile(token: String, folderId: String): String? {
        prefs.getString(KEY_FILE_ID, null)?.let { cached ->
            if (fileExists(token, cached)) return cached
        }
        val query = "name='$FILE_NAME' and '$folderId' in parents and trashed=false"
        return searchFirstFileId(token, query)?.also {
            prefs.edit().putString(KEY_FILE_ID, it).apply()
        }
    }

    private fun searchFirstFileId(token: String, query: String): String? {
        val url = "$DRIVE_FILES_URL?q=${URLEncoder.encode(query, "UTF-8")}&spaces=drive&fields=files(id)"
        val response = request("GET", url, token)
        return FILE_ID_REGEX.find(response)?.groupValues?.get(1)
    }

    private fun fileExists(token: String, fileId: String): Boolean {
        return try {
            request("GET", "$DRIVE_FILES_URL/$fileId?fields=id,trashed", token)
                .let { !it.contains("\"trashed\": true") && !it.contains("\"trashed\":true") }
        } catch (e: IOException) {
            false
        }
    }

    private fun createFolder(token: String): String {
        val body = """{"name":"$FOLDER_NAME","mimeType":"$FOLDER_MIME","parents":["root"]}"""
        val response = request("POST", "$DRIVE_FILES_URL?fields=id", token, body, "application/json")
        return FILE_ID_REGEX.find(response)?.groupValues?.get(1)
            ?: throw IOException("Drive did not return an id for the created folder.")
    }

    private fun createBackupFile(token: String, folderId: String, content: String): String {
        // Multipart upload: metadata part (name + parent folder) followed by the JSON content.
        val boundary = "receipts-backup-boundary"
        val metadata = """{"name":"$FILE_NAME","parents":["$folderId"]}"""
        val body = buildString {
            append("--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadata).append("\r\n")
            append("--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(content).append("\r\n")
            append("--$boundary--")
        }
        val response = request(
            "POST", "$DRIVE_UPLOAD_URL?uploadType=multipart&fields=id", token,
            body, "multipart/related; boundary=$boundary"
        )
        val fileId = FILE_ID_REGEX.find(response)?.groupValues?.get(1)
            ?: throw IOException("Drive did not return an id for the created backup file.")
        prefs.edit().putString(KEY_FILE_ID, fileId).apply()
        return fileId
    }

    private fun updateBackupFile(token: String, fileId: String, content: String) {
        request("PATCH", "$DRIVE_UPLOAD_URL/$fileId?uploadType=media", token, content, "application/json")
    }

    private fun request(
        method: String,
        url: String,
        token: String,
        body: String? = null,
        contentType: String? = null
    ): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            if (method == "PATCH") {
                // HttpURLConnection doesn't support PATCH natively; Drive honors the override header.
                requestMethod = "POST"
                setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                requestMethod = method
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType ?: "application/json")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw IOException("Drive request failed (HTTP $status): ${responseText.take(300)}")
            }
            return responseText
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val FOLDER_NAME = "Receipts backups"
        const val FILE_NAME = "receipts_backup.json"

        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        private const val TIMEOUT_MS = 30_000

        private const val KEY_ENABLED = "backup_enabled"
        private const val KEY_FOLDER_ID = "backup_folder_id"
        private const val KEY_FILE_ID = "backup_file_id"

        private val FILE_ID_REGEX = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")
    }
}
