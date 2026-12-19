package com.example.ui.components

import androidx.compose.ui.window.Dialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.LoanEntity
import com.example.data.local.entity.LoanStatus
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.TransactionType
import com.example.features.reports.FinancialInsight
import com.example.features.reports.MonthlyTrendItem
import com.example.ui.theme.*
import com.example.features.transactions.SmartRulePrompt
import com.example.utils.CurrencyFormatter
import com.example.utils.DateUtils
import com.example.utils.HapticHelper
import androidx.compose.ui.platform.LocalContext
import java.util.Locale
import kotlin.math.roundToInt

val LocalFloatingEffectEnabled = compositionLocalOf { true }

@Composable
fun MetricCard(
    title: String,
    amount: Double,
    icon: ImageVector,
    iconColor: Color,
    backgroundColor: Color = MaterialTheme.colorScheme.surface,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    customValueText: String? = null,
    onClick: (() -> Unit)? = null
) {
    val isFloating = LocalFloatingEffectEnabled.current
    val context = LocalContext.current
    Card(
        modifier = modifier
            .clip(AppShapes.Card)
            .then(
                if (onClick != null) {
                    Modifier.clickable {
                        HapticHelper.vibrateClick(context)
                        onClick()
                    }
                } else Modifier
            ),
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isFloating) 4.dp else 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = customValueText ?: CurrencyFormatter.formatInr(amount),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
        }
    }
}

private val LEND_ID_REGEX = Regex("""#(LEND[-_ ]*\d+)""", RegexOption.IGNORE_CASE)
private val BANK_PREFIX_REGEX = Regex("""^([A-Z]{4}0[A-Z0-9]{6}|UPI|IMPS|NEFT|RTGS|MMT|BIL|POS|ACH)$""", RegexOption.IGNORE_CASE)
private val LEADING_DIGITS_REGEX = Regex("""^\d+\s+""")
private val PAYEE_PREFIX_REGEX = Regex("""^(TO|FROM|BY)\s*:\s*""", RegexOption.IGNORE_CASE)

/**
 * Display-only: turns a raw bank narration such as "YESB0YBLUPI/5050 Tea Shop /XXXX"
 * into "Tea Shop". The stored description is never changed, and anything that does not
 * start with a bank code (IFSC, UPI, IMPS, NEFT...) is returned as it is.
 */
fun cleanTransactionTitle(raw: String): String {
    if (!raw.contains('/')) return raw
    val parts = raw.split('/').map { it.trim() }
    if (parts.isEmpty() || !BANK_PREFIX_REGEX.matches(parts.first())) return raw
    val candidate = parts.drop(1).asSequence()
        .map { it.replace(LEADING_DIGITS_REGEX, "").replace(PAYEE_PREFIX_REGEX, "").trim() }
        .firstOrNull { part ->
            part.length >= 3 &&
                !part.contains("XXX", ignoreCase = true) &&
                !BANK_PREFIX_REGEX.matches(part) &&
                part.count { it.isLetter() || it == ' ' || it == '.' || it == '&' } >= part.length * 0.8
        }
    return candidate ?: raw
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TransactionItemCard(
    transaction: TransactionEntity,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    isSelected: Boolean = false,
    isRevealed: Boolean = false,
    isPrivacyEnabled: Boolean = true,
    onToggleReveal: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val isPositive = transaction.transactionType == TransactionType.INCOME ||
            transaction.transactionType == TransactionType.REFUND ||
            transaction.transactionType == TransactionType.BORROWING ||
            (transaction.transactionType == TransactionType.TRANSFER && transaction.creditAmount > 0)

    val amountColor = when (transaction.transactionType) {
        TransactionType.INCOME, TransactionType.REFUND -> IncomeGreen
        TransactionType.EXPENSE -> ExpenseRed
        TransactionType.LENDING -> LendingIndigo
        TransactionType.BORROWING -> OutstandingAmber
        TransactionType.INVESTMENT -> OutstandingAmber
        TransactionType.TRANSFER -> if (transaction.creditAmount > 0) IncomeGreen else TransferSlate
        else -> MaterialTheme.colorScheme.onSurface
    }

    // Only money in/out keeps its hue on the amount; the avatar stays neutral.
    val avatarTint = MaterialTheme.colorScheme.onSurfaceVariant

    val typeIcon = when (transaction.transactionType) {
        TransactionType.INCOME -> Icons.Default.ArrowDownward
        TransactionType.EXPENSE -> Icons.Default.ArrowUpward
        TransactionType.LENDING -> Icons.Default.Handshake
        TransactionType.BORROWING -> Icons.Default.CallReceived
        TransactionType.INVESTMENT -> Icons.Default.TrendingUp
        TransactionType.TRANSFER -> Icons.Default.SyncAlt
        else -> Icons.Default.Receipt
    }

    val context = LocalContext.current

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShapes.Card)
            .combinedClickable(
                onClick = {
                    HapticHelper.vibrateClick(context)
                    onClick()
                },
                onLongClick = {
                    HapticHelper.vibrateClick(context)
                    onLongClick?.invoke()
                }
            )
            .testTag("transaction_item_${transaction.id}"),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Category / Type Icon Avatar
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(AppShapes.Card)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = typeIcon,
                    contentDescription = transaction.transactionType.name,
                    tint = avatarTint,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Main Content: 2-row layout with perfect horizontal and vertical alignment
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                val displayTitle = remember(transaction.id, transaction.transactionType, transaction.categoryName, transaction.description) {
                    if (transaction.transactionType == TransactionType.LENDING || transaction.categoryName.equals("Lend", ignoreCase = true) || transaction.categoryName.equals("Loans Given", ignoreCase = true)) {
                        val explicitId = transaction.advanceId?.takeIf { it.startsWith("LEND", ignoreCase = true) }
                            ?: transaction.linkedLoanId?.let { "LEND-$it" }
                            ?: LEND_ID_REGEX.find(transaction.notes)?.groupValues?.get(1)
                            ?: LEND_ID_REGEX.find(transaction.description)?.groupValues?.get(1)
                        if (!explicitId.isNullOrBlank()) {
                            val clean = explicitId.uppercase().replace(Regex("[_ ]"), "-")
                            if (clean.startsWith("#")) clean else "#$clean"
                        } else {
                            "#LEND-${transaction.id}"
                        }
                    } else {
                        cleanTransactionTitle(transaction.description)
                    }
                }

                // Line 1: Title on left, Amount on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val prefix = if (isPositive) "+" else if (transaction.transactionType == TransactionType.TRANSFER) "" else "-"
                    PrivacyAmountText(
                        amount = transaction.amount,
                        prefix = prefix,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = amountColor,
                        isRevealed = isRevealed,
                        isPrivacyEnabled = isPrivacyEnabled,
                        onTap = { onToggleReveal?.invoke() }
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Line 2: Category Chip + ID + Date on left, Running Balance on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CategoryChip(
                            categoryName = transaction.categoryName,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!transaction.subcategoryName.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "· ${transaction.subcategoryName}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        val idTag = transaction.advanceId?.takeIf { it.isNotBlank() }
                            ?: transaction.referenceNumber.takeIf { it.startsWith("LEND", true) || it.startsWith("BORROW", true) || it.startsWith("ADV", true) }
                        if (!idTag.isNullOrBlank() && !displayTitle.startsWith("#")) {
                            val tagBg = MaterialTheme.colorScheme.surfaceVariant
                            val tagFg = MaterialTheme.colorScheme.onSurfaceVariant
                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                color = tagBg,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = if (idTag.startsWith("#")) idTag else "#$idTag",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = tagFg,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "· " + DateUtils.formatForDisplay(transaction.transactionDate),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }

                    if (transaction.balanceAfterTransaction != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        PrivacyAmountText(
                            amount = transaction.balanceAfterTransaction,
                            prefix = "Bal: ",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            isRevealed = isRevealed,
                            isPrivacyEnabled = isPrivacyEnabled,
                            onTap = { onToggleReveal?.invoke() }
                        )
                    }
                }
            }

            if (onDelete != null) {
                var confirmDelete by remember { mutableStateOf(false) }
                if (confirmDelete) {
                    ConfirmDeleteDialog(
                        title = "Delete transaction?",
                        message = "'${transaction.description.take(40)}' and the official claim or loan logged from it will be deleted.",
                        onConfirm = onDelete,
                        onDismiss = { confirmDelete = false }
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete transaction",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CategoryChip(
    categoryName: String,
    modifier: Modifier = Modifier,
    colorHex: String? = null
) {
    // Plain grey text: category colors are no longer shown as colored pills,
    // so colorHex is accepted for existing callers but not drawn.
    Text(
        text = categoryName,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SmartRulePromptDialog(
    prompt: SmartRulePrompt,
    onAccept: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var editableKeyword by remember(prompt.keyword) { mutableStateOf(prompt.keyword) }

    // Keyword suggestions extracted from transaction description
    val suggestions = remember(prompt.transactionDescription) {
        if (prompt.transactionDescription.isBlank()) emptyList()
        else {
            prompt.transactionDescription
                .split(" ", "\t", "-", "_", "/", ".", ",")
                .map { it.trim().lowercase() }
                .filter { it.length > 2 }
                .distinct()
                .take(8)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = AppShapes.Card,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = LendingIndigo.copy(alpha = 0.12f),
                        shape = CircleShape,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "Auto rule",
                                tint = LendingIndigo,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Create Auto-Rule?",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Automatically categorize future transactions with matching keyword into ${prompt.categoryName}:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(14.dp))
                OutlinedTextField(
                    value = editableKeyword,
                    onValueChange = { editableKeyword = it },
                    label = { Text("Matching keyword") },
                    singleLine = true,
                    shape = AppShapes.Card,
                    modifier = Modifier.fillMaxWidth()
                )

                if (suggestions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Suggestions from description:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    androidx.compose.foundation.layout.FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        suggestions.forEach { word ->
                            SuggestionChip(
                                onClick = { editableKeyword = word },
                                label = { Text(word, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Target category: ",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    CategoryChip(categoryName = prompt.categoryName)
                }

                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Not now")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (editableKeyword.isNotBlank()) {
                                onAccept(editableKeyword.trim())
                            }
                        },
                        shape = AppShapes.Card,
                        enabled = editableKeyword.isNotBlank()
                    ) {
                        Text("Save rule")
                    }
                }
            }
        }
    }
}


@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionText != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onActionClick,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text(text = actionText)
            }
        }
    }
}

@Composable
fun PrivacyAmountText(
    amount: Double,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    prefix: String = "",
    isRevealed: Boolean = false,
    isPrivacyEnabled: Boolean = true,
    onTap: () -> Unit = {}
) {
    val shouldMask = isPrivacyEnabled && !isRevealed
    val formatted = prefix + CurrencyFormatter.formatInr(amount)
    val context = LocalContext.current

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = isPrivacyEnabled) {
                HapticHelper.vibrateClick(context)
                onTap()
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (shouldMask) {
            Text(
                text = "₹ • • • •",
                style = style,
                color = if (color != Color.Unspecified) color.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                fontWeight = fontWeight ?: style.fontWeight,
                fontSize = if (fontSize != androidx.compose.ui.unit.TextUnit.Unspecified) fontSize else style.fontSize
            )
        } else {
            Text(
                text = formatted,
                style = style,
                color = color,
                fontWeight = fontWeight ?: style.fontWeight,
                fontSize = if (fontSize != androidx.compose.ui.unit.TextUnit.Unspecified) fontSize else style.fontSize
            )
        }

    }
}

@Composable
fun OnboardingPreferencesDialog(
    initialIsDark: Boolean,
    initialPrivacyEnabled: Boolean,
    initialTimeoutSeconds: Int,
    onSave: (isDark: Boolean, privacyEnabled: Boolean, timeoutSeconds: Int) -> Unit
) {
    var isDark by remember { mutableStateOf(initialIsDark) }
    var privacyEnabled by remember { mutableStateOf(initialPrivacyEnabled) }
    var timeoutSeconds by remember { mutableStateOf(initialTimeoutSeconds) }

    Dialog(onDismissRequest = { /* Require user to tap Get Started */ }) {
        Surface(
            shape = AppShapes.Card,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Welcome to Yosan",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Set your personal preferences",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(16.dp))

                // 1. Theme Selection
                Text(
                    text = "1. Choose Theme",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = !isDark,
                        onClick = { isDark = false },
                        label = { Text("Light mode") },
                        leadingIcon = {
                            Icon(Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = isDark,
                        onClick = { isDark = true },
                        label = { Text("Dark mode") },
                        leadingIcon = {
                            Icon(Icons.Default.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                // 2. Privacy Mode (Blur & Hide Balances)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "2. Financial Privacy Blur",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Hide rupee amounts by default; tap to reveal temporarily.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = privacyEnabled,
                        onCheckedChange = { privacyEnabled = it }
                    )
                }

                if (privacyEnabled) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Auto-hide reveal timer:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(3, 5, 10, 15).forEach { seconds ->
                            FilterChip(
                                selected = timeoutSeconds == seconds,
                                onClick = { timeoutSeconds = seconds },
                                label = { Text("${seconds}s") }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = { onSave(isDark, privacyEnabled, timeoutSeconds) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.Card,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("Get started", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun CategoryTransactionsDialog(
    categoryName: String,
    transactions: List<com.example.data.local.entity.TransactionEntity>,
    onDismiss: () -> Unit,
    onTransactionClick: (com.example.data.local.entity.TransactionEntity) -> Unit,
    isRevealed: Boolean = false,
    isPrivacyEnabled: Boolean = false,
    onToggleReveal: (() -> Unit)? = null
) {
    var selectedSubcategoryFilter by remember { mutableStateOf<String?>(null) }
    val uniqueSubcategories = remember(transactions) {
        transactions.mapNotNull { it.subcategoryName?.takeIf { s -> s.isNotBlank() } }.distinct()
    }
    val filteredTxs = remember(transactions, selectedSubcategoryFilter) {
        if (selectedSubcategoryFilter == null) transactions
        else transactions.filter { it.subcategoryName.equals(selectedSubcategoryFilter, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = categoryName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${filteredTxs.size} transaction${if (filteredTxs.size != 1) "s" else ""}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
        },
        text = {
            if (transactions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No transactions found for this category.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (uniqueSubcategories.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = selectedSubcategoryFilter == null,
                                onClick = { selectedSubcategoryFilter = null },
                                label = { Text("All (${transactions.size})") }
                            )
                            uniqueSubcategories.forEach { subcat ->
                                val count = transactions.count { it.subcategoryName.equals(subcat, ignoreCase = true) }
                                FilterChip(
                                    selected = selectedSubcategoryFilter == subcat,
                                    onClick = {
                                        selectedSubcategoryFilter = if (selectedSubcategoryFilter == subcat) null else subcat
                                    },
                                    label = { Text("$subcat ($count)") }
                                )
                            }
                        }
                    }

                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                    ) {
                        items(filteredTxs.size, key = { filteredTxs[it].id }) { index ->
                            val tx = filteredTxs[index]
                            val isIncome = tx.transactionType == com.example.data.local.entity.TransactionType.INCOME || tx.transactionType == com.example.data.local.entity.TransactionType.REFUND
                            val amountColor = if (isIncome) IncomeGreen else ExpenseRed
                            val prefix = if (isIncome) "+" else "-"

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(AppShapes.Card)
                                    .clickable {
                                        onDismiss()
                                        onTransactionClick(tx)
                                    },
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                shape = AppShapes.Card
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = tx.description.ifBlank { "Transaction" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                        val dateAndSub = buildString {
                                            append(tx.transactionDate)
                                            if (!tx.subcategoryName.isNullOrBlank()) {
                                                append(" • ")
                                                append(tx.subcategoryName)
                                            }
                                        }
                                        Text(
                                            text = dateAndSub,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    PrivacyAmountText(
                                        amount = if (isIncome && tx.creditAmount > 0) tx.creditAmount else if (tx.debitAmount > 0) tx.debitAmount else tx.amount,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = amountColor,
                                        prefix = prefix,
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
        shape = AppShapes.Card
    )
}

/**
 * Modern shimmer modifier providing animated skeleton loading effect
 */
@Composable
fun Modifier.shimmerLoading(
    durationMillis: Int = 1200
): Modifier {
    val transition = rememberInfiniteTransition(label = "shimmer_transition")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1400f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_offset"
    )

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val baseColor = if (isDark) DarkSurfaceVariant else LightSurfaceVariant
    val highlightColor = if (isDark) DarkSurfaceContainerHigh else LightBackground

    val shimmerColors = listOf(
        baseColor,
        highlightColor,
        baseColor
    )

    return this.background(
        brush = Brush.linearGradient(
            colors = shimmerColors,
            start = Offset(translateAnim - 450f, translateAnim - 450f),
            end = Offset(translateAnim, translateAnim)
        )
    )
}

@Composable
fun SkeletonBox(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp)
) {
    Box(
        modifier = modifier
            .clip(shape)
            .shimmerLoading()
    )
}

/** One row of a [RankedBarCard]: [key] identifies the row for clicks, [label] is shown. */
data class RankedBarItem(
    val key: String,
    val label: String,
    val amount: Double
)

/** Thin rounded progress track used by ranked bars, budget rows and repaid bars. */
@Composable
fun ThinBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    height: androidx.compose.ui.unit.Dp = 5.dp
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(trackColor)
    ) {
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(f.coerceAtLeast(0.02f))
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color)
            )
        }
    }
}

/**
 * Card listing amounts ranked by size, each with a thin share bar.
 * Shows the top [collapsedCount] rows and a "See all N [itemNoun]" link.
 * [segments] (two labels) adds a switch at the top; the caller owns the selected index.
 */
@Composable
fun RankedBarCard(
    items: List<RankedBarItem>,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    segments: List<String> = emptyList(),
    selectedSegment: Int = 0,
    onSegmentSelected: (Int) -> Unit = {},
    itemNoun: String = "categories",
    collapsedCount: Int = 4,
    emptyMessage: String = "Nothing to show yet.",
    isRevealed: Boolean = false,
    isPrivacyEnabled: Boolean = true,
    onToggleReveal: () -> Unit = {},
    onItemClick: ((RankedBarItem) -> Unit)? = null
) {
    var isExpanded by remember(selectedSegment) { mutableStateOf(false) }
    val total = remember(items) { items.sumOf { it.amount.coerceAtLeast(0.0) } }
    val shown = if (isExpanded || items.size <= collapsedCount) items else items.take(collapsedCount)
    val isFloating = LocalFloatingEffectEnabled.current
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShapes.Card),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isFloating) 3.dp else 0.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (segments.size >= 2) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = AppShapes.Card,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                ) {
                    Row(modifier = Modifier.fillMaxSize().padding(3.dp)) {
                        segments.forEachIndexed { index, label ->
                            val isSelected = index == selectedSegment
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (!isSelected) Color.Transparent
                                        else if (isDark) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                                        else MaterialTheme.colorScheme.surface
                                    )
                                    .clickable {
                                        if (!isSelected) {
                                            HapticHelper.vibrateTick(context)
                                            onSegmentSelected(index)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (title != null || subtitle != null) {
                Spacer(modifier = Modifier.height(10.dp))
            }

            if (items.isEmpty()) {
                Text(
                    text = emptyMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                shown.forEach { item ->
                    val share = if (total > 0.0) (item.amount.coerceAtLeast(0.0) / total).toFloat() else 0f
                    val pct = share * 100f
                    val pctText = when {
                        pct > 0f && pct < 1f -> "<1%"
                        else -> "${pct.roundToInt()}%"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = onItemClick != null) { onItemClick?.invoke(item) }
                            .padding(vertical = 7.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            PrivacyAmountText(
                                amount = item.amount,
                                style = MaterialTheme.typography.bodyMedium,
                                isRevealed = isRevealed,
                                isPrivacyEnabled = isPrivacyEnabled,
                                onTap = onToggleReveal
                            )
                            Text(
                                text = pctText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                                modifier = Modifier.widthIn(min = 40.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        ThinBar(fraction = share)
                    }
                }

                if (items.size > collapsedCount) {
                    Text(
                        text = if (isExpanded) "Show less" else "See all ${items.size} $itemNoun",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { isExpanded = !isExpanded }
                            .padding(vertical = 4.dp, horizontal = 2.dp)
                    )
                }
            }
        }
    }
}

/**
 * The warning shown before anything is deleted. [message] says what goes; deletes can be undone
 * from Undo & action history, which the dialog says unless [undoable] is false.
 */
@Composable
fun ConfirmDeleteDialog(
    title: String,
    message: String,
    confirmLabel: String = "Delete",
    undoable: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                if (undoable) "$message You can undo this from Undo & action history." else "$message This can't be undone."
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
