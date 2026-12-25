package com.example.features.updater

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.example.utils.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class UpdateCheckJobService : JobService() {

    private var jobScope: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val prefs = AppPreferences(applicationContext)
        if (!prefs.isAutoCheckUpdatesEnabled) {
            jobFinished(params, false)
            return false
        }

        jobScope = CoroutineScope(Dispatchers.IO).launch {
            try {
                Log.d(TAG, "Starting periodic background update check...")
                val updater = UpdateManager(applicationContext)
                updater.checkInBackground()
            } catch (e: Exception) {
                Log.w(TAG, "Background update check failed: ${e.message}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        jobScope?.cancel()
        return true
    }

    companion object {
        private const val TAG = "UpdateCheckJobService"
        private const val JOB_ID = 9001
        private const val ONE_OFF_JOB_ID = 9002
        private const val PERIOD_MS = 6 * 60 * 60 * 1000L

        fun schedulePeriodicCheck(context: Context) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                cancelLegacyAlarm(context)
                // Already scheduled with this interval (older versions used 15 minutes: replace those)
                if (scheduler.getPendingJob(JOB_ID)?.intervalMillis == PERIOD_MS) return

                val component = ComponentName(context, UpdateCheckJobService::class.java)
                val builder = JobInfo.Builder(JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)

                val result = scheduler.schedule(builder.build())
                if (result == JobScheduler.RESULT_SUCCESS) {
                    Log.d(TAG, "Scheduled background update check successfully (JOB_ID=$JOB_ID)")
                } else {
                    Log.w(TAG, "Failed to schedule background update check: $result")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error scheduling update check job: ${e.message}", e)
            }
        }

        fun scheduleOneOffCheck(context: Context, delayMillis: Long = 5_000L) {
            if (!UpdateManager.isBackgroundCheckDue(AppPreferences(context).lastUpdateCheckAt)) return
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val component = ComponentName(context, UpdateCheckJobService::class.java)
                val builder = JobInfo.Builder(ONE_OFF_JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(delayMillis)
                    .setOverrideDeadline(delayMillis + 15_000L)

                scheduler.schedule(builder.build())
            } catch (e: Exception) {
                Log.w(TAG, "Error scheduling one-off check: ${e.message}")
            }
        }

        /** Versions up to 1.1.62 also repeated the check with an alarm every 30 minutes. */
        private fun cancelLegacyAlarm(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return
            val intent = android.content.Intent("com.example.ACTION_CHECK_UPDATES_ALARM")
                .setComponent(ComponentName(context, "com.example.features.updater.UpdateAlarmReceiver"))
            val immutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) android.app.PendingIntent.FLAG_IMMUTABLE else 0
            android.app.PendingIntent
                .getBroadcast(context, 9003, intent, android.app.PendingIntent.FLAG_NO_CREATE or immutable)
                ?.let { alarmManager.cancel(it); it.cancel() }
        }
    }
}
