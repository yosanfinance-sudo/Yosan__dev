package com.example.features.settings

import com.example.ui.theme.AppShapes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Help > "Tour & privacy": one place for the guided spotlight tour and the privacy note.
 * The tour itself and the full welcome & privacy note are the existing ones.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TourAndPrivacySheet(
    onTakeTour: () -> Unit,
    onOpenPrivacyNote: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("tour_privacy_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
        ) {
            Text("Tour & privacy", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "See how Yosan works, and what happens to your data.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))

            SheetSection(icon = Icons.Default.Explore, title = "Product tour") {
                Text(
                    "A short guided walk-through: importing a statement, categories and rules, and where your totals show up.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onTakeTour,
                    shape = AppShapes.Card,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("take_tour_button")
                ) { Text("Take the tour", fontWeight = FontWeight.SemiBold) }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SheetSection(icon = Icons.Default.Shield, title = "Privacy") {
                listOf(
                    "Your records are stored on this phone.",
                    "Google Drive backup is optional, and goes to your own Drive.",
                    "Permissions such as SMS or notifications are asked for only when you turn that feature on.",
                    "Summaries are only as accurate as the records you enter or import."
                ).forEach { line ->
                    Row(modifier = Modifier.padding(vertical = 3.dp)) {
                        Text("•", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenPrivacyNote,
                    shape = AppShapes.Card,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("privacy_note_button")
                ) { Text("Read the welcome & privacy note") }
            }
        }
    }
}

@Composable
private fun SheetSection(icon: ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = AppShapes.Card,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(8.dp))
            content()
        }
    }
}
