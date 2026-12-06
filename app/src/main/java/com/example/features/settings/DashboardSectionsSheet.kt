package com.example.features.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.features.dashboard.DashboardCardConfigManager
import com.example.features.dashboard.DashboardCardItem
import kotlin.math.roundToInt

/**
 * Settings > Dashboard sections: reorder with the drag handle, show or hide with the switch,
 * reset to the default layout. The preview at the top shows the Dashboard order as you edit.
 *
 * Saved in the same "ID:enabled,..." string as before ([DashboardCardConfigManager.serialize]),
 * once a drag ends or a switch changes, not on every step of a drag.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardSectionsSheet(
    savedConfig: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Seeded once: saving updates the profile, which must not reset a drag in progress
    var cards by remember { mutableStateOf(DashboardCardConfigManager.parse(savedConfig)) }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowHeightPx by remember { mutableIntStateOf(1) }

    fun commit(list: List<DashboardCardItem>) {
        cards = list
        onSave(DashboardCardConfigManager.serialize(list))
    }

    // Where the dragged row would land if released now
    val dropIndex = draggingIndex?.let { from ->
        (from + (dragOffset / rowHeightPx).roundToInt()).coerceIn(0, cards.lastIndex)
    }
    val previewOrder = remember(cards, draggingIndex, dropIndex) {
        val from = draggingIndex
        if (from != null && dropIndex != null) DashboardCardConfigManager.move(cards, from, dropIndex) else cards
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("dashboard_sections_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState(), enabled = draggingIndex == null)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Dashboard sections", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "${cards.count { it.isEnabled }} of ${cards.size} shown. Drag the handle to reorder.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = { commit(DashboardCardConfigManager.DEFAULT_CONFIG) },
                    enabled = !DashboardCardConfigManager.isDefault(cards),
                    modifier = Modifier.testTag("dashboard_sections_reset")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            DashboardPreview(previewOrder)
            Spacer(modifier = Modifier.height(16.dp))

            cards.forEachIndexed { index, item ->
                val isDragging = draggingIndex == index
                // Rows between the dragged row and its drop point slide over to make room
                val shift = when {
                    draggingIndex == null || dropIndex == null || isDragging -> 0
                    index in (draggingIndex!! + 1)..dropIndex -> -1
                    index in dropIndex until draggingIndex!! -> 1
                    else -> 0
                }
                SectionRow(
                    item = item,
                    position = index + 1,
                    isDragging = isDragging,
                    modifier = Modifier
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragging) dragOffset else shift * rowHeightPx.toFloat()
                        }
                        .onSizeChanged { if (it.height > 0) rowHeightPx = it.height }
                        .semantics {
                            customActions = listOfNotNull(
                                if (index > 0) CustomAccessibilityAction("Move up") {
                                    commit(DashboardCardConfigManager.move(cards, index, index - 1)); true
                                } else null,
                                if (index < cards.lastIndex) CustomAccessibilityAction("Move down") {
                                    commit(DashboardCardConfigManager.move(cards, index, index + 1)); true
                                } else null
                            )
                        },
                    handleModifier = Modifier.pointerInput(item.type) {
                        detectDragGestures(
                            onDragStart = {
                                draggingIndex = cards.indexOfFirst { it.type == item.type }
                                dragOffset = 0f
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                            },
                            onDragEnd = {
                                // Read state here: values computed during composition are stale in this lambda
                                val from = draggingIndex
                                val to = from?.let { (it + (dragOffset / rowHeightPx).roundToInt()).coerceIn(0, cards.lastIndex) }
                                draggingIndex = null
                                dragOffset = 0f
                                if (from != null && to != null && from != to) {
                                    commit(DashboardCardConfigManager.move(cards, from, to))
                                }
                            },
                            onDragCancel = {
                                draggingIndex = null
                                dragOffset = 0f
                            }
                        )
                    },
                    onToggle = { checked ->
                        commit(cards.map { if (it.type == item.type) it.copy(isEnabled = checked) else it })
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "Sections with nothing in them yet stay tucked away on the Dashboard until they have data.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) { Text("Done") }
        }
    }
}

/** A miniature of the Dashboard: the shown sections, top to bottom, in their current order. */
@Composable
private fun DashboardPreview(cards: List<DashboardCardItem>) {
    val shown = cards.filter { it.isEnabled }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("dashboard_sections_preview")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                "PREVIEW",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (shown.isEmpty()) {
                Text(
                    "Every section is hidden: the Dashboard shows only your balance.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            shown.forEach { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(item.type.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(item.type.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionRow(
    item: DashboardCardItem,
    position: Int,
    isDragging: Boolean,
    modifier: Modifier,
    handleModifier: Modifier,
    onToggle: (Boolean) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            if (isDragging) 1.5.dp else 1.dp,
            if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .then(if (isDragging) Modifier.shadow(6.dp, RoundedCornerShape(14.dp)) else Modifier)
            .testTag("dashboard_section_${item.type.id}")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .then(handleModifier)
            ) {
                Icon(
                    Icons.Default.DragIndicator,
                    contentDescription = "Drag to reorder ${item.type.title}",
                    tint = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                color = if (item.isEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = CircleShape,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        item.type.icon,
                        contentDescription = null,
                        tint = if (item.isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "$position. ${item.type.title}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (item.isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (item.isEnabled) item.type.description else "Hidden from the Dashboard",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = item.isEnabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("dashboard_section_switch_${item.type.id}")
            )
        }
    }
}
