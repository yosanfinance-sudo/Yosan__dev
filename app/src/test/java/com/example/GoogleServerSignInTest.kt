package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.ApiClient
import com.example.features.auth.AuthState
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Google sign-in against a local fake backend: server session, refusals, offline fallback,
 * returning users, duplicate taps, session restore, logout and account isolation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleServerSignInTest {

    private lateinit var app: Application
    private lateinit var tokenManager: SecureTokenManager
    private lateinit var prefs: AppPreferences
    private lateinit var server: HttpServer

    // What the fake backend answers, and what it received
    @Volatile private var googleStatus = 200
    @Volatile private var googleBody = ""
    @Volatile private var refreshStatus = 200
    @Volatile private var googleDelayMs = 0L
    private val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val googleCalls = AtomicInteger(0)
    private val refreshCalls = AtomicInteger(0)
    private var refreshGate: CountDownLatch? = null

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
            paths.add(path)
            val (status, body) = when (path) {
                "/api/auth/google" -> {
                    googleCalls.incrementAndGet()
                    if (googleDelayMs > 0) Thread.sleep(googleDelayMs)
                    googleStatus to googleBody
                }
                "/api/auth/refresh" -> {
                    val n = refreshCalls.incrementAndGet()
                    refreshGate?.await(5, TimeUnit.SECONDS)
                    refreshStatus to """{"accessToken":"acc_rotated_$n","refreshToken":"ref_rotated_$n","expiresIn":900}"""
                }
                "/api/auth/logout" -> 200 to """{"success":true}"""
                else -> 401 to """{"error":"UNAUTHORIZED"}"""
            }
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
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
    }

    private fun authBody(email: String, sub: String, isNew: Boolean = true) =
        """{"isNewUser":$isNew,"user":{"id":7,"googleSub":"$sub","email":"$email","name":"Test User"},"accessToken":"acc_$sub","refreshToken":"ref_$sub","expiresIn":900}"""

    private fun idToken(email: String) = GoogleIdTokenResult.Success(
        idToken = "header.payload.signature",
        nonce = "nonce123",
        claims = GoogleClaims(sub = "", email = email, name = "Test User", picture = "")
    )

    /** Runs the main looper until [condition] holds (ViewModel work hops between Main and IO). */
    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("condition not met in time", condition())
    }

    private fun newViewModel(): AuthViewModel {
        val vm = AuthViewModel(app)
        waitUntil { vm.authState.value !is AuthState.Loading }
        return vm
    }

    private fun signIn(vm: AuthViewModel, email: String) {
        vm.signInWithGoogleIdToken(idToken(email))
        waitUntil { !vm.isLoading.value && (vm.authState.value is AuthState.Authenticated || vm.errorMessage.value != null) }
    }

    @Test
    fun verifiedSignInStoresTheServerSessionKeyedByGoogleSub() {
        googleBody = authBody("alice@gmail.com", "sub-alice")
        val vm = newViewModel()
        signIn(vm, "alice@gmail.com")

        assertEquals(AuthState.Authenticated(isNewUser = true), vm.authState.value)
        assertEquals("acc_sub-alice", tokenManager.getAccessToken())
        assertEquals("ref_sub-alice", tokenManager.getRefreshToken())
        assertEquals("sub-alice", tokenManager.getGoogleSub())
        assertTrue("server session has an expiry", tokenManager.getExpiresAt() > System.currentTimeMillis())
        assertEquals(1, googleCalls.get())
    }

    @Test
    fun aConflictingAccountDoesNotSignIn() {
        googleStatus = 409
        googleBody = """{"error":"EMAIL_LINKED_TO_ANOTHER_ACCOUNT"}"""
        val vm = newViewModel()
        signIn(vm, "mallory@gmail.com")

        assertFalse(vm.authState.value is AuthState.Authenticated)
        assertTrue(vm.errorMessage.value!!.contains("different Google account"))
        assertNull(tokenManager.getAccessToken())
        assertFalse(vm.isLoading.value)
    }

    @Test
    fun aServerThatCannotVerifyTheTokenGivesADeviceOnlySession() {
        googleStatus = 401
        googleBody = """{"error":"INVALID_GOOGLE_TOKEN"}"""
        val vm = newViewModel()
        signIn(vm, "old.server@gmail.com")
        assertTrue(vm.authState.value is AuthState.Authenticated)
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
    }

    @Test
    fun offlineOpensTheAccountAsALocalOnlySession() {
        server.stop(0) // nothing listening any more
        val vm = newViewModel()
        signIn(vm, "offline.user@gmail.com")

        assertTrue(vm.authState.value is AuthState.Authenticated)
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
        assertFalse(SecureTokenManager.isServerToken(tokenManager.getAccessToken()))
        assertEquals("offline.user@gmail.com", tokenManager.getUserEmail())
        assertFalse(vm.isLoading.value)
    }

    @Test
    fun aServerErrorAlsoFallsBackToLocal() {
        googleStatus = 503
        googleBody = """{"error":"GOOGLE_NOT_CONFIGURED"}"""
        val vm = newViewModel()
        signIn(vm, "fallback@gmail.com")
        assertTrue(vm.authState.value is AuthState.Authenticated)
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
    }

    @Test
    fun aReturningCashOnlyUserSkipsOnboarding() {
        prefs.setOnboardingCompletedForUser("cash.only@gmail.com", true)
        googleBody = authBody("cash.only@gmail.com", "sub-cash", isNew = false)
        val vm = newViewModel()
        signIn(vm, "cash.only@gmail.com")
        assertEquals(AuthState.Authenticated(isNewUser = false), vm.authState.value)
    }

    @Test
    fun aBrandNewUserIsSentToOnboarding() {
        googleBody = authBody("brand.new@gmail.com", "sub-new")
        val vm = newViewModel()
        signIn(vm, "brand.new@gmail.com")
        assertEquals(AuthState.Authenticated(isNewUser = true), vm.authState.value)
    }

    @Test
    fun duplicateCallbacksSendOneSignIn() {
        googleBody = authBody("twice@gmail.com", "sub-twice")
        googleDelayMs = 300
        val vm = newViewModel()
        vm.signInWithGoogleIdToken(idToken("twice@gmail.com"))
        vm.signInWithGoogleIdToken(idToken("twice@gmail.com"))
        vm.signInWithGoogleIdToken(idToken("twice@gmail.com"))
        waitUntil { vm.authState.value is AuthState.Authenticated && !vm.isLoading.value }
        assertEquals(1, googleCalls.get())
    }

    @Test
    fun logoutRevokesOnTheServerOnlyForAServerSession() {
        googleBody = authBody("server.user@gmail.com", "sub-server")
        val vm = newViewModel()
        signIn(vm, "server.user@gmail.com")
        vm.logout()
        waitUntil { vm.authState.value is AuthState.Unauthenticated }
        assertTrue(paths.contains("/api/auth/logout"))

        paths.clear()
        server.stop(0)
        val vm2 = newViewModel()
        signIn(vm2, "local.user@gmail.com")
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> paths.add(ex.requestURI.path); ex.sendResponseHeaders(200, -1) }
            start()
        }
        ApiClient.setCustomBaseUrl(app, "http://127.0.0.1:${server.address.port}/")
        vm2.logout()
        waitUntil { vm2.authState.value is AuthState.Unauthenticated }
        assertFalse("the local-only token is never sent", paths.contains("/api/auth/logout"))
    }

    @Test
    fun aRefusedRefreshKeepsLocalDataInsteadOfSigningOut() {
        googleBody = authBody("restore@gmail.com", "sub-restore")
        signIn(newViewModel(), "restore@gmail.com")
        // Expire the access token and let the server refuse the refresh
        tokenManager.saveTokens("acc_sub-restore", "ref_sub-restore", expiresInSeconds = 1)
        Thread.sleep(10)
        refreshStatus = 401

        val restored = newViewModel()
        waitUntil { refreshCalls.get() == 1 && tokenManager.getAccessToken() == SecureTokenManager.LOCAL_ONLY_TOKEN }
        waitUntil { restored.notice.value != null }
        assertTrue(restored.authState.value is AuthState.Authenticated)
        assertEquals(SecureTokenManager.LOCAL_ONLY_TOKEN, tokenManager.getAccessToken())
        assertEquals("restore@gmail.com", tokenManager.getUserEmail())
        assertEquals(1, refreshCalls.get())
    }

    @Test
    fun anUnreachableServerDuringRestoreKeepsTheServerSession() {
        googleBody = authBody("keep@gmail.com", "sub-keep")
        signIn(newViewModel(), "keep@gmail.com")
        tokenManager.saveTokens("acc_sub-keep", "ref_sub-keep", expiresInSeconds = 1)
        server.stop(0)

        val restored = newViewModel()
        // Give the restore time to try the (unreachable) server
        val until = System.currentTimeMillis() + 1_500
        waitUntil { System.currentTimeMillis() > until }
        assertTrue(restored.authState.value is AuthState.Authenticated)
        assertEquals("ref_sub-keep", tokenManager.getRefreshToken())
    }

    @Test
    fun concurrentRefreshesUseTheRefreshTokenOnce() {
        tokenManager.saveTokens("acc_old", "ref_old", expiresInSeconds = 900, email = "racer@gmail.com")
        refreshGate = CountDownLatch(1)
        val results = Collections.synchronizedList(mutableListOf<ApiClient.RefreshOutcome>())
        val threads = (1..4).map {
            Thread { results.add(ApiClient.refreshSession(app, "ref_old")) }.apply { start() }
        }
        Thread.sleep(200)
        refreshGate!!.countDown()
        threads.forEach { it.join(10_000) }

        assertEquals("the single-use token is sent once", 1, refreshCalls.get())
        assertEquals(4, results.size)
        assertTrue(results.all { it == ApiClient.RefreshOutcome.Refreshed("acc_rotated_1") })
        assertEquals("ref_rotated_1", tokenManager.getRefreshToken())
    }

    @Test
    fun noServerSessionMeansNoRefreshRequest() {
        tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN, email = "local@gmail.com")
        assertEquals(ApiClient.RefreshOutcome.NoSession, ApiClient.refreshSession(app))
        assertEquals(0, refreshCalls.get())
    }

    @Test
    fun switchingAccountsKeepsEachProfileInItsOwnDatabase() = runBlocking {
        googleBody = authBody("first@gmail.com", "sub-first")
        val vm = newViewModel()
        signIn(vm, "first@gmail.com")

        googleBody = authBody("second@gmail.com", "sub-second")
        vm.signInWithGoogleIdToken(idToken("second@gmail.com"))
        waitUntil { !vm.isLoading.value && tokenManager.getUserEmail() == "second@gmail.com" && vm.user.value?.email == "second@gmail.com" }

        val first = AppDatabase.getDatabaseForUser(app, "first@gmail.com").userProfileDao().getUserProfileOnce()
        val second = AppDatabase.getDatabaseForUser(app, "second@gmail.com").userProfileDao().getUserProfileOnce()
        assertEquals("first@gmail.com", first?.email)
        assertEquals("second@gmail.com", second?.email)
        assertEquals("sub-second", second?.googleSub)
        assertEquals(AppDatabase.sanitizeUserKey("second@gmail.com"), AppDatabase.getActiveUserKey())
        // The first account's server session is kept for switching back
        assertEquals("acc_sub-first", tokenManager.getUserSession("first@gmail.com")?.accessToken)
    }
}
