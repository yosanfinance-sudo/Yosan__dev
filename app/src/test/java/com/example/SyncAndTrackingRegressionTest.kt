package com.example

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.PendingStatus
import com.example.data.local.entity.TransactionType
import com.example.data.remote.GoogleDriveFileDto
import com.example.features.auth.AuthViewModel
import com.example.features.drive.DriveBackupFiles
import com.example.features.messages.MessageIngestionManager
import com.example.features.messages.ParsedFinancialMessage
import com.example.features.messages.YosanNotificationListenerService
import com.example.features.notifications.Day
import com.example.features.sync.SyncManager
import com.example.features.updater.UpdateCheckJobService
import com.example.features.updater.UpdateManager
import com.example.utils.AppPreferences
import com.example.utils.SecureTokenManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncAndTrackingRegressionTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val email = "asha.k@example.com"

    @Before
    fun setUp() {
        AppDatabase.closeAllDatabases()
        AppDatabase.setActiveUserKey("guest")
    }

    @After
    fun tearDown() {
        AppDatabase.closeAllDatabases()
        AppDatabase.setActiveUserKey("guest")
    }

    private fun signIn() {
        SecureTokenManager(app).saveUserSession(
            userId = 1L, googleSub = "sub-asha", email = email, name = "Asha", profilePicture = "", emailVerified = true,
            sessionToken = "s", accessToken = SecureTokenManager.LOCAL_ONLY_TOKEN, refreshToken = SecureTokenManager.LOCAL_ONLY_TOKEN
        )
        AppPreferences(app).setLoggedOutForUser(email, false)
    }

    private fun databaseOf(manager: SyncManager): Any =
        SyncManager::class.java.getDeclaredField("database").apply { isAccessible = true }.get(manager)!!

    @Test
    fun coldStartBacksUpTheSignedInUsersDataNotTheGuests() {
        signIn()
        // Fresh process: the active database is still the default one when the view model is created
        val vm = AuthViewModel(app)
        assertSame(AppDatabase.getDatabaseForUser(app, email), databaseOf(vm.syncManager))
        assertNotSame(AppDatabase.getDatabaseForUser(app, "guest"), databaseOf(vm.syncManager))
    }

    @Test
    fun syncFollowsTheOpenAccount() {
        signIn()
        val vm = AuthViewModel(app)
        AppDatabase.setActiveUserKey("ravi@example.com")
        assertSame(AppDatabase.getDatabaseForUser(app, "ravi@example.com"), databaseOf(vm.syncManager))
    }

    @Test
    fun oneDatabaseInstancePerFileEvenBeforeFirstUse() {
        assertSame(AppDatabase.getDatabaseForUser(app, email), AppDatabase.getDatabaseForUser(app, email))
    }

    @Test
    fun disconnectingDriveIsRememberedPerUser() {
        signIn()
        val tokens = SecureTokenManager(app)
        assertFalse(tokens.isDriveDisconnectedByUser())
        tokens.setDriveDisconnectedByUser(true)
        assertTrue(SecureTokenManager(app).isDriveDisconnectedByUser())
        tokens.setDriveDisconnectedByUser(false)
    }

    private fun file(name: String, time: String) = GoogleDriveFileDto(id = "$name@$time", name = name, modifiedTime = time)

    @Test
    fun onlyThisProfilesDriveBackupsAreOffered() {
        val files = listOf(
            file("detailsaboutbackup_ravi_at_example_com.json", "2026-12-25"),
            file("ravi10:00;25:12.json", "2026-12-25"),
            file("ashak10:00;24:12.json", "2026-12-24"),
            file("detailsaboutbackup_asha_k_at_example_com.json", "2026-12-20"),
            file("ashakumar10:00;24:12.json", "2026-12-24"),
            file("detailsaboutbackup.json", "2026-12-23")
        )
        assertEquals(
            listOf("detailsaboutbackup_asha_k_at_example_com.json", "ashak10:00;24:12.json"),
            DriveBackupFiles.ownBackups(files, email).map { it.name }
        )
        // A profile with nothing of its own yet can still use the file older versions wrote
        assertEquals(listOf("detailsaboutbackup.json"), DriveBackupFiles.ownBackups(files, "new@example.com").map { it.name })
    }

    @Test
    fun pruningKeepsOlderDaysAndOtherProfiles() {
        val today = (10..29).map { file("ashak10:$it;24:12.json", "2026-12-24T10:$it") }
        val yesterday = (10..12).map { file("ashak10:$it;23:12.json", "2026-12-23T10:$it") }
        val others = (10..29).map { file("ravi10:$it;01:01.json", "2026-01-01T10:$it") }
        val pruned = DriveBackupFiles.snapshotsToPrune(today + yesterday + others, email, keepNewest = 10, keepDays = 30)
        assertEquals((today.take(10) + yesterday.take(2)).map { it.name }.toSet(), pruned.map { it.name }.toSet())
    }

    private fun payment(timestamp: Long, reference: String? = null) = ParsedFinancialMessage(
        amount = 40.0, type = TransactionType.EXPENSE, merchant = "Tea Stall", accountOrCardMask = "1234",
        referenceNumber = reference, balance = null, timestamp = timestamp, rawText = "", source = "SMS"
    )

    @Test
    fun samePaymentOnAnotherDayIsNew() {
        val monday = 1_766_400_000_000L
        val day = 24 * 60 * 60 * 1000L
        assertEquals(payment(monday).deduplicationKey(), payment(monday + 60_000).deduplicationKey())
        assertNotEquals(payment(monday).deduplicationKey(), payment(monday + day).deduplicationKey())
        assertEquals(payment(monday, "R1").deduplicationKey(), payment(monday + day, "R1").deduplicationKey())
    }

    @Test
    fun messageHandledByAnOlderVersionIsNotAskedAgain() = runBlocking {
        signIn()
        AppPreferences(app).isMessageTrackingEnabled = true
        val sms = "Rs.250.00 debited from A/c XX1234 on 20-12-26 to Fresh Mart. Avl Bal Rs.5000.00"
        val at = 1_766_400_000_000L
        suspend fun ingest(time: Long) = MessageIngestionManager.processIncomingMessage(app, sms, "SMS: HDFCBK", time, ignoreTrackingSwitch = true)
        assertTrue(ingest(at))
        val dao = AppDatabase.getDatabaseForUser(app, email).pendingTransactionDao()
        val row = dao.getAllPendingTransactionsList().single()
        // As 1.1.62 stored it, then dismissed by the user
        dao.update(row.copy(deduplicationKey = row.deduplicationKey.removeSuffix("_" + row.transactionDate), status = PendingStatus.DISMISSED))

        assertFalse(ingest(at))
        assertTrue(ingest(at + 24 * 60 * 60 * 1000L))
    }

    @Test
    fun chatsAreNotReadAsPayments() {
        assertTrue(YosanNotificationListenerService.isChatApp("com.whatsapp"))
        assertFalse(YosanNotificationListenerService.isChatApp("com.google.android.apps.nbu.paisa.user"))
        assertFalse(YosanNotificationListenerService.isChatApp("com.google.android.apps.messaging"))
    }

    @Test
    fun datesUseLatinDigitsInEveryLanguage() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("2026-12-05", Day(2026, 12, 5).iso)
            assertEquals("2026-12", Day(2026, 12, 5).monthKey)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun backgroundUpdateChecksAreSpacedOut() {
        val hour = 60 * 60 * 1000L
        val now = 1_000 * hour
        assertTrue(UpdateManager.isBackgroundCheckDue(0L, now))
        assertFalse(UpdateManager.isBackgroundCheckDue(now - hour, now))
        assertTrue(UpdateManager.isBackgroundCheckDue(now - 4 * hour, now))
        assertTrue(UpdateManager.isBackgroundCheckDue(now + hour, now))
    }

    @Test
    fun oldFifteenMinuteUpdateJobIsReplaced() {
        val scheduler = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        scheduler.schedule(
            JobInfo.Builder(9001, ComponentName(app, UpdateCheckJobService::class.java)).setPeriodic(15 * 60 * 1000L).build()
        )
        UpdateCheckJobService.schedulePeriodicCheck(app)
        assertEquals(6 * 60 * 60 * 1000L, scheduler.getPendingJob(9001)!!.intervalMillis)
    }
}
