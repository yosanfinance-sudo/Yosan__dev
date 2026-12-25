package com.example.utils

import android.content.Context
import android.content.SharedPreferences

import org.json.JSONArray
import org.json.JSONObject

data class RememberedAccount(
    val email: String,
    val name: String,
    val profilePicture: String = "",
    val googleSub: String = "",
    val bankName: String = "",
    val lastUsedTimestamp: Long = System.currentTimeMillis(),
    val sessionToken: String = ""
)

class AppPreferences(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isMessageTrackingEnabled: Boolean
        get() = prefs.getBoolean("key_message_tracking_enabled", false)
        set(value) {
            prefs.edit().putBoolean("key_message_tracking_enabled", value).apply()
        }

    var messageTrackingMode: String
        get() = prefs.getString("key_message_tracking_mode", "DUAL") ?: "DUAL"
        set(value) {
            prefs.edit().putString("key_message_tracking_mode", value).apply()
        }

    var messageTrackingDaysBack: Int
        get() = prefs.getInt("key_message_tracking_days_back", 30)
        set(value) {
            prefs.edit().putInt("key_message_tracking_days_back", value).apply()
        }

    var isOnboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, value).apply()
        }

    fun isOnboardingCompletedForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        return prefs.getBoolean("${KEY_ONBOARDING_COMPLETED}_$userKey", false) || (userEmail.isNullOrBlank() && isOnboardingCompleted)
    }

    fun setOnboardingCompletedForUser(userEmail: String?, completed: Boolean) {
        val editor = prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed)
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        editor.putBoolean("${KEY_ONBOARDING_COMPLETED}_$userKey", completed)
        editor.apply()
    }

    /** Whether the one-time "confirm your Google account" step was already offered for this profile. */
    fun isAccountUpgradePrompted(userEmail: String): Boolean =
        prefs.getBoolean("account_upgrade_prompted_${com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)}", false)

    fun setAccountUpgradePrompted(userEmail: String) {
        prefs.edit().putBoolean("account_upgrade_prompted_${com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)}", true).apply()
    }

    var isDarkMode: Boolean?
        get() {
            return if (prefs.contains(KEY_DARK_MODE)) {
                prefs.getBoolean(KEY_DARK_MODE, false)
            } else {
                null
            }
        }
        set(value) {
            if (value != null) {
                prefs.edit().putBoolean(KEY_DARK_MODE, value).apply()
            } else {
                prefs.edit().remove(KEY_DARK_MODE).apply()
            }
        }

    fun isDarkModeForUser(userEmail: String?): Boolean? {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_DARK_MODE}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, false)
        } else {
            isDarkMode
        }
    }

    fun setDarkModeForUser(userEmail: String?, isDark: Boolean?) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_DARK_MODE}_$userKey"
        val editor = prefs.edit()
        if (isDark != null) {
            editor.putBoolean(perUserKey, isDark)
            editor.putBoolean(KEY_DARK_MODE, isDark)
        } else {
            editor.remove(perUserKey)
            editor.remove(KEY_DARK_MODE)
        }
        editor.apply()
    }

    var isBiometricEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, value).apply()

    fun isBiometricEnabledForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        return if (prefs.contains("${KEY_BIOMETRIC_ENABLED}_$userKey")) {
            prefs.getBoolean("${KEY_BIOMETRIC_ENABLED}_$userKey", false)
        } else {
            false
        }
    }

    fun setBiometricEnabledForUser(userEmail: String?, enabled: Boolean) {
        val editor = prefs.edit()
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        editor.putBoolean("${KEY_BIOMETRIC_ENABLED}_$userKey", enabled)
        editor.putBoolean(KEY_BIOMETRIC_ENABLED, enabled)
        editor.apply()
    }

    var appLockTimeoutSeconds: Int
        get() = prefs.getInt(KEY_APP_LOCK_TIMEOUT_SECONDS, 30)
        set(value) = prefs.edit().putInt(KEY_APP_LOCK_TIMEOUT_SECONDS, value).apply()

    /** When the user last left the app (0 while it's open); kept so the auto-lock timeout survives Android recreating or killing the app. */
    var appLockBackgroundAt: Long
        get() = prefs.getLong("app_lock_background_at", 0L)
        set(value) = prefs.edit().putLong("app_lock_background_at", value).apply()

    fun getAppLockTimeoutForUser(userEmail: String?): Int {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        return if (prefs.contains("${KEY_APP_LOCK_TIMEOUT_SECONDS}_$userKey")) {
            prefs.getInt("${KEY_APP_LOCK_TIMEOUT_SECONDS}_$userKey", 30)
        } else {
            appLockTimeoutSeconds
        }
    }

    fun setAppLockTimeoutForUser(userEmail: String?, seconds: Int) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putInt("${KEY_APP_LOCK_TIMEOUT_SECONDS}_$userKey", seconds)
            .putInt(KEY_APP_LOCK_TIMEOUT_SECONDS, seconds)
            .apply()
    }

    /**
     * True for a short while after the app opens a picker, share sheet or Google sign-in, so
     * returning from it doesn't re-lock. Time-limited: a picker that is cancelled without the app
     * being stopped, or abandoned, must not leave the lock skipped later.
     */
    var isExternalIntentActive: Boolean
        get() {
            val startedAt = prefs.getLong(KEY_EXTERNAL_INTENT_STARTED_AT, 0L)
            return startedAt > 0L && System.currentTimeMillis() - startedAt in 0 until EXTERNAL_INTENT_GRACE_MS
        }
        set(value) = prefs.edit()
            .putLong(KEY_EXTERNAL_INTENT_STARTED_AT, if (value) System.currentTimeMillis() else 0L)
            .remove(KEY_EXTERNAL_INTENT_ACTIVE)
            .apply()

    var isProductTourCompleted: Boolean
        get() = prefs.getBoolean(KEY_PRODUCT_TOUR_COMPLETED, false)
        set(value) = prefs.edit().putBoolean(KEY_PRODUCT_TOUR_COMPLETED, value).apply()

    fun isProductTourCompletedForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_PRODUCT_TOUR_COMPLETED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, false)
        } else {
            isProductTourCompleted
        }
    }

    fun setProductTourCompletedForUser(userEmail: String?, completed: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_PRODUCT_TOUR_COMPLETED}_$userKey", completed)
            .putBoolean(KEY_PRODUCT_TOUR_COMPLETED, completed)
            .apply()
    }

    fun isSectionTourCompleted(section: String, userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val key = "section_tour_${section}_$userKey"
        return if (prefs.contains(key)) {
            prefs.getBoolean(key, false)
        } else {
            isProductTourCompletedForUser(userEmail)
        }
    }

    fun setSectionTourCompleted(section: String, userEmail: String?, completed: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val key = "section_tour_${section}_$userKey"
        prefs.edit().putBoolean(key, completed).apply()
    }

    var isIntroNoteDismissed: Boolean
        get() = prefs.getBoolean(KEY_INTRO_NOTE_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_INTRO_NOTE_DISMISSED, value).apply()

    /** The intro sound had its one chance to play, on the first launch. */
    var isLaunchSoundHandled: Boolean
        get() = prefs.getBoolean(KEY_LAUNCH_SOUND_HANDLED, false)
        set(value) = prefs.edit().putBoolean(KEY_LAUNCH_SOUND_HANDLED, value).apply()

    fun isIntroNoteDismissedForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_INTRO_NOTE_DISMISSED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, false)
        } else {
            isIntroNoteDismissed
        }
    }

    fun setIntroNoteDismissedForUser(userEmail: String?, dismissed: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_INTRO_NOTE_DISMISSED}_$userKey", dismissed)
            .putBoolean(KEY_INTRO_NOTE_DISMISSED, dismissed)
            .apply()
    }

    var isWalkthroughCompleted: Boolean
        get() = prefs.getBoolean(KEY_WALKTHROUGH_COMPLETED, false)
        set(value) = prefs.edit().putBoolean(KEY_WALKTHROUGH_COMPLETED, value).apply()

    fun isWalkthroughCompletedForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_WALKTHROUGH_COMPLETED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, false)
        } else {
            isWalkthroughCompleted
        }
    }

    fun setWalkthroughCompletedForUser(userEmail: String?, completed: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_WALKTHROUGH_COMPLETED}_$userKey", completed)
            .putBoolean(KEY_WALKTHROUGH_COMPLETED, completed)
            .apply()
    }

    var isAutoCheckUpdatesEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()

    /** When an update check last succeeded, so background checks don't repeat it too soon. */
    var lastUpdateCheckAt: Long
        get() = prefs.getLong("last_update_check_at", 0L)
        set(value) = prefs.edit().putLong("last_update_check_at", value).apply()

    var lastNotifiedUpdateVersion: String?
        get() = prefs.getString("last_notified_update_version", null)
        set(value) = prefs.edit().putString("last_notified_update_version", value).apply()

    var isBackupEncryptionEnabled: Boolean
        get() = prefs.getBoolean(KEY_BACKUP_ENCRYPTION_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_BACKUP_ENCRYPTION_ENABLED, value).apply()

    fun isBackupEncryptionEnabledForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_BACKUP_ENCRYPTION_ENABLED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, false)
        } else {
            isBackupEncryptionEnabled
        }
    }

    fun setBackupEncryptionEnabledForUser(userEmail: String?, enabled: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_BACKUP_ENCRYPTION_ENABLED}_$userKey", enabled)
            .putBoolean(KEY_BACKUP_ENCRYPTION_ENABLED, enabled)
            .apply()
    }

    var isHapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_FEEDBACK_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_FEEDBACK_ENABLED, value).apply()

    fun isHapticFeedbackEnabledForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_HAPTIC_FEEDBACK_ENABLED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, true)
        } else {
            isHapticFeedbackEnabled
        }
    }

    fun setHapticFeedbackEnabledForUser(userEmail: String?, enabled: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_HAPTIC_FEEDBACK_ENABLED}_$userKey", enabled)
            .putBoolean(KEY_HAPTIC_FEEDBACK_ENABLED, enabled)
            .apply()
    }

    var isFloatingEffectEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_EFFECT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_EFFECT_ENABLED, value).apply()

    fun isFloatingEffectEnabledForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_FLOATING_EFFECT_ENABLED}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getBoolean(perUserKey, true)
        } else {
            isFloatingEffectEnabled
        }
    }

    fun setFloatingEffectEnabledForUser(userEmail: String?, enabled: Boolean) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putBoolean("${KEY_FLOATING_EFFECT_ENABLED}_$userKey", enabled)
            .putBoolean(KEY_FLOATING_EFFECT_ENABLED, enabled)
            .apply()
    }

    var refreshRateMode: String
        get() = prefs.getString(KEY_REFRESH_RATE_MODE, "ADAPTIVE") ?: "ADAPTIVE"
        set(value) = prefs.edit().putString(KEY_REFRESH_RATE_MODE, value).apply()

    fun getRefreshRateModeForUser(userEmail: String?): String {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_REFRESH_RATE_MODE}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getString(perUserKey, "ADAPTIVE") ?: "ADAPTIVE"
        } else {
            refreshRateMode
        }
    }

    fun setRefreshRateModeForUser(userEmail: String?, mode: String) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_REFRESH_RATE_MODE}_$userKey"
        prefs.edit()
            .putString(perUserKey, mode)
            .putString(KEY_REFRESH_RATE_MODE, mode)
            .apply()
    }

    var backupPassphrase: String?
        get() {
            // First check hardware-backed encrypted storage
            try {
                val secure = SecureTokenManager(context).getBackupPassphrase()
                if (!secure.isNullOrBlank()) return secure
            } catch (_: Exception) {}

            // Migrate legacy plaintext entry if present, then purge from unencrypted XML
            val legacy = prefs.getString(KEY_BACKUP_PASSPHRASE, null)
            if (!legacy.isNullOrBlank()) {
                try {
                    SecureTokenManager(context).saveBackupPassphrase(legacy)
                    prefs.edit().remove(KEY_BACKUP_PASSPHRASE).apply()
                } catch (_: Exception) {}
                return legacy
            }
            return null
        }
        set(value) {
            try {
                SecureTokenManager(context).saveBackupPassphrase(value)
            } catch (_: Exception) {}
            // Ensure no plaintext passphrase persists in SharedPreferences XML
            prefs.edit().remove(KEY_BACKUP_PASSPHRASE).apply()
        }

    fun getBackupPassphraseForUser(userEmail: String?): String? {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        return try {
            SecureTokenManager(context).getBackupPassphraseForUser(userKey)
        } catch (_: Exception) {
            backupPassphrase
        }
    }

    fun setBackupPassphraseForUser(userEmail: String?, passphrase: String?) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        try {
            SecureTokenManager(context).saveBackupPassphraseForUser(userKey, passphrase)
        } catch (_: Exception) {}
    }

    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, "SYSTEM") ?: "SYSTEM"
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    fun getThemeModeForUser(userEmail: String?): String {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_THEME_MODE}_$userKey"
        return if (prefs.contains(perUserKey)) {
            prefs.getString(perUserKey, "SYSTEM") ?: "SYSTEM"
        } else {
            themeMode
        }
    }

    fun setThemeModeForUser(userEmail: String?, mode: String) {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit()
            .putString("${KEY_THEME_MODE}_$userKey", mode)
            .putString(KEY_THEME_MODE, mode)
            .apply()
    }

    var isLoggedOut: Boolean
        get() = prefs.getBoolean(KEY_IS_LOGGED_OUT, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_LOGGED_OUT, value).apply()

    fun isLoggedOutForUser(userEmail: String?): Boolean {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        return if (prefs.contains("${KEY_IS_LOGGED_OUT}_$userKey")) {
            prefs.getBoolean("${KEY_IS_LOGGED_OUT}_$userKey", false)
        } else {
            isLoggedOut
        }
    }

    fun setLoggedOutForUser(userEmail: String?, loggedOut: Boolean) {
        val editor = prefs.edit()
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        editor.putBoolean("${KEY_IS_LOGGED_OUT}_$userKey", loggedOut)
        editor.putBoolean(KEY_IS_LOGGED_OUT, loggedOut)
        editor.apply()
    }

    var isOfflineMode: Boolean
        get() = prefs.getBoolean(KEY_IS_OFFLINE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_OFFLINE_MODE, value).apply()

    var lastUserEmail: String
        get() = prefs.getString(KEY_LAST_USER_EMAIL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_USER_EMAIL, value).apply()

    var lastUserName: String
        get() = prefs.getString(KEY_LAST_USER_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_USER_NAME, value).apply()

    var lastUserProfilePic: String
        get() = prefs.getString(KEY_LAST_USER_PROFILE_PIC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_USER_PROFILE_PIC, value).apply()

    var lastBankName: String
        get() = prefs.getString(KEY_LAST_BANK_NAME, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            prefs.edit().putString(KEY_LAST_BANK_NAME, trimmed).apply()
            if (trimmed.isNotBlank()) {
                val currentList = getRememberedAccounts().toMutableList()
                val targetEmail = lastUserEmail.trim()
                val targetSub = lastGoogleSub.trim()
                val index = currentList.indexOfFirst {
                    (targetEmail.isNotBlank() && it.email.equals(targetEmail, ignoreCase = true)) ||
                    (targetSub.isNotBlank() && it.googleSub == targetSub)
                }
                if (index in currentList.indices) {
                    val old = currentList[index]
                    currentList[index] = old.copy(
                        bankName = trimmed,
                        lastUsedTimestamp = System.currentTimeMillis()
                    )
                    persistRememberedAccounts(currentList)
                }
            }
        }

    var lastGoogleSub: String
        get() = prefs.getString(KEY_LAST_GOOGLE_SUB, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_GOOGLE_SUB, value).apply()

    val hasPreviousAccountOnDevice: Boolean
        get() = getRememberedAccounts().isNotEmpty() ||
                lastUserEmail.isNotBlank() ||
                lastUserName.isNotBlank() ||
                lastBankName.isNotBlank()

    private fun persistRememberedAccounts(list: List<RememberedAccount>) {
        try {
            val array = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("email", item.email)
                    put("name", item.name)
                    put("profilePicture", item.profilePicture)
                    put("googleSub", item.googleSub)
                    put("bankName", item.bankName)
                    put("lastUsedTimestamp", item.lastUsedTimestamp)
                    put("sessionToken", item.sessionToken)
                }
                array.put(obj)
            }
            prefs.edit().putString(KEY_REMEMBERED_ACCOUNTS, array.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun isOfflineAccount(email: String): Boolean {
        val clean = email.trim().lowercase()
        return clean.isBlank() || clean == "offline" || clean == "guest"
    }

    private fun isSameAccount(a: RememberedAccount, b: RememberedAccount): Boolean {
        val aOffline = isOfflineAccount(a.email)
        val bOffline = isOfflineAccount(b.email)
        return when {
            aOffline && bOffline -> true
            !aOffline && !bOffline -> {
                (a.email.isNotBlank() && a.email.trim().equals(b.email.trim(), ignoreCase = true)) ||
                (a.googleSub.isNotBlank() && a.googleSub == b.googleSub)
            }
            else -> false
        }
    }

    fun getRememberedAccounts(): List<RememberedAccount> {
        val jsonStr = prefs.getString(KEY_REMEMBERED_ACCOUNTS, null)
        val list = mutableListOf<RememberedAccount>()
        if (!jsonStr.isNullOrBlank()) {
            try {
                val array = JSONArray(jsonStr)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val email = obj.optString("email", "").trim()
                    val name = obj.optString("name", "").trim()
                    if (email.isNotBlank() || name.isNotBlank()) {
                        list.add(
                            RememberedAccount(
                                email = email,
                                name = name,
                                profilePicture = obj.optString("profilePicture", ""),
                                googleSub = obj.optString("googleSub", ""),
                                bankName = obj.optString("bankName", ""),
                                lastUsedTimestamp = obj.optLong("lastUsedTimestamp", System.currentTimeMillis()),
                                sessionToken = obj.optString("sessionToken", "")
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }

        // Migrate legacy scalar fields if present and not in list
        if (list.isEmpty() && (lastUserEmail.isNotBlank() || lastUserName.isNotBlank() || lastBankName.isNotBlank())) {
            val legacy = RememberedAccount(
                email = lastUserEmail,
                name = lastUserName.ifBlank { "User" },
                profilePicture = lastUserProfilePic,
                googleSub = lastGoogleSub,
                bankName = lastBankName,
                lastUsedTimestamp = System.currentTimeMillis()
            )
            list.add(legacy)
            persistRememberedAccounts(list)
        }

        // Deduplicate list strictly by identity, retaining the latest used record
        val deduplicated = mutableListOf<RememberedAccount>()
        for (item in list.sortedByDescending { it.lastUsedTimestamp }) {
            if (deduplicated.none { isSameAccount(it, item) }) {
                deduplicated.add(item)
            }
        }
        if (deduplicated.size != list.size) {
            persistRememberedAccounts(deduplicated)
        }

        return deduplicated
    }

    fun saveRememberedAccount(account: RememberedAccount) {
        val cleanEmail = account.email.trim().lowercase()
        val cleanName = account.name.trim()
        if (cleanEmail.isBlank() && cleanName.isBlank()) return

        val currentList = getRememberedAccounts().toMutableList()
        val existingIndex = currentList.indexOfFirst { isSameAccount(it, account) }

        val updated = if (existingIndex >= 0) {
            val old = currentList[existingIndex]
            account.copy(
                email = if (cleanEmail.isNotBlank()) cleanEmail else old.email,
                name = if (cleanName.isNotBlank()) cleanName else old.name,
                profilePicture = account.profilePicture.ifBlank { old.profilePicture },
                googleSub = account.googleSub.ifBlank { old.googleSub },
                bankName = account.bankName.ifBlank { old.bankName },
                sessionToken = account.sessionToken.ifBlank { old.sessionToken },
                lastUsedTimestamp = System.currentTimeMillis()
            )
        } else {
            account.copy(
                email = cleanEmail,
                name = cleanName,
                lastUsedTimestamp = System.currentTimeMillis()
            )
        }

        // Remove any and all duplicate instances of this account
        currentList.removeAll { isSameAccount(it, updated) }
        currentList.add(0, updated)

        persistRememberedAccounts(currentList)

        // Keep scalar properties synced to most recently used account
        prefs.edit().apply {
            putString(KEY_LAST_USER_EMAIL, updated.email)
            putString(KEY_LAST_USER_NAME, updated.name)
            putString(KEY_LAST_USER_PROFILE_PIC, updated.profilePicture)
            putString(KEY_LAST_GOOGLE_SUB, updated.googleSub)
            if (updated.bankName.isNotBlank()) {
                putString(KEY_LAST_BANK_NAME, updated.bankName)
            }
            apply()
        }
    }

    fun removeRememberedAccount(email: String) {
        val dummy = RememberedAccount(email = email, name = "")
        val currentList = getRememberedAccounts().toMutableList()
        currentList.removeAll { isSameAccount(it, dummy) }

        persistRememberedAccounts(currentList)

        if (currentList.isNotEmpty()) {
            val latest = currentList.first()
            prefs.edit().apply {
                putString(KEY_LAST_USER_EMAIL, latest.email)
                putString(KEY_LAST_USER_NAME, latest.name)
                putString(KEY_LAST_USER_PROFILE_PIC, latest.profilePicture)
                putString(KEY_LAST_GOOGLE_SUB, latest.googleSub)
                putString(KEY_LAST_BANK_NAME, latest.bankName)
                apply()
            }
        } else {
            prefs.edit().apply {
                putString(KEY_LAST_USER_EMAIL, "")
                putString(KEY_LAST_USER_NAME, "")
                putString(KEY_LAST_USER_PROFILE_PIC, "")
                putString(KEY_LAST_GOOGLE_SUB, "")
                putString(KEY_LAST_BANK_NAME, "")
                apply()
            }
        }
    }

    fun clearAllRememberedAccounts() {
        prefs.edit().apply {
            remove(KEY_REMEMBERED_ACCOUNTS)
            remove(KEY_LAST_USER_EMAIL)
            remove(KEY_LAST_USER_NAME)
            remove(KEY_LAST_USER_PROFILE_PIC)
            remove(KEY_LAST_BANK_NAME)
            remove(KEY_LAST_GOOGLE_SUB)
            apply()
        }
    }

    fun clearSession(preserveDeviceIdentity: Boolean = true) {
        prefs.edit().apply {
            putBoolean(KEY_IS_LOGGED_OUT, true)
            putBoolean(KEY_IS_OFFLINE_MODE, false)
            if (!preserveDeviceIdentity) {
                remove(KEY_REMEMBERED_ACCOUNTS)
                remove(KEY_LAST_USER_EMAIL)
                remove(KEY_LAST_USER_NAME)
                remove(KEY_LAST_USER_PROFILE_PIC)
                remove(KEY_LAST_BANK_NAME)
                remove(KEY_LAST_GOOGLE_SUB)
            }
            apply()
        }
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    var geminiApiKey: String
        get() = readSecret(KEY_GEMINI_API_KEY)
        set(value) = writeSecret(KEY_GEMINI_API_KEY, value.trim())

    private val secrets by lazy { SecureTokenManager(context) }

    private fun writeSecret(key: String, value: String) {
        secrets.putSecret(key, value)
        prefs.edit().remove(key).apply()
    }

    /** Moves a value saved in plain preferences by an older version into encrypted storage. */
    private fun readSecret(key: String): String {
        val legacy = prefs.getString(key, null)
        if (legacy != null) writeSecret(key, legacy)
        return secrets.getSecret(key)
    }

    fun getGeminiApiKeyForUser(userEmail: String?): String {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUser = readSecret("${KEY_GEMINI_API_KEY}_$userKey")
        return perUser.ifBlank { geminiApiKey }
    }

    fun setGeminiApiKeyForUser(userEmail: String?, key: String) {
        val cleanKey = key.trim()
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        writeSecret("${KEY_GEMINI_API_KEY}_$userKey", cleanKey)
        writeSecret(KEY_GEMINI_API_KEY, cleanKey)
        geminiKeyVersion.value = geminiKeyVersion.value + 1
    }

    /** AI features (chat, AI statement parsing) are shown and called only when this is true. */
    fun hasGeminiKeyForUser(userEmail: String?): Boolean = getGeminiApiKeyForUser(userEmail).isNotBlank()

    /** Empty until the user sets one: nothing is tagged as an official expense by default. */
    var officialExpenseKeyword: String
        get() = prefs.getString(KEY_OFFICIAL_EXPENSE_KEYWORD, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_OFFICIAL_EXPENSE_KEYWORD, value.trim()).apply()

    /** The tour's voice-over was muted by the user (remembered across tours). */
    var isTourVoiceMuted: Boolean
        get() = prefs.getBoolean("tour_voice_muted", false)
        set(value) = prefs.edit().putBoolean("tour_voice_muted", value).apply()

    fun hasStoredOfficialExpenseKeyword(): Boolean = prefs.contains(KEY_OFFICIAL_EXPENSE_KEYWORD)

    fun getOfficialExpenseKeywordForUser(userEmail: String?): String {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val perUserKey = "${KEY_OFFICIAL_EXPENSE_KEYWORD}_$userKey"
        if (prefs.contains(perUserKey)) return prefs.getString(perUserKey, "")?.trim().orEmpty()
        // The global value is whichever account saved last; only the guest profile (legacy single-user
        // installs) inherits it, so one account's keyword never tags another account's transactions.
        return if (userKey == "guest") officialExpenseKeyword else ""
    }

    fun setOfficialExpenseKeywordForUser(userEmail: String?, keyword: String) {
        val clean = keyword.trim()
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        prefs.edit().putString("${KEY_OFFICIAL_EXPENSE_KEYWORD}_$userKey", clean).putString(KEY_OFFICIAL_EXPENSE_KEYWORD, clean).apply()
    }

    fun getOfficialExpenseCategoriesForUser(userEmail: String?): List<String> {
        val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
            "guest"
        } else {
            com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
        }
        val raw = prefs.getString("${KEY_OFFICIAL_EXPENSE_CATEGORIES}_$userKey", null)
            ?: prefs.getString(KEY_OFFICIAL_EXPENSE_CATEGORIES, null)
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val cat = arr.optString(i, "").trim()
                if (cat.isNotBlank() && !list.contains(cat)) list.add(cat)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addOfficialExpenseCategoryForUser(userEmail: String?, category: String) {
        val cleanCat = category.trim()
        if (cleanCat.isBlank()) return
        val current = getOfficialExpenseCategoriesForUser(userEmail).toMutableList()
        if (!current.any { it.equals(cleanCat, ignoreCase = true) }) {
            current.add(cleanCat)
            val jsonArr = org.json.JSONArray(current)
            val userKey = if (userEmail.isNullOrBlank() || userEmail.equals("guest", ignoreCase = true) || userEmail.equals("offline", ignoreCase = true)) {
                "guest"
            } else {
                com.example.data.local.AppDatabase.sanitizeUserKey(userEmail)
            }
            prefs.edit()
                .putString("${KEY_OFFICIAL_EXPENSE_CATEGORIES}_$userKey", jsonArr.toString())
                .putString(KEY_OFFICIAL_EXPENSE_CATEGORIES, jsonArr.toString())
                .apply()
        }
    }


    companion object {
        /** Bumped whenever a Gemini key is saved or removed, so screens can re-check AI visibility. */
        val geminiKeyVersion = kotlinx.coroutines.flow.MutableStateFlow(0)

        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_OFFICIAL_EXPENSE_KEYWORD = "official_expense_keyword"
        private const val KEY_OFFICIAL_EXPENSE_CATEGORIES = "official_expense_categories"

        private const val PREFS_NAME = "yosan_app_preferences"
        private const val KEY_ONBOARDING_COMPLETED = "is_onboarding_completed"
        private const val KEY_DARK_MODE = "is_dark_mode"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_BIOMETRIC_ENABLED = "is_biometric_enabled"
        private const val KEY_APP_LOCK_TIMEOUT_SECONDS = "app_lock_timeout_seconds"
        private const val KEY_EXTERNAL_INTENT_ACTIVE = "external_intent_active"
        private const val KEY_EXTERNAL_INTENT_STARTED_AT = "external_intent_started_at"
        const val EXTERNAL_INTENT_GRACE_MS = 3 * 60 * 1000L
        private const val KEY_PRODUCT_TOUR_COMPLETED = "is_product_tour_completed"
        private const val KEY_INTRO_NOTE_DISMISSED = "is_intro_note_dismissed"
        private const val KEY_LAUNCH_SOUND_HANDLED = "launch_sound_handled"
        private const val KEY_WALKTHROUGH_COMPLETED = "is_walkthrough_completed"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates_enabled"
        private const val KEY_BACKUP_ENCRYPTION_ENABLED = "backup_encryption_enabled"
        private const val KEY_BACKUP_PASSPHRASE = "backup_passphrase"
        private const val KEY_HAPTIC_FEEDBACK_ENABLED = "haptic_feedback_enabled"
        private const val KEY_FLOATING_EFFECT_ENABLED = "floating_effect_enabled"
        private const val KEY_REFRESH_RATE_MODE = "refresh_rate_mode"
        private const val KEY_IS_LOGGED_OUT = "is_logged_out"
        private const val KEY_IS_OFFLINE_MODE = "is_offline_mode"
        private const val KEY_LAST_USER_EMAIL = "last_user_email"
        private const val KEY_LAST_USER_NAME = "last_user_name"
        private const val KEY_LAST_USER_PROFILE_PIC = "last_user_profile_pic"
        private const val KEY_LAST_BANK_NAME = "last_bank_name"
        private const val KEY_LAST_GOOGLE_SUB = "last_google_sub"
        private const val KEY_REMEMBERED_ACCOUNTS = "remembered_accounts"
    }
}

