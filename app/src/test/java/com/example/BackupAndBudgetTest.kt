package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.*
import com.example.data.remote.ApiClient
import com.example.features.reports.*
import com.example.features.updater.UpdateManager
import com.example.utils.BackupEncryptionUtil
import com.example.utils.BackupService
import com.example.utils.BudgetPreferences
import com.example.utils.UndoJsonHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupAndBudgetTest {

    @Test
    fun testBackupEncryptionAndDecryption() {
        val samplePlainJson = """{"application":"Yosan Finance","accounts":[{"name":"Main Bank","balance":25000.0}]}"""
        val passphrase = "my-secure-password-123"

        // 1. Encrypt
        val encryptedJson = BackupEncryptionUtil.encrypt(samplePlainJson, passphrase)
        assertTrue(BackupEncryptionUtil.isEncrypted(encryptedJson))
        assertFalse(encryptedJson.contains("Main Bank"))

        // 2. Decrypt with correct passphrase
        val decryptedJson = BackupEncryptionUtil.decrypt(encryptedJson, passphrase)
        assertEquals(samplePlainJson, decryptedJson)

        // 3. Verify upgraded 120,000 iteration metadata in envelope
        assertTrue(encryptedJson.contains("\"iterations\":120000") || encryptedJson.contains("\"iterations\": 120000"))
    }

    @Test
    fun testDecryptionFailsWithWrongPassphrase() {
        val samplePlainJson = """{"application":"Yosan Finance","secret":"sensitive_banking_data"}"""
        val encryptedJson = BackupEncryptionUtil.encrypt(samplePlainJson, "correct_password")

        try {
            BackupEncryptionUtil.decrypt(encryptedJson, "wrong_password")
            fail("Expected exception when decrypting with incorrect password")
        } catch (_: Exception) {
            // Expected
        }
    }

    @Test
    fun testTransparentHandlingOfPlainJson() {
        val plainJson = """{"application":"Yosan Finance","version":1}"""
        assertFalse(BackupEncryptionUtil.isEncrypted(plainJson))
        // Calling decrypt on plain JSON returns it intact
        val result = BackupEncryptionUtil.decrypt(plainJson, null)
        assertEquals(plainJson, result)
    }

    @Test
    fun testBudgetPreferencesAndEvaluation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val budgetPrefs = BudgetPreferences(context)

        budgetPrefs.monthlyBudget = 50000.0
        assertEquals(50000.0, budgetPrefs.monthlyBudget, 0.01)

        budgetPrefs.setCategoryBudget("Dining", 6000.0)
        assertEquals(6000.0, budgetPrefs.getCategoryBudget("Dining"), 0.01)

        val evalNormal = budgetPrefs.evaluateCategoryBudget("Dining", 3000.0)
        assertNotNull(evalNormal)
        assertFalse(evalNormal!!.isOverBudget)
        assertFalse(evalNormal.isNearBudget)
        assertEquals(50.0, evalNormal.percentageUsed, 0.01)

        val evalNear = budgetPrefs.evaluateCategoryBudget("Dining", 5000.0)
        assertNotNull(evalNear)
        assertFalse(evalNear!!.isOverBudget)
        assertTrue(evalNear.isNearBudget)

        val evalOver = budgetPrefs.evaluateCategoryBudget("Dining", 7500.0)
        assertNotNull(evalOver)
        assertTrue(evalOver!!.isOverBudget)
    }

    @Test
    fun testFinancialInsightsWithBudgetAlerts() {
        val summary = DashboardSummary(
            totalIncome = 80000.0,
            totalExpense = 65000.0,
            netSavings = 15000.0,
            totalOutstanding = 0.0,
            companyExpense = 0.0
        )
        val breakdown = listOf(
            CategoryExpenseItem(categoryName = "Food & Dining", amount = 25000.0, percentage = 38.46f, colorHex = "#EF4444", count = 10)
        )

        // Case 1: Total expense (65,000) exceeds monthly budget (60,000)
        val insightsOver = FinancialCalculationService.generateInsights(
            summary = summary,
            categoryBreakdown = breakdown,
            monthlyTrends = emptyList(),
            monthlyBudget = 60000.0,
            categoryBudgets = mapOf("food & dining" to 20000.0)
        )

        assertTrue(insightsOver.any { it.title.contains("Monthly Budget Exceeded") })
        assertTrue(insightsOver.any { it.title.contains("Over Budget: Food & Dining") })

        // Case 2: Total expense within budget
        val insightsUnder = FinancialCalculationService.generateInsights(
            summary = summary,
            categoryBreakdown = breakdown,
            monthlyTrends = emptyList(),
            monthlyBudget = 100000.0,
            categoryBudgets = mapOf("food & dining" to 30000.0)
        )
        assertFalse(insightsUnder.any { it.title.contains("Monthly Budget Exceeded") })
        assertFalse(insightsUnder.any { it.title.contains("Over Budget") })
    }

    @Test
    fun testCustomBaseUrlAllowsLocalhostAndLanIps() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Setting local IP for developer testing
        ApiClient.setCustomBaseUrl(context, "http://192.168.1.15:3000")
        assertEquals("http://192.168.1.15:3000/", ApiClient.getBaseUrl(context))

        // 2. Setting emulator IP
        ApiClient.setCustomBaseUrl(context, "http://10.0.2.2:3000")
        assertEquals("http://10.0.2.2:3000/", ApiClient.getBaseUrl(context))

        // 3. Resetting back to default
        ApiClient.setCustomBaseUrl(context, null)
        assertFalse(ApiClient.getBaseUrl(context).contains("10.0.2.2"))
    }

    @Test
    fun testUpdateManagerSemanticVersionComparison() {
        // Higher minor/patch version
        assertTrue(UpdateManager.isRemoteVersionNewer("v1.2.0", "v1.1.0"))
        assertTrue(UpdateManager.isRemoteVersionNewer("v1.0.5", "v1.0.4"))
        assertTrue(UpdateManager.isRemoteVersionNewer("v2.0.0", "v1.9.9"))

        // Equal version
        assertFalse(UpdateManager.isRemoteVersionNewer("v1.0.0", "v1.0.0"))

        // Older remote version
        assertFalse(UpdateManager.isRemoteVersionNewer("v1.0.0", "v1.0.1"))
    }

    @Test
    fun testBackupAndRestorePreservesSubcategoriesBudgetsAndPending() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val accId = db.accountDao().insertAccount(
                AccountEntity(accountName = "Main", bankName = "HDFC", accountNumberMasked = "XX1234", openingBalance = 1000.0, currentBalance = 1000.0)
            )
            val foodId = db.categoryDao().insertCategory(
                CategoryEntity(name = "Food", type = CategoryType.EXPENSE, colorHex = "#EF4444")
            )
            val coffeeId = db.categoryDao().insertCategory(
                CategoryEntity(name = "Coffee", type = CategoryType.EXPENSE, colorHex = "#EF4444", parentCategoryId = foodId)
            )

            db.transactionDao().insertTransaction(
                TransactionEntity(
                    accountId = accId,
                    transactionDate = "2026-12-01",
                    description = "Starbucks",
                    debitAmount = 250.0,
                    amount = 250.0,
                    transactionType = TransactionType.EXPENSE,
                    categoryId = foodId,
                    categoryName = "Food",
                    subcategoryId = coffeeId,
                    subcategoryName = "Coffee",
                    isCategorized = true,
                    categorizationConfidence = 1.0f
                )
            )
            db.transactionDao().insertTransaction(
                TransactionEntity(
                    accountId = accId,
                    transactionDate = "2026-12-02",
                    description = "Unknown UPI",
                    debitAmount = 100.0,
                    amount = 100.0,
                    transactionType = TransactionType.EXPENSE,
                    categoryId = null,
                    categoryName = "Uncategorized",
                    subcategoryId = null,
                    subcategoryName = null,
                    isCategorized = false,
                    categorizationConfidence = 0.0f
                )
            )
            db.budgetDao().insertBudget(
                BudgetEntity(
                    categoryId = foodId,
                    subcategoryId = coffeeId,
                    monthYear = "2026-12",
                    budgetAmount = 3000.0
                )
            )
            db.pendingTransactionDao().insert(
                PendingTransactionEntity(
                    amount = 450.0,
                    transactionType = TransactionType.EXPENSE,
                    description = "SMS Coffee",
                    merchant = "Cafe",
                    categoryId = null,
                    categoryName = "Uncategorized",
                    transactionDate = "2026-12-03",
                    source = "SMS",
                    rawMessage = "Spent Rs 450",
                    deduplicationKey = "sms_450_20261203"
                )
            )

            val backupJson = BackupService.generateBackupJsonObject(db).toString()

            val restoredDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val restoreResult = BackupService.restoreBackupJson(backupJson, restoredDb, clearExisting = true)
                assertTrue(restoreResult.success)

                val restoredTxs = restoredDb.transactionDao().getAllTransactionsList().sortedBy { it.transactionDate }
                assertEquals(2, restoredTxs.size)
                assertEquals("Food", restoredTxs[0].categoryName)
                assertEquals(coffeeId, restoredTxs[0].subcategoryId)
                assertEquals("Coffee", restoredTxs[0].subcategoryName)
                assertTrue(restoredTxs[0].isCategorized)

                assertEquals("Uncategorized", restoredTxs[1].categoryName)
                assertNull(restoredTxs[1].categoryId)
                assertNull(restoredTxs[1].subcategoryId)
                assertNull(restoredTxs[1].subcategoryName)
                assertFalse(restoredTxs[1].isCategorized)

                val restoredBudgets = restoredDb.budgetDao().getAllBudgetsList()
                assertEquals(1, restoredBudgets.size)
                assertEquals(coffeeId, restoredBudgets[0].subcategoryId)
                assertEquals(3000.0, restoredBudgets[0].budgetAmount, 0.01)

                val restoredPending = restoredDb.pendingTransactionDao().getAllPendingTransactionsList()
                assertEquals(1, restoredPending.size)
                assertEquals("Uncategorized", restoredPending[0].categoryName)
            } finally {
                restoredDb.close()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun testUndoJsonHelperPreservesSubcategoryFields() {
        val txs = listOf(
            TransactionEntity(
                id = 10L,
                accountId = 1L,
                transactionDate = "2026-12-01",
                description = "Cafe",
                debitAmount = 150.0,
                amount = 150.0,
                transactionType = TransactionType.EXPENSE,
                categoryId = 2L,
                categoryName = "Food",
                subcategoryId = 5L,
                subcategoryName = "Coffee",
                isCategorized = true
            ),
            TransactionEntity(
                id = 11L,
                accountId = 1L,
                transactionDate = "2026-12-01",
                description = "Other",
                debitAmount = 50.0,
                amount = 50.0,
                transactionType = TransactionType.EXPENSE,
                categoryId = null,
                categoryName = "Uncategorized",
                subcategoryId = null,
                subcategoryName = null,
                isCategorized = false
            )
        )
        val json = UndoJsonHelper.serializeTransactions(txs)
        val restored = UndoJsonHelper.deserializeTransactions(json)
        assertEquals(2, restored.size)
        assertEquals(5L, restored[0].subcategoryId)
        assertEquals("Coffee", restored[0].subcategoryName)
        assertNull(restored[1].subcategoryId)
        assertNull(restored[1].subcategoryName)
        assertFalse(restored[1].isCategorized)
    }

    @Test
    fun testTransactionDaoClearsSubcategoryAndResetsUncategorized() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val accId = db.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "SBI", accountNumberMasked = "XX5678"))
            val txId = db.transactionDao().insertTransaction(
                TransactionEntity(
                    accountId = accId,
                    transactionDate = "2026-12-01",
                    description = "Latte",
                    debitAmount = 200.0,
                    amount = 200.0,
                    transactionType = TransactionType.EXPENSE,
                    categoryId = 1L,
                    categoryName = "Food",
                    subcategoryId = 9L,
                    subcategoryName = "Coffee",
                    isCategorized = true,
                    categorizationConfidence = 1.0f
                )
            )
            db.transactionDao().clearSubcategoryFromTransactions(9L, 1L, "Coffee")
            val afterSubClear = db.transactionDao().getTransactionById(txId)!!
            assertNull(afterSubClear.subcategoryId)
            assertNull(afterSubClear.subcategoryName)
            assertEquals("Food", afterSubClear.categoryName)

            db.transactionDao().updateTransactionCategory(txId, null, "Uncategorized", TransactionType.EXPENSE)
            val afterUncat = db.transactionDao().getTransactionById(txId)!!
            assertNull(afterUncat.categoryId)
            assertEquals("Uncategorized", afterUncat.categoryName)
            assertFalse(afterUncat.isCategorized)
            assertEquals(0.0f, afterUncat.categorizationConfidence, 0.001f)
        } finally {
            db.close()
        }
    }
}
