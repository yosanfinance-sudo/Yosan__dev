package com.example.features.notifications

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Hourly, battery-friendly job for reminders and summaries (no network, no wake-ups of its own). */
class NotificationCheckJobService : JobService() {

    private var job: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        job = CoroutineScope(Dispatchers.IO).launch {
            try {
                NotificationCoordinator.runScheduledChecks(applicationContext)
            } catch (e: Exception) {
                Log.w(TAG, "Notification checks failed: ${e.message}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        private const val TAG = "NotificationCheckJob"
        private const val JOB_ID = 9101

        fun schedule(context: Context) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (scheduler.getPendingJob(JOB_ID) != null) return
                val info = JobInfo.Builder(JOB_ID, ComponentName(context, NotificationCheckJobService::class.java))
                    .setPeriodic(60 * 60 * 1000L, 15 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(info)
            } catch (e: Exception) {
                Log.w(TAG, "Could not schedule notification checks: ${e.message}")
            }
        }

        /** Stops the checks when nobody is signed in; [schedule] starts them again on the next sign-in. */
        fun cancel(context: Context) {
            try {
                (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)?.cancel(JOB_ID)
            } catch (e: Exception) {
                Log.w(TAG, "Could not cancel notification checks: ${e.message}")
            }
        }
    }
}
