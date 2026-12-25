package com.example.utils

import com.example.data.local.AppDatabase
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.BudgetEntity
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CompanyExpenseEntity
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanRepaymentEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.PendingTransactionEntity
import com.example.data.local.entity.StatementImportEntity
import com.example.data.local.entity.TransactionEntity
import org.json.JSONObject

/**
 * Adds what a backup from another phone has and this phone doesn't.
 *
 * Row ids are only meaningful on the phone that made them: account 3 there can be account 5 here. Each
 * row is therefore matched by what it describes, new rows get a new id, and references between rows
 * (account, category, loan, import) are translated. Transactions deleted on this phone stay deleted.
 *
 * Call the sections in the order they are declared, inside one database transaction.
 */
internal class BackupMerger private constructor(
    private val database: AppDatabase,
    private val deletedSyncIds: Set<String>,
    private val remoteLinks: List<RemoteLink>
) {
    /** The references of one transaction in the backup, with the backup's own ids. */
    private data class RemoteLink(
        val deletedHere: Boolean,
        val accountId: Long,
        val loanId: Long,
        val importId: Long,
        val date: String,
        val amount: Double
    )

    private val accountIds = mutableMapOf<Long, Long>()
    private val categoryIds = mutableMapOf<Long, Long>()
    private val loanIds = mutableMapOf<Long, Long>()
    private val importIds = mutableMapOf<Long, Long>()

    /** Loans that were already on this phone: only their totals need updating for merged repayments. */
    private val knownLoans = mutableMapOf<Long, LoanEntity>()

    /**
     * True when the backup's transactions for a record were all deleted on this phone: the record was
     * deleted with them, so it must not come back either.
     */
    private fun deletedHere(links: List<RemoteLink>): Boolean = links.isNotEmpty() && links.all { it.deletedHere }

    private fun key(vararg parts: Any?): String = parts.joinToString("|") { it?.toString()?.trim()?.lowercase().orEmpty() }

    /** Pairs each incoming row with at most one local row, so two identical entries stay two entries. */
    private class LocalRows<T>(rows: List<T>, private val keyOf: (T) -> String) {
        private val byKey = rows.groupByTo(HashMap(), keyOf)
        fun takeMatch(incoming: T): T? = byKey[keyOf(incoming)]?.removeFirstOrNull()
    }

    suspend fun accounts(incoming: List<AccountEntity>): Int {
        val existing = database.accountDao().getAllAccountsList()
        val byKey = existing.associateBy({ key(it.accountName, it.bankName) }, { it.id }).toMutableMap()
        val hasDefault = existing.any { it.isDefault }
        val linksByAccount = remoteLinks.groupBy { it.accountId }
        var added = 0
        for (account in incoming) {
            val k = key(account.accountName, account.bankName)
            var localId = byKey[k]
            if (localId == null) {
                if (deletedHere(linksByAccount[account.id].orEmpty())) continue
                localId = database.accountDao().insertAccount(
                    account.copy(id = 0L, isDefault = account.isDefault && !hasDefault)
                )
                byKey[k] = localId
                added++
            }
            accountIds[account.id] = localId
        }
        return added
    }

    suspend fun categories(incoming: List<CategoryEntity>) {
        val byKey = database.categoryDao().getAllCategoriesList()
            .associateBy({ key(it.parentCategoryId, it.type, it.name) }, { it.id }).toMutableMap()
        val incomingIds = incoming.map { it.id }.toSet()
        // Parents first, so a subcategory's parent is already translated
        val (parents, children) = incoming.partition { it.parentCategoryId == null || it.parentCategoryId !in incomingIds }
        for (category in parents + children) {
            val parentId = category.parentCategoryId?.let { categoryIds[it] }
            val k = key(parentId, category.type, category.name)
            categoryIds[category.id] = byKey[k]
                ?: database.categoryDao().insertCategory(category.copy(id = 0L, parentCategoryId = parentId)).also { byKey[k] = it }
        }
    }

    suspend fun rules(incoming: List<CategorizationRuleEntity>) {
        fun ruleKey(rule: CategorizationRuleEntity) = key(rule.keyword, rule.matchType, rule.transactionType)
        val existing = database.categorizationRuleDao().getAllRulesList().associateBy(::ruleKey)
        for (rule in incoming.distinctBy(::ruleKey)) {
            val local = existing[ruleKey(rule)]
            if (local != null && local.updatedAt >= rule.updatedAt) continue
            val categoryId = if (rule.categoryId <= 0L) rule.categoryId else categoryIds[rule.categoryId] ?: continue
            database.categorizationRuleDao().insertRule(
                rule.copy(
                    id = local?.id ?: 0L,
                    categoryId = categoryId,
                    subcategoryId = rule.subcategoryId?.let { categoryIds[it] }
                )
            )
        }
    }

    suspend fun loans(incoming: List<LoanEntity>): Int {
        fun loanKey(loan: LoanEntity) = key(loan.personName, loan.amount, loan.lentDate)
        val existing = LocalRows(database.loanDao().getAllLoansList(), ::loanKey)
        val linksByLoan = remoteLinks.groupBy { it.loanId }
        var added = 0
        for (loan in incoming) {
            val local = existing.takeMatch(loan)
            if (local != null) {
                loanIds[loan.id] = local.id
                knownLoans[local.id] = local
            } else if (!deletedHere(linksByLoan[loan.id].orEmpty())) {
                loanIds[loan.id] = database.loanDao().insertLoan(loan.copy(id = 0L))
                added++
            }
        }
        return added
    }

    suspend fun statementImports(incoming: List<StatementImportEntity>) {
        fun importKey(item: StatementImportEntity) = key(item.fileName, item.bankName, item.importTimestamp)
        val existing = database.statementImportDao().getAllImportsList().associateBy(::importKey)
        val linksByImport = remoteLinks.groupBy { it.importId }
        for (item in incoming) {
            val local = existing[importKey(item)]
            if (local != null) {
                importIds[item.id] = local.id
            } else if (!deletedHere(linksByImport[item.id].orEmpty())) {
                importIds[item.id] = database.statementImportDao().insertImport(item.copy(id = 0L))
            }
        }
    }

    suspend fun transactions(incoming: List<TransactionEntity>): Int {
        fun fingerprint(tx: TransactionEntity) = key(tx.transactionDate, tx.amount, tx.description)
        val existing = database.transactionDao().getAllTransactionsList()
        val existingSyncIds = existing.mapTo(HashSet()) { it.syncId }
        val existingFingerprints = existing.mapTo(HashSet(), ::fingerprint)
        val added = incoming.filter {
            it.syncId !in deletedSyncIds && it.syncId !in existingSyncIds && fingerprint(it) !in existingFingerprints
        }.map { tx ->
            tx.copy(
                id = 0L,
                // 0 = not assigned to an account
                accountId = accountIds[tx.accountId] ?: 0L,
                categoryId = tx.categoryId?.let { categoryIds[it] },
                subcategoryId = tx.subcategoryId?.let { categoryIds[it] },
                linkedLoanId = tx.linkedLoanId?.let { loanIds[it] },
                importId = tx.importId?.let { importIds[it] }
            )
        }
        if (added.isNotEmpty()) database.transactionDao().insertTransactions(added)
        return added.size
    }

    suspend fun repayments(incoming: List<LoanRepaymentEntity>) {
        fun repaymentKey(loanId: Long, item: LoanRepaymentEntity) = key(loanId, item.amount, item.repaymentDate)
        val existing = database.loanRepaymentDao().getAllRepaymentsList().mapTo(HashSet()) { repaymentKey(it.loanId, it) }
        val deleted = remoteLinks.filter { it.deletedHere }.mapTo(HashSet()) { key(it.loanId, it.amount, it.date) }
        val added = incoming.mapNotNull { item ->
            val loanId = loanIds[item.loanId] ?: return@mapNotNull null
            if (repaymentKey(loanId, item) in existing || repaymentKey(item.loanId, item) in deleted) return@mapNotNull null
            item.copy(id = 0L, loanId = loanId)
        }
        if (added.isEmpty()) return
        database.loanRepaymentDao().insertRepayments(added)
        // Loans new to this phone came with their totals; the ones already here gain the new repayments
        for ((loanId, items) in added.groupBy { it.loanId }) {
            val loan = knownLoans[loanId] ?: continue
            val repaid = CurrencyFormatter.roundFinancialAmount(loan.amountRepaid + items.sumOf { it.amount })
            val remaining = CurrencyFormatter.roundFinancialAmount((loan.amount - repaid).coerceAtLeast(0.0))
            database.loanDao().insertLoan(
                loan.copy(
                    amountRepaid = repaid,
                    remainingAmount = remaining,
                    status = when {
                        loan.status == LoanStatus.CANCELLED -> loan.status
                        remaining <= 0.0 -> LoanStatus.PAID
                        else -> LoanStatus.PARTIALLY_PAID
                    },
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun companyExpenses(incoming: List<CompanyExpenseEntity>): Int {
        fun claimKey(item: CompanyExpenseEntity) = key(item.date, item.amount, item.reason, item.companyName)
        val existing = LocalRows(database.companyExpenseDao().getAllCompanyExpensesList(), ::claimKey)
        val changed = incoming.mapNotNull { item ->
            val local = existing.takeMatch(item)
            when {
                local == null -> item.copy(id = 0L)
                // The claim moved on (submitted, approved, reimbursed) on the other phone
                item.updatedAt > local.updatedAt -> item.copy(id = local.id)
                else -> null
            }
        }
        if (changed.isNotEmpty()) database.companyExpenseDao().insertCompanyExpenses(changed)
        return changed.count { it.id == 0L }
    }

    suspend fun budgets(incoming: List<BudgetEntity>) {
        fun budgetKey(item: BudgetEntity) = key(item.categoryId, item.subcategoryId, item.monthYear)
        val existing = database.budgetDao().getAllBudgetsList().mapTo(HashSet(), ::budgetKey)
        val added = incoming.mapNotNull { item ->
            val subcategoryId = item.subcategoryId?.let { categoryIds[it] ?: return@mapNotNull null }
            // Category 0 is not a real category (e.g. an overall budget), so there is nothing to translate
            val categoryId = if (item.categoryId <= 0L) item.categoryId else categoryIds[item.categoryId] ?: return@mapNotNull null
            item.copy(id = 0L, categoryId = categoryId, subcategoryId = subcategoryId).takeIf { existing.add(budgetKey(it)) }
        }
        if (added.isNotEmpty()) database.budgetDao().insertBudgets(added)
    }

    suspend fun pending(incoming: List<PendingTransactionEntity>) {
        val existing = database.pendingTransactionDao().getAllPendingTransactionsList().mapTo(HashSet()) { it.deduplicationKey }
        val added = incoming.filter { it.deduplicationKey !in existing }.map { item ->
            item.copy(
                id = 0L,
                accountId = accountIds[item.accountId] ?: 0L,
                categoryId = item.categoryId?.let { categoryIds[it] },
                subcategoryId = item.subcategoryId?.let { categoryIds[it] }
            )
        }
        if (added.isNotEmpty()) database.pendingTransactionDao().insertAll(added)
    }

    companion object {
        /** Reads what this phone deleted, and which records each transaction in the backup [root] refers to. */
        suspend fun create(database: AppDatabase, root: JSONObject): BackupMerger {
            val deleted = database.syncDao().getAllDeletedSyncIds().toSet()
            val array = root.optJSONArray("transactions")
            val links = (0 until (array?.length() ?: 0)).mapNotNull { index ->
                val tx = array?.optJSONObject(index) ?: return@mapNotNull null
                RemoteLink(
                    deletedHere = tx.optString("syncId") in deleted,
                    accountId = tx.optLong("accountId", 0L),
                    loanId = tx.optLong("linkedLoanId", 0L),
                    importId = tx.optLong("importId", 0L),
                    date = tx.optString("transactionDate"),
                    amount = tx.optDouble("amount", 0.0)
                )
            }
            return BackupMerger(database, deleted, links)
        }
    }
}
