package com.example

import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.TransactionEntity
import com.example.features.reports.FinancialCalculationService
import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryFilterOptionsTest {

    private fun tx(category: String, sub: String? = null) = TransactionEntity(
        transactionDate = "2026-12-01",
        description = "x",
        amount = 10.0,
        categoryName = category,
        subcategoryName = sub
    )

    @Test
    fun listsTableCategoriesParentFirstAndAddsOrphanNames() {
        val food = CategoryEntity(id = 1, name = "Food")
        val salary = CategoryEntity(id = 2, name = "Salary", type = CategoryType.INCOME)
        val snacks = CategoryEntity(id = 3, name = "Snacks", parentCategoryId = 1)
        val uncategorized = CategoryEntity(id = 4, name = "Uncategorized")

        val options = FinancialCalculationService.categoryFilterOptions(
            listOf(snacks, salary, food, uncategorized),
            listOf(tx("Food"), tx("Old Hobby, Travel", sub = "Trains"), tx("Uncategorized"), tx(""))
        )

        assertEquals(
            listOf("Salary", "Food", "Snacks", "Old Hobby", "Travel", "Trains"),
            options.map { it.name }
        )
    }
}
