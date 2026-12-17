package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer

private enum class SplitAction { Expand, Lyrics, Rate, Shuffle, Repeat, Pin, More }

@Composable
internal fun SplitPlayerActions(
    library: LibraryPlayer, home: HomeModel, track: Track, television: Boolean,
    expand: () -> Unit, lyrics: () -> Unit, rate: () -> Unit, actions: () -> Unit
) {
    val language = LocalLanguage.current.active
    val order by library.upcoming.collectAsState()
    val repeat = repeatMode(library.player)
    val following by library.listeningAlong.collectAsState()
    val album = track.albumPin
    val pinned = album != null && album in home.layout
    var focus by remember { mutableStateOf<SplitAction?>(null) }
    fun label(action: SplitAction) = language[when (action) {
        SplitAction.Expand -> InterfaceLabel.ExpandPlayer
        SplitAction.Lyrics -> InterfaceLabel.Lyrics
        SplitAction.Rate -> InterfaceLabel.RateFavorite
        SplitAction.Shuffle -> if (order.shuffled) InterfaceLabel.RestoreOrder else InterfaceLabel.ShuffleUpcoming
        SplitAction.Repeat -> when (repeat) {
            Player.REPEAT_MODE_ONE -> InterfaceLabel.RepeatOne
            Player.REPEAT_MODE_ALL -> InterfaceLabel.RepeatAll
            else -> InterfaceLabel.RepeatOff
        }
        SplitAction.Pin -> if (pinned) InterfaceLabel.UnpinAlbum else InterfaceLabel.PinAlbum
        SplitAction.More -> InterfaceLabel.More
    }]
    // Keep the whole row visible at the narrowest split width. Focus is keyed by
    // action so changing a repeat mode or pin updates the caption in place.
    Row(Modifier.fillMaxWidth().focusGroup().semantics { isTraversalGroup = true }, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        @Composable fun action(key: SplitAction, @DrawableRes glyph: Int, active: Boolean? = null,
                               enabled: Boolean = true, click: () -> Unit) {
            val focused = key == focus
            val title = label(key)
            val origin = when (key) {
                SplitAction.Expand -> Modifier.playerReturnFocus(PlayerOrigin.Expand)
                SplitAction.Lyrics -> Modifier.playerReturnFocus(PlayerOrigin.Lyrics)
                else -> Modifier
            }
            Surface(onClick = click, enabled = enabled, shape = CircleShape,
                color = if (focused) lime else panel,
                modifier = origin.weight(1f, fill = false).size(48.dp)
                    .onFocusChanged { if (it.isFocused) focus = key else if (focus == key) focus = null }
                    .semantics {
                        role = Role.Button
                        contentDescription = title
                        if (active != null) selected = active
                    }) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(glyph), null, Modifier.size(22.dp), tint = when {
                        !enabled -> muted.copy(alpha = .4f)
                        focused -> ink
                        active == true -> lime
                        else -> lettering
                    })
                }
            }
        }
        action(SplitAction.Expand, R.drawable.oh_expand_player, click = expand)
        action(SplitAction.Lyrics, R.drawable.oh_mic_vocal, click = lyrics)
        action(SplitAction.Rate, R.drawable.oh_heart, click = rate)
        action(SplitAction.Shuffle, R.drawable.oh_shuffle, order.shuffled,
            order.canToggle(library.player.currentMediaItemIndex), library::toggleShuffle)
        if (following == null) action(SplitAction.Repeat,
            if (repeat == Player.REPEAT_MODE_ONE) R.drawable.oh_repeat_1 else R.drawable.oh_repeat,
            repeat != Player.REPEAT_MODE_OFF) { library.player.repeatMode = (repeat + 1) % 3 }
        if (album != null && home.canPin) action(SplitAction.Pin, R.drawable.oh_pin, pinned) { home.toggle(album) }
        action(SplitAction.More, R.drawable.oh_ellipsis_vertical, click = actions)
    }
    if (television) Text(focus?.let(::label).orEmpty(), Modifier.clearAndSetSemantics {},
        color = lime, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
