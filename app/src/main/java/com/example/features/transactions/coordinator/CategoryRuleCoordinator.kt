package com.example.features.transactions.coordinator

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.rules.CategorizationEngine
import com.example.features.rules.GetRulesUseCase
import com.example.features.transactions.GetCategoriesUseCase
import com.example.features.transactions.SmartRulePrompt
import com.example.repository.FinanceRepository
import com.example.utils.UndoJsonHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CategoryRuleCoordinator(
    private val database: AppDatabase,
    private val repository: FinanceRepository,
    private val scope: CoroutineScope,
    private val getCategoriesUseCase: GetCategoriesUseCase,
    private val getRulesUseCase: GetRulesUseCase,
    private val undoCoordinator: UndoCoordinator,
    private val showMessage: (String) -> Unit
) {
    val categories: StateFlow<List<CategoryEntity>> = getCategoriesUseCase()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val rules: StateFlow<List<CategorizationRuleEntity>> = getRulesUseCase()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _smartRulePrompt = MutableStateFlow<SmartRulePrompt?>(null)
    val smartRulePrompt: StateFlow<SmartRulePrompt?> = _smartRulePrompt.asStateFlow()

    suspend fun applyRuleToExistingTransactions(
        keyword: String,
        categoryId: Long?,
        categoryName: String,
        transactionType: TransactionType,
        subcategoryId: Long? = null,
        subcategoryName: String? = null
    ): Pair<List<TransactionEntity>, List<TransactionEntity>> {
        val prevList = mutableListOf<TransactionEntity>()
        val newList = mutableListOf<TransactionEntity>()
        val normalizedKeyword = CategorizationEngine.normalize(keyword)
        if (normalizedKeyword.isBlank()) return Pair(emptyList(), emptyList())
        try {
            // One transaction: a single Flow invalidation instead of one per row, and all-or-nothing
            database.withTransaction {
                val list = database.transactionDao().getAllTransactionsList()
                val activeRules = database.categorizationRuleDao().getActiveRulesList()

                val isRuleIncome = transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING)
                val isRuleExpense = transactionType in listOf(TransactionType.EXPENSE, TransactionType.LENDING, TransactionType.INVESTMENT)

                list.forEach { tx ->
                    val normalizedDesc = CategorizationEngine.normalize(tx.description)
                    if (normalizedDesc.contains(normalizedKeyword)) {
                        val isTxCredit = tx.creditAmount > 0.0 || (tx.debitAmount == 0.0 && tx.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING))
                        val isTxDebit = tx.debitAmount > 0.0 || (tx.creditAmount == 0.0 && tx.transactionType in listOf(TransactionType.EXPENSE, TransactionType.LENDING, TransactionType.INVESTMENT))

                        // Only apply if the rule direction matches the transaction direction from statement
                        val matchesDirection = when {
                            isRuleIncome -> isTxCredit
                            isRuleExpense -> isTxDebit
                            else -> true
                        }

                        if (matchesDirection) {
                            prevList.add(tx)
                            val catResult = CategorizationEngine.categorize(tx.description, activeRules, isCredit = isTxCredit)
                            val targetCatId = catResult.categoryId ?: categoryId
                            val targetCatName = if (catResult.categoryName.isNotBlank() && !catResult.categoryName.equals("Uncategorized", ignoreCase = true)) {
                                catResult.categoryName
                            } else {
                                categoryName
                            }
                            val targetSubcatId = catResult.subcategoryId ?: subcategoryId
                            val targetSubcatName = catResult.subcategoryName ?: subcategoryName
                            val targetType = catResult.transactionType

                            database.transactionDao().updateTransactionCategoryWithSubcategory(
                                tx.id, targetCatId, targetCatName, targetSubcatId, targetSubcatName, targetType
                            )
                            newList.add(
                                tx.copy(
                                    categoryId = targetCatId,
                                    categoryName = targetCatName,
                                    subcategoryId = targetSubcatId,
                                    subcategoryName = targetSubcatName,
                                    transactionType = targetType,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("YosanDB", "Operation non-fatal failure", e)
            return Pair(emptyList(), emptyList())
        }
        return Pair(prevList, newList)
    }

    fun acceptSmartRule(prompt: SmartRulePrompt) {
        scope.launch {
            val rule = CategorizationRuleEntity(
                keyword = prompt.keyword,
                categoryId = prompt.categoryId ?: 1,
                categoryName = prompt.categoryName,
                transactionType = prompt.transactionType,
                priority = 10,
                matchType = MatchType.CONTAINS,
                isActive = true
            )
            val ruleId = repository.insertRule(rule)
            val (prev, new) = applyRuleToExistingTransactions(prompt.keyword, prompt.categoryId, prompt.categoryName, prompt.transactionType)
            undoCoordinator.recordUndoAction(
                actionType = "ADD_RULE",
                description = "Created auto-rule for '${prompt.keyword}' (applied to ${prev.size} txs)",
                previousTxs = prev,
                newTxs = new,
                relatedRuleId = ruleId,
                ruleSnapshot = rule.copy(id = ruleId)
            )
            _smartRulePrompt.value = null
            showMessage("Auto-categorization rule created and applied for '${prompt.keyword}'")
        }
    }

    fun dismissSmartRule() {
        _smartRulePrompt.value = null
    }

    fun setSmartRulePrompt(prompt: SmartRulePrompt?) {
        _smartRulePrompt.value = prompt
    }

    fun addRule(
        keyword: String,
        category: CategoryEntity,
        priority: Int,
        matchType: MatchType,
        subcategoryId: Long? = null,
        subcategoryName: String? = null
    ) {
        scope.launch {
            val resolvedType = when (category.type) {
                CategoryType.INCOME -> TransactionType.INCOME
                CategoryType.INVESTMENT -> TransactionType.INVESTMENT
                CategoryType.LENDING -> TransactionType.LENDING
                CategoryType.BORROWING -> TransactionType.BORROWING
                CategoryType.OTHER -> TransactionType.TRANSFER
                else -> TransactionType.EXPENSE
            }
            val rule = CategorizationRuleEntity(
                keyword = keyword.trim(),
                categoryId = category.id,
                categoryName = category.name,
                subcategoryId = subcategoryId,
                subcategoryName = subcategoryName,
                transactionType = resolvedType,
                priority = priority,
                matchType = matchType,
                isActive = true
            )
            val ruleId = repository.insertRule(rule)
            val (prev, new) = applyRuleToExistingTransactions(
                keyword.trim(), category.id, category.name, resolvedType, subcategoryId, subcategoryName
            )
            undoCoordinator.recordUndoAction(
                actionType = "ADD_RULE",
                description = "Added rule for '${keyword.trim()}' (applied to ${prev.size} txs)",
                previousTxs = prev,
                newTxs = new,
                relatedRuleId = ruleId,
                ruleSnapshot = rule.copy(id = ruleId)
            )
            showMessage("Rule added and applied for '$keyword'")
        }
    }

    fun toggleRule(id: Long, isActive: Boolean) {
        scope.launch {
            repository.toggleRule(id, isActive)
        }
    }

    /**
     * Deletes a rule. With [keepPastTransactions] the transactions it filled stay as they are;
     * otherwise they are re-checked against the remaining rules. Both paths record DELETE_RULE undo.
     */
    fun deleteRule(id: Long, keepPastTransactions: Boolean = false) {
        scope.launch {
            try {
                val rule = database.categorizationRuleDao().getRuleById(id)
                if (rule != null) {
                    val prevList = mutableListOf<TransactionEntity>()
                    val newList = mutableListOf<TransactionEntity>()
                    database.withTransaction {
                        repository.deleteRule(id)
                        if (!keepPastTransactions) {
                            val remainingRules = database.categorizationRuleDao().getActiveRulesList()
                            val list = database.transactionDao().getAllTransactionsList()
                            val affectedAccountIds = mutableSetOf<Long>()

                            list.forEach { tx ->
                                if (ruleFilledTransaction(rule, tx)) {
                                    val isTxCredit = tx.creditAmount > 0.0 || (tx.debitAmount == 0.0 && tx.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING))
                                    val reCat = CategorizationEngine.categorize(tx.description, remainingRules, isCredit = isTxCredit)
                                    prevList.add(tx)
                                    database.transactionDao().updateTransactionCategoryWithSubcategory(
                                        tx.id,
                                        reCat.categoryId,
                                        reCat.categoryName,
                                        reCat.subcategoryId,
                                        reCat.subcategoryName,
                                        reCat.transactionType
                                    )
                                    newList.add(
                                        tx.copy(
                                            categoryId = reCat.categoryId,
                                            categoryName = reCat.categoryName,
                                            subcategoryId = reCat.subcategoryId,
                                            subcategoryName = reCat.subcategoryName,
                                            transactionType = reCat.transactionType,
                                            isCategorized = reCat.categoryId != null && !reCat.categoryName.equals("Uncategorized", ignoreCase = true),
                                            categorizationConfidence = reCat.confidence,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    )
                                    affectedAccountIds.add(tx.accountId)
                                }
                            }

                            affectedAccountIds.forEach { accId ->
                                repository.recalculateAccountBalance(accId)
                            }
                        }
                    }

                    undoCoordinator.recordUndoAction(
                        actionType = "DELETE_RULE",
                        description = if (keepPastTransactions) {
                            "Deleted rule '${rule.keyword}'"
                        } else {
                            "Deleted rule '${rule.keyword}' (re-checked ${prevList.size} txs)"
                        },
                        previousTxs = prevList,
                        newTxs = newList,
                        relatedRuleId = id,
                        ruleSnapshot = rule
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("YosanDB", "Failed to delete rule", e)
                showMessage("Failed to delete rule: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun updateRule(rule: CategorizationRuleEntity) {
        scope.launch {
            try {
                val oldRule = database.categorizationRuleDao().getRuleById(rule.id)
                repository.updateRule(rule)
                val (prev, new) = applyRuleToExistingTransactions(
                    rule.keyword, rule.categoryId, rule.categoryName, rule.transactionType, rule.subcategoryId, rule.subcategoryName
                )
                undoCoordinator.recordUndoAction(
                    actionType = "EDIT_RULE",
                    description = "Updated rule '${rule.keyword}'",
                    previousTxs = prev,
                    newTxs = new,
                    relatedRuleId = rule.id,
                    ruleSnapshot = oldRule ?: rule
                )
                showMessage("Rule updated")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("YosanDB", "Failed to update rule", e)
                showMessage("Failed to update rule: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    /**
     * Creates a category. Each of [keywords] becomes a rule; for a subcategory the rule points at the
     * parent category with this subcategory, so it shows up as a keyword chip under the parent.
     */
    fun addCategory(
        name: String,
        type: CategoryType,
        colorHex: String,
        parentCategoryId: Long? = null,
        keywords: List<String> = emptyList()
    ) {
        scope.launch {
            val cat = CategoryEntity(
                name = name.trim(),
                type = type,
                colorHex = colorHex,
                parentCategoryId = parentCategoryId
            )
            val newId = repository.insertCategory(cat)
            showMessage("Category '$name' created")
            val kws = keywords.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (kws.isNotEmpty()) {
                val parent = parentCategoryId?.let { database.categoryDao().getCategoryById(it) }
                kws.forEach { kw ->
                    if (parent != null) {
                        addRule(kw, parent, 10, MatchType.CONTAINS, newId, cat.name)
                    } else {
                        addRule(kw, cat.copy(id = newId), 10, MatchType.CONTAINS)
                    }
                }
            }
        }
    }

    private fun subcategoryMatches(tx: TransactionEntity, sub: CategoryEntity): Boolean =
        tx.subcategoryId == sub.id ||
            (tx.subcategoryId == null && (sub.parentCategoryId == null || tx.categoryId == sub.parentCategoryId) &&
                tx.subcategoryName.equals(sub.name, ignoreCase = true))

    private fun ruleUsesSubcategory(rule: CategorizationRuleEntity, sub: CategoryEntity): Boolean =
        rule.subcategoryId == sub.id ||
            (rule.categoryId == sub.parentCategoryId && rule.subcategoryName.equals(sub.name, ignoreCase = true))

    private fun categoryMatches(tx: TransactionEntity, cat: CategoryEntity): Boolean =
        tx.categoryId == cat.id || tx.categoryName.equals(cat.name, ignoreCase = true)

    private fun ruleUsesCategory(rule: CategorizationRuleEntity, cat: CategoryEntity): Boolean =
        rule.categoryId == cat.id || rule.categoryName.equals(cat.name, ignoreCase = true)

    /**
     * Deletes a category or subcategory and its rules ("Delete with its rules" / "Remove subcategory").
     * Root: subcategories, budgets and rules are deleted and its transactions re-checked against the remaining rules.
     * Subcategory: it is cleared from rules and transactions. Records DELETE_CATEGORY undo.
     */
    fun deleteCategory(id: Long) {
        scope.launch {
            try {
                val cat = database.categoryDao().getCategoryById(id)
                if (cat != null) {
                    val prevTxs = mutableListOf<TransactionEntity>()
                    val newTxs = mutableListOf<TransactionEntity>()
                    var snapshot: UndoJsonHelper.CategorySnapshot? = null
                    database.withTransaction {
                        val now = System.currentTimeMillis()
                        val allBudgets = database.budgetDao().getAllBudgetsList()
                        val rulesList = database.categorizationRuleDao().getAllRulesList()
                        val list = database.transactionDao().getAllTransactionsList()
                        if (cat.parentCategoryId != null) {
                            // Deleting a subcategory: remove the subcategory, clear it from rules/transactions/budgets
                            val touchedRules = rulesList.filter { ruleUsesSubcategory(it, cat) }
                            snapshot = UndoJsonHelper.CategorySnapshot(
                                categories = listOf(cat),
                                rules = touchedRules,
                                budgets = allBudgets.filter { it.subcategoryId == id }
                            )
                            repository.deleteCategory(id)
                            database.budgetDao().deleteBudgetsForSubcategory(id)
                            touchedRules.forEach { rule ->
                                repository.updateRule(rule.copy(subcategoryId = null, subcategoryName = null, updatedAt = now))
                            }
                            list.filter { subcategoryMatches(it, cat) }.forEach { tx ->
                                prevTxs.add(tx)
                                newTxs.add(tx.copy(subcategoryId = null, subcategoryName = null, updatedAt = now))
                            }
                            database.transactionDao().clearSubcategoryFromTransactions(id, cat.parentCategoryId, cat.name)
                        } else {
                            val subcats = database.categoryDao().getSubcategoriesList(id)
                            val subIds = subcats.map { it.id }.toSet()
                            val touchedRules = rulesList.filter { ruleUsesCategory(it, cat) }
                            snapshot = UndoJsonHelper.CategorySnapshot(
                                categories = listOf(cat) + subcats,
                                rules = touchedRules,
                                budgets = allBudgets.filter { it.categoryId == id || it.subcategoryId in subIds }
                            )
                            subcats.forEach { sub ->
                                database.budgetDao().deleteBudgetsForSubcategory(sub.id)
                                database.categoryDao().deleteCategory(sub.id)
                            }
                            database.budgetDao().deleteBudgetsForCategory(id)
                            repository.deleteCategory(id)
                            touchedRules.forEach { rule -> repository.deleteRule(rule.id) }
                            val remainingRules = database.categorizationRuleDao().getActiveRulesList()
                            val affectedAccountIds = mutableSetOf<Long>()
                            list.forEach { tx ->
                                if (categoryMatches(tx, cat)) {
                                    val isTxCredit = tx.creditAmount > 0.0 || (tx.debitAmount == 0.0 && tx.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING))
                                    val reCat = CategorizationEngine.categorize(tx.description, remainingRules, isCredit = isTxCredit)
                                    database.transactionDao().updateTransactionCategoryWithSubcategory(
                                        tx.id,
                                        reCat.categoryId,
                                        reCat.categoryName,
                                        reCat.subcategoryId,
                                        reCat.subcategoryName,
                                        reCat.transactionType
                                    )
                                    prevTxs.add(tx)
                                    newTxs.add(
                                        tx.copy(
                                            categoryId = reCat.categoryId,
                                            categoryName = reCat.categoryName,
                                            subcategoryId = reCat.subcategoryId,
                                            subcategoryName = reCat.subcategoryName,
                                            transactionType = reCat.transactionType,
                                            updatedAt = now
                                        )
                                    )
                                    affectedAccountIds.add(tx.accountId)
                                }
                            }
                            affectedAccountIds.forEach { accId ->
                                repository.recalculateAccountBalance(accId)
                            }
                        }
                    }
                    undoCoordinator.recordUndoAction(
                        actionType = "DELETE_CATEGORY",
                        description = if (cat.parentCategoryId != null) "Removed subcategory '${cat.name}'" else "Deleted category '${cat.name}'",
                        previousTxs = prevTxs,
                        newTxs = newTxs,
                        categorySnapshot = snapshot
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("YosanDB", "Operation non-fatal failure", e)
                showMessage("Failed to delete category: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    /**
     * Deletes root category [id] after moving everything into [fallbackCategoryId]: transactions and rules
     * keep their subcategory, and subcategories move under the target (merged into a same-named one if present).
     * Budgets of the deleted root itself are dropped. Records MOVE_CATEGORY undo.
     */
    fun reassignAndDeleteCategory(id: Long, fallbackCategoryId: Long, fallbackCategoryName: String) {
        scope.launch {
            try {
                val cat = database.categoryDao().getCategoryById(id)
                val target = database.categoryDao().getCategoryById(fallbackCategoryId)
                if (cat != null && target != null && cat.id != target.id) {
                    var reassignedCount = 0
                    val prevTxs = mutableListOf<TransactionEntity>()
                    val newTxs = mutableListOf<TransactionEntity>()
                    var snapshot: UndoJsonHelper.CategorySnapshot? = null
                    database.withTransaction {
                        val now = System.currentTimeMillis()
                        val subcats = database.categoryDao().getSubcategoriesList(id)
                        val subIds = subcats.map { it.id }.toSet()
                        val targetSubs = database.categoryDao().getSubcategoriesList(target.id)
                        val allBudgets = database.budgetDao().getAllBudgetsList()
                        val rulesList = database.categorizationRuleDao().getAllRulesList()
                        val list = database.transactionDao().getAllTransactionsList()
                        val touchedRules = rulesList.filter { ruleUsesCategory(it, cat) }
                        snapshot = UndoJsonHelper.CategorySnapshot(
                            categories = listOf(cat) + subcats,
                            rules = touchedRules,
                            budgets = allBudgets.filter { it.categoryId == id || it.subcategoryId in subIds }
                        )

                        // Old subcategory id -> subcategory it ends up as under the target
                        val subMapping = mutableMapOf<Long, CategoryEntity>()
                        subcats.forEach { sub ->
                            val existing = targetSubs.firstOrNull { it.name.trim().equals(sub.name.trim(), ignoreCase = true) }
                            if (existing != null) {
                                subMapping[sub.id] = existing
                                allBudgets.filter { it.subcategoryId == sub.id }.forEach { b ->
                                    if (database.budgetDao().getBudget(target.id, existing.id, b.monthYear) != null) {
                                        database.budgetDao().deleteBudget(b.id)
                                    } else {
                                        database.budgetDao().updateBudget(b.copy(categoryId = target.id, subcategoryId = existing.id, updatedAt = now))
                                    }
                                }
                                database.categoryDao().deleteCategory(sub.id)
                            } else {
                                val moved = sub.copy(parentCategoryId = target.id, type = target.type, updatedAt = now)
                                database.categoryDao().updateCategory(moved)
                                subMapping[sub.id] = moved
                                allBudgets.filter { it.subcategoryId == sub.id }.forEach { b ->
                                    database.budgetDao().updateBudget(b.copy(categoryId = target.id, updatedAt = now))
                                }
                            }
                        }
                        database.budgetDao().deleteBudgetsForCategory(id)

                        val affectedAccountIds = mutableSetOf<Long>()
                        list.forEach { tx ->
                            if (categoryMatches(tx, cat)) {
                                val mappedSub = tx.subcategoryId?.let { subMapping[it] }
                                    ?: subcats.firstOrNull { it.name.equals(tx.subcategoryName, ignoreCase = true) }?.let { subMapping[it.id] }
                                val newSubId = mappedSub?.id ?: tx.subcategoryId
                                val newSubName = mappedSub?.name ?: tx.subcategoryName
                                database.transactionDao().updateTransactionCategoryWithSubcategory(
                                    tx.id, target.id, target.name, newSubId, newSubName, tx.transactionType
                                )
                                prevTxs.add(tx)
                                newTxs.add(
                                    tx.copy(
                                        categoryId = target.id,
                                        categoryName = target.name,
                                        subcategoryId = newSubId,
                                        subcategoryName = newSubName,
                                        updatedAt = now
                                    )
                                )
                                affectedAccountIds.add(tx.accountId)
                                reassignedCount++
                            }
                        }
                        repository.deleteCategory(id)
                        touchedRules.forEach { rule ->
                            val mappedSub = rule.subcategoryId?.let { subMapping[it] }
                                ?: subcats.firstOrNull { it.name.equals(rule.subcategoryName, ignoreCase = true) }?.let { subMapping[it.id] }
                            repository.updateRule(
                                rule.copy(
                                    categoryId = target.id,
                                    categoryName = target.name,
                                    subcategoryId = mappedSub?.id,
                                    subcategoryName = mappedSub?.name,
                                    updatedAt = now
                                )
                            )
                        }
                        affectedAccountIds.forEach { accId ->
                            repository.recalculateAccountBalance(accId)
                        }
                    }
                    undoCoordinator.recordUndoAction(
                        actionType = "MOVE_CATEGORY",
                        description = "Deleted '${cat.name}' ($reassignedCount txs moved to $fallbackCategoryName)",
                        previousTxs = prevTxs,
                        newTxs = newTxs,
                        categorySnapshot = snapshot
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("YosanDB", "Operation non-fatal failure", e)
                showMessage("Failed to delete category: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    /**
     * Deletes subcategory [id] after moving its transactions, rules and budgets to sibling [targetSubId].
     * Records MOVE_CATEGORY undo. A null target behaves like [deleteCategory] ("No subcategory").
     */
    fun moveSubcategoryAndDelete(id: Long, targetSubId: Long?) {
        if (targetSubId == null) {
            deleteCategory(id)
            return
        }
        scope.launch {
            try {
                val sub = database.categoryDao().getCategoryById(id)
                val target = database.categoryDao().getCategoryById(targetSubId)
                if (sub != null && target != null && sub.parentCategoryId != null && sub.id != target.id) {
                    val prevTxs = mutableListOf<TransactionEntity>()
                    val newTxs = mutableListOf<TransactionEntity>()
                    var snapshot: UndoJsonHelper.CategorySnapshot? = null
                    database.withTransaction {
                        val now = System.currentTimeMillis()
                        val allBudgets = database.budgetDao().getAllBudgetsList()
                        val rulesList = database.categorizationRuleDao().getAllRulesList()
                        val list = database.transactionDao().getAllTransactionsList()
                        val touchedRules = rulesList.filter { ruleUsesSubcategory(it, sub) }
                        val subBudgets = allBudgets.filter { it.subcategoryId == id }
                        snapshot = UndoJsonHelper.CategorySnapshot(listOf(sub), touchedRules, subBudgets)

                        subBudgets.forEach { b ->
                            val targetParent = target.parentCategoryId ?: b.categoryId
                            if (database.budgetDao().getBudget(targetParent, target.id, b.monthYear) != null) {
                                database.budgetDao().deleteBudget(b.id)
                            } else {
                                database.budgetDao().updateBudget(b.copy(categoryId = targetParent, subcategoryId = target.id, updatedAt = now))
                            }
                        }
                        touchedRules.forEach { rule ->
                            repository.updateRule(rule.copy(subcategoryId = target.id, subcategoryName = target.name, updatedAt = now))
                        }
                        list.filter { subcategoryMatches(it, sub) }.forEach { tx ->
                            database.transactionDao().updateTransactionCategoryWithSubcategory(
                                tx.id, tx.categoryId, tx.categoryName, target.id, target.name, tx.transactionType
                            )
                            prevTxs.add(tx)
                            newTxs.add(tx.copy(subcategoryId = target.id, subcategoryName = target.name, updatedAt = now))
                        }
                        repository.deleteCategory(id)
                    }
                    undoCoordinator.recordUndoAction(
                        actionType = "MOVE_CATEGORY",
                        description = "Deleted '${sub.name}' (${prevTxs.size} txs moved to ${target.name})",
                        previousTxs = prevTxs,
                        newTxs = newTxs,
                        categorySnapshot = snapshot
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("YosanDB", "Operation non-fatal failure", e)
                showMessage("Failed to delete subcategory: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    suspend fun keptTransferCategoryIds(): Set<Long> = TransferCategoryReview(database).keptIds()

    /** The user chose to keep [ids] as transfer categories: stop asking about them. */
    fun keepTransferCategories(ids: Collection<Long>) {
        scope.launch { TransferCategoryReview(database).keep(ids) }
    }

    /** Moves root categories [ids] (with subcategories, rules and transactions) to [newType]; undoable. */
    fun retypeCategories(ids: Collection<Long>, newType: CategoryType) {
        if (ids.isEmpty()) return
        scope.launch {
            try {
                val result = TransferCategoryReview(database).retype(ids, newType)
                result.previous.map { it.accountId }.distinct().forEach { repository.recalculateAccountBalance(it) }
                val names = result.snapshot.categories.filter { it.parentCategoryId == null }.map { it.name }
                val typeLabel = newType.name.lowercase().replaceFirstChar { it.uppercase() }
                undoCoordinator.recordUndoAction(
                    actionType = "MOVE_CATEGORY",
                    description = "Changed ${names.joinToString()} to $typeLabel",
                    previousTxs = result.previous,
                    newTxs = result.updated,
                    categorySnapshot = result.snapshot
                )
                showMessage(if (names.size == 1) "'${names.first()}' is now an $typeLabel category" else "${names.size} categories are now $typeLabel")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("YosanDB", "Category type change failed", e)
                showMessage("Couldn't change the category type")
            }
        }
    }

    fun updateCategory(category: CategoryEntity) {
        scope.launch {
            try {
                repository.updateCategory(category)
                if (category.parentCategoryId != null) {
                    database.transactionDao().renameSubcategoryOnTransactions(category.id, category.name)
                    val rulesList = database.categorizationRuleDao().getAllRulesList()
                    rulesList.forEach { rule ->
                        if (rule.subcategoryId == category.id) {
                            repository.updateRule(rule.copy(subcategoryName = category.name, updatedAt = System.currentTimeMillis()))
                        }
                    }
                } else {
                    val list = database.transactionDao().getAllTransactionsList()
                    val affectedAccountIds = mutableSetOf<Long>()
                    list.forEach { tx ->
                        if (tx.categoryId == category.id) {
                            val resolvedType = when (category.type) {
                                CategoryType.INCOME -> TransactionType.INCOME
                                CategoryType.INVESTMENT -> TransactionType.INVESTMENT
                                CategoryType.LENDING -> TransactionType.LENDING
                                CategoryType.BORROWING -> TransactionType.BORROWING
                                CategoryType.OTHER -> TransactionType.TRANSFER
                                else -> TransactionType.EXPENSE
                            }
                            database.transactionDao().updateTransactionCategoryWithSubcategory(
                                tx.id,
                                category.id,
                                category.name,
                                tx.subcategoryId,
                                tx.subcategoryName,
                                resolvedType
                            )
                            affectedAccountIds.add(tx.accountId)
                        }
                    }
                    affectedAccountIds.forEach { accId ->
                        repository.recalculateAccountBalance(accId)
                    }
                    val rulesList = database.categorizationRuleDao().getAllRulesList()
                    rulesList.forEach { rule ->
                        if (rule.categoryId == category.id) {
                            val updatedRule = rule.copy(
                                categoryName = category.name,
                                transactionType = when (category.type) {
                                    CategoryType.INCOME -> TransactionType.INCOME
                                    CategoryType.INVESTMENT -> TransactionType.INVESTMENT
                                    CategoryType.LENDING -> TransactionType.LENDING
                                    CategoryType.BORROWING -> TransactionType.BORROWING
                                    CategoryType.OTHER -> TransactionType.TRANSFER
                                    else -> TransactionType.EXPENSE
                                }
                            )
                            repository.updateRule(updatedRule)
                        }
                    }
                }
                showMessage("Category updated")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("YosanDB", "Failed to update category", e)
                showMessage("Failed to update category: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    companion object {
        /** True when [tx] looks like it was filled by [rule]: description has the keyword and it sits in the rule's category. */
        fun ruleFilledTransaction(rule: CategorizationRuleEntity, tx: TransactionEntity): Boolean {
            val normalizedKeyword = CategorizationEngine.normalize(rule.keyword)
            if (normalizedKeyword.isBlank()) return false
            val keywordHit = CategorizationEngine.normalize(tx.description).contains(normalizedKeyword) ||
                tx.description.contains(rule.keyword.trim(), ignoreCase = true)
            return keywordHit && (tx.categoryId == rule.categoryId || tx.categoryName.equals(rule.categoryName, ignoreCase = true))
        }
    }
}
