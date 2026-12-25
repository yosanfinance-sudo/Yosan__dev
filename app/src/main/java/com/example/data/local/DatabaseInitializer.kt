package com.example.data.local

import com.example.data.local.entity.*

object DatabaseInitializer {

    suspend fun purgeLegacyDemoData(database: AppDatabase) {
        val accountDao = database.accountDao()
        val categoryDao = database.categoryDao()
        val ruleDao = database.categorizationRuleDao()
        val profileDao = database.userProfileDao()
        val loanDao = database.loanDao()
        val companyExpenseDao = database.companyExpenseDao()
        val transactionDao = database.transactionDao()

        // Purge all old demo data from existing database tables
        transactionDao.deleteAllTransactions()
        loanDao.deleteAllLoans()
        database.loanRepaymentDao().deleteAllRepayments()
        companyExpenseDao.deleteAllCompanyExpenses()
        accountDao.deleteAllAccounts()
        categoryDao.deleteAllCategories()
        ruleDao.deleteAllRules()
        database.statementImportDao().deleteAllImports()
        database.budgetDao().deleteAllBudgets()
        database.pendingTransactionDao().deleteAll()
        // Undo entries and delete markers describe rows that no longer exist here
        database.undoDao().clearUndoHistory()
        database.syncDao().clearAllDeletedTransactions()

        // Re-seed clean essential defaults (categories and profile)
        seedInitialData(database)
    }

    suspend fun seedInitialData(database: AppDatabase) {
        val profileDao = database.userProfileDao()

        // 1. Seed Profile if none exists or reset
        val existingProfile = profileDao.getUserProfileOnce()
        if (existingProfile == null) {
            profileDao.insertOrUpdateProfile(
                UserProfileEntity(
                    id = 1,
                    name = "User",
                    email = "",
                    currencySymbol = "₹",
                    isDarkMode = false,
                    isOnboardingCompleted = false
                )
            )
        }

        // No default categories or subcategories seeded
    }

}
