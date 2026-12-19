package com.example.ui.screens

import androidx.activity.compose.BackHandler
import com.example.features.walkthrough.tourAnchor
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.TransactionEntity
import com.example.ui.components.SmartRulePromptDialog
import com.example.ui.components.OnboardingPreferencesDialog
import com.example.ui.theme.*
import com.example.features.auth.AuthViewModel
import com.example.features.dashboard.DashboardScreen
import com.example.features.settings.SettingsScreen
import com.example.features.sync.ExcelSyncScreen
import com.example.features.transactions.FinanceViewModel
import com.example.features.transactions.CompanyExpensePrompt
import com.example.features.transactions.AddTab
import com.example.features.transactions.TransactionsScreen
import com.example.features.transactions.AddTransactionSheet
import com.example.features.transactions.TransactionDetailSheet
import com.example.features.rules.RulesScreen
import com.example.features.official_expenses.OfficialExpensesScreen
import com.example.features.reports.ReportsScreen
import com.example.features.import.ImportStatementScreen
import com.example.features.lending.LendingScreen
import com.example.features.lending.BorrowingScreen
import com.example.features.transactions.PersonalExpensesScreen
import com.example.features.transactions.InvestmentsScreen
import com.example.features.transactions.TransfersScreen
import com.example.features.walkthrough.IntroductionNoteDialog
import com.example.features.walkthrough.SpotlightTourManager
import com.example.features.walkthrough.SpotlightTourOverlay
import com.example.features.walkthrough.SpotlightStep
import com.example.features.walkthrough.UserWalkthroughDialog
import com.example.features.budget.BudgetPlannerScreen
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import com.example.utils.AppPreferences
import kotlinx.coroutines.launch

enum class MainTab(
    val title: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD("Home", Icons.Outlined.Home, Icons.Default.Home, "tab_dashboard"),
    TRANSACTIONS("Statement", Icons.Outlined.ReceiptLong, Icons.Default.ReceiptLong, "tab_transactions"),
    REPORTS("Reports", Icons.Outlined.Assessment, Icons.Default.Assessment, "tab_reports"),
    SETTINGS("Settings", Icons.Outlined.Settings, Icons.Default.Settings, "tab_settings")
}

enum class SubScreen {
    NONE, RULES, COMPANY_EXPENSES, REPORTS, IMPORT_STATEMENT, LENDING, BORROWING, PERSONAL_EXPENSES, INVESTMENTS, TRANSFERS, EXCEL_SYNC, BUDGET_PLANNER
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainContainerScreen(
    viewModel: FinanceViewModel = viewModel(),
    authViewModel: AuthViewModel? = null
) {
    val context = LocalContext.current
    val appPreferences = remember { AppPreferences(context) }

    var currentTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(MainTab.DASHBOARD) }
    var currentSubScreen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SubScreen.NONE) }

    // Dialog & Sheet States
    var showAddSheet by remember { mutableStateOf(false) }
    var showAiChatSheet by remember { mutableStateOf(false) }
    var autoOpenGeminiConfig by remember { mutableStateOf(false) }
    var showGoogleAiOptInDialog by remember { mutableStateOf(false) }
    var addSheetTab by remember { mutableStateOf(AddTab.EXPENSE) }
    var preselectedLoanForRepay by remember { mutableStateOf<LoanEntity?>(null) }
    var selectedTransactionForDetail by remember { mutableStateOf<TransactionEntity?>(null) }

    // Adaptive Refresh Rate Boost for Navigation & Bottom Sheet Transitions
    LaunchedEffect(currentTab) {
        com.example.utils.AdaptiveRefreshRateManager.requestHighRate("tab_change", 450L)
    }
    LaunchedEffect(currentSubScreen) {
        com.example.utils.AdaptiveRefreshRateManager.requestHighRate("subscreen_change", 450L)
    }
    LaunchedEffect(showAddSheet, showAiChatSheet, selectedTransactionForDetail) {
        com.example.utils.AdaptiveRefreshRateManager.requestHighRate("sheet_transition", 450L)
    }

    val userProfile by viewModel.userProfile.collectAsState()

    // Google Drive connected but the backup PIN step was interrupted or skipped: ask once per app start
    LaunchedEffect(Unit) {
        val connected = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            !com.example.utils.SecureTokenManager(context).getDriveAccessToken().isNullOrBlank()
        }
        if (connected) {
            com.example.utils.BackupPinStore.pinForNewBackup(context, com.example.utils.BackupPinStore.activeUserKey(context), interactive = true)
        }
    }

    // A Google profile signed in before server sign-in existed confirms its account once, so it gets server
    // protection and a security email. Offered once per profile; it never signs out or touches local data.
    LaunchedEffect(authViewModel) {
        val auth = authViewModel ?: return@LaunchedEffect
        kotlinx.coroutines.delay(1_500) // let the session check at start settle first
        if (!auth.shouldOfferAccountUpgrade()) return@LaunchedEffect
        var ctx: android.content.Context? = context
        while (ctx is android.content.ContextWrapper && ctx !is android.app.Activity) ctx = ctx.baseContext
        val activity = ctx as? android.app.Activity ?: return@LaunchedEffect
        val result = com.example.features.auth.GoogleAuthManager(activity).requestIdToken(activity, quickConfirm = true)
        auth.completeAccountUpgrade(result)
    }

    // A tapped notification opens the screen it is about
    val notificationTarget by com.example.features.notifications.NotificationRouter.pendingTarget.collectAsState()
    // Set by a notification: Settings opens on this tab, the review sheet opens, a transaction's details open
    var settingsTabFromNotification by remember { mutableStateOf<com.example.features.settings.SettingsTab?>(null) }
    var openPendingReviewFromNotification by remember { mutableStateOf(false) }
    var transactionIdFromNotification by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(notificationTarget) {
        val target = notificationTarget ?: return@LaunchedEffect
        com.example.features.notifications.NotificationRouter.pendingTarget.value = null
        showAddSheet = false
        showAiChatSheet = false
        val route = com.example.features.notifications.NotificationRouter.routeFor(target)
        currentSubScreen = SubScreen.NONE
        when (route.destination) {
            com.example.features.notifications.NotificationDestination.UPDATE -> {
                currentTab = MainTab.DASHBOARD
                com.example.features.notifications.NotificationRouter.openUpdateDialog.value = true
            }
            com.example.features.notifications.NotificationDestination.BUDGET -> currentSubScreen = SubScreen.BUDGET_PLANNER
            com.example.features.notifications.NotificationDestination.LENDING -> currentSubScreen = SubScreen.LENDING
            com.example.features.notifications.NotificationDestination.REPORTS -> currentTab = MainTab.REPORTS
            com.example.features.notifications.NotificationDestination.DASHBOARD -> currentTab = MainTab.DASHBOARD
            com.example.features.notifications.NotificationDestination.BACKUP_SETTINGS -> {
                settingsTabFromNotification = com.example.features.settings.SettingsTab.SECURITY
                currentTab = MainTab.SETTINGS
            }
            com.example.features.notifications.NotificationDestination.SETTINGS -> currentTab = MainTab.SETTINGS
            com.example.features.notifications.NotificationDestination.PENDING_REVIEW -> {
                currentTab = MainTab.TRANSACTIONS
                openPendingReviewFromNotification = true
            }
            com.example.features.notifications.NotificationDestination.TRANSACTION -> {
                currentTab = MainTab.TRANSACTIONS
                transactionIdFromNotification = route.transactionId
            }
            com.example.features.notifications.NotificationDestination.TRANSACTIONS -> currentTab = MainTab.TRANSACTIONS
        }
    }
    // The transaction may still be loading on a cold start; open it once it is there
    val transactionsForNotification by viewModel.allTransactions.collectAsState()
    LaunchedEffect(transactionIdFromNotification, transactionsForNotification) {
        val id = transactionIdFromNotification ?: return@LaunchedEffect
        val tx = transactionsForNotification.firstOrNull { it.id == id } ?: return@LaunchedEffect
        selectedTransactionForDetail = tx
        transactionIdFromNotification = null
    }
    LaunchedEffect(currentTab) {
        if (currentTab != MainTab.SETTINGS) settingsTabFromNotification = null
    }

    // Ask for notification permission once, after sign-in and onboarding (Android 13+)
    val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        val notifPrefs = com.example.features.notifications.NotificationPrefs(context)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            !notifPrefs.permissionAsked &&
            !com.example.features.notifications.YosanNotifier.hasPermission(context)
        ) {
            notifPrefs.permissionAsked = true
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Real-time spending alerts (big spend, budget 80%/100%) whenever transactions change
    val allTransactionsForAlerts by viewModel.allTransactions.collectAsState()

    // Build the Reports screen's default report in the background once the data is in, so its
    // first opening shows the preview at once instead of a loading card
    val reportsDataLoaded by viewModel.isDataLoaded.collectAsState()
    val reportLoans by viewModel.loans.collectAsState()
    val reportClaims by viewModel.companyExpenses.collectAsState()
    val reportAccounts by viewModel.accounts.collectAsState()
    val reportCategories by viewModel.categories.collectAsState()
    LaunchedEffect(reportsDataLoaded, allTransactionsForAlerts.size, reportLoans.size, reportClaims.size, reportAccounts.size, userProfile?.name) {
        if (!reportsDataLoaded || allTransactionsForAlerts.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(2500L) // let the dashboard settle first
        com.example.features.reports.ReportsPreviewCache.prewarmDefaultReport(
            context = context.applicationContext,
            transactions = allTransactionsForAlerts,
            loans = reportLoans,
            companyExpenses = reportClaims,
            accounts = reportAccounts,
            categories = reportCategories,
            userName = userProfile?.name
        )
    }
    LaunchedEffect(allTransactionsForAlerts) {
        kotlinx.coroutines.delay(1500) // let a batch of inserts settle
        val userKey = com.example.data.local.AppDatabase.getActiveUserKey()
        com.example.features.notifications.NotificationCoordinator.checkNewSpending(
            context, com.example.data.local.AppDatabase.getDatabaseForUser(context, userKey), userKey,
            preloaded = allTransactionsForAlerts
        )
    }

    // The tours start only from Settings > Help > Tour & privacy; nothing starts automatically for
    // first-time users, who land on the Dashboard.
    var showIntroNoteDialog by remember { mutableStateOf(false) }
    var showUserWalkthroughDialog by remember { mutableStateOf(false) }

    // Narrated guided tour (Help > Tour & privacy > Take the tour)
    val guidedStop = com.example.features.walkthrough.GuidedTourManager.current
    var tourVoicePaused by remember { mutableStateOf(false) }
    var tourVoiceMuted by remember { mutableStateOf(appPreferences.isTourVoiceMuted) }
    var tourVoiceSpeaking by remember { mutableStateOf(false) }
    var tourVoiceAvailable by remember { mutableStateOf(true) }
    var tourVoiceReplay by remember { mutableStateOf(0) }
    LaunchedEffect(guidedStop?.id) {
        val stop = guidedStop ?: return@LaunchedEffect
        tourVoicePaused = false
        showAddSheet = false
        selectedTransactionForDetail = null
        when (stop.screen) {
            com.example.features.walkthrough.TourScreen.STATEMENTS -> { currentTab = MainTab.TRANSACTIONS; currentSubScreen = SubScreen.NONE }
            com.example.features.walkthrough.TourScreen.IMPORT,
            com.example.features.walkthrough.TourScreen.IMPORT_HISTORY -> { currentTab = MainTab.TRANSACTIONS; currentSubScreen = SubScreen.IMPORT_STATEMENT }
            com.example.features.walkthrough.TourScreen.DASHBOARD -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.NONE }
            com.example.features.walkthrough.TourScreen.BUDGET -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.BUDGET_PLANNER }
            com.example.features.walkthrough.TourScreen.PERSONAL_EXPENSES -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.PERSONAL_EXPENSES }
            com.example.features.walkthrough.TourScreen.OFFICIAL_EXPENSES -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.COMPANY_EXPENSES }
            com.example.features.walkthrough.TourScreen.LEND -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.LENDING }
            com.example.features.walkthrough.TourScreen.BORROW -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.BORROWING }
            com.example.features.walkthrough.TourScreen.INVESTMENTS -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.INVESTMENTS }
            com.example.features.walkthrough.TourScreen.TRANSFERS -> { currentTab = MainTab.DASHBOARD; currentSubScreen = SubScreen.TRANSFERS }
            com.example.features.walkthrough.TourScreen.REPORTS -> { currentTab = MainTab.REPORTS; currentSubScreen = SubScreen.NONE }
            com.example.features.walkthrough.TourScreen.CATEGORIES_RULES -> { currentTab = MainTab.SETTINGS; currentSubScreen = SubScreen.RULES }
            com.example.features.walkthrough.TourScreen.SETTINGS_FINANCE,
            com.example.features.walkthrough.TourScreen.SETTINGS_SECURITY,
            com.example.features.walkthrough.TourScreen.SETTINGS_GENERAL,
            com.example.features.walkthrough.TourScreen.SETTINGS_HELP -> { currentTab = MainTab.SETTINGS; currentSubScreen = SubScreen.NONE }
        }
    }
    val guidedSettingsTab = when (guidedStop?.screen) {
        com.example.features.walkthrough.TourScreen.SETTINGS_SECURITY -> com.example.features.settings.SettingsTab.SECURITY
        com.example.features.walkthrough.TourScreen.SETTINGS_GENERAL -> com.example.features.settings.SettingsTab.GENERAL
        com.example.features.walkthrough.TourScreen.SETTINGS_HELP -> com.example.features.settings.SettingsTab.ABOUT
        else -> null
    }

    val smartRulePrompt by viewModel.smartRulePrompt.collectAsState()
    val uiMessage by viewModel.uiMessage.collectAsState()
    val isFloatingEffectEnabled by viewModel.isFloatingEffectEnabled.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(uiMessage) {
        uiMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissMessage()
        }
    }

    val companyExpensePrompt by viewModel.companyExpensePrompt.collectAsState()

    companyExpensePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissCompanyExpensePrompt() },
            title = {
                Text(
                    text = if (prompt.isReimbursement) "Detect reimbursement" else "Detect official expense",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (prompt.isReimbursement) {
                        "We detected a potential reimbursement of ₹${prompt.amount} on ${prompt.date}: '${prompt.description}'. Would you like to mark the matching outstanding official expense as reimbursed?"
                    } else {
                        "We detected an official transaction '${prompt.description}' of ₹${prompt.amount} on ${prompt.date}. Would you like to log it as an Official Expense?"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (prompt.isReimbursement) {
                            viewModel.acceptReimbursementPrompt(prompt)
                        } else {
                            viewModel.acceptCompanyExpensePrompt(prompt)
                        }
                    },
                    shape = AppShapes.Card
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissCompanyExpensePrompt() }) {
                    Text("Skip")
                }
            }
        )
    }

    val isBackNavEnabled = com.example.features.walkthrough.GuidedTourManager.isActive || SpotlightTourManager.activeStep != null || showIntroNoteDialog || showUserWalkthroughDialog || currentSubScreen != SubScreen.NONE || currentTab != MainTab.DASHBOARD || showAddSheet || selectedTransactionForDetail != null

    BackHandler(enabled = isBackNavEnabled) {
        com.example.utils.HapticHelper.vibrateClick(context)
        when {
            com.example.features.walkthrough.GuidedTourManager.isActive -> {
                com.example.features.walkthrough.GuidedTourManager.exit()
                currentTab = MainTab.DASHBOARD
                currentSubScreen = SubScreen.NONE
            }
            SpotlightTourManager.activeStep != null -> {
                currentTab = MainTab.DASHBOARD
                currentSubScreen = SubScreen.NONE
                appPreferences.setProductTourCompletedForUser(userProfile?.email, true)
                SpotlightTourManager.dismissTour()
            }
            showIntroNoteDialog -> {
                appPreferences.setIntroNoteDismissedForUser(userProfile?.email, true)
                showIntroNoteDialog = false
            }
            showUserWalkthroughDialog -> showUserWalkthroughDialog = false
            selectedTransactionForDetail != null -> selectedTransactionForDetail = null
            showAddSheet -> {
                showAddSheet = false
                preselectedLoanForRepay = null
            }
            currentSubScreen != SubScreen.NONE -> currentSubScreen = SubScreen.NONE
            currentTab != MainTab.DASHBOARD -> currentTab = MainTab.DASHBOARD
        }
    }

    CompositionLocalProvider(com.example.ui.components.LocalFloatingEffectEnabled provides isFloatingEffectEnabled) {
        Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {

            if (currentSubScreen != SubScreen.NONE) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = when (currentSubScreen) {
                                    SubScreen.RULES -> "Categories & rules"
                                    SubScreen.COMPANY_EXPENSES -> "Official expenses"
                                    SubScreen.REPORTS -> "Reports"
                                    SubScreen.IMPORT_STATEMENT -> "Import statement"
                                    SubScreen.LENDING -> "Loans & lending"
                                    SubScreen.BORROWING -> "Money borrowed & debts"
                                    SubScreen.PERSONAL_EXPENSES -> "Personal expenses"
                                    SubScreen.INVESTMENTS -> "Investments & assets"
                                    SubScreen.TRANSFERS -> "Rotational / Transfers"
                                    SubScreen.EXCEL_SYNC -> "Excel two-way sync"
                                    SubScreen.BUDGET_PLANNER -> "Budget planner"
                                    SubScreen.NONE -> ""
                                },
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleMedium
                            )
                            val subtitle = when (currentSubScreen) {
                                SubScreen.RULES -> "Organise categories and the keywords that auto-fill them."
                                SubScreen.COMPANY_EXPENSES -> "Track official expenses, pending & applied claims, reimbursements, and advance sets."
                                SubScreen.REPORTS -> "Monthly trends & category spending breakdowns"
                                SubScreen.IMPORT_STATEMENT -> "Upload bank statements in Excel (.xlsx, .xls) or PDF (.pdf) formats"
                                SubScreen.LENDING -> "Track money you have lent and repayments received"
                                SubScreen.BORROWING -> "Track borrowed funds from contacts or lenders and settlements"
                                SubScreen.PERSONAL_EXPENSES -> "Track day-to-day personal living expenses and inflows"
                                SubScreen.INVESTMENTS -> "Track capital allocations, stocks, mutual funds, and assets"
                                SubScreen.TRANSFERS -> "Track self transfers and inter-account movements"
                                SubScreen.EXCEL_SYNC -> "Bidirectional synchronization with Microsoft Excel (.xlsx)"
                                SubScreen.BUDGET_PLANNER -> "Set monthly and category spending limits and monitor progress"
                                SubScreen.NONE -> ""
                            }
                            if (subtitle.isNotEmpty()) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            com.example.utils.HapticHelper.vibrateClick(context)
                            currentSubScreen = SubScreen.NONE
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        },
        bottomBar = {
            if (currentSubScreen == SubScreen.NONE) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 12.dp, top = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp),
                        shape = AppShapes.Card,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
                        ),
                        shadowElevation = 8.dp,
                        tonalElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MainTab.values().forEach { tab ->
                                val isSelected = currentTab == tab
                                val activeColor = MaterialTheme.colorScheme.primary
                                val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                val itemColor = if (isSelected) activeColor else inactiveColor

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(AppShapes.Card)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            com.example.utils.HapticHelper.vibrateTick(context)
                                            currentTab = tab
                                        }
                                        .testTag(tab.testTag)
                                        .tourAnchor(
                                            when (tab) {
                                                MainTab.TRANSACTIONS -> "tab_statements"
                                                MainTab.DASHBOARD -> "tab_dashboard"
                                                MainTab.REPORTS -> "tab_reports"
                                                MainTab.SETTINGS -> "tab_settings"
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = if (isSelected) tab.selectedIcon else tab.icon,
                                            contentDescription = tab.title,
                                            tint = itemColor,
                                            modifier = Modifier.size(23.dp)
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = tab.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                            fontSize = 11.sp,
                                            color = itemColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedContent(
                targetState = currentSubScreen,
                transitionSpec = {
                    if (targetState != SubScreen.NONE && initialState == SubScreen.NONE) {
                        (slideInHorizontally(animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)) { (it * 0.35f).toInt() } +
                                scaleIn(initialScale = 0.95f, animationSpec = tween(300, easing = FastOutSlowInEasing)) +
                                fadeIn(tween(220, easing = LinearOutSlowInEasing))).togetherWith(
                            slideOutHorizontally(animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)) { (-it * 0.15f).toInt() } +
                                    scaleOut(targetScale = 0.96f, animationSpec = tween(300, easing = FastOutSlowInEasing)) +
                                    fadeOut(tween(180, easing = FastOutLinearInEasing))
                        )
                    } else if (targetState == SubScreen.NONE && initialState != SubScreen.NONE) {
                        (slideInHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (-it * 0.15f).toInt() } +
                                scaleIn(initialScale = 0.96f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                fadeIn(tween(220, easing = LinearOutSlowInEasing))).togetherWith(
                            slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (it * 0.35f).toInt() } +
                                    scaleOut(targetScale = 0.95f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                    fadeOut(tween(180, easing = FastOutLinearInEasing))
                        )
                    } else {
                        (slideInHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (it * 0.25f).toInt() } +
                                fadeIn(tween(220, easing = LinearOutSlowInEasing))).togetherWith(
                            slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (-it * 0.25f).toInt() } +
                                    fadeOut(tween(180, easing = FastOutLinearInEasing))
                        )
                    }.using(SizeTransform(clip = false))
                },
                label = "SubScreenAnimatedContent"
            ) { subScreen ->
                if (subScreen != SubScreen.NONE) {
                    when (subScreen) {
                        SubScreen.RULES -> RulesScreen(viewModel = viewModel)
                        SubScreen.COMPANY_EXPENSES -> OfficialExpensesScreen(
                            viewModel = viewModel,
                            onAddExpenseClick = {
                                addSheetTab = AddTab.COMPANY_EXPENSE
                                showAddSheet = true
                            }
                        )
                        SubScreen.REPORTS -> ReportsScreen(viewModel = viewModel)
                        SubScreen.IMPORT_STATEMENT -> ImportStatementScreen(
                            viewModel = viewModel,
                            onImportSuccess = {
                                currentSubScreen = SubScreen.NONE
                                currentTab = MainTab.TRANSACTIONS
                            },
                            initialTab = if (SpotlightTourManager.activeStep == SpotlightStep.IMPORT_HISTORY ||
                                guidedStop?.screen == com.example.features.walkthrough.TourScreen.IMPORT_HISTORY) 1 else 0
                        )
                        SubScreen.LENDING -> LendingScreen(
                            viewModel = viewModel,
                            onAddLoanClick = {
                                addSheetTab = AddTab.LEND_MONEY
                                preselectedLoanForRepay = null
                                showAddSheet = true
                            },
                            onRepayLoanClick = { loan ->
                                preselectedLoanForRepay = loan
                                addSheetTab = AddTab.LEND_MONEY
                                showAddSheet = true
                            }
                        )
                        SubScreen.BORROWING -> BorrowingScreen(
                            viewModel = viewModel,
                            onAddBorrowClick = {
                                addSheetTab = AddTab.BORROW_MONEY
                                showAddSheet = true
                            },
                            onTransactionClick = { tx -> selectedTransactionForDetail = tx }
                        )
                        SubScreen.PERSONAL_EXPENSES -> PersonalExpensesScreen(
                            viewModel = viewModel,
                            onAddExpenseClick = {
                                addSheetTab = AddTab.EXPENSE
                                showAddSheet = true
                            },
                            onTransactionClick = { tx -> selectedTransactionForDetail = tx }
                        )
                        SubScreen.INVESTMENTS -> InvestmentsScreen(
                            viewModel = viewModel,
                            onAddInvestmentClick = {
                                addSheetTab = AddTab.INVESTMENT
                                showAddSheet = true
                            },
                            onTransactionClick = { tx -> selectedTransactionForDetail = tx }
                        )
                        SubScreen.TRANSFERS -> TransfersScreen(
                            viewModel = viewModel,
                            onAddTransferClick = {
                                addSheetTab = AddTab.TRANSFER
                                showAddSheet = true
                            },
                            onTransactionClick = { tx -> selectedTransactionForDetail = tx }
                        )
                        SubScreen.EXCEL_SYNC -> ExcelSyncScreen(viewModel = viewModel)
                        SubScreen.BUDGET_PLANNER -> BudgetPlannerScreen(
                            viewModel = viewModel,
                            onBackClick = { currentSubScreen = SubScreen.NONE }
                        )
                        SubScreen.NONE -> {}
                    }
                } else {
                    AnimatedContent(
                        targetState = currentTab,
                        transitionSpec = {
                            val initialIndex = initialState.ordinal
                            val targetIndex = targetState.ordinal
                            if (targetIndex > initialIndex) {
                                (slideInHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (it * 0.2f).toInt() } +
                                        scaleIn(initialScale = 0.98f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                        fadeIn(tween(220, easing = LinearOutSlowInEasing))).togetherWith(
                                    slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (-it * 0.2f).toInt() } +
                                            scaleOut(targetScale = 0.98f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                            fadeOut(tween(180, easing = FastOutLinearInEasing))
                                )
                            } else {
                                (slideInHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (-it * 0.2f).toInt() } +
                                        scaleIn(initialScale = 0.98f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                        fadeIn(tween(220, easing = LinearOutSlowInEasing))).togetherWith(
                                    slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { (it * 0.2f).toInt() } +
                                            scaleOut(targetScale = 0.98f, animationSpec = tween(280, easing = FastOutSlowInEasing)) +
                                            fadeOut(tween(180, easing = FastOutLinearInEasing))
                                )
                            }.using(
                                SizeTransform(clip = false)
                            )
                        },
                        label = "TabTransition"
                    ) { tab ->
                        when (tab) {
                            MainTab.DASHBOARD -> DashboardScreen(
                                viewModel = viewModel,
                                onNavigateToTransactions = { currentTab = MainTab.TRANSACTIONS },
                                onNavigateToImport = { currentSubScreen = SubScreen.IMPORT_STATEMENT },
                                onOpenAddSheet = {
                                    addSheetTab = AddTab.EXPENSE
                                    preselectedLoanForRepay = null
                                    showAddSheet = true
                                },
                                onTransactionClick = { tx -> selectedTransactionForDetail = tx },
                                onNavigateToCompanyExpenses = { currentSubScreen = SubScreen.COMPANY_EXPENSES },
                                onNavigateToLending = { currentSubScreen = SubScreen.LENDING },
                                onNavigateToBorrowing = { currentSubScreen = SubScreen.BORROWING },
                                onNavigateToPersonalExpenses = { currentSubScreen = SubScreen.PERSONAL_EXPENSES },
                                onNavigateToInvestments = { currentSubScreen = SubScreen.INVESTMENTS },
                                onNavigateToTransfers = { currentSubScreen = SubScreen.TRANSFERS },
                                onNavigateToBudget = { currentSubScreen = SubScreen.BUDGET_PLANNER },
                                onOpenAiChat = {
                                    // AI is used only with the user's own AI key (the button is hidden without one)
                                    val currentEmail = authViewModel?.user?.value?.email ?: appPreferences.lastUserEmail
                                    if (appPreferences.hasGeminiKeyForUser(currentEmail)) {
                                        showAiChatSheet = true
                                    } else {
                                        showGoogleAiOptInDialog = true
                                    }
                                }
                            )

                            MainTab.TRANSACTIONS -> TransactionsScreen(
                                viewModel = viewModel,
                                onTransactionClick = { tx -> selectedTransactionForDetail = tx },
                                onNavigateToImport = { currentSubScreen = SubScreen.IMPORT_STATEMENT },
                                openPendingReview = openPendingReviewFromNotification,
                                onPendingReviewOpened = { openPendingReviewFromNotification = false },
                                onOpenAddSheet = {
                                    addSheetTab = AddTab.EXPENSE
                                    preselectedLoanForRepay = null
                                    showAddSheet = true
                                }
                            )

                            MainTab.SETTINGS -> SettingsScreen(
                                viewModel = viewModel,
                                authViewModel = authViewModel,
                                initialTab = if (settingsTabFromNotification != null) settingsTabFromNotification!! else if (autoOpenGeminiConfig) com.example.features.settings.SettingsTab.FINANCE else if (guidedSettingsTab != null) guidedSettingsTab else if (SpotlightTourManager.activeStep == SpotlightStep.SETTINGS_SECURITY) com.example.features.settings.SettingsTab.SECURITY else com.example.features.settings.SettingsTab.FINANCE,
                                openGeminiConfig = autoOpenGeminiConfig,
                                onGeminiConfigDismissed = { autoOpenGeminiConfig = false },
                                onNavigateToRules = { currentSubScreen = SubScreen.RULES },
                                onNavigateToCompanyExpenses = { currentSubScreen = SubScreen.COMPANY_EXPENSES },
                                onNavigateToReports = { currentTab = MainTab.REPORTS },
                                onNavigateToImport = { currentSubScreen = SubScreen.IMPORT_STATEMENT },
                                onNavigateToLending = { currentSubScreen = SubScreen.LENDING },
                                onNavigateToExcelSync = { currentSubScreen = SubScreen.EXCEL_SYNC },
                                onOpenProductTour = {
                                    // The narrated tour: Statements, then Dashboard, Reports and Settings
                                    val email = userProfile?.email ?: appPreferences.lastUserEmail
                                    com.example.features.walkthrough.GuidedTourManager.start(aiEnabled = appPreferences.hasGeminiKeyForUser(email))
                                },
                                onOpenWalkthrough = { showUserWalkthroughDialog = true },
                                onOpenIntroNote = { showIntroNoteDialog = true },
                                onAccountSwitched = {
                                    currentTab = MainTab.DASHBOARD
                                    currentSubScreen = SubScreen.NONE
                                }
                            )

                            MainTab.REPORTS -> ReportsScreen(viewModel = viewModel)
                        }
                    }
                }
            }

            // Sheets & Dialogs
            if (showGoogleAiOptInDialog) {
                AlertDialog(
                    onDismissRequest = { showGoogleAiOptInDialog = false },
                    icon = {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    },
                    title = {
                        Text("Add an AI API key", fontWeight = FontWeight.Bold)
                    },
                    text = {
                        Text(
                            "Yosan AI uses your own API key from Google Gemini, Anthropic Claude, OpenAI or Groq. Add a key in Settings > Finance > AI assistant to turn it on. Everything else works without it.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showGoogleAiOptInDialog = false
                                currentTab = MainTab.SETTINGS
                                autoOpenGeminiConfig = true
                            }
                        ) {
                            Text("Set AI API key")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showGoogleAiOptInDialog = false }
                        ) {
                            Text("Cancel")
                        }
                    }
                )
            }

            if (showAddSheet) {
                AddTransactionSheet(
                    viewModel = viewModel,
                    initialTab = addSheetTab,
                    preselectedLoan = preselectedLoanForRepay,
                    onDismiss = {
                        showAddSheet = false
                        preselectedLoanForRepay = null
                    }
                )
            }

            val allTransactionsList by viewModel.allTransactions.collectAsState()
            val activeDetailTx = remember(allTransactionsList, selectedTransactionForDetail) {
                allTransactionsList.find { it.id == selectedTransactionForDetail?.id } ?: selectedTransactionForDetail
            }

            if (activeDetailTx != null) {
                TransactionDetailSheet(
                    transaction = activeDetailTx,
                    viewModel = viewModel,
                    onDismiss = { selectedTransactionForDetail = null }
                )
            }

            smartRulePrompt?.let { prompt ->
                SmartRulePromptDialog(
                    prompt = prompt,
                    onAccept = { editedKeyword ->
                        viewModel.acceptSmartRule(prompt.copy(keyword = editedKeyword))
                    },
                    onDismiss = { viewModel.dismissSmartRule() }
                )
            }

            // Introduction & Welcome Note Dialog (shown on first launch, dismissable)
            if (showIntroNoteDialog) {
                IntroductionNoteDialog(
                    onGetStarted = {
                        appPreferences.setIntroNoteDismissedForUser(userProfile?.email, true)
                        showIntroNoteDialog = false
                    },
                    onOpenWalkthrough = {
                        appPreferences.setIntroNoteDismissedForUser(userProfile?.email, true)
                        showIntroNoteDialog = false
                        showUserWalkthroughDialog = true
                    },
                    onSkip = {
                        appPreferences.setIntroNoteDismissedForUser(userProfile?.email, true)
                        showIntroNoteDialog = false
                    }
                )
            }

            // In-App User Walkthrough Dialog (12 modules + Settings guide, reopenable)
            if (showUserWalkthroughDialog) {
                UserWalkthroughDialog(
                    onDismissRequest = { showUserWalkthroughDialog = false },
                    onCompleted = { dontShowAgain ->
                        if (dontShowAgain) {
                            appPreferences.setWalkthroughCompletedForUser(userProfile?.email, true)
                        }
                        showUserWalkthroughDialog = false
                    }
                )
            }
        }
    }
        // Drawn over the whole screen, outside the Scaffold, so neither its padding nor the tab bar
        // shifts or covers the chat; the chat handles the system bars and keyboard itself
        if (showAiChatSheet) {
            // Bound to the profile that is open now; another profile gets a fresh chat on its own database
            val aiEmail = userProfile?.email ?: appPreferences.lastUserEmail
            val aiKey = appPreferences.getGeminiApiKeyForUser(aiEmail)
            val aiUserKey = com.example.data.local.AppDatabase.getActiveUserKey()
            val agentChatViewModel: com.example.features.ai.agent.AgentChatViewModel = viewModel()
            LaunchedEffect(aiUserKey, aiKey) {
                if (aiKey.isBlank()) showAiChatSheet = false else agentChatViewModel.bind(aiUserKey, aiKey)
            }
            if (aiKey.isNotBlank()) {
                com.example.features.ai.agent.YosanAiChatScreen(
                    chatViewModel = agentChatViewModel,
                    onUndo = { actionId -> viewModel.undoAction(actionId) },
                    onDismiss = { showAiChatSheet = false },
                    providerLabel = com.example.features.ai.agent.AiKeyProvider.of(aiKey).label
                )
            }
        }

        // Voice-over: the guided tour's narration, or the title and text of a first-run spotlight step
        val spotlightStepForVoice = SpotlightTourManager.activeStep
        val voiceKey = guidedStop?.id ?: spotlightStepForVoice?.name
        if (voiceKey != null) {
            com.example.features.walkthrough.TourVoice(
                key = "$voiceKey#$tourVoiceReplay",
                text = guidedStop?.narration ?: spotlightStepForVoice?.let { "${it.title}. ${it.description}" },
                muted = tourVoiceMuted,
                paused = tourVoicePaused,
                onSpeakingChanged = { tourVoiceSpeaking = it },
                onAvailability = { tourVoiceAvailable = it },
                onBackgrounded = { tourVoicePaused = true }
            )
        }

        // Narrated guided tour
        if (guidedStop != null) {
            val tour = com.example.features.walkthrough.GuidedTourManager
            fun finishGuidedTour() {
                val email = userProfile?.email
                listOf("STATEMENTS", "DASHBOARD", "REPORTS", "SETTINGS").forEach { appPreferences.setSectionTourCompleted(it, email, true) }
                appPreferences.setProductTourCompletedForUser(email, true)
            }
            com.example.features.walkthrough.GuidedTourOverlay(
                stop = guidedStop,
                stopNumber = (tour.index ?: 0) + 1,
                stopCount = tour.stops.size,
                positionInSection = tour.positionInSection(),
                targetBounds = com.example.features.walkthrough.rememberTourHighlight(guidedStop),
                isPlaying = !tourVoicePaused && !tourVoiceMuted && tourVoiceSpeaking,
                isMuted = tourVoiceMuted,
                voiceAvailable = tourVoiceAvailable,
                onTogglePlay = {
                    // Pause stops the voice; Play reads the current line again from its start
                    if (tourVoiceSpeaking && !tourVoicePaused) {
                        tourVoicePaused = true
                    } else {
                        tourVoicePaused = false
                        tourVoiceReplay++
                    }
                },
                onToggleMute = {
                    tourVoiceMuted = !tourVoiceMuted
                    appPreferences.isTourVoiceMuted = tourVoiceMuted
                },
                onBack = { tour.back() },
                onNext = {
                    if ((tour.index ?: 0) + 1 >= tour.stops.size) {
                        finishGuidedTour()
                        currentTab = MainTab.DASHBOARD
                        currentSubScreen = SubScreen.NONE
                    }
                    tour.next()
                },
                onSkipSection = { tour.skipSection() },
                onExit = {
                    finishGuidedTour()
                    tour.exit()
                    currentTab = MainTab.DASHBOARD
                    currentSubScreen = SubScreen.NONE
                }
            )
        }

        // Interactive In-App Spotlight Product Tour (OnRent style - rendered at true window root level)
        if (guidedStop == null) SpotlightTourManager.activeStep?.let { tourStep ->
            val targetBounds = SpotlightTourManager.targetBoundsMap[tourStep]
            SpotlightTourOverlay(
                step = tourStep,
                targetBounds = targetBounds,
                onNext = {
                    when (tourStep) {
                        SpotlightStep.IMPORT_STATEMENT -> {
                            currentSubScreen = SubScreen.NONE
                            currentTab = MainTab.TRANSACTIONS
                            SpotlightTourManager.nextStep()
                        }
                        SpotlightStep.STATEMENTS_LEDGER -> {
                            SpotlightTourManager.nextStep()
                        }
                        SpotlightStep.STATEMENTS_FILTER -> {
                            currentSubScreen = SubScreen.IMPORT_STATEMENT
                            SpotlightTourManager.nextStep()
                        }
                        SpotlightStep.IMPORT_HISTORY -> {
                            appPreferences.setSectionTourCompleted("STATEMENTS", userProfile?.email, true)
                            SpotlightTourManager.dismissTour()
                            android.widget.Toast.makeText(context, "Statements tour completed! Explore other sections when you're ready.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        SpotlightStep.OFFICIAL_EXPENSES -> {
                            appPreferences.setSectionTourCompleted("OFFICIAL_EXPENSES", userProfile?.email, true)
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.DASHBOARD_CASHFLOW -> {
                            appPreferences.setSectionTourCompleted("DASHBOARD", userProfile?.email, true)
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.REPORTS_PDF -> {
                            appPreferences.setSectionTourCompleted("REPORTS", userProfile?.email, true)
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.SETTINGS_SECURITY -> {
                            appPreferences.setSectionTourCompleted("SETTINGS", userProfile?.email, true)
                            appPreferences.setProductTourCompletedForUser(userProfile?.email, true)
                            SpotlightTourManager.dismissTour()
                        }
                    }
                },
                onBack = {
                    when (tourStep) {
                        SpotlightStep.SETTINGS_SECURITY -> {
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.REPORTS_PDF -> {
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.DASHBOARD_CASHFLOW -> {
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.OFFICIAL_EXPENSES -> {
                            SpotlightTourManager.dismissTour()
                        }
                        SpotlightStep.IMPORT_HISTORY -> {
                            currentSubScreen = SubScreen.NONE
                            currentTab = MainTab.TRANSACTIONS
                            SpotlightTourManager.previousStep()
                        }
                        SpotlightStep.STATEMENTS_FILTER -> {
                            currentSubScreen = SubScreen.NONE
                            currentTab = MainTab.TRANSACTIONS
                            SpotlightTourManager.previousStep()
                        }
                        SpotlightStep.STATEMENTS_LEDGER -> {
                            currentSubScreen = SubScreen.IMPORT_STATEMENT
                            SpotlightTourManager.previousStep()
                        }
                        SpotlightStep.IMPORT_STATEMENT -> {
                            SpotlightTourManager.dismissTour()
                        }
                    }
                },
                onDismiss = {
                    when (tourStep) {
                        SpotlightStep.IMPORT_STATEMENT, SpotlightStep.STATEMENTS_LEDGER, SpotlightStep.STATEMENTS_FILTER, SpotlightStep.IMPORT_HISTORY -> {
                            appPreferences.setSectionTourCompleted("STATEMENTS", userProfile?.email, true)
                        }
                        SpotlightStep.OFFICIAL_EXPENSES -> {
                            appPreferences.setSectionTourCompleted("OFFICIAL_EXPENSES", userProfile?.email, true)
                        }
                        SpotlightStep.DASHBOARD_CASHFLOW -> {
                            appPreferences.setSectionTourCompleted("DASHBOARD", userProfile?.email, true)
                        }
                        SpotlightStep.REPORTS_PDF -> {
                            appPreferences.setSectionTourCompleted("REPORTS", userProfile?.email, true)
                        }
                        SpotlightStep.SETTINGS_SECURITY -> {
                            appPreferences.setSectionTourCompleted("SETTINGS", userProfile?.email, true)
                            appPreferences.setProductTourCompletedForUser(userProfile?.email, true)
                        }
                    }
                    SpotlightTourManager.dismissTour()
                }
            )
        }
    }
}
}
