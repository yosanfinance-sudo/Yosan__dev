package com.example.utils

import com.example.data.local.entity.BudgetEntity
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import org.json.JSONArray
import org.json.JSONObject

object UndoJsonHelper {

    fun serializeIds(ids: List<Long>): String {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        return array.toString()
    }

    fun deserializeIds(json: String): List<Long> {
        if (json.isBlank()) return emptyList()
        val list = mutableListOf<Long>()
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                list.add(array.getLong(i))
            }
        } catch (_: Exception) {}
        return list
    }

    fun serializeTransactions(transactions: List<TransactionEntity>): String {
        val array = JSONArray()
        for (tx in transactions) {
            val obj = JSONObject()
            obj.put("id", tx.id)
            obj.put("syncId", tx.syncId)
            obj.put("accountId", tx.accountId)
            obj.put("transactionDate", tx.transactionDate)
            obj.put("description", tx.description)
            obj.put("debitAmount", tx.debitAmount)
            obj.put("creditAmount", tx.creditAmount)
            obj.put("amount", tx.amount)
            obj.put("transactionType", tx.transactionType.name)
            if (tx.balanceAfterTransaction != null) {
                obj.put("balanceAfterTransaction", tx.balanceAfterTransaction)
            }
            if (tx.categoryId != null) {
                obj.put("categoryId", tx.categoryId)
            }
            obj.put("categoryName", tx.categoryName)
            if (tx.subcategoryId != null) {
                obj.put("subcategoryId", tx.subcategoryId)
            }
            if (tx.subcategoryName != null) {
                obj.put("subcategoryName", tx.subcategoryName)
            }
            obj.put("source", tx.source)
            obj.put("referenceNumber", tx.referenceNumber)
            obj.put("notes", tx.notes)
            obj.put("isManual", tx.isManual)
            obj.put("isCategorized", tx.isCategorized)
            obj.put("categorizationConfidence", tx.categorizationConfidence.toDouble())
            if (tx.transferId != null) {
                obj.put("transferId", tx.transferId)
            }
            if (tx.linkedLoanId != null) {
                obj.put("linkedLoanId", tx.linkedLoanId)
            }
            if (tx.advanceId != null) {
                obj.put("advanceId", tx.advanceId)
            }
            obj.put("createdAt", tx.createdAt)
            obj.put("updatedAt", tx.updatedAt)
            array.put(obj)
        }
        return array.toString()
    }

    fun deserializeTransactions(json: String): List<TransactionEntity> {
        if (json.isBlank()) return emptyList()
        val list = mutableListOf<TransactionEntity>()
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val tx = TransactionEntity(
                    id = obj.optLong("id", 0L),
                    syncId = obj.optString("syncId", java.util.UUID.randomUUID().toString()),
                    accountId = obj.optLong("accountId", 1L),
                    transactionDate = obj.optString("transactionDate", ""),
                    description = obj.optString("description", ""),
                    debitAmount = obj.optDouble("debitAmount", 0.0),
                    creditAmount = obj.optDouble("creditAmount", 0.0),
                    amount = obj.optDouble("amount", 0.0),
                    transactionType = try {
                        TransactionType.valueOf(obj.optString("transactionType", "EXPENSE"))
                    } catch (_: Exception) {
                        TransactionType.EXPENSE
                    },
                    balanceAfterTransaction = if (obj.has("balanceAfterTransaction") && !obj.isNull("balanceAfterTransaction")) obj.optDouble("balanceAfterTransaction") else null,
                    categoryId = if (obj.has("categoryId") && !obj.isNull("categoryId")) obj.optLong("categoryId") else null,
                    categoryName = obj.optString("categoryName", "Uncategorized"),
                    subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                    subcategoryName = if (obj.has("subcategoryName") && !obj.isNull("subcategoryName")) obj.optString("subcategoryName") else null,
                    source = obj.optString("source", "MANUAL"),
                    referenceNumber = obj.optString("referenceNumber", ""),
                    notes = obj.optString("notes", ""),
                    isManual = obj.optBoolean("isManual", true),
                    isCategorized = obj.optBoolean("isCategorized", false),
                    categorizationConfidence = obj.optDouble("categorizationConfidence", 0.0).toFloat(),
                    transferId = if (obj.has("transferId") && !obj.isNull("transferId")) obj.optString("transferId") else null,
                    linkedLoanId = if (obj.has("linkedLoanId") && !obj.isNull("linkedLoanId")) obj.optLong("linkedLoanId") else null,
                    advanceId = if (obj.has("advanceId") && !obj.isNull("advanceId")) obj.optString("advanceId") else null,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
                list.add(tx)
            }
        } catch (_: Exception) {}
        return list
    }

    fun serializeRule(rule: CategorizationRuleEntity): String {
        val obj = JSONObject()
        obj.put("id", rule.id)
        obj.put("keyword", rule.keyword)
        obj.put("categoryId", rule.categoryId)
        obj.put("categoryName", rule.categoryName)
        if (rule.subcategoryId != null) obj.put("subcategoryId", rule.subcategoryId)
        if (rule.subcategoryName != null) obj.put("subcategoryName", rule.subcategoryName)
        obj.put("transactionType", rule.transactionType.name)
        obj.put("priority", rule.priority)
        obj.put("matchType", rule.matchType.name)
        obj.put("isActive", rule.isActive)
        obj.put("createdAt", rule.createdAt)
        obj.put("updatedAt", rule.updatedAt)
        return obj.toString()
    }

    fun deserializeRule(json: String?): CategorizationRuleEntity? {
        if (json.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(json)
            CategorizationRuleEntity(
                id = obj.optLong("id", 0L),
                keyword = obj.optString("keyword", ""),
                categoryId = obj.optLong("categoryId", 1L),
                categoryName = obj.optString("categoryName", "Uncategorized"),
                subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                subcategoryName = if (obj.has("subcategoryName") && !obj.isNull("subcategoryName")) obj.optString("subcategoryName") else null,
                transactionType = try {
                    TransactionType.valueOf(obj.optString("transactionType", "EXPENSE"))
                } catch (_: Exception) {
                    TransactionType.EXPENSE
                },
                priority = obj.optInt("priority", 1),
                matchType = try {
                    MatchType.valueOf(obj.optString("matchType", "CONTAINS"))
                } catch (_: Exception) {
                    MatchType.CONTAINS
                },
                isActive = obj.optBoolean("isActive", true),
                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Before-state of categories, rules and budgets touched by a category/subcategory delete or move. */
    data class CategorySnapshot(
        val categories: List<CategoryEntity>,
        val rules: List<CategorizationRuleEntity>,
        val budgets: List<BudgetEntity>
    )

    fun serializeCategorySnapshot(snapshot: CategorySnapshot): String {
        val obj = JSONObject()
        val cats = JSONArray()
        snapshot.categories.forEach { c ->
            val o = JSONObject()
            o.put("id", c.id)
            o.put("name", c.name)
            o.put("type", c.type.name)
            o.put("iconName", c.iconName)
            o.put("colorHex", c.colorHex)
            o.put("isSystem", c.isSystem)
            if (c.parentCategoryId != null) o.put("parentCategoryId", c.parentCategoryId)
            o.put("createdAt", c.createdAt)
            o.put("updatedAt", c.updatedAt)
            cats.put(o)
        }
        val rules = JSONArray()
        snapshot.rules.forEach { rules.put(JSONObject(serializeRule(it))) }
        val budgets = JSONArray()
        snapshot.budgets.forEach { b ->
            val o = JSONObject()
            o.put("id", b.id)
            o.put("categoryId", b.categoryId)
            if (b.subcategoryId != null) o.put("subcategoryId", b.subcategoryId)
            o.put("monthYear", b.monthYear)
            o.put("budgetAmount", b.budgetAmount)
            o.put("alertThresholdPercent", b.alertThresholdPercent)
            o.put("isRolloverEnabled", b.isRolloverEnabled)
            o.put("createdAt", b.createdAt)
            o.put("updatedAt", b.updatedAt)
            budgets.put(o)
        }
        obj.put("categories", cats)
        obj.put("rules", rules)
        obj.put("budgets", budgets)
        return obj.toString()
    }

    fun deserializeCategorySnapshot(json: String?): CategorySnapshot? {
        if (json.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(json)
            val cats = mutableListOf<CategoryEntity>()
            val catArr = obj.optJSONArray("categories") ?: JSONArray()
            for (i in 0 until catArr.length()) {
                val o = catArr.getJSONObject(i)
                cats.add(
                    CategoryEntity(
                        id = o.optLong("id", 0L),
                        name = o.optString("name", ""),
                        type = try { CategoryType.valueOf(o.optString("type", "EXPENSE")) } catch (_: Exception) { CategoryType.EXPENSE },
                        iconName = o.optString("iconName", "category"),
                        colorHex = o.optString("colorHex", "#10B981"),
                        isSystem = o.optBoolean("isSystem", false),
                        parentCategoryId = if (o.has("parentCategoryId") && !o.isNull("parentCategoryId")) o.optLong("parentCategoryId") else null,
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
            val rules = mutableListOf<CategorizationRuleEntity>()
            val ruleArr = obj.optJSONArray("rules") ?: JSONArray()
            for (i in 0 until ruleArr.length()) {
                deserializeRule(ruleArr.getJSONObject(i).toString())?.let { rules.add(it) }
            }
            val budgets = mutableListOf<BudgetEntity>()
            val budArr = obj.optJSONArray("budgets") ?: JSONArray()
            for (i in 0 until budArr.length()) {
                val o = budArr.getJSONObject(i)
                budgets.add(
                    BudgetEntity(
                        id = o.optLong("id", 0L),
                        categoryId = o.optLong("categoryId", 0L),
                        subcategoryId = if (o.has("subcategoryId") && !o.isNull("subcategoryId")) o.optLong("subcategoryId") else null,
                        monthYear = o.optString("monthYear", "DEFAULT"),
                        budgetAmount = o.optDouble("budgetAmount", 0.0),
                        alertThresholdPercent = o.optInt("alertThresholdPercent", 80),
                        isRolloverEnabled = o.optBoolean("isRolloverEnabled", false),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
            CategorySnapshot(cats, rules, budgets)
        } catch (_: Exception) {
            null
        }
    }
}
