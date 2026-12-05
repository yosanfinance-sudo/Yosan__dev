package com.example.features.settings

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

/** What auto tracking is doing right now, shown at the top of Settings > Auto tracking. */
enum class AutoTrackingState { OFF, SMS_AND_NOTIFICATIONS, SMS, NOTIFICATIONS, SMS_PERMISSION_MISSING, NOTIFICATION_ACCESS_MISSING }

object AutoTracking {
    const val MODE_DUAL = "DUAL"
    const val MODE_SMS = "SMS_ONLY"
    const val MODE_NOTIFICATIONS = "NOTIFICATIONS_ONLY"

    fun modeLabel(mode: String): String = when (mode) {
        MODE_SMS -> "SMS only"
        MODE_NOTIFICATIONS -> "Notifications only"
        else -> "SMS + notifications"
    }

    fun usesSms(mode: String) = mode != MODE_NOTIFICATIONS
    fun usesNotifications(mode: String) = mode != MODE_SMS

    fun hasSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasNotificationAccess(context: Context): Boolean =
        android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?.contains(context.packageName) == true

    fun state(enabled: Boolean, mode: String, hasSms: Boolean, hasNotifications: Boolean): AutoTrackingState = when {
        !enabled -> AutoTrackingState.OFF
        usesSms(mode) && !hasSms -> AutoTrackingState.SMS_PERMISSION_MISSING
        usesNotifications(mode) && !hasNotifications -> AutoTrackingState.NOTIFICATION_ACCESS_MISSING
        mode == MODE_SMS -> AutoTrackingState.SMS
        mode == MODE_NOTIFICATIONS -> AutoTrackingState.NOTIFICATIONS
        else -> AutoTrackingState.SMS_AND_NOTIFICATIONS
    }
}

/** Status banner: off / on (with what) / permission missing with a Fix button. */
@Composable
fun AutoTrackingStatusCard(
    state: AutoTrackingState,
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onToggleExpanded: () -> Unit = {}
) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val warn = MaterialTheme.colorScheme.error
    val (icon, tint) = when (state) {
        AutoTrackingState.OFF -> Icons.Default.PauseCircle to muted
        AutoTrackingState.SMS_PERMISSION_MISSING, AutoTrackingState.NOTIFICATION_ACCESS_MISSING -> Icons.Default.ErrorOutline to warn
        else -> Icons.Default.CheckCircle to accent
    }
    val title = when (state) {
        AutoTrackingState.OFF -> "Auto tracking is off"
        AutoTrackingState.SMS_AND_NOTIFICATIONS -> "On • SMS + notifications"
        AutoTrackingState.SMS -> "On • bank SMS"
        AutoTrackingState.NOTIFICATIONS -> "On • payment notifications"
        AutoTrackingState.SMS_PERMISSION_MISSING -> "SMS permission needed"
        AutoTrackingState.NOTIFICATION_ACCESS_MISSING -> "Notification access needed"
    }
    val subtitle = when (state) {
        AutoTrackingState.OFF -> "Only what you add yourself is recorded."
        AutoTrackingState.SMS_AND_NOTIFICATIONS -> "Bank SMS and UPI app alerts are read on this phone. Each one waits for your review."
        AutoTrackingState.SMS -> "Bank SMS are read on this phone. Each one waits for your review."
        AutoTrackingState.NOTIFICATIONS -> "GPay, PhonePe, Paytm and bank alerts are read on this phone. Each one waits for your review."
        AutoTrackingState.SMS_PERMISSION_MISSING -> "Tracking is on, but Android hasn't allowed Yosan to read SMS yet."
        AutoTrackingState.NOTIFICATION_ACCESS_MISSING -> "Tracking is on, but notification access isn't turned on for Yosan."
    }
    val needsFix = state == AutoTrackingState.SMS_PERMISSION_MISSING || state == AutoTrackingState.NOTIFICATION_ACCESS_MISSING
    Surface(
        color = if (needsFix) warn.copy(alpha = 0.06f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        border = if (needsFix) BorderStroke(0.5.dp, warn.copy(alpha = 0.3f)) else null,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .then(if (expanded != null) Modifier.clickable { onToggleExpanded() } else Modifier)
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = muted, fontSize = 12.sp, lineHeight = 16.sp)
            }
            if (needsFix) {
                Spacer(Modifier.width(8.dp))
                Button(onClick = onFix, shape = RoundedCornerShape(10.dp)) { Text("Fix") }
            }
            if (expanded != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Hide settings" else "Show settings",
                    tint = muted
                )
            }
        }
    }
}

/** A single-choice dialog with card-like options (used for tracking mode and time range). */
@Composable
fun <T> TrackingChoiceDialog(
    title: String,
    options: List<Triple<T, String, String?>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (key, label, hint) ->
                    val isSelected = key == selected
                    Surface(
                        color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(if (isSelected) 1.dp else 0.5.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(key) }
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal)
                                if (!hint.isNullOrBlank()) {
                                    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                }
                            }
                            if (isSelected) {
                                Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

/** Permission help with numbered steps (SMS restricted setting, notification access). */
@Composable
fun PermissionStepsDialog(
    icon: ImageVector,
    title: String,
    message: String,
    steps: List<String>,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String,
    onSecondary: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        steps.forEachIndexed { index, step ->
                            Row(verticalAlignment = Alignment.Top) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = CircleShape,
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("${index + 1}", color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(step, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onPrimary) { Text(primaryLabel) } },
        dismissButton = { TextButton(onClick = onSecondary) { Text(secondaryLabel) } }
    )
}

