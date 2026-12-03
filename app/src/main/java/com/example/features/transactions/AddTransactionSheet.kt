package com.example.features.transactions

import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.TransactionType
import com.example.ui.components.CategoryChip
import com.example.ui.theme.*
import com.example.features.transactions.FinanceViewModel
import com.example.utils.CurrencyFormatter
import com.example.utils.DateUtils
import com.example.utils.HapticHelper
import com.example.widget.QuickCashParser
import androidx.compose.ui.platform.LocalContext

enum class AddTab {
    EXPENSE, INCOME, LEND_MONEY, BORROW_MONEY, INVESTMENT, TRANSFER, COMPANY_EXPENSE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTransactionSheet(
    viewModel: FinanceViewModel,
    initialTab: AddTab = AddTab.EXPENSE,
    preselectedLoan: LoanEntity? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val accounts by viewModel.accounts.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val loans by viewModel.loans.collectAsState()
    val advanceSummaries by viewModel.advanceSummaries.collectAsState()
    val activeLoans = remember(loans) { loans.filter { it.remainingAmount > 0 } }

    val defaultAccount = remember(accounts) {
        accounts.firstOrNull { it.isDefault }
            ?: accounts.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
            ?: accounts.firstOrNull()
    }
    val handCashAccount = remember(accounts) {
        accounts.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
            ?: accounts.firstOrNull()
    }

    val userProfile by viewModel.userProfile.collectAsState()
    val appPrefs = remember { com.example.utils.AppPreferences(context) }
    val isGeminiConfigured = remember(userProfile) {
        val email = userProfile?.email
        appPrefs.getGeminiApiKeyForUser(email).isNotBlank() || appPrefs.geminiApiKey.isNotBlank()
    }

    val draft = viewModel.addTransactionDraft
    var isSaved by remember { mutableStateOf(false) }

    var selectedTab by remember {
        mutableStateOf(
            if (preselectedLoan != null) AddTab.LEND_MONEY
            else if (initialTab != AddTab.EXPENSE) initialTab
            else if (draft.amountText.isNotBlank() || draft.description.isNotBlank()) draft.tab
            else initialTab
        )
    }
    var investmentName by remember { mutableStateOf("") }

    var amountText by remember { mutableStateOf(draft.amountText) }
    var description by remember { mutableStateOf(draft.description) }
    var dateText by remember { mutableStateOf(draft.dateText.ifBlank { DateUtils.getCurrentDate() }) }
    var selectedCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var selectedSubcategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var showAddSubcategoryDialog by remember { mutableStateOf(false) }
    var newSubcategoryName by remember { mutableStateOf("") }
    LaunchedEffect(categories, draft.categoryId) {
        if (selectedCategory == null && draft.categoryId != null) {
            val found = categories.firstOrNull { it.id == draft.categoryId }
            if (found != null && found.parentCategoryId != null) {
                selectedCategory = categories.firstOrNull { it.id == found.parentCategoryId }
                selectedSubcategory = found
            } else {
                selectedCategory = found
            }
        }
    }

    var rawVoiceInput by remember { mutableStateOf("") }

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull()?.trim().orEmpty()
            if (spokenText.isNotBlank()) {
                rawVoiceInput = spokenText
                val parsed = QuickCashParser.parse(spokenText)
                if (parsed.amount > 0.0) {
                    amountText = if (parsed.amount % 1.0 == 0.0) {
                        parsed.amount.toLong().toString()
                    } else {
                        String.format(java.util.Locale.getDefault(), "%.2f", parsed.amount)
                    }
                }
                if (parsed.note.isNotBlank()) {
                    description = parsed.note
                }
            }
        }
    }

    val launchVoiceRecognition: () -> Unit = {
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say expense, e.g. 50 rupees for coffee")
        }
        try {
            speechLauncher.launch(speechIntent)
        } catch (_: Exception) {
            Toast.makeText(context, "Voice recognition unavailable", Toast.LENGTH_SHORT).show()
        }
    }
    var selectedAccountId by remember { mutableStateOf(draft.selectedAccountId ?: defaultAccount?.id ?: handCashAccount?.id ?: 1L) }
    var targetAccountId by remember { mutableStateOf(draft.targetAccountId ?: accounts.getOrNull(1)?.id ?: accounts.firstOrNull()?.id ?: 1L) }
    var notes by remember { mutableStateOf(draft.notes) }
    var advanceId by remember { mutableStateOf(draft.advanceId) }
    var lendId by remember { mutableStateOf(draft.lendId) }
    var borrowId by remember { mutableStateOf(draft.borrowId) }

    // Lending / Borrowing fields
    var personName by remember { mutableStateOf(draft.personName) }
    var personPhone by remember { mutableStateOf(draft.personPhone) }
    var expectedDate by remember { mutableStateOf(draft.expectedDate) }

    // Repayment fields
    var selectedLoanId by remember { mutableStateOf(preselectedLoan?.id ?: activeLoans.firstOrNull()?.id ?: 0L) }
    var paymentMethod by remember { mutableStateOf(draft.paymentMethod.ifBlank { "UPI" }) }

    // Company Expense fields
    var companyName by remember { mutableStateOf(draft.companyName) }
    var companyCategory by remember { mutableStateOf(draft.companyCategory.ifBlank { "Travel" }) }

    DisposableEffect(Unit) {
        onDispose {
            if (!isSaved) {
                viewModel.updateAddTransactionDraft(
                    TransactionDraft(
                        tab = selectedTab,
                        amountText = amountText,
                        description = description,
                        dateText = dateText,
                        categoryId = selectedCategory?.id,
                        selectedAccountId = selectedAccountId,
                        targetAccountId = targetAccountId,
                        notes = notes,
                        advanceId = advanceId,
                        lendId = lendId,
                        borrowId = borrowId,
                        personName = personName,
                        personPhone = personPhone,
                        expectedDate = expectedDate,
                        companyName = companyName,
                        companyCategory = companyCategory,
                        paymentMethod = paymentMethod
                    )
                )
            } else {
                viewModel.clearAddTransactionDraft()
            }
        }
    }

    LaunchedEffect(accounts, selectedTab) {
        if (accounts.isNotEmpty()) {
            val defaultAcc = accounts.firstOrNull { it.isDefault }
                ?: accounts.firstOrNull { it.accountType == com.example.data.local.entity.AccountType.CASH }
                ?: accounts.first()
            if (accounts.none { it.id == selectedAccountId }) {
                selectedAccountId = defaultAcc.id
            }
            if (accounts.none { it.id == targetAccountId }) {
                targetAccountId = accounts.getOrNull(1)?.id ?: accounts.first().id
            }
        }
    }

    // Auto-assign unique IDs when tabs or categories switch
    LaunchedEffect(selectedTab, selectedCategory) {
        if (selectedTab == AddTab.LEND_MONEY && lendId.isBlank()) {
            lendId = viewModel.generateNextLendId()
        }
        if (selectedTab == AddTab.BORROW_MONEY && borrowId.isBlank()) {
            borrowId = viewModel.generateNextBorrowId()
        }
        if (selectedCategory?.name?.contains("Advance", ignoreCase = true) == true && advanceId.isBlank()) {
            advanceId = viewModel.generateNextAdvanceId()
        }
    }

    // DatePicker states
    var showDatePicker by remember { mutableStateOf(false) }
    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = System.currentTimeMillis()
    )

    var showExpectedDatePicker by remember { mutableStateOf(false) }
    val expectedDatePickerState = rememberDatePickerState(
        initialSelectedDateMillis = System.currentTimeMillis()
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Title Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "New Record",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val isDedicatedModule = initialTab == AddTab.LEND_MONEY ||
                    initialTab == AddTab.BORROW_MONEY ||
                    initialTab == AddTab.INVESTMENT ||
                    initialTab == AddTab.COMPANY_EXPENSE

            val availableTabs = if (isDedicatedModule) {
                listOf(initialTab)
            } else {
                listOf(AddTab.EXPENSE, AddTab.INCOME, AddTab.TRANSFER)
            }

            // Tab Selector (Restricted to Expense, Income, and Transfer for standard quick entry)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(availableTabs) { tab ->
                    val isSelected = selectedTab == tab
                    val (label, selectedColor) = when (tab) {
                        AddTab.EXPENSE -> "Expense" to ExpenseRed.copy(alpha = 0.2f)
                        AddTab.INCOME -> "Income" to IncomeGreen.copy(alpha = 0.2f)
                        AddTab.TRANSFER -> "Transfer" to TransferSlate.copy(alpha = 0.2f)
                        AddTab.LEND_MONEY -> "Lend Money" to LendingIndigo.copy(alpha = 0.2f)
                        AddTab.BORROW_MONEY -> "Borrow Money" to OutstandingAmber.copy(alpha = 0.2f)
                        AddTab.INVESTMENT -> "Investment" to OutstandingAmber.copy(alpha = 0.2f)
                        AddTab.COMPANY_EXPENSE -> "Company" to CompanySky.copy(alpha = 0.2f)
                    }
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            selectedTab = tab
                            selectedCategory = null
                            if (tab == AddTab.LEND_MONEY && lendId.isBlank()) lendId = viewModel.generateNextLendId()
                            if (tab == AddTab.BORROW_MONEY && borrowId.isBlank()) borrowId = viewModel.generateNextBorrowId()
                            if (tab == AddTab.COMPANY_EXPENSE && advanceId.isBlank()) advanceId = viewModel.generateNextAdvanceId()
                        },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = selectedColor)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Quick Voice / Natural Language Typing Field (Enabled only when Gemini API key is configured)
            if (isGeminiConfigured) {
                OutlinedTextField(
                    value = rawVoiceInput,
                    onValueChange = { newText ->
                        rawVoiceInput = newText
                        val parsed = QuickCashParser.parse(newText)
                        if (parsed.amount > 0.0) {
                            amountText = if (parsed.amount % 1.0 == 0.0) {
                                parsed.amount.toLong().toString()
                            } else {
                                String.format(java.util.Locale.getDefault(), "%.2f", parsed.amount)
                            }
                        }
                        if (parsed.note.isNotBlank()) {
                            description = parsed.note
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    placeholder = {
                        Text(
                            text = "Say or type: e.g. 50 tea or 200 on petrol",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            fontSize = 13.sp
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                HapticHelper.vibrateClick(context)
                                launchVoiceRecognition()
                            }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Speak",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
                    ),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(14.dp))
            }

            // Amount Input
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                label = { Text("Amount") },
                prefix = { Text("₹ ", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) },
                trailingIcon = {
                    IconButton(onClick = {
                        HapticHelper.vibrateClick(context)
                        launchVoiceRecognition()
                    }) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Voice Input",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("amount_input"),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Date Field
            if (showDatePicker) {
                DatePickerDialog(
                    onDismissRequest = { showDatePicker = false },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                datePickerState.selectedDateMillis?.let { millis ->
                                    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                                    dateText = sdf.format(java.util.Date(millis))
                                }
                                showDatePicker = false
                            }
                        ) {
                            Text("OK")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDatePicker = false }) {
                            Text("Cancel")
                        }
                    }
                ) {
                    DatePicker(state = datePickerState)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDatePicker = true }
            ) {
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { },
                    label = { Text("Date") },
                    leadingIcon = { Icon(Icons.Default.CalendarToday, contentDescription = null) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = false,
                    colors = OutlinedTextFieldDefaults.colors(
                        disabledTextColor = MaterialTheme.colorScheme.onSurface,
                        disabledBorderColor = MaterialTheme.colorScheme.outline,
                        disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Specific Fields according to selected tab
            when (selectedTab) {
                AddTab.EXPENSE, AddTab.INCOME -> {
                    // Description
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Description (e.g. Food, Travel, Salary)") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("description_input"),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Category Selector (Same FilterChip design format as Transaction Type)
                    Text(
                        text = "Select Category",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val filteredCats = categories.filter {
                        it.parentCategoryId == null && when (selectedTab) {
                            AddTab.INCOME -> it.type == CategoryType.INCOME
                            AddTab.INVESTMENT -> it.type == CategoryType.INVESTMENT
                            else -> it.type == CategoryType.EXPENSE
                        }
                    }

                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = selectedCategory == null,
                                onClick = {
                                    selectedCategory = null
                                    selectedSubcategory = null
                                },
                                label = { Text("Uncategorized") },
                                leadingIcon = if (selectedCategory == null) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null
                            )
                        }
                        items(filteredCats) { cat ->
                            val isSelected = selectedCategory?.id == cat.id
                            val catColor = try {
                                Color(android.graphics.Color.parseColor(cat.colorHex))
                            } catch (_: Exception) {
                                MaterialTheme.colorScheme.primary
                            }
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    if (isSelected) {
                                        selectedCategory = null
                                        selectedSubcategory = null
                                    } else {
                                        selectedCategory = cat
                                        selectedSubcategory = null
                                    }
                                    if (cat.name.equals("Advance", ignoreCase = true) && advanceId.isBlank()) {
                                        advanceId = viewModel.generateNextAdvanceId()
                                    }
                                },
                                label = { Text(cat.name) },
                                leadingIcon = {
                                    if (isSelected) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                .background(catColor)
                                        )
                                    }
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = catColor.copy(alpha = 0.2f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                    selectedLeadingIconColor = catColor
                                )
                            )
                        }
                    }

                    // Subcategory Selector Row (only shown when the selected category has subcategories)
                    if (selectedCategory != null) {
                        val availableSubcategories = remember(selectedCategory, categories) {
                            categories.filter { it.parentCategoryId == selectedCategory?.id }
                        }
                        if (availableSubcategories.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Subcategory for ${selectedCategory?.name}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                item {
                                    FilterChip(
                                        selected = selectedSubcategory == null,
                                        onClick = { selectedSubcategory = null },
                                        label = { Text("None") }
                                    )
                                }
                                items(availableSubcategories) { subcat ->
                                    val isSubSelected = selectedSubcategory?.id == subcat.id
                                    FilterChip(
                                        selected = isSubSelected,
                                        onClick = { selectedSubcategory = if (isSubSelected) null else subcat },
                                        label = { Text(subcat.name) },
                                        leadingIcon = {
                                            if (isSubSelected) {
                                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    )
                                }
                                item {
                                    AssistChip(
                                        onClick = {
                                            newSubcategoryName = ""
                                            showAddSubcategoryDialog = true
                                        },
                                        label = { Text("+ Subcategory") },
                                        leadingIcon = {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (selectedTab == AddTab.EXPENSE) {
                        Text(
                            text = "Spend from Advance (Optional)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            item {
                                FilterChip(
                                    selected = advanceId.isBlank(),
                                    onClick = { advanceId = "" },
                                    label = { Text("None") }
                                )
                            }
                            items(advanceSummaries) { adv ->
                                val isSelected = advanceId.equals(adv.advanceId, ignoreCase = true)
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { advanceId = if (isSelected) "" else adv.advanceId },
                                    label = { Text("${adv.advanceId} (${CurrencyFormatter.formatInr(adv.remainingBalance)} left)") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                )
                            }
                        }

                        if (advanceId.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Linked to #$advanceId (Will be tracked under $advanceId spend set)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 11.sp
                            )
                        }
                    } else {
                        // Advance Inflow ID Field (Auto-assigned & unique)
                        OutlinedTextField(
                            value = advanceId,
                            onValueChange = { advanceId = it },
                            label = { Text("Advance Inflow ID (Unique, Auto-assigned)") },
                            placeholder = { Text("e.g. ADV-1") },
                            leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }

                AddTab.LEND_MONEY -> {
                    OutlinedTextField(
                        value = personName,
                        onValueChange = { personName = it },
                        label = { Text("Borrower / Person Name") },
                        leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = personPhone,
                        onValueChange = { personPhone = it },
                        label = { Text("Phone Number (Optional)") },
                        leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = lendId,
                        onValueChange = { lendId = it },
                        label = { Text("Lend ID (Unique, Auto-assigned)") },
                        leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null, tint = LendingIndigo) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    if (showExpectedDatePicker) {
                        DatePickerDialog(
                            onDismissRequest = { showExpectedDatePicker = false },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        expectedDatePickerState.selectedDateMillis?.let { millis ->
                                            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                                            expectedDate = sdf.format(java.util.Date(millis))
                                        }
                                        showExpectedDatePicker = false
                                    }
                                ) {
                                    Text("OK")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showExpectedDatePicker = false }) {
                                    Text("Cancel")
                                }
                            }
                        ) {
                            DatePicker(state = expectedDatePickerState)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showExpectedDatePicker = true }
                    ) {
                        OutlinedTextField(
                            value = expectedDate,
                            onValueChange = { },
                            label = { Text("Expected Repayment Date (Optional)") },
                            leadingIcon = { Icon(Icons.Default.Event, contentDescription = null) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = false,
                            colors = OutlinedTextFieldDefaults.colors(
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                disabledBorderColor = MaterialTheme.colorScheme.outline,
                                disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }

                AddTab.BORROW_MONEY -> {
                    OutlinedTextField(
                        value = personName,
                        onValueChange = { personName = it },
                        label = { Text("Lender / Person Name") },
                        leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = personPhone,
                        onValueChange = { personPhone = it },
                        label = { Text("Phone Number (Optional)") },
                        leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = borrowId,
                        onValueChange = { borrowId = it },
                        label = { Text("Borrow ID (Unique, Auto-assigned)") },
                        leadingIcon = { Icon(Icons.Default.Tag, contentDescription = null, tint = OutstandingAmber) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    if (showExpectedDatePicker) {
                        DatePickerDialog(
                            onDismissRequest = { showExpectedDatePicker = false },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        expectedDatePickerState.selectedDateMillis?.let { millis ->
                                            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                                            expectedDate = sdf.format(java.util.Date(millis))
                                        }
                                        showExpectedDatePicker = false
                                    }
                                ) {
                                    Text("OK")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showExpectedDatePicker = false }) {
                                    Text("Cancel")
                                }
                            }
                        ) {
                            DatePicker(state = expectedDatePickerState)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showExpectedDatePicker = true }
                    ) {
                        OutlinedTextField(
                            value = expectedDate,
                            onValueChange = { },
                            label = { Text("Expected Repayment Date (Optional)") },
                            leadingIcon = { Icon(Icons.Default.Event, contentDescription = null) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = false,
                            colors = OutlinedTextFieldDefaults.colors(
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                disabledBorderColor = MaterialTheme.colorScheme.outline,
                                disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }

                AddTab.INVESTMENT -> {
                    // Description of Investment tab with info box
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, contentDescription = "Info", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Track your assets like Mutual Funds, Stocks, Gold, Real Estate, FD, etc. This transaction will deduct the amount from your selected account.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    // Investment Name / Type input field
                    OutlinedTextField(
                        value = investmentName,
                        onValueChange = { investmentName = it },
                        label = { Text("Investment Name / Type (e.g., Mutual Funds, HDFC FD)") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                AddTab.COMPANY_EXPENSE -> {
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Reason (e.g. Office Cab, Dinner with client, Train travel)") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = companyCategory,
                        onValueChange = { companyCategory = it },
                        label = { Text("Category (Travel, Food, Cab, Office)") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = companyName,
                        onValueChange = { companyName = it },
                        label = { Text("Company Name") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Spend from Advance (Linked Advance Set)
                    Text(
                        text = "Spend from Advance (Optional)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = advanceId.isBlank(),
                                onClick = { advanceId = "" },
                                label = { Text("None") }
                            )
                        }
                        items(advanceSummaries) { adv ->
                            val isSelected = advanceId.equals(adv.advanceId, ignoreCase = true)
                            FilterChip(
                                selected = isSelected,
                                onClick = { advanceId = if (isSelected) "" else adv.advanceId },
                                label = { Text("${adv.advanceId} (${CurrencyFormatter.formatInr(adv.remainingBalance)} left)") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            )
                        }
                    }

                    if (advanceId.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Linked to #$advanceId (Will be tracked under $advanceId spend set)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 11.sp
                        )
                    }
                }

                AddTab.TRANSFER -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SyncAlt, contentDescription = "Transfer", tint = TransferSlate, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Transfer funds between your accounts. Both balances will sync automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    Text("From Account", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(accounts) { acc ->
                            val isSelected = selectedAccountId == acc.id
                            Surface(
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { selectedAccountId = acc.id },
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = acc.accountName,
                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text("To Account", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(accounts) { acc ->
                            val isSelected = targetAccountId == acc.id
                            Surface(
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { targetAccountId = acc.id },
                                color = if (isSelected) TransferSlate else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = acc.accountName,
                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (selectedTab != AddTab.TRANSFER) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Account",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))

                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(accounts) { acc ->
                        val isSelected = selectedAccountId == acc.id
                        Surface(
                            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                                HapticHelper.vibrateClick(context)
                                selectedAccountId = acc.id
                            },
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                if (acc.accountType == com.example.data.local.entity.AccountType.CASH) {
                                    Icon(
                                        imageVector = Icons.Default.AccountBalanceWallet,
                                        contentDescription = null,
                                        tint = if (isSelected) Color.White else IncomeGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = acc.accountName,
                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            // Notes
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes (Optional)") },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
                maxLines = 2
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Submit Button
            val isValid = amountText.toDoubleOrNull() != null && amountText.toDoubleOrNull()!! > 0

            Button(
                onClick = {
                    val amt = amountText.toDoubleOrNull() ?: run {
                        HapticHelper.vibrateError(context)
                        return@Button
                    }
                    val manualAccId = selectedAccountId
                    when (selectedTab) {
                        AddTab.EXPENSE -> {
                            val cat = selectedCategory
                            val resolvedCatName = cat?.name ?: "Uncategorized"
                            viewModel.addManualTransaction(
                                date = dateText,
                                description = if (description.isNotBlank()) description else (selectedSubcategory?.name ?: cat?.name ?: "Expense"),
                                amount = amt,
                                type = TransactionType.EXPENSE,
                                categoryId = cat?.id,
                                categoryName = resolvedCatName,
                                accountId = manualAccId,
                                notes = notes,
                                advanceId = advanceId.takeIf { it.isNotBlank() },
                                subcategoryId = if (cat != null) selectedSubcategory?.id else null,
                                subcategoryName = if (cat != null) selectedSubcategory?.name else null
                            )
                            if (cat?.name?.equals("Official Expense", ignoreCase = true) == true) {
                                viewModel.addCompanyExpense(
                                    date = dateText,
                                    amount = amt,
                                    reason = if (description.isNotBlank()) description else cat.name,
                                    category = "Official Expense",
                                    company = "Corporate",
                                    method = "Hand Cash",
                                    notes = notes,
                                    advanceId = advanceId.takeIf { it.isNotBlank() }
                                )
                            }
                        }
                        AddTab.INCOME -> {
                            val cat = selectedCategory
                            val resolvedCatName = cat?.name ?: "Uncategorized"
                            val cleanAdvId = advanceId.trim().takeIf { it.isNotBlank() }
                            if (cleanAdvId != null && !viewModel.isAdvanceIdUnique(cleanAdvId)) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Advance ID '$cleanAdvId' already exists! Must be unique.")
                                return@Button
                            }
                            viewModel.addManualTransaction(
                                date = dateText,
                                description = if (description.isNotBlank()) description else (selectedSubcategory?.name ?: "Income Credit"),
                                amount = amt,
                                type = TransactionType.INCOME,
                                categoryId = cat?.id,
                                categoryName = resolvedCatName,
                                accountId = manualAccId,
                                notes = notes,
                                advanceId = cleanAdvId,
                                subcategoryId = if (cat != null) selectedSubcategory?.id else null,
                                subcategoryName = if (cat != null) selectedSubcategory?.name else null
                            )
                        }
                        AddTab.LEND_MONEY -> {
                            if (personName.isBlank()) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Please enter the borrower's name")
                                return@Button
                            }
                            val cleanLendId = lendId.trim().takeIf { it.isNotBlank() }
                            if (cleanLendId != null && !viewModel.isLendIdUnique(cleanLendId)) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Lend ID '$cleanLendId' already exists! Must be unique.")
                                return@Button
                            }
                            viewModel.addLoan(
                                personName = personName.trim(),
                                phone = personPhone.trim(),
                                amount = amt,
                                lentDate = dateText,
                                expectedDate = expectedDate.takeIf { it.isNotBlank() },
                                notes = notes,
                                lendId = cleanLendId,
                                accountId = manualAccId
                            )
                        }
                        AddTab.BORROW_MONEY -> {
                            if (personName.isBlank()) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Please enter the lender's name")
                                return@Button
                            }
                            val cleanBorrowId = borrowId.trim().takeIf { it.isNotBlank() }
                            if (cleanBorrowId != null && !viewModel.isBorrowIdUnique(cleanBorrowId)) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Borrow ID '$cleanBorrowId' already exists! Must be unique.")
                                return@Button
                            }
                            viewModel.addBorrowRecord(
                                personName = personName.trim(),
                                phone = personPhone.trim(),
                                amount = amt,
                                borrowDate = dateText,
                                expectedDate = expectedDate.takeIf { it.isNotBlank() },
                                accountId = manualAccId,
                                borrowId = cleanBorrowId,
                                notes = notes
                            )
                        }
                        AddTab.INVESTMENT -> {
                            if (investmentName.isBlank()) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Please enter the Investment Name/Type")
                                return@Button
                            }
                            val investCat = selectedCategory
                            viewModel.addManualTransaction(
                                date = dateText,
                                description = "Investment: ${investmentName.trim()}",
                                amount = amt,
                                type = TransactionType.INVESTMENT,
                                categoryId = investCat?.id,
                                categoryName = investCat?.name ?: "Uncategorized",
                                accountId = manualAccId,
                                notes = notes,
                                subcategoryId = if (investCat != null) selectedSubcategory?.id else null,
                                subcategoryName = if (investCat != null) selectedSubcategory?.name else null
                            )
                        }
                        AddTab.COMPANY_EXPENSE -> {
                            if (companyName.isBlank()) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("Please enter the company/employer name")
                                return@Button
                            }
                            val officialReason = if (description.isNotBlank()) description.trim() else "Official Expense"
                            val cat = categories.firstOrNull { it.name.equals("Official Expense", ignoreCase = true) }
                            viewModel.addManualTransaction(
                                date = dateText,
                                description = "$officialReason ($companyName)",
                                amount = amt,
                                type = TransactionType.EXPENSE,
                                categoryId = cat?.id,
                                categoryName = cat?.name ?: "Uncategorized",
                                accountId = manualAccId,
                                notes = notes,
                                advanceId = advanceId.takeIf { it.isNotBlank() }
                            )
                            viewModel.addCompanyExpense(
                                date = dateText,
                                amount = amt,
                                reason = officialReason,
                                category = companyCategory,
                                company = companyName.trim(),
                                method = paymentMethod,
                                notes = notes,
                                advanceId = advanceId.takeIf { it.isNotBlank() }
                            )
                        }
                        AddTab.TRANSFER -> {
                            if (selectedAccountId == targetAccountId) {
                                HapticHelper.vibrateError(context)
                                viewModel.showMessage("From and To accounts cannot be the same!")
                                return@Button
                            }
                            viewModel.addTransferTransaction(
                                fromAccountId = selectedAccountId,
                                toAccountId = targetAccountId,
                                amount = amt,
                                date = dateText,
                                notes = notes
                            )
                        }
                    }
                    isSaved = true
                    viewModel.clearAddTransactionDraft()
                    HapticHelper.vibrateSuccess(context)
                    onDismiss()
                },
                enabled = isValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("save_transaction_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = when (selectedTab) {
                        AddTab.EXPENSE -> ExpenseRed
                        AddTab.INCOME -> IncomeGreen
                        AddTab.LEND_MONEY -> LendingIndigo
                        AddTab.BORROW_MONEY -> OutstandingAmber
                        AddTab.INVESTMENT -> OutstandingAmber
                        AddTab.COMPANY_EXPENSE -> CompanySky
                        AddTab.TRANSFER -> TransferSlate
                    }
                )
            ) {
                Text(
                    text = "Save Record",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showAddSubcategoryDialog && selectedCategory != null) {
        val parent = selectedCategory!!
        AlertDialog(
            onDismissRequest = { showAddSubcategoryDialog = false },
            title = { Text("Add Subcategory") },
            text = {
                Column {
                    Text(
                        "Creating a subcategory under '${parent.name}'",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newSubcategoryName,
                        onValueChange = { newSubcategoryName = it },
                        label = { Text("Subcategory Name (e.g. Clothes, Shoes)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newSubcategoryName.trim()
                        if (name.isNotBlank()) {
                            viewModel.addCategory(
                                name = name,
                                type = parent.type,
                                colorHex = parent.colorHex,
                                parentCategoryId = parent.id
                            )
                            showAddSubcategoryDialog = false
                        }
                    }
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddSubcategoryDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
