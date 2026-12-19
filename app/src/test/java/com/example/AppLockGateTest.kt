package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.features.auth.AppLockSession
import com.example.utils.AppPreferences
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppLockGateTest {

    private val PREFS_FILE = "yosan_app_preferences"

    @Before
    fun reset() {
        AppLockSession.resetForTest()
    }

    @Test
    fun signedInUserWithLockMustUnlockFirst() {
        assertTrue(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "a_at_x_com"))
        AppLockSession.markUnlocked("a_at_x_com")
        assertFalse(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "a_at_x_com"))
    }

    @Test
    fun switchingToAnotherUserAsksAgain() {
        AppLockSession.markUnlocked("a_at_x_com")
        assertTrue(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "b_at_x_com"))
    }

    @Test
    fun noLockWhenOffOrSignedOut() {
        assertFalse(AppLockSession.mustLock(lockEnabled = false, userSignedIn = true, userKey = "a_at_x_com"))
        assertFalse(AppLockSession.mustLock(lockEnabled = true, userSignedIn = false, userKey = "a_at_x_com"))
    }

    @Test
    fun externalIntentImmunityIsShortLivedAndClearable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        assertFalse(prefs.isExternalIntentActive)
        prefs.isExternalIntentActive = true
        assertTrue(prefs.isExternalIntentActive)
        prefs.isExternalIntentActive = false
        assertFalse(prefs.isExternalIntentActive)

        // A picker opened long ago and never finished must not keep skipping the lock
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).edit()
            .putLong("external_intent_started_at", System.currentTimeMillis() - AppPreferences.EXTERNAL_INTENT_GRACE_MS - 1)
            .commit()
        assertFalse(prefs.isExternalIntentActive)
    }

    @Test
    fun switchPromptKeepsTheCurrentUserUnlockedUntilTheSwitchFinishes() {
        // Regression: the switch prompt marked only the target, so the user still on screen
        // was asked for the fingerprint a second time before the switch finished
        AppLockSession.markUnlocked("a_at_x_com")
        AppLockSession.markUnlocked("b_at_x_com")
        assertFalse(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "a_at_x_com"))
        assertFalse(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "b_at_x_com"))
    }

    @Test
    fun lockingAgainForgetsEveryUnlockedUser() {
        AppLockSession.markUnlocked("a_at_x_com")
        AppLockSession.markUnlocked("b_at_x_com")
        AppLockSession.relock()
        assertTrue(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "a_at_x_com"))
        assertTrue(AppLockSession.mustLock(lockEnabled = true, userSignedIn = true, userKey = "b_at_x_com"))
    }

    @Test
    fun aFingerprintPromptDoesNotCountAsLeavingTheApp() {
        assertFalse(AppLockSession.isWithinPromptGrace(now = 1_000_000L))
        AppLockSession.isPromptShowing = true
        assertTrue(AppLockSession.isWithinPromptGrace())
        AppLockSession.isPromptShowing = false
        AppLockSession.markUnlocked("a_at_x_com", now = 1_000_000L)
        assertTrue(AppLockSession.isWithinPromptGrace(now = 1_000_000L + AppLockSession.GRACE_MS - 1))
        assertFalse(AppLockSession.isWithinPromptGrace(now = 1_000_000L + AppLockSession.GRACE_MS + 1))
    }

    @Test
    fun rebuiltOrRestartedAppHonoursTheTimeout() {
        AppLockSession.resetForTest()
        val now = 1_000_000_000L
        // Fresh process
        assertTrue(AppLockSession.shouldLockOnLaunch("u", 300, backgroundAt = 0L, now = now))
        assertFalse(AppLockSession.shouldLockOnLaunch("u", 300, backgroundAt = now - 10_000, now = now))
        assertTrue(AppLockSession.shouldLockOnLaunch("u", 300, backgroundAt = now - 360_000, now = now))
        assertTrue(AppLockSession.shouldLockOnLaunch("u", 0, backgroundAt = now - 1_000, now = now))
        // Same process, screen rebuilt by Android
        AppLockSession.markUnlocked("u", now)
        assertFalse(AppLockSession.shouldLockOnLaunch("u", 300, backgroundAt = 0L, now = now))
        assertFalse(AppLockSession.shouldLockOnLaunch("u", 30, backgroundAt = now - 10_000, now = now))
        assertTrue(AppLockSession.shouldLockOnLaunch("u", 30, backgroundAt = now - 40_000, now = now))
        assertTrue(AppLockSession.shouldLockOnLaunch("u", 0, backgroundAt = now - 1, now = now))
    }
}
