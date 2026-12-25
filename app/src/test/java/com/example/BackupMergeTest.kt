package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.BudgetEntity
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CompanyExpenseEntity
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanRepaymentEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.StatementImportEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.data.local.entity.UserProfileEntity
import com.example.utils.BackupService
import com.example.utils.DeletedRecords
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two phones share one backup. The same row id means different things on each of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupMergeTest {

    private val phoneA = newDb()
    private val phoneB = newDb()

    private fun newDb() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java
    ).allowMainThreadQueries().build()

    @After
    fun tearDown() {
        phoneA.close()
        phoneB.close()
    }

    private fun account(id: Long, name: String, opening: Double = 0.0) =
        AccountEntity(id = id, accountName = name, bankName = name, accountNumberMasked = "", openingBalance = opening)

    private fun spend(description: String, amount: Double, accountId: Long, syncId: String = description) = TransactionEntity(
        syncId = syncId, accountId = accountId, transactionDate = "2026-12-20", description = description,
        amount = amount, debitAmount = amount, transactionType = TransactionType.EXPENSE
    )

    private suspend fun mergeBIntoA() =
        BackupService.restoreBackupJson(BackupService.generateBackupJsonObject(phoneB).toString(), phoneA, clearExisting = false)

    @Test
    fun mergeKeepsLocalRowsAndTranslatesReferences() = runBlocking {
        // Id 1 is a different account, category, loan, rule, claim and import on each phone
        phoneA.accountDao().insertAccount(account(1, "HDFC", 1000.0))
        phoneA.categoryDao().insertCategory(CategoryEntity(id = 1, name = "Food"))
        phoneA.categorizationRuleDao().insertRule(CategorizationRuleEntity(id = 1, keyword = "swiggy", categoryId = 1, categoryName = "Food"))
        phoneA.loanDao().insertLoan(LoanEntity(id = 1, personName = "Asha", amount = 500.0, lentDate = "2026-12-01"))
        phoneA.companyExpenseDao().insertCompanyExpense(CompanyExpenseEntity(id = 1, date = "2026-12-01", amount = 90.0, reason = "Taxi"))
        phoneA.statementImportDao().insertImport(StatementImportEntity(id = 1, fileName = "a.pdf", bankName = "HDFC", importTimestamp = 1))

        phoneB.accountDao().insertAccount(account(1, "SBI", 2000.0))
        phoneB.categoryDao().insertCategory(CategoryEntity(id = 1, name = "Travel"))
        phoneB.categoryDao().insertCategory(CategoryEntity(id = 2, name = "Metro", parentCategoryId = 1))
        phoneB.categorizationRuleDao().insertRule(CategorizationRuleEntity(id = 1, keyword = "metro", categoryId = 1, categoryName = "Travel", subcategoryId = 2))
        phoneB.loanDao().insertLoan(LoanEntity(id = 1, personName = "Ravi", amount = 800.0, lentDate = "2026-12-02", amountRepaid = 300.0, remainingAmount = 500.0))
        phoneB.loanRepaymentDao().insertRepayment(LoanRepaymentEntity(id = 1, loanId = 1, amount = 300.0, repaymentDate = "2026-12-10"))
        phoneB.companyExpenseDao().insertCompanyExpense(CompanyExpenseEntity(id = 1, date = "2026-12-03", amount = 40.0, reason = "Lunch"))
        phoneB.statementImportDao().insertImport(StatementImportEntity(id = 1, fileName = "b.pdf", bankName = "SBI", importTimestamp = 2))
        phoneB.budgetDao().insertBudget(BudgetEntity(id = 1, categoryId = 1, monthYear = "2026-12", budgetAmount = 900.0))
        phoneB.transactionDao().insertTransaction(
            spend("Metro card", 200.0, accountId = 1).copy(categoryId = 1, categoryName = "Travel", subcategoryId = 2, linkedLoanId = 1, importId = 1)
        )

        assertTrue(mergeBIntoA().success)

        val accounts = phoneA.accountDao().getAllAccountsList().associateBy { it.accountName }
        assertEquals(setOf("HDFC", "SBI"), accounts.keys)
        val categories = phoneA.categoryDao().getAllCategoriesList().associateBy { it.name }
        assertEquals(setOf("Food", "Travel", "Metro"), categories.keys)
        assertEquals(1L, categories.getValue("Food").id)
        assertEquals(categories.getValue("Travel").id, categories.getValue("Metro").parentCategoryId)
        val rules = phoneA.categorizationRuleDao().getAllRulesList().associateBy { it.keyword }
        assertEquals(setOf("swiggy", "metro"), rules.keys)
        assertEquals(categories.getValue("Travel").id, rules.getValue("metro").categoryId)
        val loans = phoneA.loanDao().getAllLoansList().associateBy { it.personName }
        assertEquals(setOf("Asha", "Ravi"), loans.keys)
        assertEquals(loans.getValue("Ravi").id, phoneA.loanRepaymentDao().getAllRepaymentsList().single().loanId)
        assertEquals(500.0, loans.getValue("Asha").remainingAmount, 0.0)
        assertEquals(setOf("Taxi", "Lunch"), phoneA.companyExpenseDao().getAllCompanyExpensesList().map { it.reason }.toSet())
        val imports = phoneA.statementImportDao().getAllImportsList().associateBy { it.fileName }
        assertEquals(setOf("a.pdf", "b.pdf"), imports.keys)
        assertEquals(categories.getValue("Travel").id, phoneA.budgetDao().getAllBudgetsList().single().categoryId)

        val tx = phoneA.transactionDao().getAllTransactionsList().single()
        assertEquals(accounts.getValue("SBI").id, tx.accountId)
        assertEquals(categories.getValue("Travel").id, tx.categoryId)
        assertEquals(categories.getValue("Metro").id, tx.subcategoryId)
        assertEquals(loans.getValue("Ravi").id, tx.linkedLoanId)
        assertEquals(imports.getValue("b.pdf").id, tx.importId)
        assertEquals(1000.0, accounts.getValue("HDFC").currentBalance, 0.0)
        assertEquals(1800.0, accounts.getValue("SBI").currentBalance, 0.0)
    }

    @Test
    fun mergingTheSameBackupTwiceAddsNothing() = runBlocking {
        phoneB.accountDao().insertAccount(account(1, "SBI"))
        phoneB.categoryDao().insertCategory(CategoryEntity(id = 1, name = "Travel"))
        phoneB.categoryDao().insertCategory(CategoryEntity(id = 2, name = "Metro", parentCategoryId = 1))
        phoneB.loanDao().insertLoan(LoanEntity(id = 1, personName = "Ravi", amount = 800.0, lentDate = "2026-12-02"))
        phoneB.loanRepaymentDao().insertRepayment(LoanRepaymentEntity(id = 1, loanId = 1, amount = 300.0, repaymentDate = "2026-12-10"))
        // Two identical claims on one day are two claims
        repeat(2) { phoneB.companyExpenseDao().insertCompanyExpense(CompanyExpenseEntity(date = "2026-12-03", amount = 20.0, reason = "Tea")) }
        phoneB.transactionDao().insertTransaction(spend("Metro card", 200.0, 1))

        suspend fun counts() = listOf(
            phoneA.accountDao().getAccountCount(), phoneA.categoryDao().getCategoryCount(), phoneA.loanDao().getAllLoansList().size,
            phoneA.loanRepaymentDao().getAllRepaymentsList().size, phoneA.companyExpenseDao().getCompanyExpenseCount(),
            phoneA.transactionDao().getTransactionCount()
        )
        assertTrue(mergeBIntoA().success)
        assertEquals(listOf(1, 2, 1, 1, 2, 1), counts())
        assertTrue(mergeBIntoA().success)
        assertEquals(listOf(1, 2, 1, 1, 2, 1), counts())
    }

    @Test
    fun repaymentFromTheOtherPhoneUpdatesTheSharedLoan() = runBlocking {
        phoneA.loanDao().insertLoan(LoanEntity(id = 7, personName = "Ravi", amount = 800.0, lentDate = "2026-12-02"))
        phoneB.loanDao().insertLoan(LoanEntity(id = 1, personName = "Ravi", amount = 800.0, lentDate = "2026-12-02", amountRepaid = 300.0, remainingAmount = 500.0))
        phoneB.loanRepaymentDao().insertRepayment(LoanRepaymentEntity(loanId = 1, amount = 300.0, repaymentDate = "2026-12-10"))

        assertTrue(mergeBIntoA().success)

        val loan = phoneA.loanDao().getAllLoansList().single()
        assertEquals(7L, loan.id)
        assertEquals(500.0, loan.remainingAmount, 0.0)
        assertEquals(LoanStatus.PARTIALLY_PAID, loan.status)
    }

    @Test
    fun deletedTransactionStaysDeletedAfterMerge() = runBlocking {
        phoneA.accountDao().insertAccount(account(1, "HDFC"))
        phoneB.accountDao().insertAccount(account(1, "HDFC"))
        phoneB.loanDao().insertLoan(LoanEntity(id = 1, personName = "Ravi", amount = 50.0, lentDate = "2026-12-20"))
        val mistake = spend("Lent by mistake", 50.0, 1).copy(linkedLoanId = 1)
        phoneB.transactionDao().insertTransaction(mistake)
        phoneB.transactionDao().insertTransaction(spend("Groceries", 70.0, 1))
        // Phone A had both the entry and its loan, and deleted them
        DeletedRecords.tombstone(phoneA, listOf(mistake))

        assertTrue(mergeBIntoA().success)

        assertEquals(listOf("Groceries"), phoneA.transactionDao().getAllTransactionsList().map { it.description })
        assertTrue(phoneA.loanDao().getAllLoansList().isEmpty())
    }

    @Test
    fun failedRestoreChangesNothing() = runBlocking {
        phoneA.accountDao().insertAccount(account(1, "HDFC"))
        phoneA.transactionDao().insertTransaction(spend("Groceries", 70.0, 1))
        val damaged = JSONObject()
            .put("application", "Yosan Finance")
            .put("accounts", JSONArray().put(JSONObject().put("id", 5).put("accountName", "New").put("bankName", "New")))
            .put("transactions", JSONArray().put("not a transaction"))

        val result = BackupService.restoreBackupJson(damaged.toString(), phoneA, clearExisting = true)

        assertFalse(result.success)
        assertEquals(listOf("HDFC"), phoneA.accountDao().getAllAccountsList().map { it.accountName })
        assertEquals(listOf("Groceries"), phoneA.transactionDao().getAllTransactionsList().map { it.description })
    }

    @Test
    fun restoreDoesNotTurnOffThisPhonesLock() = runBlocking {
        phoneB.userProfileDao().insertOrUpdateProfile(UserProfileEntity(name = "Backup", isBiometricEnabled = false))
        phoneA.userProfileDao().insertOrUpdateProfile(UserProfileEntity(name = "Here", isBiometricEnabled = true, storagePreference = "DRIVE"))

        val backup = BackupService.generateBackupJsonObject(phoneB).toString()
        assertTrue(BackupService.restoreBackupJson(backup, phoneA, clearExisting = true).success)

        val profile = phoneA.userProfileDao().getUserProfileOnce()!!
        assertEquals("Backup", profile.name)
        assertTrue(profile.isBiometricEnabled)
        assertEquals("DRIVE", profile.storagePreference)
    }

    @Test
    fun unknownAccountBecomesUnassigned() = runBlocking {
        phoneA.accountDao().insertAccount(account(9, "HDFC"))
        phoneB.transactionDao().insertTransaction(spend("Cash tea", 10.0, accountId = 9).copy(categoryId = 44))
        assertTrue(mergeBIntoA().success)
        val tx = phoneA.transactionDao().getAllTransactionsList().single()
        assertEquals(0L, tx.accountId)
        assertNull(tx.categoryId)
    }
}
