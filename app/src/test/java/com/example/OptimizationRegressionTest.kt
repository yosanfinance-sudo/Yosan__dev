package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.auth.GoogleAuthManager
import com.example.features.rules.CategorizationEngine
import com.example.features.transactions.data.TransactionRepository
import com.example.utils.AppPreferences
import com.example.utils.RememberedAccount
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OptimizationRegressionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val indexed = listOf("accountId", "transactionDate", "referenceNumber", "syncId", "importId", "transferId")

    @Before
    fun setup() = AppDatabase.closeAllDatabases()

    @After
    fun tearDown() {
        AppDatabase.closeAllDatabases()
        AppPreferences(context).clearAll()
    }

    private fun tx(description: String, accountId: Long, debit: Double = 0.0, category: String = "Uncategorized") = TransactionEntity(
        accountId = accountId, transactionDate = "2026-01-01", description = description,
        debitAmount = debit, amount = debit, categoryName = category
    )

    @Test
    fun migration15To16KeepsRowsAndAddsIndices() = runBlocking {
        val user = "migration@example.com"
        val original = AppDatabase.getDatabaseForUser(context, user)
        original.transactionDao().insertTransaction(tx("keep me", 1, 12.5))
        // First-run seeding writes in the background: let it finish before closing the file
        repeat(100) { if (original.userProfileDao().getUserProfileOnce() == null) Thread.sleep(20) }
        AppDatabase.closeAllDatabases()

        // Rewind the file to the version 15 layout: same columns, no indices
        val file = context.getDatabasePath(AppDatabase.getDatabaseFileName(context, user))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            indexed.forEach { db.execSQL("DROP INDEX index_transactions_$it") }
            db.version = 15
        }

        val migrated = AppDatabase.getDatabaseForUser(context, user)
        val rows = migrated.transactionDao().getAllTransactionsList()
        assertEquals(listOf("keep me"), rows.map { it.description })
        assertEquals(12.5, rows.single().debitAmount, 0.001)
        assertEquals(16, migrated.openHelper.readableDatabase.version)
        migrated.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='index' AND name LIKE 'index_transactions_%'").use {
            assertEquals(indexed.size, it.count)
        }
    }

    @Test
    fun balanceQueryCoversOwnAndUnassignedRowsOnly() = runBlocking {
        val db = AppDatabase.getDatabaseForUser(context, "balance@example.com")
        val main = db.accountDao().insertAccount(AccountEntity(accountName = "Main", bankName = "B", accountNumberMasked = "X", openingBalance = 100.0, isDefault = true))
        val other = db.accountDao().insertAccount(AccountEntity(accountName = "Other", bankName = "B", accountNumberMasked = "X", openingBalance = 50.0, isDefault = false))
        db.transactionDao().insertTransactions(listOf(tx("own", main, 10.0), tx("legacy", 0, 5.0), tx("other", other, 7.0)))

        val repository = TransactionRepository(db)
        repository.recalculateAccountBalance(main)
        repository.recalculateAccountBalance(other)

        assertEquals(85.0, db.accountDao().getAccountById(main)!!.currentBalance, 0.001)
        assertEquals(43.0, db.accountDao().getAccountById(other)!!.currentBalance, 0.001)
    }

    @Test
    fun uncategorizedQueryIgnoresCase() = runBlocking {
        val dao = AppDatabase.getDatabaseForUser(context, "uncat@example.com").transactionDao()
        dao.insertTransactions(listOf(tx("a", 1), tx("b", 1, category = "UNCATEGORIZED"), tx("c", 1, category = "Food")))
        assertEquals(setOf("a", "b"), dao.getUncategorizedTransactions().map { it.description }.toSet())
    }

    private fun rule(keyword: String, match: MatchType) = CategorizationRuleEntity(
        keyword = keyword, categoryId = 1, categoryName = "Cat", transactionType = TransactionType.EXPENSE, matchType = match
    )

    @Test
    fun engineKeepsConfidenceAndRegexSemantics() {
        assertEquals(0.95f, CategorizationEngine.categorize("UPI/ola ride", listOf(rule("ola", MatchType.CONTAINS))).confidence)
        assertEquals(0.85f, CategorizationEngine.categorize("UPI/cola ride", listOf(rule("ola", MatchType.CONTAINS))).confidence)
        // First occurrence is inside a word, a later one stands alone
        assertEquals(0.95f, CategorizationEngine.categorize("cola ola", listOf(rule("ola", MatchType.CONTAINS))).confidence)
        repeat(2) {
            assertEquals("Cat", CategorizationEngine.categorize("order 4521", listOf(rule("\\d{4}", MatchType.REGEX))).categoryName)
            assertNull(CategorizationEngine.categorize("order 4521", listOf(rule("([a-z", MatchType.REGEX))).matchedRule)
        }
    }

    @Test
    fun nothingIsCategorizedWithoutAUserRule() {
        listOf("Chai Point", "SWIGGY", "zzz").forEach {
            val result = CategorizationEngine.categorize(it, emptyList())
            assertEquals("Uncategorized", result.categoryName)
            assertNull(result.subcategoryName)
            assertEquals(0f, result.confidence)
        }
        val pay = CategorizationEngine.categorize("SALARY JAN", emptyList(), isCredit = true)
        assertEquals("Uncategorized" to TransactionType.INCOME, pay.categoryName to pay.transactionType)
    }

    @Test
    fun rememberedEmailIsStoredOnce() {
        val prefs = AppPreferences(context)
        prefs.saveRememberedAccount(RememberedAccount(email = "Me@Gmail.com", name = "Me"))
        prefs.saveRememberedAccount(RememberedAccount(email = " me@gmail.com ", name = "Me"))
        prefs.saveRememberedAccount(RememberedAccount(email = "ME@GMAIL.COM", name = "Me"))
        assertEquals(listOf("me@gmail.com"), prefs.getRememberedAccounts().map { it.email })
        assertTrue(prefs.lastUserEmail == "me@gmail.com")
    }

    @Test
    fun nameThatOnlyRepeatsTheEmailIsDetected() {
        val email = "asha.rao@gmail.com"
        listOf("Asha Rao", "asha.rao", email, "").forEach { assertTrue(it, GoogleAuthManager.isNameDerivedFromEmail(it, email)) }
        assertFalse(GoogleAuthManager.isNameDerivedFromEmail("Work Profile", email))
        assertFalse(GoogleAuthManager.isNameDerivedFromEmail("Offline User", "guest"))
    }
}
