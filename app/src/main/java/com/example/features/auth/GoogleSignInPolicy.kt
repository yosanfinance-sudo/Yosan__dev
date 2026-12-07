package com.example.features.auth

import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Decisions of the Google sign-in flow, kept free of Android types so they can be unit tested.
 */
object GoogleSignInPolicy {

    /** What to do with the server's answer to POST /api/auth/google. */
    sealed class ServerDecision {
        /** The server verified the ID token and issued a session. */
        object UseServerSession : ServerDecision()

        /** The server could not be reached or is failing: open this device's data, marked local-only. */
        data class FallBackToLocal(val notice: String) : ServerDecision()

        /** The server refused this sign-in: do not sign in, show [message]. */
        data class Reject(val message: String) : ServerDecision()
    }

    const val LOCAL_ONLY_NOTICE =
        "Signed in on this device only. Online features will be available the next time you sign in while connected."

    /**
     * [httpCode] is null when no HTTP answer came back (offline, timeout, DNS).
     * Only an explicit refusal (unverified email, account conflict, bad request) blocks sign-in; anything that
     * looks like the server being unavailable keeps the offline-first behaviour.
     */
    fun decide(httpCode: Int?, serverErrorCode: String? = null): ServerDecision = when {
        httpCode == null -> ServerDecision.FallBackToLocal(LOCAL_ONLY_NOTICE)
        httpCode in 200..299 -> ServerDecision.UseServerSession
        httpCode == 401 && serverErrorCode == "GOOGLE_EMAIL_NOT_VERIFIED" ->
            ServerDecision.Reject("This Google account has no verified email address. Verify it with Google and try again.")
        // The token came from Google's own sheet on this phone, so a refusal here almost always means the
        // server is not set up for this app's client ID (or runs an older version). Device-only sign-in
        // needs no proof from the server (the account chooser fallback gives the same), so keep it working.
        httpCode == 401 -> ServerDecision.FallBackToLocal(
            "The server could not verify this sign-in, so you are signed in on this device only."
        )
        httpCode == 409 -> ServerDecision.Reject("This email is linked to a different Google account. Sign in with that account instead.")
        httpCode == 400 -> ServerDecision.Reject("Sign-in request was not accepted. Please update the app and try again.")
        httpCode == 429 -> ServerDecision.FallBackToLocal(
            "Too many sign-in attempts right now, so you are signed in on this device only. Try again in a few minutes for online features."
        )
        else -> ServerDecision.FallBackToLocal(LOCAL_ONLY_NOTICE)
    }

    /**
     * A user is returning when this device already finished onboarding for them, whatever accounts they keep
     * (a cash-only user must not be sent through onboarding again).
     */
    fun isReturningUser(profileOnboardingCompleted: Boolean, prefsOnboardingCompleted: Boolean): Boolean =
        profileOnboardingCompleted || prefsOnboardingCompleted

    /** Random value bound into the ID token, so a token captured elsewhere cannot be replayed into this sign-in. */
    fun newNonce(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Lets only one sign-in run at a time; extra taps or duplicate callbacks are ignored. */
    class SingleFlight {
        private val running = AtomicBoolean(false)

        fun tryStart(): Boolean = running.compareAndSet(false, true)

        fun finish() {
            running.set(false)
        }

        val isRunning: Boolean get() = running.get()
    }
}
