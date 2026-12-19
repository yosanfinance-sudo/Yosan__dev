package com.example.utils

import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.BudgetEntity
import com.example.data.local.entity.CompanyExpenseEntity
import com.example.data.local.entity.DeletedTransactionEntity
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanRepaymentEntity
import com.example.data.local.entity.StatementImportEntity
import com.example.data.local.entity.TransactionEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

/**
 * Everything a delete removed besides transactions (claims, loans and their repayments, budgets,
 * statement imports, accounts), kept in the undo entry so undoing the delete puts all of it back,
 * not just the transactions. Transactions themselves stay in the undo entry's previous state.
 */
data class DeletedRecords(
    val companyExpenses: List<CompanyExpenseEntity> = emptyList(),
    val loans: List<LoanEntity> = emptyList(),
    val repayments: List<LoanRepaymentEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val statementImports: List<StatementImportEntity> = emptyList(),
    val accounts: List<AccountEntity> = emptyList()
) {
    val isEmpty: Boolean
        get() = companyExpenses.isEmpty() && loans.isEmpty() && repayments.isEmpty() &&
            budgets.isEmpty() && statementImports.isEmpty() && accounts.isEmpty()

    operator fun plus(other: DeletedRecords) = DeletedRecords(
        companyExpenses = (companyExpenses + other.companyExpenses).distinctBy { it.id },
        loans = (loans + other.loans).distinctBy { it.id },
        repayments = (repayments + other.repayments).distinctBy { it.id },
        budgets = (budgets + other.budgets).distinctBy { it.id },
        statementImports = (statementImports + other.statementImports).distinctBy { it.id },
        accounts = (accounts + other.accounts).distinctBy { it.id }
    )

    fun toJson(): String = adapter.toJson(this)

    /** Puts the records back with their original ids. Call inside a database transaction. */
    suspend fun restore(database: AppDatabase) {
        if (accounts.isNotEmpty()) database.accountDao().insertAccounts(accounts)
        statementImports.forEach { database.statementImportDao().insertImport(it) }
        if (loans.isNotEmpty()) database.loanDao().insertLoans(loans)
        if (repayments.isNotEmpty()) database.loanRepaymentDao().insertRepayments(repayments)
        if (companyExpenses.isNotEmpty()) database.companyExpenseDao().insertCompanyExpenses(companyExpenses)
        if (budgets.isNotEmpty()) database.budgetDao().insertBudgets(budgets)
    }

    companion object {
        /** Marks undo entries whose ruleSnapshotJson holds a [DeletedRecords]. */
        const val MARKER = "deletedRecords"

        private val adapter by lazy {
            Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build().adapter(DeletedRecords::class.java)
        }

        fun fromJson(json: String?): DeletedRecords? {
            if (json.isNullOrBlank()) return null
            return runCatching {
                val root = org.json.JSONObject(json)
                if (!root.has(MARKER)) return null
                adapter.fromJson(root.getJSONObject(MARKER).toString())
            }.getOrNull()
        }

        /** Wraps [records] so [fromJson] can tell it apart from rule and category snapshots. */
        fun wrap(records: DeletedRecords): String =
            org.json.JSONObject().put(MARKER, org.json.JSONObject(records.toJson())).toString()

        /**
         * Records deleted transactions so a Drive merge from another phone doesn't bring them back.
         */
        suspend fun tombstone(database: AppDatabase, transactions: List<TransactionEntity>) {
            val ids = transactions.map { it.syncId }.filter { it.isNotBlank() }
            if (ids.isNotEmpty()) database.syncDao().insertDeletedTransactions(ids.map { DeletedTransactionEntity(it) })
        }

        /** Restores [transactions] with their ids and lifts their delete markers. */
        suspend fun restoreTransactions(database: AppDatabase, transactions: List<TransactionEntity>) {
            val now = System.currentTimeMillis()
            transactions.forEach { database.transactionDao().insertTransaction(it.copy(updatedAt = now)) }
            val ids = transactions.map { it.syncId }.filter { it.isNotBlank() }
            if (ids.isNotEmpty()) database.syncDao().removeDeletedTransactions(ids)
        }
    }
}
