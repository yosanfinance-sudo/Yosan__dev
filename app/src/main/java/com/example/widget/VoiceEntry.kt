package com.example.widget

import com.example.ui.theme.AppShapes

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import com.example.data.local.entity.CategorizationRuleEntity
import com.example.features.rules.CategorizationEngine
import com.example.utils.CurrencyFormatter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.CategoryType
import java.util.Locale

/** What a spoken or typed quick entry ("50 tea", "200 on petrol") fills in. Null = leave the field alone. */
data class QuickEntryFill(
    val amountText: String?,
    val description: String?,
    val category: CategoryEntity?,
    val item: VoiceEntryItem? = null
)

/**
 * Shared voice + natural-language entry used by the home-screen widget sheet and the in-app add sheet,
 * so both parse the same way (VoiceEntryParser). Speech goes through the system recognizer, which holds
 * the microphone permission itself.
 */
object VoiceEntry {
    const val PROMPT = "Say it like: 50 tea, or 200 petrol by card"
    const val RETRY_PROMPT = "Didn't catch the amount. Say it again, e.g. 50 tea"
    const val PLACEHOLDER = "Say or type: e.g. 50 tea or 200 on petrol"

    fun speechIntent(prompt: String = PROMPT): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }

    fun formatAmount(amount: Double): String =
        if (amount % 1.0 == 0.0) amount.toLong().toString() else String.format(Locale.US, "%.2f", amount)

    /**
     * Category for an entry: the user's categorization rules first, then the built-in keyword match,
     * else null (saved as Uncategorized). Only top-level categories of the entry's type are considered.
     */
    fun resolveCategory(
        item: VoiceEntryItem,
        categories: List<CategoryEntity>,
        rules: List<CategorizationRuleEntity>
    ): CategoryEntity? {
        val wanted = if (item.kind == VoiceEntryKind.INCOME) CategoryType.INCOME else CategoryType.EXPENSE
        val candidates = categories.filter { it.parentCategoryId == null && it.type == wanted }
        if (item.description.isNotBlank() && rules.isNotEmpty()) {
            val ruled = CategorizationEngine.categorize(item.description, rules, isCredit = item.kind == VoiceEntryKind.INCOME)
            candidates.firstOrNull { it.id == ruled.categoryId }?.let { return it }
        }
        return QuickCashParser.matchCategory(item.suggestedCategoryName, candidates)
    }

    /** Fill for the typed field: the first entry in [text]. */
    fun fill(text: String, categories: List<CategoryEntity>, rules: List<CategorizationRuleEntity> = emptyList()): QuickEntryFill {
        val item = VoiceEntryParser.parse(text, VoiceEntryParser.todayIso()).firstOrNull()
            ?: return QuickEntryFill(null, null, null)
        return QuickEntryFill(
            amountText = if (item.amount > 0.0) formatAmount(item.amount) else null,
            description = item.description.ifBlank { null },
            category = resolveCategory(item, categories, rules),
            item = item
        )
    }
}

/**
 * Returns a function that opens the system speech prompt (en-IN, several alternatives).
 * [onEntries] gets the best parse; if no amount was understood the prompt reopens once before
 * [onNotUnderstood] is called with what was heard, so a wrong value is never saved silently.
 */
@Composable
fun rememberVoiceEntryLauncher(
    onEntries: (heard: String, items: List<VoiceEntryItem>) -> Unit,
    onNotUnderstood: (heard: String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val entriesCallback = rememberUpdatedState(onEntries)
    val failCallback = rememberUpdatedState(onNotUnderstood)
    var retried by remember { mutableStateOf(false) }
    lateinit var relaunch: () -> Unit
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val heardAll = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
            .map { it.trim() }.filter { it.isNotBlank() }
        if (heardAll.isEmpty()) return@rememberLauncherForActivityResult
        val items = VoiceEntryParser.parseBest(heardAll, VoiceEntryParser.todayIso())
        val usable = items.filter { it.amount > 0.0 }
        when {
            usable.isNotEmpty() -> {
                retried = false
                entriesCallback.value(heardAll.first(), usable)
            }
            !retried -> {
                retried = true
                relaunch()
            }
            else -> {
                retried = false
                failCallback.value(heardAll.first())
            }
        }
    }
    relaunch = {
        try {
            launcher.launch(VoiceEntry.speechIntent(VoiceEntry.RETRY_PROMPT))
        } catch (_: Exception) {
            Toast.makeText(context, "Voice recognition unavailable", Toast.LENGTH_SHORT).show()
        }
    }
    return {
        retried = false
        try {
            launcher.launch(VoiceEntry.speechIntent())
        } catch (_: Exception) {
            Toast.makeText(context, "Voice recognition unavailable", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Confirmation after voice capture: amount big, then description, category, date, type and payment.
 * [canSave] = false for entries this host can't save directly (e.g. lend/borrow in the widget).
 */
@Composable
fun VoiceEntryConfirmDialog(
    heard: String,
    items: List<VoiceEntryItem>,
    categoryFor: (VoiceEntryItem) -> CategoryEntity?,
    canSave: (VoiceEntryItem) -> Boolean,
    onSaveAll: () -> Unit,
    onEdit: (VoiceEntryItem) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    cannotSaveHint: String = "Open the app's + to record lending or borrowing."
) {
    val saveable = items.all(canSave)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (items.size == 1) "Save this?" else "Save ${items.size} entries?",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Heard: \u201C$heard\u201D",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                items.forEach { item ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = AppShapes.Card,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = CurrencyFormatter.formatInr(item.amount),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = item.description.ifBlank { "No description" },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            val typeLabel = when (item.kind) {
                                VoiceEntryKind.EXPENSE -> "Expense"
                                VoiceEntryKind.INCOME -> "Income"
                                VoiceEntryKind.LEND -> "Lent" + (item.person?.let { " to $it" } ?: "")
                                VoiceEntryKind.BORROW -> "Borrowed" + (item.person?.let { " from $it" } ?: "")
                            }
                            val details = listOfNotNull(
                                typeLabel,
                                if (item.kind == VoiceEntryKind.EXPENSE || item.kind == VoiceEntryKind.INCOME) {
                                    categoryFor(item)?.name ?: "Uncategorized"
                                } else null,
                                if (item.date == VoiceEntryParser.todayIso()) "Today" else item.date,
                                item.paymentMethod
                            )
                            Text(
                                text = details.joinToString(" \u2022 "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!canSave(item)) {
                                Text(
                                    text = cannotSaveHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onSaveAll, enabled = saveable) {
                Text(if (items.size == 1) "Save" else "Save all")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onRetry) { Text("Try again") }
                TextButton(onClick = { onEdit(items.first()) }) { Text("Edit") }
            }
        }
    )
}

/** The "say or type" field with the mic button, shared by the widget sheet and the add sheet. */
@Composable
fun QuickEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    onMicClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        shape = AppShapes.Card,
        placeholder = {
            Text(
                text = VoiceEntry.PLACEHOLDER,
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
            IconButton(onClick = onMicClick) {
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
}
