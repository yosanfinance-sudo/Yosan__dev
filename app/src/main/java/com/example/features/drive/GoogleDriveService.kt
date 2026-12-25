package com.example.features.drive

import android.content.Context
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.remote.*
import com.example.utils.BackupEncryptionUtil
import com.example.utils.BackupPinStore
import com.example.utils.BackupService
import com.example.utils.RestoreResult
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

sealed class DriveOperationResult<out T> {
    data class Success<out T>(val data: T, val message: String = "") : DriveOperationResult<T>()
    data class Error(val message: String, val code: String = "DRIVE_ERROR") : DriveOperationResult<Nothing>()
}

data class DriveBackupDetails(
    val json: String,
    val fileName: String,
    val modifiedTime: String? = null
)

class GoogleDriveService(
    private val context: Context,
    private val tokenManager: SecureTokenManager
) {
    private val TAG = "GoogleDriveService"
    private val MAX_OLDER_BACKUPS_TO_TRY = 15
    private val driveApi: GoogleDriveApi = ApiClient.getGoogleDriveApi()

    // Last Drive HTTP failure, used to explain what went wrong (expired access, full Drive)
    @Volatile private var lastFailureCode: Int = 0
    @Volatile private var lastFailureReason: String = ""
    @Volatile private var consentNeeded: Boolean = false

    private fun noteFailure(what: String, code: Int, body: String?) {
        lastFailureCode = code
        // Keep only Drive's machine-readable reason (e.g. storageQuotaExceeded), never the whole body
        lastFailureReason = body?.let { DRIVE_REASON.find(it)?.groupValues?.get(1) } ?: ""
        Log.e(TAG, "$what: HTTP $code $lastFailureReason")
    }

    private fun resetFailure() {
        lastFailureCode = 0
        lastFailureReason = ""
    }

    /** Access revoked/expired (401, or Play Services needs consent again). */
    private fun isAuthFailure(): Boolean =
        consentNeeded || lastFailureCode == 401 ||
            (lastFailureCode == 403 && lastFailureReason in setOf("insufficientPermissions", "authError", "forbidden"))

    /** Turns the last failure into a message the user can act on, or [fallback]. */
    private fun failureResult(fallback: String): DriveOperationResult.Error = when {
        isAuthFailure() -> DriveOperationResult.Error(
            "Google Drive access has expired or was removed. Open Settings, disconnect Google Drive and connect it again.",
            "DRIVE_CONSENT_NEEDED"
        )
        lastFailureReason == "storageQuotaExceeded" -> DriveOperationResult.Error(
            "Your Google Drive is full. Free up space in Drive, then back up again.",
            "DRIVE_QUOTA"
        )
        lastFailureCode == 429 || lastFailureReason.contains("rateLimit", ignoreCase = true) -> DriveOperationResult.Error(
            "Google Drive is busy. Try again in a minute.",
            "DRIVE_RATE_LIMIT"
        )
        else -> DriveOperationResult.Error(fallback)
    }

    fun isConnected(): Boolean {
        return tokenManager.isDriveConnected()
    }

    fun getConnectedDriveEmail(): String? {
        return tokenManager.getDriveEmail()
    }

    fun disconnectDrive() {
        tokenManager.clearDriveTokens()
        Log.i(TAG, "Google Drive disconnected locally")
    }

    suspend fun getValidDriveToken(): String? = withContext(Dispatchers.IO) {
        val candidateEmail = tokenManager.getDriveEmail()?.takeIf { it.isNotBlank() }
            ?: tokenManager.getUserEmail()?.takeIf { it.isNotBlank() }
        val driveEmail = candidateEmail
        val currentToken = tokenManager.getDriveAccessToken()
        if (!driveEmail.isNullOrBlank()) {
            try {
                val authManager = GoogleDriveAuthManager(context)
                val tokenRes = authManager.fetchAccessTokenForEmail(driveEmail)
                if (tokenRes is DriveAuthTokenResult.Success) {
                    consentNeeded = false
                    // After "Disconnect" a restore may still read Drive, but must not quietly reconnect it
                    if (!tokenManager.isDriveDisconnectedByUser()) {
                        tokenManager.saveDriveTokens(accessToken = tokenRes.token, driveEmail = driveEmail)
                    }
                    return@withContext tokenRes.token
                }
                // Access was revoked in the Google account: the cached token will be rejected
                if (tokenRes is DriveAuthTokenResult.NeedsUserConsent) consentNeeded = true
            } catch (e: Exception) {
                Log.w(TAG, "Silent Drive token refresh: ${e.message}")
            }
        }
        currentToken
    }

    /**
     * A token Drive accepts right now. Play Services can hand back a cached token Drive already
     * rejects; that one is dropped and a fresh one requested, once.
     */
    suspend fun getWorkingDriveToken(): String? = withContext(Dispatchers.IO) {
        val token = getValidDriveToken()?.takeIf { it.isNotBlank() } ?: return@withContext null
        resetFailure()
        if (getOrCreateRootFolder(token) != null || lastFailureCode != 401) return@withContext token
        GoogleDriveAuthManager(context).clearToken(token)
        getValidDriveToken()?.takeIf { it.isNotBlank() }
    }

    /** What the user can do about the last Drive failure (expired access, full Drive, busy), or [fallback]. */
    fun describeLastFailure(fallback: String): String = failureResult(fallback).message

    /**
     * Resolves the root "Yosan-Backup" folder ID, creating it if it does not yet exist.
     * Prevents duplicate folder creation by querying first.
     */
    suspend fun getOrCreateRootFolder(bearerToken: String): String? = withContext(Dispatchers.IO) {
        try {
            val query = "mimeType = 'application/vnd.google-apps.folder' and name = 'Yosan-Backup' and trashed = false"
            val response = driveApi.listFiles(bearerToken = "Bearer $bearerToken", query = query)
            if (response.isSuccessful && response.body() != null) {
                val existing = response.body()!!.files.firstOrNull()
                if (existing != null) {
                    return@withContext existing.id
                }
            } else if (!response.isSuccessful) {
                noteFailure("Failed to list folders", response.code(), response.errorBody()?.string())
                return@withContext null
            }

            // Create Yosan-Backup folder using clean metadata request
            val folderMetadata = com.example.data.remote.GoogleDriveCreateFolderRequest(
                name = "Yosan-Backup"
            )
            val createRes = driveApi.createFolder(bearerToken = "Bearer $bearerToken", folder = folderMetadata)
            if (createRes.isSuccessful && createRes.body() != null) {
                val createdId = createRes.body()!!.id
                Log.i(TAG, "Root 'Yosan-Backup' folder created successfully: $createdId")
                return@withContext createdId
            } else {
                noteFailure("Failed to create root folder", createRes.code(), createRes.errorBody()?.string())
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving root Drive folder: ${e.message}", e)
            null
        }
    }

    /**
     * Resolves the "versions" subfolder inside "Yosan-Backup", creating it if missing.
     */
    suspend fun getOrCreateVersionsFolder(bearerToken: String, rootFolderId: String): String? = withContext(Dispatchers.IO) {
        try {
            val query = "mimeType = 'application/vnd.google-apps.folder' and name = 'versions' and '${rootFolderId}' in parents and trashed = false"
            val response = driveApi.listFiles(bearerToken = "Bearer $bearerToken", query = query)
            if (response.isSuccessful && response.body() != null) {
                val existing = response.body()!!.files.firstOrNull()
                if (existing != null) {
                    return@withContext existing.id
                }
            } else if (!response.isSuccessful) {
                noteFailure("Failed to list versions subfolder", response.code(), response.errorBody()?.string())
                return@withContext null
            }

            // Create versions subfolder using clean metadata request
            val folderMetadata = com.example.data.remote.GoogleDriveCreateFolderRequest(
                name = "versions",
                parents = listOf(rootFolderId)
            )
            val createRes = driveApi.createFolder(bearerToken = "Bearer $bearerToken", folder = folderMetadata)
            if (createRes.isSuccessful && createRes.body() != null) {
                val createdId = createRes.body()!!.id
                Log.i(TAG, "Versions subfolder created successfully: $createdId")
                return@withContext createdId
            } else {
                noteFailure("Failed to create versions folder", createRes.code(), createRes.errorBody()?.string())
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving versions subfolder: ${e.message}", e)
            null
        }
    }

    /**
     * Verifies and immediately provisions both the root 'Yosan-Backup' folder
     * and the 'versions' subfolder upon account connection.
     */
    suspend fun ensureDriveFoldersExist(bearerToken: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val rootId = getOrCreateRootFolder(bearerToken)
            if (!rootId.isNullOrBlank()) {
                val versionsId = getOrCreateVersionsFolder(bearerToken, rootId)
                Log.i(TAG, "Google Drive folders verified (root=$rootId, versions=$versionsId)")
                true
            } else {
                Log.e(TAG, "Could not verify or create root Google Drive folder")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "ensureDriveFoldersExist failed: ${e.message}", e)
            false
        }
    }

    /**
     * Uploads or updates a JSON backup file in the specified Google Drive folder.
     */
    suspend fun uploadJsonFile(
        bearerToken: String,
        folderId: String,
        fileName: String,
        jsonString: String
    ): String? = withContext(Dispatchers.IO) {
        try {
            // Check if file already exists in folder
            val query = "name = '$fileName' and '$folderId' in parents and trashed = false"
            val listRes = driveApi.listFiles(bearerToken = "Bearer $bearerToken", query = query)
            if (!listRes.isSuccessful) {
                noteFailure("Failed to query file '$fileName'", listRes.code(), listRes.errorBody()?.string())
                return@withContext null
            }
            val existingFile = listRes.body()?.files?.firstOrNull()

            val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
            val requestBody = jsonString.toRequestBody(mediaType)

            if (existingFile != null) {
                // Update media content of existing file
                val updateRes = driveApi.updateMedia(
                    bearerToken = "Bearer $bearerToken",
                    fileId = existingFile.id,
                    body = requestBody
                )
                if (updateRes.isSuccessful && updateRes.body() != null) {
                    return@withContext updateRes.body()!!.id
                } else {
                    noteFailure("Failed to update media", updateRes.code(), updateRes.errorBody()?.string())
                    return@withContext null
                }
            } else {
                // Construct multipart creation
                val boundary = "YosanDriveBoundary_" + System.currentTimeMillis()
                val metadataJson = """{"name":"$fileName","parents":["$folderId"],"mimeType":"application/json"}"""

                val multipartContent = buildString {
                    append("--$boundary\r\n")
                    append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                    append(metadataJson)
                    append("\r\n--$boundary\r\n")
                    append("Content-Type: application/json\r\n\r\n")
                    append(jsonString)
                    append("\r\n--$boundary--\r\n")
                }

                val multipartBody = multipartContent.toRequestBody("multipart/related; boundary=$boundary".toMediaTypeOrNull())
                val uploadRes = driveApi.uploadMultipart(
                    bearerToken = "Bearer $bearerToken",
                    multipartBody = multipartBody
                )
                if (uploadRes.isSuccessful && uploadRes.body() != null) {
                    return@withContext uploadRes.body()!!.id
                } else {
                    noteFailure("Failed to create file", uploadRes.code(), uploadRes.errorBody()?.string())
                    return@withContext null
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error uploading JSON to Drive: ${e.message}", e)
            null
        }
    }

    /**
     * Downloads file contents by file ID.
     */
    suspend fun downloadJsonFile(bearerToken: String, fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            val response = driveApi.downloadMedia(bearerToken = "Bearer $bearerToken", fileId = fileId)
            if (response.isSuccessful && response.body() != null) {
                return@withContext response.body()!!.string()
            }
            noteFailure("Failed to download file", response.code(), response.errorBody()?.string())
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error downloading Drive file: ${e.message}", e)
            null
        }
    }

    private fun getBackupManifestFileName(userEmail: String? = null): String =
        DriveBackupFiles.manifestName(userEmail?.takeIf { it.isNotBlank() } ?: tokenManager.getUserEmail())

    fun formatDriveBackupFileName(userEmail: String? = null): String {
        val email = userEmail?.takeIf { it.isNotBlank() } ?: tokenManager.getUserEmail() ?: "user"
        val prefix = DriveBackupFiles.snapshotPrefix(email)
        val timePart = java.text.SimpleDateFormat("HH:mm;dd:MM", java.util.Locale.US).format(java.util.Date())
        return "$prefix$timePart"
    }

    /** Lists JSON files in [folderId], or null when Drive couldn't be read (never confused with "none"). */
    private suspend fun listJsonFiles(driveToken: String, folderId: String): List<GoogleDriveFileDto>? {
        val res = driveApi.listFiles(
            bearerToken = "Bearer $driveToken",
            query = "'$folderId' in parents and mimeType = 'application/json' and trashed = false",
            fields = "files(id, name, mimeType, parents, size, modifiedTime, createdTime, trashed)",
            pageSize = 100
        )
        if (!res.isSuccessful) {
            noteFailure("Failed to list backups", res.code(), res.errorBody()?.string())
            return null
        }
        return res.body()?.files.orEmpty()
    }

    /**
     * This user's backups, newest first (the current backup before the snapshots). One Google Drive can
     * hold the backups of several Yosan profiles, so other profiles' files are left out.
     * Null when Drive couldn't be read.
     */
    private suspend fun findOwnBackups(driveToken: String, userEmail: String?): List<GoogleDriveFileDto>? {
        val rootFolderId = getOrCreateRootFolder(driveToken) ?: return null
        val versionsFolderId = getOrCreateVersionsFolder(driveToken, rootFolderId) ?: return null
        val root = listJsonFiles(driveToken, rootFolderId) ?: return null
        val versions = listJsonFiles(driveToken, versionsFolderId) ?: return null
        val email = userEmail?.takeIf { it.isNotBlank() } ?: tokenManager.getUserEmail()
        return DriveBackupFiles.ownBackups(root + versions, email)
    }

    suspend fun getLatestBackupDetails(driveToken: String, userEmail: String? = null): DriveBackupDetails? = withContext(Dispatchers.IO) {
        try {
            val file = findOwnBackups(driveToken, userEmail)?.firstOrNull() ?: return@withContext null
            val json = downloadJsonFile(driveToken, file.id) ?: return@withContext null
            val storedName = try {
                JSONObject(json).optString("backup_file_name", "")
            } catch (_: Exception) {
                ""
            }
            val displayFileName = storedName.ifBlank {
                if (file.name.startsWith("detailsaboutbackup")) formatDriveBackupFileName(userEmail) else file.name
            }
            DriveBackupDetails(json = json, fileName = displayFileName, modifiedTime = file.modifiedTime ?: file.createdTime)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching latest backup details from Drive: ${e.message}", e)
            null
        }
    }

    /**
     * A cheap fingerprint of the user's current backup on Drive (file id and modified time), without
     * downloading it. "" when there is no backup yet, null when Drive could not be checked.
     * A change since this phone last wrote or read it means another phone backed up in between.
     */
    suspend fun getBackupMarker(driveToken: String, userEmail: String? = null): String? = withContext(Dispatchers.IO) {
        try {
            val rootFolderId = getOrCreateRootFolder(driveToken) ?: return@withContext null
            val manifestName = getBackupManifestFileName(userEmail)
            val names = listOf(manifestName, "detailsaboutbackup.json").distinct()
            for (name in names) {
                val res = driveApi.listFiles(
                    bearerToken = "Bearer $driveToken",
                    query = "name = '$name' and '$rootFolderId' in parents and trashed = false",
                    fields = "files(id, modifiedTime)"
                )
                if (!res.isSuccessful) return@withContext null
                val file = res.body()?.files?.maxByOrNull { it.modifiedTime ?: "" } ?: continue
                return@withContext "${file.id}@${file.modifiedTime.orEmpty()}"
            }
            ""
        } catch (e: Exception) {
            Log.w(TAG, "Could not check the Drive backup: ${e.message}")
            null
        }
    }

    suspend fun getLatestBackupContent(driveToken: String, userEmail: String? = null): String? = withContext(Dispatchers.IO) {
        try {
            val file = findOwnBackups(driveToken, userEmail)?.firstOrNull() ?: return@withContext null
            downloadJsonFile(driveToken, file.id)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching latest backup content from Drive: ${e.message}", e)
            null
        }
    }

    /**
     * Performs a complete backup cycle directly to user's Google Drive:
     * 1. Generates JSON backup payload with SHA-256 checksum.
     * 2. Finds/creates "Yosan-Backup" root and "versions" subfolder.
     * 3. Writes historical snapshot `versions/backup-v%04d.json`.
     * 4. Updates root `detailsaboutbackup.json`.
     */
    suspend fun performDirectDriveBackup(
        database: AppDatabase,
        nextVersion: Int
    ): DriveOperationResult<DriveBackupVersionDto> = withContext(Dispatchers.IO) {
        var driveToken: String = (getValidDriveToken() ?: tokenManager.getDriveAccessToken()).orEmpty()
        if (driveToken.isBlank()) {
            return@withContext DriveOperationResult.Error(
                "Google Drive access token missing. Please connect Google Drive in Settings.",
                "DRIVE_NOT_CONNECTED"
            )
        }

        try {
            resetFailure()
            var rootFolderId = getOrCreateRootFolder(driveToken)
            if (rootFolderId == null && lastFailureCode == 401) {
                // Cached token expired: drop it and ask Play Services for a fresh one, once
                GoogleDriveAuthManager(context).clearToken(driveToken)
                getValidDriveToken()?.let { fresh ->
                    driveToken = fresh
                    resetFailure()
                    rootFolderId = getOrCreateRootFolder(fresh)
                }
            }
            if (rootFolderId == null) {
                return@withContext failureResult("Could not access 'Yosan-Backup' folder on Google Drive.")
            }

            val versionsFolderId = getOrCreateVersionsFolder(driveToken, rootFolderId)
                ?: return@withContext failureResult("Could not access 'versions' directory on Google Drive.")

            val backupJson = BackupService.generateBackupJsonObject(database, nextVersion)
            val rawJsonStr = backupJson.toString(2)

            val email = (tokenManager.getUserEmail() ?: tokenManager.getDriveEmail() ?: "").trim().lowercase()
            // New backups are locked with the user's backup PIN; until one is set, keep the old email key
            val backupPin = BackupPinStore.get(context, BackupPinStore.userKeyFor(email))
            val jsonStr = if (backupPin != null) {
                BackupEncryptionUtil.encryptWithPin(rawJsonStr, backupPin)
            } else {
                BackupEncryptionUtil.encrypt(rawJsonStr, email.ifBlank { "yosan_secure_drive_backup" })
            }

            val namedBackupId = formatDriveBackupFileName(email)
            val snapshotName = "$namedBackupId.json"
            uploadJsonFile(driveToken, versionsFolderId, snapshotName, jsonStr)

            // Remove this user's snapshots that are no longer needed
            pruneOldVersions(driveToken, versionsFolderId, email)

            // 2. Update current backup file
            val manifestName = getBackupManifestFileName()
            val currentFileId = uploadJsonFile(driveToken, rootFolderId, manifestName, jsonStr)
                ?: return@withContext failureResult("Failed to update '$manifestName' on Google Drive.")

            val dto = DriveBackupVersionDto(
                version = nextVersion,
                fileName = manifestName,
                fileId = currentFileId,
                isCurrent = true,
                createdTime = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.format(java.util.Date())
            )

            DriveOperationResult.Success(dto, "Successfully backed up to Google Drive (v$nextVersion)")
        } catch (e: Exception) {
            Log.e(TAG, "Direct Drive backup failed: ${e.message}", e)
            DriveOperationResult.Error(e.localizedMessage ?: "Google Drive backup failed")
        }
    }

    /** Deletes this user's oldest snapshots. Files of other profiles sharing the Drive are never touched. */
    private suspend fun pruneOldVersions(driveToken: String, versionsFolderId: String, userEmail: String?) {
        try {
            val files = listJsonFiles(driveToken, versionsFolderId) ?: return
            for (file in DriveBackupFiles.snapshotsToPrune(files, userEmail)) {
                try {
                    driveApi.deleteFile("Bearer $driveToken", file.id)
                    Log.d(TAG, "Pruned old Drive backup version: ${file.id}")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to delete old version file ${file.id}: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to prune old versions: ${e.message}")
        }
    }

    /**
     * Lists this user's backup files from Google Drive (root Yosan-Backup and versions/ subfolder).
     * Returns a sorted list of backups so the user can choose which version to restore.
     */
    suspend fun listAllDriveBackups(
        driveToken: String,
        userEmail: String? = null
    ): List<DriveBackupVersionDto> = withContext(Dispatchers.IO) {
        val backupsList = mutableListOf<DriveBackupVersionDto>()
        try {
            val distinctFiles = findOwnBackups(driveToken, userEmail) ?: return@withContext emptyList()

            distinctFiles.forEachIndexed { index, file ->
                var verNum = distinctFiles.size - index
                val verMatch = Regex("(?:v|version)[-_]?(\\d+)", RegexOption.IGNORE_CASE).find(file.name)
                if (verMatch != null) {
                    verNum = verMatch.groupValues[1].toIntOrNull() ?: verNum
                }

                backupsList.add(
                    DriveBackupVersionDto(
                        version = verNum,
                        fileName = file.name,
                        fileId = file.id,
                        isCurrent = (index == 0),
                        createdTime = file.modifiedTime ?: file.createdTime,
                        transactionCount = 0
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error listing Drive backup versions: ${e.message}", e)
        }
        backupsList
    }

    /**
     * Downloads and restores a specific backup file from Google Drive using its file ID.
     */
    suspend fun restoreFileFromDrive(
        database: AppDatabase,
        fileId: String,
        userEmail: String? = null
    ): DriveOperationResult<RestoreResult> = withContext(Dispatchers.IO) {
        val driveToken = getValidDriveToken() ?: tokenManager.getDriveAccessToken()
        if (driveToken.isNullOrBlank()) {
            return@withContext DriveOperationResult.Error(
                "Google Drive not connected. Please connect Google Drive first.",
                "DRIVE_NOT_CONNECTED"
            )
        }

        try {
            resetFailure()
            val jsonContent = downloadJsonFile(driveToken, fileId)
                ?: return@withContext failureResult("Could not download backup file from Google Drive.")

            restoreContent(database, jsonContent, userEmail)
        } catch (e: Exception) {
            Log.e(TAG, "Restore from Google Drive file $fileId failed: ${e.message}", e)
            DriveOperationResult.Error(e.localizedMessage ?: "Failed to restore backup from Google Drive")
        }
    }

    /** Replaces the data on this phone with a downloaded backup. */
    private suspend fun restoreContent(
        database: AppDatabase,
        jsonContent: String,
        userEmail: String?
    ): DriveOperationResult<RestoreResult> {
        val result = BackupService.restoreBackupJson(
            jsonContent, database,
            clearExisting = true,
            passphrase = tokenManager.legacyBackupPassphrase(userEmail?.takeIf { it.isNotBlank() } ?: tokenManager.getUserEmail()),
            context = context,
            interactive = true
        )
        if (!result.success) {
            return DriveOperationResult.Error(result.message, if (result.pinProblem) "BACKUP_PIN" else "DRIVE_ERROR")
        }
        com.example.features.sync.SyncManager.lastRestoredTimeMs = System.currentTimeMillis()
        database.userProfileDao().updateOnboardingCompleted(true)
        return DriveOperationResult.Success(result, "Google Drive backup restored successfully! ${result.message}")
    }

    /**
     * The newest backup didn't open with the PIN the user typed. Before 1.1.62 a second phone
     * could overwrite the newest backups with ones locked by a PIN typed there, so the user's own
     * PIN may still open an older backup. Finds the newest of [older] that one of the typed PINs
     * opens and, if the user agrees, restores it and keeps that PIN on this phone. Null when none
     * opens or the user says no.
     */
    private suspend fun restoreOlderBackupOpenedByTypedPin(
        database: AppDatabase,
        driveToken: String,
        older: List<DriveBackupVersionDto>,
        userEmail: String?
    ): DriveOperationResult<RestoreResult>? {
        val pins = BackupService.lastRejectedPins
        if (pins.isEmpty()) return null
        for (backup in older.filter { it.fileId.isNotBlank() }.take(MAX_OLDER_BACKUPS_TO_TRY)) {
            val json = downloadJsonFile(driveToken, backup.fileId) ?: continue
            if (!com.example.utils.BackupEncryptionUtil.isPinProtected(json)) continue
            val pin = pins.firstOrNull { com.example.utils.BackupPinStore.opensBackup(json, it) } ?: continue
            val whenMade = backup.createdTime?.take(10)?.let { " from $it" }.orEmpty()
            val agreed = com.example.utils.BackupPinPrompter.confirm(
                title = "Restore an older backup?",
                message = "Your newest backup is locked with a different PIN, probably set on another phone. " +
                    "Your PIN opens an older backup$whenMade. Restoring it replaces the data on this phone with that backup; " +
                    "anything added after it won't be there."
            )
            if (!agreed) return null
            // The restore opens it with the PIN saved on this phone, and later backups use it too
            com.example.utils.BackupPinStore.set(context, com.example.utils.BackupPinStore.activeUserKey(context), pin)
            return restoreFileFromDrive(database, backup.fileId, userEmail)
        }
        return null
    }

    suspend fun restoreLatestFromDrive(
        database: AppDatabase,
        userEmail: String? = null
    ): DriveOperationResult<RestoreResult> = withContext(Dispatchers.IO) {
        val driveToken = getValidDriveToken() ?: tokenManager.getDriveAccessToken()
        if (driveToken.isNullOrBlank()) {
            return@withContext DriveOperationResult.Error(
                "Google Drive not connected. Please connect Google Drive first.",
                "DRIVE_NOT_CONNECTED"
            )
        }

        try {
            resetFailure()
            val allBackups = listAllDriveBackups(driveToken, userEmail)
            val latest = allBackups.firstOrNull()
            if (latest != null && latest.fileId.isNotBlank()) {
                val result = restoreFileFromDrive(database, latest.fileId, userEmail)
                if (result is DriveOperationResult.Error && result.code == "BACKUP_PIN") {
                    restoreOlderBackupOpenedByTypedPin(database, driveToken, allBackups.drop(1), userEmail)?.let {
                        return@withContext it
                    }
                }
                return@withContext result
            }

            failureResult("No backup found for this account in your Google Drive 'Yosan-Backup' folder.")
        } catch (e: Exception) {
            Log.e(TAG, "Direct Drive restore failed: ${e.message}", e)
            DriveOperationResult.Error(e.localizedMessage ?: "Failed to restore backup from Google Drive")
        }
    }

    private companion object {
        val DRIVE_REASON = Regex("\"reason\"\\s*:\\s*\"([A-Za-z]+)\"")
    }

}
