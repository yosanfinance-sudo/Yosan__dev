package com.example

import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.AccountType
import com.example.data.local.entity.PendingTransactionEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.transactions.BulkReviewTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkReviewToolsTest {

    private fun tx(id: Long, desc: String = "UPI cafe", amount: Double = 120.0, date: String = "2026-11-02", balance: Double? = 5000.0, ref: String = "") =
        TransactionEntity(
            id = id, accountId = 2, transactionDate = date, description = desc,
            debitAmount = amount, amount = amount, transactionType = TransactionType.EXPENSE,
            balanceAfterTransaction = balance, referenceNumber = ref
        )

    private fun pending(id: Long, amount: Double = 250.0, accountId: Long = 2, date: String = "2026-11-05", ref: String? = null, type: TransactionType = TransactionType.EXPENSE) =
        PendingTransactionEntity(
            id = id, amount = amount, transactionType = type, description = "Paid $amount", merchant = null,
            accountId = accountId, referenceNumber = ref, transactionDate = date, source = "SMS", rawMessage = "", deduplicationKey = "k$id"
        )

    private val accounts = listOf(
        AccountEntity(id = 2, accountName = "HDFC Savings", bankName = "HDFC Bank", accountNumberMasked = "1234", accountType = AccountType.BANK)
    )

    @Test
    fun duplicateCopiesKeepTheOldestRow() {
        val rows = listOf(tx(5), tx(3), tx(9), tx(4, desc = "Other"))
        assertEquals(listOf(5L, 9L), BulkReviewTools.duplicateCopies(rows).map { it.id })
    }

    @Test
    fun sameAmountWithDifferentBalanceIsNotADuplicate() {
        // Two real coffees on one day: the running balance tells them apart
        val rows = listOf(tx(1, balance = 5000.0), tx(2, balance = 4880.0))
        assertTrue(BulkReviewTools.duplicateCopies(rows).isEmpty())
    }

    @Test
    fun transferAndOfficialRowsAreNeverRemoved() {
        val rows = listOf(tx(1), tx(2).copy(transferId = "T1"), tx(3).copy(categoryName = "Official Expense"))
        assertTrue(BulkReviewTools.duplicateCopies(rows).isEmpty())
    }

    @Test
    fun pendingFilterAppliesEveryCondition() {
        val filter = BulkReviewTools.PendingFilter(
            accountId = 2, type = TransactionType.EXPENSE, dateFrom = "2026-11-01", dateTo = "2026-11-30", minAmount = "100", maxAmount = "300"
        )
        assertEquals(6, filter.activeCount)
        assertTrue(filter.matches(pending(1), accounts))
        assertFalse(filter.matches(pending(2, amount = 301.0), accounts))
        assertFalse(filter.matches(pending(3, date = "2026-12-01"), accounts))
        assertFalse(filter.matches(pending(4, accountId = 7), accounts))
        assertFalse(filter.matches(pending(5, type = TransactionType.INCOME), accounts))
        // Unparseable fields are ignored rather than matching nothing
        assertEquals(0, BulkReviewTools.PendingFilter(dateFrom = "11/2026", minAmount = "abc").activeCount)
    }

    @Test
    fun unmatchedBankSelectsRowsWithoutAKnownAccount() {
        val filter = BulkReviewTools.PendingFilter(accountId = BulkReviewTools.UNMATCHED_ACCOUNT)
        assertTrue(filter.matches(pending(1, accountId = 0), accounts))
        assertFalse(filter.matches(pending(2, accountId = 2), accounts))
    }

    @Test
    fun pendingDuplicatesFindStatementMatchesAndRepeats() {
        val statement = listOf(tx(1, amount = 250.0, date = "2026-11-05"))
        val list = listOf(pending(10), pending(11, amount = 99.0, ref = "R1"), pending(12, amount = 99.0, ref = "R1"), pending(13, amount = 42.0))
        assertEquals(listOf(10L, 12L), BulkReviewTools.pendingDuplicates(list, statement).map { it.id })
    }
}
