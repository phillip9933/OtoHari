package app.otohari.listening

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.AlbumPlace
import app.otohari.core.InterfaceLabel
import app.otohari.core.PlaylistSlot
import app.otohari.playback.LibraryPlayer
import androidx.compose.runtime.remember
import app.otohari.core.Pick
import app.otohari.core.Track
import app.otohari.playback.DownloadState

@Composable
internal fun UnavailablePlaylistRow(row: PlaylistSlot.Missing, position: Int, player: LibraryPlayer,
                                    online: Boolean, television: Boolean, expired: () -> Unit) {
    val sample = row.sample?.takeIf { online && player.listeningAlong.collectAsState().value == null }
    val unavailable = if (row.waiting) AlbumPlace.Waiting.label else LocalLanguage.current.active[InterfaceLabel.PlaylistUnavailable]
    Row(Modifier.fillMaxWidth().focusable(television && sample == null).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text((position + 1).toString(), Modifier.widthIn(min = 38.dp).padding(horizontal = 6.dp), color = muted)
        Column(Modifier.weight(1f)) {
            if (row.title.isNotBlank()) Text(row.title, style = MaterialTheme.typography.titleMedium,
                color = lettering, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(row.artist, row.album, unavailable).filter(String::isNotBlank).joinToString(" · "),
                color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (sample != null) Box(if (television) Modifier.width(160.dp) else Modifier.widthIn(max = 116.dp)) {
            SampleButton(sample, player, television, expired, headphones = true)
        }
    }
}

/** Keep selection order identical to the displayed playlist shelves. */
internal class PlaylistShelves(val ordered: List<Pick>) {
    val groups = if (ordered.isEmpty()) emptyMap() else mapOf("Playlists" to ordered)
}

@Composable
internal fun rememberPlaylistShelves(picks: List<Pick>, descending: Boolean, shelf: String? = null,
                                     folders: PhonePlaylistFolders? = null): PlaylistShelves {
    val folderOrder = folders?.folderOrder == true
    return remember(picks, descending, shelf, folders?.current, folders?.scoped, folders?.activeId, folders?.loading, folderOrder) {
        val title = compareBy<Pick> { it.pin.title.lowercase() }
        val order = if (descending) title.reversed() else title
        // Search and selection operate on the same visible, ordered set.
        val scoped = folders?.filtered(picks) ?: picks
        val rows = if (shelf == null) scoped else scoped.filter { shelf == it.shelf }
        PlaylistShelves(if (folderOrder) rows else rows.sortedWith(order.thenBy { it.pin.key }))
    }
}

/** Availability filters only the loaded songs, preserving repeated entries in the source order. */
internal class PlaylistRows(val songs: List<Track>, val downloadedIds: Set<String>?, val savedCount: Int?)

@Composable
internal fun rememberPlaylistRows(tracks: List<Track>, offline: DownloadState?, availability: PlaylistAvailability): PlaylistRows {
    val downloaded = if (offline?.ready == true) remember(offline.songs) {
        offline.songs.mapTo(hashSetOf()) { it.track.id }
    } else null
    val savedCount = remember(tracks, downloaded) { downloaded?.let { ids -> tracks.count { it.id in ids } } }
    return remember(tracks, downloaded, savedCount, availability) {
        val rows = if (downloaded == null || availability == PlaylistAvailability.All) tracks
            else tracks.filter { (it.id in downloaded) == (availability == PlaylistAvailability.Saved) }
        PlaylistRows(rows, downloaded, savedCount)
    }
}
