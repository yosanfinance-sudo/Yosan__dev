package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.utils.AppPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfficialExpenseKeywordTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun keywordIsEmptyByDefault() {
        val prefs = AppPreferences(context)
        assertEquals("", prefs.officialExpenseKeyword)
        assertEquals("", prefs.getOfficialExpenseKeywordForUser("someone@example.com"))
    }

    @Test
    fun keywordCanBeSetAndCleared() {
        val prefs = AppPreferences(context)
        prefs.setOfficialExpenseKeywordForUser("someone@example.com", "  Acme ")
        assertEquals("Acme", prefs.getOfficialExpenseKeywordForUser("someone@example.com"))
        prefs.setOfficialExpenseKeywordForUser("someone@example.com", "")
        prefs.officialExpenseKeyword = ""
        assertEquals("", prefs.getOfficialExpenseKeywordForUser("someone@example.com"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfficialKeywordTaggerTest {

    private fun newDb(): com.example.data.local.AppDatabase =
        androidx.room.Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), com.example.data.local.AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private fun expense(desc: String) = com.example.data.local.entity.TransactionEntity(
        transactionDate = "2026-12-01", description = desc, debitAmount = 500.0, amount = 500.0
    )

    @Test
    fun changingKeywordRevertsItsTagsAndClaimsAndUndoReapplies() = kotlinx.coroutines.runBlocking {
        val db = newDb()
        try {
            val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger(db)
            val acmeId = db.transactionDao().insertTransaction(expense("ACME travel booking"))
            val lunchId = db.transactionDao().insertTransaction(expense("Lunch"))

            val before = tagger.tag("Acme")
            assertEquals(listOf(acmeId), before.map { it.id })
            assertEquals("Official Expense", db.transactionDao().getTransactionById(acmeId)!!.categoryName)
            assertEquals("Uncategorized", db.transactionDao().getTransactionById(lunchId)!!.categoryName)

            val claimId = db.companyExpenseDao().insertCompanyExpense(
                com.example.data.local.entity.CompanyExpenseEntity(date = "2026-12-01", amount = 500.0, reason = "ACME travel booking", category = "Official Expense")
            )
            tagger.rememberLoggedClaim(acmeId, claimId)

            // A keyword that still matches keeps the tag
            assertTrue(tagger.revert("acme", null).official.isEmpty())

            val reverted = tagger.revert("", null)
            assertEquals(listOf(acmeId), reverted.official.map { it.id })
            val back = db.transactionDao().getTransactionById(acmeId)!!
            assertEquals("Uncategorized", back.categoryName)
            assertNull(back.categoryId)
            assertFalse(back.isCategorized)
            assertNull(db.companyExpenseDao().getExpenseById(claimId))

            tagger.reapply(reverted.official, reverted.restored)
            assertEquals("Official Expense", db.transactionDao().getTransactionById(acmeId)!!.categoryName)
            // ...and it can be reverted again afterwards
            assertEquals(1, tagger.revert("", null).official.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun removingKeywordDropsEveryClaimItAloneMadeOfficial() = kotlinx.coroutines.runBlocking {
        val db = newDb()
        try {
            val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger(db)
            // Already categorised, so never re-filed, but the keyword logged a claim for it
            db.transactionDao().insertTransaction(expense("ACME taxi").copy(categoryName = "Travel", isCategorized = true))
            // The user filed this one as official themselves
            db.transactionDao().insertTransaction(expense("Hotel stay").copy(categoryName = "Official Expense", isCategorized = true))
            fun claim(reason: String, notes: String = "") = com.example.data.local.entity.CompanyExpenseEntity(
                date = "2026-12-01", amount = 500.0, reason = reason, category = "Official Expense",
                companyName = "Corporate", paymentMethod = "Corporate Card / UPI", notes = notes
            )
            val keywordClaim = db.companyExpenseDao().insertCompanyExpense(claim("ACME taxi"))
            val userFiledClaim = db.companyExpenseDao().insertCompanyExpense(claim("Hotel stay"))
            val editedClaim = db.companyExpenseDao().insertCompanyExpense(claim("ACME taxi", notes = "receipt sent"))

            // Still matched by the new keyword list: kept
            tagger.revert("Globex, Acme", null)
            assertNotNull(db.companyExpenseDao().getExpenseById(keywordClaim))

            tagger.revert("", null)
            assertNull(db.companyExpenseDao().getExpenseById(keywordClaim))
            assertNotNull(db.companyExpenseDao().getExpenseById(userFiledClaim))
            assertNotNull(db.companyExpenseDao().getExpenseById(editedClaim))
        } finally {
            db.close()
        }
    }

    @Test
    fun revertLeavesTransactionsTheUserMovedAndHandlesLegacyTags() = kotlinx.coroutines.runBlocking {
        val db = newDb()
        try {
            val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger(db)
            val movedId = db.transactionDao().insertTransaction(expense("Acme hotel"))
            tagger.tag("Acme")
            db.transactionDao().updateTransactionCategory(movedId, null, "Travel", com.example.data.local.entity.TransactionType.EXPENSE)
            assertTrue(tagger.revert("", null).official.isEmpty())
            assertEquals("Travel", db.transactionDao().getTransactionById(movedId)!!.categoryName)

            // Tagged by the old implicit "Company" keyword before tags were remembered
            val db2 = newDb()
            try {
                val legacyId = db2.transactionDao().insertTransaction(
                    expense("XYZ COMPANY PVT LTD").copy(categoryName = "Official Expense", isCategorized = true, categorizationConfidence = 1f)
                )
                val legacy = com.example.features.transactions.coordinator.OfficialKeywordTagger(db2).revert("", "Company")
                assertEquals(listOf(legacyId), legacy.official.map { it.id })
                assertEquals("Uncategorized", db2.transactionDao().getTransactionById(legacyId)!!.categoryName)
            } finally {
                db2.close()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun blankKeywordNeverMatches() {
        assertFalse(com.example.features.transactions.coordinator.OfficialKeywordTagger.matchesKeyword("", "Company"))
        assertTrue(com.example.features.transactions.coordinator.OfficialKeywordTagger.matchesKeyword("company", "XYZ Company Ltd"))
        assertFalse(com.example.features.transactions.coordinator.OfficialKeywordTagger.matchesKeyword("company", "Companyx"))
    }

    @Test
    fun keywordSplitByAStatementWrapStillMatches() {
        val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger
        assertTrue(tagger.matchesKeyword("company", "YESB0YBLUPI/UPI/634212185772/compa ny /BRANCH"))
        assertTrue(tagger.matchesKeyword("company", "co mp any"))
        assertFalse(tagger.matchesKeyword("company", "compa nyx"))
        assertTrue(tagger.isOfficialCategoryName("Official Expenses"))
        assertTrue(tagger.isOfficialCategoryName("official expense"))
        assertFalse(tagger.isOfficialCategoryName("Food"))
    }

    @Test
    fun anyOfSeveralKeywordsMatches() {
        val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger
        assertEquals(listOf("Acme", "Client X"), tagger.keywords(" Acme ,, Client X; "))
        assertTrue(tagger.matchesKeyword("Acme, Client X", "Cab for client x meeting"))
        assertTrue(tagger.matchesKeyword("Acme; Client X", "ACME travel"))
        assertFalse(tagger.matchesKeyword("Acme, Client X", "Client lunch"))
        assertTrue(tagger.isOfficialCandidate(expense("Hotel Globex"), "Acme, Globex"))
    }

    @Test
    fun withNoKeywordOnlyUserFiledRowsAreOfficialCandidates() {
        val tagger = com.example.features.transactions.coordinator.OfficialKeywordTagger
        // Built-in words no longer flag anything while the user has no keyword
        listOf("XYZ COMPANY PVT LTD", "Official lunch", "Corporate card", "Reimbursement", "corp claim").forEach { desc ->
            assertFalse(desc, tagger.isOfficialCandidate(expense(desc), ""))
            assertFalse(desc, tagger.isOfficialCandidate(expense(desc), "   "))
        }
        // Filed by the user as official
        assertTrue(tagger.isOfficialCandidate(expense("Taxi").copy(categoryName = "Official Expense"), ""))
        // The user's own keyword
        assertTrue(tagger.isOfficialCandidate(expense("ACME travel"), "Acme"))
        assertFalse(tagger.isOfficialCandidate(expense("Lunch"), "Acme"))
        // Credits are never official expenses
        assertFalse(tagger.isOfficialCandidate(
            com.example.data.local.entity.TransactionEntity(
                transactionDate = "2026-12-01", description = "ACME refund", creditAmount = 500.0, amount = 500.0,
                transactionType = com.example.data.local.entity.TransactionType.INCOME
            ), "Acme"
        ))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfficialKeywordPerUserTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun anotherAccountsKeywordDoesNotApply() {
        val prefs = AppPreferences(context)
        prefs.setOfficialExpenseKeywordForUser("a@example.com", "Acme")
        assertEquals("Acme", prefs.getOfficialExpenseKeywordForUser("a@example.com"))
        // b@ never set one: it must not inherit a@'s keyword through the global value
        assertEquals("", prefs.getOfficialExpenseKeywordForUser("b@example.com"))
    }
}
