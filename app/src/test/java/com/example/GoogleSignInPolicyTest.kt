package com.example

import com.example.features.auth.GoogleSignInPolicy
import com.example.features.auth.GoogleSignInPolicy.ServerDecision
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GoogleSignInPolicyTest {

    @Test
    fun serverSuccessUsesTheServerSession() {
        assertEquals(ServerDecision.UseServerSession, GoogleSignInPolicy.decide(200))
    }

    @Test
    fun noNetworkFallsBackToALocalOnlySession() {
        val decision = GoogleSignInPolicy.decide(null)
        assertTrue(decision is ServerDecision.FallBackToLocal)
        assertTrue((decision as ServerDecision.FallBackToLocal).notice.contains("this device only"))
    }

    @Test
    fun serverErrorsAndRateLimitsKeepOfflineAccess() {
        listOf(429, 500, 502, 503, 504).forEach { code ->
            assertTrue("HTTP $code", GoogleSignInPolicy.decide(code) is ServerDecision.FallBackToLocal)
        }
    }

    @Test
    fun aServerThatCannotVerifyTheTokenStillAllowsDeviceOnlySignIn() {
        val invalid = GoogleSignInPolicy.decide(401, "INVALID_GOOGLE_TOKEN")
        assertTrue(invalid is ServerDecision.FallBackToLocal)
        assertTrue((invalid as ServerDecision.FallBackToLocal).notice.contains("this device only"))
    }

    @Test
    fun anUnverifiedEmailOrIdentityConflictBlocksSignIn() {
        val unverified = GoogleSignInPolicy.decide(401, "GOOGLE_EMAIL_NOT_VERIFIED") as ServerDecision.Reject
        assertTrue(unverified.message.contains("verified email"))

        assertTrue(GoogleSignInPolicy.decide(409) is ServerDecision.Reject)
        assertTrue(GoogleSignInPolicy.decide(400) is ServerDecision.Reject)
    }

    @Test
    fun aCashOnlyUserWhoFinishedOnboardingIsReturning() {
        assertTrue(GoogleSignInPolicy.isReturningUser(profileOnboardingCompleted = true, prefsOnboardingCompleted = false))
        assertTrue(GoogleSignInPolicy.isReturningUser(profileOnboardingCompleted = false, prefsOnboardingCompleted = true))
        assertFalse(GoogleSignInPolicy.isReturningUser(profileOnboardingCompleted = false, prefsOnboardingCompleted = false))
    }

    @Test
    fun noncesAreLongRandomAndUnique() {
        val a = GoogleSignInPolicy.newNonce()
        val b = GoogleSignInPolicy.newNonce()
        assertEquals(64, a.length)
        assertTrue(a.matches(Regex("[0-9a-f]+")))
        assertNotEquals(a, b)
    }

    @Test
    fun singleFlightLetsExactlyOneConcurrentCallerIn() {
        val flight = GoogleSignInPolicy.SingleFlight()
        val started = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(8)
        val go = CountDownLatch(1)
        val done = CountDownLatch(8)
        repeat(8) {
            pool.execute {
                go.await()
                if (flight.tryStart()) started.incrementAndGet()
                done.countDown()
            }
        }
        go.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(1, started.get())
        assertTrue(flight.isRunning)

        flight.finish()
        assertTrue("a finished sign-in allows the next one", flight.tryStart())
    }
}
