package com.example.features.dashboard

import com.example.utils.CurrencyFormatter
import com.example.utils.adaptiveScrollRate

import com.example.features.walkthrough.SpotlightTourManager
import com.example.features.walkthrough.SpotlightStep
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextOverflow
import com.example.data.local.entity.AccountType
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.FinancialCalculationService
import com.example.features.reports.FinancialInsight
import com.example.features.reports.InsightType
import com.example.features.updater.UpdateManager
import com.example.features.updater.UpdateUiState
import com.example.features.updater.UpdateDialog
import com.example.ui.components.MarkdownContent
import kotlinx.coroutines.launch
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.features.transactions.FinanceViewModel
import com.example.utils.HapticHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: FinanceViewModel,
    onNavigateToTransactions: () -> Unit,
    onNavigateToImport: () -> Unit,
    onOpenAddSheet: () -> Unit,
    onTransactionClick: (TransactionEntity) -> Unit,
    onNavigateToCompanyExpenses: () -> Unit,
    onNavigateToLending: () -> Unit = {},
    onNavigateToBorrowing: () -> Unit = {},
    onNavigateToPersonalExpenses: () -> Unit = {},
    onNavigateToInvestments: () -> Unit = {},
    onNavigateToTransfers: () -> Unit = {},
    onNavigateToBudget: () -> Unit = {},
    onOpenAiChat: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appPreferences = remember { com.example.utils.AppPreferences(context) }
    val updateManager = remember { UpdateManager(context) }
    val updateState by updateManager.uiState.collectAsState()
    val openFromNotification = (context as? android.app.Activity)?.intent?.getBooleanExtra("EXTRA_OPEN_UPDATE_DIALOG", false) == true
    var showUpdateDialog by remember { mutableStateOf(openFromNotification) }

    LaunchedEffect(openFromNotification) {
        if (openFromNotification) {
            (context as? android.app.Activity)?.intent?.removeExtra("EXTRA_OPEN_UPDATE_DIALOG")
            showUpdateDialog = true
        }
    }

    val summary by viewModel.dashboardSummary.collectAsState()
    val accountsList by viewModel.accounts.collectAsState()
    val allTransactions by viewModel.allTransactions.collectAsState()
    val isDataLoaded by viewModel.isDataLoaded.collectAsState()
    val loans by viewModel.loans.collectAsState()
    val categoryBreakdown by viewModel.categoryBreakdown.collectAsState()
    val categoryIncomeBreakdown by viewModel.categoryIncomeBreakdown.collectAsState()
    val monthlyTrends by viewModel.monthlyTrends.collectAsState()
    val insights by viewModel.financialInsights.collectAsState()
    val userProfile by viewModel.userProfile.collectAsState()
    val isGeminiConfigured = remember(userProfile) {
        val email = userProfile?.email
        appPreferences.getGeminiApiKeyForUser(email).isNotBlank() || appPreferences.geminiApiKey.isNotBlank()
    }
    val companyExpenses by viewModel.companyExpenses.collectAsState()
    val isRevealed by viewModel.isAmountTemporarilyRevealed.collectAsState()
    val privacyEnabled = userProfile?.isPrivacyBlurEnabled ?: true
    val budgetOverview by viewModel.monthlyBudgetOverview.collectAsState()

    var activeDialogTitle by remember { mutableStateOf<String?>(null) }
    var activeDialogTransactions by remember { mutableStateOf<List<TransactionEntity>>(emptyList()) }
    var showSpendingCalendar by remember { mutableStateOf(false) }

    val recentTransactions = remember(allTransactions) { allTransactions.take(5) }
    val activeLoans = remember(loans) { loans.filter { it.remainingAmount > 0 }.take(4) }

    val cardsConfig = remember(userProfile?.dashboardCardsConfig) {
        DashboardCardConfigManager.parse(userProfile?.dashboardCardsConfig)
    }

    // Trackers with nothing in them are folded into one row instead of showing Rs 0.00 cards.
    var showEmptyTrackers by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val emptyTrackerTypes = remember(allTransactions, accountsList, summary) {
        val empty = mutableSetOf<DashboardCardType>()
        val cashOpening = accountsList.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }?.openingBalance ?: 0.0
        if (kotlin.math.abs(cashOpening) < 0.005 && allTransactions.none { viewModel.isCashTransaction(it) }) {
            empty.add(DashboardCardType.HAND_CASH)
        }
        val lend = summary.lendingMetrics
        if (lend.activeLoansCount == 0 && lend.settledLoansCount == 0 && lend.totalLent < 0.005) {
            empty.add(DashboardCardType.LEND)
        }
        val borrow = summary.borrowingMetrics
        if (borrow.activeBorrowCount == 0 && borrow.settledBorrowCount == 0 && borrow.totalBorrowed < 0.005) {
            empty.add(DashboardCardType.BORROW)
        }
        if (allTransactions.none {
                it.transactionType == TransactionType.INVESTMENT ||
                        it.categoryName.contains("Investment", ignoreCase = true) ||
                        it.categoryName.contains("Stock", ignoreCase = true) ||
                        it.categoryName.contains("Mutual", ignoreCase = true)
            }) {
            empty.add(DashboardCardType.INVESTMENT)
        }
        if (allTransactions.none {
                it.transactionType == TransactionType.TRANSFER ||
                        it.categoryName.contains("Transfer", ignoreCase = true) ||
                        it.categoryName.contains("Self", ignoreCase = true)
            }) {
            empty.add(DashboardCardType.ROTATIONAL)
        }
        empty
    }
    val hiddenEmptyTrackers = remember(cardsConfig, emptyTrackerTypes) {
        cardsConfig.filter { it.isEnabled && it.type in emptyTrackerTypes }.map { it.type }
    }

    var resumeTrigger by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTrigger = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val greeting = remember(resumeTrigger) {
        FinancialCalculationService.getGreeting()
    }

    val userName = remember(userProfile?.name) {
        userProfile?.name?.trim()?.takeIf { it.isNotBlank() }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .adaptiveScrollRate()
            .testTag("dashboard_screen"),
        contentPadding = PaddingValues(bottom = 100.dp)
    ) {
        // Top Header & User Greeting & Quick Actions
        item(key = "dashboard_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = greeting,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (userName != null) {
                            Text(
                                text = userName,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isGeminiConfigured) {
                            FilledTonalIconButton(
                                onClick = onOpenAiChat,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "AI Financial Assistant",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Daily Spending Calendar option next to the + icon
                        IconButton(
                            onClick = {
                                HapticHelper.vibrateClick(context)
                                showSpendingCalendar = true
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CalendarMonth,
                                contentDescription = "Daily Spending Calendar",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        IconButton(
                            onClick = onOpenAddSheet,
                            modifier = Modifier
                                .size(40.dp)
                                .onGloballyPositioned { coords ->
                                    SpotlightTourManager.targetBoundsMap[SpotlightStep.DASHBOARD_CASHFLOW] = coords.boundsInRoot()
                                }
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddCircleOutline,
                                contentDescription = "Add Transaction",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }

        // Account-wise Balance Section (Positioned at the very top of Dashboard)
        item(key = "account_wise_balance_section", contentType = "account_balance") {
            val totalAccountsBalance = remember(accountsList) {
                accountsList.sumOf { it.currentBalance }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(20.dp)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.AccountBalance,
                                        contentDescription = "Account Balances",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Account Balances",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${accountsList.size} Accounts",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "Total Net Balance",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            PrivacyAmountText(
                                amount = totalAccountsBalance,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (totalAccountsBalance >= 0) MaterialTheme.colorScheme.onSurface else ExpenseRed,
                                isRevealed = isRevealed,
                                isPrivacyEnabled = privacyEnabled,
                                onTap = { viewModel.revealAmountsTemporarily() }
                            )
                        }
                    }

                    if (accountsList.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(accountsList, key = { it.id }) { acc ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .width(160.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            com.example.utils.HapticHelper.vibrateClick(context)
                                            viewModel.setAccountFilter(acc.id)
                                            onNavigateToTransactions()
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.surfaceVariant,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = acc.accountType.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }

                                            if (acc.accountNumberMasked.isNotBlank() && acc.accountNumberMasked != "••••") {
                                                Text(
                                                    text = acc.accountNumberMasked,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = acc.bankName.ifBlank { acc.accountName },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )

                                        Spacer(modifier = Modifier.height(2.dp))
                                        PrivacyAmountText(
                                            amount = acc.currentBalance,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (acc.currentBalance >= 0) MaterialTheme.colorScheme.onSurface else ExpenseRed,
                                            isRevealed = isRevealed,
                                            isPrivacyEnabled = privacyEnabled,
                                            onTap = { viewModel.revealAmountsTemporarily() }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }




        // Monthly Budget Tracker Card
        item(key = "dashboard_monthly_budget_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable {
                        com.example.utils.HapticHelper.vibrateClick(context)
                        onNavigateToBudget()
                    },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                shape = CircleShape,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.PieChart,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Monthly Budget",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (budgetOverview.totalBudget > 0.0) {
                                        String.format(java.util.Locale.US, "%.0f%% used • %d days left", budgetOverview.overallPercentage, budgetOverview.daysRemainingInMonth)
                                    } else {
                                        "Set category targets & daily limits"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Open Budget Planner",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (budgetOverview.totalBudget > 0.0) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val progressColor = when {
                            budgetOverview.overallPercentage >= 100f -> ExpenseRed
                            budgetOverview.overallPercentage >= 80f -> OutstandingAmber
                            else -> IncomeGreen
                        }
                        LinearProgressIndicator(
                            progress = { (budgetOverview.overallPercentage / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = progressColor,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val spentFormatted = if (privacyEnabled && !isRevealed) "₹••••" else CurrencyFormatter.formatInr(budgetOverview.totalSpent)
                            val leftFormatted = if (privacyEnabled && !isRevealed) "₹••••" else CurrencyFormatter.formatInr(kotlin.math.abs(budgetOverview.totalRemaining))
                            Text(
                                text = "Spent: $spentFormatted",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (budgetOverview.totalRemaining >= 0) "Left: $leftFormatted" else "Over: $leftFormatted",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (budgetOverview.totalRemaining >= 0) IncomeGreen else ExpenseRed
                            )
                        }
                    }
                }
            }
        }

        // Dynamic Dashboard Cards rendering based on user configuration (local-first, instant render)
        cardsConfig.forEach { cardItem ->
                if (cardItem.isEnabled && (showEmptyTrackers || cardItem.type !in emptyTrackerTypes)) {
                    when (cardItem.type) {
                        // Hand Cash Card
                        DashboardCardType.HAND_CASH -> {
                            item(key = "card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val cashAccount = remember(accountsList) {
                                    accountsList.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
                                }
                                val cashTxs = remember(allTransactions, cashAccount) {
                                    allTransactions.filter { tx -> viewModel.isCashTransaction(tx) }
                                }
                                val cashInflow = remember(cashTxs) {
                                    cashTxs.filter { tx ->
                                        tx.transactionType == TransactionType.INCOME || tx.creditAmount > 0
                                    }.sumOf { if (it.creditAmount > 0.0) it.creditAmount else it.amount }
                                }
                                val cashOutflow = remember(cashTxs) {
                                    cashTxs.filter { tx ->
                                        tx.transactionType == TransactionType.EXPENSE || tx.debitAmount > 0
                                    }.sumOf { if (it.debitAmount > 0.0) it.debitAmount else it.amount }
                                }
                                val cashBalance = (cashAccount?.openingBalance ?: 0.0) + cashInflow - cashOutflow

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)

                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            com.example.utils.HapticHelper.vibrateClick(context)
                                            viewModel.setAccountFilter(cashAccount?.id ?: -999L)
                                            onNavigateToTransactions()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = RoundedCornerShape(12.dp),
                                                    modifier = Modifier.size(40.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.Payments,
                                                            contentDescription = "Hand Cash",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(20.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column {
                                                    Text(
                                                        text = "Cash in Hand",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${cashTxs.size} cash records",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = "View Cash Statement",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(14.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Text(
                                                    text = "In Hand Balance",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = cashBalance,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (cashBalance >= 0) MaterialTheme.colorScheme.onSurface else ExpenseRed,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(text = "Received", style = MaterialTheme.typography.labelSmall, color = IncomeGreen)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    PrivacyAmountText(
                                                        amount = cashInflow,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = IncomeGreen,
                                                        isRevealed = isRevealed,
                                                        isPrivacyEnabled = privacyEnabled,
                                                        onTap = { viewModel.revealAmountsTemporarily() }
                                                    )
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(text = "Spent", style = MaterialTheme.typography.labelSmall, color = ExpenseRed)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    PrivacyAmountText(
                                                        amount = cashOutflow,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = ExpenseRed,
                                                        isRevealed = isRevealed,
                                                        isPrivacyEnabled = privacyEnabled,
                                                        onTap = { viewModel.revealAmountsTemporarily() }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // 1. Personal Expense Card
                        DashboardCardType.PERSONAL_EXPENSE -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val (personalTxsCount, personalExpenseTotal, personalIncomeTotal) = remember(allTransactions) {
                                    var count = 0
                                    var expense = 0.0
                                    var income = 0.0
                                    allTransactions.forEach { tx ->
                                        if (tx.transactionType == TransactionType.EXPENSE && !tx.categoryName.equals("Official Expense", ignoreCase = true)) {
                                            count++
                                            expense += if (tx.debitAmount > 0.0) tx.debitAmount else tx.amount
                                        } else if (tx.transactionType == TransactionType.INCOME) {
                                            income += if (tx.creditAmount > 0.0) tx.creditAmount else tx.amount
                                        }
                                    }
                                    Triple(count, expense, income)
                                }

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToPersonalExpenses()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.Person,
                                                            contentDescription = "Personal Expense",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Personal Expense",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "$personalTxsCount transactions",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(12.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Text(
                                                    text = "Total Outflow",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = personalExpenseTotal,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = ExpenseRed,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }

                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "Total Inflow",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = personalIncomeTotal,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = IncomeGreen,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 2. Official Expense Card
                        DashboardCardType.OFFICIAL_EXPENSE -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val officialMetrics = summary.officialExpenseMetrics
                                val outstanding = officialMetrics.outstandingReimbursement + officialMetrics.pendingClaimsTotal + officialMetrics.appliedClaimsTotal
                                val reimbursed = officialMetrics.totalReimbursed
                                val remainingAdvance = officialMetrics.remainingAdvance

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToCompanyExpenses()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.BusinessCenter,
                                                            contentDescription = "Official Expense",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Official Expense",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${companyExpenses.size} recorded",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }

                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = "Open Official Expenses",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(12.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text(
                                                    text = "Outstanding Reimbursement",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = outstanding,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (outstanding > 0) OutstandingAmber else MaterialTheme.colorScheme.onSurface,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "Total Reimbursed",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = reimbursed,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = IncomeGreen,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(10.dp))
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                        Spacer(modifier = Modifier.height(8.dp))

                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Claims Status",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                if (officialMetrics.advancesReceived > 0 || remainingAdvance > 0) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Text(
                                                            text = "Advance: ",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                        PrivacyAmountText(
                                                            amount = remainingAdvance,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = LendingIndigo,
                                                            isRevealed = isRevealed,
                                                            isPrivacyEnabled = privacyEnabled,
                                                            onTap = { viewModel.revealAmountsTemporarily() }
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(3.dp))
                                            Text(
                                                text = "${officialMetrics.pendingClaimsCount} pending • ${officialMetrics.appliedClaimsCount} applied • ${officialMetrics.approvedClaimsCount} approved",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 3. Lend Card
                        DashboardCardType.LEND -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val lendMetrics = summary.lendingMetrics
                                val pendingCollection = lendMetrics.outstandingLending
                                val totalRepaid = lendMetrics.totalRepaid

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToLending()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.CallMade,
                                                            contentDescription = "Lend",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Lend",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${lendMetrics.activeLoansCount} active loans • ${lendMetrics.settledLoansCount} settled",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }

                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = "Open Lending",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text(
                                                    text = "Pending Collection",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = pendingCollection,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = IncomeGreen,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "Total Repaid",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = totalRepaid,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 4. Borrow Card
                        DashboardCardType.BORROW -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val borrowMetrics = summary.borrowingMetrics
                                val outstandingDebt = borrowMetrics.outstandingBorrowing
                                val totalRepaid = borrowMetrics.totalRepaid

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToBorrowing()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.CallReceived,
                                                            contentDescription = "Borrow",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Borrow",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${borrowMetrics.activeBorrowCount} active debts • ${borrowMetrics.settledBorrowCount} settled",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }

                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = "Open Borrowing",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text(
                                                    text = "Outstanding Debt",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = outstandingDebt,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (outstandingDebt > 0) ExpenseRed else IncomeGreen,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "Total Repaid",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                PrivacyAmountText(
                                                    amount = totalRepaid,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = IncomeGreen,
                                                    isRevealed = isRevealed,
                                                    isPrivacyEnabled = privacyEnabled,
                                                    onTap = { viewModel.revealAmountsTemporarily() }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 5. Investments Card
                        DashboardCardType.INVESTMENT -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val investTxs = remember(allTransactions) {
                                    allTransactions.filter {
                                        it.transactionType == TransactionType.INVESTMENT ||
                                                it.categoryName.contains("Investment", ignoreCase = true) ||
                                                it.categoryName.contains("Stock", ignoreCase = true) ||
                                                it.categoryName.contains("Mutual", ignoreCase = true)
                                    }
                                }
                                val investTotal = remember(investTxs) {
                                    investTxs.sumOf { if (it.debitAmount > 0.0) it.debitAmount else it.amount }
                                }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToInvestments()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.TrendingUp,
                                                            contentDescription = "Investments",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Investments",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${investTxs.size} asset allocations",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(
                                            text = "Total Invested Assets",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        PrivacyAmountText(
                                            amount = investTotal,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            isRevealed = isRevealed,
                                            isPrivacyEnabled = privacyEnabled,
                                            onTap = { viewModel.revealAmountsTemporarily() }
                                        )
                                    }
                                }
                            }
                        }

                        // 6. Rotational / Transfers Card
                        DashboardCardType.ROTATIONAL -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                val transferTxs = remember(allTransactions) {
                                    allTransactions.filter {
                                        it.transactionType == TransactionType.TRANSFER ||
                                                it.categoryName.contains("Transfer", ignoreCase = true) ||
                                                it.categoryName.contains("Self", ignoreCase = true)
                                    }
                                }
                                val transferTotal = remember(transferTxs) {
                                    transferTxs.sumOf { if (it.debitAmount > 0.0) it.debitAmount else it.amount }
                                }

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable {
                                            HapticHelper.vibrateClick(context)
                                            onNavigateToTransfers()
                                        },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    elevation = CardDefaults.cardElevation(defaultElevation = if (LocalFloatingEffectEnabled.current) 3.dp else 0.dp)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f),
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Default.SyncAlt,
                                                            contentDescription = "Rotational Transfers",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column {
                                                    Text(
                                                        text = "Rotational / Transfers",
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = "${transferTxs.size} self transfers • Net ₹0 impact",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(
                                            text = "Total Inter-Account Transfers (Excluded from Spending/Income)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        PrivacyAmountText(
                                            amount = transferTotal,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = TransferSlate,
                                            isRevealed = isRevealed,
                                            isPrivacyEnabled = privacyEnabled,
                                            onTap = { viewModel.revealAmountsTemporarily() }
                                        )
                                    }
                                }
                            }
                        }

                        // 6. Monthly Breakdown Card
                        DashboardCardType.MONTHLY_BREAKDOWN -> {
                            if (monthlyTrends.isNotEmpty()) {
                                item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                            .clip(RoundedCornerShape(16.dp)),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Text(
                                                text = "Monthly Breakdown",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Spacer(modifier = Modifier.height(12.dp))

                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 4.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Month",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1.2f)
                                                )
                                                Text(
                                                    text = "Income",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = IncomeGreen,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                                    modifier = Modifier.weight(1.5f)
                                                )
                                                Text(
                                                    text = "Expense",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = ExpenseRed,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                                    modifier = Modifier.weight(1.5f)
                                                )
                                            }

                                            HorizontalDivider(
                                                modifier = Modifier.padding(vertical = 6.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                            )

                                            monthlyTrends.forEach { trend ->
                                                val monthTxs = remember(allTransactions, trend.monthKey) {
                                                    allTransactions.filter {
                                                        (it.transactionDate.length >= 7 && it.transactionDate.substring(0, 7) == trend.monthKey) ||
                                                                it.transactionDate.startsWith(trend.monthKey)
                                                    }
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .clickable {
                                                            activeDialogTitle = "${trend.monthLabel} Breakdown"
                                                            activeDialogTransactions = monthTxs
                                                        }
                                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = trend.monthLabel,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Medium,
                                                        modifier = Modifier.weight(1.2f)
                                                    )
                                                    Box(
                                                        modifier = Modifier.weight(1.5f),
                                                        contentAlignment = Alignment.CenterEnd
                                                    ) {
                                                        PrivacyAmountText(
                                                            amount = trend.income,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = IncomeGreen,
                                                            isRevealed = isRevealed,
                                                            isPrivacyEnabled = privacyEnabled,
                                                            onTap = { viewModel.revealAmountsTemporarily() }
                                                        )
                                                    }
                                                    Box(
                                                        modifier = Modifier.weight(1.5f),
                                                        contentAlignment = Alignment.CenterEnd
                                                    ) {
                                                        PrivacyAmountText(
                                                            amount = trend.expense,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = ExpenseRed,
                                                            isRevealed = isRevealed,
                                                            isPrivacyEnabled = privacyEnabled,
                                                            onTap = { viewModel.revealAmountsTemporarily() }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 7. Spending by Category Card
                        DashboardCardType.CATEGORY_WISE -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                DonutCategoryChart(
                                    items = categoryBreakdown,
                                    title = "Spending by Category",
                                    icon = Icons.Default.TrendingDown,
                                    iconTint = MaterialTheme.colorScheme.primary,
                                    showEmptyState = true,
                                    emptyMessage = "No expense transactions recorded yet.",
                                    onCategoryClick = { catName ->
                                        activeDialogTitle = catName
                                        activeDialogTransactions = allTransactions.filter {
                                            it.transactionType == TransactionType.EXPENSE &&
                                                    it.categoryName.equals(catName, ignoreCase = true)
                                        }
                                    },
                                    isRevealed = isRevealed,
                                    isPrivacyEnabled = privacyEnabled,
                                    onToggleReveal = { viewModel.revealAmountsTemporarily() },
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }

                        // 8. Income by Category Card
                        DashboardCardType.INCOME_CATEGORY -> {
                            item(key = "dashboard_card_${cardItem.type.id}", contentType = "dashboard_card") {
                                DonutCategoryChart(
                                    items = categoryIncomeBreakdown,
                                    title = "Income by Category",
                                    icon = Icons.Default.TrendingUp,
                                    iconTint = MaterialTheme.colorScheme.primary,
                                    showEmptyState = true,
                                    emptyMessage = "No income transactions recorded yet.",
                                    onCategoryClick = { catName ->
                                        activeDialogTitle = catName
                                        activeDialogTransactions = allTransactions.filter {
                                            (it.transactionType == TransactionType.INCOME || it.transactionType == TransactionType.REFUND) &&
                                                    it.categoryName.equals(catName, ignoreCase = true)
                                        }
                                    },
                                    isRevealed = isRevealed,
                                    isPrivacyEnabled = privacyEnabled,
                                    onToggleReveal = { viewModel.revealAmountsTemporarily() },
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

        // One compact row for the trackers that have nothing in them yet
        if (hiddenEmptyTrackers.isNotEmpty()) {
            item(key = "dashboard_empty_trackers", contentType = "dashboard_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            HapticHelper.vibrateClick(context)
                            showEmptyTrackers = !showEmptyTrackers
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${hiddenEmptyTrackers.size} empty trackers",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = hiddenEmptyTrackers.joinToString(", ") { it.title },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = if (showEmptyTrackers) "Hide" else "Show",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }

    activeDialogTitle?.let { title ->
        CategoryTransactionsDialog(
            categoryName = title,
            transactions = activeDialogTransactions,
            onDismiss = {
                activeDialogTitle = null
                activeDialogTransactions = emptyList()
            },
            onTransactionClick = { tx ->
                activeDialogTitle = null
                activeDialogTransactions = emptyList()
                onTransactionClick(tx)
            },
            isRevealed = isRevealed,
            isPrivacyEnabled = privacyEnabled,
            onToggleReveal = { viewModel.revealAmountsTemporarily() }
        )
    }

    if (showSpendingCalendar) {
        DailySpendingCalendarSheet(
            transactions = allTransactions,
            onDismiss = { showSpendingCalendar = false },
            onTransactionClick = { tx ->
                showSpendingCalendar = false
                onTransactionClick(tx)
            },
            onAddForDate = { _ ->
                showSpendingCalendar = false
                onOpenAddSheet()
            },
            isRevealed = isRevealed,
            isPrivacyEnabled = privacyEnabled,
            onToggleReveal = { viewModel.revealAmountsTemporarily() }
        )
    }

    if (showUpdateDialog) {
        UpdateDialog(
            state = updateState,
            onDismiss = {
                showUpdateDialog = false
                updateManager.resetState()
            },
            onStartDownload = { info ->
                scope.launch {
                    val result = updateManager.downloadAndPrepareApk(info)
                    if (result.isSuccess) {
                        val apk = result.getOrNull()
                        if (apk != null) {
                            updateManager.installApk(apk)
                        }
                    }
                }
            },
            onInstallApk = { file ->
                updateManager.installApk(file)
            },
            onTakeBackup = { onDone ->
                viewModel.saveBackupToDownloads(context) { success ->
                    onDone(success)
                }
            }
        )
    }
}

@Composable
fun ActionChip(
    label: String,
    icon: ImageVector,
    iconColor: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable { onClick() },
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 1.dp,
        border = CardDefaults.outlinedCardBorder()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun InsightCard(
    insight: FinancialInsight,
    modifier: Modifier = Modifier
) {
    val (bgColor, iconColor, icon) = when (insight.type) {
        InsightType.POSITIVE -> Triple(Color(0xFFECFDF5), IncomeGreen, Icons.Default.CheckCircle)
        InsightType.WARNING -> Triple(Color(0xFFFEF3C7), OutstandingAmber, Icons.Default.Warning)
        InsightType.INFO -> Triple(Color(0xFFEEF2FF), LendingIndigo, Icons.Default.Info)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 1.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(iconColor.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = insight.title,
                    tint = iconColor,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = insight.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = insight.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
