package com.example.features.sync

import android.content.Context
import android.util.Log
import com.example.data.remote.ApiClient
import com.example.features.drive.GoogleDriveService
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Finds the signed-in user's newest backup as stored: Google Drive first, then the Yosan server.
 * Used to check a backup PIN typed on a new phone against the PIN the other phones already use.
 */
object LatestBackupLoader {
    private const val TAG = "LatestBackupLoader"

    suspend fun load(context: Context): String? = withContext(Dispatchers.IO) {
        val tokenManager = SecureTokenManager(context)
        val email = tokenManager.getUserEmail()?.takeIf { it.isNotBlank() } ?: return@withContext null
        try {
            val drive = GoogleDriveService(context, tokenManager)
            if (drive.isConnected()) {
                val token = drive.getValidDriveToken() ?: tokenManager.getDriveAccessToken()
                if (!token.isNullOrBlank()) {
                    drive.getLatestBackupContent(token, email)?.takeIf { it.isNotBlank() }?.let { return@withContext it }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Drive backup lookup failed: ${e.message}")
        }
        try {
            val api = ApiClient.getAuthApi(context)
            val latest = api.getBackupHistory().body()?.backups?.maxByOrNull { it.version } ?: return@withContext null
            api.getBackupVersion(latest.version).body()?.backupJson?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.w(TAG, "Server backup lookup failed: ${e.message}")
            null
        }
    }
}
