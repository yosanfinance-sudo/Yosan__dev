package com.example.features.ai.agent

/**
 * The agent's tool loop, run on the phone. Each user message gets at most [maxRounds] model turns.
 * Read tools run straight away; the first write tool in a turn stops the loop with a
 * [AgentStep.NeedsConfirmation] and continues only after [resolve]. Other writes in the same turn
 * are answered "one change at a time" so the model asks again.
 */
class AgentSession(
    private val provider: AiProvider,
    private val toolbox: AgentToolbox,
    private val maxRounds: Int = MAX_ROUNDS,
    /** False once the active user is no longer the one [toolbox] is bound to: writes are refused. */
    private val isStillActiveUser: () -> Boolean = { true }
) {
    companion object {
        const val MAX_ROUNDS = 8
        private const val MAX_HISTORY = 40
    }

    private val history = mutableListOf<AgentContent>()
    private var rounds = 0

    /** Called for each step (model turn, tool run) so the chat can show the work as it happens. */
    @Volatile
    var onTrace: ((AgentTraceStep) -> Unit)? = null

    private fun trace(step: AgentTraceStep) {
        onTrace?.invoke(step)
    }

    private class Pending(
        val change: ProposedChange,
        val callIndex: Int,
        val callName: String,
        val callId: String?,
        val responses: Array<AgentPart.ToolResult?>
    )

    private var pending: Pending? = null

    val pendingChange: ProposedChange? get() = pending?.change

    /** What the last confirmed or cancelled change returned (status, undo_action_id, ...). */
    var lastChangeResult: Map<String, Any?>? = null
        private set
    val historySnapshot: List<AgentContent> get() = history.toList()

    /**
     * Continues a conversation saved on the phone. A turn that ended on an open confirmation card
     * (tool calls without results) is dropped: that card was never confirmed.
     */
    fun restore(saved: List<AgentContent>) {
        history.clear()
        history += saved.filter { it.parts.isNotEmpty() }
        while (history.isNotEmpty()) {
            val last = history.last()
            if (last.role == AgentContent.Role.MODEL && last.parts.any { it is AgentPart.ToolCall }) history.removeAt(history.size - 1) else break
        }
        pending = null
    }

    suspend fun send(userText: String): AgentStep {
        if (pending != null) {
            // A new message instead of Confirm/Cancel: treat the open card as cancelled
            resolveInternal(confirm = false, continueLoop = false)
        }
        val last = history.lastOrNull()
        if (last != null && last.role == AgentContent.Role.USER) {
            // Keep turns alternating: the cancelled card's results and the new message go together
            history[history.size - 1] = last.copy(parts = last.parts + AgentPart.Text(userText))
        } else {
            history += AgentContent(AgentContent.Role.USER, listOf(AgentPart.Text(userText)))
        }
        rounds = 0
        return runLoop()
    }

    /** The user's answer on the confirmation card. */
    suspend fun resolve(confirm: Boolean): AgentStep = resolveInternal(confirm, continueLoop = true)

    private suspend fun resolveInternal(confirm: Boolean, continueLoop: Boolean): AgentStep {
        val p = pending ?: return AgentStep.Failed("There is no change waiting for confirmation.")
        pending = null
        val result: Map<String, Any?> = when {
            !confirm -> mapOf("status" to "cancelled", "message" to "The user cancelled this change. Nothing was changed.")
            !isStillActiveUser() -> mapOf("status" to "error", "message" to "The signed-in profile changed, so nothing was changed.")
            else -> toolbox.commit(p.change)
        }
        lastChangeResult = result
        val (resultText, failed) = AgentTrace.describeResult(result)
        trace(AgentTraceStep(if (confirm) "Running the change you confirmed" else "Change not run", resultText, isError = failed))
        p.responses[p.callIndex] = AgentPart.ToolResult(p.callName, result, p.callId)
        history += AgentContent(AgentContent.Role.USER, p.responses.map { it ?: AgentPart.ToolResult("unknown", mapOf("status" to "skipped")) })
        return if (continueLoop) runLoop() else AgentStep.Reply("")
    }

    private fun trimHistory() {
        if (history.size <= MAX_HISTORY) return
        // Cut at a user text message so tool calls stay paired with their results
        val start = (history.size - MAX_HISTORY until history.size).firstOrNull { i ->
            history[i].role == AgentContent.Role.USER && history[i].parts.any { it is AgentPart.Text }
        } ?: return
        repeat(start) { history.removeAt(0) }
    }

    private suspend fun runLoop(): AgentStep {
        while (rounds < maxRounds) {
            rounds++
            trimHistory()
            val askedAt = System.currentTimeMillis()
            val turn = try {
                provider.nextTurn(history.toList(), toolbox.specs)
            } catch (e: AiProviderException) {
                trace(AgentTraceStep("Asked ${provider.displayName}", "Failed", System.currentTimeMillis() - askedAt, isError = true))
                return AgentStep.Failed(e.message ?: "The AI is unavailable right now.")
            }
            history += turn
            val calls = turn.parts.filterIsInstance<AgentPart.ToolCall>()
            trace(AgentTraceStep(
                "Asked ${provider.displayName}",
                if (calls.isEmpty()) "Wrote the answer" else "Wants to run: " + calls.joinToString(", ") { it.name },
                System.currentTimeMillis() - askedAt
            ))
            if (calls.isEmpty()) {
                val text = turn.parts.filterIsInstance<AgentPart.Text>().joinToString("\n") { it.text }.trim()
                return AgentStep.Reply(text.ifBlank { "I don't have an answer for that. Could you rephrase?" })
            }

            val responses = arrayOfNulls<AgentPart.ToolResult>(calls.size)
            var waiting: Pending? = null
            calls.forEachIndexed { i, call ->
                val startedAt = System.currentTimeMillis()
                responses[i] = when {
                    !toolbox.isKnown(call.name) ->
                        AgentPart.ToolResult(call.name, mapOf("status" to "error", "message" to "No such tool."), call.id)
                    !toolbox.isWrite(call.name) ->
                        AgentPart.ToolResult(call.name, toolbox.runRead(call.name, call.args), call.id)
                    waiting != null ->
                        AgentPart.ToolResult(call.name, mapOf("status" to "not_run", "message" to "Only one change can be confirmed at a time. Propose this again after the user answers the first one."), call.id)
                    else -> when (val prepared = toolbox.prepare(call.name, call.args)) {
                        is AgentToolbox.Prepared.Immediate -> AgentPart.ToolResult(call.name, prepared.result, call.id)
                        is AgentToolbox.Prepared.Change -> {
                            waiting = Pending(prepared.change, i, call.name, call.id, responses)
                            null
                        }
                    }
                }
                val done = responses[i]
                val (resultText, failed) = if (done != null) AgentTrace.describeResult(done.response)
                    else "Waiting for your confirmation" + (waiting?.change?.affectedCount?.takeIf { it > 0 }?.let { " ($it affected)" } ?: "") to false
                trace(AgentTraceStep(AgentTrace.describeCall(call.name, call.args), resultText, System.currentTimeMillis() - startedAt, failed))
            }
            val w = waiting
            if (w != null) {
                pending = w
                return AgentStep.NeedsConfirmation(w.change)
            }
            history += AgentContent(AgentContent.Role.USER, responses.map { it!! })
        }
        return AgentStep.Reply("I stopped after $maxRounds steps without a final answer. Try a narrower question.")
    }
}
