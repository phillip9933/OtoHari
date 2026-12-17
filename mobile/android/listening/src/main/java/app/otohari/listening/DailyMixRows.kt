package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.mixRows(mix: DailyMix, account: DroppedNeedle.Session, player: LibraryPlayer,
    television: Boolean, playingRow: Int?, expired: () -> Unit, requests: SongRequests?, restore: String?, restored: () -> Unit,
    album: (Pin, String) -> Unit, play: (Int) -> Unit, choices: InlineRows, select: (Int) -> Unit, more: (Track) -> Unit) {
    val artwork = mix.entries.any { it.tile != null }
    item { Text(mix.summary(LocalLanguage.current.active), color = muted, modifier = Modifier.padding(vertical = if (television) 0.dp else 6.dp)) }
    itemsIndexed(mix.entries) { position, entry ->
        val anchor = "mix:$position"
        val index = entry.queueIndex
        val online = !account.offlineOnly && !player.preferences.offlineOnly.collectAsState().value && player.downloads?.online != false
        val available = online && player.listeningAlong.collectAsState().value == null
        val jacket: @Composable () -> Unit = {
            if (artwork) {
                val frame = Modifier.size(if (television) 50.dp else 46.dp).clip(RoundedCornerShape(8.dp))
                    .clearAndSetSemantics {}
                if (entry.tile != null) Cover(account, "", frame, tile = entry.tile, cacheOnly = !online)
                else Box(frame.background(panel), contentAlignment = Alignment.Center) { Text("♫", color = lime) }
            }
        }
        val request = entry.request?.takeIf { available && requests != null }
        val actions: @Composable () -> Unit = {
            // Keep the TV Preview and Album columns aligned with Preview and More on playable rows.
            if (television && request != null && requests != null) RequestSong(requests, request)
            if (available) entry.sample?.let {
                if (television) SampleButton(it, player, true, expired)
                else Box(Modifier.width(if (index == null) 104.dp else 48.dp)) {
                    SampleButton(it, player, false, expired, headphones = true)
                }
            }
            val trailing: @Composable () -> Unit = {
                if (index != null) {
                    val label = "More for " + entry.title
                    if (television) ShelfSongMenu(player, mix.tracks[index], compact = true, options = more)
                    else AlbumIcon(label, R.drawable.oh_ellipsis_vertical, raised = false) { more(mix.tracks[index]) }
                } else if (entry.localAlbum != null) {
                    val focus = remember { FocusRequester() }
                    Box(Modifier.focusRequester(focus)) {
                        LabeledKey("Album", "Open " + entry.album) { album(requireNotNull(entry.localAlbum), anchor) }
                    }
                    if (restore == anchor) LaunchedEffect(anchor) {
                        if (television) { withFrameNanos { }; focus.requestFocus() }
                        restored()
                    }
                } else entry.details?.let { CatalogDetails(account, player, it, television, expired, label = "Album") }
            }
            // Keep vertical focus on Preview even when the neighboring button changes to Queued.
            if (television) Box(Modifier.width(76.dp), contentAlignment = Alignment.CenterEnd) { trailing() }
            else trailing()
            if (!television && request != null && requests != null) RequestSong(requests, request)
        }
        if (!television && index == null) {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    jacket()
                    Column(Modifier.weight(1f)) { MixRecommendation(entry) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
            }
        } else SelectionCell(choices, index) { hold ->
            Row(Modifier.padding(vertical = if (television) 0.dp else 3.dp), verticalAlignment = Alignment.CenterVertically) {
                jacket()
                if (index != null) {
                    MusicRow(entry.title, entry.subtitle(LocalLanguage.current.active), index == playingRow, hold = if (television) ({ select(index) }) else hold) { play(index) }
                } else Column(Modifier.weight(1f).padding(10.dp)) { MixRecommendation(entry) }
                actions()
            }
        }
    }
}

@Composable
private fun MixRecommendation(entry: DailyMix.Entry) {
    Text(entry.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(entry.subtitle(LocalLanguage.current.active), color = muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    entry.reason?.let { Text(it, color = muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
internal fun SampleButton(item: CatalogItem, player: LibraryPlayer, television: Boolean, expired: () -> Unit,
                          headphones: Boolean = false, weekly: WeeklyAlbum? = null) {
    // Keep the source row mounted and retain the exact item opened, even for computed samples.
    var showing by remember(player) { mutableStateOf<CatalogItem?>(null) }
    // Starting a sample ends a Jam. Guard both composition and a tap racing a session change.
    if (player.listeningAlong.collectAsState().value != null) return
    val open = {
        if (player.downloads?.online != false && !player.preferences.offlineOnly.value &&
            player.preview.open(item, weekly)) showing = item
    }
    val label = LocalLanguage.current.active[InterfaceLabel.PreviewMusic]
    if (headphones) {
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        var focused by remember { mutableStateOf(false) }
        Surface(onClick = open, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            color = if (focused) lime else if (television) panel else androidx.compose.ui.graphics.Color.Transparent,
            contentColor = if (focused) androidx.compose.material3.MaterialTheme.colorScheme.onPrimary else lime,
            modifier = Modifier.then(if (television) Modifier.fillMaxWidth().padding(vertical = 6.dp) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "$label ${item.title}" }) {
            Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_headphones),
                    null, Modifier.size(17.dp))
                BoxWithConstraints {
                    if (maxWidth >= maxOf(64, label.length * 9).dp * fontScale)
                        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    } else LabeledKey(label, label + " " + item.title, click = open)
    showing?.let { SampleDialog(it, player, television, expired) { showing = null } }
}

@Composable
internal fun SampleDialog(item: CatalogItem, player: LibraryPlayer, television: Boolean,
                             expired: () -> Unit, dismissed: () -> Unit) {
    val preview by player.preview.status.collectAsState()
    DisposableEffect(player, item) {
        onDispose { if (player.preview.status.value?.item === item) player.preview.close() }
    }
    val current = preview
    if (current == null || current.item !== item) {
        LaunchedEffect(item) { dismissed() }
        return
    }
    Dialog(onDismissRequest = { player.preview.close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val screen = androidx.compose.ui.platform.LocalConfiguration.current
        val width = if (television) 680.dp else 420.dp
        val height = screen.screenHeightDp.dp * if (television) .88f else .76f
        Box(if (television) Modifier.fillMaxSize() else Modifier, contentAlignment = Alignment.Center) {
            Surface(Modifier.padding(horizontal = 16.dp).widthIn(max = width).fillMaxWidth().heightIn(max = height),
                shape = RoundedCornerShape(24.dp), color = if (television) ink else panel,
                contentColor = lettering, shadowElevation = 10.dp) {
                // The dialog owns its window, so route media keys to the clip here.
                Column(Modifier.onPreviewKeyEvent { player.mediaKey(it.nativeKeyEvent) }
                    .padding(horizontal = if (television) 28.dp else 20.dp, vertical = 12.dp)) {
                    SampleTransport(player, current, television, expired)
                }
            }
        }
    }
}
