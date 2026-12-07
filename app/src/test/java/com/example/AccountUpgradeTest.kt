package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.AccountType
import com.example.data.remote.ApiClient
import com.example.features.auth.AccountUpgradePolicy
import com.example.features.auth.AuthViewModel
import com.example.features.auth.GoogleClaims
import com.example.features.auth.GoogleIdTokenResult
import com.example.utils.AppPreferences
import com.example.utils.SecureTokenManager
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountUpgradeTest {

    private lateinit var app: Application
    private lateinit var tokenManager: SecureTokenManager
    private lateinit var prefs: AppPreferences
    private lateinit var server: HttpServer

    @Volatile private var googleStatus = 200
    private val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val alice = "alice@gmail.com"

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        tokenManager = SecureTokenManager(app)
        tokenManager.clearCredentials()
        prefs = AppPreferences(app)
        prefs.clearAll()
        AppDatabase.closeAllDatabases()
        AppDatabase.setActiveUserKey("guest")

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val (status, body) = if (path == "/api/auth/google") {
                bodies.add(ex.requestBody.readBytes().decodeToString())
                googleStatus to if (googleStatus == 200)
                    """{"isNewUser":true,"user":{"id":7,"googleSub":"sub-alice","email":"$alice","name":"Alice"},"accessToken":"acc_server","refreshToken":"ref_server","expiresIn":900}"""
                else """{"error":"INVALID_GOOGLE_TOKEN"}"""
            } else 401 to """{"error":"UNAUTHORIZED"}"""
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        ApiClient.setCustomBaseUrl(app, "http://127.0.0.1:${server.address.port}/")
    }

    @After
    fun tearDown() {
        server.stop(0)
        ApiClient.setCustomBaseUrl(app, null)
        tokenManager.clearCredentials()
        prefs.clearAll()
        AppDatabase.closeAllDatabases()
        app.deleteDatabase(AppDatabase.getDatabaseFileName(app, alice))
    }

    /** A Google profile signed in before server sign-in existed: a device-only session with local data. */
    private fun oldDeviceOnlySignIn(email: String) {
        tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN, email = email)
        tokenManager.saveUserSession(
            userId = 1L, googleSub = "google_old", email = email, name = "Alice", profilePicture = "",
            emailVerified = true, sessionToken = SecureTokenManager.generateSessionToken(email),
            accessToken = SecureTokenManager.LOCAL_ONLY_TOKEN, refreshToken = SecureTokenManager.LOCAL_ONLY_TOKEN
        )
        AppDatabase.setActiveUserKey(email)
        prefs.isOfflineMode = false
        prefs.isLoggedOut = false
        prefs.setLoggedOutForUser(email, false)
        runBlocking {
            AppDatabase.getDatabaseForUser(app, email).accountDao().insertAccount(
                AccountEntity(accountName = "Savings", bankName = "Bank", accountNumberMasked = "XX01",
                    accountType = AccountType.BANK, openingBalance = 10.0, currentBalance = 10.0, isDefault = true)
            )
        }
    }

    private fun googleAnswer(email: String) = GoogleIdTokenResult.Success(
        idToken = "header.payload.signature", nonce = "nonce123",
        claims = GoogleClaims(sub = "", email = email, name = "Alice", picture = "")
    )

    private fun newViewModel(): AuthViewModel {
        val vm = AuthViewModel(app)
        repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        return vm
    }

    private fun accountCount(email: String) =
        runBlocking { AppDatabase.getDatabaseForUser(app, email).accountDao().getAllAccountsList().size }

    // --- When it is offered --------------------------------------------------------------------------------

    @Test
    fun offeredOnlyToADeviceOnlyGoogleProfileOnline() {
        fun offer(email: String? = alice, offline: Boolean = false, server: Boolean = false, id: Boolean = true,
                  online: Boolean = true, offered: Boolean = false) =
            AccountUpgradePolicy.shouldOffer(email, offline, server, id, online, offered)

        assertTrue(offer())
        assertFalse("never the Offline User", offer(email = null))
        assertFalse("never the Offline User", offer(email = "guest"))
        assertFalse("never in offline mode", offer(offline = true))
        assertFalse("not when a server session exists", offer(server = true))
        assertFalse("not when this build cannot verify Google", offer(id = false))
        assertFalse("not offline", offer(online = false))
        assertFalse("only once", offer(offered = true))
    }

    @Test
    fun onlyTheSameGoogleAccountCounts() {
        assertTrue(AccountUpgradePolicy.isSameAccount(alice, " Alice@Gmail.com "))
        assertFalse(AccountUpgradePolicy.isSameAccount(alice, "bob@gmail.com"))
        assertFalse(AccountUpgradePolicy.isSameAccount("", ""))
    }

    // --- What it does ------------------------------------------------------------------------------------

    @Test
    fun confirmingTheSameAccountMovesTheProfileToAServerSessionAndKeepsItsData() {
        oldDeviceOnlySignIn(alice)
        val vm = newViewModel()

        assertTrue(runBlocking { vm.completeAccountUpgrade(googleAnswer(alice)) })

        assertEquals(1, bodies.size)
        assertTrue("the server is told this is an upgrade", bodies[0].contains("\"reason\":\"account_upgrade\""))
        assertTrue(SecureTokenManager.isServerToken(tokenManager.getAccessToken()))
        assertTrue(SecureTokenManager.isServerToken(tokenManager.getRefreshToken()))
        assertEquals(alice, tokenManager.getUserEmail())
        assertEquals(AppDatabase.sanitizeUserKey(alice), AppDatabase.getActiveUserKey())
        assertEquals("local data untouched", 1, accountCount(alice))
        assertEquals(AccountUpgradePolicy.DONE_NOTICE, vm.notice.value)
        assertTrue(prefs.isAccountUpgradePrompted(alice))
        assertFalse("never offered again", vm.shouldOfferAccountUpgrade())
    }

    @Test
    fun aDifferentGoogleAccountIsNeverLinked() {
        oldDeviceOnlySignIn(alice)
        val vm = newViewModel()

        assertFalse(runBlocking { vm.completeAccountUpgrade(googleAnswer("bob@gmail.com")) })

        assertTrue("nothing is sent to the server", bodies.isEmpty())
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
        assertEquals(alice, tokenManager.getUserEmail())
        assertEquals(AccountUpgradePolicy.WRONG_ACCOUNT_NOTICE, vm.notice.value)
        assertTrue(prefs.isAccountUpgradePrompted(alice))
    }

    @Test
    fun cancellingKeepsTheSessionAndIsNotAskedAgain() {
        oldDeviceOnlySignIn(alice)
        val vm = newViewModel()

        assertFalse(runBlocking { vm.completeAccountUpgrade(GoogleIdTokenResult.Cancelled) })

        assertTrue(bodies.isEmpty())
        assertEquals(alice, tokenManager.getUserEmail())
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
        assertEquals(1, accountCount(alice))
        assertTrue(prefs.isAccountUpgradePrompted(alice))
        assertFalse(vm.shouldOfferAccountUpgrade())
    }

    @Test
    fun aServerRefusalKeepsTheDeviceOnlySession() {
        oldDeviceOnlySignIn(alice)
        googleStatus = 401
        val vm = newViewModel()

        assertFalse(runBlocking { vm.completeAccountUpgrade(googleAnswer(alice)) })

        assertEquals(1, bodies.size)
        assertEquals(alice, tokenManager.getUserEmail())
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
        assertEquals(1, accountCount(alice))
    }
}
