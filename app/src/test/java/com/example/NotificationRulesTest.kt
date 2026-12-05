package com.example

import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.notifications.Day
import com.example.features.notifications.NotificationRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRulesTest {

    private val today = Day(2026, 12, 5)

    private fun expense(id: Long, date: String, amount: Double, desc: String = "Item", cat: String = "Food & Dining", type: TransactionType = TransactionType.EXPENSE) =
        TransactionEntity(id = id, transactionDate = date, description = desc, amount = amount, debitAmount = amount, transactionType = type, categoryName = cat)

    @Test
    fun dayArithmetic() {
        assertEquals("2026-12-04", today.plusDays(-1).iso)
        assertEquals("2027-01-01", Day(2026, 12, 31).plusDays(1).iso)
        assertEquals("2024-02-29", Day(2024, 3, 1).plusDays(-1).iso)
        assertEquals(6, today.dayOfWeek) // 5 Dec 2026 is a Saturday
        assertEquals("2026-09", today.minusMonths(3).monthKey)
        assertEquals("2025-12", Day(2026, 1, 10).minusMonths(1).monthKey)
        assertEquals(Day(2026, 12, 5), Day.parse("2026-12-05"))
    }

    @Test
    fun budgetAnnouncesEachThresholdOnce() {
        val t = listOf(80, 100)
        assertNull(NotificationRules.budgetThresholdToAnnounce(79.9, t, emptySet()))
        assertEquals(80 to setOf(80), NotificationRules.budgetThresholdToAnnounce(80.0, t, emptySet()))
        assertNull(NotificationRules.budgetThresholdToAnnounce(95.0, t, setOf(80)))
        assertEquals(100 to setOf(80, 100), NotificationRules.budgetThresholdToAnnounce(100.0, t, setOf(80)))
        assertNull(NotificationRules.budgetThresholdToAnnounce(140.0, t, setOf(80, 100)))
    }

    @Test
    fun budgetJumpStraightPastHundredSendsOneAlert() {
        assertEquals(100 to setOf(80, 100), NotificationRules.budgetThresholdToAnnounce(130.0, listOf(80, 100), emptySet()))
    }

    @Test
    fun bigSpendOnlyRecentPersonalExpensesAtOrAboveLimit() {
        val rows = listOf(
            expense(1, "2026-12-05", 2500.0),
            expense(2, "2026-12-05", 1999.0),
            expense(3, "2026-12-05", 2000.0),
            expense(4, "2026-10-01", 9000.0), // old import
            expense(5, "2026-12-05", 5000.0, type = TransactionType.LENDING),
            expense(6, "2026-12-05", 5000.0, cat = "Official Expense"),
            expense(7, "2026-12-05", 9000.0, type = TransactionType.INCOME)
        )
        assertEquals(listOf(1L, 3L), NotificationRules.bigSpends(rows, 2000.0, today).map { it.id })
    }

    @Test
    fun loansDueTodayAndTomorrowOnly() {
        val loans = listOf(
            LoanEntity(id = 1, personName = "Arun", amount = 500.0, lentDate = "2026-11-01", expectedRepaymentDate = "2026-12-05"),
            LoanEntity(id = 2, personName = "Priya", amount = 500.0, lentDate = "2026-11-01", expectedRepaymentDate = "2026-12-06"),
            LoanEntity(id = 3, personName = "Ravi", amount = 500.0, lentDate = "2026-11-01", expectedRepaymentDate = "2026-12-08"),
            LoanEntity(id = 4, personName = "Paid", amount = 500.0, lentDate = "2026-11-01", expectedRepaymentDate = "2026-12-05", status = LoanStatus.PAID, remainingAmount = 0.0),
            LoanEntity(id = 5, personName = "NoDate", amount = 500.0, lentDate = "2026-11-01")
        )
        val due = NotificationRules.loansDue(loans, today)
        assertEquals(listOf(1L to NotificationRules.DueKind.TODAY, 2L to NotificationRules.DueKind.TOMORROW), due.map { it.first.id to it.second })
    }

    @Test
    fun spendSummaryTotalsAndTopCategory() {
        val rows = listOf(
            expense(1, "2026-12-05", 100.0, cat = "Food & Dining"),
            expense(2, "2026-12-05", 300.0, cat = "Transportation"),
            expense(3, "2026-12-05", 50.0, cat = "Food & Dining"),
            expense(4, "2026-12-04", 999.0),
            expense(5, "2026-12-05", 700.0, type = TransactionType.TRANSFER)
        )
        val s = NotificationRules.spendSummary(rows, today, today)!!
        assertEquals(450.0, s.total, 0.001)
        assertEquals(3, s.count)
        assertEquals("Transportation", s.topCategory)
        val week = NotificationRules.spendSummary(rows, today.plusDays(-6), today)!!
        assertEquals(1449.0, week.total, 0.001)
        assertNull(NotificationRules.spendSummary(rows, Day(2026, 11, 1), Day(2026, 11, 30)))
    }

    @Test
    fun recurringBillDetectedAndRemindedTwoDaysBefore() {
        val rows = listOf(
            expense(1, "2026-09-07", 15000.0, desc = "Rent to owner 123", cat = "Bills & Utilities"),
            expense(2, "2026-10-07", 15000.0, desc = "Rent to owner 456", cat = "Bills & Utilities"),
            expense(3, "2026-11-08", 15500.0, desc = "Rent to owner", cat = "Bills & Utilities"),
            // Irregular amounts: not a bill
            expense(4, "2026-09-03", 200.0, desc = "Swiggy"),
            expense(5, "2026-10-03", 900.0, desc = "Swiggy"),
            expense(6, "2026-11-03", 450.0, desc = "Swiggy"),
            // Missing a month: not a bill
            expense(7, "2026-09-07", 499.0, desc = "Netflix"),
            expense(8, "2026-11-07", 499.0, desc = "Netflix")
        )
        val bills = NotificationRules.detectRecurringBills(rows, today)
        assertEquals(1, bills.size)
        assertEquals("2026-12-07", bills[0].expectedDate.iso)
        assertEquals(1, NotificationRules.billsToRemind(bills, today).size)
        assertTrue(NotificationRules.billsToRemind(bills, today.plusDays(1)).isEmpty())
    }

    @Test
    fun billAlreadyPaidThisMonthIsSkipped() {
        val rows = listOf(
            expense(1, "2026-09-07", 499.0, desc = "Netflix"),
            expense(2, "2026-10-07", 499.0, desc = "Netflix"),
            expense(3, "2026-11-07", 499.0, desc = "Netflix"),
            expense(4, "2026-12-01", 499.0, desc = "Netflix")
        )
        assertTrue(NotificationRules.detectRecurringBills(rows, today).isEmpty())
    }

    @Test
    fun backupReminderWeekly() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        assertTrue(NotificationRules.backupReminderDue(0L, 0L, now))
        assertFalse(NotificationRules.backupReminderDue(now - 3 * day, 0L, now))
        assertFalse(NotificationRules.backupReminderDue(now - 10 * day, now - 2 * day, now))
        assertTrue(NotificationRules.backupReminderDue(now - 10 * day, now - 8 * day, now))
    }

    @Test
    fun sortingReminderThreshold() {
        assertFalse(NotificationRules.needsSortingReminder(2, 2))
        assertTrue(NotificationRules.needsSortingReminder(3, 2))
    }
}
