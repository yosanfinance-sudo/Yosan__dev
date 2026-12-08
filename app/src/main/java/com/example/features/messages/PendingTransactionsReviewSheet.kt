package com.example.features.messages

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.example.data.local.entity.AccountEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.PendingTransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.transactions.BulkReviewTools
import com.example.features.transactions.FinanceViewModel
import com.example.ui.theme.*
import com.example.utils.CurrencyFormatter
import com.example.utils.DateUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingTransactionsReviewSheet(
    viewModel: FinanceViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pendingList by viewModel.pendingTransactions.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val allTransactions by viewModel.allTransactions.collectAsState()

    var showQuickCategoryDialog by remember { mutableStateOf(false) }
    var quickCategoryParentId by remember { mutableStateOf<Long?>(null) }
    var quickCategoryName by remember { mutableStateOf("") }

    // Conditions for "Approve all" / "Delete all duplicates": only matching rows are listed and acted on
    var bulkFilter by remember { mutableStateOf(BulkReviewTools.PendingFilter()) }
    var showConditions by remember { mutableStateOf(false) }
    var approveIntoAccountId by remember { mutableStateOf<Long?>(null) }
    var showApproveAllConfirm by remember { mutableStateOf(false) }
    var showDeleteDuplicatesConfirm by remember { mutableStateOf(false) }
    val matchingPending = remember(pendingList, bulkFilter, accounts) {
        pendingList.filter { bulkFilter.matches(it, accounts) }
    }
    val duplicatePending = remember(matchingPending, allTransactions) {
        BulkReviewTools.pendingDuplicates(matchingPending, allTransactions)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle() },
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Detected Transactions",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Two-Step Verification: Select Bank & Category before adding",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (pendingList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = IncomeGreen,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "All Caught Up!",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "No pending statements awaiting your review.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (bulkFilter.activeCount > 0) "${matchingPending.size} of ${pendingList.size} match" else "${pendingList.size} Pending Review",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    TextButton(onClick = { showConditions = !showConditions }) {
                        Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (bulkFilter.activeCount > 0) "Conditions (${bulkFilter.activeCount})" else "Conditions",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                AnimatedVisibility(visible = showConditions) {
                    val bankAccounts = remember(pendingList, accounts) {
                        val ids = pendingList.map { it.accountId }.toSet()
                        accounts.filter { it.id in ids }
                    }
                    val hasUnmatched = remember(pendingList, accounts) {
                        pendingList.any { p -> accounts.none { it.id == p.accountId } }
                    }
                    val categoryNames = remember(pendingList) {
                        pendingList.map { it.categoryName }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }.sorted()
                    }
                    BulkConditionsPanel(
                        filter = bulkFilter,
                        onFilterChange = { bulkFilter = it },
                        bankAccounts = bankAccounts,
                        hasUnmatchedBank = hasUnmatched,
                        categoryNames = categoryNames,
                        allAccounts = accounts,
                        approveIntoAccountId = approveIntoAccountId,
                        onApproveIntoChange = { approveIntoAccountId = it }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showDeleteDuplicatesConfirm = true },
                        enabled = duplicatePending.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        shape = AppShapes.Card,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Delete duplicates (${duplicatePending.size})", fontSize = 12.sp, maxLines = 1)
                    }
                    Button(
                        onClick = { showApproveAllConfirm = true },
                        enabled = matchingPending.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        shape = AppShapes.Card,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.DoneAll, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Approve all (${matchingPending.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
                ) {
                    items(matchingPending, key = { it.id }) { pending ->
                        PendingItemCard(
                            pending = pending,
                            categories = categories,
                            accounts = accounts,
                            allTransactions = allTransactions,
                            onAddCategoryClick = { parentId ->
                                quickCategoryParentId = parentId
                                quickCategoryName = ""
                                showQuickCategoryDialog = true
                            },
                            onApprove = { accId, catId, catName, subcatId, subcatName ->
                                viewModel.approvePendingTransaction(
                                    pending = pending,
                                    accountId = accId,
                                    categoryId = catId,
                                    categoryName = catName,
                                    subcategoryId = subcatId,
                                    subcategoryName = subcatName
                                )
                            },
                            onDismiss = {
                                viewModel.dismissPendingTransaction(pending.id)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showApproveAllConfirm) {
        val target = matchingPending
        val intoAccount = accounts.firstOrNull { it.id == approveIntoAccountId }
        AlertDialog(
            onDismissRequest = { showApproveAllConfirm = false },
            title = { Text("Approve ${target.size} transactions?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    buildString {
                        append(if (bulkFilter.activeCount > 0) "Only the ${target.size} detected transactions matching your conditions" else "All ${target.size} detected transactions")
                        append(" will be added to your statement")
                        append(if (intoAccount != null) " under ${intoAccount.bankName.ifBlank { intoAccount.accountName }}." else " with their detected bank and category.")
                        if (duplicatePending.isNotEmpty()) append(" ${duplicatePending.size} of them look like duplicates.")
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showApproveAllConfirm = false
                        viewModel.approveAllPendingTransactions(target, approveIntoAccountId)
                        if (target.size == pendingList.size) onDismiss()
                    },
                    enabled = target.isNotEmpty(),
                    shape = AppShapes.Card
                ) { Text("Approve ${target.size}") }
            },
            dismissButton = {
                TextButton(onClick = { showApproveAllConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteDuplicatesConfirm) {
        val dupes = duplicatePending
        AlertDialog(
            onDismissRequest = { showDeleteDuplicatesConfirm = false },
            title = { Text("Delete ${dupes.size} duplicates?", fontWeight = FontWeight.Bold) },
            text = {
                Text("${dupes.size} detected transactions are already in your statement or repeat another detected message. They will be removed from review; the originals are kept.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteDuplicatesConfirm = false
                        viewModel.dismissPendingTransactions(dupes.map { it.id })
                    },
                    enabled = dupes.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = AppShapes.Card
                ) { Text("Delete ${dupes.size}", color = MaterialTheme.colorScheme.onError) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDuplicatesConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showQuickCategoryDialog) {
        val parent = categories.firstOrNull { it.id == quickCategoryParentId }
        AlertDialog(
            onDismissRequest = { showQuickCategoryDialog = false },
            title = {
                Text(
                    text = if (parent != null) "Add Subcategory under ${parent.name}" else "Add New Category",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    OutlinedTextField(
                        value = quickCategoryName,
                        onValueChange = { quickCategoryName = it },
                        label = { Text("Name") },
                        placeholder = { Text(if (parent != null) "e.g. Dining Out" else "e.g. Groceries") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShapes.Card
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val name = quickCategoryName.trim()
                        if (name.isNotBlank()) {
                            viewModel.addCategory(
                                name = name,
                                type = parent?.type ?: CategoryType.EXPENSE,
                                colorHex = parent?.colorHex ?: "#3B82F6",
                                parentCategoryId = quickCategoryParentId
                            )
                            showQuickCategoryDialog = false
                        }
                    },
                    shape = AppShapes.Card
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { showQuickCategoryDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun PendingItemCard(
    pending: PendingTransactionEntity,
    categories: List<CategoryEntity>,
    accounts: List<AccountEntity>,
    allTransactions: List<com.example.data.local.entity.TransactionEntity>,
    onAddCategoryClick: (Long?) -> Unit,
    onApprove: (Long, Long?, String?, Long?, String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var selectedCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var selectedSubcategory by remember { mutableStateOf<CategoryEntity?>(null) }

    var showRawMessage by remember { mutableStateOf(false) }

    val matchingStatementTx = remember(pending, allTransactions) {
        allTransactions.firstOrNull { existing -> BulkReviewTools.matchesStatement(pending, existing) }
    }

    val isExpense = pending.transactionType == TransactionType.EXPENSE
    val amountColor = if (isExpense) ExpenseRed else IncomeGreen
    val amountPrefix = if (isExpense) "-" else "+"

    val isSmsSource = pending.source.startsWith("SMS", ignoreCase = true)
    val sourceIcon = if (isSmsSource) Icons.Default.Sms else Icons.Default.NotificationsActive
    val sourceBadgeColor = if (isSmsSource) IncomeGreen else LendingIndigo

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.Card,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Source Badge & Timestamp Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = sourceBadgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = sourceIcon,
                            contentDescription = null,
                            tint = sourceBadgeColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = pending.source,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = sourceBadgeColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    text = DateUtils.formatForDisplay(pending.transactionDate),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }

            if (matchingStatementTx != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Already recorded in statement (#${matchingStatementTx.id} on ${matchingStatementTx.transactionDate})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Amount & Description Hero
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pending.description,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    val metadataParts = listOfNotNull(
                        pending.accountOrCardMask?.let { "A/c **$it" },
                        pending.referenceNumber?.let { "Ref: $it" }
                    )
                    if (metadataParts.isNotEmpty()) {
                        Text(
                            text = metadataParts.joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Text(
                    text = "$amountPrefix${CurrencyFormatter.formatInr(pending.amount)}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = amountColor
                )
            }

            // Raw SMS / Notification text accordion
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { showRawMessage = !showRawMessage }
                    .padding(vertical = 2.dp)
            ) {
                Text(
                    text = if (showRawMessage) "Hide message text" else "View original message text",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = if (showRawMessage) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }

            AnimatedVisibility(visible = showRawMessage) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    Text(
                        text = pending.rawMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            Spacer(modifier = Modifier.height(10.dp))

            // 1. Bank Account Selection Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Select Bank Account *",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (selectedAccount == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (selectedAccount == null) {
                    Text(
                        text = "Required",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                accounts.forEach { acc ->
                    val isAccSelected = selectedAccount?.id == acc.id
                    FilterChip(
                        selected = isAccSelected,
                        onClick = { selectedAccount = if (isAccSelected) null else acc },
                        label = { Text(acc.bankName.ifBlank { acc.accountName }, fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isAccSelected) Icons.Default.Check else Icons.Default.AccountBalance,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. Category Selection Chips
            Text(
                text = "Assign Category & Subcategory:",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))

            val rootCats = remember(categories) { categories.filter { it.parentCategoryId == null } }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = {
                        selectedCategory = null
                        selectedSubcategory = null
                    },
                    label = { Text("Uncategorized", fontSize = 12.sp) }
                )
                rootCats.forEach { cat ->
                    val isSelected = selectedCategory?.id == cat.id
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            selectedCategory = if (isSelected) null else cat
                            selectedSubcategory = null
                        },
                        label = { Text(cat.name, fontSize = 12.sp) }
                    )
                }
                AssistChip(
                    onClick = { onAddCategoryClick(null) },
                    label = { Text("+ Category", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(12.dp)) },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.height(32.dp)
                )
            }

            // Subcategories Row (only shown if chosen category actually has subcategories)
            if (selectedCategory != null) {
                val availableSubcats = remember(selectedCategory, categories) {
                    categories.filter { it.parentCategoryId == selectedCategory?.id }
                }
                if (availableSubcats.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sub:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 11.sp
                        )
                        FilterChip(
                            selected = selectedSubcategory == null,
                            onClick = { selectedSubcategory = null },
                            label = { Text("None", fontSize = 11.sp) }
                        )
                        availableSubcats.forEach { subcat ->
                            val isSubSelected = selectedSubcategory?.id == subcat.id
                            FilterChip(
                                selected = isSubSelected,
                                onClick = { selectedSubcategory = if (isSubSelected) null else subcat },
                                label = { Text(subcat.name, fontSize = 11.sp) }
                            )
                        }
                        AssistChip(
                            onClick = { onAddCategoryClick(selectedCategory?.id) },
                            label = { Text("+ Subcategory", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(12.dp)) },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.height(32.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Actions: Approve vs Dismiss
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = AppShapes.Card
                ) {
                    Text(
                        text = if (matchingStatementTx != null) "Dismiss Duplicate" else "Dismiss",
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Button(
                    onClick = {
                        val acc = selectedAccount
                        if (acc == null) {
                            Toast.makeText(context, "Please select a Bank Account first", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        onApprove(
                            acc.id,
                            selectedCategory?.id,
                            selectedCategory?.name ?: "Uncategorized",
                            if (selectedCategory != null) selectedSubcategory?.id else null,
                            if (selectedCategory != null) selectedSubcategory?.name else null
                        )
                    },
                    enabled = selectedAccount != null,
                    modifier = Modifier.weight(1.5f),
                    shape = AppShapes.Card,
                    colors = if (matchingStatementTx != null) ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary
                    ) else ButtonDefaults.buttonColors()
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (matchingStatementTx != null) "Approve Anyway" else "Approve & Add")
                }
            }
        }
    }
}

/**
 * Conditions for bulk actions: bank, type, category, date range and amount range. Shared by the
 * detected-transactions review and the official-expenses "Log all" dialog. "Approve into" is shown
 * only when [onApproveIntoChange] is given; the type row only when [showType].
 */
@Composable
internal fun BulkConditionsPanel(
    filter: BulkReviewTools.PendingFilter,
    onFilterChange: (BulkReviewTools.PendingFilter) -> Unit,
    bankAccounts: List<AccountEntity>,
    hasUnmatchedBank: Boolean,
    categoryNames: List<String>,
    allAccounts: List<AccountEntity> = emptyList(),
    showType: Boolean = true,
    approveIntoAccountId: Long? = null,
    onApproveIntoChange: ((Long?) -> Unit)? = null
) {
    val accountsInList = bankAccounts
    val hasUnmatched = hasUnmatchedBank

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = AppShapes.Card,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ConditionLabel("Bank")
            ChipRow {
                FilterChip(selected = filter.accountId == null, onClick = { onFilterChange(filter.copy(accountId = null)) }, label = { Text("Any", fontSize = 12.sp) })
                accountsInList.forEach { acc ->
                    FilterChip(
                        selected = filter.accountId == acc.id,
                        onClick = { onFilterChange(filter.copy(accountId = if (filter.accountId == acc.id) null else acc.id)) },
                        label = { Text(acc.bankName.ifBlank { acc.accountName }, fontSize = 12.sp) }
                    )
                }
                if (hasUnmatched) {
                    val unmatched = BulkReviewTools.UNMATCHED_ACCOUNT
                    FilterChip(
                        selected = filter.accountId == unmatched,
                        onClick = { onFilterChange(filter.copy(accountId = if (filter.accountId == unmatched) null else unmatched)) },
                        label = { Text("Bank not detected", fontSize = 12.sp) }
                    )
                }
            }

            if (showType) {
            ConditionLabel("Type")
            ChipRow {
                FilterChip(selected = filter.type == null, onClick = { onFilterChange(filter.copy(type = null)) }, label = { Text("Any", fontSize = 12.sp) })
                FilterChip(
                    selected = filter.type == TransactionType.EXPENSE,
                    onClick = { onFilterChange(filter.copy(type = if (filter.type == TransactionType.EXPENSE) null else TransactionType.EXPENSE)) },
                    label = { Text("Debit", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = filter.type == TransactionType.INCOME,
                    onClick = { onFilterChange(filter.copy(type = if (filter.type == TransactionType.INCOME) null else TransactionType.INCOME)) },
                    label = { Text("Credit", fontSize = 12.sp) }
                )
            }
            }

            if (categoryNames.isNotEmpty()) {
                ConditionLabel("Category")
                ChipRow {
                    FilterChip(selected = filter.categoryName == null, onClick = { onFilterChange(filter.copy(categoryName = null)) }, label = { Text("Any", fontSize = 12.sp) })
                    categoryNames.forEach { name ->
                        val isSel = filter.categoryName.equals(name, ignoreCase = true)
                        FilterChip(
                            selected = isSel,
                            onClick = { onFilterChange(filter.copy(categoryName = if (isSel) null else name)) },
                            label = { Text(name, fontSize = 12.sp) }
                        )
                    }
                }
            }

            ConditionLabel("Date range (YYYY-MM-DD)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConditionField(filter.dateFrom, "From", Modifier.weight(1f), isError = filter.dateFrom.isNotBlank() && !BulkReviewTools.isValidDate(filter.dateFrom)) {
                    onFilterChange(filter.copy(dateFrom = it))
                }
                ConditionField(filter.dateTo, "To", Modifier.weight(1f), isError = filter.dateTo.isNotBlank() && !BulkReviewTools.isValidDate(filter.dateTo)) {
                    onFilterChange(filter.copy(dateTo = it))
                }
            }

            ConditionLabel("Amount range (₹)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConditionField(filter.minAmount, "Min", Modifier.weight(1f), isError = filter.minAmount.isNotBlank() && filter.minAmount.toDoubleOrNull() == null, numeric = true) {
                    onFilterChange(filter.copy(minAmount = it))
                }
                ConditionField(filter.maxAmount, "Max", Modifier.weight(1f), isError = filter.maxAmount.isNotBlank() && filter.maxAmount.toDoubleOrNull() == null, numeric = true) {
                    onFilterChange(filter.copy(maxAmount = it))
                }
            }

            if (onApproveIntoChange != null) {
            ConditionLabel("Approve into")
            ChipRow {
                FilterChip(selected = approveIntoAccountId == null, onClick = { onApproveIntoChange(null) }, label = { Text("Detected bank", fontSize = 12.sp) })
                allAccounts.forEach { acc ->
                    FilterChip(
                        selected = approveIntoAccountId == acc.id,
                        onClick = { onApproveIntoChange(if (approveIntoAccountId == acc.id) null else acc.id) },
                        label = { Text(acc.bankName.ifBlank { acc.accountName }, fontSize = 12.sp) }
                    )
                }
            }
            }

            if (filter.activeCount > 0) {
                TextButton(onClick = { onFilterChange(BulkReviewTools.PendingFilter()) }) {
                    Text("Clear conditions", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ConditionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun ConditionField(
    value: String,
    label: String,
    modifier: Modifier,
    isError: Boolean,
    numeric: Boolean = false,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        isError = isError,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = if (numeric) androidx.compose.ui.text.input.KeyboardType.Decimal else androidx.compose.ui.text.input.KeyboardType.Number
        ),
        shape = AppShapes.Card,
        textStyle = MaterialTheme.typography.bodySmall,
        modifier = modifier
    )
}
