package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.utils.BackupEncryptionUtil
import com.example.utils.BackupPinPrompter
import com.example.utils.BackupPinStore
import com.example.utils.BackupService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A second phone must use the backup PIN the first phone set, never start a different one by accident. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupPinCrossDeviceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val userKey get() = BackupPinStore.activeUserKey(context)
    private val plain = """{"application":"Yosan Finance","accounts":[]}"""

    @Before
    fun setUp() {
        BackupPinStore.set(context, userKey, "")
        BackupPinPrompter.attachHost()
    }

    @After
    fun tearDown() {
        BackupPinPrompter.detachHost()
        BackupPinStore.latestBackupLoader = null
        BackupPinStore.set(context, userKey, "")
    }

    /** Answers each PIN dialog with the next reply, and records what was asked. */
    private fun CoroutineScope.answer(replies: List<String?>, seen: MutableList<BackupPinPrompter.Request>): Job = launch {
        val queue = ArrayDeque(replies)
        BackupPinPrompter.request.collect { r ->
            if (r != null && !r.reply.isCompleted) {
                seen += r
                r.reply.complete(queue.removeFirstOrNull())
            }
        }
    }

    @Test
    fun newPhoneAsksForTheExistingPinAndChecksIt() = runBlocking {
        val otherPhoneBackup = BackupEncryptionUtil.encryptWithPin(plain, "482913")
        BackupPinStore.latestBackupLoader = { otherPhoneBackup }
        val seen = mutableListOf<BackupPinPrompter.Request>()
        val job = answer(listOf("111111", "482913"), seen)

        val pin = BackupPinStore.pinForNewBackup(context, userKey, interactive = true)
        job.cancel()

        assertEquals("482913", pin)
        assertEquals("482913", BackupPinStore.get(context, userKey))
        assertEquals(2, seen.size)
        assertTrue(seen.all { it is BackupPinPrompter.Request.Enter && it.forNewBackups })
        assertNotNull((seen[1] as BackupPinPrompter.Request.Enter).error)
        // The PIN now on this phone opens what the other phone made
        assertTrue(BackupPinStore.opensBackup(otherPhoneBackup, pin!!))
    }

    @Test
    fun forgottenPinLetsTheUserSetANewOne() = runBlocking {
        BackupPinStore.latestBackupLoader = { BackupEncryptionUtil.encryptWithPin(plain, "482913") }
        val seen = mutableListOf<BackupPinPrompter.Request>()
        val job = answer(listOf(BackupPinPrompter.FORGOT_PIN, "777777"), seen)

        val pin = BackupPinStore.pinForNewBackup(context, userKey, interactive = true)
        job.cancel()

        assertEquals("777777", pin)
        assertTrue(seen[0] is BackupPinPrompter.Request.Enter)
        assertTrue(seen[1] is BackupPinPrompter.Request.Create)
    }

    @Test
    fun cancellingTheExistingPinSetsNothing() = runBlocking {
        BackupPinStore.latestBackupLoader = { BackupEncryptionUtil.encryptWithPin(plain, "482913") }
        val seen = mutableListOf<BackupPinPrompter.Request>()
        val job = answer(listOf(null), seen)

        assertNull(BackupPinStore.pinForNewBackup(context, userKey, interactive = true))
        job.cancel()
        assertNull(BackupPinStore.get(context, userKey))
        assertEquals(1, seen.size)
    }

    @Test
    fun firstPhoneWithNoLockedBackupSetsANewPin() = runBlocking {
        // Older backups (plain or email-key) don't hold a PIN, so the user picks one
        BackupPinStore.latestBackupLoader = { BackupEncryptionUtil.encrypt(plain, "me@example.com") }
        val seen = mutableListOf<BackupPinPrompter.Request>()
        val job = answer(listOf("246810"), seen)

        assertEquals("246810", BackupPinStore.pinForNewBackup(context, userKey, interactive = true))
        job.cancel()
        assertEquals(1, seen.size)
        assertTrue(seen[0] is BackupPinPrompter.Request.Create)
    }

    @Test
    fun restoringWithTheRightPinReplacesADifferentPinSavedHere() = runBlocking {
        val source = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val target = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            source.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "HDFC", accountNumberMasked = "XX1234"))
            val locked = BackupEncryptionUtil.encryptWithPin(BackupService.generateBackupJsonObject(source).toString(), "482913")
            // This phone was given a different PIN before restoring
            BackupPinStore.set(context, userKey, "111111")
            val seen = mutableListOf<BackupPinPrompter.Request>()
            val job = answer(listOf("482913"), seen)

            val result = BackupService.restoreBackupJson(locked, target, clearExisting = true, context = context, interactive = true)
            job.cancel()

            assertTrue(result.message, result.success)
            assertEquals(listOf("Main"), target.accountDao().getAllAccountsList().map { it.accountName })
            // New backups from this phone now open with the PIN the other phone uses
            assertEquals("482913", BackupPinStore.get(context, userKey))
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun withoutAScreenNothingIsAskedOrSaved() = runBlocking {
        BackupPinPrompter.detachHost()
        BackupPinStore.latestBackupLoader = { error("must not load a backup when nothing can be asked") }
        assertNull(BackupPinStore.pinForNewBackup(context, userKey, interactive = true))
        BackupPinPrompter.attachHost()
    }
}
