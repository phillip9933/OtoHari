package app.otohari.listening

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import app.otohari.core.RequestLane
import app.otohari.core.RequestNews

/** Only registered by the development phone manifest. No credential or user ID in job extras. */
internal class RequestAlertDelivery(private val context: Context) {
    companion object {
        const val CHANNEL = "music-requests"
        const val JOB = 7003
        const val PERSONAL = 7004
        const val REVIEW = 7005
        private const val COUNTS = "otohari.request.counts"
        private const val APPROVALS = "otohari.request.approvals"
        private fun target(context: Context) = ComponentName(context.packageName, context.packageName + ".Downloads")
        private fun action(context: Context) = context.packageName + ".OPEN_REQUEST_UPDATES"

        fun requested(context: Context, intent: Intent): RequestLane? {
            if (intent.component != target(context) || intent.action != action(context)) return null
            return if (intent.getBooleanExtra(APPROVALS, false)) RequestLane.Approvals else RequestLane.History
        }
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    val permission get() = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun ready(): Boolean = runCatching {
        if (manager == null || !permission || !manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < 26) return true
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Music requests", NotificationManager.IMPORTANCE_DEFAULT))
        (manager.getNotificationChannel(CHANNEL)?.importance ?: 0) > NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    fun schedule(enable: Boolean): Boolean = runCatching {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        if (!enable) {
            scheduler.cancel(JOB)
            return true
        }
        val service = ComponentName(context, RequestCheckJob::class.java)
        if (scheduler.getPendingJob(JOB)?.service == service) return true
        val job = JobInfo.Builder(JOB, service).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60_000L).setPersisted(true).build()
        scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)

    fun clearApprovals() { runCatching { manager?.cancel(REVIEW) } }
    fun clear() {
        runCatching { manager?.cancel(PERSONAL) }
        clearApprovals()
    }

    /** Merge counts with an unread notice. A tap or dismissal retires only that lane.
     * Never store titles, requesters, server addresses or credentials on the lock screen. */
    fun post(news: RequestNews, admin: Boolean): Boolean {
        val updates = if (admin) intArrayOf(news.approvals)
            else intArrayOf(news.arrived.size, news.partial.size, news.declined.size)
        if (updates.all { it == 0 }) return true
        if (manager == null || !ready()) return false
        return runCatching {
            val id = if (admin) REVIEW else PERSONAL
            val previous = manager.activeNotifications.firstOrNull { it.id == id }?.notification?.extras?.getIntArray(COUNTS)
            for (i in updates.indices) updates[i] += previous?.getOrNull(i) ?: 0
            val title = if (admin) "New approval requests" else "Your music requests"
            val text = if (admin) "${updates[0]} sent for review" else buildList {
                if (updates[0] != 0) add("${updates[0]} ready")
                if (updates[1] != 0) add("${updates[1]} with songs missing")
                if (updates[2] != 0) add("${updates[2]} declined")
            }.joinToString(" · ")
            val intent = Intent(action(context)).setComponent(target(context)).putExtra(APPROVALS, admin)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val tap = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.oh_list_checks)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true)
                .addExtras(Bundle().apply { putIntArray(COUNTS, updates) }).build()
            if (!permission) return false
            manager.notify(id, notification)
            true
        }.getOrDefault(false)
    }
}
