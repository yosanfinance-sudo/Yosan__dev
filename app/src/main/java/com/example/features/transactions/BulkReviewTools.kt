package com.example.features.transactions

import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.PendingTransactionEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure helpers behind the bulk actions of the review lists: conditions for "Approve all" and
 * finding the copies that "Delete all duplicates" removes (the oldest row of each group stays).
 */
object BulkReviewTools {

    private val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    private val WHITESPACE = Regex("""\s+""")

    /** Bank condition value for pending rows whose account wasn't recognised. */
    const val UNMATCHED_ACCOUNT = -1L

    /** Conditions an approve-all applies to. Null / blank means "any". */
    data class PendingFilter(
        val accountId: Long? = null,
        val type: TransactionType? = null,
        val categoryName: String? = null,
        val dateFrom: String = "",
        val dateTo: String = "",
        val minAmount: String = "",
        val maxAmount: String = ""
    ) {
        val activeCount: Int
            get() = listOf(
                accountId != null, type != null, categoryName != null,
                isValidDate(dateFrom), isValidDate(dateTo),
                minAmount.toDoubleOrNull() != null, maxAmount.toDoubleOrNull() != null
            ).count { it }

        fun matches(p: PendingTransactionEntity, accounts: List<AccountEntity>): Boolean =
            matches(p.accountId, p.transactionType, p.categoryName, p.transactionDate, p.amount, accounts)

        fun matches(
            rowAccountId: Long?,
            rowType: TransactionType?,
            rowCategory: String?,
            rowDate: String,
            rowAmount: Double,
            accounts: List<AccountEntity>
        ): Boolean {
            if (accountId != null) {
                val known = rowAccountId != null && accounts.any { it.id == rowAccountId }
                if (accountId == UNMATCHED_ACCOUNT) { if (known) return false } else if (rowAccountId != accountId) return false
            }
            if (type != null && rowType != type) return false
            if (categoryName != null && !categoryName.equals(rowCategory, ignoreCase = true)) return false
            if (isValidDate(dateFrom) && rowDate < dateFrom.trim()) return false
            if (isValidDate(dateTo) && rowDate > dateTo.trim()) return false
            minAmount.toDoubleOrNull()?.let { if (rowAmount < it - 0.005) return false }
            maxAmount.toDoubleOrNull()?.let { if (rowAmount > it + 0.005) return false }
            return true
        }
    }

    fun isValidDate(value: String): Boolean = ISO_DATE.matches(value.trim())

    private fun paise(amount: Double): Long = (amount * 100).roundToLong()

    private fun normalize(text: String): String = text.trim().lowercase().replace(WHITESPACE, " ")

    /**
     * Rows deleting would have side effects beyond the row itself (the other transfer leg, a
     * linked loan, an official-expense claim matched by date and amount), so they are never
     * treated as removable copies.
     */
    private fun isSafeToRemove(tx: TransactionEntity): Boolean =
        tx.transferId.isNullOrBlank() && tx.linkedLoanId == null && tx.advanceId == null &&
            tx.transactionType != TransactionType.LENDING &&
            !com.example.features.transactions.coordinator.OfficialKeywordTagger.isOfficialCategoryName(tx.categoryName)

    private fun duplicateKey(tx: TransactionEntity): String {
        val identity = if (tx.referenceNumber.isNotBlank()) "ref:${normalize(tx.referenceNumber)}" else "desc:${normalize(tx.description)}"
        val balance = tx.balanceAfterTransaction?.let { paise(it).toString() } ?: "-"
        return listOf(tx.accountId, tx.transactionDate, tx.transactionType, paise(tx.amount), identity, balance).joinToString("|")
    }

    /**
     * Statement rows that repeat an earlier row: same account, date, type, amount, reference (or
     * description when there is no reference) and running balance. The lowest id of each group is
     * the original and is kept; the rest are returned.
     */
    fun duplicateCopies(transactions: List<TransactionEntity>): List<TransactionEntity> =
        transactions
            .groupBy { duplicateKey(it) }
            .values
            .filter { it.size > 1 }
            .flatMap { group -> group.sortedBy { it.id }.drop(1).filter { isSafeToRemove(it) } }

    /** True when [pending] is already in the statement (same reference, or same date, amount and type). */
    fun matchesStatement(pending: PendingTransactionEntity, existing: TransactionEntity): Boolean {
        val refMatch = !pending.referenceNumber.isNullOrBlank() && existing.referenceNumber.isNotBlank() &&
            existing.referenceNumber.equals(pending.referenceNumber, ignoreCase = true)
        val dateAmountMatch = existing.transactionDate == pending.transactionDate &&
            abs(existing.amount - pending.amount) < 0.01 &&
            existing.transactionType == pending.transactionType
        return refMatch || dateAmountMatch
    }

    /**
     * Pending rows that are duplicates: already recorded in the statement, or repeating an
     * earlier pending row (same reference, or same date, amount, type and text).
     */
    fun pendingDuplicates(
        pending: List<PendingTransactionEntity>,
        transactions: List<TransactionEntity>
    ): List<PendingTransactionEntity> {
        val seen = HashSet<String>()
        return pending.sortedBy { it.id }.filter { p ->
            val key = if (!p.referenceNumber.isNullOrBlank()) "ref:${normalize(p.referenceNumber)}"
            else listOf(p.transactionDate, p.transactionType, paise(p.amount), normalize(p.description)).joinToString("|")
            val repeatsPending = !seen.add(key)
            repeatsPending || transactions.any { matchesStatement(p, it) }
        }
    }
}
