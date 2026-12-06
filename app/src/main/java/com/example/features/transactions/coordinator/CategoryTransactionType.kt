package com.example.features.transactions.coordinator

import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.TransactionType

/**
 * The one mapping from the category a transaction is filed under to its transaction type, used
 * everywhere a category is picked (transaction sheet, bulk edit, SMS review). Borrowed money coming
 * in becomes BORROWING the same way money lent out becomes LENDING, so neither lands in personal
 * income or spending.
 */
object CategoryTransactionType {

    /** [category] is the root category (subcategories carry their parent's type). */
    fun resolve(category: CategoryEntity?, isCredit: Boolean): TransactionType {
        if (category == null || category.name.equals("Uncategorized", ignoreCase = true)) {
            return if (isCredit) TransactionType.INCOME else TransactionType.EXPENSE
        }
        val isTransfer = category.type == CategoryType.OTHER || category.name.equals("Transfer", ignoreCase = true)
        return if (isCredit) {
            when {
                isTransfer -> TransactionType.TRANSFER
                category.type == CategoryType.BORROWING || category.name.contains("Borrow", ignoreCase = true) -> TransactionType.BORROWING
                else -> TransactionType.INCOME
            }
        } else {
            when {
                category.type == CategoryType.INVESTMENT -> TransactionType.INVESTMENT
                category.type == CategoryType.LENDING || category.name.contains("Lend", ignoreCase = true) -> TransactionType.LENDING
                isTransfer -> TransactionType.TRANSFER
                else -> TransactionType.EXPENSE
            }
        }
    }
}
