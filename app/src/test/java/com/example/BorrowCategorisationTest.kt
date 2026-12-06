package com.example

import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.FinancialCalculationService
import com.example.features.transactions.coordinator.CategoryTransactionType
import org.junit.Assert.assertEquals
import org.junit.Test

class BorrowCategorisationTest {

    private val borrow = CategoryEntity(id = 1, name = "From friends", type = CategoryType.BORROWING)
    private val lend = CategoryEntity(id = 2, name = "To friends", type = CategoryType.LENDING)
    private val borrowNamedIncome = CategoryEntity(id = 3, name = "Borrowed", type = CategoryType.INCOME)
    private val food = CategoryEntity(id = 4, name = "Food", type = CategoryType.EXPENSE)
    private val salary = CategoryEntity(id = 5, name = "Salary", type = CategoryType.INCOME)

    @Test
    fun borrowCategoryOnMoneyInIsBorrowingLikeLendOnMoneyOut() {
        assertEquals(TransactionType.BORROWING, CategoryTransactionType.resolve(borrow, isCredit = true))
        assertEquals(TransactionType.BORROWING, CategoryTransactionType.resolve(borrowNamedIncome, isCredit = true))
        assertEquals(TransactionType.LENDING, CategoryTransactionType.resolve(lend, isCredit = false))
        assertEquals(TransactionType.INCOME, CategoryTransactionType.resolve(salary, isCredit = true))
        assertEquals(TransactionType.EXPENSE, CategoryTransactionType.resolve(food, isCredit = false))
        assertEquals(TransactionType.INCOME, CategoryTransactionType.resolve(null, isCredit = true))
    }

    @Test
    fun borrowedMoneyStaysOutOfIncomeAndShowsUnderBorrow() {
        val txs = listOf(
            TransactionEntity(transactionDate = "2026-12-01", description = "UPI from Ravi", creditAmount = 5000.0, amount = 5000.0,
                categoryId = 1, categoryName = "From friends", transactionType = CategoryTransactionType.resolve(borrow, true)),
            TransactionEntity(transactionDate = "2026-12-01", description = "Salary", creditAmount = 20000.0, amount = 20000.0,
                categoryId = 5, categoryName = "Salary", transactionType = TransactionType.INCOME)
        )
        val summary = FinancialCalculationService.calculateSummary(txs, emptyList(), emptyList(), emptyList())
        assertEquals(20000.0, summary.totalIncome, 0.001)
        val borrowing = FinancialCalculationService.calculateBorrowingMetrics(txs)
        assertEquals(5000.0, borrowing.totalBorrowed, 0.001)
        assertEquals(1, borrowing.activeBorrowCount)
    }
}
