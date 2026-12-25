package com.example.features.transactions

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.*
import com.example.features.auth.data.AuthRepository
import com.example.features.auth.GetUserProfileUseCase
import com.example.features.auth.UpdateUserProfileUseCase
import com.example.features.import.ImportPreviewResult
import com.example.features.lending.GetLoansUseCase
import com.example.features.lending.data.LendingRepository
import com.example.features.reports.*
import com.example.features.reports.data.ReportsRepository
import com.example.features.rules.CategorizationEngine
import com.example.features.rules.GetRulesUseCase
import com.example.features.rules.data.RulesRepository
import com.example.features.sync.ExcelTransactionRow
import com.example.features.sync.SyncConflict
import com.example.features.sync.SyncResult
import com.example.features.transactions.coordinator.*
import com.example.features.transactions.data.TransactionRepository
import com.example.repository.FinanceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class TransactionDraft(
    val tab: AddTab = AddTab.EXPENSE,
    val amountText: String = "",
    val description: String = "",
    val dateText: String = "",
    val categoryId: Long? = null,
    val selectedAccountId: Long? = null,
    val targetAccountId: Long? = null,
    val notes: String = "",
    val advanceId: String = "",
    val lendId: String = "",
    val borrowId: String = "",
    val personName: String = "",
    val personPhone: String = "",
    val expectedDate: String = "",
    val companyName: String = "",
    val companyCategory: String = "Travel",
    val paymentMethod: String = "UPI"
)

data class UndoSnackbarData(
    val message: String,
    val actionId: String
)

data class SmartRulePrompt(
    val keyword: String,
    val categoryId: Long?,
    val categoryName: String,
    val transactionType: TransactionType,
    val transactionDescription: String = ""
)

data class CompanyExpensePrompt(
    val transactionId: Long,
    val description: String,
    val amount: Double,
    val date: String,
    val isReimbursement: Boolean,
    val matchingExpenseId: Long? = null
)

data class AdvanceSummary(
    val advanceId: String,
    val inflowTransaction: TransactionEntity?,
    val totalReceived: Double,
    val totalSpent: Double,
    val remainingBalance: Double,
    val linkedTransactions: List<TransactionEntity>,
    val linkedCompanyExpenses: List<CompanyExpenseEntity>
) {
    val isFullySpent: Boolean get() = remainingBalance <= 0.0 && totalSpent > 0.0
    val progress: Float get() = if (totalReceived > 0) (totalSpent / totalReceived).toFloat().coerceIn(0f, 1f) else 0f
}

private data class FilterParams(
    val txs: List<TransactionEntity>,
    val query: String,
    val typeFilter: TransactionType?,
    val catFilter: String?,
    val accFilter: Long?
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class FinanceViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AppDatabase.getDatabase(application, viewModelScope)
    val repository = FinanceRepository(database)

    private val transactionRepository = TransactionRepository(database)
    private val lendingRepository = LendingRepository(database)
    private val rulesRepository = RulesRepository(database)
    private val reportsRepository = ReportsRepository(database)
    private val authRepository = AuthRepository(database)

    // Base Use Cases
    private val getTransactionsUseCase = GetTransactionsUseCase(transactionRepository)
    private val getAccountsUseCase = GetAccountsUseCase(transactionRepository)
    private val getCategoriesUseCase = GetCategoriesUseCase(transactionRepository)
    private val getLoansUseCase = GetLoansUseCase(lendingRepository)
    private val getRulesUseCase = GetRulesUseCase(rulesRepository)
    private val getCompanyExpensesUseCase = GetCompanyExpensesUseCase(reportsRepository)
    private val getUserProfileUseCase = GetUserProfileUseCase(authRepository)

    // Base Flows from DB
    val userProfile: StateFlow<UserProfileEntity?> = getUserProfileUseCase()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)

    val accounts: StateFlow<List<AccountEntity>> = getAccountsUseCase()
        .onEach { _isDataLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _isDataLoaded = MutableStateFlow(true)
    val isDataLoaded: StateFlow<Boolean> = _isDataLoaded.asStateFlow()

    val allTransactions: StateFlow<List<TransactionEntity>> = getTransactionsUseCase()
        .onEach { _isDataLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    init {
        viewModelScope.launch {
            userProfile.collect { profile ->
                if (profile != null) {
                    val userKey = com.example.data.local.AppDatabase.sanitizeUserKey(profile.email)
                    val appPrefs = com.example.utils.AppPreferences(getApplication())
                    _themeMode.value = appPrefs.getThemeModeForUser(userKey)
                    _isHapticFeedbackEnabled.value = appPrefs.isHapticFeedbackEnabledForUser(userKey)
                    _isFloatingEffectEnabled.value = appPrefs.isFloatingEffectEnabledForUser(userKey)
                    _refreshRateMode.value = appPrefs.getRefreshRateModeForUser(userKey)
                    try {
                        com.example.utils.AdaptiveRefreshRateManager.setMode(
                            com.example.utils.RefreshRateMode.valueOf(_refreshRateMode.value)
                        )
                    } catch (_: Throwable) {
                        com.example.utils.AdaptiveRefreshRateManager.setMode(com.example.utils.RefreshRateMode.ADAPTIVE)
                    }
                    _appLockTimeoutSeconds.value = appPrefs.getAppLockTimeoutForUser(userKey)
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val accList = database.accountDao().getAllAccountsList()
                val cashAccounts = accList.filter { it.accountType == com.example.data.local.entity.AccountType.CASH }
                if (cashAccounts.size > 1) {
                    val primaryCash = cashAccounts.first()
                    for (i in 1 until cashAccounts.size) {
                        val dup = cashAccounts[i]
                        val dupTxs = database.transactionDao().getTransactionsByAccountList(dup.id)
                        dupTxs.forEach { tx ->
                            database.transactionDao().updateTransaction(tx.copy(accountId = primaryCash.id))
                        }
                        database.accountDao().deleteAccount(dup.id)
                    }
                } else if (cashAccounts.isEmpty()) {
                    val cashAccount = com.example.data.local.entity.AccountEntity(
                        accountName = "Cash in Hand",
                        bankName = "Hand Cash",
                        accountNumberMasked = "CASH-001",
                        accountType = com.example.data.local.entity.AccountType.CASH,
                        openingBalance = 0.0,
                        currentBalance = 0.0,
                        isDefault = true
                    )
                    database.accountDao().insertAccount(cashAccount)
                }

                // If only cash exists or no account is default, ensure Cash is marked default
                val updatedAccs = database.accountDao().getAllAccountsList()
                if (updatedAccs.isNotEmpty() && updatedAccs.none { it.isDefault }) {
                    val defaultAcc = updatedAccs.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH } ?: updatedAccs.first()
                    database.accountDao().updateAccount(defaultAcc.copy(isDefault = true))
                }
            } catch (e: Exception) { android.util.Log.w("YosanDB", "Operation non-fatal failure", e) }
        }
    }

    // UI Message
    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    fun showMessage(msg: String) { _uiMessage.value = msg }
    fun dismissMessage() { _uiMessage.value = null }

    private val coroutineExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
        if (throwable !is kotlinx.coroutines.CancellationException) {
            android.util.Log.e("FinanceViewModel", "Unhandled coroutine exception", throwable)
            showMessage("Error: ${throwable.localizedMessage ?: "Unexpected error"}")
        }
    }

    fun launchSafe(
        context: kotlin.coroutines.CoroutineContext = kotlinx.coroutines.Dispatchers.IO,
        block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit
    ): kotlinx.coroutines.Job {
        return viewModelScope.launch(context + coroutineExceptionHandler) {
            block()
        }
    }

    // Privacy Mode (Hide Financial Values)
    private val _isAmountTemporarilyRevealed = MutableStateFlow(false)
    val isAmountTemporarilyRevealed = _isAmountTemporarilyRevealed.asStateFlow()
    private var revealJob: Job? = null

    fun revealAmountsTemporarily() {
        val timeout = userProfile.value?.blurTimeoutSeconds ?: 5
        revealJob?.cancel()
        _isAmountTemporarilyRevealed.value = true
        revealJob = viewModelScope.launch {
            delay(timeout * 1000L)
            _isAmountTemporarilyRevealed.value = false
        }
    }

    fun toggleAmountReveal() {
        if (_isAmountTemporarilyRevealed.value) {
            revealJob?.cancel()
            _isAmountTemporarilyRevealed.value = false
        } else {
            revealAmountsTemporarily()
        }
    }

    fun updatePrivacyBlurPreference(enabled: Boolean, timeoutSeconds: Int) {
        launchSafe {
            database.userProfileDao().updatePrivacyBlurPreference(enabled, timeoutSeconds)
        }
    }

    private fun getActiveUserKey(): String {
        val email = userProfile.value?.email
        if (!email.isNullOrBlank()) {
            return com.example.data.local.AppDatabase.sanitizeUserKey(email)
        }
        return com.example.data.local.AppDatabase.getActiveUserKey()
    }

    fun completeOnboarding(themeMode: String = "SYSTEM", privacyBlurEnabled: Boolean = true, timeoutSeconds: Int = 5) {
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setOnboardingCompletedForUser(userKey, true)
            if (!email.isNullOrBlank()) {
                appPrefs.setOnboardingCompletedForUser(email, true)
            }
            appPrefs.setThemeModeForUser(userKey, themeMode)
            if (!email.isNullOrBlank()) {
                appPrefs.setThemeModeForUser(email, themeMode)
            }
            _themeMode.value = themeMode
            val isDarkBool = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> null
            }
            if (isDarkBool != null) {
                appPrefs.setDarkModeForUser(userKey, isDarkBool)
                if (!email.isNullOrBlank()) {
                    appPrefs.setDarkModeForUser(email, isDarkBool)
                }
            }
            val current = userProfile.value ?: UserProfileEntity(id = 1)
            val updated = current.copy(
                isDarkMode = isDarkBool ?: false,
                isPrivacyBlurEnabled = privacyBlurEnabled,
                blurTimeoutSeconds = timeoutSeconds,
                isOnboardingCompleted = true
            )
            database.userProfileDao().insertOrUpdateProfile(updated)
            database.userProfileDao().updateOnboardingCompleted(true)
            appPrefs.setAppLockTimeoutForUser(userKey, timeoutSeconds)
            if (!email.isNullOrBlank()) {
                appPrefs.setAppLockTimeoutForUser(email, timeoutSeconds)
            }
        }
    }

    fun completeOnboarding(isDarkMode: Boolean, privacyBlurEnabled: Boolean, timeoutSeconds: Int) {
        completeOnboarding(if (isDarkMode) "DARK" else "LIGHT", privacyBlurEnabled, timeoutSeconds)
    }

    fun resetOnboarding() {
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setOnboardingCompletedForUser(userKey, false)
            if (!email.isNullOrBlank()) {
                appPrefs.setOnboardingCompletedForUser(email, false)
            }
            database.userProfileDao().updateOnboardingCompleted(false)
        }
    }

    fun updateUserProfile(name: String, currencySymbol: String, email: String? = null) {
        launchSafe {
            val current = userProfile.value ?: UserProfileEntity(id = 1, name = name, email = email ?: "", currencySymbol = currencySymbol)
            repository.updateProfile(current.copy(name = name, currencySymbol = currencySymbol, email = email ?: current.email))
        }
    }

    fun toggleDarkMode(isDark: Boolean) {
        launchSafe {
            val mode = if (isDark) "DARK" else "LIGHT"
            setThemeMode(mode)
        }
    }

    private val _themeMode = MutableStateFlow(
        com.example.utils.AppPreferences(application).getThemeModeForUser(com.example.data.local.AppDatabase.getActiveUserKey())
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    fun setThemeMode(mode: String) {
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setThemeModeForUser(userKey, mode)
            if (!email.isNullOrBlank()) {
                appPrefs.setThemeModeForUser(email, mode)
            }
            _themeMode.value = mode
            val isDark = when (mode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> {
                    val isSystemDark = (getApplication<Application>().resources.configuration.uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
                    isSystemDark
                }
            }
            appPrefs.setDarkModeForUser(userKey, isDark)
            if (!email.isNullOrBlank()) {
                appPrefs.setDarkModeForUser(email, isDark)
            }
            repository.updateThemePreference(isDark)
        }
    }

    // App Lock Auto-lock Timeout StateFlow
    private val _appLockTimeoutSeconds = MutableStateFlow(
        com.example.utils.AppPreferences(application).getAppLockTimeoutForUser(com.example.data.local.AppDatabase.getActiveUserKey())
    )
    val appLockTimeoutSeconds: StateFlow<Int> = _appLockTimeoutSeconds.asStateFlow()

    fun setBiometricLock(enabled: Boolean) {
        launchSafe {
            val email = userProfile.value?.email
            val userKey = getActiveUserKey()
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setBiometricEnabledForUser(userKey, enabled)
            if (!email.isNullOrBlank()) {
                appPrefs.setBiometricEnabledForUser(email, enabled)
            }
            repository.updateBiometricPreference(enabled)
            showMessage(if (enabled) "App Lock enabled" else "App Lock disabled")
        }
    }

    fun setAppLockTimeout(seconds: Int) {
        _appLockTimeoutSeconds.value = seconds
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setAppLockTimeoutForUser(userKey, seconds)
            if (!email.isNullOrBlank()) {
                appPrefs.setAppLockTimeoutForUser(email, seconds)
            }
            val label = when (seconds) {
                0 -> "Immediately"
                30 -> "After 30 seconds"
                60 -> "After 1 minute"
                300 -> "After 5 minutes"
                else -> "After $seconds seconds"
            }
            showMessage("Auto-lock set to $label")
        }
    }

    fun setExternalIntentActive(active: Boolean) {
        com.example.utils.AppPreferences(getApplication()).isExternalIntentActive = active
    }

    private val _isHapticFeedbackEnabled = MutableStateFlow(
        com.example.utils.AppPreferences(application).isHapticFeedbackEnabledForUser(com.example.data.local.AppDatabase.getActiveUserKey())
    )
    val isHapticFeedbackEnabled: StateFlow<Boolean> = _isHapticFeedbackEnabled.asStateFlow()

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        _isHapticFeedbackEnabled.value = enabled
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setHapticFeedbackEnabledForUser(userKey, enabled)
            if (!email.isNullOrBlank()) {
                appPrefs.setHapticFeedbackEnabledForUser(email, enabled)
            }
            showMessage(if (enabled) "Haptic feedback enabled" else "Haptic feedback disabled")
        }
    }

    private val _isFloatingEffectEnabled = MutableStateFlow(
        com.example.utils.AppPreferences(application).isFloatingEffectEnabledForUser(com.example.data.local.AppDatabase.getActiveUserKey())
    )
    val isFloatingEffectEnabled: StateFlow<Boolean> = _isFloatingEffectEnabled.asStateFlow()

    fun setFloatingEffectEnabled(enabled: Boolean) {
        _isFloatingEffectEnabled.value = enabled
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setFloatingEffectEnabledForUser(userKey, enabled)
            if (!email.isNullOrBlank()) {
                appPrefs.setFloatingEffectEnabledForUser(email, enabled)
            }
            showMessage(if (enabled) "Floating depth effect enabled" else "Floating depth effect disabled")
        }
    }

    private val _refreshRateMode = MutableStateFlow(
        com.example.utils.AppPreferences(application).getRefreshRateModeForUser(com.example.data.local.AppDatabase.getActiveUserKey())
    )
    val refreshRateMode: StateFlow<String> = _refreshRateMode.asStateFlow()

    fun setRefreshRateMode(mode: String) {
        _refreshRateMode.value = mode
        launchSafe {
            val userKey = getActiveUserKey()
            val email = userProfile.value?.email
            val appPrefs = com.example.utils.AppPreferences(getApplication())
            appPrefs.setRefreshRateModeForUser(userKey, mode)
            if (!email.isNullOrBlank()) {
                appPrefs.setRefreshRateModeForUser(email, mode)
            }
            val targetEnum = try {
                com.example.utils.RefreshRateMode.valueOf(mode)
            } catch (_: Throwable) {
                com.example.utils.RefreshRateMode.ADAPTIVE
            }
            com.example.utils.AdaptiveRefreshRateManager.setMode(targetEnum)
            showMessage("Refresh rate set to ${targetEnum.displayName}")
        }
    }

    fun updateDashboardCardsConfig(config: String) {
        launchSafe {
            repository.updateDashboardCardsConfig(config)
        }
    }

    // Domain Coordinators
    private val undoCoordinator: UndoCoordinator = UndoCoordinator(
        database = database,
        repository = repository,
        scope = viewModelScope,
        showMessage = ::showMessage,
        appPreferences = com.example.utils.AppPreferences(getApplication()),
        onUndone = { actionType ->
            // Claims for transactions filed again under the old keyword are logged by the scan
            if (actionType == UndoCoordinator.CHANGE_OFFICIAL_KEYWORD) companyExpenseCoordinator.scanForCompanyExpenses()
        }
    )

    private val categoryRuleCoordinator: CategoryRuleCoordinator = CategoryRuleCoordinator(
        database = database,
        repository = repository,
        scope = viewModelScope,
        getCategoriesUseCase = getCategoriesUseCase,
        getRulesUseCase = getRulesUseCase,
        undoCoordinator = undoCoordinator,
        showMessage = ::showMessage
    )

    private val companyExpenseCoordinator: CompanyExpenseCoordinator = CompanyExpenseCoordinator(
        database = database,
        repository = repository,
        scope = viewModelScope,
        getCompanyExpensesUseCase = getCompanyExpensesUseCase,
        showMessage = ::showMessage,
        appPreferences = com.example.utils.AppPreferences(getApplication()),
        undoCoordinator = undoCoordinator
    )

    private val advanceCoordinator: AdvanceCoordinator = AdvanceCoordinator(
        database = database,
        repository = repository,
        scope = viewModelScope,
        allTransactionsFlow = allTransactions,
        companyExpensesFlow = companyExpenseCoordinator.companyExpenses,
        showMessage = ::showMessage,
        undoCoordinator = undoCoordinator
    )

    private val lendingCoordinator: LendingCoordinator = LendingCoordinator(
        database = database,
        repository = repository,
        scope = viewModelScope,
        getLoansUseCase = getLoansUseCase,
        allTransactionsFlow = allTransactions,
        accountsFlow = accounts,
        showMessage = ::showMessage,
        undoCoordinator = undoCoordinator
    )

    private var autoBackupJob: Job? = null
    fun triggerAutoBackup() {
        autoBackupJob?.cancel()
        autoBackupJob = viewModelScope.launch(Dispatchers.IO) {
            delay(3500L)
            try {
                if (com.example.features.sync.SyncManager.isRestoring ||
                    System.currentTimeMillis() - com.example.features.sync.SyncManager.lastRestoredTimeMs < 10000L
                ) {
                    return@launch
                }
                val tokenManager = com.example.utils.SecureTokenManager(getApplication())
                val isDriveConnected = !tokenManager.getDriveAccessToken().isNullOrBlank()
                val isLiveSync = tokenManager.isLiveSyncEnabled()
                if (isDriveConnected && isLiveSync) {
                    val syncManager = com.example.features.sync.SyncManager(getApplication(), database, tokenManager)
                    if (syncManager.isOnline()) {
                        android.util.Log.d("FinanceViewModel", "Live Sync: auto-backing up to Google Drive...")
                        syncManager.triggerSync()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("FinanceViewModel", "Auto-backup failed: ${e.message}")
            }
        }
    }

    private val statementImportCoordinator: StatementImportCoordinator = StatementImportCoordinator(
        database = database,
        repository = repository,
        transactionRepository = transactionRepository,
        scope = viewModelScope,
        allTransactionsFlow = allTransactions,
        showMessage = ::showMessage,
        onImportSuccess = {
            companyExpenseCoordinator.scanForCompanyExpenses()
            triggerAutoBackup()
        },
        undoCoordinator = undoCoordinator
    )

    private val transactionCoordinator: TransactionCoordinator = TransactionCoordinator(
        database = database,
        repository = repository,
        transactionRepository = transactionRepository,
        scope = viewModelScope,
        undoCoordinator = undoCoordinator,
        allTransactionsFlow = allTransactions,
        accountsFlow = accounts,
        showMessage = ::showMessage,
        onTransactionMutated = {
            companyExpenseCoordinator.scanForCompanyExpenses()
            triggerAutoBackup()
        },
        onSmartRuleSuggested = { prompt -> categoryRuleCoordinator.setSmartRulePrompt(prompt) },
        onAllDataCleared = { onComplete ->
            statementImportCoordinator.clearImportPreview()
            _isAmountTemporarilyRevealed.value = false
            companyExpenseCoordinator.clearPrompts()
            categoryRuleCoordinator.dismissSmartRule()
            clearFilters()
            triggerAutoBackup()
            onComplete?.invoke()
        }
    )

    private val excelSyncCoordinator: ExcelSyncCoordinator = ExcelSyncCoordinator(
        database = database,
        transactionRepository = transactionRepository,
        scope = viewModelScope,
        showMessage = ::showMessage,
        onSyncFinished = {
            companyExpenseCoordinator.scanForCompanyExpenses()
            triggerAutoBackup()
        }
    )

    // Exposed Flows from Coordinators
    val categories: StateFlow<List<CategoryEntity>> = categoryRuleCoordinator.categories
    val rules: StateFlow<List<CategorizationRuleEntity>> = categoryRuleCoordinator.rules
    val smartRulePrompt: StateFlow<SmartRulePrompt?> = categoryRuleCoordinator.smartRulePrompt

    val loans: StateFlow<List<LoanEntity>> = lendingCoordinator.loans
    val personLendingSummaries: StateFlow<List<PersonLendingSummary>> = lendingCoordinator.personLendingSummaries

    val companyExpenses: StateFlow<List<CompanyExpenseEntity>> = companyExpenseCoordinator.companyExpenses
    val companyExpensePrompt: StateFlow<CompanyExpensePrompt?> = companyExpenseCoordinator.companyExpensePrompt
    val pendingCompanyExpenses: StateFlow<List<CompanyExpensePrompt>> = companyExpenseCoordinator.pendingCompanyExpenses

    val advanceSummaries: StateFlow<List<AdvanceSummary>> = advanceCoordinator.advanceSummaries

    val undoHistory: StateFlow<List<UndoHistoryEntity>> = undoCoordinator.undoHistory
    val undoSnackbarEvent: SharedFlow<UndoSnackbarData> = undoCoordinator.undoSnackbarEvent

    val importPreview: StateFlow<ImportPreviewResult?> = statementImportCoordinator.importPreview
    val isImporting: StateFlow<Boolean> = statementImportCoordinator.isImporting
    val isPasswordPromptRequired: StateFlow<Boolean> = statementImportCoordinator.isPasswordPromptRequired
    val statementImports: StateFlow<List<StatementImportEntity>> = database.statementImportDao().getAllImports()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedExcelUri: StateFlow<String?> = excelSyncCoordinator.selectedExcelUri
    val selectedExcelFileName: StateFlow<String?> = excelSyncCoordinator.selectedExcelFileName
    val lastSyncTime: StateFlow<Long?> = excelSyncCoordinator.lastSyncTime
    val syncStatus: StateFlow<String> = excelSyncCoordinator.syncStatus
    val isSyncing: StateFlow<Boolean> = excelSyncCoordinator.isSyncing
    val lastSyncResult: StateFlow<SyncResult?> = excelSyncCoordinator.lastSyncResult
    val activeConflicts: StateFlow<List<SyncConflict>> = excelSyncCoordinator.activeConflicts
    val excelPreviewRows: StateFlow<List<ExcelTransactionRow>> = excelSyncCoordinator.excelPreviewRows

    // Derived Financial Analytics
    val dashboardSummary: StateFlow<DashboardSummary> = combine(
        allTransactions,
        loans,
        companyExpenses,
        accounts
    ) { txs, lns, compExp, accs ->
        FinancialCalculationService.calculateSummary(txs, lns, compExp, accs)
    }.flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DashboardSummary())

    val categoryBreakdown: StateFlow<List<CategoryExpenseItem>> = combine(
        allTransactions,
        categories
    ) { txs, cats ->
        FinancialCalculationService.calculateCategoryExpenseBreakdown(txs, cats)
    }.flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val categoryIncomeBreakdown: StateFlow<List<CategoryExpenseItem>> = combine(
        allTransactions,
        categories
    ) { txs, cats ->
        FinancialCalculationService.calculateCategoryIncomeBreakdown(txs, cats)
    }.flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val monthlyTrends: StateFlow<List<MonthlyTrendItem>> = allTransactions.map { txs ->
        FinancialCalculationService.calculateMonthlyTrends(txs)
    }.flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val financialInsights: StateFlow<List<FinancialInsight>> = combine(
        dashboardSummary,
        categoryBreakdown,
        monthlyTrends
    ) { summary, breakdown, trends ->
        val budgetPrefs = com.example.utils.BudgetPreferences(getApplication())
        val monthlyBudget = budgetPrefs.monthlyBudget
        val catBudgets = budgetPrefs.getAllCategoryBudgets()
        FinancialCalculationService.generateInsights(summary, breakdown, trends, monthlyBudget, catBudgets)
    }.flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val allBudgets: StateFlow<List<BudgetEntity>> = repository.allBudgets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _selectedBudgetMonth = MutableStateFlow(
        java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
    )
    val selectedBudgetMonth: StateFlow<String> = _selectedBudgetMonth.asStateFlow()

    fun setBudgetMonth(monthYear: String) {
        _selectedBudgetMonth.value = monthYear
    }

    val monthlyBudgetOverview: StateFlow<MonthlyBudgetOverview> = combine(
        selectedBudgetMonth,
        allBudgets,
        allTransactions,
        categories
    ) { month, budgets, txs, cats ->
        FinancialCalculationService.computeMonthlyBudgetOverview(month, budgets, txs, cats)
    }.flowOn(Dispatchers.Default)
    .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000L),
        MonthlyBudgetOverview("", 0.0, 0.0, 0.0, 0f, 0.0, 0, emptyList())
    )

    fun setOrUpdateBudget(
        categoryId: Long,
        subcategoryId: Long?,
        monthYear: String,
        amount: Double,
        alertThreshold: Int = 80,
        isRollover: Boolean = false
    ) {
        viewModelScope.launch {
            val existing = repository.getBudget(categoryId, subcategoryId, monthYear)
            val budget = existing?.copy(
                budgetAmount = amount,
                alertThresholdPercent = alertThreshold,
                isRolloverEnabled = isRollover,
                updatedAt = System.currentTimeMillis()
            ) ?: BudgetEntity(
                categoryId = categoryId,
                subcategoryId = subcategoryId,
                monthYear = monthYear,
                budgetAmount = amount,
                alertThresholdPercent = alertThreshold,
                isRolloverEnabled = isRollover
            )
            repository.insertBudget(budget)
            showMessage("Budget saved successfully")
        }
    }

    fun deleteBudget(id: Long) {
        viewModelScope.launch {
            val before = database.budgetDao().getAllBudgetsList().firstOrNull { it.id == id }
            repository.deleteBudget(id)
            if (before != null) {
                undoCoordinator.recordUndoAction(
                    actionType = UndoCoordinator.DELETE_RECORDS,
                    description = "Removed budget target",
                    snapshotJson = com.example.utils.DeletedRecords.wrap(com.example.utils.DeletedRecords(budgets = listOf(before)))
                )
            }
            showMessage("Budget target removed")
        }
    }

    // Two-Step Verification for Staged Financial Messages
    val pendingTransactions: StateFlow<List<PendingTransactionEntity>> = database.pendingTransactionDao()
        .getPendingTransactionsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val pendingCount: StateFlow<Int> = database.pendingTransactionDao()
        .getPendingCountFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), 0)

    fun approvePendingTransaction(
        pending: PendingTransactionEntity,
        accountId: Long? = null,
        categoryId: Long? = null,
        categoryName: String? = null,
        subcategoryId: Long? = null,
        subcategoryName: String? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val finalAccountId = accountId ?: pending.accountId
            val finalCatId = if (categoryName != null) categoryId else pending.categoryId
            val finalCatName = categoryName ?: pending.categoryName
            val finalSubcatId = if (categoryName != null) subcategoryId else pending.subcategoryId
            val finalSubcatName = if (categoryName != null) subcategoryName else pending.subcategoryName
            val isCatAssigned = finalCatId != null && !finalCatName.equals("Uncategorized", ignoreCase = true)

            val debit = if (pending.transactionType == TransactionType.EXPENSE) pending.amount else 0.0
            val credit = if (pending.transactionType == TransactionType.INCOME) pending.amount else 0.0
            // The picked category decides the type (e.g. Borrow -> BORROWING), as it does on a transaction
            val resolvedType = approvedType(pending, if (isCatAssigned) finalCatId else null, finalCatName)

            val tx = TransactionEntity(
                accountId = finalAccountId,
                transactionDate = pending.transactionDate,
                description = pending.description,
                debitAmount = debit,
                creditAmount = credit,
                amount = pending.amount,
                transactionType = resolvedType,
                categoryId = finalCatId,
                categoryName = finalCatName,
                subcategoryId = if (isCatAssigned) finalSubcatId else null,
                subcategoryName = if (isCatAssigned) finalSubcatName else null,
                source = pending.source,
                notes = if (!pending.referenceNumber.isNullOrBlank()) "Ref: ${pending.referenceNumber}" else "",
                referenceNumber = pending.referenceNumber ?: "",
                balanceAfterTransaction = pending.runningBalance,
                isManual = false,
                isCategorized = isCatAssigned,
                categorizationConfidence = if (isCatAssigned) 1.0f else 0.0f
            )

            repository.insertTransaction(tx)
            database.pendingTransactionDao().updateStatus(pending.id, PendingStatus.APPROVED)
            showMessage("Transaction of ₹${pending.amount.toInt()} approved and added to statement")
            companyExpenseCoordinator.scanForCompanyExpenses()
            triggerAutoBackup()
        }
    }

    fun dismissPendingTransaction(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            database.pendingTransactionDao().updateStatus(id, PendingStatus.DISMISSED)
            showMessage("Transaction dismissed")
        }
    }

    /** Type for an approved SMS/notification row filed under category [categoryId] / [categoryName]. */
    private suspend fun approvedType(pending: PendingTransactionEntity, categoryId: Long?, categoryName: String): TransactionType {
        if (pending.transactionType != TransactionType.INCOME && pending.transactionType != TransactionType.EXPENSE) return pending.transactionType
        val category = categoryId?.let { database.categoryDao().getCategoryById(it) }
            ?: categoryName.takeIf { categoryId != null }?.let { database.categoryDao().getCategoryByName(it) }
        val root = category?.parentCategoryId?.let { database.categoryDao().getCategoryById(it) } ?: category
        return com.example.features.transactions.coordinator.CategoryTransactionType.resolve(
            root, isCredit = pending.transactionType == TransactionType.INCOME
        )
    }

    /** Dismisses [ids] in one go, e.g. the duplicates found by "Delete all duplicates". */
    fun dismissPendingTransactions(ids: List<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.withTransaction {
                ids.chunked(500).forEach { database.pendingTransactionDao().dismissAll(it) }
            }
            showMessage("${ids.size} duplicate detected transactions removed")
        }
    }

    /** Approves [items]; [accountOverride] files them all under that account instead of the detected one. */
    fun approveAllPendingTransactions(items: List<PendingTransactionEntity>, accountOverride: Long? = null) {
        if (items.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val approved = items.map { pending ->
                val debit = if (pending.transactionType == TransactionType.EXPENSE) pending.amount else 0.0
                val credit = if (pending.transactionType == TransactionType.INCOME) pending.amount else 0.0
                val isCatAssigned = pending.categoryId != null && !pending.categoryName.equals("Uncategorized", ignoreCase = true)

                TransactionEntity(
                    accountId = accountOverride ?: pending.accountId,
                    transactionDate = pending.transactionDate,
                    description = pending.description,
                    debitAmount = debit,
                    creditAmount = credit,
                    amount = pending.amount,
                    transactionType = approvedType(pending, if (isCatAssigned) pending.categoryId else null, pending.categoryName),
                    categoryId = if (isCatAssigned) pending.categoryId else null,
                    categoryName = if (isCatAssigned) pending.categoryName else "Uncategorized",
                    subcategoryId = if (isCatAssigned) pending.subcategoryId else null,
                    subcategoryName = if (isCatAssigned) pending.subcategoryName else null,
                    source = pending.source,
                    notes = if (!pending.referenceNumber.isNullOrBlank()) "Ref: ${pending.referenceNumber}" else "",
                    referenceNumber = pending.referenceNumber ?: "",
                    balanceAfterTransaction = pending.runningBalance,
                    isManual = false,
                    isCategorized = isCatAssigned,
                    categorizationConfidence = if (isCatAssigned) 1.0f else 0.0f
                )
            }
            database.withTransaction {
                repository.insertTransactions(approved)
                items.map { it.id }.chunked(500).forEach { database.pendingTransactionDao().approveAll(it) }
            }
            showMessage("${items.size} transactions approved and added to statement")
            companyExpenseCoordinator.scanForCompanyExpenses()
            triggerAutoBackup()
        }
    }

    fun copyBudgetsFromPreviousMonth(targetMonth: String) {
        viewModelScope.launch {
            try {
                val parts = targetMonth.split("-")
                val year = parts[0].toInt()
                val month = parts[1].toInt()
                val prevCal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.YEAR, year)
                    set(java.util.Calendar.MONTH, month - 2)
                }
                val prevMonth = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(prevCal.time)
                val prevBudgets = repository.getBudgetsForMonthList(prevMonth)
                if (prevBudgets.isEmpty()) {
                    showMessage("No budget targets found in $prevMonth to copy")
                    return@launch
                }
                var copiedCount = 0
                prevBudgets.forEach { pb ->
                    val existing = repository.getBudget(pb.categoryId, pb.subcategoryId, targetMonth)
                    if (existing == null) {
                        repository.insertBudget(
                            pb.copy(
                                id = 0,
                                monthYear = targetMonth,
                                createdAt = System.currentTimeMillis(),
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        copiedCount++
                    }
                }
                showMessage("Copied $copiedCount budget target(s) from $prevMonth")
            } catch (e: Exception) {
                showMessage("Failed to copy budgets: ${e.message}")
            }
        }
    }

    fun setMonthlyBudget(amount: Double) {
        val budgetPrefs = com.example.utils.BudgetPreferences(getApplication())
        budgetPrefs.monthlyBudget = amount
    }

    fun setCategoryBudget(categoryName: String, amount: Double) {
        val budgetPrefs = com.example.utils.BudgetPreferences(getApplication())
        budgetPrefs.setCategoryBudget(categoryName, amount)
    }

    fun getMonthlyBudget(): Double {
        return com.example.utils.BudgetPreferences(getApplication()).monthlyBudget
    }

    // UI Search & Filters
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedTypeFilter = MutableStateFlow<TransactionType?>(null)
    val selectedTypeFilter: StateFlow<TransactionType?> = _selectedTypeFilter.asStateFlow()

    private val _selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedCategoryFilter: StateFlow<String?> = _selectedCategoryFilter.asStateFlow()

    private val _selectedAccountFilter = MutableStateFlow<Long?>(null)
    val selectedAccountFilter: StateFlow<Long?> = _selectedAccountFilter.asStateFlow()

    private val _selectedMonthFilter = MutableStateFlow<String?>(null)
    val selectedMonthFilter: StateFlow<String?> = _selectedMonthFilter.asStateFlow()

    var addTransactionDraft by mutableStateOf(TransactionDraft())
        private set

    fun updateAddTransactionDraft(draft: TransactionDraft) {
        addTransactionDraft = draft
    }

    fun clearAddTransactionDraft() {
        addTransactionDraft = TransactionDraft()
    }

    fun isCashTransaction(tx: TransactionEntity): Boolean {
        val cashAcc = accounts.value.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
        if (cashAcc != null && tx.accountId == cashAcc.id) return true
        val txAcc = accounts.value.firstOrNull { it.id == tx.accountId }
        if (txAcc?.accountType == com.example.data.local.entity.AccountType.CASH) return true
        if (tx.source.equals("CASH", ignoreCase = true) || 
            tx.source.equals("MANUAL_CASH", ignoreCase = true)) return true
        return false
    }

    val filteredTransactions: StateFlow<List<TransactionEntity>> = combine(
        allTransactions,
        searchQuery,
        selectedTypeFilter,
        selectedCategoryFilter,
        selectedAccountFilter
    ) { txs, query, typeFilter, catFilter, accFilter ->
        FilterParams(txs, query, typeFilter, catFilter, accFilter)
    }.combine(selectedMonthFilter) { params, monthFilter ->
        val cashAcc = accounts.value.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
        val isFilteringCash = params.accFilter != null && (params.accFilter == -999L || (cashAcc != null && params.accFilter == cashAcc.id))
        params.txs.filter { tx ->
            val matchesQuery = params.query.isBlank() ||
                    tx.description.contains(params.query, ignoreCase = true) ||
                    tx.categoryName.contains(params.query, ignoreCase = true) ||
                    tx.referenceNumber.contains(params.query, ignoreCase = true) ||
                    (tx.advanceId != null && tx.advanceId.contains(params.query, ignoreCase = true))
            val matchesType = params.typeFilter == null || tx.transactionType == params.typeFilter
            val matchesCat = when {
                params.catFilter == null -> true
                params.catFilter.equals("Uncategorized", ignoreCase = true) -> {
                    tx.categoryName.isNullOrBlank() ||
                    tx.categoryName.equals("Uncategorized", ignoreCase = true) ||
                    tx.categoryId == null
                }
                else -> {
                    tx.categoryName.split(",")
                        .any { it.trim().equals(params.catFilter, ignoreCase = true) } ||
                    (!tx.subcategoryName.isNullOrBlank() && tx.subcategoryName.equals(params.catFilter, ignoreCase = true))
                }
            }
            val matchesAcc = if (isFilteringCash) {
                isCashTransaction(tx)
            } else {
                params.accFilter == null || tx.accountId == params.accFilter
            }
            val matchesMonth = monthFilter == null || tx.transactionDate.startsWith(monthFilter)
            matchesQuery && matchesType && matchesCat && matchesAcc && matchesMonth
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) { _searchQuery.value = query }
    fun setTypeFilter(type: TransactionType?) { _selectedTypeFilter.value = type }
    fun setCategoryFilter(category: String?) { _selectedCategoryFilter.value = category }
    fun setAccountFilter(accountId: Long?) { _selectedAccountFilter.value = accountId }
    fun setMonthFilter(month: String?) { _selectedMonthFilter.value = month }
    fun clearFilters() {
        _searchQuery.value = ""
        _selectedTypeFilter.value = null
        _selectedCategoryFilter.value = null
        _selectedAccountFilter.value = null
        _selectedMonthFilter.value = null
    }

    // Consolidated Sequential Initialization
    init {
        viewModelScope.launch {
            userProfile.collect { profile ->
                if (profile != null) {
                    val userKey = com.example.data.local.AppDatabase.sanitizeUserKey(profile.email)
                    val appPrefs = com.example.utils.AppPreferences(getApplication())
                    _themeMode.value = appPrefs.getThemeModeForUser(userKey)
                    _isHapticFeedbackEnabled.value = appPrefs.isHapticFeedbackEnabledForUser(userKey)
                    _isFloatingEffectEnabled.value = appPrefs.isFloatingEffectEnabledForUser(userKey)
                    _refreshRateMode.value = appPrefs.getRefreshRateModeForUser(userKey)
                    try {
                        com.example.utils.AdaptiveRefreshRateManager.setMode(
                            com.example.utils.RefreshRateMode.valueOf(_refreshRateMode.value)
                        )
                    } catch (_: Throwable) {
                        com.example.utils.AdaptiveRefreshRateManager.setMode(com.example.utils.RefreshRateMode.ADAPTIVE)
                    }
                    _appLockTimeoutSeconds.value = appPrefs.getAppLockTimeoutForUser(userKey)
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Yield coroutine to let initial UI frame render smoothly without blocking
                yield()

                excelSyncCoordinator.loadSyncMetadata()

                // Clean up all predefined system categories as requested
                database.categoryDao().deleteSystemCategories()

                val existingCats = database.categoryDao().getAllCategoriesList()
                val seenCats = mutableMapOf<String, CategoryEntity>()
                val duplicateCats = mutableListOf<Pair<CategoryEntity, CategoryEntity>>()
                for (cat in existingCats) {
                    // Subcategories may legitimately share a name under different parents
                    val key = "${cat.name.trim().lowercase()}_${cat.type}_${cat.parentCategoryId}"
                    val surviving = seenCats[key]
                    if (surviving != null) {
                        duplicateCats.add(cat to surviving)
                    } else {
                        seenCats[key] = cat
                    }
                }

                if (duplicateCats.isNotEmpty()) {
                    database.withTransaction {
                        duplicateCats.forEach { (duplicate, surviving) ->
                            // Relink any transaction referencing the duplicate category to the surviving one
                            database.transactionDao().getTransactionsByCategoryId(duplicate.id).forEach { tx ->
                                database.transactionDao().updateTransactionCategory(
                                    tx.id,
                                    surviving.id,
                                    surviving.name,
                                    tx.transactionType
                                )
                            }
                            database.categoryDao().deleteCategory(duplicate.id)
                        }
                        // Drop subcategories orphaned by the removed duplicates
                        database.categoryDao().deleteSystemCategories()
                    }
                }

                val activeRules = database.categorizationRuleDao().getActiveRulesList()
                if (activeRules.isNotEmpty()) {
                    val recategorized = database.transactionDao().getUncategorizedTransactions().mapNotNull { tx ->
                        CategorizationEngine.categorize(tx.description, activeRules, tx.creditAmount > 0.0)
                            .takeIf { it.matchedRule != null }
                            ?.let { tx to it }
                    }
                    if (recategorized.isNotEmpty()) {
                        database.withTransaction {
                            recategorized.forEach { (tx, result) ->
                                database.transactionDao().updateTransactionCategoryWithSubcategory(
                                    tx.id,
                                    result.categoryId,
                                    result.categoryName,
                                    result.subcategoryId,
                                    result.subcategoryName,
                                    result.transactionType
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) { android.util.Log.w("YosanDB", "Operation non-fatal failure", e) }

            companyExpenseCoordinator.scanForCompanyExpenses()
        }

        // Live Sync reactive auto-backup on database changes across devices
        viewModelScope.launch(Dispatchers.IO) {
            _isDataLoaded.first { it }
            delay(3000L)
            combine(allTransactions, accounts, loans, companyExpenses) { txs, accs, lns, exps ->
                listOf(txs.size, accs.size, lns.size, exps.size)
            }
            .drop(1)
            .debounce(4000L)
            .collect {
                triggerAutoBackup()
            }
        }
    }

    // Delegated Transactions Methods
    fun addManualTransaction(
        date: String, description: String, amount: Double, type: TransactionType,
        categoryId: Long?, categoryName: String, accountId: Long, notes: String, advanceId: String? = null,
        subcategoryId: Long? = null, subcategoryName: String? = null
    ) = transactionCoordinator.addManualTransaction(date, description, amount, type, categoryId, categoryName, accountId, notes, advanceId, subcategoryId, subcategoryName)

    fun updateTransactionCategory(tx: TransactionEntity, newCategory: CategoryEntity, explicitSubcategory: CategoryEntity? = null) =
        transactionCoordinator.updateTransactionCategory(tx, newCategory, explicitSubcategory)

    fun updateTransactionSubcategory(tx: TransactionEntity, subcategory: CategoryEntity?) =
        transactionCoordinator.updateTransactionSubcategory(tx, subcategory)

    fun updateTransactionType(tx: TransactionEntity, newType: TransactionType) =
        transactionCoordinator.updateTransactionType(tx, newType)

    fun updateTransactionsCategory(txIds: List<Long>, newCategory: CategoryEntity) =
        transactionCoordinator.updateTransactionsCategory(txIds, newCategory)

    fun batchAssignCompanyToTransactions(
        txIds: List<Long>,
        companyName: String,
        officialCategory: String = "Travel",
        recordAsOfficialExpense: Boolean = true
    ) = transactionCoordinator.batchAssignCompanyToTransactions(txIds, companyName, officialCategory, recordAsOfficialExpense)

    fun updateTransactionDescription(txId: Long, newDescription: String) =
        transactionCoordinator.updateTransactionDescription(txId, newDescription)

    fun addTransferTransaction(fromAccountId: Long, toAccountId: Long, amount: Double, date: String, notes: String = "") =
        transactionCoordinator.addTransferTransaction(fromAccountId, toAccountId, amount, date, notes)

    fun deleteTransaction(id: Long) = transactionCoordinator.deleteTransaction(id)
    fun deleteTransactions(ids: List<Long>) = transactionCoordinator.deleteTransactions(ids)
    fun deleteAllTransactions() = transactionCoordinator.deleteAllTransactions()
    fun deleteInvestmentSet(categoryName: String, deleteTxs: Boolean = false) = transactionCoordinator.deleteInvestmentSet(categoryName, deleteTxs)
    fun clearAllUserData(onComplete: (() -> Unit)? = null) = transactionCoordinator.clearAllUserData(onComplete)
    fun recalculateAllAccountBalances() {
        transactionCoordinator.recalculateAllAccountBalances()
    }

    // Delegated Account Methods
    fun addAccount(account: AccountEntity) = transactionCoordinator.addAccount(account)
    fun addAccount(name: String, bank: String, maskedNumber: String, type: AccountType, openingBalance: Double) =
        transactionCoordinator.addAccount(name, bank, maskedNumber, type, openingBalance)
    fun updateAccount(account: AccountEntity) = transactionCoordinator.updateAccount(account)
    fun deleteAccount(id: Long) = transactionCoordinator.deleteAccount(id)
    fun deleteAccountWithReassignment(id: Long, fallbackAccountId: Long) = transactionCoordinator.deleteAccountWithReassignment(id, fallbackAccountId)

    // Delegated Local Backup Methods
    fun createBackup(context: Context, onDone: (File?) -> Unit) = transactionCoordinator.createBackup(context, onDone)
    fun saveBackupToStorageUri(context: Context, uri: Uri, onDone: (Boolean) -> Unit) = transactionCoordinator.saveBackupToStorageUri(context, uri, onDone)
    fun saveBackupToDownloads(context: Context, onDone: (Boolean) -> Unit) = transactionCoordinator.saveBackupToDownloads(context, onDone)
    fun restoreBackup(context: Context, uri: Uri, onDone: (Boolean) -> Unit) = transactionCoordinator.restoreBackup(context, uri, onDone)
    fun restoreBackupFromJson(jsonString: String, onDone: (Boolean) -> Unit) = transactionCoordinator.restoreBackupFromJsonString(jsonString, getApplication<Application>(), onDone)
    fun restoreOriginalTransactionFlow(tx: TransactionEntity) = transactionCoordinator.restoreOriginalTransactionFlow(tx)
    fun restoreAllOriginalFlows(txList: List<TransactionEntity>) = transactionCoordinator.restoreAllOriginalFlows(txList)

    // Delegated Advance Methods
    fun generateNextAdvanceId(): String = advanceCoordinator.generateNextAdvanceId()
    fun isAdvanceIdUnique(id: String, excludeTxId: Long? = null): Boolean = advanceCoordinator.isAdvanceIdUnique(id, excludeTxId)
    fun updateTransactionAdvanceId(txId: Long, advanceId: String?) = advanceCoordinator.updateTransactionAdvanceId(txId, advanceId)
    fun linkTransactionToAdvance(txId: Long, advanceId: String?) = advanceCoordinator.updateTransactionAdvanceId(txId, advanceId)
    fun deleteAdvanceSet(advanceId: String, deleteInflowTx: Boolean = false) = advanceCoordinator.deleteAdvanceSet(advanceId, deleteInflowTx)

    // Delegated Lending & Borrowing Methods
    fun generateNextLendId(): String = lendingCoordinator.generateNextLendId()
    fun generateNextBorrowId(): String = lendingCoordinator.generateNextBorrowId()
    fun isLendIdUnique(id: String, excludeTxId: Long? = null, excludeLoanId: Long? = null): Boolean = lendingCoordinator.isLendIdUnique(id, excludeTxId, excludeLoanId)
    fun isBorrowIdUnique(id: String, excludeTxId: Long? = null, excludeLoanId: Long? = null): Boolean = lendingCoordinator.isBorrowIdUnique(id, excludeTxId, excludeLoanId)
    fun addLoan(personName: String, phone: String, amount: Double, lentDate: String, expectedDate: String?, notes: String, lendId: String? = null, accountId: Long = accounts.value.firstOrNull()?.id ?: 1) =
        lendingCoordinator.addLoan(personName, phone, amount, lentDate, expectedDate, notes, lendId, accountId)
    fun addBorrowRecord(personName: String, phone: String = "", amount: Double, borrowDate: String, expectedDate: String? = null, accountId: Long = accounts.value.firstOrNull()?.id ?: 1, borrowId: String? = null, notes: String = "") =
        lendingCoordinator.addBorrowRecord(personName, phone, amount, borrowDate, expectedDate, accountId, borrowId, notes)
    fun recordRepayment(loanId: Long, amount: Double, date: String, method: String, notes: String, accountId: Long = accounts.value.firstOrNull()?.id ?: 1) =
        lendingCoordinator.recordRepayment(loanId, amount, date, method, notes, accountId)
    fun deleteRepayment(repaymentId: Long, loanId: Long) = lendingCoordinator.deleteRepayment(repaymentId, loanId)
    fun deleteLoan(id: Long) = lendingCoordinator.deleteLoan(id)
    fun linkTransactionToLoan(txId: Long, loanId: Long?, lendTag: String? = null) = lendingCoordinator.linkTransactionToLoan(txId, loanId, lendTag)
    fun linkTransactionToBorrow(txId: Long, borrowId: String?) = lendingCoordinator.linkTransactionToBorrow(txId, borrowId)
    fun deleteBorrowSet(borrowId: String, deleteInflowTx: Boolean = false) = lendingCoordinator.deleteBorrowSet(borrowId, deleteInflowTx)
    fun deleteLendSet(lendTag: String, loanId: Long? = null, deleteLendTx: Boolean = false) = lendingCoordinator.deleteLendSet(lendTag, loanId, deleteLendTx)

    // Delegated Company Expense Methods
    fun scanForCompanyExpenses() = companyExpenseCoordinator.scanForCompanyExpenses()
    fun logAllPendingCompanyExpenses(onlyTransactionIds: Set<Long>? = null) = companyExpenseCoordinator.logAllPendingCompanyExpenses(onlyTransactionIds)
    fun dropPendingCompanyExpenses(transactionIds: Set<Long>) = companyExpenseCoordinator.dropPendingCompanyExpenses(transactionIds)
    fun dismissPendingCompanyExpenses() = companyExpenseCoordinator.dismissPendingCompanyExpenses()
    fun acceptCompanyExpensePrompt(prompt: CompanyExpensePrompt) = companyExpenseCoordinator.acceptCompanyExpensePrompt(prompt)
    fun acceptReimbursementPrompt(prompt: CompanyExpensePrompt) = companyExpenseCoordinator.acceptReimbursementPrompt(prompt)
    fun dismissCompanyExpensePrompt() = companyExpenseCoordinator.dismissCompanyExpensePrompt()
    fun addCompanyExpense(date: String, amount: Double, reason: String, category: String, company: String, method: String, notes: String, advanceId: String? = null) =
        companyExpenseCoordinator.addCompanyExpense(date, amount, reason, category, company, method, notes, advanceId)
    fun linkCompanyExpenseToAdvance(expenseId: Long, advanceId: String?) = companyExpenseCoordinator.linkCompanyExpenseToAdvance(expenseId, advanceId)
    fun updateCompanyExpense(expense: CompanyExpenseEntity) = companyExpenseCoordinator.updateCompanyExpense(expense)
    fun toggleCompanyReimbursement(id: Long, currentStatus: Boolean) = companyExpenseCoordinator.toggleCompanyReimbursement(id, currentStatus)
    fun markCompanyExpenseApplied(id: Long, applied: Boolean) = companyExpenseCoordinator.markCompanyExpenseApplied(id, applied)
    fun markCompanyExpenseReimbursed(id: Long, reimbursed: Boolean) = companyExpenseCoordinator.markCompanyExpenseReimbursed(id, reimbursed)
    fun deleteCompanyExpense(id: Long) = companyExpenseCoordinator.deleteCompanyExpense(id)
    fun deleteCompanyExpenses(ids: Collection<Long>) = companyExpenseCoordinator.deleteCompanyExpenses(ids)
    fun linkTransactionToReimbursement(txId: Long, expenseId: Long?) = companyExpenseCoordinator.linkTransactionToReimbursement(txId, expenseId)

    // Delegated Category & Rule Methods
    fun acceptSmartRule(prompt: SmartRulePrompt) = categoryRuleCoordinator.acceptSmartRule(prompt)
    fun dismissSmartRule() = categoryRuleCoordinator.dismissSmartRule()
    fun addRule(
        keyword: String,
        category: CategoryEntity,
        priority: Int,
        matchType: MatchType,
        subcategoryId: Long? = null,
        subcategoryName: String? = null
    ) = categoryRuleCoordinator.addRule(keyword, category, priority, matchType, subcategoryId, subcategoryName)
    fun toggleRule(id: Long, isActive: Boolean) = categoryRuleCoordinator.toggleRule(id, isActive)
    fun deleteRule(id: Long, keepPastTransactions: Boolean = false) = categoryRuleCoordinator.deleteRule(id, keepPastTransactions)
    fun updateRule(rule: CategorizationRuleEntity) = categoryRuleCoordinator.updateRule(rule)
    fun addCategory(name: String, type: CategoryType, colorHex: String, parentCategoryId: Long? = null, keywords: List<String> = emptyList()) = categoryRuleCoordinator.addCategory(name, type, colorHex, parentCategoryId, keywords)
    fun deleteCategory(id: Long) = categoryRuleCoordinator.deleteCategory(id)
    fun reassignAndDeleteCategory(id: Long, fallbackCategoryId: Long, fallbackCategoryName: String) = categoryRuleCoordinator.reassignAndDeleteCategory(id, fallbackCategoryId, fallbackCategoryName)
    fun updateCategory(category: CategoryEntity) = categoryRuleCoordinator.updateCategory(category)
    suspend fun keptTransferCategoryIds(): Set<Long> = categoryRuleCoordinator.keptTransferCategoryIds()
    fun keepTransferCategories(ids: Collection<Long>) = categoryRuleCoordinator.keepTransferCategories(ids)
    fun retypeCategories(ids: Collection<Long>, newType: CategoryType) = categoryRuleCoordinator.retypeCategories(ids, newType)
    fun moveSubcategoryAndDelete(id: Long, targetSubId: Long?) = categoryRuleCoordinator.moveSubcategoryAndDelete(id, targetSubId)

    // Delegated Undo Methods
    suspend fun recordUndoAction(
        actionType: String, description: String, previousTxs: List<TransactionEntity> = emptyList(),
        newTxs: List<TransactionEntity> = emptyList(), affectedIds: List<Long> = emptyList(),
        relatedRuleId: Long? = null, ruleSnapshot: CategorizationRuleEntity? = null
    ): String = undoCoordinator.recordUndoAction(actionType, description, previousTxs, newTxs, affectedIds, relatedRuleId, ruleSnapshot)

    fun undoLastAction() = undoCoordinator.undoLastAction()
    fun undoAction(actionId: String) = undoCoordinator.undoAction(actionId)

    fun changeOfficialKeyword(userEmail: String?, keyword: String, onDone: (String) -> Unit = {}) =
        companyExpenseCoordinator.changeOfficialKeyword(userEmail, keyword, onDone)
    fun clearUndoHistory() = undoCoordinator.clearUndoHistory()

    // Delegated Statement Import Methods
    fun previewStatement(content: String, fileName: String = "bank_statement.csv") = statementImportCoordinator.previewStatement(content, fileName)
    fun parseStatementUri(context: Context, uri: Uri, fileName: String = "statement.csv") = statementImportCoordinator.parseStatementUri(context, uri, fileName)
    fun confirmImport(skipDuplicates: Boolean = false, targetAccountId: Long = 1, bankName: String? = null, onComplete: (() -> Unit)? = null) =
        statementImportCoordinator.confirmImport(skipDuplicates, targetAccountId, bankName, onComplete)
    fun deleteStatementImport(importId: Long, accountId: Long? = null, onComplete: (() -> Unit)? = null) =
        statementImportCoordinator.deleteStatementImport(importId, accountId, onComplete)
    fun setManualBankOverride(bank: com.example.features.import.SupportedBank?) =
        statementImportCoordinator.setManualBankOverride(bank)

    fun ensureAccountForBank(bankName: String, onResult: ((Long) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cleanBank = bankName.trim()
                if (cleanBank.isBlank()) return@launch
                val currentList = database.accountDao().getAllAccountsList()
                val existing = currentList.firstOrNull {
                    it.bankName.equals(cleanBank, ignoreCase = true) ||
                    it.accountName.contains(cleanBank, ignoreCase = true)
                }
                if (existing != null) {
                    withContext(Dispatchers.Main) {
                        onResult?.invoke(existing.id)
                    }
                    return@launch
                }
                val newAccount = com.example.data.local.entity.AccountEntity(
                    accountName = "$cleanBank Account",
                    bankName = cleanBank,
                    accountNumberMasked = "••••",
                    accountType = com.example.data.local.entity.AccountType.BANK,
                    openingBalance = 0.0,
                    currentBalance = 0.0,
                    isDefault = false
                )
                val newId = database.accountDao().insertAccount(newAccount)
                withContext(Dispatchers.Main) {
                    onResult?.invoke(newId)
                }
            } catch (e: Exception) {
                android.util.Log.e("FinanceViewModel", "ensureAccountForBank error", e)
            }
        }
    }
    fun clearImportPreview() = statementImportCoordinator.clearImportPreview()
    fun submitStatementPassword(context: Context, password: String) =
        statementImportCoordinator.submitStatementPassword(context, password)
    fun dismissStatementPasswordPrompt() =
        statementImportCoordinator.dismissPasswordPrompt()

    // Export Reports
    fun getTransactionsCsvExport(): String = ExportService.exportTransactionsCsv(allTransactions.value)
    fun getLoansCsvExport(): String = ExportService.exportLoansCsv(loans.value)
    fun getCompanyExpensesCsvExport(): String = ExportService.exportCompanyExpensesCsv(companyExpenses.value)
    fun getFullReportSummaryText(): String = ExportService.exportFinancialReportSummary(
        summary = dashboardSummary.value,
        categoryExpenseBreakdown = categoryBreakdown.value,
        categoryIncomeBreakdown = categoryIncomeBreakdown.value,
        monthlyTrends = monthlyTrends.value,
        loans = loans.value,
        allTransactions = allTransactions.value,
        companyExpenses = companyExpenses.value,
        accounts = accounts.value
    )

    // Delegated Excel Sync Methods
    fun loadSyncMetadata() = excelSyncCoordinator.loadSyncMetadata()
    fun setSelectedExcelFile(uriString: String, fileName: String) = excelSyncCoordinator.setSelectedExcelFile(uriString, fileName)
    fun loadExcelPreview(context: Context, uri: Uri) = excelSyncCoordinator.loadExcelPreview(context, uri)
    fun exportToExcel(context: Context, uri: Uri) = excelSyncCoordinator.exportToExcel(context, uri)
    fun importChangesFromExcel(context: Context, uri: Uri) = excelSyncCoordinator.importChangesFromExcel(context, uri)
    fun performTwoWaySync(context: Context, uri: Uri) = excelSyncCoordinator.performTwoWaySync(context, uri)
    fun resolveConflict(conflict: SyncConflict, keepApp: Boolean, context: Context, uri: Uri?) = excelSyncCoordinator.resolveConflict(conflict, keepApp, context, uri)

    // Formatted Feedback System & Offline Queue
    fun syncPendingFeedbacks() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val unsynced = database.pendingFeedbackDao().getUnsyncedFeedbacks()
                if (unsynced.isEmpty()) return@launch

                val api = com.example.data.remote.ApiClient.getAuthApi(getApplication())
                for (fb in unsynced) {
                    val req = com.example.data.remote.FeedbackRequest(
                        category = fb.category,
                        rating = fb.rating,
                        subject = fb.subject,
                        description = fb.description,
                        appVersion = fb.appVersion,
                        deviceModel = fb.deviceModel,
                        androidVersion = fb.androidVersion,
                        syncId = fb.syncId
                    )
                    val res = api.submitFeedback(req)
                    if (res.isSuccessful && res.body()?.success == true) {
                        database.pendingFeedbackDao().markAsSynced(fb.syncId)
                    }
                }
            } catch (e: Exception) {
                // Silently keep queued until next connection attempt
            }
        }
    }

    fun submitFeedback(
        category: String,
        rating: Int,
        subject: String,
        description: String,
        includeMetadata: Boolean,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val syncId = java.util.UUID.randomUUID().toString()
            val appVersion = "v${com.example.BuildConfig.VERSION_NAME}"
            val deviceModel = if (includeMetadata) "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}" else ""
            val androidVersion = if (includeMetadata) "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})" else ""

            val pending = PendingFeedbackEntity(
                syncId = syncId,
                category = category,
                rating = rating,
                subject = subject,
                description = description,
                appVersion = appVersion,
                deviceModel = deviceModel,
                androidVersion = androidVersion,
                createdAt = System.currentTimeMillis(),
                isSynced = false
            )

            try {
                val api = com.example.data.remote.ApiClient.getAuthApi(getApplication())
                val req = com.example.data.remote.FeedbackRequest(
                    category = category,
                    rating = rating,
                    subject = subject,
                    description = description,
                    appVersion = appVersion,
                    deviceModel = deviceModel,
                    androidVersion = androidVersion,
                    syncId = syncId
                )
                val response = api.submitFeedback(req)

                if (response.isSuccessful && response.body()?.success == true) {
                    database.pendingFeedbackDao().insertFeedback(pending.copy(isSynced = true))
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        onSuccess(response.body()?.message ?: "Thank you! Your feedback has been received.")
                    }
                } else {
                    database.pendingFeedbackDao().insertFeedback(pending)
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        onSuccess("Feedback saved locally. It will automatically submit once internet is available.")
                    }
                }
            } catch (e: Exception) {
                database.pendingFeedbackDao().insertFeedback(pending)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    onSuccess("Saved offline. Your feedback will automatically sync when connected.")
                }
            }
        }
    }
}
