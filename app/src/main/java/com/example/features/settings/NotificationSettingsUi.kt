package com.example.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.features.notifications.NotificationPrefs
import com.example.features.notifications.NotificationType
import com.example.features.notifications.YosanNotifier
import com.example.utils.CurrencyFormatter

private fun iconFor(type: NotificationType): ImageVector = when (type) {
    NotificationType.UPDATES -> Icons.Default.SystemUpdate
    NotificationType.BUDGET -> Icons.Default.PieChart
    NotificationType.BIG_SPEND -> Icons.Default.TrendingUp
    NotificationType.LEND_DUE -> Icons.Default.Handshake
    NotificationType.BILLS -> Icons.Default.CalendarMonth
    NotificationType.UNCATEGORISED -> Icons.Default.Category
    NotificationType.BACKUP -> Icons.Default.Backup
    NotificationType.DAILY_SUMMARY -> Icons.Default.Today
    NotificationType.WEEKLY_SUMMARY -> Icons.Default.ReceiptLong
}

/** Settings > General > Notifications: one switch per notification type. */
@Composable
fun NotificationSettingsGroup() {
    val context = LocalContext.current
    val prefs = remember { NotificationPrefs(context) }
    val switches = remember { mutableStateMapOf<NotificationType, Boolean>().apply { NotificationType.entries.forEach { put(it, prefs.isEnabled(it)) } } }
    var bigSpendLimit by remember { mutableStateOf(prefs.bigSpendLimit) }
    var showLimitDialog by remember { mutableStateOf(false) }
    // Collapsed behind the status row, like Auto tracking (not saved across visits)
    var expanded by remember { mutableStateOf(false) }

    // Re-check permission when returning from system settings
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val canPost = remember(resumeTick) { YosanNotifier.canPost(context) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        resumeTick++
        // Denied before or blocked: Android shows nothing, so open the app's notification settings
        if (!granted) YosanNotifier.openSystemSettings(context)
    }
    fun askToAllow() {
        prefs.permissionAsked = true
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && !YosanNotifier.hasPermission(context)) {
            permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            YosanNotifier.openSystemSettings(context)
        }
    }

    val types = NotificationType.entries.filter { it != NotificationType.UPDATES || com.example.BuildConfig.FLAVOR == "github" }

    AppleSettingsGroup(
        title = "Notifications",
        footer = "Alerts are worked out on this phone from your own data. Each one opens the related screen when tapped."
    ) {
        val onCount = types.count { switches[it] == true }
        NotificationStatusRow(
            blocked = !canPost,
            onCount = onCount,
            total = types.size,
            expanded = expanded,
            onToggle = { expanded = !expanded },
            onAllow = { askToAllow() }
        )
        if (expanded) {
        AppleDivider()
        types.forEachIndexed { index, type ->
            if (index > 0) AppleDivider()
            val on = switches[type] == true
            val subtitle = if (type == NotificationType.BIG_SPEND) {
                "One expense of ${CurrencyFormatter.formatInr(bigSpendLimit, includeDecimals = false)} or more. Tap to change."
            } else type.description
            AppleSettingsRow(
                title = type.title,
                subtitle = subtitle,
                icon = iconFor(type),
                iconBgColor = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                iconTint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                showChevron = false,
                onClick = if (type == NotificationType.BIG_SPEND) ({ showLimitDialog = true }) else null,
                trailing = {
                    Switch(
                        checked = on,
                        onCheckedChange = { enabled ->
                            switches[type] = enabled
                            prefs.setEnabled(type, enabled)
                            if (enabled && !canPost) askToAllow()
                        }
                    )
                }
            )
        }
        }
    }

    if (showLimitDialog) {
        var text by remember { mutableStateOf(bigSpendLimit.toLong().toString()) }
        val value = text.toDoubleOrNull()
        AlertDialog(
            onDismissRequest = { showLimitDialog = false },
            icon = { Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Big spend limit") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Get an alert when a single expense is this amount or more.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { new -> text = new.filter { it.isDigit() }.take(9) },
                        prefix = { Text("₹") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = value != null && value >= 1.0,
                    onClick = {
                        val limit = value ?: return@Button
                        prefs.bigSpendLimit = limit
                        bigSpendLimit = limit
                        showLimitDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showLimitDialog = false }) { Text("Cancel") } }
        )
    }
}

/** One-line summary of notifications; tap to show the switches. */
@Composable
private fun NotificationStatusRow(
    blocked: Boolean,
    onCount: Int,
    total: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    onAllow: () -> Unit
) {
    val (title, subtitle) = when {
        blocked -> "Notifications blocked" to "Android isn't letting Yosan notify you"
        onCount == 0 -> "Notifications off" to "All alert types are switched off"
        else -> "On • $onCount of $total types" to "Updates, budgets, reminders and summaries"
    }
    AppleSettingsRow(
        title = title,
        subtitle = subtitle,
        icon = if (blocked || onCount == 0) Icons.Default.NotificationsOff else Icons.Default.NotificationsActive,
        iconBgColor = when {
            blocked -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
            onCount == 0 -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
            else -> MaterialTheme.colorScheme.primary
        },
        iconTint = when {
            blocked -> MaterialTheme.colorScheme.error
            onCount == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onPrimary
        },
        showChevron = false,
        onClick = onToggle,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (blocked) {
                    Button(onClick = onAllow) { Text("Allow") }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Hide notification settings" else "Show notification settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}
