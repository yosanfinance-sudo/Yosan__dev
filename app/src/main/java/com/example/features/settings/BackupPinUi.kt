package com.example.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.utils.BackupEncryptionUtil
import com.example.utils.BackupPinPrompter

/** Draws the backup PIN dialogs that backup and restore code asks for. Place once at the app root. */
@Composable
fun BackupPinPromptHost() {
    DisposableEffect(Unit) {
        BackupPinPrompter.attachHost()
        onDispose { BackupPinPrompter.detachHost() }
    }
    val request by BackupPinPrompter.request.collectAsState()
    when (val r = request) {
        is BackupPinPrompter.Request.Create -> BackupPinSetDialog(
            currentPin = null,
            onSave = { r.reply.complete(it) },
            onDismiss = { r.reply.complete(null) }
        )
        is BackupPinPrompter.Request.Enter -> BackupPinEnterDialog(
            error = r.error,
            onSubmit = { r.reply.complete(it) },
            onDismiss = { r.reply.complete(null) },
            onForgot = if (r.forNewBackups) ({ r.reply.complete(BackupPinPrompter.FORGOT_PIN) }) else null
        )
        is BackupPinPrompter.Request.Confirm -> AlertDialog(
            onDismissRequest = { r.reply.complete(null) },
            title = { Text(r.title, fontWeight = FontWeight.SemiBold) },
            text = { Text(r.message, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { Button(onClick = { r.reply.complete(BackupPinPrompter.CONFIRMED) }) { Text("Restore it") } },
            dismissButton = { TextButton(onClick = { r.reply.complete(null) }) { Text("Cancel") } }
        )
        null -> Unit
    }
}

/**
 * Set or change the backup PIN. With [currentPin] the user must type it first.
 */
@Composable
fun BackupPinSetDialog(
    currentPin: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var current by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var usePassphrase by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val isChange = currentPin != null

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (isChange) "Change backup PIN" else "Set a backup PIN", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (isChange) {
                        "New backups will use the new PIN. Backups you already made still need the PIN they were made with."
                    } else {
                        "Your Google Drive and file backups will be locked with this PIN. You'll need it to restore on a new phone."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "If you forget this PIN, backups made with it can't be restored. Yosan can't recover it.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isChange) {
                    PinField(current, { current = it; error = null }, "Current PIN", usePassphrase)
                }
                PinField(pin, { pin = it; error = null }, if (usePassphrase) "New passphrase" else "New PIN (6 or more digits)", usePassphrase)
                PinField(confirm, { confirm = it; error = null }, "Type it again", usePassphrase)
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { usePassphrase = !usePassphrase }) {
                    Text(if (usePassphrase) "Use a number PIN instead" else "Use a passphrase instead")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = pin.trim()
                error = when {
                    isChange && current.trim() != currentPin -> "Current PIN is wrong"
                    !BackupEncryptionUtil.isValidPin(p) -> "Use at least ${BackupEncryptionUtil.MIN_PIN_LENGTH} characters"
                    p != confirm.trim() -> "The two entries don't match"
                    else -> null
                }
                if (error == null) onSave(p)
            }) { Text("Save PIN") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun BackupPinEnterDialog(
    error: String?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    onForgot: (() -> Unit)? = null
) {
    var pin by remember { mutableStateOf("") }
    var usePassphrase by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (onForgot != null) "Enter your backup PIN" else "Enter backup PIN", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (onForgot != null) {
                        "Your backups are already locked with a backup PIN. Enter that PIN so this phone's backups use the same one and open on all your phones."
                    } else {
                        "This backup is locked. Enter the backup PIN it was made with. Nothing changes until it's unlocked."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PinField(pin, { pin = it }, if (usePassphrase) "Passphrase" else "Backup PIN", usePassphrase)
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { usePassphrase = !usePassphrase }) {
                    Text(if (usePassphrase) "Use a number PIN instead" else "I used a passphrase")
                }
                if (onForgot != null) {
                    TextButton(onClick = onForgot) {
                        Text("Forgot it? Set a new PIN")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(pin) }, enabled = pin.isNotBlank()) { Text("Unlock") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PinField(value: String, onChange: (String) -> Unit, label: String, usePassphrase: Boolean) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = if (usePassphrase) KeyboardType.Password else KeyboardType.NumberPassword),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Hide" else "Show"
                )
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}
