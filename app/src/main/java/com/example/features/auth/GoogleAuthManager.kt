package com.example.features.auth

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.util.Locale

/** Outcome of asking Google (Credential Manager) for an ID token. */
sealed class GoogleIdTokenResult {
    data class Success(val idToken: String, val nonce: String, val claims: GoogleClaims) : GoogleIdTokenResult()
    /** The user closed the sheet: say nothing. */
    object Cancelled : GoogleIdTokenResult()
    /** This build has no web client ID, or Google rejected the app's configuration. */
    data class Unavailable(val reason: String) : GoogleIdTokenResult()
    /** No Google account on the device. */
    object NoAccount : GoogleIdTokenResult()
}

class GoogleAuthManager(private val context: Context) {

    private val TAG = "GoogleAuthManager"

    /**
     * Signs out from Google Play Services, resetting the cached signed-in account
     * so that the account picker is always prompted on the next sign-in.
     */
    fun signOut(onComplete: (() -> Unit)? = null) {
        try {
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .requestProfile()
                .build()
            val client = GoogleSignIn.getClient(context, gso)
            client.signOut().addOnCompleteListener {
                onComplete?.invoke()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sign out of Google Play Services: ${e.message}")
            onComplete?.invoke()
        }
    }

    /**
     * Shows "Sign in with Google" and returns an ID token for the backend to verify. [activityContext] must be
     * an Activity context. The token's audience is the web client ID ([BuildConfig.GOOGLE_WEB_CLIENT_ID]);
     * the token itself is never logged.
     */
    suspend fun requestIdToken(activityContext: Context, quickConfirm: Boolean = false): GoogleIdTokenResult {
        val webClientId = com.example.BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (webClientId.isBlank()) return GoogleIdTokenResult.Unavailable("not_configured")
        val nonce = GoogleSignInPolicy.newNonce()
        // quickConfirm: the bottom sheet that confirms an account already on this phone (one tap, or
        // automatic when there is only one); otherwise the full "Sign in with Google" flow.
        val option = if (quickConfirm) {
            GetGoogleIdOption.Builder()
                .setServerClientId(webClientId)
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(true)
                .setNonce(nonce)
                .build()
        } else {
            GetSignInWithGoogleOption.Builder(webClientId)
                .setNonce(nonce)
                .build()
        }
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        return try {
            val credential = CredentialManager.create(activityContext).getCredential(activityContext, request).credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val google = GoogleIdTokenCredential.createFrom(credential.data)
                val email = google.id.trim().lowercase()
                val decoded = AuthViewModel.decodeGoogleIdTokenLocally(google.idToken)
                GoogleIdTokenResult.Success(
                    idToken = google.idToken,
                    nonce = nonce,
                    claims = GoogleClaims(
                        sub = decoded?.sub?.takeIf { it.isNotBlank() } ?: "",
                        email = decoded?.email?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: email,
                        name = google.displayName?.trim()?.takeIf { it.isNotBlank() && !it.contains("@") }
                            ?: formatEmailAsReadableName(email),
                        picture = google.profilePictureUri?.toString() ?: "",
                        idToken = google.idToken
                    )
                )
            } else {
                GoogleIdTokenResult.Unavailable("unexpected_credential")
            }
        } catch (e: GetCredentialCancellationException) {
            GoogleIdTokenResult.Cancelled
        } catch (e: NoCredentialException) {
            GoogleIdTokenResult.NoAccount
        } catch (e: GoogleIdTokenParsingException) {
            Log.w(TAG, "Google ID token could not be read")
            GoogleIdTokenResult.Unavailable("parse_error")
        } catch (e: GetCredentialException) {
            // e.g. "Developer console is not set up correctly" when the Android OAuth client / SHA-1 is missing
            Log.w(TAG, "Google sign-in unavailable: ${e.type}")
            GoogleIdTokenResult.Unavailable(e.type)
        }
    }

    /** The system's Google account chooser: used when ID-token sign-in is unavailable (local-only session). */
    fun createAccountPickerIntent(): Intent = android.accounts.AccountManager.newChooseAccountIntent(
        null, null, arrayOf("com.google"), null, null, null, null
    )

    /** The account chosen in [createAccountPickerIntent], or null when the user cancelled. */
    fun claimsFromPickerResult(data: Intent?): GoogleClaims? {
        val email = data?.getStringExtra(android.accounts.AccountManager.KEY_ACCOUNT_NAME)?.trim()?.lowercase()
        if (email.isNullOrBlank()) return null
        return GoogleClaims(
            sub = "google_${com.example.data.local.AppDatabase.sanitizeUserKey(email)}",
            email = email,
            name = formatEmailAsReadableName(email),
            picture = ""
        )
    }

    companion object {
        fun resolveDisplayName(ctx: Context, email: String? = null): String? {
            if (!email.isNullOrBlank()) {
                val formatted = formatEmailAsReadableName(email)
                if (formatted.isNotBlank() && !formatted.equals("User", ignoreCase = true)) {
                    return formatted
                }
            }

            try {
                val lastSignedIn = GoogleSignIn.getLastSignedInAccount(ctx)
                if (lastSignedIn != null) {
                    val targetEmail = email?.trim()?.lowercase()
                    val accountEmail = lastSignedIn.email?.trim()?.lowercase()
                    if (targetEmail.isNullOrBlank() || accountEmail == targetEmail) {
                        val gDisplayName = lastSignedIn.displayName?.trim()?.takeIf { it.isNotBlank() && !it.contains("@") }
                        val gFullName = listOfNotNull(lastSignedIn.givenName, lastSignedIn.familyName).joinToString(" ").trim().takeIf { it.isNotBlank() && !it.contains("@") }
                        val resolved = gDisplayName ?: gFullName
                        if (!resolved.isNullOrBlank()) {
                            return resolved
                        }
                    }
                }
            } catch (_: Exception) {}

            try {
                val cursor = ctx.contentResolver.query(
                    android.provider.ContactsContract.Profile.CONTENT_URI,
                    arrayOf(android.provider.ContactsContract.Profile.DISPLAY_NAME),
                    null, null, null
                )
                cursor?.use {
                    if (it.moveToFirst()) {
                        val idx = it.getColumnIndex(android.provider.ContactsContract.Profile.DISPLAY_NAME)
                        if (idx >= 0) {
                            val deviceName = it.getString(idx)?.trim()
                            if (!deviceName.isNullOrBlank() && !deviceName.contains("@")) {
                                return deviceName
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            if (!email.isNullOrBlank()) {
                val formatted = formatEmailAsReadableName(email)
                if (formatted.isNotBlank()) {
                    return formatted
                }
            }
            return null
        }

        /**
         * True when [name] only repeats [email] (the address itself, its username, or the name generated
         * from it), so showing both would present the same identity twice.
         */
        fun isNameDerivedFromEmail(name: String, email: String): Boolean {
            val cleanEmail = email.trim()
            if (!cleanEmail.contains("@")) return false
            val cleanName = name.trim()
            return cleanName.isBlank() || listOf(
                cleanEmail,
                cleanEmail.substringBefore("@"),
                formatEmailAsReadableName(cleanEmail)
            ).any { it.equals(cleanName, ignoreCase = true) }
        }

        fun formatEmailAsReadableName(email: String): String {
            val clean = email.trim()
            if (clean.isBlank()) return "User"
            val prefix = clean.substringBefore("@")
            val words = prefix.split(Regex("[._\\-]+"))
                .filter { it.isNotBlank() }
            return if (words.isNotEmpty()) {
                words.joinToString(" ") { word ->
                    word.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.getDefault()) else c.toString() }
                }
            } else {
                prefix.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.getDefault()) else c.toString() }
            }.ifBlank { "User" }
        }
    }
}
