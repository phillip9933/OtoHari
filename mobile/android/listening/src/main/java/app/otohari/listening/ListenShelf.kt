package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import java.text.DateFormat
import java.util.Date
import app.otohari.core.*
import app.otohari.home.HomeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun ListenTime(instant: Long, focused: Boolean) {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val label = remember(instant, configuration, java.util.TimeZone.getDefault().id) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(instant))
    }
    Text(label, color = if (focused) ink else muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

internal enum class ListenAction { Open, Options }
internal typealias ListenSelection = (RecentListen, ListenAction) -> Unit

@Composable
internal fun ListenOptions(event: RecentListen, television: Boolean, choose: ListenSelection) {
    if (!event.canShowActions) return
    val more = LocalLanguage.current.active[InterfaceLabel.More]
    val label = more + " · " + event.title
    if (television) LabeledKey(more, label) { choose(event, ListenAction.Options) }
    else IconButton(onClick = { choose(event, ListenAction.Options) }) {
        Icon(painterResource(R.drawable.oh_ellipsis_vertical), label, tint = muted)
    }
}

internal fun LazyListScope.listenShelf(
    account: DroppedNeedle.Session, model: HomeModel, data: LibraryContents, television: Boolean,
    display: ShelfDisplay?, expanded: Boolean, shelf: HomeShelf,
    restoreKey: String?, restored: () -> Unit, toggle: () -> Unit, listen: ListenSelection
) {
    val name = shelf.title
    val anchor = "rows:$name"
    val style = display ?: if (shelf == HomeShelf.Played) discoveryDisplay(television) else LibraryLayout().display(LibraryBlock.Played, television)
    item {
        if (television) SectionKey(model.layout.title(shelf, LocalLanguage.current.active), expanded, toggle)
        else PhoneSection(if (shelf == HomeShelf.Listens && model.layout.titles[shelf] == null) LocalLanguage.current.active[InterfaceLabel.SavedPlayed]
            else model.layout.title(shelf, LocalLanguage.current.active), expanded, toggle)
    }
    if (!expanded && !style.preview) return
    listenRows(account, model, data, television, style.takeUnless { expanded }, anchor, restoreKey, restored, listen)
}

internal fun LazyListScope.listenRows(
    account: DroppedNeedle.Session, model: HomeModel, data: LibraryContents, television: Boolean,
    preview: ShelfDisplay?, anchor: String, restoreKey: String?, restored: () -> Unit, listen: ListenSelection
) {
    if (data.listens.isEmpty()) {
        item { Text(LocalLanguage.current.active[data.note ?: InterfaceLabel.HistoryEmpty], color = muted) }
    } else if (preview != null) {
        shelfPreview(account, model, preview, television, emptyList(), listens = data.listens, listenMenu = listen, shelf = anchor,
            restoreKey = restoreKey, restored = restored) {
            listen(data.listens[it], ListenAction.Open)
        }
    } else {
        itemsIndexed(data.listens, key = { index, _ -> lineKey(anchor, index) }) { _, event ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (event.albumID != null || event.tile != null)
                    Cover(account, event.albumID.orEmpty(), Modifier.size(44.dp), tile = event.tile)
                val focus = remember { FocusRequester() }
                if (event.isAlbum && event.albumKey == restoreKey) LaunchedEffect(restoreKey) {
                    if (television) {
                        withFrameNanos { }
                        focus.requestFocus()
                    }
                    restored()
                }
                MusicRow(event.title, event.detail, false, Modifier.focusRequester(focus), playedAtMs = event.playedAtMs) { listen(event, ListenAction.Open) }
                ListenOptions(event, television, listen)
            }
        }
    }
}

/** Keep focus on the pending selection until it resolves or the listener backs out. */
@Composable
internal fun ListenLookup(
    account: DroppedNeedle.Session, event: RecentListen, expired: () -> Unit,
    dismiss: () -> Unit, openAlbum: (Pin) -> Unit, play: (Track) -> Unit
) {
    var failure by remember(event) { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(event.title, maxLines = 2) },
        text = { Text(failure ?: if (event.isAlbum) "Finding this album…" else "Finding this recording…") },
        confirmButton = { Key(if (failure == null) "Cancel" else "Dismiss", click = dismiss) })
    LaunchedEffect(account, event) {
        try {
            if (event.isAlbum) {
                val album = account.listenAlbum(event)
                ensureActive()
                if (album != null) openAlbum(album) else failure = "Couldn’t identify this album in your library."
                return@LaunchedEffect
            }
            val match = account.findListen(event)
            ensureActive()
            match.track?.let(play) ?: run { failure = match.message }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); failure = "Couldn’t check your library. Try again." }
    }
}
