package com.example.features.auth

import android.content.Context
import com.example.data.local.AppDatabase

/**
 * Decides whose data "Delete account & wipe data" may erase. A profile is only erased when it is, without doubt,
 * the one the user is in and the one the confirmation named; anything unclear refuses instead of guessing.
 */
object ProfileDeletionPolicy {

    sealed class Target(val partitionKey: String, val label: String) {
        object OfflineUser : Target("guest", "Offline User")
        data class Account(val email: String) : Target(email, email)
    }

    const val NOT_SURE_WHICH_PROFILE =
        "Couldn't tell which profile is open, so nothing was deleted. Reopen the profile you want to delete and try again."
    const val PROFILE_CHANGED =
        "The open profile changed after you confirmed, so nothing was deleted. Check which profile is open and try again."

    private fun isOfflineKey(value: String) = value.isBlank() || value == "guest" || value == "offline"

    /**
     * The profile the app is in right now, or null when that is not certain.
     * [sessionEmail] is the active session's email, [shownEmail] the signed-in user the screens show,
     * [activeUserKey] the open database partition ([AppDatabase.getActiveUserKey]).
     */
    fun activeProfile(sessionEmail: String?, shownEmail: String?, isOfflineMode: Boolean, activeUserKey: String): Target? {
        val session = sessionEmail?.trim()?.lowercase().orEmpty()
        val shown = shownEmail?.trim()?.lowercase().orEmpty()
        if (!isOfflineKey(session)) {
            if (shown.isNotBlank() && shown != session) return null
            if (AppDatabase.sanitizeUserKey(session) != activeUserKey) return null
            return Target.Account(session)
        }
        // No signed-in account: only the Offline User, and only when it is explicitly the open profile
        if (!isOfflineKey(shown)) return null
        return if (isOfflineMode && activeUserKey == "guest") Target.OfflineUser else null
    }

    /** Null when [confirmed] (named on the confirmation dialog) may be erased now; otherwise why not. */
    fun refusal(confirmed: Target?, current: Target?): String? = when {
        confirmed == null || current == null -> NOT_SURE_WHICH_PROFILE
        confirmed != current -> PROFILE_CHANGED
        else -> null
    }

    /** Closes and deletes [target]'s database file (with its -wal/-shm/-journal). No other profile is touched. */
    fun deleteDatabaseFiles(context: Context, target: Target): Boolean {
        AppDatabase.closeDatabaseForUser(context, target.partitionKey)
        val fileName = AppDatabase.getDatabaseFileName(context, target.partitionKey)
        return context.applicationContext.deleteDatabase(fileName)
    }
}
