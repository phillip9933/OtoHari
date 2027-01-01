package app.otohari.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.PlayerField
import app.otohari.core.PlayerGrid

internal enum class ItemCategory(val title: String) {
    Playback("Playback"), Track("Track information"), Time("Time & progress"),
    Queue("Queue & library"), Artwork("Artwork & widgets"), More("More actions")
}

private fun itemDetails(field: PlayerField) = when (field) {
    PlayerField.Transport -> ItemCategory.Playback to R.drawable.oh_play
    PlayerField.Previous -> ItemCategory.Playback to R.drawable.oh_skip_back
    PlayerField.Toggle -> ItemCategory.Playback to R.drawable.oh_play
    PlayerField.Next -> ItemCategory.Playback to R.drawable.oh_skip_forward
    PlayerField.Play -> ItemCategory.Playback to R.drawable.oh_play_filled
    PlayerField.Pause -> ItemCategory.Playback to R.drawable.oh_pause_filled
    PlayerField.Modes -> ItemCategory.Playback to R.drawable.oh_shuffle
    PlayerField.Repeat -> ItemCategory.Playback to R.drawable.oh_repeat
    PlayerField.Shuffle -> ItemCategory.Playback to R.drawable.oh_shuffle
    PlayerField.Volume -> ItemCategory.Playback to R.drawable.oh_volume_2
    PlayerField.Output -> ItemCategory.Playback to R.drawable.oh_headphones
    PlayerField.TrackInfo -> ItemCategory.Track to R.drawable.oh_info
    PlayerField.Title -> ItemCategory.Track to R.drawable.oh_eighth_note
    PlayerField.Artist -> ItemCategory.Track to R.drawable.oh_user_round
    PlayerField.Album -> ItemCategory.Track to R.drawable.oh_disc_3
    PlayerField.Text -> ItemCategory.Track to R.drawable.oh_pencil
    PlayerField.Heading -> ItemCategory.Track to R.drawable.oh_panel_bottom
    PlayerField.Quality -> ItemCategory.Track to R.drawable.oh_audio_lines
    PlayerField.Lyrics -> ItemCategory.Track to R.drawable.oh_mic_vocal
    PlayerField.Timeline -> ItemCategory.Time to R.drawable.oh_gauge
    PlayerField.Seek -> ItemCategory.Time to R.drawable.oh_sliders_horizontal
    PlayerField.Elapsed -> ItemCategory.Time to R.drawable.oh_clock_arrow_left
    PlayerField.Duration -> ItemCategory.Time to R.drawable.oh_timer
    PlayerField.Remaining -> ItemCategory.Time to R.drawable.oh_timer
    PlayerField.Queue -> ItemCategory.Queue to R.drawable.oh_list_music
    PlayerField.QueuePanel -> ItemCategory.Queue to R.drawable.oh_list
    PlayerField.UpNext -> ItemCategory.Queue to R.drawable.oh_list_end
    PlayerField.Playlist -> ItemCategory.Queue to R.drawable.oh_list_plus
    PlayerField.Favorite -> ItemCategory.Queue to R.drawable.oh_heart
    PlayerField.Rating -> ItemCategory.Queue to R.drawable.oh_star
    PlayerField.Download -> ItemCategory.Queue to R.drawable.oh_download
    PlayerField.TrackRadio -> ItemCategory.Queue to R.drawable.oh_radio
    PlayerField.Artwork -> ItemCategory.Artwork to R.drawable.oh_disc_3
    PlayerField.Fireplace -> ItemCategory.Artwork to R.drawable.oh_sun
    PlayerField.Clock -> ItemCategory.Artwork to R.drawable.oh_timer
    PlayerField.Vu -> ItemCategory.Artwork to R.drawable.oh_gauge
    PlayerField.Levels -> ItemCategory.Artwork to R.drawable.oh_audio_lines
    PlayerField.Sleep -> ItemCategory.More to R.drawable.oh_timer
    PlayerField.Settings -> ItemCategory.More to R.drawable.oh_sliders_horizontal
    PlayerField.More -> ItemCategory.More to R.drawable.oh_ellipsis_vertical
    PlayerField.Close -> ItemCategory.More to R.drawable.oh_chevron_down
}

@Composable
internal fun EditorAddItems(grid: PlayerGrid, television: Boolean, selected: ItemCategory?,
                            select: (ItemCategory) -> Unit, returning: PlayerField?, choose: (PlayerField) -> Unit) {
    val groups = remember(grid, television) {
        PlayerField.entries.filter { grid.canAdd(it) && (!television || it != PlayerField.Download) }
            .groupBy { itemDetails(it).first }
    }
    val categories = ItemCategory.entries.filter { it in groups }
    if (categories.isEmpty()) {
        Text("All available items are already in this layout.", color = muted)
        return
    }
    val category = selected?.takeIf { it in categories } ?: categories.first()
    val fields = groups.getValue(category)
    EditorChoice("Category", category.title, categories.map { it.title },
        Modifier.editorEntry(television && returning !in fields)) { select(categories[it]) }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for ((index, field) in fields.withIndex()) key(field) {
            if (index != 0) HorizontalDivider(color = muted.copy(alpha = .18f))
            TextButton({ choose(field) }, Modifier.fillMaxWidth().heightIn(min = 54.dp).editorEntry(television && field == returning),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                Icon(painterResource(itemDetails(field).second), null, Modifier.size(22.dp), lime)
                Text(field.title, Modifier.weight(1f).padding(horizontal = 14.dp), color = lettering,
                    style = MaterialTheme.typography.bodyLarge)
                Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp), muted)
            }
        }
    }
}

@Composable
internal fun EditorProperties(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), color = panel, contentColor = lettering,
        border = BorderStroke(1.dp, muted.copy(alpha = .18f)), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, Modifier.semantics { heading() }, color = lime, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun EditorSwitch(label: String, selected: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp))
        ListeningSwitch(selected, change, Modifier.semantics { contentDescription = label })
    }
}
