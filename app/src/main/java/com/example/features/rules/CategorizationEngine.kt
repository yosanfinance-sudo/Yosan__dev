package com.example.features.rules

import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionType

data class CategorizationResult(
    val categoryId: Long?,
    val categoryName: String,
    val transactionType: TransactionType,
    val confidence: Float,
    val matchedRule: CategorizationRuleEntity?,
    val subcategoryId: Long? = null,
    val subcategoryName: String? = null
)

object CategorizationEngine {

    private val NON_ALPHANUMERIC = Regex("[^a-z0-9\\s]")
    private val WHITESPACE = Regex("\\s+")
    private val DIGITS_ONLY = Regex("^[0-9]+$")

    // User REGEX rules are evaluated against every transaction; compile each pattern once.
    // Optional.empty() remembers an invalid pattern so it is not recompiled per transaction.
    private const val MAX_CACHED_PATTERNS = 256
    private val userPatternCache = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Regex>>()

    private fun compiledUserPattern(pattern: String): Regex? {
        if (userPatternCache.size > MAX_CACHED_PATTERNS) userPatternCache.clear()
        val cached = userPatternCache[pattern]
            ?: java.util.Optional.ofNullable(runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull())
                .also { userPatternCache[pattern] = it }
        return cached.orElse(null)
    }

    /** Whole-word search. Both arguments must already be [normalize]d (only a-z, 0-9 and spaces). */
    private fun containsWord(normalizedText: String, normalizedWord: String): Boolean {
        var start = normalizedText.indexOf(normalizedWord)
        while (start >= 0) {
            val end = start + normalizedWord.length
            if ((start == 0 || normalizedText[start - 1] == ' ') && (end == normalizedText.length || normalizedText[end] == ' ')) return true
            start = normalizedText.indexOf(normalizedWord, start + 1)
        }
        return false
    }

    fun normalize(text: String): String {
        return text
            .lowercase()
            .replace(NON_ALPHANUMERIC, " ")
            .replace(WHITESPACE, " ")
            .trim()
    }

    fun categorize(
        description: String,
        rules: List<CategorizationRuleEntity>,
        isCredit: Boolean = false
    ): CategorizationResult {
        val normalizedDesc = normalize(description)
        if (normalizedDesc.isBlank()) {
            return CategorizationResult(
                categoryId = null,
                categoryName = "Uncategorized",
                transactionType = if (isCredit) TransactionType.INCOME else TransactionType.EXPENSE,
                confidence = 0f,
                matchedRule = null
            )
        }

        // Active rules filtered by credit/debit compatibility and sorted by priority descending
        val activeSortedRules = rules.filter { rule ->
            if (!rule.isActive) return@filter false
            if (isCredit) {
                rule.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.BORROWING, TransactionType.TRANSFER)
            } else {
                rule.transactionType in listOf(TransactionType.EXPENSE, TransactionType.LENDING, TransactionType.INVESTMENT, TransactionType.TRANSFER)
            }
        }.sortedByDescending { it.priority }

        val matchedRules = mutableListOf<CategorizationRuleEntity>()
        var highestConfidence = 0.85f

        for (rule in activeSortedRules) {
            val normalizedKeyword = normalize(rule.keyword)
            if (normalizedKeyword.isBlank()) continue

            val isMatch = when (rule.matchType) {
                MatchType.CONTAINS -> normalizedDesc.contains(normalizedKeyword) || description.contains(rule.keyword.trim(), ignoreCase = true)
                MatchType.EXACT -> normalizedDesc == normalizedKeyword || description.trim().equals(rule.keyword.trim(), ignoreCase = true)
                MatchType.STARTS_WITH -> normalizedDesc.startsWith(normalizedKeyword) || description.trim().startsWith(rule.keyword.trim(), ignoreCase = true)
                MatchType.ENDS_WITH -> normalizedDesc.endsWith(normalizedKeyword) || description.trim().endsWith(rule.keyword.trim(), ignoreCase = true)
                MatchType.REGEX -> compiledUserPattern(rule.keyword)?.let { runCatching { it.containsMatchIn(description) }.getOrDefault(false) } ?: false
            }

            if (isMatch) {
                matchedRules.add(rule)
                val confidence = when {
                    rule.matchType == MatchType.EXACT -> 1.0f
                    normalizedDesc == normalizedKeyword -> 1.0f
                    containsWord(normalizedDesc, normalizedKeyword) -> 0.95f
                    else -> 0.85f
                }
                if (confidence > highestConfidence) {
                    highestConfidence = confidence
                }
            }
        }

        if (matchedRules.isNotEmpty()) {
            val primaryRule = matchedRules.first()
            // If the same keyword or narration matches rules with multiple distinct categories,
            // collect all of them and join comma-separated (e.g. "Food, Office Expense")
            val distinctCategories = matchedRules
                .map { it.categoryName.trim() }
                .filter { it.isNotBlank() && !it.equals("Uncategorized", ignoreCase = true) }
                .distinct()

            val combinedCategoryName = if (distinctCategories.isNotEmpty()) {
                distinctCategories.joinToString(", ")
            } else {
                primaryRule.categoryName
            }

            return CategorizationResult(
                categoryId = primaryRule.categoryId,
                categoryName = combinedCategoryName,
                transactionType = primaryRule.transactionType,
                confidence = highestConfidence,
                matchedRule = primaryRule,
                subcategoryId = primaryRule.subcategoryId,
                subcategoryName = primaryRule.subcategoryName
            )
        }

        // Nothing is guessed: without a user rule a transaction stays uncategorized
        val defaultType = if (isCredit) TransactionType.INCOME else TransactionType.EXPENSE
        val defaultCategory = "Uncategorized"

        return CategorizationResult(
            categoryId = null,
            categoryName = defaultCategory,
            transactionType = defaultType,
            confidence = 0.0f,
            matchedRule = null
        )
    }

    /**
     * Extracts a concise, clean keyword suggestion when a user categorizes a transaction manually.
     */
    fun suggestKeyword(description: String): String {
        val clean = normalize(description)
        val tokens = clean.split(" ").filter { it.length > 2 && !it.matches(DIGITS_ONLY) }
        // Look for prominent brand or business token
        val filtered = tokens.filterNot { 
            it in listOf("upi", "yesb0ptmupi", "yesb0yblupi", "idib000t039", "cnrb0000033", "transfer", "bank", "mrs", "mr", "and", "the", "for", "ticket") 
        }
        return filtered.firstOrNull() ?: tokens.firstOrNull() ?: description.take(15).trim()
    }
}
