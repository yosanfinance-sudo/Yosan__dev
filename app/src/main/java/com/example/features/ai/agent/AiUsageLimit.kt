package com.example.features.ai.agent

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The daily AI limit the user sets in Settings. Counts every request the app sends to the AI
 * provider (one answer can take a few, when the AI looks things up first) per profile and per
 * day, on this phone. The provider's own quota can't be read with the user's key, so this is the
 * app's own cap. A limit of 0 means no limit.
 */
class AiUsageTracker(private val prefs: SharedPreferences, private val userKey: String) {

    data class Usage(val today: Int, val limit: Int) {
        val isLimited: Boolean get() = limit > 0
        val isReached: Boolean get() = isLimited && today >= limit
    }

    private val dayKey = "ai_usage_day_$userKey"
    private val countKey = "ai_usage_count_$userKey"
    private val limitKey = "ai_daily_limit_$userKey"

    fun usage(today: String = currentDay()): Usage {
        val count = if (prefs.getString(dayKey, null) == today) prefs.getInt(countKey, 0) else 0
        return Usage(count, prefs.getInt(limitKey, DEFAULT_LIMIT))
    }

    fun setLimit(limit: Int) {
        prefs.edit().putInt(limitKey, limit.coerceAtLeast(0)).apply()
        publish()
    }

    /** Counts one request sent today. */
    fun record(today: String = currentDay()) {
        val count = usage(today).today + 1
        prefs.edit().putString(dayKey, today).putInt(countKey, count).apply()
        publish(today)
    }

    private fun publish(today: String = currentDay()) {
        if (activeTracker?.userKey == userKey) _current.value = usage(today)
    }

    companion object {
        const val PREFS = "yosan_ai_usage"
        /** No cap until the user picks one. */
        const val DEFAULT_LIMIT = 0
        /** The choices offered in Settings; 0 is "No limit". */
        val LIMIT_CHOICES = listOf(0, 25, 50, 100, 200)

        fun currentDay(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

        fun forUser(context: Context, userKey: String): AiUsageTracker =
            AiUsageTracker(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE), userKey).also {
                activeTracker = it
                _current.value = it.usage()
            }

        @Volatile
        private var activeTracker: AiUsageTracker? = null
        private val _current = MutableStateFlow(Usage(0, DEFAULT_LIMIT))
        /** Today's usage of the profile whose tracker was made last, for the chat header and Settings. */
        val current: StateFlow<Usage> = _current.asStateFlow()

        fun limitReachedMessage(limit: Int) =
            "You've used today's AI limit of $limit requests. It resets at midnight, or you can raise it in Settings › AI assistant › Daily AI limit."
    }
}

/** Stops sending once today's limit is used up, and counts each request that goes out. */
class LimitedAiProvider(private val inner: AiProvider, private val tracker: AiUsageTracker) : AiProvider {
    override val displayName: String get() = inner.displayName

    override suspend fun nextTurn(history: List<AgentContent>, tools: List<ToolSpec>): AgentContent {
        val usage = tracker.usage()
        if (usage.isReached) throw AiProviderException(AiUsageTracker.limitReachedMessage(usage.limit))
        // Counted before the call: a request that times out may still have used the quota
        tracker.record()
        return inner.nextTurn(history, tools)
    }
}
