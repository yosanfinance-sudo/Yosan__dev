package com.example.features.rules

import com.example.features.walkthrough.tourAnchor
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.transactions.FinanceViewModel
import com.example.features.transactions.coordinator.CategoryRuleCoordinator
import com.example.ui.components.EmptyState

/** Order of the type filter chips. */
private val TYPE_ORDER = listOf(
    CategoryType.EXPENSE, CategoryType.INCOME, CategoryType.INVESTMENT,
    CategoryType.LENDING, CategoryType.BORROWING, CategoryType.OTHER
)

/** Colours kept on new categories (charts elsewhere still read colorHex); not shown on this screen. */
private val CATEGORY_COLORS = listOf("#EF4444", "#F59E0B", "#3B82F6", "#10B981", "#8B5CF6", "#EC4899", "#06B6D4", "#94A3B8")

// OTHER is the transfer type (Rotational / Transfers); "Other" read like "other spending"
private fun CategoryType.label(): String =
    if (this == CategoryType.OTHER) "Transfer" else name.lowercase().replaceFirstChar { it.uppercase() }

private fun CategoryType.hint(): String = when (this) {
    CategoryType.EXPENSE -> "Spending. Counts in your expenses and budgets."
    CategoryType.INCOME -> "Money coming in. Counts in your income."
    CategoryType.INVESTMENT -> "Money you invest. Kept out of spending."
    CategoryType.LENDING -> "Money you lend. Tracked under Lend, not spending."
    CategoryType.BORROWING -> "Money you borrow. Tracked under Borrow, not income."
    CategoryType.OTHER -> "Moves between your own accounts. Shown under Rotational / Transfers, not in income or spending."
}

private fun transactionTypeFor(type: CategoryType): TransactionType = when (type) {
    CategoryType.INCOME -> TransactionType.INCOME
    CategoryType.INVESTMENT -> TransactionType.INVESTMENT
    CategoryType.LENDING -> TransactionType.LENDING
    CategoryType.BORROWING -> TransactionType.BORROWING
    CategoryType.OTHER -> TransactionType.TRANSFER
    else -> TransactionType.EXPENSE
}

private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

private fun txInSubcategory(tx: TransactionEntity, sub: CategoryEntity): Boolean =
    tx.subcategoryId == sub.id ||
        (tx.subcategoryId == null && tx.categoryId == sub.parentCategoryId && tx.subcategoryName.equals(sub.name, ignoreCase = true))

private fun txInCategory(tx: TransactionEntity, cat: CategoryEntity): Boolean =
    tx.categoryId == cat.id || tx.categoryName.equals(cat.name, ignoreCase = true)

private fun ruleInCategory(rule: CategorizationRuleEntity, cat: CategoryEntity): Boolean =
    rule.categoryId == cat.id || rule.categoryName.equals(cat.name, ignoreCase = true)

private fun ruleInSubcategory(rule: CategorizationRuleEntity, sub: CategoryEntity): Boolean =
    rule.subcategoryId == sub.id ||
        (rule.categoryId == sub.parentCategoryId && rule.subcategoryName.equals(sub.name, ignoreCase = true))

private sealed interface DeleteTarget {
    data class Rule(val rule: CategorizationRuleEntity) : DeleteTarget
    data class Category(val category: CategoryEntity) : DeleteTarget
    data class Subcategory(val subcategory: CategoryEntity) : DeleteTarget
}

/** Rule editor request: [rule] null means a new rule pre-filled with [categoryId]/[subcategoryId]. */
private data class RuleEditorRequest(
    val rule: CategorizationRuleEntity?,
    val categoryId: Long? = null,
    val subcategoryId: Long? = null
)

/** Category editor request: [category] null means new; [parentId] non-null means a subcategory. */
private data class CategoryEditorRequest(
    val category: CategoryEntity?,
    val parentId: Long?,
    val type: CategoryType
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RulesScreen(
    viewModel: FinanceViewModel,
    modifier: Modifier = Modifier
) {
    val categories by viewModel.categories.collectAsState()
    val rules by viewModel.rules.collectAsState()
    val allTransactions by viewModel.allTransactions.collectAsState()

    var testNarration by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<CategoryType?>(null) }
    var expandedId by remember { mutableStateOf<Long?>(null) }
    var fabMenuOpen by remember { mutableStateOf(false) }
    var ruleEditor by remember { mutableStateOf<RuleEditorRequest?>(null) }
    var categoryEditor by remember { mutableStateOf<CategoryEditorRequest?>(null) }
    var deleteTarget by remember { mutableStateOf<DeleteTarget?>(null) }
    // Transfer-typed categories already reviewed (null until loaded)
    var keptTransferIds by remember { mutableStateOf<Set<Long>?>(null) }
    LaunchedEffect(Unit) { keptTransferIds = viewModel.keptTransferCategoryIds() }

    val roots = remember(categories) { categories.filter { it.parentCategoryId == null }.sortedBy { it.name.lowercase() } }
    val rootIds = remember(roots) { roots.map { it.id }.toSet() }
    val subsByParent = remember(categories) {
        categories.filter { it.parentCategoryId != null }.sortedBy { it.name.lowercase() }.groupBy { it.parentCategoryId!! }
    }
    val presentTypes = remember(roots) { TYPE_ORDER.filter { t -> roots.any { it.type == t } } }
    val visibleRoots = remember(roots, typeFilter) { if (typeFilter == null) roots else roots.filter { it.type == typeFilter } }
    val transferReview = remember(roots, keptTransferIds) {
        keptTransferIds?.let { com.example.features.transactions.coordinator.TransferCategoryReview.toReview(roots, it) }.orEmpty()
    }

    // Rules per root category; rules whose category is gone go to "Unassigned rules"
    val rulesByRoot = remember(rules, roots) {
        val byName = roots.associateBy { it.name.trim().lowercase() }
        val map = mutableMapOf<Long, MutableList<CategorizationRuleEntity>>()
        val orphans = mutableListOf<CategorizationRuleEntity>()
        rules.forEach { r ->
            val owner = if (r.categoryId in rootIds) r.categoryId else byName[r.categoryName.trim().lowercase()]?.id
            if (owner != null) map.getOrPut(owner) { mutableListOf() }.add(r) else orphans.add(r)
        }
        map.values.forEach { list -> list.sortBy { it.keyword.lowercase() } }
        map to orphans.sortedBy { it.keyword.lowercase() }
    }

    val txCountByCategory = remember(allTransactions, roots) {
        roots.associate { cat -> cat.id to allTransactions.count { txInCategory(it, cat) } }
    }
    val txCountBySub = remember(allTransactions, subsByParent) {
        subsByParent.values.flatten().associate { sub -> sub.id to allTransactions.count { txInSubcategory(it, sub) } }
    }

    val testResult = remember(testNarration, rules) {
        if (testNarration.isNotBlank()) CategorizationEngine.categorize(testNarration, rules, false) else null
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.undoSnackbarEvent.collect { event ->
            val result = snackbarHostState.showSnackbar(
                message = event.message,
                actionLabel = "Undo",
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.undoAction(event.actionId)
            }
        }
    }

    val expandedRoot = roots.firstOrNull { it.id == expandedId }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("rules_screen")
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 120.dp)
        ) {
            // 1. Tester
            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).tourAnchor("rules_tester")) {
                    OutlinedTextField(
                        value = testNarration,
                        onValueChange = { testNarration = it },
                        placeholder = { Text("Try a description") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (testNarration.isNotEmpty()) {
                                IconButton(onClick = { testNarration = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                    if (testResult != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val detected = if (!testResult.subcategoryName.isNullOrBlank()) {
                                        "${testResult.categoryName} › ${testResult.subcategoryName}"
                                    } else testResult.categoryName
                                    Text(detected, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    testResult.matchedRule?.let { r ->
                                        Text(
                                            "Matched \"${r.keyword}\"",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    text = "${(testResult.confidence * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (testResult.confidence > 0.8f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // 2. Type filter chips
            if (presentTypes.size > 1) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = typeFilter == null,
                            onClick = { typeFilter = null },
                            label = { Text("All") }
                        )
                        presentTypes.forEach { t ->
                            FilterChip(
                                selected = typeFilter == t,
                                onClick = { typeFilter = if (typeFilter == t) null else t },
                                label = { Text(t.label()) }
                            )
                        }
                    }
                }
            }

            // Categories typed as transfers by mistake before 1.1.59: ask, never change silently
            if (transferReview.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 5.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                if (transferReview.size == 1) "1 category counts as transfers" else "${transferReview.size} categories count as transfers",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${transferReview.joinToString { it.name }}: their transactions show under Rotational / Transfers, not in spending. Move them to Expense?",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = {
                                    val ids = transferReview.map { it.id }
                                    keptTransferIds = keptTransferIds.orEmpty() + ids
                                    viewModel.keepTransferCategories(ids)
                                }) { Text("Keep as transfers") }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = { viewModel.retypeCategories(transferReview.map { it.id }, CategoryType.EXPENSE) },
                                    shape = RoundedCornerShape(12.dp)
                                ) { Text("Move to Expense") }
                            }
                        }
                    }
                }
            }

            // 3. Category cards
            if (roots.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Outlined.Category,
                        title = "No categories yet",
                        description = "Create a category, then add keywords so statements fill it automatically.",
                        actionText = "Add category",
                        onActionClick = { categoryEditor = CategoryEditorRequest(null, null, typeFilter ?: CategoryType.EXPENSE) }
                    )
                }
            } else {
                items(visibleRoots, key = { it.id }) { cat ->
                    val (ruleMap, _) = rulesByRoot
                    CategoryCard(
                        category = cat,
                        subcategories = subsByParent[cat.id].orEmpty(),
                        rules = ruleMap[cat.id].orEmpty(),
                        txCount = txCountByCategory[cat.id] ?: 0,
                        txCountBySub = txCountBySub,
                        expanded = expandedId == cat.id,
                        onToggle = { expandedId = if (expandedId == cat.id) null else cat.id },
                        onEdit = { categoryEditor = CategoryEditorRequest(cat, null, cat.type) },
                        onDelete = { deleteTarget = DeleteTarget.Category(cat) },
                        onEditSub = { sub -> categoryEditor = CategoryEditorRequest(sub, cat.id, cat.type) },
                        onDeleteSub = { sub -> deleteTarget = DeleteTarget.Subcategory(sub) },
                        onEditRule = { r -> ruleEditor = RuleEditorRequest(r) },
                        onDeleteRule = { r -> deleteTarget = DeleteTarget.Rule(r) },
                        onAddRule = { ruleEditor = RuleEditorRequest(null, cat.id) },
                        onAddSub = { categoryEditor = CategoryEditorRequest(null, cat.id, cat.type) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)
                    )
                }
            }

            // 4. Unassigned rules
            val orphans = rulesByRoot.second
            if (orphans.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 5.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("Unassigned rules", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "Their category no longer exists. Tap one to pick a new category.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                orphans.forEach { r ->
                                    RuleChip(
                                        rule = r,
                                        showCategory = true,
                                        onClick = { ruleEditor = RuleEditorRequest(r) },
                                        onRemove = { deleteTarget = DeleteTarget.Rule(r) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Single "+ Add" FAB with a menu
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 16.dp)
        ) {
            ExtendedFloatingActionButton(
                onClick = { fabMenuOpen = true },
                modifier = Modifier.tourAnchor("rules_add"),
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Add") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 2.dp)
            )
            DropdownMenu(expanded = fabMenuOpen, onDismissRequest = { fabMenuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Category") },
                    onClick = {
                        fabMenuOpen = false
                        categoryEditor = CategoryEditorRequest(null, null, typeFilter ?: CategoryType.EXPENSE)
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (expandedRoot != null) "Subcategory in ${expandedRoot.name}" else "Subcategory") },
                    enabled = roots.isNotEmpty(),
                    onClick = {
                        fabMenuOpen = false
                        val parent = expandedRoot ?: visibleRoots.firstOrNull() ?: roots.first()
                        categoryEditor = CategoryEditorRequest(null, parent.id, parent.type)
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (expandedRoot != null) "Rule for ${expandedRoot.name}" else "Rule") },
                    enabled = roots.isNotEmpty(),
                    onClick = {
                        fabMenuOpen = false
                        ruleEditor = RuleEditorRequest(null, expandedRoot?.id ?: visibleRoots.firstOrNull()?.id)
                    }
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 84.dp)
        )
    }

    ruleEditor?.let { req ->
        RuleEditorDialog(
            request = req,
            categories = categories,
            rules = rules,
            allTransactions = allTransactions,
            onDismiss = { ruleEditor = null },
            onSave = { keyword, cat, sub, active ->
                val editing = req.rule
                if (editing != null) {
                    val updated = editing.copy(
                        keyword = keyword,
                        categoryId = cat.id,
                        categoryName = cat.name,
                        subcategoryId = sub?.id,
                        subcategoryName = sub?.name,
                        transactionType = transactionTypeFor(cat.type),
                        isActive = active,
                        updatedAt = System.currentTimeMillis()
                    )
                    val onlyToggled = updated.copy(isActive = editing.isActive, updatedAt = editing.updatedAt) == editing
                    if (onlyToggled) {
                        if (active != editing.isActive) viewModel.toggleRule(editing.id, active)
                    } else {
                        viewModel.updateRule(updated)
                    }
                } else {
                    viewModel.addRule(keyword, cat, 10, MatchType.CONTAINS, sub?.id, sub?.name)
                }
                ruleEditor = null
            },
            onDelete = { r ->
                ruleEditor = null
                deleteTarget = DeleteTarget.Rule(r)
            }
        )
    }

    categoryEditor?.let { req ->
        CategoryEditorDialog(
            request = req,
            roots = roots,
            onDismiss = { categoryEditor = null },
            onSave = { name, type, parentId, keywords ->
                val editing = req.category
                if (editing != null) {
                    viewModel.updateCategory(
                        editing.copy(
                            name = name,
                            type = if (parentId != null) (roots.firstOrNull { it.id == parentId }?.type ?: type) else type,
                            parentCategoryId = parentId,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    if (keywords.isNotEmpty()) {
                        val parent = roots.firstOrNull { it.id == parentId }
                        keywords.forEach { kw ->
                            if (parent != null) {
                                viewModel.addRule(kw, parent, 10, MatchType.CONTAINS, editing.id, name)
                            } else {
                                viewModel.addRule(kw, editing.copy(name = name, type = type), 10, MatchType.CONTAINS)
                            }
                        }
                    }
                } else {
                    val parentType = roots.firstOrNull { it.id == parentId }?.type
                    val used = categories.map { it.colorHex.uppercase() }.toSet()
                    val color = CATEGORY_COLORS.firstOrNull { it.uppercase() !in used } ?: CATEGORY_COLORS[categories.size % CATEGORY_COLORS.size]
                    viewModel.addCategory(name, parentType ?: type, color, parentId, keywords)
                    if (parentId != null) expandedId = parentId
                }
                categoryEditor = null
            }
        )
    }

    deleteTarget?.let { target ->
        DeleteSheet(
            target = target,
            categories = categories,
            rules = rules,
            allTransactions = allTransactions,
            onDismiss = { deleteTarget = null },
            onDeleteRule = { r, keep -> viewModel.deleteRule(r.id, keepPastTransactions = keep) },
            onDeleteCategory = { cat, moveTo ->
                if (moveTo != null) {
                    viewModel.reassignAndDeleteCategory(cat.id, moveTo.id, moveTo.name)
                } else {
                    viewModel.deleteCategory(cat.id)
                }
                if (expandedId == cat.id) expandedId = null
            },
            onDeleteSubcategory = { sub, moveTo -> viewModel.moveSubcategoryAndDelete(sub.id, moveTo?.id) }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryCard(
    category: CategoryEntity,
    subcategories: List<CategoryEntity>,
    rules: List<CategorizationRuleEntity>,
    txCount: Int,
    txCountBySub: Map<Long, Int>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onEditSub: (CategoryEntity) -> Unit,
    onDeleteSub: (CategoryEntity) -> Unit,
    onEditRule: (CategorizationRuleEntity) -> Unit,
    onDeleteRule: (CategorizationRuleEntity) -> Unit,
    onAddRule: () -> Unit,
    onAddSub: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, if (expanded) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    category.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${category.type.label()} • ${plural(subcategories.size, "sub", "subs")} • ${plural(rules.size, "rule")} • ${plural(txCount, "txn")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More for ${category.name}")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Edit") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = { menuOpen = false; onEdit() }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() }
                    )
                }
            }
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp)
            )
        }

        if (expanded) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                SectionLabel("Subcategories")
                if (subcategories.isEmpty()) {
                    Text("None yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                subcategories.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onEditSub(sub) }
                            .padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(sub.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(
                            plural(txCountBySub[sub.id] ?: 0, "txn"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(onClick = { onDeleteSub(sub) }) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete ${sub.name}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                TextButton(onClick = onAddSub, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Subcategory")
                }

                Spacer(modifier = Modifier.height(6.dp))
                SectionLabel("Auto-fill when description has")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rules.forEach { r ->
                        RuleChip(
                            rule = r,
                            showCategory = false,
                            onClick = { onEditRule(r) },
                            onRemove = { onDeleteRule(r) }
                        )
                    }
                    AssistChip(
                        onClick = onAddRule,
                        label = { Text("Rule") },
                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        shape = RoundedCornerShape(50)
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp)
    )
}

@Composable
private fun RuleChip(
    rule: CategorizationRuleEntity,
    showCategory: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val target = buildString {
        if (showCategory) append(rule.categoryName)
        if (!rule.subcategoryName.isNullOrBlank()) {
            if (isNotEmpty()) append(" › ")
            append(rule.subcategoryName)
        }
    }
    val text = buildString {
        append(rule.keyword)
        if (target.isNotEmpty()) append(" → ").append(target)
        if (!rule.isActive) append(" (paused)")
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .alpha(if (rule.isActive) 1f else 0.5f)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 220.dp)
            )
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Delete rule ${rule.keyword}",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleEditorDialog(
    request: RuleEditorRequest,
    categories: List<CategoryEntity>,
    rules: List<CategorizationRuleEntity>,
    allTransactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onSave: (keyword: String, category: CategoryEntity, subcategory: CategoryEntity?, active: Boolean) -> Unit,
    onDelete: (CategorizationRuleEntity) -> Unit
) {
    val editingRule = request.rule
    val rootCategories = remember(categories) { categories.filter { it.parentCategoryId == null }.sortedBy { it.name.lowercase() } }
    var keyword by remember(request) { mutableStateOf(editingRule?.keyword ?: "") }
    var active by remember(request) { mutableStateOf(editingRule?.isActive ?: true) }
    var selectedCategory by remember(request) {
        val wantedId = editingRule?.categoryId ?: request.categoryId
        mutableStateOf(rootCategories.firstOrNull { it.id == wantedId } ?: rootCategories.firstOrNull())
    }
    var selectedSubcategory by remember(request) {
        val wantedSub = editingRule?.subcategoryId ?: request.subcategoryId
        mutableStateOf(categories.firstOrNull { it.id == wantedSub && it.parentCategoryId != null })
    }

    // All unique words from transaction descriptions, for keyword suggestions
    val allDescriptionWords = remember(allTransactions) {
        allTransactions
            .flatMap { tx ->
                tx.description.split(" ", "\t", "-", "_", "/", ".", ",")
                    .map { it.trim().lowercase() }
                    .filter { it.length > 2 }
            }
            .distinct()
            .sorted()
    }
    val keywordSuggestions = remember(keyword, allDescriptionWords) {
        val k = keyword.trim().lowercase()
        if (k.isBlank()) emptyList() else allDescriptionWords.filter { it.contains(k) && it != k }.take(8)
    }
    val existingMatches = remember(keyword, rules, editingRule) {
        val norm = keyword.trim().lowercase()
        if (norm.isBlank()) emptyList()
        else rules.filter { r -> r.id != editingRule?.id && r.isActive && r.keyword.trim().equals(norm, ignoreCase = true) }
    }
    val availableSubcategories = remember(categories, selectedCategory) {
        selectedCategory?.let { sel -> categories.filter { it.parentCategoryId == sel.id }.sortedBy { it.name.lowercase() } } ?: emptyList()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Text(
                    text = if (editingRule != null) "Edit rule" else "New rule",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("When description has (e.g. swiggy)") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                if (keywordSuggestions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        keywordSuggestions.forEach { suggestion ->
                            SuggestionChip(
                                onClick = { keyword = suggestion },
                                label = { Text(suggestion, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
                if (existingMatches.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Also used for ${existingMatches.map { it.categoryName }.distinct().joinToString(", ")}.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                SectionLabel("Fill as category")
                LazyColumn(modifier = Modifier.heightIn(max = 160.dp)) {
                    items(rootCategories, key = { it.id }) { cat ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedCategory = cat
                                    selectedSubcategory = null
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedCategory?.id == cat.id,
                                onClick = {
                                    selectedCategory = cat
                                    selectedSubcategory = null
                                }
                            )
                            Text(cat.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(cat.type.label(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (availableSubcategories.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    SectionLabel("Subcategory (optional)")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = selectedSubcategory == null,
                            onClick = { selectedSubcategory = null },
                            label = { Text("None") }
                        )
                        availableSubcategories.forEach { sub ->
                            val isSel = selectedSubcategory?.id == sub.id
                            FilterChip(
                                selected = isSel,
                                onClick = { selectedSubcategory = if (isSel) null else sub },
                                label = { Text(sub.name) }
                            )
                        }
                    }
                }

                if (editingRule != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { active = !active },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Rule active", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (active) "Fills new transactions automatically" else "Paused: new transactions are not filled",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = active, onCheckedChange = { active = it })
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (editingRule != null) {
                        TextButton(
                            onClick = { onDelete(editingRule) },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text("Delete rule") }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val cat = selectedCategory ?: return@Button
                            if (keyword.isNotBlank()) onSave(keyword.trim(), cat, selectedSubcategory, active)
                        },
                        shape = RoundedCornerShape(12.dp),
                        enabled = keyword.isNotBlank() && selectedCategory != null
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryEditorDialog(
    request: CategoryEditorRequest,
    roots: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (name: String, type: CategoryType, parentId: Long?, keywords: List<String>) -> Unit
) {
    val editing = request.category
    val isSub = request.parentId != null
    var name by remember(request) { mutableStateOf(editing?.name ?: "") }
    var type by remember(request) { mutableStateOf(request.type) }
    var parentId by remember(request) { mutableStateOf(request.parentId) }
    var keywords by remember(request) { mutableStateOf("") }
    val parentChoices = remember(roots, type) { roots.filter { it.type == type && it.id != editing?.id } }
    val title = when {
        editing != null && isSub -> "Edit subcategory"
        editing != null -> "Edit category"
        isSub -> "New subcategory"
        else -> "New category"
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                if (!isSub) {
                    Spacer(modifier = Modifier.height(14.dp))
                    SectionLabel("Type")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TYPE_ORDER.forEach { t ->
                            FilterChip(
                                selected = type == t,
                                onClick = { type = t },
                                label = { Text(t.label()) }
                            )
                        }
                    }
                    Text(
                        type.hint(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                } else if (parentChoices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    SectionLabel("Inside category")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        parentChoices.forEach { p ->
                            FilterChip(
                                selected = parentId == p.id,
                                onClick = { parentId = p.id },
                                label = { Text(p.name) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                OutlinedTextField(
                    value = keywords,
                    onValueChange = { keywords = it },
                    label = { Text("Auto-fill keywords (comma-separated)") },
                    placeholder = { Text("e.g. swiggy, zomato") },
                    supportingText = { Text("Each keyword becomes a rule") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val kws = keywords.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
                            onSave(name.trim(), type, if (isSub) parentId else null, kws)
                        },
                        shape = RoundedCornerShape(12.dp),
                        enabled = name.isNotBlank() && (!isSub || parentId != null)
                    ) {
                        Text(if (editing != null) "Save" else "Create")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DeleteSheet(
    target: DeleteTarget,
    categories: List<CategoryEntity>,
    rules: List<CategorizationRuleEntity>,
    allTransactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onDeleteRule: (CategorizationRuleEntity, keepPast: Boolean) -> Unit,
    onDeleteCategory: (CategoryEntity, moveTo: CategoryEntity?) -> Unit,
    onDeleteSubcategory: (CategoryEntity, moveTo: CategoryEntity?) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Option 0 is always the safe default
    var option by remember(target) { mutableIntStateOf(0) }
    var moveTo by remember(target) { mutableStateOf<CategoryEntity?>(null) }

    val title: String
    val summary: String?
    val affected: Boolean
    val options: List<String>
    var moveChoices: List<CategoryEntity> = emptyList()
    var allowNoSubChoice = false

    when (target) {
        is DeleteTarget.Rule -> {
            val r = target.rule
            val n = remember(r, allTransactions) { allTransactions.count { CategoryRuleCoordinator.ruleFilledTransaction(r, it) } }
            val asText = if (!r.subcategoryName.isNullOrBlank()) "${r.categoryName} › ${r.subcategoryName}" else r.categoryName
            title = "Delete rule \"${r.keyword}\"?"
            summary = "It filled ${plural(n, "past transaction")} as $asText."
            affected = n > 0
            options = listOf("Keep them as ${r.categoryName}", "Re-check them")
        }
        is DeleteTarget.Category -> {
            val c = target.category
            val subs = remember(c, categories) { categories.count { it.parentCategoryId == c.id } }
            val ruleCount = remember(c, rules) { rules.count { ruleInCategory(it, c) } }
            val txs = remember(c, allTransactions) { allTransactions.count { txInCategory(it, c) } }
            moveChoices = remember(c, categories) {
                categories.filter { it.parentCategoryId == null && it.id != c.id && it.type == c.type }.sortedBy { it.name.lowercase() }
            }
            title = "Delete \"${c.name}\"?"
            summary = "${plural(subs, "subcategory", "subcategories")} • ${plural(ruleCount, "rule")} • ${plural(txs, "transaction")}"
            affected = subs + ruleCount + txs > 0
            options = if (moveChoices.isNotEmpty()) {
                listOf("Move everything to another category", "Delete with its rules")
            } else {
                listOf("Delete with its rules")
            }
        }
        is DeleteTarget.Subcategory -> {
            val s = target.subcategory
            val ruleCount = remember(s, rules) { rules.count { ruleInSubcategory(it, s) } }
            val txs = remember(s, allTransactions) { allTransactions.count { txInSubcategory(it, s) } }
            moveChoices = remember(s, categories) {
                categories.filter { it.parentCategoryId == s.parentCategoryId && it.id != s.id }.sortedBy { it.name.lowercase() }
            }
            allowNoSubChoice = true
            title = "Delete \"${s.name}\"?"
            summary = "${plural(ruleCount, "rule")} • ${plural(txs, "transaction")}"
            affected = ruleCount + txs > 0
            options = listOf("Move to another subcategory", "Remove subcategory")
        }
    }

    val isMoveOption = option == 0 && when (target) {
        is DeleteTarget.Category -> moveChoices.isNotEmpty()
        is DeleteTarget.Subcategory -> true
        is DeleteTarget.Rule -> false
    }
    LaunchedEffect(target, moveChoices) {
        if (moveTo == null) moveTo = moveChoices.firstOrNull()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (affected && summary != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(12.dp))
                options.forEachIndexed { idx, label ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { option = idx }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == idx, onClick = { option = idx })
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (isMoveOption) {
                    Spacer(modifier = Modifier.height(4.dp))
                    SectionLabel("Move to")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 12.dp)
                    ) {
                        if (allowNoSubChoice) {
                            FilterChip(
                                selected = moveTo == null,
                                onClick = { moveTo = null },
                                label = { Text("No subcategory") }
                            )
                        }
                        moveChoices.forEach { c ->
                            FilterChip(
                                selected = moveTo?.id == c.id,
                                onClick = { moveTo = c },
                                label = { Text(c.name) }
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(6.dp))
                Text("Nothing else uses it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(modifier = Modifier.height(20.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        when (target) {
                            is DeleteTarget.Rule -> onDeleteRule(target.rule, !affected || option == 0)
                            is DeleteTarget.Category -> onDeleteCategory(target.category, if (affected && isMoveOption) moveTo else null)
                            is DeleteTarget.Subcategory -> onDeleteSubcategory(target.subcategory, if (affected && isMoveOption) moveTo else null)
                        }
                        onDismiss()
                    },
                    enabled = !(affected && isMoveOption && target is DeleteTarget.Category && moveTo == null),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (affected && isMoveOption) "Move & delete" else "Delete")
                }
            }
        }
    }
}
