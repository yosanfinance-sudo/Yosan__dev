package com.example.features.ai.agent

/** Plain-language lines for the chat's step list ("Searching transactions: query "tea" -> 14 found"). */
object AgentTrace {

    private val LONG_DIGITS = Regex("""\d{6,}""")
    private val CONTROL_CHARS = Regex("""\p{Cntrl}""")

    private val TITLES = mapOf(
        "search_transactions" to "Searching transactions",
        "get_spending_summary" to "Adding up spending",
        "get_category_breakdown" to "Breaking spending down by category",
        "get_account_balances" to "Checking account balances",
        "get_budget_status" to "Checking budgets",
        "list_loans" to "Listing loans",
        "list_official_claims" to "Listing official claims",
        "list_pending_review" to "Listing items waiting for review",
        "list_categories_and_rules" to "Checking categories and rules",
        "recategorize_transactions" to "Preparing to recategorize transactions",
        "create_category_rule" to "Preparing a category rule",
        "add_transaction" to "Preparing a new transaction",
        "set_budget" to "Preparing a budget"
    )

    /** Short, masked text: long digit runs (account or phone numbers) keep only their last 4 digits. */
    fun clean(value: Any?, max: Int = 30): String {
        val text = CONTROL_CHARS.replace(value?.toString().orEmpty(), " ").trim()
        val masked = LONG_DIGITS.replace(text) { "••" + it.value.takeLast(4) }
        return if (masked.length > max) masked.take(max - 1) + "…" else masked
    }

    fun describeCall(name: String, args: Map<String, Any?>): String {
        val title = TITLES[name] ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() }
        val shown = args.entries
            .filter { it.value != null && it.value.toString().isNotBlank() }
            .take(4)
            .joinToString(", ") { (k, v) -> "${k.replace('_', ' ')} " + if (v is String) "\"${clean(v)}\"" else clean(v) }
        return if (shown.isEmpty()) title else "$title: $shown"
    }

    /** What a tool returned, without any of its untrusted text. */
    fun describeResult(result: Map<String, Any?>): Pair<String, Boolean> {
        val status = result["status"]?.toString()
        if (status == "error") return clean(result["message"] ?: "Failed", 100) to true
        val count = result["count"]
        if (count is Number) return "${count.toInt()} found" to false
        when (status) {
            "applied" -> return "Applied" to false
            "cancelled" -> return "Cancelled by you" to false
            "not_run" -> return "Skipped: one change at a time" to false
            "skipped" -> return "Skipped" to false
        }
        val list = result.values.firstOrNull { it is List<*> } as? List<*>
        if (list != null) return "${list.size} items" to false
        return "Done" to false
    }
}
