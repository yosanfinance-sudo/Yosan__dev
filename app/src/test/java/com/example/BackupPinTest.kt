package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.utils.BackupEncryptionUtil
import com.example.utils.BackupPinStore
import com.example.utils.BackupService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupPinTest {

    private val plain = """{"application":"Yosan Finance","accounts":[{"name":"Main Bank","balance":25000.0}]}"""

    @Test
    fun pinBackupRoundTrips() {
        val locked = BackupEncryptionUtil.encryptWithPin(plain, "482913")
        assertFalse(locked.contains("Main Bank"))
        assertFalse(locked.contains("482913"))
        assertEquals(plain, BackupEncryptionUtil.decryptWithPin(locked, "482913"))
        // Passphrases work too, and surrounding spaces are ignored
        val phrase = BackupEncryptionUtil.encryptWithPin(plain, "blue mango river")
        assertEquals(plain, BackupEncryptionUtil.decryptWithPin(phrase, " blue mango river "))
    }

    @Test
    fun saltAndIvAreFreshEachBackup() {
        val a = org.json.JSONObject(BackupEncryptionUtil.encryptWithPin(plain, "482913"))
        val b = org.json.JSONObject(BackupEncryptionUtil.encryptWithPin(plain, "482913"))
        assertNotEquals(a.getString("salt"), b.getString("salt"))
        assertNotEquals(a.getString("iv"), b.getString("iv"))
    }

    @Test
    fun wrongPinFailsCleanly() {
        val locked = BackupEncryptionUtil.encryptWithPin(plain, "482913")
        try {
            BackupEncryptionUtil.decryptWithPin(locked, "482914")
            fail("Expected WrongBackupPinException")
        } catch (_: BackupEncryptionUtil.WrongBackupPinException) {
        }
    }

    @Test
    fun shortPinIsRejected() {
        assertFalse(BackupEncryptionUtil.isValidPin("12345"))
        assertFalse(BackupEncryptionUtil.isValidPin("  12345  "))
        assertTrue(BackupEncryptionUtil.isValidPin("123456"))
        try {
            BackupEncryptionUtil.encryptWithPin(plain, "12345")
            fail("Expected short PIN to be rejected")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun headerParsing() {
        val pinHeader = BackupEncryptionUtil.readHeader(BackupEncryptionUtil.encryptWithPin(plain, "482913"))!!
        assertTrue(pinHeader.encrypted)
        assertTrue(pinHeader.isPinProtected)
        assertEquals(BackupEncryptionUtil.KEY_TYPE_PIN, pinHeader.keyType)
        assertEquals(BackupEncryptionUtil.PIN_FORMAT_VERSION, pinHeader.format)
        assertEquals(BackupEncryptionUtil.PIN_PBKDF2_ITERATIONS, pinHeader.iterations)

        val legacyHeader = BackupEncryptionUtil.readHeader(BackupEncryptionUtil.encrypt(plain, "me@example.com"))!!
        assertTrue(legacyHeader.encrypted)
        assertFalse(legacyHeader.isPinProtected)
        assertEquals(2, legacyHeader.format)
        assertEquals(120_000, legacyHeader.iterations)

        val plainHeader = BackupEncryptionUtil.readHeader(plain)!!
        assertFalse(plainHeader.encrypted)
        assertFalse(plainHeader.isPinProtected)

        assertNull(BackupEncryptionUtil.readHeader("not json"))
        assertNull(BackupEncryptionUtil.readHeader("{broken"))
    }

    private fun newDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    @Test
    fun legacyEmailKeyBackupStillRestores() = runBlocking {
        val source = newDb()
        val target = newDb()
        try {
            source.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "HDFC", accountNumberMasked = "XX1234"))
            val legacy = BackupEncryptionUtil.encrypt(BackupService.generateBackupJsonObject(source).toString(), "me@example.com")
            val result = BackupService.restoreBackupJson(legacy, target, clearExisting = true, passphrase = "me@example.com")
            assertTrue(result.message, result.success)
            assertEquals(1, target.accountDao().getAllAccountsList().size)
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun pinBackupRestoresWithSavedPinAndLeavesDataAloneWithoutIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = newDb()
        val target = newDb()
        try {
            source.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "HDFC", accountNumberMasked = "XX1234"))
            target.accountDao().insertAccount(AccountEntity(accountName = "Existing", bankName = "SBI", accountNumberMasked = "XX9999"))
            val locked = BackupEncryptionUtil.encryptWithPin(BackupService.generateBackupJsonObject(source).toString(), "482913")

            // No PIN available and no screen to ask on: fails clearly, nothing changes
            val noPin = BackupService.restoreBackupJson(locked, target, clearExisting = true)
            assertFalse(noPin.success)
            assertTrue(noPin.pinProblem)
            assertEquals(listOf("Existing"), target.accountDao().getAllAccountsList().map { it.accountName })

            // Wrong PIN saved on the phone: still fails cleanly, nothing changes
            val userKey = BackupPinStore.activeUserKey(context)
            BackupPinStore.set(context, userKey, "111111")
            val wrong = BackupService.restoreBackupJson(locked, target, clearExisting = true, context = context)
            assertFalse(wrong.success)
            assertTrue(wrong.pinProblem)
            assertEquals(listOf("Existing"), target.accountDao().getAllAccountsList().map { it.accountName })

            // Right PIN saved: restores
            BackupPinStore.set(context, userKey, "482913")
            val ok = BackupService.restoreBackupJson(locked, target, clearExisting = true, context = context)
            assertTrue(ok.message, ok.success)
            assertEquals(listOf("Main"), target.accountDao().getAllAccountsList().map { it.accountName })
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun serverBackupIsPinLockedAndNeverPlain() = runBlocking {
        val source = newDb()
        val target = newDb()
        try {
            source.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "HDFC", accountNumberMasked = "XX1234"))
            val raw = BackupService.generateBackupJsonObject(source).toString()

            // No PIN: nothing to upload
            assertNull(BackupService.serverBackupPayload(raw, null))
            assertNull(BackupService.serverBackupPayload(raw, ""))

            // With a PIN: the same locked format as Drive and file backups, no readable records
            val locked = BackupService.serverBackupPayload(raw, "482913")!!
            assertTrue(BackupEncryptionUtil.isPinProtected(locked))
            assertFalse(locked.contains("XX1234"))

            // The server adds its own fields to what it stores; the backup still opens with the PIN
            val stored = org.json.JSONObject(locked).apply {
                put("application", "Yosan Finance")
                put("backup_id", "abc")
                put("version", 3)
                put("transaction_count", 0)
                put("checksum", "x")
                put("updated_at", "2026-12-12T00:00:00Z")
            }.toString()
            assertEquals(raw, BackupEncryptionUtil.decryptWithPin(stored, "482913"))
            val context = ApplicationProvider.getApplicationContext<Context>()
            BackupPinStore.set(context, BackupPinStore.activeUserKey(context), "482913")
            val restored = BackupService.restoreBackupJson(stored, target, clearExisting = true, context = context)
            assertTrue(restored.message, restored.success)
            assertEquals(listOf("Main"), target.accountDao().getAllAccountsList().map { it.accountName })

            // Old plain server backups still restore
            val plainTarget = newDb()
            try {
                val plain = BackupService.restoreBackupJson(raw, plainTarget, clearExisting = true)
                assertTrue(plain.message, plain.success)
                assertEquals(1, plainTarget.accountDao().getAllAccountsList().size)
            } finally {
                plainTarget.close()
            }
        } finally {
            source.close()
            target.close()
        }
    }
}
