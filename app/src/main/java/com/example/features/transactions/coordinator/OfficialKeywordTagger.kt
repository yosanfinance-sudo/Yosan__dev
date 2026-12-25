package com.example.features.transactions.coordinator

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.ClaimStatus
import com.example.data.local.entity.SyncMetadataEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.rules.CategorizationEngine
import com.example.utils.UndoJsonHelper
import org.json.JSONObject

/**
 * Files uncategorised expenses that contain the user's official keyword as "Official Expense",
 * and remembers what each transaction looked like before, so changing or clearing the keyword
 * can put them back (and drop the claims the keyword logged on its own).
 *
 * The memory lives in the user's own database (sync_metadata), so it follows account switches.
 */
class OfficialKeywordTagger(private val database: AppDatabase) {

    data class Reverted(val official: List<TransactionEntity>, val restored: List<TransactionEntity>)

    /** Tags uncategorised expenses matching [keyword]; returns them as they were before. */
    suspend fun tag(keyword: String): List<TransactionEntity> {
        if (keywords(keyword).isEmpty()) return emptyList()
        val toMark = database.transactionDao().getUncategorizedTransactions().filter { tx ->
            tx.transactionType == TransactionType.EXPENSE && tx.creditAmount <= 0.0 && matchesKeyword(keyword, tx.description)
        }
        if (toMark.isEmpty()) return emptyList()
        val officialCategory = database.categoryDao().getCategoryByName(OFFICIAL_CATEGORY)
        database.withTransaction {
            toMark.forEach { tx ->
                database.transactionDao().updateTransactionCategory(
                    tx.id,
                    officialCategory?.id,
                    officialCategory?.name ?: OFFICIAL_CATEGORY,
                    TransactionType.EXPENSE
                )
            }
            remember(toMark)
        }
        return toMark
    }

    /** Notes that the keyword logged claim [expenseId] for transaction [transactionId] by itself. */
    suspend fun rememberLoggedClaim(transactionId: Long, expenseId: Long) {
        val logged = readLogged()
        logged.put(transactionId.toString(), expenseId)
        database.syncDao().setMetadata(SyncMetadataEntity(LOGGED_KEY, logged.toString()))
    }

    /**
     * Puts back every transaction the keyword filed that [newKeyword] no longer matches, unless the
     * user has moved it to another category since. Claims the keyword logged by itself and that the
     * user hasn't touched are removed. [legacyKeyword] covers tags made before they were remembered.
     */
    suspend fun revert(newKeyword: String, legacyKeyword: String?): Reverted {
        val official = mutableListOf<TransactionEntity>()
        val restored = mutableListOf<TransactionEntity>()
        database.withTransaction {
            val remembered = readTagged()
            val candidates = if (remembered.isNotEmpty() || legacyKeyword.isNullOrBlank()) {
                remembered
            } else {
                // Tagged before 1.1.59: they were uncategorised expenses that held the old keyword
                database.transactionDao().getAllTransactionsList()
                    .filter { isOfficialCategoryName(it.categoryName) && matchesKeyword(legacyKeyword, it.description) }
                    .map {
                        it.copy(
                            categoryId = null, categoryName = "Uncategorized", subcategoryId = null, subcategoryName = null,
                            transactionType = TransactionType.EXPENSE, isCategorized = false, categorizationConfidence = 0f
                        )
                    }
            }
            val logged = readLogged()
            val stillTagged = mutableListOf<TransactionEntity>()
            val now = System.currentTimeMillis()
            for (before in candidates) {
                val current = database.transactionDao().getTransactionById(before.id) ?: continue
                if (!isOfficialCategoryName(current.categoryName)) continue
                if (matchesKeyword(newKeyword, current.description)) {
                    stillTagged += before
                    continue
                }
                val back = current.copy(
                    categoryId = before.categoryId,
                    categoryName = before.categoryName,
                    subcategoryId = before.subcategoryId,
                    subcategoryName = before.subcategoryName,
                    transactionType = before.transactionType,
                    isCategorized = before.isCategorized,
                    categorizationConfidence = before.categorizationConfidence,
                    updatedAt = now
                )
                database.transactionDao().updateTransaction(back)
                official += current
                restored += back

                val expenseId = if (logged.has(current.id.toString())) logged.optLong(current.id.toString()) else null
                val claim = expenseId?.let { database.companyExpenseDao().getExpenseById(it) }
                    ?: if (remembered.isEmpty()) findLegacyClaim(current) else null
                if (claim != null && !claim.isReimbursed && claim.claimStatus == ClaimStatus.PENDING && claim.notes.isBlank()) {
                    database.companyExpenseDao().deleteCompanyExpense(claim.id)
                }
                logged.remove(current.id.toString())
            }
            database.syncDao().setMetadata(SyncMetadataEntity(TAGGED_KEY, UndoJsonHelper.serializeTransactions(stillTagged)))
            removeClaimsNoLongerOfficial(newKeyword, logged)
            database.syncDao().setMetadata(SyncMetadataEntity(LOGGED_KEY, logged.toString()))
        }
        return Reverted(official, restored)
    }

    /**
     * Deletes the claims that were official only because of a keyword: an untouched claim (pending,
     * not reimbursed, no notes or advance) logged from a statement row (same date, amount and
     * description) whose row is no longer official under [newKeyword]. This covers claims logged
     * for rows the keyword matched but never re-filed (they had a category), claims accepted from
     * the "Official Expenses Detected" prompt and ones logged before tags were remembered. Claims
     * the user entered or edited (company, method, notes), and rows they filed under an official category, are kept.
     */
    private suspend fun removeClaimsNoLongerOfficial(newKeyword: String, logged: JSONObject) {
        val claims = database.companyExpenseDao().getAllCompanyExpensesList().filter {
            !it.isReimbursed && it.claimStatus == ClaimStatus.PENDING && it.notes.isBlank() &&
                it.advanceId.isNullOrBlank() && it.submittedDate == null &&
                // The fields the keyword scan and its prompt log claims with
                it.companyName == "Corporate" && it.paymentMethod == "Corporate Card / UPI"
        }
        if (claims.isEmpty()) return
        fun key(date: String, amount: Double, text: String) =
            "$date|${Math.round(amount * 100)}|${text.trim().lowercase()}"
        val rowsByKey = database.transactionDao().getAllTransactionsList().groupBy {
            key(it.transactionDate, if (it.debitAmount > 0.0) it.debitAmount else it.amount, it.description)
        }
        val loggedIds = logged.keys().asSequence().associateBy { logged.optLong(it) }
        for (claim in claims) {
            val rows = rowsByKey[key(claim.date, claim.amount, claim.reason)] ?: continue
            if (rows.any { isOfficialCandidate(it, newKeyword) }) continue
            database.companyExpenseDao().deleteCompanyExpense(claim.id)
            loggedIds[claim.id]?.let { logged.remove(it) }
        }
    }

    /** Undo of [revert]: files [official] again and remembers [before] as their earlier state. */
    suspend fun reapply(official: List<TransactionEntity>, before: List<TransactionEntity>) {
        database.withTransaction {
            val beforeById = before.associateBy { it.id }
            for (tx in official) {
                val current = database.transactionDao().getTransactionById(tx.id) ?: continue
                val expected = beforeById[tx.id]
                // Leave rows the user re-categorised after the revert
                if (expected != null && !current.categoryName.equals(expected.categoryName, ignoreCase = true)) continue
                database.transactionDao().updateTransaction(
                    current.copy(
                        categoryId = tx.categoryId,
                        categoryName = tx.categoryName,
                        subcategoryId = tx.subcategoryId,
                        subcategoryName = tx.subcategoryName,
                        transactionType = tx.transactionType,
                        isCategorized = tx.isCategorized,
                        categorizationConfidence = tx.categorizationConfidence,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            remember(before.filter { b -> official.any { it.id == b.id } })
        }
    }

    private suspend fun findLegacyClaim(tx: TransactionEntity) =
        database.companyExpenseDao().getAllCompanyExpensesList().firstOrNull {
            it.date == tx.transactionDate &&
                Math.abs(it.amount - (if (tx.debitAmount > 0.0) tx.debitAmount else tx.amount)) < 0.01 &&
                it.reason.equals(tx.description, ignoreCase = true) &&
                isOfficialCategoryName(it.category)
        }

    private suspend fun remember(before: List<TransactionEntity>) {
        if (before.isEmpty()) return
        val existing = readTagged()
        val merged = existing.filter { e -> before.none { it.id == e.id } } + before
        database.syncDao().setMetadata(SyncMetadataEntity(TAGGED_KEY, UndoJsonHelper.serializeTransactions(merged)))
    }

    private suspend fun readTagged(): List<TransactionEntity> =
        UndoJsonHelper.deserializeTransactions(database.syncDao().getMetadataValue(TAGGED_KEY).orEmpty())

    private suspend fun readLogged(): JSONObject =
        runCatching { JSONObject(database.syncDao().getMetadataValue(LOGGED_KEY).orEmpty().ifBlank { "{}" }) }
            .getOrDefault(JSONObject())

    companion object {
        const val OFFICIAL_CATEGORY = "Official Expense"
        /** Older "Assign company" builds filed rows under this name; it means the same category. */
        const val LEGACY_PLURAL_CATEGORY = "Official Expenses"
        const val TAGGED_KEY = "official_keyword_tagged"
        const val LOGGED_KEY = "official_keyword_logged"
        /** The keyword every install used before it became empty by default. */
        const val LEGACY_DEFAULT_KEYWORD = "Company"

        /** Separators between the user's keywords: "Company, Work; Client" is three keywords. */
        private val KEYWORD_SEPARATORS = Regex("[,;\n]")

        /** The user's keywords, one per comma/semicolon-separated entry, blanks dropped. */
        fun keywords(raw: String): List<String> =
            raw.split(KEYWORD_SEPARATORS).map { it.trim() }.filter { CategorizationEngine.normalize(it).isNotBlank() }

        /** True when [name] is the official category, in either spelling the app has used. */
        fun isOfficialCategoryName(name: String?): Boolean =
            name != null && (name.equals(OFFICIAL_CATEGORY, ignoreCase = true) || name.equals(LEGACY_PLURAL_CATEGORY, ignoreCase = true))

        /**
         * True when [text] holds any of the keywords in [keyword] as whole words. A keyword a
         * statement split across neighbouring words ("compa ny" for "company") also matches; a
         * keyword inside a longer word ("Companyx") still doesn't.
         */
        fun matchesKeyword(keyword: String, text: String): Boolean {
            val list = keywords(keyword)
            if (list.isEmpty()) return false
            val normalized = CategorizationEngine.normalize(text)
            val haystack = " $normalized "
            val tokens = normalized.split(' ').filter { it.isNotEmpty() }
            return list.any { k ->
                val needle = CategorizationEngine.normalize(k)
                haystack.contains(" $needle ") || matchesAcrossSplitWords(tokens, needle.replace(" ", ""))
            }
        }

        /** True when some run of neighbouring [tokens], joined without spaces, is exactly [compact]. */
        private fun matchesAcrossSplitWords(tokens: List<String>, compact: String): Boolean {
            if (compact.isEmpty()) return false
            for (start in tokens.indices) {
                if (!compact.startsWith(tokens[start])) continue
                val joined = StringBuilder()
                for (end in start until tokens.size) {
                    joined.append(tokens[end])
                    if (joined.length > compact.length || !compact.startsWith(joined)) break
                    if (joined.length == compact.length) return true
                }
            }
            return false
        }

        /**
         * A debit is an official-expense candidate only when the user filed it under an official
         * category or their own (non-blank) keyword matches it. With no keyword, nothing in the
         * description makes it official.
         */
        fun isOfficialCandidate(tx: TransactionEntity, keyword: String): Boolean {
            val isDebit = tx.debitAmount > 0.0 || (tx.amount > 0.0 && tx.transactionType == TransactionType.EXPENSE)
            if (!isDebit) return false
            if (tx.categoryName.contains("official", ignoreCase = true)) return true
            val list = keywords(keyword)
            if (list.isEmpty()) return false
            return matchesKeyword(keyword, tx.description) || list.any { tx.categoryName.contains(it, ignoreCase = true) }
        }
    }
}
