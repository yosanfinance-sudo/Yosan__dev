package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.TransactionEntity
import com.example.features.messages.MessageIngestionManager
import com.example.features.reports.ExportService
import com.example.utils.AppPreferences
import com.example.utils.SecureTokenManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityRegressionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun reset() {
        AppPreferences(context).clearAll()
        SecureTokenManager(context).clearActiveSession(preserveSavedSession = false)
        AppDatabase.setActiveUserKey("guest")
    }

    private fun signIn(email: String) = SecureTokenManager(context).saveUserSession(
        userId = 1L, googleSub = "s", email = email, name = "n", profilePicture = "", emailVerified = true,
        accessToken = "a", refreshToken = "r"
    )

    @Test
    fun messagesGoToTheSignedInUserEvenInAColdProcess() {
        signIn("user.a@example.com")
        assertEquals("guest", AppDatabase.getActiveUserKey())
        assertEquals(AppDatabase.sanitizeUserKey("user.a@example.com"), MessageIngestionManager.resolveUserKey(context))
    }

    @Test
    fun messagesAreNotStoredWhenNobodyIsSignedIn() {
        assertNull(MessageIngestionManager.resolveUserKey(context))
        signIn("user.a@example.com")
        AppPreferences(context).setLoggedOutForUser("user.a@example.com", true)
        assertNull(MessageIngestionManager.resolveUserKey(context))
    }

    @Test
    fun messagesGoToGuestInOfflineMode() {
        AppPreferences(context).isOfflineMode = true
        assertEquals("guest", MessageIngestionManager.resolveUserKey(context))
    }

    @Test
    fun geminiKeyIsMovedOutOfPlainPreferences() {
        val prefs = AppPreferences(context)
        val field = AppPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        val plain = field.get(prefs) as android.content.SharedPreferences
        plain.edit().putString("gemini_api_key", "legacy-key").commit()
        assertEquals("legacy-key", prefs.geminiApiKey)
        assertFalse(plain.contains("gemini_api_key"))
        prefs.setGeminiApiKeyForUser("u@example.com", "k2")
        assertEquals("k2", prefs.getGeminiApiKeyForUser("u@example.com"))
        assertTrue(plain.all.keys.none { it.startsWith("gemini_api_key") })
        prefs.setGeminiApiKeyForUser("u@example.com", "")
        assertEquals("", prefs.getGeminiApiKeyForUser("u@example.com"))
    }

    @Test
    fun placeholderTokensAreNeverServerTokens() {
        listOf(null, "", SecureTokenManager.LOCAL_ONLY_TOKEN, "offline_restored_1", "yosan_tok_x_1").forEach {
            assertFalse(SecureTokenManager.isServerToken(it))
        }
        assertTrue(SecureTokenManager.isServerToken("eyJ.a.b"))
    }

    @Test
    fun loginDeepLinksAreNotHandled() {
        listOf("yosan://auth-callback#id_token=x", "yosan.finance://auth-callback", "yosan.finance://x").forEach {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
            assertTrue(context.packageManager.queryIntentActivities(intent, 0).isEmpty())
        }
    }

    @Test
    fun csvExportEscapesQuotes() {
        val csv = ExportService.exportTransactionsCsv(
            listOf(
                TransactionEntity(
                    accountId = 1, transactionDate = "2026-01-01", description = "d", amount = 1.0,
                    categoryName = "a\"b", subcategoryName = "c\"d", referenceNumber = "e\"f"
                )
            )
        )
        listOf("\"a\"\"b\"", "\"c\"\"d\"", "\"e\"\"f\"").forEach { assertTrue(it, csv.contains(it)) }
    }
}
