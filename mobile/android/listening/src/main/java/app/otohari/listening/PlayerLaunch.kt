package app.otohari.listening

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** A private activity alias opens the player. The ordinary launcher never requests playback. */
object PlayerLaunch {
    private fun alias(context: Context) = ComponentName(context.packageName, context.packageName + ".NowPlaying")
    private fun action(context: Context) = context.packageName + ".OPEN_PLAYER"

    private fun mediaAction(context: Context) = context.packageName + ".OPEN_MEDIA"

    fun intent(context: Context): PendingIntent = pending(context, action(context))

    // The widget always opens Now Playing. The media card may also reveal an active speaker.
    // Never store a receiver, track, or account in a PendingIntent. Check the live route on tap.
    internal fun mediaIntent(context: Context): PendingIntent = pending(context, mediaAction(context))

    private fun pending(context: Context, action: String): PendingIntent {
        val open = Intent(action).setComponent(alias(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
    }

    internal fun requested(context: Context, intent: Intent?): Boolean =
        valid(context, intent) && intent?.action == action(context)

    internal fun mediaRequested(context: Context, intent: Intent?): Boolean =
        valid(context, intent) && intent?.action == mediaAction(context)

    internal fun showOutput(fromMedia: Boolean, connected: Boolean, preview: Boolean) =
        fromMedia && connected && !preview

    private fun valid(context: Context, intent: Intent?): Boolean =
        intent != null && intent.component == alias(context) &&
            intent.data == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
}
