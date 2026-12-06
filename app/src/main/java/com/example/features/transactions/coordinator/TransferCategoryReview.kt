package com.example.features.transactions.coordinator

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.SyncMetadataEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.FinancialCalculationService
import com.example.utils.UndoJsonHelper
import org.json.JSONArray

/**
 * Categories the user created with the type "Other" count as transfers: their transactions go to
 * Rotational / Transfers and out of spending. Before 1.1.59 that chip was labelled "Other" and a new
 * category could inherit the type of the card that happened to be open, so some were typed that way
 * by mistake. This finds them for the user to review, and moves the ones they pick to Expense.
 *
 * Nothing changes without the user's say-so; the ones they keep are remembered in their own database.
 */
class TransferCategoryReview(private val database: AppDatabase) {

    data class Retyped(
        val snapshot: UndoJsonHelper.CategorySnapshot,
        val previous: List<TransactionEntity>,
        val updated: List<TransactionEntity>
    )

    suspend fun keptIds(): Set<Long> {
        val raw = database.syncDao().getMetadataValue(KEPT_KEY).orEmpty()
        return runCatching {
            val arr = JSONArray(raw.ifBlank { "[]" })
            (0 until arr.length()).map { arr.getLong(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun keep(ids: Collection<Long>) {
        val arr = JSONArray()
        (keptIds() + ids).forEach { arr.put(it) }
        database.syncDao().setMetadata(SyncMetadataEntity(KEPT_KEY, arr.toString()))
    }

    /**
     * Gives root categories [ids] (and their subcategories) [newType], with their rules and
     * transactions. Returns what is needed to undo it.
     */
    suspend fun retype(ids: Collection<Long>, newType: CategoryType): Retyped {
        val idSet = ids.toSet()
        val previous = mutableListOf<TransactionEntity>()
        val updated = mutableListOf<TransactionEntity>()
        lateinit var snapshot: UndoJsonHelper.CategorySnapshot
        database.withTransaction {
            val all = database.categoryDao().getAllCategoriesList()
            val touchedCats = all.filter { it.id in idSet || it.parentCategoryId in idSet }
            val rules = database.categorizationRuleDao().getAllRulesList().filter { it.categoryId in idSet }
            snapshot = UndoJsonHelper.CategorySnapshot(touchedCats, rules, emptyList())
            val now = System.currentTimeMillis()

            touchedCats.forEach { database.categoryDao().updateCategory(it.copy(type = newType, updatedAt = now)) }
            rules.forEach { rule ->
                database.categorizationRuleDao().updateRule(
                    rule.copy(transactionType = transactionTypeFor(newType, isCredit = false), updatedAt = now)
                )
            }
            database.transactionDao().getAllTransactionsList()
                .filter { it.categoryId in idSet }
                .forEach { tx ->
                    val type = transactionTypeFor(newType, isCredit = tx.creditAmount > 0.0)
                    if (type != tx.transactionType) {
                        val next = tx.copy(transactionType = type, updatedAt = now)
                        database.transactionDao().updateTransaction(next)
                        previous += tx
                        updated += next
                    }
                }
        }
        return Retyped(snapshot, previous, updated)
    }

    companion object {
        const val KEPT_KEY = "transfer_categories_kept"

        /**
         * User categories typed as transfers whose name doesn't say transfer, minus the ones the
         * user chose to keep: the ones worth asking about.
         */
        fun toReview(categories: List<CategoryEntity>, kept: Set<Long>): List<CategoryEntity> =
            categories.filter {
                it.parentCategoryId == null &&
                    it.type == CategoryType.OTHER &&
                    !it.isSystem &&
                    it.id !in kept &&
                    !FinancialCalculationService.isTransferCategoryName(it.name)
            }

        /** Same mapping as picking a category of [type] for a transaction. */
        fun transactionTypeFor(type: CategoryType, isCredit: Boolean): TransactionType = when (type) {
            CategoryType.INCOME -> TransactionType.INCOME
            CategoryType.INVESTMENT -> TransactionType.INVESTMENT
            CategoryType.LENDING -> TransactionType.LENDING
            CategoryType.BORROWING -> TransactionType.BORROWING
            CategoryType.OTHER -> TransactionType.TRANSFER
            else -> if (isCredit) TransactionType.INCOME else TransactionType.EXPENSE
        }
    }
}
