package com.example.features.auth

/**
 * Which users have passed the app lock since the app process started (or since it last locked).
 *
 * Signing in, restoring a backup or switching account changes the active user without going
 * through the lock screen; the gate in MainActivity uses this to ask for the lock anyway.
 */
object AppLockSession {

    /** How long after a fingerprint check the app does not lock again for leaving the foreground. */
    const val GRACE_MS = 3000L

    private val unlockedUserKeys = mutableSetOf<String>()

    /** When a lock or account-switch prompt last succeeded. */
    @Volatile
    var lastVerifiedAt: Long = 0L
        private set

    /** True while a fingerprint/PIN prompt is on screen; the prompt itself must not lock the app. */
    @Volatile
    var isPromptShowing: Boolean = false
        set(value) {
            field = value
            if (value) promptShownAt = System.currentTimeMillis()
        }

    @Volatile
    private var promptShownAt: Long = 0L

    /** A prompt whose result never arrived (activity destroyed) stops counting after this long. */
    private const val PROMPT_MAX_MS = 120_000L

    /**
     * Marks [userKey] as unlocked. Earlier users stay unlocked: the switch prompt marks the
     * target before the switch finishes, and the user still shown meanwhile must not be locked.
     */
    fun markUnlocked(userKey: String, now: Long = System.currentTimeMillis()) {
        synchronized(unlockedUserKeys) { unlockedUserKeys += userKey }
        lastVerifiedAt = now
    }

    fun isUnlocked(userKey: String): Boolean = synchronized(unlockedUserKeys) { userKey in unlockedUserKeys }

    /** The app locked again (it went to the background): every user must unlock again. */
    fun relock() {
        synchronized(unlockedUserKeys) { unlockedUserKeys.clear() }
    }

    /** A prompt is open, or one just succeeded: leaving and returning to the app is the prompt, not the user. */
    fun isWithinPromptGrace(now: Long = System.currentTimeMillis()): Boolean =
        (isPromptShowing && now - promptShownAt < PROMPT_MAX_MS) || now - lastVerifiedAt < GRACE_MS

    /**
     * Whether a new app screen (a cold start, or the screen Android rebuilt after reclaiming it in
     * the background) must open locked, honouring the auto-lock timeout. Before this the screen
     * always opened locked, so the app locked at once whatever timeout was chosen whenever Android
     * recreated it.
     *
     * [backgroundAt] is when the user last left the app (0 when they haven't since returning).
     */
    fun shouldLockOnLaunch(userKey: String, timeoutSeconds: Int, backgroundAt: Long, now: Long = System.currentTimeMillis()): Boolean {
        val leftApp = backgroundAt > 0L && backgroundAt <= now
        val timedOut = !leftApp || timeoutSeconds <= 0 || now - backgroundAt >= timeoutSeconds * 1000L
        return if (isUnlocked(userKey)) {
            // Same process, screen rebuilt: lock only if the user was away long enough
            leftApp && timedOut
        } else {
            // Fresh process: lock unless the user left only moments ago, within the timeout
            timedOut
        }
    }

    /** The lock must be shown when it is on for a signed-in user who has not unlocked yet. */
    fun mustLock(lockEnabled: Boolean, userSignedIn: Boolean, userKey: String): Boolean =
        lockEnabled && userSignedIn && !isUnlocked(userKey)

    internal fun resetForTest() {
        relock()
        lastVerifiedAt = 0L
        promptShownAt = 0L
        isPromptShowing = false
    }
}
