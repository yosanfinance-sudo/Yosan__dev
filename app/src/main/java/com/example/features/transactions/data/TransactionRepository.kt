package com.example.features.transactions.data

import com.example.data.local.AppDatabase
import com.example.data.local.dao.AccountDao
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.TransactionDao
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.TransactionEntity
import kotlinx.coroutines.flow.Flow

class TransactionRepository(private val database: AppDatabase) {
    private val accountDao: AccountDao = database.accountDao()
    private val categoryDao: CategoryDao = database.categoryDao()
    private val transactionDao: TransactionDao = database.transactionDao()

    val allAccounts: Flow<List<AccountEntity>> = accountDao.getAllAccounts()
    val allCategories: Flow<List<CategoryEntity>> = categoryDao.getAllCategories()
    val allTransactions: Flow<List<TransactionEntity>> = transactionDao.getAllTransactions()

    suspend fun getAccountById(id: Long) = accountDao.getAccountById(id)
    suspend fun insertAccount(account: AccountEntity) = accountDao.insertAccount(account)
    suspend fun deleteAccount(id: Long) = accountDao.deleteAccount(id)

    suspend fun insertCategory(category: CategoryEntity) = categoryDao.insertCategory(category)
    suspend fun deleteCategory(id: Long) = categoryDao.deleteCategory(id)

    suspend fun insertTransaction(transaction: TransactionEntity): Long {
        val id = transactionDao.insertTransaction(transaction)
        recalculateAccountBalance(transaction.accountId)
        return id
    }

    suspend fun insertTransactions(transactions: List<TransactionEntity>): List<Long> {
        val ids = transactionDao.insertTransactions(transactions)
        val accountIds = transactions.map { it.accountId }.distinct()
        accountIds.forEach { recalculateAccountBalance(it) }
        return ids
    }

    suspend fun deleteTransaction(id: Long) {
        val tx = transactionDao.getTransactionById(id)
        transactionDao.deleteTransaction(id)
        if (tx != null) recalculateAllAccountBalances()
    }

    suspend fun updateTransactionCategory(id: Long, categoryId: Long?, categoryName: String, transactionType: com.example.data.local.entity.TransactionType) {
        transactionDao.updateTransactionCategory(id, categoryId, categoryName, transactionType)
    }

    suspend fun updateTransaction(transaction: TransactionEntity) {
        transactionDao.updateTransaction(transaction)
    }

    suspend fun recalculateAccountBalance(accountId: Long) {
        val account = accountDao.getAccountById(accountId) ?: return
        val allAccounts = accountDao.getAllAccountsList()
        val primaryAccount = allAccounts.firstOrNull { it.isDefault } ?: allAccounts.firstOrNull()
        val isSingleOrPrimary = allAccounts.size <= 1 || (primaryAccount != null && account.id == primaryAccount.id)

        val txs = if (isSingleOrPrimary) {
            transactionDao.getTransactionsByAccountOrUnassigned(accountId)
        } else {
            transactionDao.getTransactionsByAccountList(accountId)
        }

        val computedBalance = AccountBalanceCalculator.compute(account.openingBalance, txs)

        accountDao.updateBalance(accountId, com.example.utils.CurrencyFormatter.roundFinancialAmount(computedBalance))
    }

    /**
     * Recomputes every account. Use after deletes: rows with accountId 0 (unassigned) count towards the
     * primary account, so recalculating only the deleted rows' accountIds can miss it.
     */
    suspend fun recalculateAllAccountBalances() {
        accountDao.getAllAccountsList().forEach { recalculateAccountBalance(it.id) }
    }
}
