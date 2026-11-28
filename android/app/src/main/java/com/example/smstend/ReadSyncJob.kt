package com.example.smstend

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log

/** Fallback for live sync: every 15 minutes (Android's shortest period), even if SyncService was stopped. */
class ReadSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            var retry = false
            try {
                Pro.refresh(this)   // the subscription can end or renew while the app is closed
                ReadSync.applyWebReads(this)
                PhoneContacts.sync(this)
                ReadSync.run(this)
                SyncService.apply(this)   // restart live sync if Android stopped it
            } catch (e: Exception) {
                Log.w("SmsTend", "Periodic sync failed: ${e.message}")
                retry = true
            }
            jobFinished(params, retry)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB_ID) != null) return
            try { scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, ReadSyncJob::class.java))
                .setPeriodic(15 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)   // survives a reboot (needs RECEIVE_BOOT_COMPLETED)
                .build()) } catch (e: Exception) { Log.w("SmsTend", "Could not schedule the periodic sync: ${e.message}") }
        }
    }
}
