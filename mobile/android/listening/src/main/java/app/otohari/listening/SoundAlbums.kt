package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun SimilarAlbumsByEar(account: DroppedNeedle.Session, id: String, place: AlbumPlace?, expired: () -> Unit, open: (Pin) -> Unit) {
    var albums by remember(account, id, place) { mutableStateOf(emptyList<SoundAlbum>()) }
    LaunchedEffect(account, id, place) {
        try {
            val rows = account.albumsByEar(id, place)
            ensureActive()
            albums = rows
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { /* Optional shelf on older servers or unanalysed albums. */ }
    }
    if (albums.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(LocalLanguage.current.active[InterfaceLabel.EarAlbums], color = headingInk, style = MaterialTheme.typography.titleMedium)
        albums.forEach { album ->
            SoundAlbumRow(account, album, null) { open(album.pin) }
        }
    }
}

@Composable
internal fun SoundAlbumRow(account: DroppedNeedle.Session, album: SoundAlbum, checked: Boolean?, choose: () -> Unit) {
    val label = listOfNotNull(album.pin.title, album.pin.detail.takeIf { it.isNotBlank() }, album.match?.let { "$it%" })
        .joinToString(" · ")
    if (LocalTelevision.current) {
        Key(label, selected = checked == true, click = choose)
        return
    }
    TextButton(onClick = choose, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Cover(account, album.pin.id, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(album.pin.title, color = lettering, style = MaterialTheme.typography.titleSmall)
            Text(album.pin.detail, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (checked != null) Checkbox(checked, null)
        album.match?.let { Text("$it%", color = lime) }
    }
}
