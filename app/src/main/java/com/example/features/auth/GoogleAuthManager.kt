package com.example.features.auth

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import java.util.Locale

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

    /** The system's Google account chooser: the one and only step of signing in. */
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
