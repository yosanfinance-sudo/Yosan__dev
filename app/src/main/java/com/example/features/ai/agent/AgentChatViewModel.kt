package com.example.features.ai.agent

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

sealed class AgentChatItem {
    val id: String = UUID.randomUUID().toString()

    data class User(val text: String) : AgentChatItem()
    data class Assistant(val text: String, val isError: Boolean = false) : AgentChatItem()
    data class Change(val change: ProposedChange, val state: ChangeState = ChangeState.WAITING, val undoActionId: String? = null) : AgentChatItem()
    /** What the agent did for one message, shown live. [stepsId] stays the same across updates. */
    data class Steps(val stepsId: String, val steps: List<AgentTraceStep> = emptyList(), val running: Boolean = true) : AgentChatItem()

    enum class ChangeState { WAITING, APPLYING, APPLIED, CANCELLED, FAILED, UNDONE }
}

data class AgentChatUiState(
    val items: List<AgentChatItem> = emptyList(),
    val isWorking: Boolean = false,
    /** Saved conversations for the history list, newest first (titles and dates only). */
    val chats: List<SavedChat> = emptyList(),
    val currentChatId: String? = null
) {
    val waitingForConfirmation: Boolean
        get() = items.any { it is AgentChatItem.Change && (it.state == AgentChatItem.ChangeState.WAITING || it.state == AgentChatItem.ChangeState.APPLYING) }
}

/**
 * State of the "Ask Yosan AI" chat. Bound to one user ([bind]); binding another user starts a fresh
 * conversation on that user's database, so nothing carries across an account switch.
 */
class AgentChatViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(AgentChatUiState())
    val state: StateFlow<AgentChatUiState> = _state.asStateFlow()

    private var session: AgentSession? = null
    private var boundUserKey: String? = null
    private var boundApiKey: String? = null
    private var makeSession: (() -> AgentSession)? = null
    private var store: AgentChatStore? = null
    private var chatId: String = UUID.randomUUID().toString()

    /**
     * [sessionFactory] and [chatStore] are for tests; the app builds the session (provider from the
     * key) on the user's database, and keeps chat history on the phone for that user.
     */
    fun bind(
        userKey: String,
        apiKey: String,
        sessionFactory: ((String, String) -> AgentSession)? = null,
        chatStore: AgentChatStore? = null
    ) {
        if (userKey == boundUserKey && apiKey == boundApiKey && session != null) return
        boundUserKey = userKey
        boundApiKey = apiKey
        val app = getApplication<Application>()
        makeSession = {
            sessionFactory?.invoke(userKey, apiKey) ?: AgentSession(
                provider = LimitedAiProvider(RelayAgentProvider(app, apiKey), AiUsageTracker.forUser(app, userKey)),
                toolbox = AgentToolbox(AppDatabase.getDatabaseForUser(app, userKey), userKey),
                isStillActiveUser = { AppDatabase.sanitizeUserKey(AppDatabase.getActiveUserKey()) == AppDatabase.sanitizeUserKey(userKey) }
            )
        }
        store = chatStore ?: if (sessionFactory == null) AgentChatStore.forUser(app, userKey) else null
        session = makeSession?.invoke()
        _state.value = AgentChatUiState()
        // Reopen the last conversation, so closing the chat does not lose it
        val latest = store?.list()?.firstOrNull()
        if (latest != null) openChat(latest.id) else startNewChat()
    }

    /** "New chat": the current one stays in the history list. */
    fun newChat() {
        if (_state.value.isWorking) return
        session = makeSession?.invoke()
        startNewChat()
    }

    private fun startNewChat() {
        chatId = UUID.randomUUID().toString()
        _state.value = AgentChatUiState(chats = store?.list().orEmpty(), currentChatId = chatId)
    }

    fun openChat(id: String) {
        if (_state.value.isWorking) return
        val saved = store?.load(id) ?: return
        session = makeSession?.invoke()
        session?.restore(saved.history)
        chatId = saved.id
        val items = saved.lines.map { (role, text) -> if (role == "user") AgentChatItem.User(text) else AgentChatItem.Assistant(text) }
        _state.value = AgentChatUiState(items = items, chats = store?.list().orEmpty(), currentChatId = chatId)
    }

    fun deleteChat(id: String) {
        if (_state.value.isWorking) return
        store?.delete(id)
        if (id == chatId) newChat() else _state.update { it.copy(chats = store?.list().orEmpty()) }
    }

    /** Saves the current conversation (shown lines and model context) to the phone. */
    private fun persist() {
        val st = store ?: return
        val s = session ?: return
        val lines = _state.value.items.mapNotNull {
            when (it) {
                is AgentChatItem.User -> "user" to it.text
                is AgentChatItem.Assistant -> if (it.isError) null else "assistant" to it.text
                is AgentChatItem.Change -> "assistant" to "Change: ${it.change.title} (${it.state.name.lowercase()})"
                is AgentChatItem.Steps -> null
            }
        }
        if (lines.none { it.first == "user" }) return
        val title = lines.first { it.first == "user" }.second.let { if (it.length > 48) it.take(47) + "…" else it }
        val chat = SavedChat(chatId, title, System.currentTimeMillis(), lines, s.historySnapshot)
        val id = chatId
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { st.save(chat) }
            val chats = st.list()
            _state.update { if (chatId == id) it.copy(chats = chats, currentChatId = id) else it }
        }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        val s = session ?: return
        if (trimmed.isEmpty() || _state.value.isWorking) return
        _state.update { st ->
            // Typing instead of answering the card cancels it (the session does the same)
            val items = st.items.map {
                if (it is AgentChatItem.Change && it.state == AgentChatItem.ChangeState.WAITING) it.copy(state = AgentChatItem.ChangeState.CANCELLED) else it
            }
            st.copy(items = items + AgentChatItem.User(trimmed), isWorking = true)
        }
        startSteps(s)
        viewModelScope.launch {
            val step = withContext(Dispatchers.IO) { s.send(trimmed) }
            applyStep(step)
        }
    }

    fun confirm(changeId: String) = resolve(changeId, confirm = true)
    fun cancel(changeId: String) = resolve(changeId, confirm = false)

    private fun resolve(changeId: String, confirm: Boolean) {
        val s = session ?: return
        if (s.pendingChange?.id != changeId || _state.value.isWorking) return
        setChangeState(changeId, if (confirm) AgentChatItem.ChangeState.APPLYING else AgentChatItem.ChangeState.CANCELLED)
        _state.update { it.copy(isWorking = true) }
        startSteps(s)
        viewModelScope.launch {
            val step = withContext(Dispatchers.IO) { s.resolve(confirm) }
            if (confirm) {
                val result = s.lastChangeResult
                val applied = result?.get("status") == "applied"
                setChangeState(
                    changeId,
                    if (applied) AgentChatItem.ChangeState.APPLIED else AgentChatItem.ChangeState.FAILED,
                    undoActionId = result?.get("undo_action_id") as? String
                )
            }
            applyStep(step)
        }
    }

    /** After the user tapped Undo on an applied card (the undo itself runs in UndoCoordinator). */
    fun markUndone(changeId: String) {
        setChangeState(changeId, AgentChatItem.ChangeState.UNDONE)
        persist()
    }

    fun clear() = newChat()

    private fun setChangeState(changeId: String, newState: AgentChatItem.ChangeState, undoActionId: String? = null) {
        _state.update { st ->
            st.copy(items = st.items.map {
                if (it is AgentChatItem.Change && it.change.id == changeId) it.copy(state = newState, undoActionId = undoActionId ?: it.undoActionId) else it
            })
        }
    }

    /** Adds a live step list for this turn and routes the session's steps into it. */
    private fun startSteps(s: AgentSession) {
        val stepsId = UUID.randomUUID().toString()
        _state.update { it.copy(items = it.items + AgentChatItem.Steps(stepsId)) }
        s.onTrace = { traceStep ->
            _state.update { st ->
                st.copy(items = st.items.map {
                    if (it is AgentChatItem.Steps && it.stepsId == stepsId) it.copy(steps = it.steps + traceStep) else it
                })
            }
        }
    }

    private fun applyStep(step: AgentStep) {
        _state.update { st ->
            // The turn is over: stop the running step lists, and drop any that stayed empty
            val finished = st.items.mapNotNull {
                if (it is AgentChatItem.Steps && it.running) it.takeIf { s -> s.steps.isNotEmpty() }?.copy(running = false) else it
            }
            st.copy(items = finished)
        }
        _state.update { st ->
            val added: AgentChatItem? = when (step) {
                is AgentStep.Reply -> step.text.takeIf { it.isNotBlank() }?.let { AgentChatItem.Assistant(it) }
                is AgentStep.NeedsConfirmation -> AgentChatItem.Change(step.change)
                is AgentStep.Failed -> AgentChatItem.Assistant(step.message, isError = true)
            }
            st.copy(items = if (added != null) st.items + added else st.items, isWorking = false)
        }
        persist()
    }
}
