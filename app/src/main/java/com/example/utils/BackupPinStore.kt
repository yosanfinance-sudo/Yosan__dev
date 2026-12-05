package com.example.utils

import android.content.Context
import com.example.data.local.AppDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * The backup PIN that locks new Drive and file backups. Kept per user in the
 * Keystore-backed [SecureTokenManager] so automatic Drive backups can run without asking.
 * The PIN never goes into a backup or to the server.
 */
object BackupPinStore {

    private const val SECRET_PREFIX = "backup_pin_"

    fun userKeyFor(email: String?): String = AppDatabase.sanitizeUserKey(email?.trim()?.lowercase())

    /** The user whose backups the app writes: the same email Drive backups are named after. */
    fun activeUserKey(context: Context): String =
        userKeyFor(runCatching { SecureTokenManager(context).getUserEmail() }.getOrNull())

    fun get(context: Context, userKey: String): String? =
        runCatching { SecureTokenManager(context).getSecret(SECRET_PREFIX + userKey) }.getOrNull()?.takeIf { it.isNotBlank() }

    fun has(context: Context, userKey: String): Boolean = get(context, userKey) != null

    fun set(context: Context, userKey: String, pin: String) {
        SecureTokenManager(context).putSecret(SECRET_PREFIX + userKey, pin.trim())
    }

    /**
     * The PIN for a new backup. When none is saved and [interactive], asks the user to set one.
     * Returns null when there is no PIN (no screen to ask on, or the user cancelled).
     */
    suspend fun pinForNewBackup(context: Context, userKey: String, interactive: Boolean): String? {
        get(context, userKey)?.let { return it }
        if (!interactive) return null
        val pin = BackupPinPrompter.askNewPin() ?: return null
        set(context, userKey, pin)
        return pin
    }
}

/**
 * Lets backup and restore code ask the user for a backup PIN. The dialogs are drawn by
 * BackupPinPromptHost at the app root; with no host on screen every ask returns null.
 */
object BackupPinPrompter {

    sealed class Request {
        abstract val reply: CompletableDeferred<String?>
        data class Create(override val reply: CompletableDeferred<String?>) : Request()
        data class Enter(override val reply: CompletableDeferred<String?>, val error: String?) : Request()
    }

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request
    private val hosts = AtomicInteger(0)
    private val mutex = Mutex()

    suspend fun askNewPin(): String? = ask { Request.Create(it) }

    suspend fun askPin(error: String? = null): String? = ask { Request.Enter(it, error) }

    private suspend fun ask(make: (CompletableDeferred<String?>) -> Request): String? {
        if (hosts.get() == 0) return null
        return mutex.withLock {
            val reply = CompletableDeferred<String?>()
            _request.value = make(reply)
            try {
                reply.await()?.trim()?.takeIf { it.isNotEmpty() }
            } finally {
                _request.value = null
            }
        }
    }

    fun attachHost() {
        hosts.incrementAndGet()
    }

    fun detachHost() {
        if (hosts.decrementAndGet() <= 0) _request.value?.reply?.complete(null)
    }
}
