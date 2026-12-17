package app.otohari.listening

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/** The phone manifest restricts delivery to media controllers. Never forward an incoming
 * intent, URI, client identifier or queue. The private service restores its own listener. */
class HeadsetPlayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON || !context.afterFirstUnlock()) return
        val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return
        if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount != 0 || key.isCanceled) return
        when (key.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { pauseGeneration++; return }
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> Unit
            else -> return
        }
        if (!DeviceVault(context).hasStoredData()) return
        val start = Intent(context, PlaybackService::class.java).setAction(RESUME)
            .putExtra(GENERATION, pauseGeneration)
        try {
            ContextCompat.startForegroundService(context, start)
        } catch (_: IllegalStateException) {
            // The system denied a background start. Never retry a stale Play.
        } catch (_: SecurityException) { /* Foreground playback is unavailable. */ }
    }

    internal companion object {
        const val RESUME = "app.otohari.HEADSET_RESUME"
        const val GENERATION = "pauseGeneration"
        // Both the receiver and service run on the phone process main thread.
        var pauseGeneration = 0L
            private set
    }
}

internal fun Context.afterFirstUnlock() = getSystemService(UserManager::class.java)?.isUserUnlocked == true
