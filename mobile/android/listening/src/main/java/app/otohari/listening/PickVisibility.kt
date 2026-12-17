package app.otohari.listening

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import app.otohari.core.DroppedNeedle
import app.otohari.core.WeeklyAlbum
import app.otohari.core.reportShown
import app.otohari.core.isShown

@Composable
internal fun Modifier.pickVisibility(session: DroppedNeedle.Session, album: WeeklyAlbum?, foreground: Boolean): Modifier {
    if (album?.weekly != true || album.group == null) return this
    val active = foreground && LocalWindowInfo.current.isWindowFocused
    var fraction by remember(album.group) { mutableFloatStateOf(0f) }
    if (album.isShown(active, 1f, fraction)) {
        LaunchedEffect(session, album.group) { session.reportShown(album) }
    }
    return onGloballyPositioned {
        val bounds = it.boundsInWindow()
        val area = it.size.width.toFloat() * it.size.height
        fraction = if (area > 0) bounds.width * bounds.height / area else 0f
    }
}
