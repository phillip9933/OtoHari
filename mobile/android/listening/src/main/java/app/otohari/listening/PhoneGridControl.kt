package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile

// Use the platform's haptic preference. Editor previews never invoke this callback.
internal val LocalDeckArtwork = compositionLocalOf<PlayerTile?> { null }

@Composable
internal fun rememberPlayerPulse(tile: PlayerTile?, style: app.otohari.core.DeckKeyStyle? = null): () -> Unit {
    val view = androidx.compose.ui.platform.LocalView.current
    val feedback = if (LocalTelevision.current || tile == null) "off" else tile.appearance.buttonHaptics ?:
        if (tile.field.adjustable || style != null && style != app.otohari.core.DeckKeyStyle.Outline) "soft" else "off"
    return remember(view, feedback) {
        {
            when (feedback) {
                "firm" -> view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                "soft" -> view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            Unit
        }
    }
}

// Only unstyled phone buttons use this face. A deck key always owns its finish.
internal val LocalPhoneGridButton = compositionLocalOf<PlayerTile?> { null }

internal val PlayerTile.hasPhoneFace get() = field == PlayerField.Rating || field == PlayerField.Output || phoneGlyph() != null

internal fun PlayerTile.phoneGlyph() = when (field) {
    PlayerField.Previous -> R.drawable.oh_skip_back
    PlayerField.Next -> R.drawable.oh_skip_forward
    PlayerField.Toggle, PlayerField.Pause -> if (playIcon) R.drawable.oh_pause else R.drawable.oh_pause_filled
    PlayerField.Play -> if (playIcon) R.drawable.oh_play else R.drawable.oh_play_filled
    PlayerField.Repeat -> R.drawable.oh_repeat
    PlayerField.Shuffle -> R.drawable.oh_shuffle
    PlayerField.Lyrics -> R.drawable.oh_mic_vocal
    PlayerField.Queue -> R.drawable.oh_list_music
    PlayerField.Favorite -> R.drawable.oh_heart
    PlayerField.More -> R.drawable.oh_ellipsis_vertical
    PlayerField.Playlist -> R.drawable.oh_list_plus
    PlayerField.Sleep -> R.drawable.oh_timer
    PlayerField.Levels -> R.drawable.oh_audio_lines
    PlayerField.Settings -> R.drawable.oh_sliders_horizontal
    PlayerField.Download -> R.drawable.oh_download
    PlayerField.Close -> R.drawable.oh_chevron_down
    PlayerField.TrackRadio -> R.drawable.oh_radio
    else -> null
}

@Composable
internal fun PhoneGridControl(tile: PlayerTile, label: String, modifier: Modifier = Modifier,
                              transport: Transport? = null, active: Boolean = false,
                              enabled: Boolean = true, rating: Int? = null, click: () -> Unit) {
    val pulse = rememberPlayerPulse(tile)
    val customBg = parseHexColor(tile.appearance.buttonColor)
    val customIcon = parseHexColor(tile.appearance.buttonIconColor)
    val bgModifier = if (customBg != null && tile.buttonStyle == null) {
        val radius = (tile.cornerRadius ?: 12).dp
        Modifier.background(customBg, androidx.compose.foundation.shape.RoundedCornerShape(radius))
    } else Modifier
    IconButton(onClick = { pulse(); click() }, enabled = enabled, modifier = modifier.fillMaxSize().then(bgModifier).semantics {
        contentDescription = label
        if (active || transport == Transport.Shuffle) selected = active
    }) {
        if (tile.field == PlayerField.Rating) PhoneGridStars(tile, rating ?: 0)
        else {
            val tint = when {
                !enabled -> muted.copy(alpha = .4f)
                active -> lime
                else -> customIcon ?: lettering
            }
            if (tile.frameInsideKey) TileContent(tile) { PhoneGridFace(tile, transport, tint, active) }
            else PhoneGridFace(tile, transport, tint, active)
        }
    }
}

// The editor supplies the sample state. Playback supplies the live icon and tint.
@Composable
internal fun PhoneGridFace(tile: PlayerTile, transport: Transport? = null, tint: Color = lettering,
                           active: Boolean = false) {
    val large = tile.field == PlayerField.Toggle || tile.field == PlayerField.Play || tile.field == PlayerField.Pause
    val standardSize = when {
        large -> 32
        tile.field == PlayerField.Previous || tile.field == PlayerField.Next -> 28
        else -> 20
    }
    val icon = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f)
        else Modifier.size((tile.iconSize ?: standardSize).dp)
    val glyph = when (transport) {
        Transport.RepeatOne -> R.drawable.oh_repeat_1
        Transport.Retry -> R.drawable.oh_refresh_cw
        Transport.Play -> if (tile.playIcon) R.drawable.oh_play else R.drawable.oh_play_filled
        Transport.Stop, Transport.Downloaded -> null
        else -> if (tile.field == PlayerField.Favorite && active) R.drawable.oh_heart_filled else tile.phoneGlyph()
    }
    if (glyph != null && tile.field == PlayerField.Toggle && tile.iconSize == null &&
        tile.appearance.iconMode != "fill" && !tile.playIcon) {
        Box(Modifier.sizeIn(maxWidth = 56.dp, maxHeight = 56.dp).aspectRatio(1f).background(actionFill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(glyph), null, icon, actionInk)
        }
    } else if (glyph != null) Icon(painterResource(glyph), null, icon, tint)
    else TransportGlyph(transport ?: Transport.Cast, tint, icon.aspectRatio(1f), false)
}

@Composable
internal fun PhoneGridStars(tile: PlayerTile, value: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                PhoneGridStar(tile, index < value)
            }
        }
    }
}

@Composable
internal fun PhoneGridStar(tile: PlayerTile, lit: Boolean) {
    Icon(painterResource(if (lit) R.drawable.oh_star_filled else R.drawable.oh_star), null,
        if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f) else Modifier.size((tile.iconSize ?: 20).dp),
        tint = if (lit) lime else lettering)
}
