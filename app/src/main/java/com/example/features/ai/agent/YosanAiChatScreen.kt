package com.example.features.ai.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.ui.components.MarkdownContent
import com.example.ui.theme.AppShapes

/** The Dashboard's "Ask Yosan AI" entry. Renders nothing unless the user saved an AI key. */
@Composable
fun AskYosanAiEntry(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!visible) return
    Surface(
        onClick = onClick,
        shape = AppShapes.Card,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth().testTag("ask_yosan_ai_entry")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Ask Yosan AI", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Questions about your money, or tidy up categories and budgets",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

val YOSAN_AI_SUGGESTIONS = listOf(
    "Where did my money go this month?",
    "Am I within my budgets?",
    "Show my uncategorized transactions",
    "File all tea payments under Tea",
    "Who owes me money?",
    "Any official claims still pending?"
)

/**
 * Full-screen agent chat. [onUndo] runs the app's normal undo for an applied change
 * (FinanceViewModel.undoAction), so it reverses exactly like a manual edit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YosanAiChatScreen(
    chatViewModel: AgentChatViewModel,
    onUndo: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Which provider the user's key belongs to, shown under the title. */
    providerLabel: String = "AI"
) {
    // A full-screen layer in the activity's own window (not a Dialog): that window is edge-to-edge
    // with adjustResize, so navigation-bar and keyboard insets reach this layout and the input bar
    // stays above both
    Box(Modifier.fillMaxSize().testTag("yosan_ai_chat")) {
        androidx.activity.compose.BackHandler(onBack = onDismiss)
        // The activity pans its window for the keyboard by default, which pushed the header off the
        // top and, with imePadding, left a gap above the keyboard. While the chat is open the window
        // keeps its size and the keyboard inset alone lifts the input bar.
        val hostWindow = (androidx.compose.ui.platform.LocalContext.current as? android.app.Activity)?.window
        DisposableEffect(hostWindow) {
            val previous = hostWindow?.attributes?.softInputMode
            @Suppress("DEPRECATION")
            hostWindow?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            onDispose { if (previous != null) hostWindow.setSoftInputMode(previous) }
        }
        val state by chatViewModel.state.collectAsState()
        var input by rememberSaveable { mutableStateOf("") }
        val listState = rememberLazyListState()
        val keyboard = LocalSoftwareKeyboardController.current
        var showHistory by remember { mutableStateOf(false) }

        if (showHistory) {
            ChatHistoryDialog(
                chats = state.chats,
                currentChatId = state.currentChatId,
                onOpen = { id -> chatViewModel.openChat(id); showHistory = false },
                onDelete = { id -> chatViewModel.deleteChat(id) },
                onNewChat = { chatViewModel.newChat(); showHistory = false },
                onDismiss = { showHistory = false }
            )
        }

        val imeVisible = WindowInsets.isImeVisible
        LaunchedEffect(state.items.size, state.isWorking, imeVisible) {
            val count = state.items.size + if (state.isWorking) 1 else 0
            if (count > 0) listState.animateScrollToItem(count - 1)
        }
        // The keyboard slides in over a few frames; once the list has shrunk, show the latest message again
        LaunchedEffect(imeVisible) {
            if (!imeVisible) return@LaunchedEffect
            kotlinx.coroutines.delay(350)
            val count = listState.layoutInfo.totalItemsCount
            if (count > 0) listState.animateScrollToItem(count - 1, scrollOffset = Int.MAX_VALUE / 2)
        }

        fun submit(text: String) {
            if (text.isBlank() || state.isWorking) return
            chatViewModel.send(text)
            input = ""
            keyboard?.hide()
        }

        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close") }
                    Column(Modifier.weight(1f)) {
                        Text("Yosan AI", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        val usage by AiUsageTracker.current.collectAsState()
                        Text(
                            if (usage.isLimited) "$providerLabel with your key · ${usage.today} of ${usage.limit} requests today"
                            else "$providerLabel with your key · ${usage.today} requests today",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (usage.isReached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { showHistory = true }, enabled = !state.isWorking, modifier = Modifier.testTag("yosan_ai_history")) {
                        Icon(Icons.Default.History, contentDescription = "Chat history")
                    }
                    if (state.items.isNotEmpty()) {
                        IconButton(onClick = { chatViewModel.newChat() }, enabled = !state.isWorking) {
                            Icon(Icons.Default.Add, contentDescription = "New chat")
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (state.items.isEmpty()) {
                        item(key = "welcome") { WelcomeBlock(onPick = { submit(it) }) }
                    }
                    items(state.items, key = { if (it is AgentChatItem.Steps) it.stepsId else it.id }) { item ->
                        when (item) {
                            is AgentChatItem.User -> UserBubble(item.text)
                            is AgentChatItem.Assistant -> AssistantBubble(item.text, item.isError)
                            is AgentChatItem.Steps -> StepsCard(item)
                            is AgentChatItem.Change -> ChangeCard(
                                item = item,
                                enabled = !state.isWorking,
                                onConfirm = { chatViewModel.confirm(item.change.id) },
                                onCancel = { chatViewModel.cancel(item.change.id) },
                                onUndo = { id ->
                                    onUndo(id)
                                    chatViewModel.markUndone(item.change.id)
                                }
                            )
                        }
                    }
                    if (state.isWorking) {
                        item(key = "working") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Working on it…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                if (state.items.isNotEmpty() && !state.waitingForConfirmation) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(YOSAN_AI_SUGGESTIONS) { s ->
                            SuggestionChip(onClick = { submit(s) }, label = { Text(s, style = MaterialTheme.typography.labelMedium) }, enabled = !state.isWorking, shape = AppShapes.Card)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { if (it.length <= 2000) input = it },
                        modifier = Modifier.weight(1f).testTag("yosan_ai_input"),
                        placeholder = { Text("Ask about your money…") },
                        shape = AppShapes.Card,
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit(input) })
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledIconButton(
                        onClick = { submit(input) },
                        enabled = input.isNotBlank() && !state.isWorking,
                        shape = AppShapes.Card
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Account and long numbers are masked before AI processing",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }
}

/** Past conversations saved on this phone for this profile. */
@Composable
private fun ChatHistoryDialog(
    chats: List<SavedChat>,
    currentChatId: String?,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onNewChat: () -> Unit,
    onDismiss: () -> Unit
) {
    val dateFormat = remember { java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chat history", fontWeight = FontWeight.Bold) },
        text = {
            if (chats.isEmpty()) {
                Text("No saved chats yet. Chats are kept on this phone only.", style = MaterialTheme.typography.bodyMedium)
            } else {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(chats, key = { it.id }) { chat ->
                        Surface(
                            onClick = { onOpen(chat.id) },
                            shape = AppShapes.Card,
                            color = if (chat.id == currentChatId) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(chat.title.ifBlank { "Chat" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(dateFormat.format(java.util.Date(chat.updatedAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onDelete(chat.id) }) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Delete chat")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNewChat) { Text("New chat") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun WelcomeBlock(onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
        Text("What can I help with?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "I read your Yosan data to answer, and I can re-file transactions, add rules, transactions and budgets. Nothing changes until you tap Confirm, and every change can be undone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        YOSAN_AI_SUGGESTIONS.forEach { s ->
            Surface(
                onClick = { onPick(s) },
                shape = AppShapes.Card,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(s, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(shape = AppShapes.Card, color = MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(max = 320.dp)) {
            Text(text, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun AssistantBubble(text: String, isError: Boolean) {
    Surface(
        shape = AppShapes.Card,
        color = if (isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(Modifier.padding(12.dp)) {
            MarkdownContent(content = text, textColor = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The agent's work for one message: expanded while it runs, tap the header to fold it after. */
@Composable
private fun StepsCard(item: AgentChatItem.Steps) {
    var expanded by rememberSaveable(item.stepsId) { mutableStateOf(true) }
    val showSteps = expanded || item.running
    Surface(
        shape = AppShapes.Card,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("agent_steps")
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(enabled = !item.running) { expanded = !expanded }
            ) {
                if (item.running) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (item.running) "Working… ${item.steps.size} steps" else "Steps (${item.steps.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (!item.running) {
                    Text(if (showSteps) "Hide" else "Show", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (showSteps) {
                item.steps.forEachIndexed { i, step ->
                    Row(Modifier.padding(top = 6.dp)) {
                        Text(
                            "${i + 1}.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(22.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(step.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                            val meta = listOfNotNull(
                                step.detail,
                                step.durationMs?.let { if (it >= 1000) String.format(java.util.Locale.US, "%.1f s", it / 1000.0) else "$it ms" }
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (step.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChangeCard(
    item: AgentChatItem.Change,
    enabled: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onUndo: (String) -> Unit
) {
    val change = item.change
    Surface(
        shape = AppShapes.Card,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().testTag("ai_change_card")
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(change.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            change.summaryLines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (change.sampleLines.isNotEmpty()) {
                Text(
                    if (change.affectedCount > change.sampleLines.size) "Examples (${change.sampleLines.size} of ${change.affectedCount}):" else "Matches:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                change.sampleLines.forEach {
                    Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(4.dp))
            when (item.state) {
                AgentChatItem.ChangeState.WAITING -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onConfirm, enabled = enabled, shape = AppShapes.Card) { Text("Confirm") }
                    OutlinedButton(onClick = onCancel, enabled = enabled, shape = AppShapes.Card) { Text("Cancel") }
                }
                AgentChatItem.ChangeState.APPLYING -> Text("Applying…", style = MaterialTheme.typography.labelMedium)
                AgentChatItem.ChangeState.APPLIED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Done", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    item.undoActionId?.let { id -> TextButton(onClick = { onUndo(id) }) { Text("Undo") } }
                }
                AgentChatItem.ChangeState.CANCELLED -> Text("Cancelled. Nothing changed.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AgentChatItem.ChangeState.FAILED -> Text("Not applied. Nothing changed.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                AgentChatItem.ChangeState.UNDONE -> Text("Undone.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
