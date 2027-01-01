package app.otohari.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.GuestDJMode
import app.otohari.core.Kind
import app.otohari.core.WearCommand

@Composable
fun WearLibraryScreen(
    uiState: WearWatchUiState,
    onCommand: (WearCommand) -> Unit,
    browse: () -> Unit,
    close: () -> Unit,
    select: (Int) -> Unit,
) {
    val isRound = LocalConfiguration.current.isScreenRound
    val horizontalInset = if (isRound) 16.dp else 10.dp
    val verticalInset = if (isRound) 24.dp else 12.dp
    if (uiState.library != WatchLibrary.Closed) {
        BackHandler { close() }
        WearCollections(uiState.library, browse, close, select,
            PaddingValues(horizontal = horizontalInset, vertical = verticalInset + 8.dp))
        return
    }
    val snapshot = uiState.snapshot
    val hasTrack = snapshot.trackId.isNotEmpty()
    val activeDj = GuestDJMode.restore(snapshot.guestDj)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(WearColors.Canvas),
        contentPadding = PaddingValues(
            start = horizontalInset,
            end = horizontalInset,
            top = verticalInset,
            bottom = verticalInset + 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(
                text = "Quick Mix",
                color = WearColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .padding(bottom = 2.dp),
            )
        }

        // Connection / Sync card
        item {
            val statusLabel = when (uiState.connection) {
                WearConnectionState.Connected -> "Phone Connected"
                WearConnectionState.Syncing -> "Syncing with Phone…"
                WearConnectionState.Disconnected -> "Waiting for Phone"
            }
            val dotColor = when (uiState.connection) {
                WearConnectionState.Connected -> WearColors.Accent
                WearConnectionState.Syncing -> WearColors.Muted
                WearConnectionState.Disconnected -> WearColors.Line
            }
            Surface(
                onClick = { onCommand(WearCommand.RequestSync) },
                shape = RoundedCornerShape(18.dp),
                color = WearColors.Surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, WearColors.Line.copy(alpha = 0.6f), RoundedCornerShape(18.dp)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(dotColor, CircleShape),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusLabel,
                            color = WearColors.Text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Tap to sync playback",
                            color = WearColors.Muted,
                            fontSize = 9.sp,
                        )
                    }
                    WearGlyph(
                        kind = WearIconKind.Sync,
                        tint = WearColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        item {
            WearMixActionCard(
                title = "Library",
                subtitle = "Pins and recent albums",
                active = true,
                enabled = uiState.connection == WearConnectionState.Connected,
                onClick = browse,
            )
        }

        // Track Radio & Offline Local DJ shortcuts
        item {
            WearMixActionCard(
                title = "Track Radio",
                subtitle = if (hasTrack) "Station from current track" else "Start a song first",
                active = false,
                enabled = hasTrack,
                onClick = { onCommand(WearCommand.StartRadio) },
            )
        }

        item {
            val offlineActive = activeDj == GuestDJMode.OfflineLocal
            WearMixActionCard(
                title = GuestDJMode.OfflineLocal.label,
                subtitle = GuestDJMode.OfflineLocal.description,
                active = offlineActive,
                enabled = true,
                onClick = {
                    val next = if (offlineActive) GuestDJMode.Off else GuestDJMode.OfflineLocal
                    onCommand(WearCommand.SetGuestDj(next.key))
                },
            )
        }

        item {
            Text(
                text = "Queue Mix",
                color = WearColors.Muted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp, top = 4.dp),
            )
        }

        val djChoices = GuestDJMode.entries.filter { it != GuestDJMode.OfflineLocal && !it.serverOnly }
        items(djChoices, key = { it.key }) { mode ->
            val selected = activeDj == mode
            WearMixActionCard(
                title = mode.label,
                subtitle = mode.description,
                active = selected,
                enabled = true,
                onClick = { onCommand(WearCommand.SetGuestDj(mode.key)) },
            )
        }
    }
}

@Composable
private fun WearCollections(
    library: WatchLibrary,
    refresh: () -> Unit,
    close: () -> Unit,
    select: (Int) -> Unit,
    padding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(WearColors.Canvas),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text("Library", color = WearColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally))
        }
        val rows = (library as? WatchLibrary.Loaded)?.page?.rows.orEmpty()
        if (rows.isEmpty()) item {
            val status = when (library) {
                WatchLibrary.Loading -> "Reading phone library…"
                WatchLibrary.Starting, WatchLibrary.Started -> "Starting playback…"
                is WatchLibrary.Error -> library.message
                else -> "Pin albums or playlists on your phone to see them here."
            }
            Text(status, color = WearColors.Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 6.dp))
        }
        items(rows.size) { index ->
            val item = rows[index]
            val type = when (item.kind) {
                Kind.Smart -> "Smart playlist"
                Kind.Playlist -> "Playlist"
                else -> "Album"
            }
            WearMixActionCard(item.title, "Play · $type", active = false, enabled = true) { select(index) }
        }
        if (library is WatchLibrary.Error || library is WatchLibrary.Loaded) item {
            WearMixActionCard("Refresh", "Read from phone", active = true, enabled = true, onClick = refresh)
        }
        item { WearMixActionCard("Back", "Quick Mix", active = false, enabled = true, onClick = close) }
    }
}

@Composable
private fun WearMixActionCard(
    title: String,
    subtitle: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (active) WearColors.Raised else WearColors.Surface
    val border = if (active) WearColors.Accent else WearColors.Line.copy(alpha = 0.45f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = bg,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, border, RoundedCornerShape(18.dp)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = title,
                color = when {
                    !enabled -> WearColors.Line
                    active -> WearColors.Accent
                    else -> WearColors.Text
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = if (enabled) WearColors.Muted else WearColors.Line,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
