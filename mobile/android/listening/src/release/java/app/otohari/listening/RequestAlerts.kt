@file:Suppress("UNUSED_PARAMETER")
package app.otohari.listening

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import app.otohari.core.DroppedNeedle
import app.otohari.core.RequestLane

// No switch, JobService or notification handler in any distribution build.
internal object RequestAlerts {
    const val preview = false
    fun reset(context: Context) = Unit
    fun requested(context: Context, intent: Intent): RequestLane? = null
}

@Composable
internal fun RequestAlertSwitch(account: DroppedNeedle.Session) = Unit
