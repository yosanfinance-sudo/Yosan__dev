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
     * Loads the newest backup of the signed-in user as stored (Drive first, then the Yosan server),
     * or null. Set at app start; a PIN only lives on the phone it was typed on, so a new phone
     * checks it against this backup instead of starting a second PIN.
     */
    @Volatile
    var latestBackupLoader: (suspend (Context) -> String?)? = null

    /** True when [pin] opens the PIN-locked [backupJson]. */
    fun opensBackup(backupJson: String, pin: String): Boolean = try {
        BackupEncryptionUtil.decryptWithPin(backupJson, pin)
        true
    } catch (_: BackupEncryptionUtil.WrongBackupPinException) {
        false
    }

    /**
     * The PIN for a new backup. When none is saved on this phone and [interactive]: if the account
     * already has PIN-locked backups (made on another phone), asks for that PIN and checks it
     * against the newest one, so every phone locks backups with the same PIN. Only when there is
     * no such backup, or the user says they forgot it, asks to set a new one.
     * Returns null when there is no PIN (no screen to ask on, or the user cancelled).
     */
    suspend fun pinForNewBackup(context: Context, userKey: String, interactive: Boolean): String? {
        get(context, userKey)?.let { return it }
        if (!interactive || !BackupPinPrompter.hasHost()) return null
        val existing = runCatching { latestBackupLoader?.invoke(context) }.getOrNull()
            ?.takeIf { BackupEncryptionUtil.isPinProtected(it) }
        if (existing != null) {
            var error: String? = null
            var forgot = false
            for (attempt in 1..5) {
                val typed = BackupPinPrompter.askExistingPin(error) ?: return null
                if (typed == BackupPinPrompter.FORGOT_PIN) {
                    forgot = true
                    break
                }
                if (opensBackup(existing, typed)) {
                    set(context, userKey, typed)
                    return typed.trim()
                }
                error = "That PIN didn't unlock your latest backup. Try again."
            }
            if (!forgot) return null
        }
        val pin = BackupPinPrompter.askNewPin() ?: return null
        set(context, userKey, pin)
        return pin.trim()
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
        /** [forNewBackups]: the PIN other phones already use, asked before this phone's first backup. */
        data class Enter(
            override val reply: CompletableDeferred<String?>,
            val error: String?,
            val forNewBackups: Boolean = false
        ) : Request()
        /** A yes/no question; the reply is [CONFIRMED] for yes and null for no. */
        data class Confirm(override val reply: CompletableDeferred<String?>, val title: String, val message: String) : Request()
    }

    const val CONFIRMED = "__yosan_confirmed__"

    /** Asks a yes/no question; false when there's no screen to ask on or the user says no. */
    suspend fun confirm(title: String, message: String): Boolean = ask { Request.Confirm(it, title, message) } == CONFIRMED

    /** Reply from the "enter your existing PIN" dialog when the user forgot it and wants a new one. */
    const val FORGOT_PIN = "__yosan_forgot_backup_pin__"

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request
    private val hosts = AtomicInteger(0)
    private val mutex = Mutex()

    fun hasHost(): Boolean = hosts.get() > 0

    suspend fun askNewPin(): String? = ask { Request.Create(it) }

    suspend fun askPin(error: String? = null): String? = ask { Request.Enter(it, error) }

    suspend fun askExistingPin(error: String? = null): String? = ask { Request.Enter(it, error, forNewBackups = true) }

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
