package com.example.features.dashboard

import com.example.ui.theme.AppShapes

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.ui.components.CategoryChip
import com.example.ui.components.PrivacyAmountText
import com.example.ui.theme.ExpenseRed
import com.example.ui.theme.IncomeGreen
import com.example.utils.CurrencyFormatter
import com.example.utils.DateUtils
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DailySpendingCalendarSheet(
    transactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onTransactionClick: (TransactionEntity) -> Unit,
    onAddForDate: (String) -> Unit,
    isRevealed: Boolean = false,
    isPrivacyEnabled: Boolean = true,
    onToggleReveal: (() -> Unit)? = null
) {
    val todayIso = remember { DateUtils.getCurrentDate() }
    var selectedDateIso by remember { mutableStateOf(todayIso) }

    // Calendar state for month navigation
    val currentCal = remember { Calendar.getInstance() }
    var displayYear by remember { mutableStateOf(currentCal.get(Calendar.YEAR)) }
    var displayMonth by remember { mutableStateOf(currentCal.get(Calendar.MONTH)) } // 0-based

    val monthName = remember(displayYear, displayMonth) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayYear)
            set(Calendar.MONTH, displayMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(cal.time)
    }

    // Pre-aggregate spending and income per day for fast lookup
    val dailySpendMap = remember(transactions, displayYear, displayMonth) {
        val monthPrefix = String.format(Locale.ENGLISH, "%04d-%02d", displayYear, displayMonth + 1)
        val map = mutableMapOf<String, Pair<Double, Double>>() // date -> (spent, income)
        transactions.forEach { tx ->
            if (tx.transactionDate.startsWith(monthPrefix)) {
                val current = map.getOrDefault(tx.transactionDate, Pair(0.0, 0.0))
                val isIncome = tx.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND)
                val isTransfer = tx.transactionType == TransactionType.TRANSFER
                val spentDelta = if (!isIncome && !isTransfer) {
                    if (tx.debitAmount > 0.0) tx.debitAmount else tx.amount
                } else 0.0
                val incomeDelta = if (isIncome) {
                    if (tx.creditAmount > 0.0) tx.creditAmount else tx.amount
                } else 0.0
                map[tx.transactionDate] = Pair(current.first + spentDelta, current.second + incomeDelta)
            }
        }
        map
    }

    // Transactions on the selected day
    val selectedDayTxs = remember(selectedDateIso, transactions) {
        transactions.filter { it.transactionDate == selectedDateIso }
    }

    val selectedDaySpent = remember(selectedDayTxs) {
        selectedDayTxs.filter {
            it.transactionType !in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.TRANSFER)
        }.sumOf { if (it.debitAmount > 0.0) it.debitAmount else it.amount }
    }

    val selectedDayIncome = remember(selectedDayTxs) {
        selectedDayTxs.filter {
            it.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND)
        }.sumOf { if (it.creditAmount > 0.0) it.creditAmount else it.amount }
    }

    // Days calculation for the calendar grid
    val daysInMonth = remember(displayYear, displayMonth) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayYear)
            set(Calendar.MONTH, displayMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    val firstDayOfWeekOffset = remember(displayYear, displayMonth) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayYear)
            set(Calendar.MONTH, displayMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        cal.get(Calendar.DAY_OF_WEEK) - 1 // 0 for Sunday
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            // Header: Month Navigation & Today Shortcut
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CalendarMonth,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = monthName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            val now = Calendar.getInstance()
                            displayYear = now.get(Calendar.YEAR)
                            displayMonth = now.get(Calendar.MONTH)
                            selectedDateIso = todayIso
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Today", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    IconButton(
                        onClick = {
                            if (displayMonth == 0) {
                                displayMonth = 11
                                displayYear -= 1
                            } else {
                                displayMonth -= 1
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous Month", modifier = Modifier.size(18.dp))
                    }

                    IconButton(
                        onClick = {
                            if (displayMonth == 11) {
                                displayMonth = 0
                                displayYear += 1
                            } else {
                                displayMonth += 1
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next Month", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Day of Week Header (S, M, T, W, T, F, S)
            val dayHeaders = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                dayHeaders.forEach { header ->
                    Text(
                        text = header,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Calendar Month Grid - Fixed to 6 rows so all months have the exact same size
            val totalWeeks = 6

            Column(modifier = Modifier.fillMaxWidth()) {
                for (week in 0 until totalWeeks) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceAround
                    ) {
                        for (dayOfWeek in 0..6) {
                            val cellIndex = week * 7 + dayOfWeek
                            val dayNumber = cellIndex - firstDayOfWeekOffset + 1

                            if (dayNumber in 1..daysInMonth) {
                                val cellDateIso = String.format(Locale.ENGLISH, "%04d-%02d-%02d", displayYear, displayMonth + 1, dayNumber)
                                val isSelected = cellDateIso == selectedDateIso
                                val isToday = cellDateIso == todayIso
                                val dayData = dailySpendMap[cellDateIso]
                                val daySpent = dayData?.first ?: 0.0
                                val dayIncome = dayData?.second ?: 0.0

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp)
                                        .clip(AppShapes.Card)
                                        .background(
                                            when {
                                                isSelected -> MaterialTheme.colorScheme.primary
                                                isToday -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .clickable { selectedDateIso = cellDateIso },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = dayNumber.toString(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                            color = when {
                                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                                isToday -> MaterialTheme.colorScheme.primary
                                                else -> MaterialTheme.colorScheme.onSurface
                                            }
                                        )

                                        // Spending Indicator Dot
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.height(6.dp)
                                        ) {
                                            if (daySpent > 0.0) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else ExpenseRed)
                                                )
                                            }
                                            if (dayIncome > 0.0) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else IncomeGreen)
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Spacer(modifier = Modifier.height(12.dp))

            // Selected Day Agenda Detail
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (selectedDateIso == todayIso) "Today, ${DateUtils.formatForDisplay(selectedDateIso)}" else DateUtils.formatForDisplay(selectedDateIso),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${selectedDayTxs.size} transactions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (selectedDaySpent > 0.0) {
                        Surface(
                            color = ExpenseRed.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Spent: ", style = MaterialTheme.typography.labelSmall, color = ExpenseRed)
                                PrivacyAmountText(
                                    amount = selectedDaySpent,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = ExpenseRed,
                                    isRevealed = isRevealed,
                                    isPrivacyEnabled = isPrivacyEnabled,
                                    onTap = { onToggleReveal?.invoke() }
                                )
                            }
                        }
                    }

                    if (selectedDayIncome > 0.0) {
                        Surface(
                            color = IncomeGreen.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Income: ", style = MaterialTheme.typography.labelSmall, color = IncomeGreen)
                                PrivacyAmountText(
                                    amount = selectedDayIncome,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = IncomeGreen,
                                    isRevealed = isRevealed,
                                    isPrivacyEnabled = isPrivacyEnabled,
                                    onTap = { onToggleReveal?.invoke() }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Day's Transactions List
            if (selectedDayTxs.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    shape = AppShapes.Card,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.EventAvailable,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "No spending or transactions on this date",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        TextButton(onClick = { onAddForDate(selectedDateIso) }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Log Spend on ${DateUtils.formatShortDisplay(selectedDateIso)}")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(selectedDayTxs, key = { it.id }, contentType = { "day_tx_item" }) { tx ->
                        val isIncome = tx.transactionType in listOf(TransactionType.INCOME, TransactionType.REFUND)
                        val isTransfer = tx.transactionType == TransactionType.TRANSFER
                        val amountColor = when {
                            isIncome -> IncomeGreen
                            isTransfer -> MaterialTheme.colorScheme.primary
                            else -> ExpenseRed
                        }

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AppShapes.Card)
                                .clickable { onTransactionClick(tx) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CategoryChip(categoryName = if (!tx.subcategoryName.isNullOrBlank()) "${tx.categoryName} • ${tx.subcategoryName}" else tx.categoryName)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = tx.description.ifBlank { "Transaction" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                PrivacyAmountText(
                                    amount = tx.amount,
                                    prefix = if (isIncome) "+" else if (isTransfer) "" else "-",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = amountColor,
                                    isRevealed = isRevealed,
                                    isPrivacyEnabled = isPrivacyEnabled,
                                    onTap = { onToggleReveal?.invoke() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
