package com.example.features.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow

/** Each notification the app can send, with its Settings switch and default. */
enum class NotificationType(
    val key: String,
    val title: String,
    val description: String,
    val defaultOn: Boolean,
    val channelId: String
) {
    UPDATES("updates", "App updates", "When a new version is ready", true, YosanNotifier.CH_UPDATES),
    BUDGET("budget", "Budget warnings", "At 80% and 100% of a budget", true, YosanNotifier.CH_BUDGET),
    BIG_SPEND("big_spend", "Big spend", "One expense at or above your limit", true, YosanNotifier.CH_SPENDING),
    LEND_DUE("lend_due", "Money due back", "The day before and on the due date of a loan", true, YosanNotifier.CH_REMINDERS),
    BILLS("bills", "Bill reminders", "2 days before a monthly bill is usually paid", true, YosanNotifier.CH_REMINDERS),
    UNCATEGORISED("uncategorised", "Needs sorting", "When 5 or more entries need a category or review", true, YosanNotifier.CH_REMINDERS),
    BACKUP("backup", "Backup reminder", "If nothing was backed up for 7 days", true, YosanNotifier.CH_REMINDERS),
    DAILY_SUMMARY("daily_summary", "Daily summary", "Today's spending, around 9 PM", false, YosanNotifier.CH_SUMMARIES),
    WEEKLY_SUMMARY("weekly_summary", "Weekly summary", "The week's spending, Sunday evening", true, YosanNotifier.CH_SUMMARIES)
}

/** Where a tapped notification should take the user (handled by MainContainerScreen). */
object NotificationTarget {
    const val UPDATE = "update"
    const val BUDGET = "budget"
    const val TRANSACTIONS = "transactions"
    const val LENDING = "lending"
    const val REPORTS = "reports"
    const val SETTINGS = "settings"
    const val BACKUP = "backup"
    const val PENDING_REVIEW = "review"
    const val DASHBOARD = "dashboard"
    private const val TRANSACTION_PREFIX = "transaction:"

    /** Opens one transaction's details. */
    fun forTransaction(id: Long) = "$TRANSACTION_PREFIX$id"

    fun transactionIdOf(target: String): Long? =
        if (target.startsWith(TRANSACTION_PREFIX)) target.removePrefix(TRANSACTION_PREFIX).toLongOrNull() else null
}

/** The section a notification opens. */
enum class NotificationDestination { UPDATE, BUDGET, TRANSACTION, TRANSACTIONS, PENDING_REVIEW, LENDING, REPORTS, BACKUP_SETTINGS, SETTINGS, DASHBOARD }

data class NotificationRoute(val destination: NotificationDestination, val transactionId: Long? = null)

/** Carries a notification tap from MainActivity (onCreate / onNewIntent) to the UI. */
object NotificationRouter {
    const val EXTRA_TARGET = "EXTRA_NOTIFICATION_TARGET"
    val pendingTarget = MutableStateFlow<String?>(null)
    /** Set when the update notification was tapped; DashboardScreen opens the update dialog. */
    val openUpdateDialog = MutableStateFlow(false)

    /** Where [target] (from [NotificationTarget]) leads; unknown targets open the transactions list. */
    fun routeFor(target: String): NotificationRoute {
        NotificationTarget.transactionIdOf(target)?.let { return NotificationRoute(NotificationDestination.TRANSACTION, it) }
        return NotificationRoute(when (target) {
            NotificationTarget.UPDATE -> NotificationDestination.UPDATE
            NotificationTarget.BUDGET -> NotificationDestination.BUDGET
            NotificationTarget.LENDING -> NotificationDestination.LENDING
            NotificationTarget.REPORTS -> NotificationDestination.REPORTS
            NotificationTarget.BACKUP -> NotificationDestination.BACKUP_SETTINGS
            NotificationTarget.SETTINGS -> NotificationDestination.SETTINGS
            NotificationTarget.PENDING_REVIEW -> NotificationDestination.PENDING_REVIEW
            NotificationTarget.DASHBOARD -> NotificationDestination.DASHBOARD
            else -> NotificationDestination.TRANSACTIONS
        })
    }

    fun handle(intent: Intent?) {
        val target = intent?.getStringExtra(EXTRA_TARGET) ?: return
        intent.removeExtra(EXTRA_TARGET)
        pendingTarget.value = target
    }
}

/** Settings switches plus the "already sent" memory that keeps alerts to once per threshold/day. */
class NotificationPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("yosan_notifications", Context.MODE_PRIVATE)

    fun isEnabled(type: NotificationType): Boolean = prefs.getBoolean("on_${type.key}", type.defaultOn)
    fun setEnabled(type: NotificationType, enabled: Boolean) = prefs.edit().putBoolean("on_${type.key}", enabled).apply()

    var bigSpendLimit: Double
        get() = prefs.getFloat("big_spend_limit", DEFAULT_BIG_SPEND_LIMIT.toFloat()).toDouble()
        set(value) = prefs.edit().putFloat("big_spend_limit", value.toFloat()).apply()

    var permissionAsked: Boolean
        get() = prefs.getBoolean("permission_asked", false)
        set(value) = prefs.edit().putBoolean("permission_asked", value).apply()

    /** Records [key] for [userKey]; true only the first time (so callers send once). */
    fun markOnce(userKey: String, key: String): Boolean {
        val full = "sent_${userKey}_$key"
        if (prefs.getBoolean(full, false)) return false
        prefs.edit().putBoolean(full, true).apply()
        return true
    }

    fun wasMarked(userKey: String, key: String): Boolean = prefs.getBoolean("sent_${userKey}_$key", false)

    fun getLong(userKey: String, key: String, default: Long): Long = prefs.getLong("v_${userKey}_$key", default)
    fun putLong(userKey: String, key: String, value: Long) = prefs.edit().putLong("v_${userKey}_$key", value).apply()

    companion object {
        const val DEFAULT_BIG_SPEND_LIMIT = 2000.0
    }
}

object YosanNotifier {
    private const val TAG = "YosanNotifier"
    const val CH_UPDATES = "yosan_updates_channel"
    const val CH_BUDGET = "yosan_budget_alerts"
    const val CH_SPENDING = "yosan_spending_alerts"
    const val CH_REMINDERS = "yosan_reminders"
    const val CH_SUMMARIES = "yosan_summaries"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        listOf(
            NotificationChannel(CH_UPDATES, "App updates", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When a newer version of Yosan is available"
            },
            NotificationChannel(CH_BUDGET, "Budget alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When spending reaches 80% or 100% of a budget"
            },
            NotificationChannel(CH_SPENDING, "Spending alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Large single expenses"
            },
            NotificationChannel(CH_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Money due back, bills, entries to sort and backups"
            },
            NotificationChannel(CH_SUMMARIES, "Summaries", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Daily and weekly spending summaries"
            }
        ).forEach { nm.createNotificationChannel(it) }
    }

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Permission granted and notifications not switched off for the app in system settings. */
    fun canPost(context: Context): Boolean =
        hasPermission(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Opens the system screen where the user can allow Yosan's notifications. */
    fun openSystemSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.fromParts("package", context.packageName, null))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Posts a notification if the type is switched on and the app may notify. Returns true if shown. */
    fun post(
        context: Context,
        type: NotificationType,
        id: Int,
        title: String,
        text: String,
        target: String
    ): Boolean {
        if (!NotificationPrefs(context).isEnabled(type)) return false
        if (!canPost(context)) return false
        return try {
            ensureChannels(context)
            val intent = Intent(context, com.example.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(NotificationRouter.EXTRA_TARGET, target)
                if (target == NotificationTarget.UPDATE) putExtra("EXTRA_OPEN_UPDATE_DIALOG", true)
            }
            val pending = PendingIntent.getActivity(
                context,
                id,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, type.channelId)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(
                    if (type == NotificationType.UPDATES || type == NotificationType.BUDGET) NotificationCompat.PRIORITY_HIGH
                    else NotificationCompat.PRIORITY_DEFAULT
                )
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification blocked: ${e.message}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Notification failed: ${e.message}")
            false
        }
    }

    /** Removes the sample notifications that dev6 debug builds could post (ids from idFor(type, "test")). */
    fun clearSamples(context: Context) {
        try {
            val nm = NotificationManagerCompat.from(context)
            NotificationType.entries.forEach { nm.cancel(idFor(it, "test")) }
        } catch (_: Exception) {
        }
    }

    /** Stable notification id for a key within a type's id range. */
    fun idFor(type: NotificationType, key: String): Int = (type.ordinal + 1) * 100_000 + Math.floorMod(key.hashCode(), 100_000)
}
