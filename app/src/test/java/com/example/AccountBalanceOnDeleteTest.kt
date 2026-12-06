package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.transactions.data.AccountBalanceCalculator
import com.example.features.transactions.data.TransactionRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class AccountBalanceCalculatorTest {

    private fun tx(id: Long, date: String, debit: Double = 0.0, credit: Double = 0.0, balance: Double? = null) =
        TransactionEntity(
            id = id, transactionDate = date, description = "t$id",
            debitAmount = debit, creditAmount = credit, amount = if (debit > 0) debit else credit,
            transactionType = if (debit > 0) TransactionType.EXPENSE else TransactionType.INCOME,
            balanceAfterTransaction = balance
        )

    @Test
    fun noTransactionsLeavesOpeningBalance() {
        assertEquals(2500.0, AccountBalanceCalculator.compute(2500.0, emptyList()), 0.001)
        assertEquals(0.0, AccountBalanceCalculator.compute(0.0, emptyList()), 0.001)
    }

    @Test
    fun withoutSnapshotsUsesOpeningPlusFlows() {
        val txs = listOf(tx(1, "2026-11-01", credit = 1000.0), tx(2, "2026-11-02", debit = 300.0))
        assertEquals(1700.0, AccountBalanceCalculator.compute(1000.0, txs), 0.001)
    }

    @Test
    fun latestStatementBalanceWinsAndLaterRowsApply() {
        val txs = listOf(
            tx(1, "2026-11-01", debit = 100.0, balance = 9900.0),
            tx(2, "2026-11-05", debit = 400.0, balance = 9500.0),
            tx(3, "2026-11-06", credit = 50.0)
        )
        assertEquals(9550.0, AccountBalanceCalculator.compute(0.0, txs), 0.001)
        // Deleting the newest statement row falls back to the previous snapshot
        assertEquals(9950.0, AccountBalanceCalculator.compute(0.0, txs.filter { it.id != 2L }), 0.001)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccountBalanceOnDeleteTest {

    private fun newDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    @Test
    fun deletingTransactionsRecomputesBalancesDownToOpening() = runBlocking {
        val db = newDb()
        try {
            val repo = TransactionRepository(db)
            val primary = db.accountDao().insertAccount(
                AccountEntity(accountName = "Savings", bankName = "Bank", accountNumberMasked = "1234", openingBalance = 1000.0, isDefault = true)
            )
            val other = db.accountDao().insertAccount(
                AccountEntity(accountName = "Wallet", bankName = "Cash", accountNumberMasked = "", openingBalance = 0.0)
            )
            // An imported row left unassigned (accountId 0) counts towards the primary account
            val unassignedId = repo.insertTransaction(
                TransactionEntity(accountId = 0, transactionDate = "2026-11-01", description = "Import", debitAmount = 200.0, amount = 200.0, balanceAfterTransaction = 5000.0)
            )
            repo.recalculateAllAccountBalances()
            repo.insertTransaction(
                TransactionEntity(accountId = other, transactionDate = "2026-11-02", description = "Top up", creditAmount = 300.0, amount = 300.0, transactionType = TransactionType.INCOME)
            )
            assertEquals(5000.0, db.accountDao().getAccountById(primary)!!.currentBalance, 0.001)
            assertEquals(300.0, db.accountDao().getAccountById(other)!!.currentBalance, 0.001)

            // Single delete of the unassigned row must still update the primary account
            repo.deleteTransaction(unassignedId)
            assertEquals(1000.0, db.accountDao().getAccountById(primary)!!.currentBalance, 0.001)

            // Delete everything: every account is back at its opening balance
            db.transactionDao().deleteAllTransactions()
            repo.recalculateAllAccountBalances()
            assertEquals(1000.0, db.accountDao().getAccountById(primary)!!.currentBalance, 0.001)
            assertEquals(0.0, db.accountDao().getAccountById(other)!!.currentBalance, 0.001)
        } finally {
            db.close()
        }
    }
}
