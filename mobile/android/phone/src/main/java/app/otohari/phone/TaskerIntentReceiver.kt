package app.otohari.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.otohari.listening.TaskerHost

/**
 * Receives sanitized Tasker / automation broadcasts (`app.otohari.action.*`) when opted in via
 * [TaskerApi.isEnabled] and routes them to [TaskerHost.taskerBridge].
 */
class TaskerIntentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!TaskerApi.isEnabled(context)) return
        val command = TaskerApi.parseCommand(intent) ?: return
        val host = context.applicationContext as? TaskerHost ?: return
        val bridge = host.taskerBridge
        if (bridge.isAttached) {
            bridge.dispatch(command)
        } else {
            val pending = goAsync()
            bridge.dispatchOrRestore(context.applicationContext, command) {
                pending.finish()
            }
        }
    }
}
