package app.otohari.listening

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.otohari.playback.DownloadState

/** Reuse the channel from 1.8. Never ask for permission while downloading or playing. */
internal class DownloadAlerts(
    private val context: Context,
    private val post: (Int, android.app.Notification) -> Unit
) {
    companion object {
        const val CHANNEL = "offline-downloads"
        const val ID = 7002
        private fun target(context: Context) = ComponentName(context.packageName, context.packageName + ".Downloads")
        private fun action(context: Context) = context.packageName + ".OPEN_DOWNLOADS"
        fun requested(context: Context, intent: Intent) =
            intent.component == target(context) && intent.action == action(context)
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private var updated: Long? = null

    fun clear() {
        runCatching { manager?.cancel(ID) }
        updated = null
    }

    fun update(state: DownloadState) {
        // Suppress playback caching, scheduled refreshes and local disk operations.
        if (!state.busy || !state.manual || state.current == null) {
            if (updated != null) clear()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (updated?.let { now - it < 1000 } == true || manager == null) return
        updated = now
        // Permission and channel changes must never interrupt the transfer.
        runCatching {
            if (!manager.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= 26) {
                val channel = manager.getNotificationChannel(CHANNEL)
                if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return
                if (channel == null) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Offline downloads", NotificationManager.IMPORTANCE_LOW))
            }
            val open = Intent(action(context)).setComponent(target(context))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
            post(ID, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true).setSilent(true).setOngoing(true)
                .setContentTitle("Saving music offline")
                .setContentText(if (state.remaining > 1) "Songs left · " + state.remaining else "Open Downloads to manage")
                .setProgress(100, (state.progress * 100).toInt().coerceIn(0, 100), state.progress < 0)
                .setContentIntent(tap).build())
        }
    }
}

internal data class DownloadPermission(val enabled: Boolean, val importance: Int?) {
    val description get() = when {
        !enabled -> "Notifications are off for OtoHari."
        importance == NotificationManager.IMPORTANCE_NONE -> "Download notifications are off."
        else -> "Android can show progress while you save music."
    }

    fun details(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))

    fun destination(pkg: String): Intent {
        if (Build.VERSION.SDK_INT < 26) return details(pkg)
        val channel = enabled && importance != null
        return Intent(if (channel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, pkg).apply {
                if (channel) putExtra(Settings.EXTRA_CHANNEL_ID, DownloadAlerts.CHANNEL)
            }
    }
}

@Composable
internal fun DownloadNotificationSettings() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun read(): DownloadPermission? = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        DownloadPermission(manager.areNotificationsEnabled(),
            if (Build.VERSION.SDK_INT >= 26) manager.getNotificationChannel(DownloadAlerts.CHANNEL)?.importance else null)
    }.getOrNull()
    var access by remember(context) { mutableStateOf(read()) }
    var unavailable by remember { mutableStateOf(false) }
    DisposableEffect(context, lifecycle) {
        val refresh = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) access = read()
        }
        lifecycle.addObserver(refresh)
        onDispose { lifecycle.removeObserver(refresh) }
    }
    val permission = access ?: return
    Heading("Download notifications")
    Text(permission.description, color = muted)
    SecondaryButton(onClick = {
        val pkg = context.packageName
        unavailable = runCatching { context.startActivity(permission.destination(pkg)) }
            .recoverCatching { context.startActivity(permission.details(pkg)) }.isFailure
    }) { Text("Android notification settings") }
    if (unavailable) Text("Open OtoHari in Android settings and select Notifications.", color = muted)
}
