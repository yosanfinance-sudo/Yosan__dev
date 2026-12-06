package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.FinancialCalculationService
import com.example.features.transactions.coordinator.TransferCategoryReview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TransferCategoryTest {

    private fun newDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private fun tx(category: String, type: TransactionType = TransactionType.EXPENSE) = TransactionEntity(
        transactionDate = "2026-12-01", description = "x", debitAmount = 100.0, amount = 100.0,
        categoryName = category, transactionType = type
    )

    @Test
    fun onlyRealTransfersAreRotational() {
        assertTrue(FinancialCalculationService.isRotational(tx("Groceries", TransactionType.TRANSFER)))
        assertTrue(FinancialCalculationService.isRotational(tx("Self-Transfer")))
        assertTrue(FinancialCalculationService.isRotational(tx(" transfer ")))
        // User categories that merely contain the words stay spending
        assertFalse(FinancialCalculationService.isRotational(tx("Self care")))
        assertFalse(FinancialCalculationService.isRotational(tx("Transfer fees to Mom")))
        assertFalse(FinancialCalculationService.isRotational(tx("Myself")))
    }

    @Test
    fun reviewListsUserTransferCategoriesNotNamedAsTransfers() {
        val cats = listOf(
            CategoryEntity(id = 1, name = "Groceries", type = CategoryType.OTHER),
            CategoryEntity(id = 2, name = "Self Transfer", type = CategoryType.OTHER),
            CategoryEntity(id = 3, name = "Food", type = CategoryType.EXPENSE),
            CategoryEntity(id = 4, name = "Gym", type = CategoryType.OTHER),
            CategoryEntity(id = 5, name = "Sub", type = CategoryType.OTHER, parentCategoryId = 1)
        )
        assertEquals(listOf(1L, 4L), TransferCategoryReview.toReview(cats, emptySet()).map { it.id })
        assertEquals(listOf(1L), TransferCategoryReview.toReview(cats, setOf(4L)).map { it.id })
    }

    @Test
    fun retypeMovesCategoryRulesAndTransactionsAndKeepsSnapshot() = runBlocking {
        val db = newDb()
        try {
            val review = TransferCategoryReview(db)
            val catId = db.categoryDao().insertCategory(CategoryEntity(name = "Groceries", type = CategoryType.OTHER))
            val subId = db.categoryDao().insertCategory(CategoryEntity(name = "Veg", type = CategoryType.OTHER, parentCategoryId = catId))
            db.categorizationRuleDao().insertRule(
                CategorizationRuleEntity(keyword = "bigbasket", categoryId = catId, categoryName = "Groceries", transactionType = TransactionType.TRANSFER)
            )
            val debitId = db.transactionDao().insertTransaction(tx("Groceries", TransactionType.TRANSFER).copy(categoryId = catId))
            val creditId = db.transactionDao().insertTransaction(
                tx("Groceries", TransactionType.TRANSFER).copy(categoryId = catId, debitAmount = 0.0, creditAmount = 100.0)
            )

            val result = review.retype(listOf(catId), CategoryType.EXPENSE)

            assertEquals(CategoryType.EXPENSE, db.categoryDao().getCategoryById(catId)!!.type)
            assertEquals(CategoryType.EXPENSE, db.categoryDao().getCategoryById(subId)!!.type)
            assertEquals(TransactionType.EXPENSE, db.categorizationRuleDao().getAllRulesList().single().transactionType)
            assertEquals(TransactionType.EXPENSE, db.transactionDao().getTransactionById(debitId)!!.transactionType)
            assertEquals(TransactionType.INCOME, db.transactionDao().getTransactionById(creditId)!!.transactionType)
            // Undo data: categories and transactions as they were
            assertTrue(result.snapshot.categories.all { it.type == CategoryType.OTHER })
            assertEquals(2, result.snapshot.categories.size)
            assertTrue(result.previous.all { it.transactionType == TransactionType.TRANSFER })
            assertEquals(2, result.updated.size)

            review.keep(listOf(7L, 9L))
            assertEquals(setOf(7L, 9L), review.keptIds())
        } finally {
            db.close()
        }
    }
}
