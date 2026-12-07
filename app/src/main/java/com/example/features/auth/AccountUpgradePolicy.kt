package com.example.features.auth

/**
 * The one-time step that moves a Google profile signed in before server sign-in existed (a device-only
 * session) onto a server session, so the account gets server protection and its security emails.
 * Kept free of Android types so it can be unit tested.
 */
object AccountUpgradePolicy {

    const val REASON = "account_upgrade"

    const val DONE_NOTICE = "Your account is now protected. We've sent a confirmation to your email."
    const val WRONG_ACCOUNT_NOTICE =
        "That Google account isn't the one you're signed in with, so nothing changed. You can keep using the app as before."

    private fun isOfflineKey(value: String) = value.isBlank() || value == "guest" || value == "offline"

    /**
     * Offer the step only to a signed-in Google profile (never the Offline User) that has no server session,
     * when this build can verify Google sign-in, the phone is online, and the step was not offered before.
     */
    fun shouldOffer(
        profileEmail: String?,
        isOfflineMode: Boolean,
        hasServerSession: Boolean,
        clientIdConfigured: Boolean,
        online: Boolean,
        alreadyOffered: Boolean
    ): Boolean {
        val email = profileEmail?.trim()?.lowercase().orEmpty()
        return !isOfflineKey(email) && email.contains("@") && !isOfflineMode && !hasServerSession &&
            clientIdConfigured && online && !alreadyOffered
    }

    /** The account Google returned must be the profile's own; anything else is never linked. */
    fun isSameAccount(profileEmail: String?, googleEmail: String?): Boolean {
        val a = profileEmail?.trim()?.lowercase().orEmpty()
        val b = googleEmail?.trim()?.lowercase().orEmpty()
        return a.isNotBlank() && a == b
    }
}
