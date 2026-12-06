package com.example.features.settings

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** What the user wrote in the feedback / bug report sheet. [rating] is 0 when they didn't rate. */
data class FeedbackDraft(
    val category: String,
    val rating: Int,
    val subject: String,
    val description: String,
    val includeDiagnostics: Boolean
)

/** Builds the email the sheet hands to the user's mail app. */
object FeedbackEmail {
    const val ADDRESS = "yosanfinance@gmail.com"
    const val SUBJECT_MAX = 150
    const val SUBJECT_MIN = 3
    const val DESCRIPTION_MIN = 5

    val CATEGORIES = listOf(
        "BUG_REPORT" to "Bug",
        "STATEMENT_PARSING" to "Statement import",
        "FEATURE_REQUEST" to "Feature idea",
        "GENERAL" to "General"
    )

    fun isBugReport(category: String) = category == "BUG_REPORT" || category == "STATEMENT_PARSING"

    fun label(category: String) = CATEGORIES.firstOrNull { it.first == category }?.second ?: "General"

    fun isValid(subject: String, description: String) =
        subject.trim().length in SUBJECT_MIN..SUBJECT_MAX && description.trim().length >= DESCRIPTION_MIN

    fun subject(draft: FeedbackDraft): String =
        "[Yosan ${if (isBugReport(draft.category)) "Bug" else "Feedback"} - ${label(draft.category)}] ${draft.subject.trim()}"

    /** [diagnostics] is the app/device line, added only when the user left it switched on. */
    fun body(draft: FeedbackDraft, diagnostics: String): String = buildString {
        appendLine("Category: ${label(draft.category)}")
        appendLine("Rating: ${if (draft.rating in 1..5) "${draft.rating} / 5" else "Not rated"}")
        appendLine()
        appendLine(draft.description.trim())
        if (draft.includeDiagnostics) {
            appendLine()
            appendLine("--- App & device ---")
            appendLine(diagnostics)
        }
    }

    fun mailtoUri(draft: FeedbackDraft, diagnostics: String): Uri = Uri.parse(
        "mailto:$ADDRESS?subject=" + Uri.encode(subject(draft)) + "&body=" + Uri.encode(body(draft, diagnostics))
    )
}

/**
 * Send feedback / Report a bug, as a bottom sheet like the + sheet. Stars start empty: rating is
 * optional. [onSend] opens the user's mail app and returns an error message, or null when it opened.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FeedbackSheet(
    initialCategory: String,
    diagnostics: String,
    onDismiss: () -> Unit,
    onSend: (FeedbackDraft) -> String?
) {
    var category by remember { mutableStateOf(initialCategory) }
    var rating by remember { mutableIntStateOf(0) }
    var subject by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var includeDiagnostics by remember { mutableStateOf(true) }
    var sentDraft by remember { mutableStateOf<FeedbackDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val isBug = FeedbackEmail.isBugReport(category)
    val valid = FeedbackEmail.isValid(subject, description)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("feedback_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
        ) {
            sentDraft?.let { sent ->
                SentState(isBug = FeedbackEmail.isBugReport(sent.category), onDone = onDismiss)
                return@Column
            }
            Text(
                if (isBug) "Report a bug" else "Send feedback",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Opens your email app with a message to ${FeedbackEmail.ADDRESS}. Nothing is sent until you send it there.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))
            FieldLabel("What is it about?")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FeedbackEmail.CATEGORIES.forEach { (key, label) ->
                    FilterChip(
                        selected = category == key,
                        onClick = { category = key },
                        label = { Text(label) },
                        modifier = Modifier.testTag("feedback_category_$key")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            FieldLabel(if (isBug) "How is Yosan working for you? (optional)" else "Your rating (optional)")
            Row(verticalAlignment = Alignment.CenterVertically) {
                (1..5).forEach { star ->
                    val filled = star <= rating
                    Icon(
                        imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription = null,
                        tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier
                            .size(40.dp)
                            .padding(4.dp)
                            // Tapping the current rating again clears it
                            .clickable { rating = if (rating == star) 0 else star }
                            .semantics { contentDescription = "Rate $star of 5" }
                            .testTag("feedback_star_$star")
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (rating == 0) "Not rated" else "$rating / 5",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("feedback_rating_label")
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            OutlinedTextField(
                value = subject,
                onValueChange = {
                    subject = it.take(FeedbackEmail.SUBJECT_MAX)
                    error = null
                },
                label = { Text(if (isBug) "What went wrong?" else "Subject") },
                placeholder = { Text(if (isBug) "e.g. App closes when I import a PDF" else "A short summary") },
                supportingText = { Text("${subject.length} / ${FeedbackEmail.SUBJECT_MAX}") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("feedback_subject")
            )
            OutlinedTextField(
                value = description,
                onValueChange = {
                    description = it
                    error = null
                },
                label = { Text(if (isBug) "Steps and what you expected" else "Details") },
                placeholder = {
                    Text(
                        if (isBug) "1. Open…  2. Tap…  It should… but instead…"
                        else "Tell us what you like, or what would make Yosan better"
                    )
                },
                minLines = 4,
                maxLines = 8,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("feedback_description")
            )
            if (isBug) {
                Text(
                    "Please don't paste bank statements, SMS text or account numbers.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Include app & device info", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            diagnostics,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = includeDiagnostics,
                        onCheckedChange = { includeDiagnostics = it },
                        modifier = Modifier.testTag("feedback_diagnostics")
                    )
                }
            }

            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = {
                    val draft = FeedbackDraft(category, rating, subject.trim(), description.trim(), includeDiagnostics)
                    error = onSend(draft)
                    if (error == null) sentDraft = draft
                },
                enabled = valid,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("feedback_send")
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isBug) "Send bug report" else "Send feedback", fontWeight = FontWeight.SemiBold)
            }
            if (!valid) {
                Text(
                    "Add a subject (${FeedbackEmail.SUBJECT_MIN}+ characters) and a few words of detail to send.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

/** Shown once the mail app has opened: the message is drafted, the user sends it from there. */
@Composable
private fun SentState(isBug: Boolean, onDone: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .testTag("feedback_sent")
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(50),
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            if (isBug) "Bug report ready in your email app" else "Feedback ready in your email app",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            "Press send there to reach ${FeedbackEmail.ADDRESS}. Thank you for helping improve Yosan.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = onDone, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("Done")
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}
