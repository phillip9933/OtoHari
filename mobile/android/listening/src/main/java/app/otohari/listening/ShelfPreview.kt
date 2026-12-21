package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel

@Composable
internal fun PinBatchActions(title: String, television: Boolean, browse: () -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    val viewTracks = language[InterfaceLabel.PinViewTracks]
    val dismiss = language[InterfaceLabel.Close]
    if (television) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Key(viewTracks, click = browse)
            Key(dismiss, click = close)
            Text(title, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        Surface(shape = RoundedCornerShape(14.dp), color = panel) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = browse) {
                    Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(viewTracks)
                }
                Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodyMedium,
                    color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = close) {
                    Icon(painterResource(R.drawable.oh_x), dismiss, Modifier.size(20.dp), tint = muted)
                }
            }
        }
    }
}

internal fun discoveryDisplay(television: Boolean) = ShelfDisplay(grid = true,
    columns = if (television) 5 else 2, rows = if (television) 1 else 2)

/** Limit rendering only. Selection still addresses the underlying collection. */
internal fun LazyListScope.shelfPreview(
    session: DroppedNeedle.Session, model: HomeModel, display: ShelfDisplay, television: Boolean,
    picks: List<Pick>, guides: List<DiscoverGuide> = emptyList(), restoreKey: String? = null,
    restored: () -> Unit = {}, listens: List<RecentListen> = emptyList(), listenMenu: ListenSelection? = null,
    cards: List<DiscoveryCard> = emptyList(), foreground: Boolean = false, refreshingCards: Boolean = false,
    local: app.otohari.playback.SavedMusic? = null, shelf: String? = null,
    songMenu: (@Composable (Track) -> Unit)? = null,
    preview: (@Composable (CatalogItem, WeeklyAlbum?) -> Unit)? = null, select: (Int) -> Unit
) {
    val count = minOf(display.capacity, maxOf(picks.size, guides.size, listens.size, cards.size))
    val target = when {
        restoreKey == null -> -1
        listens.isNotEmpty() -> listens.take(count).indexOfFirst { it.albumKey == restoreKey }
        cards.isNotEmpty() -> cards.returnIndex(restoreKey, count) ?: -1
        else -> picks.indexOfFirst { it.pin.key == restoreKey }
    }
    val gap = when (display.density) {
        ShelfDisplay.Density.Compact -> 4
        ShelfDisplay.Density.Normal -> 9
        ShelfDisplay.Density.Spacious -> 16
    }
    val columns = display.width
    val lineID: ((Int) -> Any)? = shelf?.let { name -> { line -> lineKey(name, line) } }
    items((count + columns - 1) / columns, key = lineID) { line ->
        Row(Modifier.fillMaxWidth().padding(vertical = (gap / 2).dp),
            horizontalArrangement = Arrangement.spacedBy((if (television) gap + 6 else if (display.grid) gap else minOf(gap, 7)).dp)) {
            repeat(columns) { column ->
                val i = line * columns + column
                if (i >= count) Spacer(Modifier.weight(1f)) else {
                    val guide = guides.getOrNull(i)
                    val pick = picks.getOrNull(i)
                    val listen = listens.getOrNull(i)
                    val card = cards.getOrNull(i)
                    val title = card?.title ?: listen?.title ?: guide?.title ?: pick?.pin?.title.orEmpty()
                    val subtitle = when {
                        card != null -> card.subtitle
                        listen != null -> listen.detail
                        guide != null -> "${guide.items.size} picks"
                        pick == null -> ""
                        pick.pin.kind == Kind.Track -> pick.pin.detail
                        pick.mix != null -> requireNotNull(pick.mix).summary(LocalLanguage.current.active)
                        pick.tracks.isNotEmpty() -> LocalLanguage.current.active.trackCount(pick.tracks.size)
                        else -> pick.pin.caption(LocalLanguage.current.active)
                    }
                    val requester = remember { FocusRequester() }
                    if (i == target) LaunchedEffect(restoreKey, refreshingCards) {
                        if (television) {
                            withFrameNanos { }
                            requester.requestFocus()
                        }
                        if (!refreshingCards) restored()
                    }
                    var focused by remember { mutableStateOf(false) }
                    val small = columns > 3 && !television
                    val artworkGrid = display.grid && !television && !small
                    val historyRow = !display.grid && !television && columns == 1 && listen != null
                    Column(Modifier.weight(1f)) {
                        val tile: @Composable (Modifier) -> Unit = { area ->
                            Surface(onClick = { select(i) }, color = if (focused) lime else if (artworkGrid || historyRow) ink else panel,
                                shape = RoundedCornerShape(if (small) 6.dp else 12.dp),
                                modifier = area.focusRequester(requester)
                                    .pickVisibility(session, card?.weekly, foreground).onFocusChanged {
                                        // A late response must not take focus back after the listener navigates away.
                                        if (refreshingCards && i == target && focused && !it.isFocused) restored()
                                        focused = it.isFocused
                                    }) {
                                val inset = if (artworkGrid || historyRow) 0.dp else if (small) 2.dp else 6.dp
                                val grid = display.grid
                                Column(Modifier.fillMaxWidth().padding(inset)) {
                                    if (grid) {
                                        val art = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f)
                                        val pin = pick?.pin
                                        val parts = pick?.art?.parts?.ifEmpty { model.gallery.art(pick.pin.key).parts }.orEmpty()
                                        val tile = listen?.tile ?: card?.tile ?: guide?.items?.firstNotNullOfOrNull { it.tile } ?: pin?.catalogTile
                                        when {
                                            local != null && pick != null && pin?.isCollection == true ->
                                                CollectionCover(session, pick.art.parts, art, cacheOnly = local, pin = pin)
                                            local != null -> Cover(session, pick?.tracks?.firstOrNull()?.albumId ?: pin?.albumId.orEmpty(),
                                                art, local, artist = pick?.savedArtist, cacheOnly = true)
                                            listen?.albumID != null -> Cover(session, listen.albumID.orEmpty(), art)
                                            tile != null -> Cover(session, "", art, tile = tile)
                                            pin?.kind == Kind.Artist -> Cover(session, pin.id, art, artist = pin)
                                            pin?.kind == Kind.Album -> Cover(session, pin.id, art)
                                            pin?.kind == Kind.Track -> Cover(session, pin.albumId, art)
                                            parts.isNotEmpty() || pin?.isCollection == true -> CollectionCover(session, parts, art, pin = pin)
                                            else -> Surface(art, color = ink, shape = RoundedCornerShape(8.dp)) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(title.take(1).uppercase(), color = lime, fontSize = 24.sp)
                                                }
                                            }
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (!grid && !television && columns == 1 && (pick?.pin?.kind == Kind.Track || card != null)) {
                                            if (pick != null && pick.pin.kind == Kind.Track)
                                                Cover(session, pick.pin.track(), Modifier.size(44.dp), local)
                                            else if (card?.tile != null) Cover(session, "", Modifier.size(44.dp), tile = card.tile)
                                            else Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                                Icon(painterResource(R.drawable.oh_disc_3), null, tint = muted)
                                            }
                                            Spacer(Modifier.width(10.dp))
                                        } else if (historyRow && listen != null && (listen.albumID != null || listen.tile != null)) {
                                            Cover(session, listen.albumID.orEmpty(), Modifier.size(44.dp),
                                                tile = if (listen.albumID == null) listen.tile else null)
                                            Spacer(Modifier.width(10.dp))
                                        }
                                        Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = (gap / 3).dp),
                                            verticalArrangement = Arrangement.Center) {
                                            Text(title, color = if (focused) ink else lettering, fontWeight = FontWeight.Bold,
                                                fontSize = if (small) 12.sp else 16.sp, maxLines = if (small) 2 else 1,
                                                overflow = TextOverflow.Ellipsis)
                                            if (!small) {
                                                Text(subtitle, color = if (focused) ink else muted, maxLines = 1,
                                                    fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
                                                card?.matchNote?.let {
                                                    Text(it, color = if (focused) ink else muted, maxLines = 1,
                                                        fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
                                                }
                                                listen?.playedAtMs?.let { ListenTime(it, focused) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (listen != null && listen.canShowActions && listenMenu != null && !small) {
                            if (columns == 1 && !display.grid) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    tile(Modifier.weight(1f))
                                    ListenOptions(listen, television, listenMenu)
                                }
                            } else {
                                tile(Modifier.fillMaxWidth())
                                Box(Modifier.align(Alignment.End)) { ListenOptions(listen, television, listenMenu) }
                            }
                        } else tile(Modifier.fillMaxWidth())
                        if (television && guide == null && card == null && listen == null && songMenu != null) {
                            pick?.pin?.directTrack?.let { songMenu(it) }
                        }
                        if (!small && preview != null) card?.sample?.let { preview(it, card.weekly) }
                    }
                }
            }
        }
    }
}

// A trailing-only action can be skipped when the remote moves down the first column.
@Composable
internal fun DiscoveryHeading(title: String, restore: Boolean, restored: () -> Unit, open: () -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    Button(onClick = open, modifier = Modifier.fillMaxWidth().focusRequester(requester)
        .onFocusChanged { focused = it.isFocused },
        colors = ButtonDefaults.buttonColors(if (focused) actionFill else panel, if (focused) actionInk else lime)) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(12.dp))
        Text(LocalLanguage.current.active[InterfaceLabel.HomeShowAll] + "  ›")
    }
    if (restore) LaunchedEffect(Unit) {
        withFrameNanos { }
        requester.requestFocus()
        restored()
    }
}

@Composable
internal fun SectionKey(title: String, expanded: Boolean, click: () -> Unit) {
    val action = if (expanded) InterfaceLabel.HomeShowLess else InterfaceLabel.HomeShowAll
    Key(title + " · " + LocalLanguage.current.active[action], true, click)
}
