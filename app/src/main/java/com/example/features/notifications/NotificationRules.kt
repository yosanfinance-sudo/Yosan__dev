package com.example.features.notifications

import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType

/**
 * Minimal calendar date (minSdk 24 has no java.time without desugaring).
 * Epoch-day conversion follows Howard Hinnant's civil-from-days algorithm.
 */
data class Day(val year: Int, val month: Int, val day: Int) : Comparable<Day> {
    val epochDay: Long
        get() {
            val y = if (month <= 2) year - 1 else year
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val mp = (month + 9) % 12
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097L + doe - 719468L
        }

    val monthKey: String get() = "%04d-%02d".format(java.util.Locale.US, year, month)
    val iso: String get() = "%04d-%02d-%02d".format(java.util.Locale.US, year, month, day)

    fun plusDays(days: Long): Day = ofEpochDay(epochDay + days)
    fun minusMonths(n: Int): Day {
        val total = year * 12 + (month - 1) - n
        return Day(total / 12, total % 12 + 1, 1)
    }
    fun lengthOfMonth(): Int = when (month) {
        2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    /** 1 = Monday ... 7 = Sunday */
    val dayOfWeek: Int get() = (Math.floorMod(epochDay + 3, 7L) + 1).toInt()

    override fun compareTo(other: Day): Int = epochDay.compareTo(other.epochDay)

    companion object {
        fun ofEpochDay(epochDay: Long): Day {
            val z = epochDay + 719468
            val era = (if (z >= 0) z else z - 146096) / 146097
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
            return Day(y, m, d)
        }

        fun parse(value: String): Day? {
            val parts = value.take(10).split("-")
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            if (m !in 1..12 || d !in 1..31) return null
            return Day(y, m, d)
        }

        fun today(): Day {
            val c = java.util.Calendar.getInstance()
            return Day(c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
        }
    }
}

private fun daysBetween(a: Day, b: Day): Long = b.epochDay - a.epochDay

/** Pure decision logic for notifications (no Android types), so it can be unit tested. */
object NotificationRules {

    private val NON_WORD = Regex("[^a-z ]")
    private val SPACES = Regex("\\s+")

    /** Spend value of a personal expense row, as FinancialCalculationService counts it. */
    fun expenseAmount(tx: TransactionEntity): Double = if (tx.debitAmount > 0) tx.debitAmount else tx.amount

    /** Personal expenses only: company (official) expenses, lending, transfers etc. are excluded. */
    fun isPersonalExpense(tx: TransactionEntity): Boolean =
        tx.transactionType == TransactionType.EXPENSE &&
            !com.example.features.transactions.coordinator.OfficialKeywordTagger.isOfficialCategoryName(tx.categoryName)

    /**
     * Which threshold to announce now. [percent] is the current use of a budget; [thresholds] are
     * ascending (e.g. 80, 100); [alreadySent] are thresholds announced earlier this month.
     * Returns the highest newly crossed threshold (one notification even if it jumped 70% -> 120%)
     * and every crossed threshold to mark as sent, or null if nothing new.
     */
    fun budgetThresholdToAnnounce(percent: Double, thresholds: List<Int>, alreadySent: Set<Int>): Pair<Int, Set<Int>>? {
        val crossed = thresholds.filter { percent >= it - 1e-9 }.toSet()
        val fresh = crossed - alreadySent
        if (fresh.isEmpty()) return null
        return fresh.max() to crossed
    }

    /** New personal expenses at or above [limit], dated within the last few days (not old imports). */
    fun bigSpends(newTransactions: List<TransactionEntity>, limit: Double, today: Day, maxAgeDays: Long = 3): List<TransactionEntity> {
        if (limit <= 0.0) return emptyList()
        return newTransactions.filter { tx ->
            isPersonalExpense(tx) && expenseAmount(tx) >= limit - 1e-9 && isRecent(tx.transactionDate, today, maxAgeDays)
        }
    }

    fun isRecent(date: String, today: Day, maxAgeDays: Long): Boolean {
        val d = parseDate(date) ?: return false
        val age = daysBetween(d, today)
        return age in 0..maxAgeDays
    }

    enum class DueKind { TOMORROW, TODAY }

    /** Loans to remind about: unsettled with a due date of today or tomorrow. */
    fun loansDue(loans: List<LoanEntity>, today: Day): List<Pair<LoanEntity, DueKind>> = loans.mapNotNull { loan ->
        if (loan.status == LoanStatus.PAID || loan.status == LoanStatus.CANCELLED || loan.remainingAmount <= 0.009) return@mapNotNull null
        val due = loan.expectedRepaymentDate?.let { parseDate(it) } ?: return@mapNotNull null
        when (daysBetween(today, due)) {
            0L -> loan to DueKind.TODAY
            1L -> loan to DueKind.TOMORROW
            else -> null
        }
    }

    data class SpendSummary(val total: Double, val count: Int, val topCategory: String?, val topAmount: Double)

    /** Personal spend between [from] and [to] inclusive, or null if nothing was spent. */
    fun spendSummary(transactions: List<TransactionEntity>, from: Day, to: Day): SpendSummary? {
        val rows = transactions.filter { tx ->
            if (!isPersonalExpense(tx)) return@filter false
            val d = parseDate(tx.transactionDate) ?: return@filter false
            d >= from && d <= to
        }
        val total = rows.sumOf { expenseAmount(it) }
        if (rows.isEmpty() || total <= 0.0) return null
        val byCategory = rows.groupBy { it.categoryName.ifBlank { "Uncategorized" } }
            .mapValues { (_, list) -> list.sumOf { expenseAmount(it) } }
        val top = byCategory.maxByOrNull { it.value }
        return SpendSummary(total, rows.size, top?.key, top?.value ?: 0.0)
    }

    data class RecurringBill(val key: String, val description: String, val categoryName: String, val typicalAmount: Double, val expectedDate: Day)

    /**
     * Simple recurring bill detection: the same payee (description without digits) appears in each
     * of the last [months] months with amounts within 20% of each other. The expected date this
     * month is the usual day of month. Bills already paid this month are skipped.
     */
    fun detectRecurringBills(transactions: List<TransactionEntity>, today: Day, months: Int = 3): List<RecurringBill> {
        val currentKey = today.monthKey
        val previous = (1..months).map { today.minusMonths(it).monthKey }
        val expenses = transactions.filter { isPersonalExpense(it) && expenseAmount(it) > 0.0 }
        val groups = expenses.groupBy { billKey(it) }.filterKeys { it.isNotBlank() }
        return groups.mapNotNull { (key, rows) ->
            val byMonth = rows.groupBy { tx -> tx.transactionDate.take(7) }
            if (previous.any { byMonth[it].isNullOrEmpty() }) return@mapNotNull null
            if (!byMonth[currentKey].isNullOrEmpty()) return@mapNotNull null
            val samples = previous.map { ym -> byMonth.getValue(ym).maxBy { expenseAmount(it) } }
            val amounts = samples.map { expenseAmount(it) }
            if (amounts.max() > amounts.min() * 1.2) return@mapNotNull null
            val days = samples.mapNotNull { parseDate(it.transactionDate)?.day }.sorted()
            val usualDay = days[days.size / 2].coerceAtMost(today.lengthOfMonth())
            val latest = samples.first()
            RecurringBill(
                key = key,
                description = latest.description.trim(),
                categoryName = latest.categoryName,
                typicalAmount = amounts.sorted()[amounts.size / 2],
                expectedDate = Day(today.year, today.month, usualDay)
            )
        }
    }

    /** Bills whose usual date is exactly [daysBefore] days away. */
    fun billsToRemind(bills: List<RecurringBill>, today: Day, daysBefore: Long = 2): List<RecurringBill> =
        bills.filter { daysBetween(today, it.expectedDate) == daysBefore }

    fun billKey(tx: TransactionEntity): String {
        val text = tx.description.lowercase().replace(NON_WORD, " ").replace(SPACES, " ").trim()
        return text.ifBlank { tx.categoryName.lowercase().trim() }
    }

    /** True when no backup in [days] days (or never) and we haven't reminded in [days] days. */
    fun backupReminderDue(lastBackupMillis: Long, lastReminderMillis: Long, nowMillis: Long, days: Int = 7): Boolean {
        val window = days * 24L * 60 * 60 * 1000
        return nowMillis - lastBackupMillis >= window && nowMillis - lastReminderMillis >= window
    }

    /** Uncategorised + pending review reminder, at most once a day. */
    fun needsSortingReminder(uncategorised: Int, pendingReview: Int, threshold: Int = 5): Boolean =
        uncategorised + pendingReview >= threshold

    fun parseDate(value: String): Day? = Day.parse(value)
}
