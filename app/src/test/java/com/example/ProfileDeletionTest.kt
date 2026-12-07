package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.AccountType
import com.example.features.auth.AuthViewModel
import com.example.features.auth.ProfileDeletionPolicy
import com.example.features.auth.ProfileDeletionPolicy.Target
import com.example.utils.AppPreferences
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileDeletionTest {

    private lateinit var app: Application
    private lateinit var tokenManager: SecureTokenManager
    private lateinit var prefs: AppPreferences

    private val alice = "alice@gmail.com"
    private val bob = "bob@gmail.com"

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        tokenManager = SecureTokenManager(app)
        tokenManager.clearCredentials()
        prefs = AppPreferences(app)
        prefs.clearAll()
        AppDatabase.closeAllDatabases()
        AppDatabase.setActiveUserKey("guest")
        // Every profile starts with data on disk
        listOf("guest", alice, bob).forEach { seed(it) }
    }

    @After
    fun tearDown() {
        tokenManager.clearCredentials()
        prefs.clearAll()
        AppDatabase.closeAllDatabases()
        listOf("guest", alice, bob).forEach { app.deleteDatabase(AppDatabase.getDatabaseFileName(app, it)) }
    }

    private fun seed(key: String) = runBlocking {
        AppDatabase.getDatabaseForUser(app, key).accountDao().insertAccount(
            AccountEntity(
                accountName = "Savings $key", bankName = "Bank", accountNumberMasked = "XX01",
                accountType = AccountType.BANK, openingBalance = 10.0, currentBalance = 10.0, isDefault = true
            )
        )
    }

    /** A device-only Google session, as a sign-in leaves it. */
    private fun signIn(email: String) {
        tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN, email = email)
        tokenManager.saveUserSession(
            userId = 1L, googleSub = "sub_$email", email = email, name = "Test", profilePicture = "",
            emailVerified = true, sessionToken = SecureTokenManager.generateSessionToken(email),
            accessToken = SecureTokenManager.LOCAL_ONLY_TOKEN, refreshToken = SecureTokenManager.LOCAL_ONLY_TOKEN
        )
        AppDatabase.setActiveUserKey(email)
        prefs.isOfflineMode = false
        prefs.isLoggedOut = false
        prefs.setLoggedOutForUser(email, false)
    }

    private fun exists(key: String) = app.getDatabasePath(AppDatabase.getDatabaseFileName(app, key)).exists()

    private fun idle(times: Int = 50) = repeat(times) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
    }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        fail("condition not met within $timeoutMs ms")
    }

    // --- Which profile is open -------------------------------------------------------------------------------

    @Test
    fun aSignedInAccountIsTheProfileOnlyWhenItsDatabaseIsOpen() {
        val key = AppDatabase.sanitizeUserKey(alice)
        assertEquals(Target.Account(alice), ProfileDeletionPolicy.activeProfile(alice, alice, false, key))
        assertEquals(Target.Account(alice), ProfileDeletionPolicy.activeProfile(" Alice@Gmail.com ", null, false, key))
        // Another account's database is open, or the screens show someone else
        assertNull(ProfileDeletionPolicy.activeProfile(alice, alice, false, AppDatabase.sanitizeUserKey(bob)))
        assertNull(ProfileDeletionPolicy.activeProfile(alice, alice, false, "guest"))
        assertNull(ProfileDeletionPolicy.activeProfile(alice, bob, false, key))
    }

    @Test
    fun theOfflineUserIsTheProfileOnlyWhenItIsExplicitlyOpen() {
        assertEquals(Target.OfflineUser, ProfileDeletionPolicy.activeProfile(null, null, true, "guest"))
        assertEquals(Target.OfflineUser, ProfileDeletionPolicy.activeProfile("", "", true, "guest"))
        // A blank identity is not the Offline User unless offline mode is on and its database is open
        assertNull(ProfileDeletionPolicy.activeProfile(null, null, false, "guest"))
        assertNull(ProfileDeletionPolicy.activeProfile("", "", true, AppDatabase.sanitizeUserKey(alice)))
        // The session is gone but the screens still show an account: not certain
        assertNull(ProfileDeletionPolicy.activeProfile(null, alice, true, "guest"))
    }

    @Test
    fun deletionIsRefusedUnlessTheConfirmedProfileIsStillOpen() {
        assertNull(ProfileDeletionPolicy.refusal(Target.Account(alice), Target.Account(alice)))
        assertNull(ProfileDeletionPolicy.refusal(Target.OfflineUser, Target.OfflineUser))
        assertNotNull(ProfileDeletionPolicy.refusal(null, Target.OfflineUser))
        assertNotNull(ProfileDeletionPolicy.refusal(Target.OfflineUser, null))
        assertNotNull(ProfileDeletionPolicy.refusal(Target.OfflineUser, Target.Account(alice)))
        assertNotNull(ProfileDeletionPolicy.refusal(Target.Account(alice), Target.Account(bob)))
    }

    @Test
    fun deletingFilesRemovesOnlyThatProfilesDatabase() {
        assertTrue(ProfileDeletionPolicy.deleteDatabaseFiles(app, Target.Account(alice)))
        assertFalse(exists(alice))
        assertTrue(exists("guest"))
        assertTrue(exists(bob))
    }

    // --- The whole delete-account flow -----------------------------------------------------------------------

    @Test
    fun aBlankIdentityDeletesNothing() {
        // Signed out, not in offline mode: the old code fell back to finance_db_guest.db here
        val vm = AuthViewModel(app)
        assertNull(vm.profileForDeletion())

        var refused: String? = null
        vm.deleteAccount(vm.profileForDeletion(), onRefused = { refused = it })
        waitUntil { refused != null }
        idle()

        assertTrue(exists("guest"))
        assertTrue(exists(alice))
        assertTrue(exists(bob))
        val guestAccounts = runBlocking { AppDatabase.getDatabaseForUser(app, "guest").accountDao().getAllAccountsList() }
        assertEquals("the Offline User's data is untouched", 1, guestAccounts.size)
    }

    @Test
    fun aSignedInUserDeletesOnlyTheirOwnDatabase() {
        signIn(alice)
        val vm = AuthViewModel(app)
        idle()
        val target = vm.profileForDeletion()
        assertEquals(Target.Account(alice), target)

        var done = false
        vm.deleteAccount(target, onRefused = { fail("refused: $it") }, onComplete = { done = true })
        waitUntil { done }

        assertFalse(exists(alice))
        assertTrue(exists("guest"))
        assertTrue(exists(bob))
    }

    @Test
    fun theOfflineUserDeletesOnlyTheOfflineDatabase() {
        AppDatabase.setActiveUserKey("guest")
        prefs.isOfflineMode = true
        prefs.isOnboardingCompleted = true
        val vm = AuthViewModel(app)
        idle()
        val target = vm.profileForDeletion()
        assertEquals(Target.OfflineUser, target)

        var done = false
        vm.deleteAccount(target, onRefused = { fail("refused: $it") }, onComplete = { done = true })
        waitUntil { done }

        assertFalse(exists("guest"))
        assertTrue(exists(alice))
        assertTrue(exists(bob))
    }

    @Test
    fun aProfileThatChangedAfterConfirmingIsNotDeleted() {
        AppDatabase.setActiveUserKey("guest")
        prefs.isOfflineMode = true
        prefs.isOnboardingCompleted = true
        val vm = AuthViewModel(app)
        idle()
        val confirmed = vm.profileForDeletion()
        assertEquals(Target.OfflineUser, confirmed)

        // Before the user taps Delete, the app switches to Bob
        signIn(bob)

        var refused: String? = null
        vm.deleteAccount(confirmed, onRefused = { refused = it })
        waitUntil { refused != null }
        assertEquals(ProfileDeletionPolicy.PROFILE_CHANGED, refused)
        idle()
        assertTrue(exists("guest"))
        assertTrue(exists(bob))
        assertTrue(exists(alice))
    }
}
