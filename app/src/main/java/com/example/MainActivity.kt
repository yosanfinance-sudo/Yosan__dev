package com.example

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.MainContainerScreen
import com.example.ui.screens.GPayLockScreen
import com.example.features.auth.OnboardingScreen
import com.example.ui.theme.FinanceManagerTheme
import com.example.features.auth.AuthViewModel
import com.example.features.auth.AuthState
import com.example.features.auth.BiometricAuthManager
import com.example.features.transactions.FinanceViewModel
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import com.example.ui.screens.LaunchAnimationScreen
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.utils.AppPreferences
import com.example.utils.SecureTokenManager
import com.example.data.remote.ApiClient

private enum class RootScreenState {
    SPLASH,
    LOCKED,
    MAIN,
    ONBOARDING_LOGIN
}

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Adaptive Display Refresh Rate Engine (120Hz scroll/nav, 60Hz idle, battery saver aware)
        com.example.utils.AdaptiveRefreshRateManager.init(this)

        // Silently wake up Render backend in background if cold-started
        ApiClient.prewarmBackend(applicationContext)

        // A new phone checks a typed backup PIN against the account's newest backup
        com.example.utils.BackupPinStore.latestBackupLoader = { ctx -> com.example.features.sync.LatestBackupLoader.load(ctx) }

        // Schedule background periodic update checks so notification pops automatically when an update is sent
        com.example.features.updater.UpdateCheckJobService.schedulePeriodicCheck(applicationContext)
        com.example.features.updater.UpdateCheckJobService.scheduleAlarmCheck(applicationContext)

        // Notification channels, hourly reminder/summary checks, and routing of a tapped notification
        com.example.features.notifications.YosanNotifier.ensureChannels(applicationContext)
        com.example.features.notifications.YosanNotifier.clearSamples(applicationContext)
        com.example.features.notifications.NotificationCheckJobService.schedule(applicationContext)
        com.example.features.notifications.NotificationRouter.handle(intent)

        val appPreferences = AppPreferences(applicationContext)
        val tokenManager = SecureTokenManager(applicationContext)
        val biometricAuthManager = BiometricAuthManager(applicationContext)

        setContent {
            val authViewModel: AuthViewModel = viewModel()

            val authState by authViewModel.authState.collectAsState()
            val authUser by authViewModel.user.collectAsState()

            // Sign-in information such as "signed in on this device only" or "online session ended"
            val authNotice by authViewModel.notice.collectAsState()
            LaunchedEffect(authNotice) {
                authNotice?.let {
                    android.widget.Toast.makeText(this@MainActivity, it, android.widget.Toast.LENGTH_LONG).show()
                    authViewModel.clearNotice()
                }
            }
            val isAuthenticated = authState is AuthState.Authenticated

            val preloadedEmail = remember {
                val email = tokenManager.getUserEmail()?.trim()?.lowercase()
                val isExplicitlyLoggedOut = if (!email.isNullOrBlank()) {
                    appPreferences.isLoggedOutForUser(email)
                } else {
                    appPreferences.isLoggedOut
                }
                if (!isExplicitlyLoggedOut && !email.isNullOrBlank()) email else null
            }

            // Multi-user Database Partition Key: Each user/guest has their own isolated ViewModel & Room DB
            val currentEmail = authUser?.email?.trim()?.lowercase() ?: preloadedEmail
            val isUserAuthenticated = isAuthenticated || (preloadedEmail != null && authState !is AuthState.Unauthenticated)
            val activeUserKey = if (isUserAuthenticated && !currentEmail.isNullOrBlank() && !appPreferences.isLoggedOutForUser(currentEmail)) {
                com.example.data.local.AppDatabase.sanitizeUserKey(currentEmail)
            } else {
                "guest"
            }

            // Explicitly sync AppDatabase partition key synchronously before ViewModel resolution
            com.example.data.local.AppDatabase.setActiveUserKey(activeUserKey)

            val financeViewModel: FinanceViewModel = viewModel(key = "finance_vm_$activeUserKey")

            // Keep Adaptive Refresh Rate preference synced with active user profile
            LaunchedEffect(currentEmail) {
                com.example.utils.AdaptiveRefreshRateManager.loadUserPreference(applicationContext, currentEmail)
            }

            val userProfile by financeViewModel.userProfile.collectAsState()
            val allTransactions by financeViewModel.allTransactions.collectAsState()
            val userAccounts by financeViewModel.accounts.collectAsState()

            val isBiometricEnabled = userProfile?.isBiometricEnabled ?: appPreferences.isBiometricEnabledForUser(currentEmail)

            // Cold-start launch animation state
            var isSplashActive by rememberSaveable { mutableStateOf(true) }

            // GPay-Style Security Gatekeeper state
            var isAppLocked by remember {
                val lockOn = appPreferences.isBiometricEnabledForUser(currentEmail)
                val mustLock = lockOn && com.example.features.auth.AppLockSession.shouldLockOnLaunch(
                    userKey = activeUserKey,
                    timeoutSeconds = appPreferences.getAppLockTimeoutForUser(currentEmail),
                    backgroundAt = appPreferences.appLockBackgroundAt
                )
                // Opened within the timeout: count as unlocked so the lock gate below doesn't lock either
                if (lockOn && !mustLock) com.example.features.auth.AppLockSession.markUnlocked(activeUserKey)
                mutableStateOf(mustLock)
            }
            var lockErrorMessage by remember { mutableStateOf<String?>(null) }
            var lastPauseTimestamp by remember { mutableLongStateOf(0L) }

            // Keep AppPreferences synchronized with Room UserProfile updates
            LaunchedEffect(userProfile, activeUserKey) {
                userProfile?.let { profile ->
                    val effectiveEmail = profile.email.ifBlank { currentEmail }
                    if (profile.isOnboardingCompleted && !appPreferences.isLoggedOutForUser(effectiveEmail)) {
                        appPreferences.setOnboardingCompletedForUser(effectiveEmail, true)
                    }
                    appPreferences.setBiometricEnabledForUser(effectiveEmail, profile.isBiometricEnabled)
                }
            }

            // VAPT Hardening: Screen scraping / task switcher snapshot prevention
            LaunchedEffect(userProfile?.isPrivacyBlurEnabled) {
                val shouldSecure = userProfile?.isPrivacyBlurEnabled ?: true
                if (shouldSecure) {
                    window.setFlags(
                        android.view.WindowManager.LayoutParams.FLAG_SECURE,
                        android.view.WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            // Notification permission is asked once after onboarding (MainContainerScreen) or from Settings > Notifications

            val keyguardManager = remember { getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager }

            var isAuthenticatingScreenLock by remember { mutableStateOf(false) }
            var isPinUnlockPreferred by remember { mutableStateOf(false) }
            var lastUnlockTimestamp by remember { mutableLongStateOf(0L) }

            val deviceCredentialLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                contract = androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
            ) { result ->
                isAuthenticatingScreenLock = false
                if (result.resultCode == android.app.Activity.RESULT_OK) {
                    com.example.features.auth.AppLockSession.markUnlocked(com.example.data.local.AppDatabase.getActiveUserKey())
                    isAppLocked = false
                    lockErrorMessage = null
                    isPinUnlockPreferred = false
                    lastUnlockTimestamp = System.currentTimeMillis()
                    lastPauseTimestamp = 0L
                } else {
                    lockErrorMessage = "PIN/Pattern authentication was cancelled."
                }
            }

            // Dedicated prompt for Biometric (Fingerprint / Face) matching the proven working method
            val triggerBiometricUnlock = remember {
                {
                    lockErrorMessage = null
                    isAuthenticatingScreenLock = true
                    val started = biometricAuthManager.authenticateBiometric(
                        activity = this@MainActivity,
                        title = "Unlock Yosan",
                        subtitle = "Verify your fingerprint or face to continue",
                        onSuccess = {
                            com.example.features.auth.AppLockSession.markUnlocked(com.example.data.local.AppDatabase.getActiveUserKey())
                            isAuthenticatingScreenLock = false
                            isAppLocked = false
                            isPinUnlockPreferred = false
                            lockErrorMessage = null
                            lastUnlockTimestamp = System.currentTimeMillis()
                            lastPauseTimestamp = 0L
                        },
                        onError = { errorCode, errString ->
                            isAuthenticatingScreenLock = false
                            if (errorCode != androidx.biometric.BiometricPrompt.ERROR_USER_CANCELED &&
                                errorCode != androidx.biometric.BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                                lockErrorMessage = errString
                            }
                        },
                        onFailed = {
                            lockErrorMessage = "Biometric not recognized. Try again or use PIN."
                        }
                    )
                    // Not resumed yet: no prompt and no callback will come, so don't wait for one
                    if (!started) isAuthenticatingScreenLock = false
                }
            }

            // Dedicated prompt for Device Credential (PIN / Pattern / Password)
            val triggerPinUnlock = remember {
                {
                    lockErrorMessage = null
                    isPinUnlockPreferred = true
                    isAuthenticatingScreenLock = true
                    val started = biometricAuthManager.authenticatePin(
                        activity = this@MainActivity,
                        title = "Unlock Yosan",
                        subtitle = "Enter your phone PIN, pattern, or password",
                        onSuccess = {
                            com.example.features.auth.AppLockSession.markUnlocked(com.example.data.local.AppDatabase.getActiveUserKey())
                            isAuthenticatingScreenLock = false
                            isAppLocked = false
                            isPinUnlockPreferred = false
                            lockErrorMessage = null
                            lastUnlockTimestamp = System.currentTimeMillis()
                            lastPauseTimestamp = 0L
                        },
                        onError = { errorCode, errString ->
                            isAuthenticatingScreenLock = false
                            if (errorCode != androidx.biometric.BiometricPrompt.ERROR_USER_CANCELED &&
                                errorCode != androidx.biometric.BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                                lockErrorMessage = errString
                            }
                        },
                        onFailed = {
                            lockErrorMessage = "PIN/Password incorrect. Try again."
                        },
                        fallbackLauncher = { intent ->
                            deviceCredentialLauncher.launch(intent)
                        }
                    )
                    if (!started) isAuthenticatingScreenLock = false
                }
            }

            // Automatically challenge user with biometric prompt when app is in locked state (unless PIN mode was selected or splash is active)
            var isActivityResumed by remember { mutableStateOf(false) }
            LaunchedEffect(isAppLocked, isBiometricEnabled, isAuthenticated, isPinUnlockPreferred, isSplashActive, isActivityResumed) {
                if (isActivityResumed && !isSplashActive && isAppLocked && isBiometricEnabled && isAuthenticated && !isAuthenticatingScreenLock && !isPinUnlockPreferred) {
                    kotlinx.coroutines.delay(100)
                    triggerBiometricUnlock()
                }
            }

            var lastResumeSyncTimestamp by remember { mutableLongStateOf(0L) }
            // Background Auto-lock Watcher with grace period & external intent immunity
            val lifecycleOwner = LocalLifecycleOwner.current
            val latestBiometricEnabled by rememberUpdatedState(isBiometricEnabled)
            val latestAuthenticated by rememberUpdatedState(isAuthenticated)
            val latestEmail by rememberUpdatedState(currentEmail)
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    val isBiometricEnabled = latestBiometricEnabled
                    val isAuthenticated = latestAuthenticated
                    val currentEmail = latestEmail
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> isActivityResumed = true
                        Lifecycle.Event.ON_PAUSE -> isActivityResumed = false
                        Lifecycle.Event.ON_STOP -> {
                            // A fingerprint prompt (e.g. for switching account) can stop the activity on some phones.
                            // Rotation / theme changes stop it too, but the user hasn't left the app.
                            if (!isChangingConfigurations && !isAuthenticatingScreenLock && !com.example.features.auth.AppLockSession.isWithinPromptGrace()) {
                                val now = System.currentTimeMillis()
                                if (now - lastUnlockTimestamp > 3000L) {
                                    lastPauseTimestamp = now
                                    if (!appPreferences.isExternalIntentActive) appPreferences.appLockBackgroundAt = now
                                    val userTimeout = appPreferences.getAppLockTimeoutForUser(currentEmail)
                                    if (userTimeout == 0 && isBiometricEnabled && isAuthenticated && !appPreferences.isExternalIntentActive) {
                                        com.example.features.auth.AppLockSession.relock()
                                        isAppLocked = true
                                        isPinUnlockPreferred = false
                                    }
                                }
                            }
                            // Schedule background check for updates after app is minimized
                            com.example.features.updater.UpdateCheckJobService.scheduleOneOffCheck(applicationContext, 8_000L)
                        }
                        Lifecycle.Event.ON_START -> {
                            // Survives the screen being rebuilt: the time the user left, if this screen didn't see it
                            if (lastPauseTimestamp == 0L) lastPauseTimestamp = appPreferences.appLockBackgroundAt
                            appPreferences.appLockBackgroundAt = 0L
                            if (isBiometricEnabled && isAuthenticated) {
                                val now = System.currentTimeMillis()
                                if (now - lastUnlockTimestamp < 3000L) {
                                    // User unlocked within grace window (e.g. system dialog dismiss cycle); do not re-lock
                                    lastPauseTimestamp = 0L
                                } else if (isAuthenticatingScreenLock) {
                                    // Awaiting credential result; don't re-lock
                                } else if (com.example.features.auth.AppLockSession.isWithinPromptGrace(now)) {
                                    // Returning from a fingerprint prompt (account switch), not from another app
                                    lastPauseTimestamp = 0L
                                } else if (appPreferences.isExternalIntentActive) {
                                    // User returned from an intentional file picker / share sheet
                                    appPreferences.isExternalIntentActive = false
                                    lastPauseTimestamp = 0L
                                } else {
                                    val userTimeout = appPreferences.getAppLockTimeoutForUser(currentEmail)
                                    if (userTimeout == 0) {
                                        // "Immediately" timeout: always lock if the app was stopped/backgrounded
                                        if (lastPauseTimestamp > 0L) {
                                            com.example.features.auth.AppLockSession.relock()
                                            isAppLocked = true
                                            isPinUnlockPreferred = false
                                            lastPauseTimestamp = 0L
                                        }
                                    } else {
                                        val timeoutMillis = userTimeout * 1000L
                                        val elapsed = now - lastPauseTimestamp
                                        if (lastPauseTimestamp > 0L && elapsed >= timeoutMillis) {
                                            com.example.features.auth.AppLockSession.relock()
                                            isAppLocked = true
                                            isPinUnlockPreferred = false
                                            lastPauseTimestamp = 0L
                                        }
                                    }
                                }
                            }
                            // Multi-device sync: check if newer backup exists on Google Drive with 5-minute cooldown
                            if (isAuthenticated) {
                                val now = System.currentTimeMillis()
                                if (now - lastResumeSyncTimestamp >= 5 * 60 * 1000L) {
                                    lastResumeSyncTimestamp = now
                                    authViewModel.syncWithDriveIfNewer()
                                }
                            }
                        }
                        else -> {}
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

// 30-second continuous polling loop removed to prevent battery drain and API quota throttling

            val currentThemeMode by financeViewModel.themeMode.collectAsState()

            FinanceManagerTheme(themeMode = currentThemeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    com.example.features.settings.BackupPinPromptHost()
                    val isUserOnboardingDone = !appPreferences.isLoggedOut && (
                        if (!currentEmail.isNullOrBlank()) {
                            appPreferences.isOnboardingCompletedForUser(currentEmail)
                        } else {
                            appPreferences.isOfflineMode && appPreferences.isOnboardingCompletedForUser("guest")
                        }
                    )

                    // Signing in, a Drive restore or an account switch must not skip the app lock
                    LaunchedEffect(isSplashActive, isUserAuthenticated, isUserOnboardingDone, isBiometricEnabled, activeUserKey) {
                        if (isSplashActive || !isUserAuthenticated || !isUserOnboardingDone) return@LaunchedEffect
                        if (!isBiometricEnabled) {
                            com.example.features.auth.AppLockSession.markUnlocked(activeUserKey)
                        } else if (com.example.features.auth.AppLockSession.mustLock(isBiometricEnabled, isUserAuthenticated, activeUserKey) && !isAppLocked) {
                            isAppLocked = true
                            isPinUnlockPreferred = false
                        }
                    }

                    val targetScreen = when {
                        isSplashActive -> RootScreenState.SPLASH
                        isAppLocked && isBiometricEnabled && isUserAuthenticated -> RootScreenState.LOCKED
                        isUserAuthenticated && isUserOnboardingDone -> RootScreenState.MAIN
                        else -> RootScreenState.ONBOARDING_LOGIN
                    }

                    AnimatedContent(
                        targetState = targetScreen,
                        transitionSpec = {
                            (fadeIn(animationSpec = tween(320, easing = FastOutSlowInEasing)) +
                             scaleIn(initialScale = 0.98f, animationSpec = tween(320, easing = FastOutSlowInEasing)))
                                .togetherWith(
                                    fadeOut(animationSpec = tween(240, easing = FastOutSlowInEasing))
                                )
                                .using(SizeTransform(clip = false))
                        },
                        label = "RootScreenTransition"
                    ) { screenState ->
                        when (screenState) {
                            RootScreenState.SPLASH -> {
                                LaunchAnimationScreen(
                                    onAnimationFinished = {
                                        isSplashActive = false
                                    }
                                )
                            }
                            RootScreenState.LOCKED -> {
                                GPayLockScreen(
                                    userName = userProfile?.name ?: "User",
                                    errorMessage = lockErrorMessage,
                                    onFingerprintClick = {
                                        isPinUnlockPreferred = false
                                        triggerBiometricUnlock()
                                    },
                                    onPinPatternClick = triggerPinUnlock,
                                    onExitApp = { finishAffinity() },
                                    isPinMode = isPinUnlockPreferred,
                                    onTogglePinMode = { isPinUnlockPreferred = it }
                                )
                            }
                            RootScreenState.MAIN -> {
                                key(activeUserKey) {
                                    MainContainerScreen(
                                        viewModel = financeViewModel,
                                        authViewModel = authViewModel
                                    )
                                }
                            }
                            RootScreenState.ONBOARDING_LOGIN -> {
                                OnboardingScreen(
                                    authViewModel = authViewModel,
                                    financeViewModel = financeViewModel,
                                    initialStep = 1,
                                    onComplete = {
                                        val email = currentEmail ?: authViewModel.user.value?.email ?: "guest"
                                        appPreferences.setOnboardingCompletedForUser(email, true)
                                        appPreferences.setLoggedOutForUser(email, false)
                                        appPreferences.isOnboardingCompleted = true
                                        authViewModel.completeOnboarding()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTask: a notification tapped while the app is open arrives here, not in onCreate
        com.example.features.notifications.NotificationRouter.handle(intent)
        if (intent.getBooleanExtra("EXTRA_OPEN_UPDATE_DIALOG", false)) {
            intent.removeExtra("EXTRA_OPEN_UPDATE_DIALOG")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        com.example.utils.AdaptiveRefreshRateManager.destroy()
    }
}
