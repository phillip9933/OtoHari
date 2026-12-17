package app.otohari.listening

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode

// Single-line fields consume vertical arrows before TV focus can move to the results.
// Leave horizontal cursor movement, select, and keyboard submission with the field.
@Composable
internal fun Modifier.remoteSearchNavigation(
    television: Boolean = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
): Modifier {
    if (!television) return this
    val focus = LocalFocusManager.current
    val mode = LocalInputModeManager.current
    return onPreviewKeyEvent { event ->
        if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
        val direction = when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> FocusDirection.Down
            KeyEvent.KEYCODE_DPAD_UP -> FocusDirection.Up
            else -> return@onPreviewKeyEvent false
        }
        // Typing with a software keyboard can leave this window in touch mode.
        if (mode.inputMode != InputMode.Keyboard) mode.requestInputMode(InputMode.Keyboard)
        focus.moveFocus(direction)
    }
}
