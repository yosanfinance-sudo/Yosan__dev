package com.example.features.transactions.data

import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType

/**
 * Derives an account's current balance from its opening balance and its remaining transactions.
 * The balance is always recomputed from scratch, so inserts, edits and deletes (single, bulk,
 * per-statement or all) all converge on the same value. With no transactions it is the opening balance.
 */
object AccountBalanceCalculator {

    private val CREDIT_TYPES = setOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING)
    private val DEBIT_TYPES = setOf(TransactionType.EXPENSE, TransactionType.LENDING, TransactionType.INVESTMENT)

    fun resolveCredit(tx: TransactionEntity): Double = when {
        tx.creditAmount > 0.0 -> tx.creditAmount
        tx.transactionType in CREDIT_TYPES && tx.amount > 0.0 -> tx.amount
        else -> 0.0
    }

    fun resolveDebit(tx: TransactionEntity): Double = when {
        tx.debitAmount > 0.0 -> tx.debitAmount
        tx.transactionType in DEBIT_TYPES && tx.amount > 0.0 -> tx.amount
        else -> 0.0
    }

    fun compute(openingBalance: Double, txs: List<TransactionEntity>): Double {
        val latestTxWithBalance = txs
            .filter { it.balanceAfterTransaction != null }
            .maxWithOrNull(compareBy<TransactionEntity> { it.transactionDate }.thenBy { it.id })

        val snapshot = latestTxWithBalance?.balanceAfterTransaction
        return if (latestTxWithBalance != null && snapshot != null) {
            val subsequent = txs.filter {
                (it.transactionDate > latestTxWithBalance.transactionDate) ||
                    (it.transactionDate == latestTxWithBalance.transactionDate && it.id > latestTxWithBalance.id)
            }
            snapshot + subsequent.sumOf { resolveCredit(it) } - subsequent.sumOf { resolveDebit(it) }
        } else {
            openingBalance + txs.sumOf { resolveCredit(it) } - txs.sumOf { resolveDebit(it) }
        }
    }
}
