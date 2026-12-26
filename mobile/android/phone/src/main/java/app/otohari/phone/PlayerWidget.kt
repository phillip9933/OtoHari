package app.otohari.phone

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.otohari.listening.PlayerLaunch
import app.otohari.listening.TaskerBridge
import app.otohari.listening.TaskerHost
import app.otohari.listening.WidgetControls
import app.otohari.listening.WidgetHost

class PhoneApplication : Application(), WidgetHost, TaskerHost, app.otohari.playback.SpeakerHost,
    app.otohari.listening.DownloadJob.PhoneHost {
    override fun postDownloadProgress(id: Int, notification: android.app.Notification) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        getSystemService(android.app.NotificationManager::class.java)?.notify(id, notification)
    }

    override fun scheduleDownloads(unmetered: Boolean?) = scheduleDownloadJob(unmetered)

    override fun speakers(local: androidx.media3.common.Player, client: okhttp3.OkHttpClient,
                          media: (androidx.media3.common.MediaItem) -> app.otohari.playback.SpeakerMedia?):
        app.otohari.playback.SpeakerRoute = app.droppedneedle.mobile.PhoneSpeakers(this, local, client, media)

    override val controls = WidgetControls { PlayerWidget.render(this, it) }
    override var taskerEnabled: Boolean
        get() = TaskerApi.isEnabled(this)
        set(value) = TaskerApi.setEnabled(this, value)
    override val taskerBridge = TaskerBridge(
        isEnabled = { TaskerApi.isEnabled(this) },
        emitEvent = { event, snapshot ->
            if (TaskerApi.isEnabled(this)) {
                sendBroadcast(TaskerApi.eventIntent(this, event, snapshot))
            }
        },
    )
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.PLAY_DISTRIBUTION) app.otohari.core.DroppedNeedle.restrictToLibraryMedia()
        controls.refresh()
        // Play Services is optional for sideloaded phones.
        if (com.google.android.gms.common.GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this) == com.google.android.gms.common.ConnectionResult.SUCCESS) {
            app.otohari.listening.WearHost.setTransport(PhoneWearLink(this))
        }
    }
}

open class PlayerWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val controls = (context.applicationContext as WidgetHost).controls
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE, AppWidgetManager.ACTION_APPWIDGET_RESTORED -> controls.refresh()
            else -> controls.receive(intent.action)
        }
    }

    companion object {
        internal fun render(context: Context, state: WidgetControls.Display?) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                // The launcher keeps the provider's original component across APK updates.
                val provider = ComponentName(context.packageName, context.packageName + ".PlayerWidget")
                val ids = manager.getAppWidgetIds(provider)
                if (ids.isEmpty()) return
                val open = PlayerLaunch.intent(context)
                fun button(command: WidgetControls.Command): PendingIntent {
                    if (state == null) return open
                    val intent = Intent().setComponent(provider).setAction(state.action(command))
                    return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                }
                val playing = state?.playing == true
                val views = RemoteViews(context.packageName, R.layout.player_widget).apply {
                    setTextViewText(R.id.widget_title, state?.title ?: context.getString(R.string.app_name))
                    setTextViewText(R.id.widget_artist, state?.artist ?: context.getString(R.string.widget_resume))
                    setImageViewResource(R.id.widget_toggle, if (playing) R.drawable.widget_pause else R.drawable.widget_play)
                    setContentDescription(R.id.widget_toggle, context.getString(if (playing) R.string.widget_pause else R.string.widget_play))
                    setOnClickPendingIntent(R.id.widget_text, open)
                    setViewVisibility(R.id.widget_previous, if (state == null) android.view.View.GONE else android.view.View.VISIBLE)
                    setViewVisibility(R.id.widget_next, if (state?.canNext == true) android.view.View.VISIBLE else android.view.View.GONE)
                    setOnClickPendingIntent(R.id.widget_previous, button(WidgetControls.Command.Previous))
                    setOnClickPendingIntent(R.id.widget_toggle, button(WidgetControls.Command.Toggle))
                    setOnClickPendingIntent(R.id.widget_next, button(WidgetControls.Command.Next))
                }
                manager.updateAppWidget(ids, views)
            } catch (_: RuntimeException) {
                // An unavailable launcher must never interrupt playback. Retry on the next system update.
            }
        }
    }
}
