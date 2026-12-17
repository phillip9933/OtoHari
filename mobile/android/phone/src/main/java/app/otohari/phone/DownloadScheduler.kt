package app.otohari.phone

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import app.otohari.listening.DownloadJob

private const val DOWNLOAD_JOB = 7001

/** Only the phone registers a persistent job. Reopening the app must not reset the timer. */
internal fun Context.scheduleDownloadJob(unmetered: Boolean?): Boolean {
    val scheduler = getSystemService(JobScheduler::class.java) ?: return false
    return try {
        val existing = scheduler.getPendingJob(DOWNLOAD_JOB)
        if (unmetered == null) {
            scheduler.cancel(DOWNLOAD_JOB)
            return true
        }
        val network = if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val service = ComponentName(this, DownloadJob::class.java)
        @Suppress("DEPRECATION")
        if (existing?.service == service && existing.networkType == network &&
            existing.intervalMillis == DownloadJob.INTERVAL) return true
        scheduler.schedule(JobInfo.Builder(DOWNLOAD_JOB, service)
            .setRequiredNetworkType(network)
            .setPeriodic(DownloadJob.INTERVAL)
            .setPersisted(true)
            .build()) == JobScheduler.RESULT_SUCCESS
    } catch (_: RuntimeException) { false }
}
