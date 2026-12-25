package com.example.features.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.entity.SyncMetadataEntity
import com.example.data.remote.ApiClient
import com.example.features.drive.DriveOperationResult
import com.example.features.drive.GoogleDriveService
import com.example.utils.BackupService
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class StorageMode(val key: String, val displayName: String) {
    LOCAL_ONLY("LOCAL", "Local Only"),
    GOOGLE_DRIVE("DRIVE", "Google Drive"),
    LOCAL_PLUS_DRIVE("SYNC", "Local + Google Drive");

    companion object {
        fun fromKey(key: String?): StorageMode = when (key?.uppercase()) {
            "DRIVE" -> GOOGLE_DRIVE
            "SYNC" -> LOCAL_PLUS_DRIVE
            else -> LOCAL_ONLY
        }
    }
}

enum class SyncState {
    SYNCED,
    PENDING,
    SYNCING,
    OFFLINE,
    FAILED
}

data class SyncStatusInfo(
    val state: SyncState = SyncState.SYNCED,
    val lastSyncTimeMs: Long = 0L,
    val currentVersion: Int = 1,
    val errorMessage: String? = null
)

class SyncManager(
    private val context: Context,
    private val database: AppDatabase,
    private val tokenManager: SecureTokenManager
) {
    companion object {
        private const val TAG = "SyncManager"
        @Volatile
        var isRestoring: Boolean = false
        @Volatile
        var lastRestoredTimeMs: Long = 0L
        private val syncMutex = Mutex()
        /** The Drive backup (file id and modified time) this phone last wrote or merged. */
        const val META_DRIVE_MARKER = "drive_backup_marker"
    }

    private val driveService = GoogleDriveService(context, tokenManager)

    private val _storageMode = MutableStateFlow(StorageMode.fromKey(tokenManager.getStoragePreference()))
    val storageMode: StateFlow<StorageMode> = _storageMode.asStateFlow()

    private val _syncStatus = MutableStateFlow(SyncStatusInfo())
    val syncStatus: StateFlow<SyncStatusInfo> = _syncStatus.asStateFlow()

    suspend fun loadInitialStatus() = withContext(Dispatchers.IO) {
        val storedPref = tokenManager.getStoragePreference()
        _storageMode.value = StorageMode.fromKey(storedPref)

        val lastSyncStr = database.syncDao().getMetadataValue("last_backup_timestamp")
        val versionStr = database.syncDao().getMetadataValue("current_backup_version")
        val statusStr = database.syncDao().getMetadataValue("sync_status")

        val state = when (statusStr) {
            "PENDING" -> SyncState.PENDING
            "SYNCING" -> SyncState.PENDING
            "FAILED" -> SyncState.FAILED
            "OFFLINE" -> SyncState.OFFLINE
            else -> SyncState.SYNCED
        }

        _syncStatus.value = SyncStatusInfo(
            state = state,
            lastSyncTimeMs = lastSyncStr?.toLongOrNull() ?: 0L,
            currentVersion = versionStr?.toIntOrNull() ?: 1,
            errorMessage = null
        )
    }

    private fun isDriveReady(): Boolean =
        driveService.isConnected() && !tokenManager.getDriveAccessToken().isNullOrBlank()

    /** Why [mode] can't be used right now, or null when it can. */
    fun validateMode(mode: StorageMode): String? = when (mode) {
        StorageMode.LOCAL_ONLY -> null
        StorageMode.GOOGLE_DRIVE, StorageMode.LOCAL_PLUS_DRIVE ->
            if (isDriveReady()) null else "Connect Google Drive first, then turn on Drive backups."
    }

    /** Sets the storage mode after checking it can work. Returns why not, or null when it was set. */
    suspend fun setStorageMode(mode: StorageMode): String? = withContext(Dispatchers.IO) {
        validateMode(mode)?.let { return@withContext it }
        _storageMode.value = mode
        tokenManager.setStoragePreference(mode.key)
        try {
            database.userProfileDao().updateStoragePreference(mode.key)
        } catch (_: Exception) {}

        // If switching to LOCAL_ONLY, do not upload; clear pending
        if (mode == StorageMode.LOCAL_ONLY) {
            _syncStatus.value = _syncStatus.value.copy(state = SyncState.SYNCED, errorMessage = null)
            database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "SYNCED"))
        } else if (mode == StorageMode.LOCAL_PLUS_DRIVE) {
            // Trigger synchronization when enabled
            triggerSync()
        }
        null
    }

    /**
     * Call when local records are inserted, modified, or deleted.
     */
    suspend fun markDataChanged() = withContext(Dispatchers.IO) {
        if (_storageMode.value == StorageMode.LOCAL_PLUS_DRIVE || _storageMode.value == StorageMode.GOOGLE_DRIVE) {
            _syncStatus.value = _syncStatus.value.copy(state = SyncState.PENDING)
            database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "PENDING"))
        }
    }

    /** A finished backup makes any "Time to back up" notification stale. */
    private fun clearBackupReminder() {
        try {
            val userKey = AppDatabase.sanitizeUserKey(tokenManager.getUserEmail())
            androidx.core.app.NotificationManagerCompat.from(context).cancel(
                com.example.features.notifications.YosanNotifier.idFor(com.example.features.notifications.NotificationType.BACKUP, userKey)
            )
        } catch (_: Exception) {
        }
    }

    fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Runs one backup or merge at a time, across every SyncManager in the app. */
    private suspend fun <T> exclusively(block: suspend () -> T): T = syncMutex.withLock { block() }

    /**
     * Executes the synchronization pipeline according to selected storage mode.
     */
    suspend fun triggerSync(
        onResult: ((Boolean, String?) -> Unit)? = null,
        userRequested: Boolean = false
    ): Boolean = exclusively { runSync(onResult, userRequested) }

    private suspend fun runSync(
        onResult: ((Boolean, String?) -> Unit)?,
        userRequested: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val driveReady = isDriveReady()
        when (_storageMode.value) {
            StorageMode.LOCAL_ONLY -> if (driveReady) {
                // Connecting Drive is the choice to back up there (no screen offers Local only with Drive on)
                _storageMode.value = StorageMode.GOOGLE_DRIVE
                tokenManager.setStoragePreference(StorageMode.GOOGLE_DRIVE.key)
            } else {
                onResult?.invoke(true, "Local only mode active; no cloud upload needed.")
                return@withContext true
            }
            StorageMode.GOOGLE_DRIVE, StorageMode.LOCAL_PLUS_DRIVE -> if (!driveReady && !userRequested) {
                // Drive was disconnected or its sign-in expired: don't send automatic backups anywhere else
                val errMsg = "Google Drive isn't connected. Connect it in Settings to resume backups."
                _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = errMsg)
                database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
                onResult?.invoke(false, errMsg)
                return@withContext false
            }
        }

        if (!isOnline()) {
            _syncStatus.value = _syncStatus.value.copy(state = SyncState.OFFLINE, errorMessage = "Device is offline. Changes queued for sync.")
            database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "OFFLINE"))
            onResult?.invoke(false, "Offline: sync will resume when internet is available.")
            return@withContext false
        }

        _syncStatus.value = _syncStatus.value.copy(state = SyncState.SYNCING, errorMessage = null)
        database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "SYNCING"))

        val currentVersionStr = database.syncDao().getMetadataValue("current_backup_version")
        val currentVersion = currentVersionStr?.toIntOrNull() ?: 0
        val nextVersion = currentVersion + 1

        try {
            // 1. Try direct Google Drive API if Drive OAuth token is present
            if (driveReady) {
                // Merge a newer backup from another phone first, so this upload never replaces it
                val driveToken = (driveService.getWorkingDriveToken() ?: tokenManager.getDriveAccessToken()).orEmpty()
                val userEmail = tokenManager.getUserEmail()
                val pull = pullNewerDriveBackup(driveToken, userEmail, interactive = userRequested)
                if (pull is PullResult.Failed) {
                    _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = pull.message)
                    database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
                    onResult?.invoke(false, pull.message)
                    return@withContext false
                }
                val driveResult = driveService.performDirectDriveBackup(database, nextVersion)
                return@withContext when (driveResult) {
                    is DriveOperationResult.Success -> {
                        val nowMs = System.currentTimeMillis()
                        database.syncDao().setMetadata(SyncMetadataEntity("current_backup_version", nextVersion.toString()))
                        database.syncDao().setMetadata(SyncMetadataEntity("last_backup_timestamp", nowMs.toString()))
                        database.syncDao().setMetadata(SyncMetadataEntity("current_backup_file_id", driveResult.data.fileId))
                        driveService.getBackupMarker(driveToken, userEmail)?.takeIf { it.isNotEmpty() }?.let {
                            database.syncDao().setMetadata(SyncMetadataEntity(META_DRIVE_MARKER, it))
                        }
                        database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "SYNCED"))
                        clearBackupReminder()

                        _syncStatus.value = SyncStatusInfo(
                            state = SyncState.SYNCED,
                            lastSyncTimeMs = nowMs,
                            currentVersion = nextVersion,
                            errorMessage = null
                        )
                        onResult?.invoke(true, "Google Drive sync completed (v$nextVersion)")
                        true
                    }
                    is DriveOperationResult.Error -> {
                        _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = driveResult.message)
                        database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
                        onResult?.invoke(false, driveResult.message)
                        false
                    }
                }
            }

            // 2. Fallback to backend drive route if backend is reachable
            val api = ApiClient.getAuthApi(context)
            val backupJson = BackupService.generateBackupJsonObject(database, nextVersion)
            // The server copy is locked with the backup PIN (asks for one if none is set yet)
            val backupPin = com.example.utils.BackupPinStore.pinForNewBackup(
                context, com.example.utils.BackupPinStore.activeUserKey(context), interactive = true
            )
            val lockedJson = BackupService.serverBackupPayload(backupJson.toString(), backupPin)
            if (lockedJson == null) {
                val errMsg = "Set a backup PIN to back up to the Yosan server. Nothing was uploaded."
                _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = errMsg)
                database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
                onResult?.invoke(false, errMsg)
                return@withContext false
            }
            val moshi = com.squareup.moshi.Moshi.Builder().build()
            val mapAdapter = moshi.adapter(Map::class.java)
            @Suppress("UNCHECKED_CAST")
            val payloadMap = mapAdapter.fromJson(lockedJson) as? Map<String, Any?>

            val response = api.backupNow(com.example.data.remote.BackupNowRequest(payload = payloadMap))
            if (response.isSuccessful && response.body()?.success == true) {
                val nowMs = System.currentTimeMillis()
                val body = response.body()!!
                val fileId = body.fileId ?: ""

                database.syncDao().setMetadata(SyncMetadataEntity("current_backup_version", body.version.toString()))
                database.syncDao().setMetadata(SyncMetadataEntity("last_backup_timestamp", nowMs.toString()))
                if (fileId.isNotBlank()) {
                    database.syncDao().setMetadata(SyncMetadataEntity("current_backup_file_id", fileId))
                }
                database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "SYNCED"))
                clearBackupReminder()

                _syncStatus.value = SyncStatusInfo(
                    state = SyncState.SYNCED,
                    lastSyncTimeMs = nowMs,
                    currentVersion = body.version,
                    errorMessage = null
                )
                onResult?.invoke(true, body.message ?: "Sync completed (v${body.version})")
                true
            } else {
                val errMsg = "Couldn't back up. Connect Google Drive in Settings, then try again."
                _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = errMsg)
                database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
                onResult?.invoke(false, errMsg)
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Sync error: ${e.message}", e)
            val errMsg = e.localizedMessage ?: "Synchronization failed"
            _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = errMsg)
            database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "FAILED"))
            onResult?.invoke(false, errMsg)
            false
        }
    }

    /** Outcome of checking Drive for a backup another phone made since this phone last synced. */
    sealed class PullResult {
        object UpToDate : PullResult()
        object Merged : PullResult()
        data class Failed(val message: String, val pinProblem: Boolean = false) : PullResult()
    }

    /**
     * Merges in the Drive backup when another phone wrote it after this phone last uploaded or merged.
     * Merging only adds what is missing here, so nothing on this phone is lost. Run before every Drive
     * upload: an upload that skipped it would replace the other phone's newer backup.
     */
    suspend fun pullNewerDriveBackup(
        driveToken: String,
        userEmail: String?,
        interactive: Boolean
    ): PullResult = withContext(Dispatchers.IO) {
        val marker = driveService.getBackupMarker(driveToken, userEmail)
            ?: return@withContext PullResult.Failed(
                driveService.describeLastFailure("Couldn't check Google Drive for a newer backup. Nothing was uploaded; try again.")
            )
        if (marker.isEmpty()) return@withContext PullResult.UpToDate
        val known = database.syncDao().getMetadataValue(META_DRIVE_MARKER)
        if (marker == known) return@withContext PullResult.UpToDate

        val remoteJson = driveService.getLatestBackupContent(driveToken, userEmail)
            ?: return@withContext PullResult.Failed(
                driveService.describeLastFailure("Couldn't download the newer backup from Google Drive. Nothing was uploaded; try again.")
            )
        Log.i(TAG, "Drive backup changed since this phone last synced; merging it before uploading")
        isRestoring = true
        val result = try {
            BackupService.restoreBackupJson(
                remoteJson, database,
                clearExisting = false,
                passphrase = tokenManager.legacyBackupPassphrase(userEmail),
                context = context,
                interactive = interactive
            )
        } finally {
            isRestoring = false
        }
        if (!result.success) {
            val message = if (result.pinProblem) {
                "Your Google Drive has a newer backup from another phone, locked with your backup PIN. Tap Back up now and enter that PIN to merge it. Nothing was uploaded."
            } else {
                "Couldn't merge the newer backup from Google Drive (${result.message}). Nothing was uploaded."
            }
            return@withContext PullResult.Failed(message, result.pinProblem)
        }
        lastRestoredTimeMs = System.currentTimeMillis()
        database.syncDao().setMetadata(SyncMetadataEntity(META_DRIVE_MARKER, marker))
        PullResult.Merged
    }

    /**
     * Checks if Google Drive has a backup another phone made since this one last synced, and merges it
     * in so both phones stay in step. Never uploads, never removes local data.
     */
    suspend fun syncWithDriveIfNewer(userEmail: String? = null): Boolean = exclusively { mergeIfNewer(userEmail) }

    private suspend fun mergeIfNewer(userEmail: String?): Boolean = withContext(Dispatchers.IO) {
        if (!isOnline() || !isDriveReady()) return@withContext false
        if (!tokenManager.isLiveSyncEnabled()) return@withContext false
        try {
            // The stored token lasts an hour, so it has usually expired by the time the app is opened again
            val driveToken = driveService.getWorkingDriveToken() ?: return@withContext false
            val targetEmail = userEmail ?: tokenManager.getUserEmail()
            when (val pull = pullNewerDriveBackup(driveToken, targetEmail, interactive = false)) {
                PullResult.Merged -> {
                    val nowMs = System.currentTimeMillis()
                    database.syncDao().setMetadata(SyncMetadataEntity("sync_status", "SYNCED"))
                    _syncStatus.value = _syncStatus.value.copy(state = SyncState.SYNCED, lastSyncTimeMs = nowMs, errorMessage = null)
                    Log.i(TAG, "Merged a newer Google Drive backup from another device")
                    return@withContext true
                }
                is PullResult.Failed -> {
                    Log.w(TAG, "Auto-merge skipped: ${pull.message}")
                    if (pull.pinProblem) {
                        _syncStatus.value = _syncStatus.value.copy(state = SyncState.FAILED, errorMessage = pull.message)
                    }
                }
                PullResult.UpToDate -> Unit
            }
        } catch (e: Exception) {
            Log.w(TAG, "syncWithDriveIfNewer check failed: ${e.message}")
        }
        false
    }
}
