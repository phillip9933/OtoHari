package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import app.otohari.playback.PlaybackPreferences

@Composable
internal fun ScreenSetting(prefs: PlaybackPreferences, television: Boolean) {
    val language = LocalLanguage.current.active
    val enabled by prefs.keepScreenOn.collectAsState()
    if (television) {
        Key(language[InterfaceLabel.Screen] + " · " + if (enabled) "On" else "Off", enabled) {
            prefs.setKeepScreenOn(!enabled)
        }
        Text("Only in Now Playing and Artwork on this TV.", color = muted)
    } else {
        Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = prefs::setKeepScreenOn)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(language[InterfaceLabel.Screen])
                Text("While Now Playing is open on this device.", color = muted)
            }
            ListeningSwitch(enabled, onCheckedChange = null)
        }
    }
}

@Composable
internal fun KeepPlayerAwake(prefs: PlaybackPreferences) {
    val enabled by prefs.keepScreenOn.collectAsState()
    if (!enabled) return
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}
