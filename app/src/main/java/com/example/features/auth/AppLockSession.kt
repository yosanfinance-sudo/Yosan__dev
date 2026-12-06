package com.example.features.auth

/**
 * Which user has passed the app lock since the app process started.
 *
 * Signing in, restoring a backup or switching account changes the active user without going
 * through the lock screen; the gate in MainActivity uses this to ask for the lock anyway.
 */
object AppLockSession {

    @Volatile
    private var unlockedUserKey: String? = null

    fun markUnlocked(userKey: String) {
        unlockedUserKey = userKey
    }

    fun isUnlocked(userKey: String): Boolean = unlockedUserKey == userKey

    /** The lock must be shown when it is on for a signed-in user who has not unlocked yet. */
    fun mustLock(lockEnabled: Boolean, userSignedIn: Boolean, userKey: String): Boolean =
        lockEnabled && userSignedIn && !isUnlocked(userKey)

    internal fun resetForTest() {
        unlockedUserKey = null
    }
}
