package com.example.features.auth

import android.content.Intent

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppDatabase
import com.example.data.local.entity.UserProfileEntity
import com.example.data.remote.*
import com.example.features.drive.DriveOperationResult
import com.example.features.drive.GoogleDriveService
import com.example.features.drive.GoogleDriveAuthManager
import com.example.features.drive.DriveAuthTokenResult
import com.example.features.sync.StorageMode
import com.example.features.sync.SyncManager
import com.example.features.sync.SyncStatusInfo
import com.example.utils.BackupPinStore
import com.example.utils.BackupService
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed class AuthState {
    object Loading : AuthState()
    data class Authenticated(val isNewUser: Boolean = false) : AuthState()
    object Unauthenticated : AuthState()
}

class AuthViewModel(application: Application) : AndroidViewModel(application) {

    private val TAG = "AuthViewModel"
    private val tokenManager = SecureTokenManager(application)
    private val database: AppDatabase
        get() = AppDatabase.getActiveDatabase(getApplication(), viewModelScope)
    private val authRepository: com.example.features.auth.data.AuthRepository
        get() = com.example.features.auth.data.AuthRepository(database)
    private val driveService = GoogleDriveService(application, tokenManager)

    init {
        // Before anything opens the active database: on a cold start the key is still "guest", and a
        // SyncManager created then would back up and merge the guest data instead of the user's
        startupUserKey()?.let { AppDatabase.setActiveUserKey(it) }
    }

    private class BoundSync(val database: AppDatabase, val manager: SyncManager)
    private val boundSync = MutableStateFlow(newBoundSync())

    private fun newBoundSync(): BoundSync = database.let { BoundSync(it, SyncManager(getApplication(), it, tokenManager)) }

    /** Backs up and merges the database that is open now; rebuilt whenever another user's database opens. */
    val syncManager: SyncManager
        get() {
            if (boundSync.value.database !== database) boundSync.value = newBoundSync()
            return boundSync.value.manager
        }

    /** The signed-in user stored on this phone, or null when nobody is signed in. */
    private fun startupUserKey(): String? {
        val email = tokenManager.getUserEmail()?.takeIf { it.isNotBlank() } ?: return null
        val hasIdentity = !tokenManager.getGoogleSub().isNullOrBlank() || tokenManager.isEmailVerified()
        val signedIn = hasIdentity && !tokenManager.getAccessToken().isNullOrBlank() &&
            !com.example.utils.AppPreferences(getApplication<Application>()).isLoggedOutForUser(email)
        return email.takeIf { signedIn }
    }

    private fun resolveInitialAuthState(): AuthState {
        val app = getApplication<Application>()
        val prefs = com.example.utils.AppPreferences(app)
        val userEmail = tokenManager.getUserEmail()
        val isExplicitlyLoggedOut = if (!userEmail.isNullOrBlank()) {
            prefs.isLoggedOutForUser(userEmail)
        } else {
            prefs.isLoggedOut
        }
        if (isExplicitlyLoggedOut) return AuthState.Unauthenticated

        val storedAccessToken = tokenManager.getAccessToken()
        val googleSub = tokenManager.getGoogleSub()
        val isOtpSession = tokenManager.isEmailVerified() && !userEmail.isNullOrBlank()
        if (!storedAccessToken.isNullOrBlank() && !userEmail.isNullOrBlank() && (!googleSub.isNullOrBlank() || isOtpSession)) {
            val cleanEmail = userEmail.trim().lowercase()
            val isDone = prefs.isOnboardingCompletedForUser(cleanEmail) || prefs.isOnboardingCompleted
            return AuthState.Authenticated(isNewUser = !isDone)
        }

        if (prefs.isOfflineMode && prefs.isOnboardingCompleted) {
            return AuthState.Authenticated(isNewUser = false)
        }

        return AuthState.Unauthenticated
    }

    private fun resolveInitialUser(): UserDto? {
        val userEmail = tokenManager.getUserEmail() ?: return null
        val userName = tokenManager.getUserName() ?: ""
        val userPic = tokenManager.getProfilePic() ?: ""
        return UserDto(
            id = 1L,
            googleSub = "",
            email = userEmail,
            name = userName.ifBlank { "User" },
            profilePictureUrl = userPic,
            emailVerified = tokenManager.isEmailVerified()
        )
    }

    private val _authState = MutableStateFlow<AuthState>(resolveInitialAuthState())
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _user = MutableStateFlow<UserDto?>(resolveInitialUser())
    val user: StateFlow<UserDto?> = _user.asStateFlow()

    private val _isNewUser = MutableStateFlow(false)
    val isNewUser: StateFlow<Boolean> = _isNewUser.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Non-error information for the user, e.g. that a sign-in is local to this device
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    // One Google sign-in at a time: repeated taps or duplicate picker callbacks are ignored
    private val googleSignInFlight = GoogleSignInPolicy.SingleFlight()

    private val _driveStatus = MutableStateFlow<DriveStatusResponse?>(null)
    val driveStatus: StateFlow<DriveStatusResponse?> = _driveStatus.asStateFlow()

    private val _otpCooldown = MutableStateFlow(0)
    val otpCooldown: StateFlow<Int> = _otpCooldown.asStateFlow()

    private val _isOtpSending = MutableStateFlow(false)
    val isOtpSending: StateFlow<Boolean> = _isOtpSending.asStateFlow()

    private val _isOtpVerifying = MutableStateFlow(false)
    val isOtpVerifying: StateFlow<Boolean> = _isOtpVerifying.asStateFlow()

    private val _isEmailVerified = MutableStateFlow(false)
    val isEmailVerified: StateFlow<Boolean> = _isEmailVerified.asStateFlow()

    private val _rememberedAccounts = MutableStateFlow<List<com.example.utils.RememberedAccount>>(emptyList())
    val rememberedAccounts: StateFlow<List<com.example.utils.RememberedAccount>> = _rememberedAccounts.asStateFlow()

    fun refreshRememberedAccounts() {
        val app = getApplication<Application>()
        _rememberedAccounts.value = com.example.utils.AppPreferences(app).getRememberedAccounts()
    }

    // Follow the current SyncManager, so the screen shows the open account after a switch
    @OptIn(ExperimentalCoroutinesApi::class)
    val storageMode: StateFlow<StorageMode> = boundSync.flatMapLatest { it.manager.storageMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, syncManager.storageMode.value)
    @OptIn(ExperimentalCoroutinesApi::class)
    val syncStatus: StateFlow<SyncStatusInfo> = boundSync.flatMapLatest { it.manager.syncStatus }
        .stateIn(viewModelScope, SharingStarted.Eagerly, syncManager.syncStatus.value)

    private var cooldownJob: Job? = null

    init {
        refreshRememberedAccounts()
        checkSession()
        refreshDriveStatus()
        viewModelScope.launch {
            syncManager.loadInitialStatus()
        }
    }

    /**
     * Checks session validity using OAuth 2.0 / OpenID Connect tokens:
     * 1. If user explicitly logged out, immediately sets Unauthenticated.
     * 2. If valid session exists, verifies token expiration and refreshes if needed.
     * 3. Syncs profile and sets Authenticated state.
     * 4. If offline mode was completed without login, loads local profile.
     */
    fun checkSession(showLoading: Boolean = false) {
        viewModelScope.launch {
            if (showLoading) _isLoading.value = true
            try {
                val app = getApplication<Application>()
                val prefs = com.example.utils.AppPreferences(app)

                // 1. Check stored session credentials
                val storedAccessToken = tokenManager.getAccessToken()
                val storedRefreshToken = tokenManager.getRefreshToken()
                val userEmail = tokenManager.getUserEmail()
                val googleSub = tokenManager.getGoogleSub()

                // Explicit logout check - check per-user status if logged in, or fallback to global
                val isExplicitlyLoggedOut = if (!userEmail.isNullOrBlank()) {
                    prefs.isLoggedOutForUser(userEmail)
                } else {
                    prefs.isLoggedOut
                }

                if (isExplicitlyLoggedOut) {
                    _user.value = null
                    _authState.value = AuthState.Unauthenticated
                    return@launch
                }

                // If user is not logged in via credentials, check if offline mode was completed
                val isOtpSession = tokenManager.isEmailVerified() && !userEmail.isNullOrBlank()
                if (storedAccessToken.isNullOrBlank() || userEmail.isNullOrBlank() || (googleSub.isNullOrBlank() && !isOtpSession)) {
                    AppDatabase.setActiveUserKey("guest")
                    if (prefs.isOfflineMode && prefs.isOnboardingCompleted) {
                        val savedProfile = authRepository.getProfileOnce()
                        if (savedProfile != null) {
                            _user.value = buildLocalUser(savedProfile)
                            _authState.value = AuthState.Authenticated(isNewUser = false)
                            return@launch
                        }
                    }
                    _user.value = null
                    _authState.value = AuthState.Unauthenticated
                    return@launch
                }

                // 3. User is logged in: renew an expired server session. A network failure keeps the session;
                // a refused refresh ends only the server session (ApiClient switches it to local-only), so the
                // user keeps their on-device data instead of being signed out.
                if (tokenManager.isSessionExpired() && SecureTokenManager.isServerToken(storedRefreshToken)) {
                    val outcome = withContext(Dispatchers.IO) { ApiClient.refreshSession(app, storedRefreshToken) }
                    when (outcome) {
                        is ApiClient.RefreshOutcome.Refreshed -> Log.i(TAG, "Server session renewed")
                        ApiClient.RefreshOutcome.Rejected -> {
                            Log.w(TAG, "Server session ended; continuing with on-device data only")
                            _notice.value = "Your online session ended. Sign in with Google again to turn online features back on."
                        }
                        ApiClient.RefreshOutcome.Unavailable -> Log.i(TAG, "Session refresh skipped (offline)")
                        ApiClient.RefreshOutcome.NoSession -> Unit
                    }
                }

                // 4. Load authenticated user profile (from this user's own database)
                AppDatabase.setActiveUserKey(userEmail)
                val userRepo = com.example.features.auth.data.AuthRepository(AppDatabase.getDatabaseForUser(app, userEmail))
                val savedProfile = userRepo.getProfileOnce()
                val resolvedName = tokenManager.getUserName() ?: savedProfile?.name ?: prefs.lastUserName.ifBlank { "User" }
                val resolvedPic = tokenManager.getProfilePic() ?: savedProfile?.profilePictureUrl ?: prefs.lastUserProfilePic
                val isVerified = tokenManager.isEmailVerified() || (savedProfile?.emailVerified == true)
                val resolvedPref = tokenManager.getStoragePreference()

                val activeProfile = (savedProfile ?: UserProfileEntity(id = 1)).copy(
                    name = resolvedName,
                    email = userEmail,
                    googleSub = googleSub ?: (if (isOtpSession) "otp_${AppDatabase.sanitizeUserKey(userEmail)}" else ""),
                    profilePictureUrl = resolvedPic,
                    emailVerified = isVerified,
                    storagePreference = resolvedPref,
                    updatedAt = System.currentTimeMillis()
                )
                userRepo.updateProfile(activeProfile)

                syncManager.loadInitialStatus()
                _isEmailVerified.value = isVerified
                _user.value = buildLocalUser(activeProfile)
                _authState.value = AuthState.Authenticated(isNewUser = !activeProfile.isOnboardingCompleted)
            } catch (e: Exception) {
                Log.e(TAG, "checkSession error: ${e.message}", e)
                _user.value = null
                _authState.value = AuthState.Unauthenticated
            } finally {
                if (showLoading) _isLoading.value = false
            }
        }
    }

    /**
     * Signs in with a Google ID token: the server verifies it and issues a session, then this device's
     * data for that account opens. Offline or with the server unavailable, the same account opens as a
     * local-only session ([notice] says so). Duplicate calls while one is running are ignored.
     */
    fun signInWithGoogleIdToken(
        result: GoogleIdTokenResult.Success,
        onComplete: ((GoogleClaims) -> Unit)? = null
    ) {
        if (!googleSignInFlight.tryStart()) return
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            _notice.value = null
            try {
                val app = getApplication<Application>()
                val (httpCode, auth, errorCode) = authenticateWithServer(app, result)
                when (val decision = GoogleSignInPolicy.decide(httpCode, errorCode)) {
                    is GoogleSignInPolicy.ServerDecision.UseServerSession -> {
                        if (auth == null) {
                            openGoogleAccountSession(result.claims, null, onComplete)
                            _notice.value = GoogleSignInPolicy.LOCAL_ONLY_NOTICE
                        } else {
                            val claims = result.claims.copy(
                                sub = auth.user.googleSub,
                                email = auth.user.email.trim().lowercase(),
                                name = auth.user.name.trim().takeIf { it.isNotBlank() && !it.contains("@") } ?: result.claims.name,
                                picture = auth.user.profilePictureUrl?.takeIf { it.isNotBlank() } ?: result.claims.picture
                            )
                            openGoogleAccountSession(claims, auth, onComplete)
                        }
                    }
                    is GoogleSignInPolicy.ServerDecision.FallBackToLocal -> {
                        openGoogleAccountSession(result.claims, null, onComplete)
                        _notice.value = decision.notice
                    }
                    is GoogleSignInPolicy.ServerDecision.Reject -> {
                        _errorMessage.value = decision.message
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Google sign-in failed: ${e.javaClass.simpleName}")
                _errorMessage.value = "Sign-in failed. Please try again."
            } finally {
                _isLoading.value = false
                googleSignInFlight.finish()
            }
        }
    }

    /** POST /api/auth/google with a time limit. Returns (HTTP code or null when unreachable, body, server error code). */
    private suspend fun authenticateWithServer(
        app: Application,
        result: GoogleIdTokenResult.Success,
        reason: String? = null
    ): Triple<Int?, AuthResponse?, String?> = withContext(Dispatchers.IO) {
        try {
            val response = kotlinx.coroutines.withTimeoutOrNull(SERVER_SIGN_IN_TIMEOUT_MS) {
                ApiClient.getAuthApi(app).authenticateGoogle(
                    GoogleAuthRequest(idToken = result.idToken, nonce = result.nonce, device = deviceInfo(), reason = reason)
                )
            } ?: return@withContext Triple(null, null, null)
            val errorCode = if (response.isSuccessful) null else parseErrorCode(response.errorBody()?.string())
            Triple(response.code(), response.body(), errorCode)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sign-in server unreachable: ${e.javaClass.simpleName}")
            Triple(null, null, null)
        }
    }

    /**
     * Whether to offer the one-time account confirmation now: a Google profile signed in before server
     * sign-in existed, with no server session yet (see [AccountUpgradePolicy]).
     */
    fun shouldOfferAccountUpgrade(): Boolean {
        val app = getApplication<Application>()
        val prefs = com.example.utils.AppPreferences(app)
        val email = tokenManager.getUserEmail()?.trim()?.lowercase()
        return AccountUpgradePolicy.shouldOffer(
            profileEmail = email,
            isOfflineMode = prefs.isOfflineMode,
            hasServerSession = SecureTokenManager.isServerToken(tokenManager.getAccessToken()) ||
                SecureTokenManager.isServerToken(tokenManager.getRefreshToken()),
            clientIdConfigured = com.example.BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank(),
            online = isOnline(app),
            alreadyOffered = !email.isNullOrBlank() && prefs.isAccountUpgradePrompted(email)
        )
    }

    /**
     * Finishes the one-time account confirmation with Google's answer [result]. The step counts as offered
     * whatever happens, so it never nags. It never signs out, switches profile or touches local data; on
     * success only the session tokens change. Returns true when the profile now has a server session.
     */
    suspend fun completeAccountUpgrade(result: GoogleIdTokenResult): Boolean {
        val app = getApplication<Application>()
        val prefs = com.example.utils.AppPreferences(app)
        val email = tokenManager.getUserEmail()?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        prefs.setAccountUpgradePrompted(email)
        if (result !is GoogleIdTokenResult.Success) return false
        if (!AccountUpgradePolicy.isSameAccount(email, result.claims.email)) {
            _notice.value = AccountUpgradePolicy.WRONG_ACCOUNT_NOTICE
            return false
        }
        val (httpCode, auth, _) = authenticateWithServer(app, result, AccountUpgradePolicy.REASON)
        if (httpCode == null || httpCode !in 200..299 || auth == null) return false
        // The server's account and the open profile must still be this one
        if (!AccountUpgradePolicy.isSameAccount(email, auth.user.email) ||
            !AccountUpgradePolicy.isSameAccount(email, tokenManager.getUserEmail())) return false

        val saved = tokenManager.getUserSession(email)
        val expiresIn = auth.expiresIn ?: ApiClient.DEFAULT_ACCESS_TTL_SECONDS
        tokenManager.saveTokens(auth.accessToken, auth.refreshToken, expiresIn, email = email)
        tokenManager.saveUserSession(
            userId = 1L,
            googleSub = auth.user.googleSub.ifBlank { saved?.googleSub ?: result.claims.sub },
            email = email,
            name = saved?.name?.takeIf { it.isNotBlank() } ?: result.claims.name,
            profilePicture = saved?.profilePicture?.takeIf { it.isNotBlank() } ?: result.claims.picture,
            emailVerified = true,
            sessionToken = saved?.sessionToken,
            accessToken = auth.accessToken,
            refreshToken = auth.refreshToken,
            expiresInSeconds = expiresIn
        )
        _notice.value = AccountUpgradePolicy.DONE_NOTICE
        return true
    }

    private fun isOnline(app: Application): Boolean = try {
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) {
        false
    }

    private fun deviceInfo(): SignInDeviceInfo = SignInDeviceInfo(
        model = listOf(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
            .filter { !it.isNullOrBlank() }.distinct().joinToString(" ").take(60),
        os = "Android ${android.os.Build.VERSION.RELEASE}",
        appVersion = com.example.BuildConfig.VERSION_NAME,
        timezone = java.util.TimeZone.getDefault().id
    )

    /**
     * Signs in with the Google account the user picked on this device and opens its local data.
     * Used when ID-token sign-in is unavailable on this build or device: a local-only session.
     */
    fun signInWithGoogleAccount(
        account: GoogleClaims,
        onComplete: ((GoogleClaims) -> Unit)? = null
    ) {
        if (!googleSignInFlight.tryStart()) return
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            try {
                openGoogleAccountSession(account, null, onComplete)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Sign-in exception: ${e.javaClass.simpleName}")
                _errorMessage.value = "Sign-in error: ${e.localizedMessage ?: e.message}"
            } finally {
                _isLoading.value = false
                googleSignInFlight.finish()
            }
        }
    }

    /**
     * Opens [account]'s partition and records the session. With [serverAuth] the server tokens are kept;
     * without it the session is local-only (an earlier server session of the same account is kept).
     * Uses the account's own database explicitly, never the "active" one, so a concurrent switch cannot
     * write this profile into another user's data.
     */
    private suspend fun openGoogleAccountSession(
        account: GoogleClaims,
        serverAuth: AuthResponse?,
        onComplete: ((GoogleClaims) -> Unit)?
    ) {
        val app = getApplication<Application>()
        val email = account.email.trim().lowercase()
        val name = account.name
        // Keep what an earlier sign-in of the same account already established
        val saved = tokenManager.getUserSession(email)
        val hasServerSession = SecureTokenManager.isServerToken(saved?.accessToken)
        val photoUrl = account.picture.takeIf { it.isNotBlank() } ?: saved?.profilePicture ?: ""
        val sub = if (serverAuth != null) account.sub else saved?.googleSub?.takeIf { it.isNotBlank() } ?: account.sub.ifBlank { "google_${AppDatabase.sanitizeUserKey(email)}" }
        val accessToken = serverAuth?.accessToken ?: saved?.accessToken?.takeIf { hasServerSession } ?: SecureTokenManager.LOCAL_ONLY_TOKEN
        val refreshToken = serverAuth?.refreshToken ?: saved?.refreshToken?.takeIf { hasServerSession && it.isNotBlank() } ?: SecureTokenManager.LOCAL_ONLY_TOKEN
        val expiresIn: Long? = if (serverAuth != null) (serverAuth.expiresIn ?: ApiClient.DEFAULT_ACCESS_TTL_SECONDS) else null
        val previousEmail = tokenManager.getUserEmail()
        if (!previousEmail.isNullOrBlank() && !previousEmail.equals(email, ignoreCase = true)) {
            tokenManager.clearActiveSession(preserveSavedSession = true)
        }

        val sessionToken = SecureTokenManager.generateSessionToken(email)
        tokenManager.saveTokens(accessToken, refreshToken, expiresIn, email = email)
        tokenManager.saveUserSession(
            userId = 1L,
            googleSub = sub,
            email = email,
            name = name,
            profilePicture = photoUrl,
            emailVerified = true,
            sessionToken = sessionToken,
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = expiresIn
        )
        _isEmailVerified.value = true

        // Switch database to this Google user's isolated partition
        AppDatabase.setActiveUserKey(email)

        val prefs = com.example.utils.AppPreferences(app)
        val userDb = com.example.data.local.AppDatabase.getDatabaseForUser(app, email)
        var activeAccounts = userDb.accountDao().getAllAccountsList()
        if (activeAccounts.isEmpty()) {
            userDb.accountDao().insertAccount(
                com.example.data.local.entity.AccountEntity(
                    accountName = "Cash in Hand",
                    bankName = "Hand Cash",
                    accountNumberMasked = "CASH-001",
                    accountType = com.example.data.local.entity.AccountType.CASH,
                    openingBalance = 0.0,
                    currentBalance = 0.0,
                    isDefault = true
                )
            )
            activeAccounts = userDb.accountDao().getAllAccountsList()
        }

        val primaryBank = activeAccounts.firstOrNull { it.isDefault }?.bankName
            ?: activeAccounts.firstOrNull()?.bankName
            ?: prefs.lastBankName

        val rememberedAccount = com.example.utils.RememberedAccount(
            email = email,
            name = name,
            profilePicture = photoUrl,
            googleSub = sub,
            bankName = primaryBank,
            lastUsedTimestamp = System.currentTimeMillis(),
            sessionToken = sessionToken
        )
        prefs.saveRememberedAccount(rememberedAccount)
        prefs.isLoggedOut = false
        prefs.setLoggedOutForUser(email, false)
        prefs.isOfflineMode = false

        // Update Room profile
        val existing = userDb.userProfileDao().getUserProfileOnce()
        val isReturningUser = GoogleSignInPolicy.isReturningUser(
            profileOnboardingCompleted = existing?.isOnboardingCompleted == true,
            prefsOnboardingCompleted = prefs.isOnboardingCompletedForUser(email)
        )

        val updatedProfile = (existing ?: UserProfileEntity(id = 1)).copy(
            googleSub = sub,
            name = name,
            email = email,
            profilePictureUrl = photoUrl,
            emailVerified = true,
            isOnboardingCompleted = isReturningUser,
            updatedAt = System.currentTimeMillis()
        )
        com.example.features.auth.data.AuthRepository(userDb).updateProfile(updatedProfile)

        prefs.isOnboardingCompleted = isReturningUser
        prefs.setOnboardingCompletedForUser(email, isReturningUser)
        if (isReturningUser) {
            withContext(Dispatchers.IO) {
                userDb.userProfileDao().updateOnboardingCompleted(true)
            }
        }

        syncManager.loadInitialStatus()
        com.example.features.notifications.NotificationCheckJobService.schedule(app)
        _user.value = buildLocalUser(updatedProfile)
        _authState.value = AuthState.Authenticated(
            isNewUser = !isReturningUser
        )

        onComplete?.invoke(account.copy(sub = sub, email = email, picture = photoUrl))
    }

    // ─── Storage Preferences Management ──────────────────────────────────────

    fun setStoragePreference(mode: StorageMode, onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                syncManager.setStorageMode(mode)?.let { reason ->
                    onResult?.invoke(false, reason)
                    return@launch
                }
                val current = authRepository.getProfileOnce()
                if (current != null) {
                    val updated = current.copy(storagePreference = mode.key, updatedAt = System.currentTimeMillis())
                    authRepository.updateProfile(updated)
                    _user.value = buildLocalUser(updated)
                }

                onResult?.invoke(true, "Storage mode set to ${mode.displayName}")
            } catch (e: Exception) {
                onResult?.invoke(false, "Failed to update storage preference: ${e.message}")
            } finally {
                _isLoading.value = false
            }
        }
    }

    // ─── Google Drive Integration ────────────────────────────────────────────

    fun connectGoogleDriveWithValidation(
        selectedDriveEmail: String,
        authCode: String? = null,
        accessToken: String? = null,
        refreshToken: String? = null,
        expiresInSeconds: Long? = null,
        allowDifferentAccount: Boolean = false,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val localProfile = authRepository.getProfileOnce()
                val registeredEmail = localProfile?.email?.trim()?.lowercase() ?: _user.value?.email?.trim()?.lowercase() ?: ""
                val cleanDriveEmail = selectedDriveEmail.trim().lowercase()

                if (!allowDifferentAccount && registeredEmail.isNotEmpty() && cleanDriveEmail.isNotEmpty() && registeredEmail != cleanDriveEmail) {
                    val errorMsg = "Email Mismatch: Selected Google Drive account ($cleanDriveEmail) does not match your registered account ($registeredEmail)."
                    _errorMessage.value = errorMsg
                    onResult?.invoke(false, errorMsg)
                    _isLoading.value = false
                    return@launch
                }

                tokenManager.setDriveDisconnectedByUser(false)
                val effectiveToken = accessToken ?: tokenManager.getDriveAccessToken()
                if (!effectiveToken.isNullOrBlank()) {
                    tokenManager.saveDriveTokens(
                        accessToken = effectiveToken,
                        refreshToken = refreshToken,
                        expiresInSeconds = expiresInSeconds,
                        driveEmail = cleanDriveEmail
                    )
                }

                // Ask once for the PIN that locks Drive backups (can be skipped; asked again on Back up now)
                val pinApp: android.app.Application = getApplication()
                BackupPinStore.pinForNewBackup(pinApp, BackupPinStore.activeUserKey(pinApp), interactive = true)

                // Activate Google Drive storage mode in SyncManager
                syncManager.setStorageMode(com.example.features.sync.StorageMode.GOOGLE_DRIVE)

                // Immediately verify and provision Google Drive folders ("Yosan-Backup" & "versions")
                val tokenForFolder = effectiveToken ?: driveService.getValidDriveToken()
                if (!tokenForFolder.isNullOrBlank()) {
                    withContext(Dispatchers.IO) {
                        driveService.ensureDriveFoldersExist(tokenForFolder)
                    }
                }

                // The Yosan server is only told about a one-time sign-in code. The Drive access token stays
                // on this phone: the phone talks to Drive itself and the server has no use for it.
                if (!authCode.isNullOrBlank()) {
                    try {
                        ApiClient.getAuthApi(getApplication())
                            .connectDrive(DriveConnectRequest(authCode = authCode, driveEmail = cleanDriveEmail))
                    } catch (_: Exception) {}
                }

                refreshDriveStatus()
                onResult?.invoke(true, "Google Drive connected and folders initialized")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to connect Google Drive: ${e.message}", e)
                onResult?.invoke(false, e.localizedMessage ?: "Failed to connect Google Drive")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun refreshDriveStatus() {
        viewModelScope.launch {
            try {
                if (tokenManager.isDriveConnected()) {
                    val driveEmail = tokenManager.getDriveEmail() ?: tokenManager.getUserEmail()
                    val lastBackupStr = database.syncDao().getMetadataValue("last_backup_timestamp")
                    val versionStr = database.syncDao().getMetadataValue("current_backup_version")

                    _driveStatus.value = DriveStatusResponse(
                        isConnected = true,
                        driveEmail = driveEmail,
                        lastBackupAt = lastBackupStr?.toLongOrNull(),
                        currentBackupVersion = versionStr?.toIntOrNull() ?: 1
                    )
                    return@launch
                }

                val api = ApiClient.getAuthApi(getApplication())
                val response = api.getDriveStatus()
                if (response.isSuccessful && response.body() != null) {
                    _driveStatus.value = response.body()
                } else {
                    _driveStatus.value = DriveStatusResponse(isConnected = false)
                }
            } catch (_: Exception) {
                if (tokenManager.isDriveConnected()) {
                    _driveStatus.value = DriveStatusResponse(
                        isConnected = true,
                        driveEmail = tokenManager.getDriveEmail()
                    )
                } else {
                    _driveStatus.value = DriveStatusResponse(isConnected = false)
                }
            }
        }
    }

    fun backupNow(onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            val app: android.app.Application = getApplication()
            if (BackupPinStore.pinForNewBackup(app, BackupPinStore.activeUserKey(app), interactive = true) == null) {
                onResult?.invoke(false, "Enter or set your backup PIN to back up. It locks your backups.")
                return@launch
            }
            _isLoading.value = true
            syncManager.triggerSync(userRequested = true, onResult = { success, message ->
                _isLoading.value = false
                refreshDriveStatus()
                onResult?.invoke(success, message)
            })
        }
    }

    fun getBackupHistory(onResult: (Boolean, List<DriveBackupVersionDto>, String?) -> Unit) {
        viewModelScope.launch {
            try {
                // 1. Direct Google Drive version listing
                val driveToken = driveService.getValidDriveToken() ?: tokenManager.getDriveAccessToken()
                if (!driveToken.isNullOrBlank()) {
                    val targetEmail = tokenManager.getUserEmail() ?: _user.value?.email ?: tokenManager.getDriveEmail()
                    val driveBackups = withContext(Dispatchers.IO) {
                        driveService.listAllDriveBackups(driveToken, targetEmail)
                    }
                    if (driveBackups.isNotEmpty()) {
                        onResult(true, driveBackups, null)
                        return@launch
                    }
                }

                // 2. Fallback to API if Drive token not found or returns empty
                val api = ApiClient.getAuthApi(getApplication())
                val response = api.getBackupHistory()
                if (response.isSuccessful && response.body() != null && response.body()!!.backups.isNotEmpty()) {
                    onResult(true, response.body()!!.backups, null)
                } else {
                    val versionStr = database.syncDao().getMetadataValue("current_backup_version")
                    val v = versionStr?.toIntOrNull() ?: 1
                    val localList = listOf(
                        DriveBackupVersionDto(
                            version = v,
                            fileName = "detailsaboutbackup.json",
                            fileId = database.syncDao().getMetadataValue("current_backup_file_id") ?: "local_current",
                            isCurrent = true,
                            createdTime = database.syncDao().getMetadataValue("last_backup_timestamp")?.let { ts ->
                                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                                }.format(java.util.Date(ts.toLongOrNull() ?: System.currentTimeMillis()))
                            } ?: java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                                timeZone = java.util.TimeZone.getTimeZone("UTC")
                            }.format(java.util.Date())
                        )
                    )
                    onResult(true, localList, null)
                }
            } catch (e: Exception) {
                onResult(false, emptyList(), e.localizedMessage ?: "Failed to load backup history")
            }
        }
    }

    fun restoreBackupVersion(version: Int? = null, fileId: String? = null, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val targetEmail = tokenManager.getUserEmail() ?: _user.value?.email ?: tokenManager.getDriveEmail()
                val driveToken = driveService.getValidDriveToken() ?: tokenManager.getDriveAccessToken()

                // If fileId is provided and Drive is connected, restore directly from Drive!
                if (!fileId.isNullOrBlank() && !driveToken.isNullOrBlank()) {
                    val driveRes = driveService.restoreFileFromDrive(database, fileId, targetEmail)
                    when (driveRes) {
                        is DriveOperationResult.Success -> {
                            version?.let { v ->
                                database.syncDao().setMetadata(
                                    com.example.data.local.entity.SyncMetadataEntity(
                                        key = "current_backup_version",
                                        value = v.toString(),
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                            onResult(true, driveRes.message)
                            return@launch
                        }
                        is DriveOperationResult.Error -> {
                            if (driveRes.code == "BACKUP_PIN") {
                                onResult(false, driveRes.message)
                                return@launch
                            }
                            Log.w(TAG, "Direct Drive restore error: ${driveRes.message}")
                        }
                    }
                }

                // If version is provided, try backend route
                if (version != null) {
                    val api = ApiClient.getAuthApi(getApplication())
                    val response = api.getBackupVersion(version)
                    if (response.isSuccessful && response.body() != null && response.body()!!.backupJson.isNotBlank()) {
                        val jsonStr = response.body()!!.backupJson
                        val restoreResult = withContext(Dispatchers.IO) {
                            BackupService.restoreBackupJson(jsonStr, database, clearExisting = true, context = getApplication(), interactive = true)
                        }
                        if (restoreResult.success) {
                            database.syncDao().setMetadata(
                                com.example.data.local.entity.SyncMetadataEntity(
                                    key = "current_backup_version",
                                    value = version.toString(),
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            onResult(true, "Restored snapshot v$version successfully! ${restoreResult.message}")
                            return@launch
                        } else {
                            onResult(false, restoreResult.message)
                            return@launch
                        }
                    }
                }

                onResult(false, "Could not restore the selected backup from Google Drive.")
            } catch (e: Exception) {
                onResult(false, e.localizedMessage ?: "Failed to restore version snapshot")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun restoreLatestBackup(onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                // 1. Try direct Drive download if Drive token is active
                var directError: String? = null
                val driveToken = driveService.getValidDriveToken()
                if (!driveToken.isNullOrBlank()) {
                    val targetEmail = tokenManager.getUserEmail() ?: _user.value?.email ?: tokenManager.getDriveEmail()
                    val driveRes = driveService.restoreLatestFromDrive(database, targetEmail)
                    when (driveRes) {
                        is DriveOperationResult.Success -> {
                            onResult?.invoke(true, driveRes.message)
                            return@launch
                        }
                        is DriveOperationResult.Error -> {
                            if (driveRes.code == "BACKUP_PIN") {
                                onResult?.invoke(false, driveRes.message)
                                return@launch
                            }
                            directError = driveRes.message
                            Log.w(TAG, "Direct restore note: ${driveRes.message}")
                        }
                    }
                }

                // 2. Fallback to backend route
                val api = ApiClient.getAuthApi(getApplication())
                val response = api.getLatestBackup()
                if (response.isSuccessful && response.body()?.hasBackup == true && !response.body()?.backupJson.isNullOrBlank()) {
                    val jsonStr = response.body()!!.backupJson!!
                    val restoreResult = withContext(Dispatchers.IO) {
                        BackupService.restoreBackupJson(jsonStr, database, clearExisting = true, context = getApplication(), interactive = true)
                    }
                    if (restoreResult.success) {
                        onResult?.invoke(true, "Latest Google Drive backup restored successfully! ${restoreResult.message}")
                    } else {
                        onResult?.invoke(false, restoreResult.message)
                    }
                } else {
                    onResult?.invoke(false, directError ?: "No backup found in your Google Drive.")
                }
            } catch (e: Exception) {
                onResult?.invoke(false, e.localizedMessage ?: "Failed to restore backup")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun disconnectGoogleDrive(onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            try {
                tokenManager.setDriveDisconnectedByUser(true)
                tokenManager.clearDriveTokens()
                val api = ApiClient.getAuthApi(getApplication())
                api.disconnectDrive()
            } catch (_: Exception) {}
            _driveStatus.value = DriveStatusResponse(isConnected = false)
            onResult?.invoke(true, "Google Drive disconnected")
        }
    }

    fun checkDriveOrCloudBackup(
        email: String,
        onNeedsConsent: ((Intent) -> Unit)? = null,
        onResult: (Boolean, LatestBackupResponse?) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val driveAuth = GoogleDriveAuthManager(app)
                when (val res = driveAuth.fetchAccessTokenForEmail(email)) {
                    is DriveAuthTokenResult.Success -> {
                        val backupDetails = driveService.getLatestBackupDetails(res.token, email)
                        if (backupDetails != null && backupDetails.json.isNotBlank()) {
                            val jsonObj = org.json.JSONObject(backupDetails.json)
                            val accountsCount = jsonObj.optJSONArray("accounts")?.length() ?: 0
                            val txCount = jsonObj.optJSONArray("transactions")?.length() ?: 0
                            val rawDate = jsonObj.optString("created_at", backupDetails.modifiedTime ?: "")
                            val readableDate = formatReadableBackupTimestamp(rawDate)
                            val backupFileName = jsonObj.optString("backup_file_name", backupDetails.fileName)
                            onResult(true, LatestBackupResponse(
                                hasBackup = true,
                                backupDate = readableDate,
                                accountsCount = accountsCount,
                                transactionsCount = txCount,
                                backupJson = backupDetails.json,
                                fileName = backupFileName
                            ))
                            return@launch
                        }
                    }
                    is DriveAuthTokenResult.NeedsUserConsent -> {
                        if (onNeedsConsent != null && res.consentIntent != null) {
                            onNeedsConsent.invoke(res.consentIntent)
                            return@launch
                        }
                    }
                    else -> {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "checkDriveOrCloudBackup direct check failed: ${e.message}")
            }
            checkForExistingBackup(onResult)
        }
    }

    fun checkForExistingBackup(onResult: (Boolean, LatestBackupResponse?) -> Unit) {
        viewModelScope.launch {
            try {
                val api = ApiClient.getAuthApi(getApplication())
                val response = api.getLatestBackup()
                if (response.isSuccessful && response.body()?.hasBackup == true) {
                    onResult(true, response.body())
                } else {
                    onResult(false, null)
                }
            } catch (_: Exception) {
                onResult(false, null)
            }
        }
    }

    fun setStorageMode(mode: StorageMode) {
        viewModelScope.launch {
            syncManager.setStorageMode(mode)
        }
    }

    fun syncWithDriveIfNewer(onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val restored = syncManager.syncWithDriveIfNewer(tokenManager.getUserEmail())
            onResult?.invoke(restored)
        }
    }

    // ─── Email OTP Authentication & Verification ──────────────────────────────

    fun sendOtp(email: String, purpose: String = "LOGIN", onResult: ((Boolean, String?) -> Unit)? = null) {
        val cleanEmail = email.trim().lowercase()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches()) {
            val err = "Please enter a valid email address."
            _errorMessage.value = err
            onResult?.invoke(false, err)
            return
        }

        viewModelScope.launch {
            _isOtpSending.value = true
            _errorMessage.value = null
            try {
                val app = getApplication<Application>()
                val api = ApiClient.getAuthApi(app)
                val response = api.sendOtp(SendOtpRequest(email = cleanEmail, purpose = purpose))
                if (response.isSuccessful && response.body()?.success == true) {
                    val body = response.body()!!
                    startOtpCooldown(body.cooldownSeconds)
                    onResult?.invoke(true, "Verification code sent to $cleanEmail.")
                } else {
                    val err = parseErrorMessage(response.errorBody()?.string()) ?: "Failed to send verification code."
                    _errorMessage.value = err
                    onResult?.invoke(false, err)
                }
            } catch (e: Exception) {
                _errorMessage.value = "Network error: Unable to reach verification server."
                onResult?.invoke(false, _errorMessage.value)
            } finally {
                _isOtpSending.value = false
            }
        }
    }

    fun verifyOtp(email: String, otp: String, name: String = "", purpose: String = "LOGIN", onResult: ((Boolean, String?) -> Unit)? = null) {
        val cleanEmail = email.trim().lowercase()
        val cleanOtp = otp.trim()
        if (cleanOtp.length != 6) {
            val err = "Please enter the 6-digit verification code."
            _errorMessage.value = err
            onResult?.invoke(false, err)
            return
        }

        viewModelScope.launch {
            _isOtpVerifying.value = true
            _errorMessage.value = null
            try {
                val app = getApplication<Application>()
                val api = ApiClient.getAuthApi(app)
                val response = api.verifyOtp(VerifyOtpRequest(email = cleanEmail, otp = cleanOtp, purpose = purpose, name = name.ifBlank { null }))
                if (response.isSuccessful && response.body() != null) {
                    val authRes = response.body()!!
                    val effectiveSub = authRes.user.googleSub.takeIf { !it.isNullOrBlank() }
                        ?: "otp_${com.example.data.local.AppDatabase.sanitizeUserKey(authRes.user.email)}"
                    val sessionToken = SecureTokenManager.generateSessionToken(cleanEmail)
                    tokenManager.saveTokens(authRes.accessToken, authRes.refreshToken, authRes.expiresIn ?: ApiClient.DEFAULT_ACCESS_TTL_SECONDS, email = authRes.user.email)
                    tokenManager.saveUserSession(
                        userId = authRes.user.id,
                        googleSub = effectiveSub,
                        email = authRes.user.email,
                        name = authRes.user.name,
                        profilePicture = authRes.user.profilePictureUrl ?: "",
                        emailVerified = true,
                        sessionToken = sessionToken,
                        accessToken = authRes.accessToken,
                        refreshToken = authRes.refreshToken
                    )
                    _isEmailVerified.value = true

                    // Switch database partition to this user BEFORE reading accounts or profile
                    AppDatabase.setActiveUserKey(authRes.user.email)

                    val prefs = com.example.utils.AppPreferences(app)
                    prefs.isLoggedOut = false
                    prefs.isOfflineMode = false
                    prefs.setLoggedOutForUser(authRes.user.email, false)
                    if (authRes.user.email.isNotBlank()) {
                        prefs.lastUserEmail = authRes.user.email
                        if (authRes.user.theme.isNotBlank()) {
                            prefs.setThemeModeForUser(authRes.user.email, authRes.user.theme)
                        }
                    }
                    if (authRes.user.name.isNotBlank()) prefs.lastUserName = authRes.user.name

                    val existingAccounts = database.accountDao().getAllAccountsList()
                    val primaryBank = existingAccounts.firstOrNull { it.isDefault }?.bankName
                        ?: existingAccounts.firstOrNull()?.bankName
                        ?: prefs.lastBankName.ifBlank { "Indian Bank" }
                    prefs.lastBankName = primaryBank

                    val remembered = com.example.utils.RememberedAccount(
                        email = authRes.user.email,
                        name = authRes.user.name.ifBlank { "User" },
                        profilePicture = authRes.user.profilePictureUrl ?: "",
                        googleSub = effectiveSub,
                        bankName = primaryBank,
                        lastUsedTimestamp = System.currentTimeMillis(),
                        sessionToken = sessionToken
                    )
                    prefs.saveRememberedAccount(remembered)

                    val existing = authRepository.getProfileOnce()
                    val updatedProfile = (existing ?: UserProfileEntity(id = 1)).copy(
                        googleSub = effectiveSub,
                        email = authRes.user.email,
                        name = authRes.user.name.ifBlank { existing?.name ?: "User" },
                        profilePictureUrl = authRes.user.profilePictureUrl ?: existing?.profilePictureUrl ?: "",
                        emailVerified = true,
                        isOnboardingCompleted = !authRes.isNewUser || existing?.isOnboardingCompleted == true,
                        updatedAt = System.currentTimeMillis()
                    )
                    authRepository.updateProfile(updatedProfile)

                    syncManager.loadInitialStatus()
                    _user.value = authRes.user
                    _authState.value = AuthState.Authenticated(isNewUser = !updatedProfile.isOnboardingCompleted)
                    onResult?.invoke(true, null)
                } else {
                    val err = parseErrorMessage(response.errorBody()?.string()) ?: "Verification failed. Check your code."
                    _errorMessage.value = err
                    onResult?.invoke(false, err)
                }
            } catch (e: Exception) {
                val err = "Network error: Unable to verify code with server."
                _errorMessage.value = err
                onResult?.invoke(false, err)
            } finally {
                _isOtpVerifying.value = false
            }
        }
    }

    fun requestEmailChange(newEmail: String, onResult: ((Boolean, String?) -> Unit)? = null) {
        val cleanEmail = newEmail.trim().lowercase()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches()) {
            onResult?.invoke(false, "Please enter a valid email address.")
            return
        }

        viewModelScope.launch {
            _isOtpSending.value = true
            try {
                val app = getApplication<Application>()
                val api = ApiClient.getAuthApi(app)
                val response = api.requestEmailChange(RequestEmailChangeRequest(newEmail = cleanEmail))
                if (response.isSuccessful && response.body()?.success == true) {
                    startOtpCooldown(60)
                    onResult?.invoke(true, "Verification code sent to $cleanEmail. Check your inbox.")
                } else {
                    onResult?.invoke(false, parseErrorMessage(response.errorBody()?.string()) ?: "Failed to request email change.")
                }
            } catch (e: Exception) {
                onResult?.invoke(false, "Network error: Unable to request email change.")
            } finally {
                _isOtpSending.value = false
            }
        }
    }

    fun verifyEmailChange(newEmail: String, otp: String, onResult: ((Boolean, String?) -> Unit)? = null) {
        val cleanEmail = newEmail.trim().lowercase()
        val cleanOtp = otp.trim()
        if (cleanOtp.length != 6) {
            onResult?.invoke(false, "Verification code must be 6 digits.")
            return
        }

        viewModelScope.launch {
            _isOtpVerifying.value = true
            try {
                val app = getApplication<Application>()
                val api = ApiClient.getAuthApi(app)
                val response = api.verifyEmailChange(VerifyEmailChangeRequest(newEmail = cleanEmail, otp = cleanOtp))
                if (response.isSuccessful && response.body()?.success == true) {
                    val current = authRepository.getProfileOnce()
                    if (current != null) {
                        val updated = current.copy(email = cleanEmail, emailVerified = true, updatedAt = System.currentTimeMillis())
                        authRepository.updateProfile(updated)
                        _user.value = buildLocalUser(updated)
                    }
                    tokenManager.saveUserSession(
                        userId = tokenManager.getUserId(),
                        googleSub = tokenManager.getGoogleSub() ?: "",
                        email = cleanEmail,
                        name = tokenManager.getUserName() ?: "User",
                        profilePicture = tokenManager.getProfilePic() ?: "",
                        emailVerified = true
                    )
                    onResult?.invoke(true, "Email successfully updated to $cleanEmail")
                } else {
                    onResult?.invoke(false, parseErrorMessage(response.errorBody()?.string()) ?: "Verification failed.")
                }
            } catch (e: Exception) {
                onResult?.invoke(false, "Network error: Unable to verify code with server.")
            } finally {
                _isOtpVerifying.value = false
            }
        }
    }

    fun completeOnboarding(
        customName: String? = null,
        currencySymbol: String? = null,
        themeMode: String? = null,
        privacyBlurEnabled: Boolean? = null,
        timeoutSeconds: Int? = null
    ) {
        _isNewUser.value = false
        _authState.value = AuthState.Authenticated(isNewUser = false)
        val prefs = com.example.utils.AppPreferences(getApplication())
        prefs.isOnboardingCompleted = true
        prefs.isLoggedOut = false
        val email = prefs.lastUserEmail.ifBlank { "guest" }
        prefs.setOnboardingCompletedForUser(email, true)
        viewModelScope.launch(Dispatchers.IO) {
            val profile = database.userProfileDao().getUserProfileOnce()
            val isDark = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> profile?.isDarkMode ?: false
            }
            val updated = (profile ?: UserProfileEntity(id = 1)).copy(
                name = customName ?: profile?.name ?: "User",
                currencySymbol = currencySymbol ?: profile?.currencySymbol ?: "₹",
                isDarkMode = isDark,
                isPrivacyBlurEnabled = privacyBlurEnabled ?: profile?.isPrivacyBlurEnabled ?: true,
                blurTimeoutSeconds = timeoutSeconds ?: profile?.blurTimeoutSeconds ?: 5,
                isOnboardingCompleted = true,
                updatedAt = System.currentTimeMillis()
            )
            database.userProfileDao().insertOrUpdateProfile(updated)
            val active = database.userProfileDao().getUserProfileOnce()
            if (active != null) {
                _user.value = buildLocalUser(active)
            }
        }
    }

    /**
     * Logout: revokes backend session, clears encrypted token storage, and
     * sets unauthenticated state. Preserves financial database and remembers
     * previous account identity (email, name, picture, bank) for seamless return.
     */
    fun logout(onComplete: (() -> Unit)? = null) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val refreshToken = tokenManager.getRefreshToken()

            val prefs = com.example.utils.AppPreferences(app)
            val currentProfile = authRepository.getProfileOnce()
            val accounts = database.accountDao().getAllAccountsList()

            // Hold and remember previous account details and primary bank name on this device
            val email = tokenManager.getUserEmail() ?: currentProfile?.email ?: prefs.lastUserEmail
            val name = tokenManager.getUserName() ?: currentProfile?.name ?: prefs.lastUserName
            val pic = tokenManager.getProfilePic() ?: currentProfile?.profilePictureUrl ?: prefs.lastUserProfilePic
            val sub = tokenManager.getGoogleSub() ?: currentProfile?.googleSub ?: prefs.lastGoogleSub
            val primaryBank = accounts.firstOrNull { it.isDefault }?.bankName
                ?: accounts.firstOrNull()?.bankName
                ?: prefs.lastBankName.ifBlank { "Indian Bank" }
            prefs.lastBankName = primaryBank

            val currentSessionToken = tokenManager.getSessionToken() ?: SecureTokenManager.generateSessionToken(email)
            val remembered = com.example.utils.RememberedAccount(
                email = email,
                name = name,
                profilePicture = pic,
                googleSub = sub,
                bankName = primaryBank,
                lastUsedTimestamp = System.currentTimeMillis(),
                sessionToken = currentSessionToken
            )
            prefs.saveRememberedAccount(remembered)

            // Revoke the server session if there is one (a local-only token is never sent)
            if (SecureTokenManager.isServerToken(refreshToken)) {
                try {
                    val authApi = ApiClient.getAuthApi(app)
                    authApi.logout(LogoutRequest(refreshToken))
                } catch (e: Exception) {
                    android.util.Log.w("YosanDB", "Remote logout API failure", e)
                }
            }

            // Close active user's isolated database cleanly and switch active partition to guest
            val logoutEmail = email.takeIf { !it.isNullOrBlank() } ?: _user.value?.email ?: tokenManager.getUserEmail()
            if (!logoutEmail.isNullOrBlank()) {
                AppDatabase.closeDatabaseForUser(app, logoutEmail)
                prefs.setLoggedOutForUser(logoutEmail, true)
            } else {
                prefs.isLoggedOut = true
            }
            AppDatabase.setActiveUserKey("guest")
            prefs.isOfflineMode = false
            // Background checks resolve the signed-in user when they run; with nobody signed in, stop them
            com.example.features.notifications.NotificationCheckJobService.cancel(app)

            // Clear active session slot while keeping remembered user session for account switching
            tokenManager.clearActiveSession(preserveSavedSession = true)
            _driveStatus.value = DriveStatusResponse(isConnected = false)
            refreshDriveStatus()
            try {
                val googleAuthManager = GoogleAuthManager(app)
                googleAuthManager.signOut()
            } catch (e: Exception) {
                Log.w(TAG, "GoogleAuthManager sign out error: ${e.message}")
            }

            prefs.clearSession(preserveDeviceIdentity = true)
            _user.value = null
            _isNewUser.value = false
            _isEmailVerified.value = false
            _authState.value = AuthState.Unauthenticated
            refreshRememberedAccounts()
            onComplete?.invoke()
        }
    }

    /**
     * Switches the active session to another user account on this device.
     * Restores the selected user's tokens, session, and isolated database cleanly.
     * Prevents previous user details from showing in the switched account.
     */
    fun switchAccount(email: String, onComplete: (() -> Unit)? = null) {
        val cleanEmail = email.trim().lowercase()
        val isTargetOffline = cleanEmail.isBlank() || cleanEmail == "guest" || cleanEmail == "offline"

        viewModelScope.launch {
            _isLoading.value = true
            var completed = false
            try {
                val app = getApplication<Application>()
                val prefs = com.example.utils.AppPreferences(app)

                if (isTargetOffline) {
                    tokenManager.clearActiveSession(preserveSavedSession = true)
                    _driveStatus.value = DriveStatusResponse(isConnected = false)
                    AppDatabase.setActiveUserKey("guest")

                    val guestDb = AppDatabase.getDatabaseForUser(app, viewModelScope, "guest")
                    val guestProfile = guestDb.userProfileDao().getUserProfileOnce()
                    var guestAccounts = guestDb.accountDao().getAllAccountsList()
                    if (guestAccounts.isEmpty()) {
                        val defaultCash = com.example.data.local.entity.AccountEntity(
                            accountName = "Cash in Hand",
                            bankName = "Hand Cash",
                            accountNumberMasked = "CASH-001",
                            accountType = com.example.data.local.entity.AccountType.CASH,
                            openingBalance = 0.0,
                            currentBalance = 0.0,
                            isDefault = true
                        )
                        guestDb.accountDao().insertAccount(defaultCash)
                        guestAccounts = listOf(defaultCash)
                    }

                    val resolvedName = guestProfile?.name?.ifBlank { null }
                        ?: prefs.lastUserName.takeIf { prefs.isOfflineMode && it.isNotBlank() }
                        ?: "Offline User"
                    val primaryBank = guestAccounts.firstOrNull { it.isDefault }?.bankName
                        ?: guestAccounts.firstOrNull()?.bankName
                        ?: prefs.lastBankName.ifBlank { "Hand Cash" }

                    val isGuestConfigured = prefs.isOnboardingCompletedForUser("guest") ||
                        guestProfile?.isOnboardingCompleted == true ||
                        guestAccounts.any { it.accountType != com.example.data.local.entity.AccountType.CASH }

                    val activeProfile = (guestProfile ?: UserProfileEntity(id = 1)).copy(
                        email = "",
                        name = resolvedName,
                        profilePictureUrl = "",
                        isOnboardingCompleted = isGuestConfigured,
                        updatedAt = System.currentTimeMillis()
                    )
                    guestDb.userProfileDao().insertOrUpdateProfile(activeProfile)

                    prefs.isLoggedOut = false
                    prefs.setLoggedOutForUser("guest", false)
                    prefs.isOfflineMode = true
                    prefs.lastUserEmail = ""
                    prefs.lastUserName = resolvedName
                    prefs.lastBankName = primaryBank
                    prefs.isOnboardingCompleted = activeProfile.isOnboardingCompleted
                    prefs.setOnboardingCompletedForUser("guest", activeProfile.isOnboardingCompleted)

                    val remembered = com.example.utils.RememberedAccount(
                        email = "",
                        name = resolvedName,
                        profilePicture = "",
                        googleSub = "",
                        bankName = primaryBank,
                        lastUsedTimestamp = System.currentTimeMillis(),
                        sessionToken = ""
                    )
                    prefs.saveRememberedAccount(remembered)

                    _isEmailVerified.value = true
                    _user.value = buildLocalUser(activeProfile)
                    _authState.value = AuthState.Authenticated(isNewUser = !activeProfile.isOnboardingCompleted)
                    refreshDriveStatus()
                    syncManager.loadInitialStatus()

                    completed = true
                    onComplete?.invoke()
                    return@launch
                }

                // 2. Switch session tokens and active user identity in SecureTokenManager
                val switched = tokenManager.switchUserSession(cleanEmail)
                if (!switched) {
                    Log.w(TAG, "No stored session found for this account. Initializing session.")
                    val sessionToken = SecureTokenManager.generateSessionToken(cleanEmail)
                    // Opens this device's local data only; the server never accepts it as a sign-in
                    tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN, email = cleanEmail)
                    tokenManager.saveUserSession(
                        userId = 1L,
                        googleSub = "user_${AppDatabase.sanitizeUserKey(cleanEmail)}",
                        email = cleanEmail,
                        name = cleanEmail.substringBefore("@").replace(".", " ")
                            .split(" ")
                            .filter { it.isNotBlank() }
                            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                            .ifBlank { "User" },
                        profilePicture = "",
                        emailVerified = false,
                        sessionToken = sessionToken,
                        accessToken = SecureTokenManager.LOCAL_ONLY_TOKEN,
                        refreshToken = SecureTokenManager.LOCAL_ONLY_TOKEN
                    )
                }

                // 3. Set active database partition to target user
                AppDatabase.setActiveUserKey(cleanEmail)
                _driveStatus.value = DriveStatusResponse(isConnected = false)

                // 4. Load target user's isolated profile
                val userDb = AppDatabase.getDatabaseForUser(app, viewModelScope, cleanEmail)
                val targetProfile = userDb.userProfileDao().getUserProfileOnce()
                var targetAccounts = userDb.accountDao().getAllAccountsList()
                if (targetAccounts.isEmpty()) {
                    val defaultCash = com.example.data.local.entity.AccountEntity(
                        accountName = "Cash in Hand",
                        bankName = "Hand Cash",
                        accountNumberMasked = "CASH-001",
                        accountType = com.example.data.local.entity.AccountType.CASH,
                        openingBalance = 0.0,
                        currentBalance = 0.0,
                        isDefault = true
                    )
                    userDb.accountDao().insertAccount(defaultCash)
                    targetAccounts = listOf(defaultCash)
                }

                // A real name wins over one made from the address: the profile's (the user's own or
                // their Google name), then the switched session's Google name, then the remembered one.
                fun realName(candidate: String?): String? = candidate?.trim()?.takeIf {
                    it.isNotBlank() && !it.equals("User", ignoreCase = true) &&
                        !GoogleAuthManager.isNameDerivedFromEmail(it, cleanEmail)
                }
                val resolvedName = realName(targetProfile?.name)
                    ?: realName(tokenManager.getUserName())
                    ?: realName(rememberedAccounts.value.firstOrNull { it.email.equals(cleanEmail, ignoreCase = true) }?.name)
                    ?: GoogleAuthManager.formatEmailAsReadableName(cleanEmail)
                val resolvedPic = tokenManager.getProfilePic()
                    ?: targetProfile?.profilePictureUrl ?: ""

                val isTargetConfigured = prefs.isOnboardingCompletedForUser(cleanEmail) ||
                    targetProfile?.isOnboardingCompleted == true ||
                    targetAccounts.any { it.accountType != com.example.data.local.entity.AccountType.CASH } ||
                    rememberedAccounts.value.any { it.email.equals(cleanEmail, ignoreCase = true) && it.bankName.isNotBlank() }

                val activeProfile = (targetProfile ?: UserProfileEntity(id = 1)).copy(
                    email = cleanEmail,
                    name = resolvedName,
                    profilePictureUrl = resolvedPic,
                    googleSub = tokenManager.getGoogleSub()?.takeIf { it.isNotBlank() }
                        ?: targetProfile?.googleSub?.takeIf { it.isNotBlank() }
                        ?: "user_${AppDatabase.sanitizeUserKey(cleanEmail)}",
                    emailVerified = tokenManager.isEmailVerified() || targetProfile?.emailVerified == true,
                    isOnboardingCompleted = isTargetConfigured,
                    updatedAt = System.currentTimeMillis()
                )
                userDb.userProfileDao().insertOrUpdateProfile(activeProfile)

                prefs.isLoggedOut = false
                prefs.setLoggedOutForUser(cleanEmail, false)
                prefs.isOfflineMode = false
                prefs.lastUserEmail = cleanEmail
                prefs.lastUserName = resolvedName
                prefs.lastUserProfilePic = resolvedPic

                val primaryBank = targetAccounts.firstOrNull { it.isDefault }?.bankName
                    ?: targetAccounts.firstOrNull()?.bankName
                    ?: "Hand Cash"
                prefs.lastBankName = primaryBank
                prefs.isOnboardingCompleted = activeProfile.isOnboardingCompleted
                prefs.setOnboardingCompletedForUser(cleanEmail, activeProfile.isOnboardingCompleted)

                // Update remembered accounts registry
                val remembered = com.example.utils.RememberedAccount(
                    email = cleanEmail,
                    name = resolvedName,
                    profilePicture = resolvedPic,
                    googleSub = activeProfile.googleSub,
                    bankName = primaryBank,
                    lastUsedTimestamp = System.currentTimeMillis(),
                    sessionToken = tokenManager.getSessionToken() ?: ""
                )
                prefs.saveRememberedAccount(remembered)

                // 5. Update auth state and sync managers
                _isEmailVerified.value = activeProfile.emailVerified
                _user.value = buildLocalUser(activeProfile)
                _authState.value = AuthState.Authenticated(isNewUser = !activeProfile.isOnboardingCompleted)
                refreshDriveStatus()
                syncManager.loadInitialStatus()
                refreshRememberedAccounts()

                completed = true
                onComplete?.invoke()
            } catch (e: kotlinx.coroutines.CancellationException) {
                Log.d(TAG, "switchAccount coroutine cancelled")
                throw e
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "switchAccount error: ${e.message}", e)
                _errorMessage.value = "Failed to switch account: ${e.localizedMessage ?: e.message}"
            } finally {
                _isLoading.value = false
                if (!completed) {
                    onComplete?.invoke()
                }
            }
        }
    }

    /**
     * Prepares the app to add another user account on the same phone.
     * Preserves existing user sessions in SecureTokenManager and remembered accounts.
     * Resets active session and memory state to a clean slate so previous user details
     * are never shown when adding or logging into the new account.
     */
    fun prepareAddAnotherAccount(onComplete: (() -> Unit)? = null) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val app = getApplication<Application>()
                val prefs = com.example.utils.AppPreferences(app)

                val currentEmail = tokenManager.getUserEmail()?.trim()?.lowercase()
                if (!currentEmail.isNullOrBlank()) {
                    prefs.setLoggedOutForUser(currentEmail, true)
                }

                // Preserve existing user sessions, but clear active session slot
                tokenManager.clearActiveSession(preserveSavedSession = true)

                // Reset active DB partition to guest
                AppDatabase.setActiveUserKey("guest")
                prefs.isLoggedOut = true
                prefs.isOfflineMode = false
                prefs.lastUserName = ""
                prefs.lastUserEmail = ""
                prefs.lastUserProfilePic = ""
                prefs.lastGoogleSub = ""
                prefs.lastBankName = ""

                _user.value = null
                _isNewUser.value = true
                _isEmailVerified.value = false
                _errorMessage.value = null
                _authState.value = AuthState.Unauthenticated
                refreshRememberedAccounts()

                onComplete?.invoke()
            } catch (e: Exception) {
                Log.e(TAG, "prepareAddAnotherAccount error: ${e.message}", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * Removes a user account session from this device.
     */
    fun removeAccount(email: String, onComplete: (() -> Unit)? = null) {
        val cleanEmail = email.trim().lowercase()
        val isOffline = cleanEmail.isBlank() || cleanEmail == "offline" || cleanEmail == "guest"

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val app = getApplication<Application>()
                val prefs = com.example.utils.AppPreferences(app)

                // 1. Remove from SecureTokenManager and AppPreferences
                if (!isOffline) {
                    tokenManager.removeUserSession(cleanEmail)
                }
                prefs.removeRememberedAccount(if (isOffline) "" else cleanEmail)

                // 2. Close isolated database
                AppDatabase.closeDatabaseForUser(app, if (isOffline) "guest" else cleanEmail)

                // 3. If currently active user was removed, switch to another account or unauthenticate
                val currentActive = _user.value?.email?.trim()?.lowercase() ?: ""
                val isCurrentActiveOffline = currentActive.isBlank() || currentActive == "offline" || currentActive == "guest"
                val wasCurrentActiveRemoved = if (isOffline) isCurrentActiveOffline else cleanEmail.equals(currentActive, ignoreCase = true)

                if (wasCurrentActiveRemoved) {
                    val remaining = prefs.getRememberedAccounts()
                    if (remaining.isNotEmpty()) {
                        switchAccount(remaining.first().email, onComplete)
                        refreshRememberedAccounts()
                        return@launch
                    } else {
                        AppDatabase.setActiveUserKey("guest")
                        prefs.isLoggedOut = true
                        prefs.isOfflineMode = false
                        _user.value = null
                        _authState.value = AuthState.Unauthenticated
                    }
                }
                refreshRememberedAccounts()
                onComplete?.invoke()
            } catch (e: Exception) {
                Log.e(TAG, "removeAccount error: ${e.message}", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * Safely links an offline profile to a Google account without wiping local financial data.
     * Preserves existing accounts, transactions, loans, and categories intact.
     */
    fun linkOfflineProfileToGoogle(
        claims: GoogleClaims,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val app = getApplication<Application>()
                val prefs = com.example.utils.AppPreferences(app)

                // 1. Export local guest data from guest database
                val guestDb = AppDatabase.getDatabaseForUser(app, viewModelScope, "guest")
                val guestBackupJson = com.example.utils.BackupService.generateBackupJsonObject(guestDb).toString()

                val cleanEmail = claims.email.trim().lowercase()
                // 2. Switch active database to this user
                AppDatabase.setActiveUserKey(cleanEmail)
                val userDb = AppDatabase.getDatabaseForUser(app, viewModelScope, cleanEmail)

                // 3. Restore/migrate guest records into user's database without duplicates
                val moved = com.example.utils.BackupService.restoreBackupJson(guestBackupJson, userDb, clearExisting = false)
                if (!moved.success) {
                    // Nothing was copied: stay on the offline profile, whose data is untouched
                    AppDatabase.setActiveUserKey("guest")
                    onComplete?.invoke(false, "Couldn't move your offline data to this account. ${moved.message}")
                    return@launch
                }

                // 4. Update authenticated profile
                val existingProfile = userDb.userProfileDao().getUserProfileOnce()
                val currentName = if (cleanEmail.isNotBlank()) {
                    GoogleAuthManager.formatEmailAsReadableName(cleanEmail)
                } else {
                    existingProfile?.name?.takeIf { it.isNotBlank() && it != "User" }
                        ?: claims.name.ifBlank { "User" }
                }

                val updatedProfile = (existingProfile ?: UserProfileEntity(id = 1)).copy(
                    email = cleanEmail,
                    name = currentName,
                    googleSub = claims.sub,
                    profilePictureUrl = claims.picture.ifBlank { existingProfile?.profilePictureUrl ?: "" },
                    emailVerified = true,
                    isOnboardingCompleted = true,
                    updatedAt = System.currentTimeMillis()
                )

                userDb.userProfileDao().insertOrUpdateProfile(updatedProfile)
                withContext(Dispatchers.IO) {
                    userDb.userProfileDao().updateOnboardingCompleted(true)
                    // Reset guest DB so future guest sessions start clean
                    com.example.data.local.DatabaseInitializer.purgeLegacyDemoData(guestDb)
                }

                val sessionToken = SecureTokenManager.generateSessionToken(cleanEmail)
                tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN, email = cleanEmail)

                tokenManager.saveUserSession(
                    userId = 1L,
                    googleSub = claims.sub.ifBlank { "google_${com.example.data.local.AppDatabase.sanitizeUserKey(cleanEmail)}" },
                    email = cleanEmail,
                    name = currentName,
                    profilePicture = claims.picture,
                    emailVerified = true,
                    sessionToken = sessionToken,
                    accessToken = SecureTokenManager.LOCAL_ONLY_TOKEN,
                    refreshToken = SecureTokenManager.LOCAL_ONLY_TOKEN
                )

                syncManager.loadInitialStatus()

                prefs.isLoggedOut = false
                prefs.isOfflineMode = false
                prefs.isOnboardingCompleted = true
                _user.value = buildLocalUser(updatedProfile)
                _authState.value = AuthState.Authenticated(isNewUser = false)
                onComplete?.invoke(true, null)
            } catch (e: Exception) {
                Log.e(TAG, "linkOfflineProfileToGoogle failed: ${e.message}", e)
                onComplete?.invoke(false, e.localizedMessage ?: "Failed to link profile")
            } finally {
                _isLoading.value = false
            }
        }
    }

    /** The profile "Delete account & wipe data" would erase right now, or null when that is not certain. */
    fun profileForDeletion(): ProfileDeletionPolicy.Target? = ProfileDeletionPolicy.activeProfile(
        sessionEmail = tokenManager.getUserEmail(),
        shownEmail = _user.value?.email,
        isOfflineMode = com.example.utils.AppPreferences(getApplication<Application>()).isOfflineMode,
        activeUserKey = AppDatabase.getActiveUserKey()
    )

    /** Why [confirmedProfile] must not be erased now, or null when it may. */
    fun deletionRefusal(confirmedProfile: ProfileDeletionPolicy.Target?): String? =
        ProfileDeletionPolicy.refusal(confirmedProfile, profileForDeletion())

    /**
     * Erases [confirmedProfile], the profile named on the confirmation dialog. It is re-checked against the open
     * profile here; if they differ or either is unknown, nothing is deleted and [onRefused] gets the reason.
     */
    fun deleteAccount(
        confirmedProfile: ProfileDeletionPolicy.Target?,
        onRefused: ((String) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        viewModelScope.launch {
            val refusal = deletionRefusal(confirmedProfile)
            if (refusal != null || confirmedProfile == null) {
                Log.w(TAG, "deleteAccount refused: the open profile is unknown or not the confirmed one")
                _notice.value = refusal ?: ProfileDeletionPolicy.NOT_SURE_WHICH_PROFILE
                onRefused?.invoke(refusal ?: ProfileDeletionPolicy.NOT_SURE_WHICH_PROFILE)
                return@launch
            }
            _isLoading.value = true
            val app = getApplication<Application>()
            val currentEmail = (confirmedProfile as? ProfileDeletionPolicy.Target.Account)?.email ?: ""
            // Only the confirmed profile's own database
            val userDb = AppDatabase.getDatabaseForUser(app, confirmedProfile.partitionKey)

            // Delete the server account too when this device holds a server session for it
            if (SecureTokenManager.isServerToken(tokenManager.getAccessToken()) &&
                tokenManager.getUserEmail()?.trim()?.lowercase() == currentEmail.ifBlank { null }) {
                withContext(Dispatchers.IO) {
                    try {
                        ApiClient.getAuthApi(app).deleteAccount()
                    } catch (e: Exception) {
                        android.util.Log.w("YosanDB", "Remote deleteAccount API call failed (offline or network error)")
                    }
                }
            }

            withContext(Dispatchers.IO) {
                try {
                    userDb.statementImportDao().deleteAllImports()
                    userDb.transactionDao().deleteAllTransactions()
                    userDb.loanDao().deleteAllLoans()
                    userDb.loanRepaymentDao().deleteAllRepayments()
                    userDb.companyExpenseDao().deleteAllCompanyExpenses()
                    userDb.accountDao().deleteAllAccounts()
                    userDb.categorizationRuleDao().deleteAllRules()
                    userDb.undoDao().clearUndoHistory()
                    userDb.syncDao().clearAllDeletedTransactions()
                    userDb.syncDao().deleteAllMetadata()
                    userDb.categoryDao().deleteAllCategories()
                    userDb.clearAllTables()
                } catch (e: Exception) {
                    android.util.Log.w("YosanDB", "Local database cleanup non-fatal failure", e)
                }
            }
            val prefs = com.example.utils.AppPreferences(app)
            if (currentEmail.isNotBlank()) {
                tokenManager.removeUserSession(currentEmail)
                prefs.removeRememberedAccount(currentEmail)
                prefs.setLoggedOutForUser(currentEmail, true)
                prefs.setOnboardingCompletedForUser(currentEmail, false)
            } else {
                tokenManager.clearActiveSession(preserveSavedSession = true)
                prefs.removeRememberedAccount("")
                prefs.isLoggedOut = true
            }
            tokenManager.clearDriveTokens()

            withContext(Dispatchers.IO) {
                try {
                    ProfileDeletionPolicy.deleteDatabaseFiles(app, confirmedProfile)
                } catch (e: Exception) {
                    android.util.Log.w("YosanDB", "Failed to delete database file", e)
                }
            }

            refreshRememberedAccounts()
            val remainingAccounts = prefs.getRememberedAccounts()
            if (remainingAccounts.isNotEmpty()) {
                val nextAccount = remainingAccounts.first()
                switchAccount(nextAccount.email) {
                    _isLoading.value = false
                    onComplete?.invoke()
                }
                return@launch
            } else {
                AppDatabase.setActiveUserKey("guest")
                com.example.features.notifications.NotificationCheckJobService.cancel(app)
                prefs.isLoggedOut = true
                prefs.isOfflineMode = false
                prefs.isOnboardingCompleted = false
                prefs.lastBankName = ""
                _user.value = null
                _isNewUser.value = true
                _isEmailVerified.value = false
                _authState.value = AuthState.Unauthenticated
                _driveStatus.value = DriveStatusResponse(isConnected = false)
                _isLoading.value = false
                onComplete?.invoke()
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    private fun startOtpCooldown(seconds: Int) {
        cooldownJob?.cancel()
        _otpCooldown.value = seconds
        cooldownJob = viewModelScope.launch {
            var remaining = seconds
            while (remaining > 0) {
                delay(1000L)
                remaining--
                _otpCooldown.value = remaining
            }
        }
    }

    /** The machine-readable "error" field of a server error body, e.g. GOOGLE_EMAIL_NOT_VERIFIED. */
    private fun parseErrorCode(jsonStr: String?): String? = try {
        if (jsonStr.isNullOrEmpty()) null else JSONObject(jsonStr).optString("error").takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun clearNotice() {
        _notice.value = null
    }

    private fun parseErrorMessage(jsonStr: String?): String? {
        if (jsonStr.isNullOrEmpty()) return null
        return try {
            val obj = JSONObject(jsonStr)
            obj.optString("message").takeIf { it.isNotBlank() }
                ?: obj.optString("msg").takeIf { it.isNotBlank() }
                ?: obj.optString("error_description").takeIf { it.isNotBlank() }
                ?: obj.optString("error").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildLocalUser(profile: UserProfileEntity): UserDto = UserDto(
        id = profile.id,
        googleSub = profile.googleSub.ifEmpty { "local_${profile.id}" },
        email = profile.email,
        name = profile.name.ifBlank { "User" },
        profilePictureUrl = profile.profilePictureUrl.takeIf { !it.isNullOrBlank() },
        emailVerified = profile.emailVerified,
        currencySymbol = profile.currencySymbol,
        isDriveConnected = tokenManager.isDriveConnected() || (_driveStatus.value?.isConnected == true),
        driveEmail = tokenManager.getDriveEmail() ?: _driveStatus.value?.driveEmail,
        lastBackupAt = _driveStatus.value?.lastBackupAt
    )

    fun decodeGoogleIdToken(idToken: String): GoogleClaims? = decodeGoogleIdTokenLocally(idToken)

    private fun formatReadableBackupTimestamp(rawDate: String?): String {
        if (rawDate.isNullOrBlank()) return java.text.SimpleDateFormat("dd MMM yyyy, hh:mm a", java.util.Locale.getDefault()).format(java.util.Date())
        return try {
            val clean = rawDate.substringBefore("Z").substringBefore(".")
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val date = sdf.parse(clean)
            if (date != null) {
                java.text.SimpleDateFormat("dd MMM yyyy, hh:mm a", java.util.Locale.getDefault()).format(date)
            } else rawDate
        } catch (_: Exception) {
            rawDate
        }
    }

    companion object {
        /** Longest the sign-in screen waits for the server before opening the account locally. */
        const val SERVER_SIGN_IN_TIMEOUT_MS = 20_000L

        fun decodeGoogleIdTokenLocally(idToken: String): GoogleClaims? {
            return try {
                val parts = idToken.split(".")
                if (parts.size < 2) return null
                val decoded = android.util.Base64.decode(
                    parts[1],
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
                )
                val json = JSONObject(String(decoded, Charsets.UTF_8))
                GoogleClaims(
                    sub = json.optString("sub", ""),
                    email = json.optString("email", ""),
                    name = json.optString("name", "").trim().takeIf { it.isNotBlank() && !it.contains("@") }
                        ?: "${json.optString("given_name", "")} ${json.optString("family_name", "")}".trim().takeIf { it.isNotBlank() }
                        ?: json.optString("preferred_username", "").takeIf { it.isNotBlank() }
                        ?: json.optString("nickname", "").takeIf { it.isNotBlank() }
                        ?: "",
                    picture = json.optString("picture", ""),
                    idToken = idToken
                )
            } catch (_: Exception) { null }
        }
    }
}

data class GoogleClaims(
    val sub: String,
    val email: String,
    val name: String,
    val picture: String,
    val idToken: String? = null
)
