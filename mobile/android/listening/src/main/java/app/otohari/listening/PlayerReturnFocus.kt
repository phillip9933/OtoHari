package app.otohari.listening

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester

/** Return to the control, even if the playing track changed while browsing the player. */
internal enum class PlayerOrigin { Header, Mini, Expand, Lyrics }

internal val LocalPlayerOrigin = compositionLocalOf<PlayerOrigin?> { null }
private val LocalReturnFocus = compositionLocalOf<FocusRequester?> { null }

@Composable
internal fun Modifier.playerReturnFocus(control: PlayerOrigin): Modifier {
    val requester = LocalReturnFocus.current
    return if (requester != null && LocalPlayerOrigin.current == control) focusRequester(requester) else this
}

@Composable
internal fun PlayerReturnFocus(
    origin: PlayerOrigin?, split: Boolean, hasTrack: Boolean, headerFocus: FocusRequester,
    consumed: () -> Unit, content: @Composable () -> Unit
) {
    // A window resize can replace the entire split panel with the mini-player.
    val target = when {
        !hasTrack -> null
        origin == null || origin == PlayerOrigin.Header -> origin
        !split -> PlayerOrigin.Mini
        origin == PlayerOrigin.Mini -> PlayerOrigin.Expand
        else -> origin
    }
    val requester = remember { FocusRequester() }
    CompositionLocalProvider(LocalPlayerOrigin provides target, LocalReturnFocus provides requester, content = content)
    if (origin != null) LaunchedEffect(target) {
        if (target != null) {
            withFrameNanos { }
            (if (target == PlayerOrigin.Header) headerFocus else requester).requestFocus()
        }
        consumed()
    }
}
