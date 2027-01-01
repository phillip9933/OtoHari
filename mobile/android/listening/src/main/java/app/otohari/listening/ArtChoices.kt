package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.otohari.core.DeckKeyStyle
import app.otohari.core.KEY_ART
import app.otohari.core.TYPE_ART
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile
import app.otohari.core.TileAlign

@Composable
internal fun ArtChoices(tile: PlayerTile, change: (PlayerTile) -> Unit) = ArtChoices(tile, mixed = false, change)

@Composable
internal fun ArtChoices(tile: PlayerTile, mixed: Boolean, change: (PlayerTile) -> Unit) {
    val button = tile.field.button
    if (!button && !tile.field.metadata) return
    val current = if (button) tile.keyArt else tile.typeArt
    val choices = if (button) KEY_ART else TYPE_ART
    fun choose(value: String?) = change(if (button) tile.copy(keyArt = value) else tile.copy(typeArt = value))

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (button) "Key finish" else "Lettering", Modifier.weight(1f), color = lettering,
                style = MaterialTheme.typography.titleSmall)
            TextButton({ choose(null) }, enabled = mixed || current != null) { Text("Layout default") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 276.dp * LocalDensity.current.fontScale) 2 else 3
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in choices.chunked(columns)) {
                    val names = row.map { value -> value.replaceFirstChar { it.uppercaseChar() } }
                    SkinRow(names, if (mixed) -1 else row.indexOf(current), { choose(row[it]) }) { i ->
                        val style = row[i]
                        val sample = remember(button, style) {
                            if (button) PlayerTile(PlayerField.Play, 0, 0, 4, 4, keyArt = style)
                            else PlayerTile(PlayerField.Title, 0, 0, 10, 3, align = TileAlign.Center, typeArt = style)
                        }
                        Box(Modifier.fillMaxWidth().height(44.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                            if (button) Box(Modifier.size(44.dp)) {
                                ArtKeyFace(sample, style, pressed = false, focused = false, active = false) { tint ->
                                    Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(18.dp), tint)
                                }
                            } else StyledPlayerCaption(sample, "Aa", television = false, animateMarquee = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ButtonStyleSwatches(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    TextButton({ change(tile.copy(buttonStyle = null)) }, enabled = tile.buttonStyle != null) { Text("Follow player") }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 276.dp * LocalDensity.current.fontScale) 2 else 3
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in DeckKeyStyle.entries.chunked(columns)) {
                SkinRow(row.map { it.key.propertyTitle() }, row.indexOf(tile.buttonStyle), {
                    change(tile.copy(buttonStyle = row[it]))
                }, columns) { i ->
                    Box(Modifier.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                        DeckFaceplate(DeckKey(row[i], tile.buttonFinish)) { tint ->
                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(18.dp), tint)
                        }
                    }
                }
            }
        }
    }
}
