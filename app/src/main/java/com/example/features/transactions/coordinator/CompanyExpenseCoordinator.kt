package com.example.features.transactions.coordinator

import com.example.data.local.AppDatabase
import com.example.data.local.entity.CompanyExpenseEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.GetCompanyExpensesUseCase
import com.example.features.transactions.CompanyExpensePrompt
import com.example.repository.FinanceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.room.withTransaction
import com.example.features.rules.CategorizationEngine

class CompanyExpenseCoordinator(
    private val database: AppDatabase,
    private val repository: FinanceRepository,
    private val scope: CoroutineScope,
    private val getCompanyExpensesUseCase: GetCompanyExpensesUseCase,
    private val showMessage: (String) -> Unit,
    private val appPreferences: com.example.utils.AppPreferences? = null,
    private val undoCoordinator: UndoCoordinator? = null
) {
    private val keywordTagger = OfficialKeywordTagger(database)
    val companyExpenses: StateFlow<List<CompanyExpenseEntity>> = getCompanyExpensesUseCase()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _companyExpensePrompt = MutableStateFlow<CompanyExpensePrompt?>(null)
    val companyExpensePrompt: StateFlow<CompanyExpensePrompt?> = _companyExpensePrompt.asStateFlow()

    private val _pendingCompanyExpenses = MutableStateFlow<List<CompanyExpensePrompt>>(emptyList())
    val pendingCompanyExpenses: StateFlow<List<CompanyExpensePrompt>> = _pendingCompanyExpenses.asStateFlow()

    /** One scan at a time: two overlapping scans could both log the same claim. */
    private val scanMutex = kotlinx.coroutines.sync.Mutex()

    fun scanForCompanyExpenses() {
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            scanMutex.lock()
            try {
                // No keyword until the user sets one, so Official Expenses start empty.
                // Read the active user's own keyword: the global one may belong to another account.
                val customKeyword = appPreferences
                    ?.getOfficialExpenseKeywordForUser(com.example.data.local.AppDatabase.getActiveUserKey())
                    .orEmpty()
                val customKeywords = OfficialKeywordTagger.keywords(customKeyword)
                fun hasKeyword(text: String): Boolean = OfficialKeywordTagger.matchesKeyword(customKeyword, text)

                // Mark up front: an uncategorized expense whose description holds the user's
                // official keyword is filed as Official Expense straight away, without a prompt.
                // The tagger remembers the earlier state so a keyword change can revert it.
                keywordTagger.tag(customKeyword)

                val transactions = database.transactionDao().getAllTransactionsList()
                val expenses = database.companyExpenseDao().getAllCompanyExpensesList()

                // Check for Reimbursements against outstanding company expenses. A match only
                // raises its prompt: the debits below are still logged (the scan used to stop here,
                // so keyword expenses never reached Official Expenses while a match was waiting).
                var reimbursementPrompt: CompanyExpensePrompt? = null
                if (expenses.isNotEmpty()) {
                    val credits = transactions.filter {
                        (it.creditAmount > 0.0 || (it.amount > 0.0 && it.transactionType == TransactionType.INCOME)) &&
                        (customKeywords.any { k -> it.description.contains(k, ignoreCase = true) } ||
                         it.description.contains("company", ignoreCase = true) ||
                         it.description.contains("reimbursement", ignoreCase = true) ||
                         it.description.contains("claim", ignoreCase = true))
                    }
                    val outstandingExpenses = expenses.filter { !it.isReimbursed }

                    for (credit in credits) {
                        val creditAmt = if (credit.creditAmount > 0.0) credit.creditAmount else credit.amount
                        val match = outstandingExpenses.firstOrNull { Math.abs(it.amount - creditAmt) < 0.01 }
                        if (match != null) {
                            reimbursementPrompt = CompanyExpensePrompt(
                                transactionId = credit.id,
                                description = credit.description,
                                amount = creditAmt,
                                date = credit.transactionDate,
                                isReimbursement = true,
                                matchingExpenseId = match.id
                            )
                            break
                        }
                    }
                }

                // Only rows the user filed as official, or that their own keyword matches. Built-in
                // words ("company", "official", ...) used to flag ordinary expenses with no keyword set.
                val debits = transactions.filter { OfficialKeywordTagger.isOfficialCandidate(it, customKeyword) }
                // Claims the user deleted stay deleted: the scan must not log them again
                val dismissed = DismissedClaims.read(database)
                val unlogged = debits.filter { debit ->
                    val debitAmt = if (debit.debitAmount > 0.0) debit.debitAmount else debit.amount
                    DismissedClaims.key(debit.transactionDate, debitAmt, debit.description) !in dismissed && !expenses.any {
                        it.date == debit.transactionDate && Math.abs(it.amount - debitAmt) < 0.01 && it.reason.equals(debit.description, ignoreCase = true)
                    }
                }.map { debit ->
                    val debitAmt = if (debit.debitAmount > 0.0) debit.debitAmount else debit.amount
                    CompanyExpensePrompt(
                        transactionId = debit.id,
                        description = debit.description,
                        amount = debitAmt,
                        date = debit.transactionDate,
                        isReimbursement = false
                    )
                }

                // Keyword or Official Expense matches are logged automatically; the rest (e.g. a
                // custom category holding the keyword) ask first.
                val autoIds = debits.filter { debit ->
                    OfficialKeywordTagger.isOfficialCategoryName(debit.categoryName) || hasKeyword(debit.description)
                }.map { it.id }.toSet()
                val (autoLog, needsPrompt) = unlogged.partition { it.transactionId in autoIds }
                if (autoLog.isNotEmpty()) {
                    val logged = insertCompanyExpenses(autoLog)
                    val descriptionById = debits.associate { it.id to it.description }
                    logged.forEach { (txId, expenseId) ->
                        if (hasKeyword(descriptionById[txId].orEmpty())) keywordTagger.rememberLoggedClaim(txId, expenseId)
                    }
                    if (logged.isNotEmpty()) showMessage("${logged.size} official expenses logged successfully")
                }

                _pendingCompanyExpenses.value = needsPrompt
                if (reimbursementPrompt != null) {
                    _companyExpensePrompt.value = reimbursementPrompt
                } else if (needsPrompt.isNotEmpty()) {
                    _companyExpensePrompt.value = needsPrompt.first()
                }
            } catch (e: Exception) {
                android.util.Log.w("YosanDB", "Operation non-fatal failure", e)
            } finally {
                scanMutex.unlock()
            }
        }
    }

    /** Logs claims for [prompts] that aren't logged yet; returns transaction id to new claim id. */
    private suspend fun insertCompanyExpenses(prompts: List<CompanyExpensePrompt>): Map<Long, Long> {
        val currentExpenses = database.companyExpenseDao().getAllCompanyExpensesList()
        val logged = mutableMapOf<Long, Long>()
        prompts.forEach { prompt ->
            val existingExp = currentExpenses.find {
                it.date == prompt.date && Math.abs(it.amount - prompt.amount) < 0.01 && it.reason.equals(prompt.description, ignoreCase = true)
            }
            if (existingExp == null) {
                val newId = repository.insertCompanyExpense(
                    CompanyExpenseEntity(
                        date = prompt.date,
                        amount = prompt.amount,
                        reason = prompt.description,
                        companyName = "Corporate",
                        category = "Official Expense",
                        paymentMethod = "Corporate Card / UPI",
                        notes = ""
                    )
                )
                logged[prompt.transactionId] = newId
            }
        }
        return logged
    }

    /**
     * Saves the official keyword. Transactions the old keyword filed as Official Expense that the
     * new one doesn't match go back to how they were, with the claims it logged by itself; the
     * change can be undone from Undo & action history.
     */
    fun changeOfficialKeyword(userEmail: String?, newKeyword: String, onDone: (String) -> Unit = {}) {
        val prefs = appPreferences ?: return
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val clean = newKeyword.trim()
                val oldKeyword = prefs.getOfficialExpenseKeywordForUser(userEmail)
                // Before 1.1.59 an unset keyword silently meant "Company"
                val legacyKeyword = oldKeyword.ifBlank {
                    if (prefs.hasStoredOfficialExpenseKeyword()) "" else OfficialKeywordTagger.LEGACY_DEFAULT_KEYWORD
                }
                prefs.setOfficialExpenseKeywordForUser(userEmail, clean)
                // The scan reads the keyword of the open profile; save it there too, so a keyword
                // typed while the email isn't loaded yet still reaches Official Expenses
                val activeKey = com.example.data.local.AppDatabase.getActiveUserKey()
                if (com.example.data.local.AppDatabase.sanitizeUserKey(userEmail) != activeKey) {
                    prefs.setOfficialExpenseKeywordForUser(activeKey, clean)
                }
                prefs.officialExpenseKeyword = clean

                val reverted = keywordTagger.revert(clean, legacyKeyword)
                if (reverted.official.isNotEmpty() || !oldKeyword.equals(clean, ignoreCase = true)) {
                    undoCoordinator?.recordUndoAction(
                        actionType = UndoCoordinator.CHANGE_OFFICIAL_KEYWORD,
                        description = if (clean.isBlank()) "Cleared official keyword" else "Official keyword set to '$clean'",
                        previousTxs = reverted.official,
                        newTxs = reverted.restored,
                        snapshotJson = org.json.JSONObject()
                            .put("keyword", oldKeyword)
                            .put("email", userEmail.orEmpty())
                            .toString()
                    )
                }
                scanForCompanyExpenses()
                val base = if (clean.isBlank()) "Official expense keyword cleared" else "Official expense keyword set to '$clean'"
                val message = if (reverted.official.isEmpty()) base else "$base. ${reverted.official.size} transactions moved back out of Official Expense."
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onDone(message) }
            } catch (e: Exception) {
                android.util.Log.w("YosanDB", "Official keyword change failed", e)
            }
        }
    }

    /**
     * Logs the pending official expenses; with [onlyTransactionIds] just those (the rest stay
     * pending). A prompt repeating one already logged, or one earlier in the list, is skipped.
     */
    fun logAllPendingCompanyExpenses(onlyTransactionIds: Set<Long>? = null) {
        scope.launch {
            try {
                val all = _pendingCompanyExpenses.value
                val pending = if (onlyTransactionIds == null) all else all.filter { it.transactionId in onlyTransactionIds }
                val currentExpenses = database.companyExpenseDao().getAllCompanyExpensesList().toMutableList()
                var loggedCount = 0
                pending.forEach { prompt ->
                    val existingExp = currentExpenses.find {
                        it.date == prompt.date && Math.abs(it.amount - prompt.amount) < 0.01 && it.reason.equals(prompt.description, ignoreCase = true)
                    }
                    if (existingExp == null) {
                        val expense = CompanyExpenseEntity(
                            date = prompt.date,
                            amount = prompt.amount,
                            reason = prompt.description,
                            companyName = "Corporate",
                            category = "Official Expense",
                            paymentMethod = "Corporate Card / UPI",
                            notes = ""
                        )
                        repository.insertCompanyExpense(expense)
                        currentExpenses += expense
                        loggedCount++
                    }
                }
                val handled = pending.map { it.transactionId }.toSet()
                _pendingCompanyExpenses.value = all.filter { it.transactionId !in handled }
                if (loggedCount > 0) {
                    showMessage("$loggedCount official expenses logged successfully")
                }
            } catch (e: Exception) { android.util.Log.w("YosanDB", "Operation non-fatal failure", e) }
        }
    }

    fun dismissPendingCompanyExpenses() {
        _pendingCompanyExpenses.value = emptyList()
    }

    /** Drops [transactionIds] from the pending official expenses without logging them. */
    fun dropPendingCompanyExpenses(transactionIds: Set<Long>) {
        _pendingCompanyExpenses.value = _pendingCompanyExpenses.value.filter { it.transactionId !in transactionIds }
    }

    fun acceptCompanyExpensePrompt(prompt: CompanyExpensePrompt) {
        scope.launch {
            try {
                val currentExpenses = database.companyExpenseDao().getAllCompanyExpensesList()
                val existingExp = currentExpenses.find {
                    it.date == prompt.date && Math.abs(it.amount - prompt.amount) < 0.01 && it.reason.equals(prompt.description, ignoreCase = true)
                }
                if (existingExp == null) {
                    val tx = database.transactionDao().getTransactionById(prompt.transactionId)
                    val cat = tx?.categoryName?.takeIf { it.isNotBlank() && !it.equals("Uncategorized", ignoreCase = true) } ?: "Official Expense"
                    val expense = CompanyExpenseEntity(
                        date = prompt.date,
                        amount = prompt.amount,
                        reason = prompt.description,
                        companyName = "Corporate",
                        category = cat,
                        paymentMethod = "Corporate Card / UPI",
                        notes = ""
                    )
                    repository.insertCompanyExpense(expense)
                    showMessage("Official expense of ${prompt.amount} logged")
                } else {
                    showMessage("Expense is already logged")
                }
                _companyExpensePrompt.value = null
                val remaining = _pendingCompanyExpenses.value.filter { it.transactionId != prompt.transactionId }
                _pendingCompanyExpenses.value = remaining
                if (remaining.isNotEmpty()) {
                    _companyExpensePrompt.value = remaining.first()
                } else {
                    scanForCompanyExpenses()
                }
            } catch (e: Exception) { android.util.Log.w("YosanDB", "Operation non-fatal failure", e) }
        }
    }

    fun acceptReimbursementPrompt(prompt: CompanyExpensePrompt) {
        scope.launch {
            try {
                if (prompt.matchingExpenseId != null) {
                    repository.updateReimbursementStatus(prompt.matchingExpenseId, true)
                    _companyExpensePrompt.value = null
                    showMessage("Expense marked as reimbursed")
                    val remaining = _pendingCompanyExpenses.value.filter { it.transactionId != prompt.transactionId }
                    _pendingCompanyExpenses.value = remaining
                    if (remaining.isNotEmpty()) {
                        _companyExpensePrompt.value = remaining.first()
                    } else {
                        scanForCompanyExpenses()
                    }
                }
            } catch (e: Exception) { android.util.Log.w("YosanDB", "Operation non-fatal failure", e) }
        }
    }

    fun dismissCompanyExpensePrompt() {
        val currentPrompt = _companyExpensePrompt.value
        _companyExpensePrompt.value = null
        if (currentPrompt != null) {
            val remaining = _pendingCompanyExpenses.value.filter { it.transactionId != currentPrompt.transactionId }
            _pendingCompanyExpenses.value = remaining
            if (remaining.isNotEmpty()) {
                _companyExpensePrompt.value = remaining.first()
            }
        }
    }

    fun addCompanyExpense(
        date: String,
        amount: Double,
        reason: String,
        category: String,
        company: String,
        method: String,
        notes: String,
        advanceId: String? = null
    ) {
        scope.launch {
            val finalNotes = if (!advanceId.isNullOrBlank()) {
                val cleanAdv = advanceId.trim()
                val tag = if (cleanAdv.startsWith("#")) cleanAdv else "#$cleanAdv"
                if (notes.contains(cleanAdv, ignoreCase = true)) notes else if (notes.isBlank()) tag else "$notes $tag"
            } else {
                notes
            }
            val exp = CompanyExpenseEntity(
                date = date,
                amount = amount,
                reason = reason,
                category = category,
                companyName = company,
                paymentMethod = method,
                notes = finalNotes
            )
            repository.insertCompanyExpense(exp)
            showMessage("Company expense recorded" + (if (!advanceId.isNullOrBlank()) " ($advanceId)" else ""))
        }
    }

    fun linkCompanyExpenseToAdvance(expenseId: Long, advanceId: String?) {
        scope.launch {
            val exp = companyExpenses.value.find { it.id == expenseId }
                ?: database.companyExpenseDao().getAllCompanyExpensesList().find { it.id == expenseId }
            if (exp != null) {
                val cleanNotes = exp.notes.replace(Regex("""#(ADV[-_ ]*\d+)""", RegexOption.IGNORE_CASE), "").trim()
                val newNotes = if (!advanceId.isNullOrBlank()) {
                    val tag = if (advanceId.startsWith("#")) advanceId else "#$advanceId"
                    if (cleanNotes.isBlank()) tag else "$cleanNotes $tag"
                } else {
                    cleanNotes
                }
                val updated = exp.copy(notes = newNotes, updatedAt = System.currentTimeMillis())
                repository.updateCompanyExpense(updated)
                showMessage(if (!advanceId.isNullOrBlank()) "Expense linked to $advanceId" else "Unlinked from Advance")
            }
        }
    }

    fun updateCompanyExpense(expense: CompanyExpenseEntity) {
        scope.launch {
            repository.updateCompanyExpense(expense)
            showMessage("Company expense updated")
        }
    }

    fun toggleCompanyReimbursement(id: Long, currentStatus: Boolean) {
        scope.launch {
            repository.updateReimbursementStatus(id, !currentStatus)
            showMessage(if (!currentStatus) "Marked as reimbursed" else "Marked as pending reimbursement")
        }
    }

    fun markCompanyExpenseApplied(id: Long, applied: Boolean) {
        scope.launch {
            val exp = companyExpenses.value.find { it.id == id }
                ?: database.companyExpenseDao().getAllCompanyExpensesList().find { it.id == id }
            if (exp != null) {
                val cleanNotes = exp.notes.replace("#APPLIED", "", ignoreCase = true).replace("[APPLIED]", "", ignoreCase = true).trim()
                val newNotes = if (applied) {
                    if (cleanNotes.isBlank()) "#APPLIED" else "$cleanNotes #APPLIED"
                } else {
                    cleanNotes
                }
                val updated = exp.copy(
                    isReimbursed = false,
                    claimStatus = if (applied) com.example.data.local.entity.ClaimStatus.SUBMITTED else com.example.data.local.entity.ClaimStatus.PENDING,
                    submittedDate = if (applied) com.example.utils.DateUtils.getCurrentDate() else null,
                    notes = newNotes,
                    updatedAt = System.currentTimeMillis()
                )
                repository.updateCompanyExpense(updated)
                showMessage(if (applied) "Claim marked as Applied" else "Claim moved to Pending")
            }
        }
    }

    fun markCompanyExpenseReimbursed(id: Long, reimbursed: Boolean) {
        scope.launch {
            val exp = companyExpenses.value.find { it.id == id }
                ?: database.companyExpenseDao().getAllCompanyExpensesList().find { it.id == id }
            if (exp != null) {
                val updated = exp.copy(
                    isReimbursed = reimbursed,
                    claimStatus = if (reimbursed) com.example.data.local.entity.ClaimStatus.APPROVED else com.example.data.local.entity.ClaimStatus.PENDING,
                    approvedAmount = if (reimbursed) (exp.approvedAmount ?: exp.amount) else null,
                    reimbursedAmount = if (reimbursed) (exp.approvedAmount ?: exp.amount) else 0.0,
                    updatedAt = System.currentTimeMillis()
                )
                repository.updateCompanyExpense(updated)
                showMessage(if (reimbursed) "Marked as Reimbursed" else "Moved to Pending Claims")
            }
        }
    }

    fun deleteCompanyExpense(id: Long) = deleteCompanyExpenses(listOf(id))

    /** Deletes the claims as one step that Undo puts back; the keyword scan won't log them again. */
    fun deleteCompanyExpenses(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        scope.launch {
            val claims = ids.distinct().mapNotNull { database.companyExpenseDao().getExpenseById(it) }
            if (claims.isEmpty()) return@launch
            database.withTransaction {
                claims.forEach { database.companyExpenseDao().deleteCompanyExpense(it.id) }
                DismissedClaims.add(database, claims)
            }
            undoCoordinator?.recordUndoAction(
                actionType = UndoCoordinator.DELETE_RECORDS,
                description = if (claims.size == 1) "Deleted official claim '${claims[0].reason.take(24)}'" else "Deleted ${claims.size} official claims",
                snapshotJson = com.example.utils.DeletedRecords.wrap(com.example.utils.DeletedRecords(companyExpenses = claims))
            )
            showMessage(if (claims.size == 1) "Official claim deleted" else "${claims.size} official claims deleted")
        }
    }

    fun linkTransactionToReimbursement(txId: Long, expenseId: Long?) {
        scope.launch {
            try {
                val tx = repository.getTransactionById(txId) ?: return@launch
                val allExpenses = database.companyExpenseDao().getAllCompanyExpensesList()

                // If this transaction was previously linked to another expense, unlink that expense
                val previouslyLinkedExp = allExpenses.find {
                    it.notes.contains("Statement #$txId") || it.notes.contains("#REIMB-TX-$txId") || tx.advanceId == "REIMB-${it.id}"
                }
                if (previouslyLinkedExp != null && previouslyLinkedExp.id != expenseId) {
                    val cleanNotes = previouslyLinkedExp.notes
                        .replace("#REIMB-TX-$txId", "")
                        .replace("Statement #$txId", "")
                        .trim()
                    repository.updateCompanyExpense(
                        previouslyLinkedExp.copy(
                            isReimbursed = false,
                            claimStatus = com.example.data.local.entity.ClaimStatus.PENDING,
                            reimbursedAmount = 0.0,
                            notes = cleanNotes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }

                if (expenseId != null) {
                    val targetExp = allExpenses.find { it.id == expenseId }
                    if (targetExp != null) {
                        val cleanNotes = targetExp.notes.replace("#REIMB-TX-$txId", "").replace("Statement #$txId", "").trim()
                        val newExpNotes = if (cleanNotes.isBlank()) "#REIMB-TX-$txId Statement #$txId" else "$cleanNotes #REIMB-TX-$txId Statement #$txId"
                        val creditAmt = if (tx.creditAmount > 0) tx.creditAmount else tx.amount
                        repository.updateCompanyExpense(
                            targetExp.copy(
                                isReimbursed = true,
                                claimStatus = com.example.data.local.entity.ClaimStatus.APPROVED,
                                approvedAmount = targetExp.approvedAmount ?: targetExp.amount,
                                reimbursedAmount = creditAmt.coerceAtMost(targetExp.amount),
                                notes = newExpNotes,
                                updatedAt = System.currentTimeMillis()
                            )
                        )

                        val cleanTxNotes = tx.notes.replace(Regex("""#REIMB[-_ ]*EXP[-_ ]*\d+""", RegexOption.IGNORE_CASE), "").trim()
                        val newTxNotes = if (cleanTxNotes.isBlank()) "#REIMB-EXP-$expenseId" else "$cleanTxNotes #REIMB-EXP-$expenseId"
                        repository.updateTransaction(
                            tx.copy(
                                advanceId = "REIMB-$expenseId",
                                notes = newTxNotes,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        showMessage("Linked to Claim #${targetExp.id} (${targetExp.reason})")
                    }
                } else {
                    val cleanTxNotes = tx.notes.replace(Regex("""#REIMB[-_ ]*EXP[-_ ]*\d+""", RegexOption.IGNORE_CASE), "").trim()
                    val newAdvanceId = if (tx.advanceId?.startsWith("REIMB", ignoreCase = true) == true) null else tx.advanceId
                    repository.updateTransaction(
                        tx.copy(
                            advanceId = newAdvanceId,
                            notes = cleanTxNotes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    showMessage("Reimbursement link removed")
                }
            } catch (e: Exception) {
                android.util.Log.w("YosanDB", "Failed to link reimbursement", e)
            }
        }
    }

    fun clearPrompts() {
        _companyExpensePrompt.value = null
        _pendingCompanyExpenses.value = emptyList()
    }
}

/**
 * Official claims the user deleted. The keyword scan would otherwise log them again on its next
 * run (it logs every keyword expense that has no claim), so deleting a claim never stuck.
 * Undoing the delete takes the claim off this list.
 */
object DismissedClaims {
    private const val KEY = "official_claims_dismissed"

    fun key(date: String, amount: Double, reason: String) =
        "$date|${Math.round(amount * 100)}|${reason.trim().lowercase()}"

    fun key(claim: CompanyExpenseEntity) = key(claim.date, claim.amount, claim.reason)

    suspend fun read(database: AppDatabase): Set<String> =
        runCatching {
            val arr = org.json.JSONArray(database.syncDao().getMetadataValue(KEY).orEmpty().ifBlank { "[]" })
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }.getOrDefault(emptySet())

    private suspend fun write(database: AppDatabase, keys: Set<String>) {
        database.syncDao().setMetadata(
            com.example.data.local.entity.SyncMetadataEntity(KEY, org.json.JSONArray(keys.toList()).toString())
        )
    }

    suspend fun add(database: AppDatabase, claims: List<CompanyExpenseEntity>) {
        if (claims.isEmpty()) return
        write(database, read(database) + claims.map { key(it) })
    }

    suspend fun remove(database: AppDatabase, claims: List<CompanyExpenseEntity>) {
        if (claims.isEmpty()) return
        write(database, read(database) - claims.map { key(it) }.toSet())
    }
}
