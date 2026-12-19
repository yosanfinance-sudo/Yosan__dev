package com.example.features.transactions.coordinator

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.UndoHistoryEntity
import com.example.features.transactions.UndoSnackbarData
import com.example.repository.FinanceRepository
import com.example.utils.UndoJsonHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UndoCoordinator(
    private val database: AppDatabase,
    private val repository: FinanceRepository,
    private val scope: CoroutineScope,
    private val showMessage: (String) -> Unit,
    private val appPreferences: com.example.utils.AppPreferences? = null,
    private val onUndone: ((String) -> Unit)? = null
) {
    companion object {
        const val CHANGE_OFFICIAL_KEYWORD = "CHANGE_OFFICIAL_KEYWORD"
        /**
         * A delete of records other than plain transactions (claims, loans, budgets, sets,
         * statement imports, accounts). previousState holds deleted transactions; the snapshot
         * holds a [com.example.utils.DeletedRecords] with everything else.
         */
        const val DELETE_RECORDS = "DELETE_RECORDS"
        const val BULK_COMPANY_ASSIGN = "BULK_COMPANY_ASSIGN"
    }

    val undoHistory: StateFlow<List<UndoHistoryEntity>> = repository.undoHistory
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _undoSnackbarEvent = MutableSharedFlow<UndoSnackbarData>(extraBufferCapacity = 1)
    val undoSnackbarEvent: SharedFlow<UndoSnackbarData> = _undoSnackbarEvent.asSharedFlow()

    suspend fun recordUndoAction(
        actionType: String,
        description: String,
        previousTxs: List<TransactionEntity> = emptyList(),
        newTxs: List<TransactionEntity> = emptyList(),
        affectedIds: List<Long> = emptyList(),
        relatedRuleId: Long? = null,
        ruleSnapshot: CategorizationRuleEntity? = null,
        categorySnapshot: UndoJsonHelper.CategorySnapshot? = null,
        snapshotJson: String? = null
    ): String {
        val ids = if (affectedIds.isNotEmpty()) affectedIds else (previousTxs.map { it.id } + newTxs.map { it.id }).distinct()
        val action = UndoHistoryEntity(
            actionType = actionType,
            description = description,
            timestamp = System.currentTimeMillis(),
            affectedTransactionIds = UndoJsonHelper.serializeIds(ids),
            previousStateJson = UndoJsonHelper.serializeTransactions(previousTxs),
            newStateJson = UndoJsonHelper.serializeTransactions(newTxs),
            relatedRuleId = relatedRuleId,
            ruleSnapshotJson = categorySnapshot?.let { UndoJsonHelper.serializeCategorySnapshot(it) }
                ?: ruleSnapshot?.let { UndoJsonHelper.serializeRule(it) }
                ?: snapshotJson
        )
        repository.insertUndoAction(action)
        _undoSnackbarEvent.emit(UndoSnackbarData(description, action.actionId))
        return action.actionId
    }

    fun undoLastAction() {
        scope.launch {
            val latest = repository.getLatestUndoAction()
            if (latest != null) {
                undoAction(latest.actionId)
            }
        }
    }

    fun undoAction(actionId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val action = repository.getUndoActionById(actionId) ?: return@launch
                val prevTxs = UndoJsonHelper.deserializeTransactions(action.previousStateJson)
                val newTxs = UndoJsonHelper.deserializeTransactions(action.newStateJson)
                val ruleSnapshot = UndoJsonHelper.deserializeRule(action.ruleSnapshotJson)
                val newTxMap = newTxs.associateBy { it.id }

                when (action.actionType) {
                    "CHANGE_CATEGORY", "CHANGE_TYPE", "CHANGE_DESCRIPTION", "EDIT_TRANSACTION" -> {
                        for (prev in prevTxs) {
                            val restored = prev.copy(updatedAt = System.currentTimeMillis())
                            database.transactionDao().updateTransaction(restored)
                        }
                    }
                    "DELETE_TRANSACTION", "BULK_DELETE", DELETE_RECORDS -> {
                        // Also the claims, loans and other records the delete removed with them
                        val records = com.example.utils.DeletedRecords.fromJson(action.ruleSnapshotJson)
                        database.withTransaction {
                            com.example.utils.DeletedRecords.restoreTransactions(database, prevTxs)
                            records?.restore(database)
                            records?.let { DismissedClaims.remove(database, it.companyExpenses) }
                        }
                    }
                    BULK_COMPANY_ASSIGN -> {
                        val snapshot = runCatching { org.json.JSONObject(action.ruleSnapshotJson.orEmpty()) }.getOrNull()
                        val createdClaimIds = snapshot?.optJSONArray("createdClaimIds")
                        val records = com.example.utils.DeletedRecords.fromJson(action.ruleSnapshotJson)
                        database.withTransaction {
                            for (prev in prevTxs) {
                                val current = database.transactionDao().getTransactionById(prev.id) ?: continue
                                val expectedNew = newTxMap[prev.id]
                                // Leave rows the user re-categorised after the assignment
                                if (expectedNew != null && !current.categoryName.equals(expectedNew.categoryName, ignoreCase = true)) continue
                                database.transactionDao().updateTransaction(
                                    current.copy(
                                        categoryId = prev.categoryId,
                                        categoryName = prev.categoryName,
                                        transactionType = prev.transactionType,
                                        notes = prev.notes,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                            if (createdClaimIds != null) {
                                for (i in 0 until createdClaimIds.length()) {
                                    database.companyExpenseDao().deleteCompanyExpense(createdClaimIds.getLong(i))
                                }
                            }
                            // Claims the assignment changed or merged away, as they were before
                            records?.restore(database)
                        }
                    }
                    "APPLY_RULE", "BULK_CATEGORIZE" -> {
                        for (prev in prevTxs) {
                            val current = database.transactionDao().getTransactionById(prev.id) ?: continue
                            val expectedNew = newTxMap[prev.id]
                            val wasUnmodifiedSince = expectedNew == null || current.categoryName.equals(expectedNew.categoryName, ignoreCase = true)
                            if (wasUnmodifiedSince) {
                                val restored = current.copy(
                                    categoryId = prev.categoryId,
                                    categoryName = prev.categoryName,
                                    transactionType = prev.transactionType,
                                    isCategorized = prev.isCategorized,
                                    categorizationConfidence = prev.categorizationConfidence,
                                    updatedAt = System.currentTimeMillis()
                                )
                                database.transactionDao().updateTransaction(restored)
                            }
                        }
                    }
                    "ADD_RULE" -> {
                        if (action.relatedRuleId != null) {
                            database.categorizationRuleDao().deleteRule(action.relatedRuleId)
                        }
                        for (prev in prevTxs) {
                            val current = database.transactionDao().getTransactionById(prev.id) ?: continue
                            val expectedNew = newTxMap[prev.id]
                            val wasUnmodifiedSince = expectedNew == null || current.categoryName.equals(expectedNew.categoryName, ignoreCase = true)
                            if (wasUnmodifiedSince) {
                                val restored = current.copy(
                                    categoryId = prev.categoryId,
                                    categoryName = prev.categoryName,
                                    transactionType = prev.transactionType,
                                    isCategorized = prev.isCategorized,
                                    categorizationConfidence = prev.categorizationConfidence,
                                    updatedAt = System.currentTimeMillis()
                                )
                                database.transactionDao().updateTransaction(restored)
                            }
                        }
                    }
                    "DELETE_RULE" -> {
                        database.withTransaction {
                            if (ruleSnapshot != null) {
                                database.categorizationRuleDao().insertRule(ruleSnapshot)
                            }
                            // "Re-check them" path re-categorized past transactions; put back those not edited since
                            restoreCategoryFields(prevTxs, newTxMap)
                        }
                    }
                    "DELETE_CATEGORY", "MOVE_CATEGORY" -> {
                        val snapshot = UndoJsonHelper.deserializeCategorySnapshot(action.ruleSnapshotJson)
                        database.withTransaction {
                            if (snapshot != null) {
                                database.categoryDao().insertCategories(snapshot.categories)
                                database.categorizationRuleDao().insertRules(snapshot.rules)
                                database.budgetDao().insertBudgets(snapshot.budgets)
                            }
                            restoreCategoryFields(prevTxs, newTxMap)
                        }
                    }
                    "EDIT_RULE" -> {
                        if (ruleSnapshot != null) {
                            database.categorizationRuleDao().updateRule(ruleSnapshot)
                        }
                    }
                    in com.example.features.ai.agent.AgentToolbox.AI_ACTION_TYPES -> {
                        com.example.features.ai.agent.AgentUndo.undo(
                            database, action.actionType, prevTxs, newTxs, action.relatedRuleId, action.ruleSnapshotJson
                        )
                    }
                    CHANGE_OFFICIAL_KEYWORD -> {
                        val snapshot = runCatching { org.json.JSONObject(action.ruleSnapshotJson.orEmpty()) }.getOrNull()
                        val oldKeyword = snapshot?.optString("keyword").orEmpty()
                        appPreferences?.let { prefs ->
                            prefs.setOfficialExpenseKeywordForUser(snapshot?.optString("email")?.ifBlank { null }, oldKeyword)
                            prefs.officialExpenseKeyword = oldKeyword
                        }
                        // prevTxs: as filed under the old keyword; newTxs: as the change left them
                        OfficialKeywordTagger(database).reapply(prevTxs, newTxs)
                    }
                }

                // Every account, so undoing a delete also restores the balance of the primary account
                // when the restored rows were unassigned (accountId 0).
                repository.recalculateAllAccountBalances()

                repository.deleteUndoAction(actionId)
                withContext(Dispatchers.Main) {
                    showMessage("Undone: ${action.description}")
                    onUndone?.invoke(action.actionType)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showMessage("Failed to undo: ${e.message}")
                }
            }
        }
    }

    /** Restores category/subcategory fields of [prevTxs], skipping rows the user re-categorized after the action. */
    private suspend fun restoreCategoryFields(prevTxs: List<TransactionEntity>, newTxMap: Map<Long, TransactionEntity>) {
        for (prev in prevTxs) {
            val current = database.transactionDao().getTransactionById(prev.id) ?: continue
            val expectedNew = newTxMap[prev.id]
            val wasUnmodifiedSince = expectedNew == null || current.categoryName.equals(expectedNew.categoryName, ignoreCase = true)
            if (wasUnmodifiedSince) {
                database.transactionDao().updateTransaction(
                    current.copy(
                        categoryId = prev.categoryId,
                        categoryName = prev.categoryName,
                        subcategoryId = prev.subcategoryId,
                        subcategoryName = prev.subcategoryName,
                        transactionType = prev.transactionType,
                        isCategorized = prev.isCategorized,
                        categorizationConfidence = prev.categorizationConfidence,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun clearUndoHistory() {
        scope.launch {
            repository.clearUndoHistory()
            showMessage("Undo history cleared")
        }
    }
}
