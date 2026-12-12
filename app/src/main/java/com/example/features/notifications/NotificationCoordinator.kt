package com.example.features.notifications

import android.content.Context
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.entity.TransactionType
import com.example.features.messages.MessageIngestionManager
import com.example.features.reports.FinancialCalculationService
import com.example.utils.AppPreferences
import com.example.utils.CurrencyFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Decides and sends spending, reminder and summary notifications. Decisions live in
 * [NotificationRules]; this class reads Room for an explicit user and remembers what was sent.
 */
object NotificationCoordinator {
    private const val TAG = "NotificationCoordinator"
    private const val KEY_LAST_TX_ID = "last_tx_id"
    private const val KEY_LAST_BACKUP_REMINDER = "last_backup_reminder"
    private val mutex = Mutex()

    /** The signed-in user for background work, or null when logged out. */
    fun backgroundUserKey(context: Context): String? =
        MessageIngestionManager.resolveUserKey(context, AppPreferences(context))

    /**
     * Real-time check after transactions change: big single expenses and budget thresholds.
     * Only rows newer than the last check are considered, so it is safe to call often.
     */
    suspend fun checkNewSpending(
        context: Context,
        db: AppDatabase,
        userKey: String,
        today: Day = Day.today(),
        preloaded: List<com.example.data.local.entity.TransactionEntity>? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val prefs = NotificationPrefs(context)
                // Reuse the list the UI already holds instead of reading the whole table again
                val all = preloaded ?: db.transactionDao().getAllTransactionsList()
                val maxId = all.maxOfOrNull { it.id } ?: 0L
                val lastSeen = prefs.getLong(userKey, KEY_LAST_TX_ID, -1L)
                prefs.putLong(userKey, KEY_LAST_TX_ID, maxId)
                // First run for this user: remember where we are, don't alert on old history
                if (lastSeen < 0L) return@withLock
                val fresh = all.filter { it.id > lastSeen }
                if (fresh.isEmpty()) return@withLock

                if (prefs.isEnabled(NotificationType.BIG_SPEND)) {
                    val big = NotificationRules.bigSpends(fresh, prefs.bigSpendLimit, today)
                    big.take(3).forEach { tx ->
                        val amount = CurrencyFormatter.formatInr(NotificationRules.expenseAmount(tx), includeDecimals = false)
                        val details = listOf(tx.description.trim(), tx.categoryName).filter { it.isNotBlank() }.joinToString(" • ")
                        YosanNotifier.post(
                            context, NotificationType.BIG_SPEND,
                            YosanNotifier.idFor(NotificationType.BIG_SPEND, "${userKey}_${tx.id}"),
                            "Big expense: $amount",
                            details.ifBlank { "Recorded on ${tx.transactionDate}" },
                            NotificationTarget.forTransaction(tx.id)
                        )
                    }
                }

                val month = today.monthKey
                val touchesThisMonth = fresh.any { NotificationRules.isPersonalExpense(it) && it.transactionDate.startsWith(month) }
                if (touchesThisMonth && prefs.isEnabled(NotificationType.BUDGET)) {
                    checkBudgets(context, db, userKey, month, all, prefs)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Spending check failed: ${e.message}")
            }
        }
    }

    private suspend fun checkBudgets(
        context: Context,
        db: AppDatabase,
        userKey: String,
        month: String,
        transactions: List<com.example.data.local.entity.TransactionEntity>,
        prefs: NotificationPrefs
    ) {
        val budgets = db.budgetDao().getBudgetsForMonthList(month) + db.budgetDao().getRecurringBudgetsList()
        if (budgets.isEmpty()) return
        val categories = db.categoryDao().getAllCategoriesList()
        val overview = FinancialCalculationService.computeMonthlyBudgetOverview(month, budgets, transactions, categories)
        val monthLabel = monthName(month)

        overview.categoryBreakdowns.forEach { b ->
            if (b.budgetedAmount <= 0.0) return@forEach
            val label = b.subcategoryName?.let { "${b.categoryName} › $it" } ?: b.categoryName
            val budgetKey = "budget_${month}_${b.categoryId}_${b.subcategoryId ?: 0}"
            val thresholds = listOf(b.alertThresholdPercent.coerceIn(1, 99), 100)
            announceBudget(context, prefs, userKey, budgetKey, label, b.actualSpent, b.budgetedAmount, b.percentageUsed.toDouble(), thresholds, monthLabel)
        }
        if (overview.totalBudget > 0.0) {
            announceBudget(
                context, prefs, userKey, "budget_${month}_overall", "Monthly",
                overview.totalSpent, overview.totalBudget, overview.overallPercentage.toDouble(), listOf(80, 100), monthLabel
            )
        }
    }

    private fun announceBudget(
        context: Context,
        prefs: NotificationPrefs,
        userKey: String,
        budgetKey: String,
        label: String,
        spent: Double,
        budget: Double,
        percent: Double,
        thresholds: List<Int>,
        monthLabel: String
    ) {
        val sent = thresholds.filter { prefs.wasMarked(userKey, "${budgetKey}_$it") }.toSet()
        val (threshold, toMark) = NotificationRules.budgetThresholdToAnnounce(percent, thresholds, sent) ?: return
        val spentText = CurrencyFormatter.formatInr(spent, includeDecimals = false)
        val budgetText = CurrencyFormatter.formatInr(budget, includeDecimals = false)
        val (title, text) = if (threshold >= 100) {
            val over = CurrencyFormatter.formatInr((spent - budget).coerceAtLeast(0.0), includeDecimals = false)
            "$label budget used up" to "$spentText of $budgetText spent in $monthLabel" + (if (spent > budget) ", $over over." else ".")
        } else {
            val left = CurrencyFormatter.formatInr((budget - spent).coerceAtLeast(0.0), includeDecimals = false)
            "$label budget at ${percent.toInt()}%" to "$spentText of $budgetText spent. $left left for $monthLabel."
        }
        val shown = YosanNotifier.post(
            context, NotificationType.BUDGET,
            YosanNotifier.idFor(NotificationType.BUDGET, "${userKey}_$budgetKey"),
            title, text, NotificationTarget.BUDGET
        )
        // Mark only when shown, so a blocked notification is retried after permission is granted
        if (shown) toMark.forEach { prefs.markOnce(userKey, "${budgetKey}_$it") }
    }

    /** Hourly background work: reminders and summaries at sensible hours, plus a spending backstop. */
    suspend fun runScheduledChecks(context: Context, now: Calendar = Calendar.getInstance()) = withContext(Dispatchers.IO) {
        val userKey = backgroundUserKey(context) ?: return@withContext
        if (!YosanNotifier.canPost(context)) return@withContext
        val db = AppDatabase.getDatabaseForUser(context, userKey)
        val today = Day(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
        val hour = now.get(Calendar.HOUR_OF_DAY)
        val prefs = NotificationPrefs(context)

        checkNewSpending(context, db, userKey, today)
        if (hour < 9 || hour >= 23) return@withContext // quiet hours

        try {
            val transactions = db.transactionDao().getAllTransactionsList()

            if (prefs.isEnabled(NotificationType.LEND_DUE)) {
                NotificationRules.loansDue(db.loanDao().getAllLoansList(), today).forEach { (loan, kind) ->
                    val key = "loan_${loan.id}_${loan.expectedRepaymentDate}_$kind"
                    if (prefs.wasMarked(userKey, key)) return@forEach
                    val amount = CurrencyFormatter.formatInr(loan.remainingAmount, includeDecimals = false)
                    val title = if (kind == NotificationRules.DueKind.TODAY) "${loan.personName} owes you $amount today" else "${loan.personName} owes you $amount tomorrow"
                    val shown = YosanNotifier.post(
                        context, NotificationType.LEND_DUE, YosanNotifier.idFor(NotificationType.LEND_DUE, "${userKey}_$key"),
                        title, "Due ${loan.expectedRepaymentDate}. Tap to record a repayment.", NotificationTarget.LENDING
                    )
                    if (shown) prefs.markOnce(userKey, key)
                }
            }

            if (prefs.isEnabled(NotificationType.BILLS)) {
                val bills = NotificationRules.billsToRemind(NotificationRules.detectRecurringBills(transactions, today), today)
                bills.take(3).forEach { bill ->
                    val key = "bill_${bill.key}_${today.monthKey}"
                    if (prefs.wasMarked(userKey, key)) return@forEach
                    val amount = CurrencyFormatter.formatInr(bill.typicalAmount, includeDecimals = false)
                    val shown = YosanNotifier.post(
                        context, NotificationType.BILLS, YosanNotifier.idFor(NotificationType.BILLS, "${userKey}_$key"),
                        "${bill.description.take(40)} due in 2 days",
                        "Usually about $amount around ${bill.expectedDate.iso}.", NotificationTarget.TRANSACTIONS
                    )
                    if (shown) prefs.markOnce(userKey, key)
                }
            }

            if (prefs.isEnabled(NotificationType.UNCATEGORISED) && hour >= 10) {
                val key = "sort_${today.iso}"
                if (!prefs.wasMarked(userKey, key)) {
                    val uncategorised = transactions.count {
                        (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.INCOME) &&
                            (it.categoryName.isBlank() || it.categoryName.equals("Uncategorized", ignoreCase = true))
                    }
                    val pending = db.pendingTransactionDao().getPendingTransactionsList().size
                    if (NotificationRules.needsSortingReminder(uncategorised, pending)) {
                        val parts = listOfNotNull(
                            if (pending > 0) "$pending detected to review" else null,
                            if (uncategorised > 0) "$uncategorised without a category" else null
                        )
                        val shown = YosanNotifier.post(
                            context, NotificationType.UNCATEGORISED, YosanNotifier.idFor(NotificationType.UNCATEGORISED, userKey),
                            "${uncategorised + pending} entries need a look", parts.joinToString(", ") + ".",
                            // Detected entries wait in the review sheet; otherwise the list shows the uncategorised ones
                            if (pending > 0) NotificationTarget.PENDING_REVIEW else NotificationTarget.TRANSACTIONS
                        )
                        if (shown) prefs.markOnce(userKey, key)
                    }
                }
            }

            if (prefs.isEnabled(NotificationType.BACKUP) && hour >= 11) {
                val lastBackup = db.syncDao().getMetadataValue("last_backup_timestamp")?.toLongOrNull() ?: 0L
                val lastReminder = prefs.getLong(userKey, KEY_LAST_BACKUP_REMINDER, 0L)
                val nowMs = now.timeInMillis
                // Don't nag a brand-new install with no data
                if (transactions.isNotEmpty() && NotificationRules.backupReminderDue(lastBackup, lastReminder, nowMs)) {
                    val text = if (lastBackup == 0L) "Your data is only on this phone. Back up to Google Drive from Settings." else "No backup in over a week. Back up to Google Drive from Settings."
                    val shown = YosanNotifier.post(
                        context, NotificationType.BACKUP, YosanNotifier.idFor(NotificationType.BACKUP, userKey),
                        "Time to back up", text, NotificationTarget.BACKUP
                    )
                    if (shown) prefs.putLong(userKey, KEY_LAST_BACKUP_REMINDER, nowMs)
                }
            }

            val isSunday = today.dayOfWeek == 7
            if (prefs.isEnabled(NotificationType.WEEKLY_SUMMARY) && isSunday && hour >= 20) {
                val key = "weekly_${today.iso}"
                if (!prefs.wasMarked(userKey, key)) {
                    val summary = NotificationRules.spendSummary(transactions, today.plusDays(-6), today)
                    if (summary == null) {
                        prefs.markOnce(userKey, key)
                    } else {
                        val shown = YosanNotifier.post(
                            context, NotificationType.WEEKLY_SUMMARY, YosanNotifier.idFor(NotificationType.WEEKLY_SUMMARY, userKey),
                            "You spent ${CurrencyFormatter.formatInr(summary.total, includeDecimals = false)} this week",
                            summaryText(summary), NotificationTarget.REPORTS
                        )
                        if (shown) prefs.markOnce(userKey, key)
                    }
                }
            }

            // On Sunday the weekly summary replaces the daily one when both are on
            val weeklyCovers = isSunday && prefs.isEnabled(NotificationType.WEEKLY_SUMMARY)
            if (prefs.isEnabled(NotificationType.DAILY_SUMMARY) && !weeklyCovers && hour >= 21) {
                val key = "daily_${today.iso}"
                if (!prefs.wasMarked(userKey, key)) {
                    val summary = NotificationRules.spendSummary(transactions, today, today)
                    if (summary == null) {
                        prefs.markOnce(userKey, key)
                    } else {
                        val shown = YosanNotifier.post(
                            context, NotificationType.DAILY_SUMMARY, YosanNotifier.idFor(NotificationType.DAILY_SUMMARY, userKey),
                            "You spent ${CurrencyFormatter.formatInr(summary.total, includeDecimals = false)} today",
                            summaryText(summary), NotificationTarget.DASHBOARD
                        )
                        if (shown) prefs.markOnce(userKey, key)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Scheduled checks failed: ${e.message}")
        }
    }

    private fun summaryText(summary: NotificationRules.SpendSummary): String {
        val entries = if (summary.count == 1) "1 expense" else "${summary.count} expenses"
        val top = summary.topCategory?.let { " Most on $it (${CurrencyFormatter.formatInr(summary.topAmount, includeDecimals = false)})." } ?: ""
        return "$entries.$top"
    }

    private fun monthName(monthKey: String): String {
        val names = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        return monthKey.substringAfter("-").toIntOrNull()?.let { names.getOrNull(it - 1) } ?: monthKey
    }
}
