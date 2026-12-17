package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun ArtistHeader(account: DroppedNeedle.Session, artist: Pin, section: ArtistSection, release: LibraryRelease, partial: Boolean, television: Boolean,
                          expired: () -> Unit, radio: (Pin) -> Unit, browse: (CatalogArtist) -> Unit, change: (ArtistSection, LibraryRelease) -> Unit) {
    var profile by remember(account, artist.id) { mutableStateOf<ArtistProfile?>(null) }
    var choosing by remember(artist.id, section) { mutableStateOf(false) }
    var reading by remember(artist.id) { mutableStateOf(false) }
    LaunchedEffect(account, artist.id) {
        try { profile = account.artistProfile(artist) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { /* Keep all library sections available. */ }
    }
    val summary = profile?.summary.orEmpty().ifBlank { artist.detail }
    val bio = profile?.biography.orEmpty()
    val tags = profile?.tags.orEmpty()
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ArtistPicture(account, artist.title, if (television) 108.dp else 88.dp, television, profile?.portrait, artist = artist)
        Column(Modifier.weight(1f)) {
            if (summary.isNotEmpty()) Text(summary, color = lime, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (bio.isNotEmpty()) Text(bio, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (tags.isNotEmpty()) Text(tags.take(4).joinToString(" · "), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bio.isNotEmpty() || tags.isNotEmpty() || summary.isNotEmpty()) Key("About") { reading = true }
                profile?.catalog?.let { catalog ->
                    Key("All releases") { browse(catalog) }
                    LovedArtistButton(account, catalog, expired)
                }
                (profile?.radio ?: artist.libraryRadio)?.let { station -> Key("Artist radio") { radio(station) } }
            }
        }
    }
    if (reading) AlertDialog(onDismissRequest = { reading = false }, title = { Text(artist.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (summary.isNotEmpty()) Text(summary)
                if (bio.isNotEmpty()) Text(bio)
                if (tags.isNotEmpty()) Text(tags.joinToString(" · "))
            }
        }, confirmButton = { Key("Close") { reading = false } })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in ArtistSection.entries) {
            Key(option.label, option == section) { if (option != section) change(option, LibraryRelease.All) }
        }
    }
    if (section == ArtistSection.Albums) {
        Key("Release type · " + release.label) { choosing = true }
        if (partial) {
            Text("Some release types are missing. Look under Unknown.", color = muted)
            Key("Refresh types") { change(section, release) }
        }
        if (choosing) AlertDialog(onDismissRequest = { choosing = false }, title = { Text("Release type") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (type in LibraryRelease.entries) Key(type.label, type == release) {
                        choosing = false
                        if (type != release) change(section, type)
                    }
                }
            }, confirmButton = { Key("Cancel") { choosing = false } })
    }
}
