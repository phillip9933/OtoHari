package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import app.otohari.core.Track

private enum class PlayerMenuTab { Song, Mix, Audio }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhonePlayerMenu(
    track: Track,
    dismiss: () -> Unit,
    artwork: @Composable () -> Unit,
    feedback: @Composable () -> Unit,
    queueBar: @Composable RowScope.() -> Unit,
    songActions: @Composable ColumnScope.() -> Unit,
    mixActions: @Composable ColumnScope.() -> Unit,
    audioActions: @Composable ColumnScope.() -> Unit,
    edit: @Composable () -> Unit,
    collapse: () -> Unit
) {
    val language = LocalLanguage.current.active
    var tab by remember(track.id) { mutableStateOf(PlayerMenuTab.Song) }
    val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = panel,
        contentColor = lettering,
        dragHandle = {
            BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
        }
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Compact track header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))) { artwork() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        track.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (subtitle.isNotBlank()) Text(
                        subtitle,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, click = dismiss)
            }

            // Always-accessible favorite & rating strip
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, muted.copy(alpha = .18f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)) {
                    feedback()
                }
            }

            // Segmented 3-tab pill switcher
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, muted.copy(alpha = .2f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tabs = listOf(
                        PlayerMenuTab.Song to language[InterfaceLabel.MenuTabSong],
                        PlayerMenuTab.Mix to language[InterfaceLabel.MenuTabMix],
                        PlayerMenuTab.Audio to language[InterfaceLabel.MenuTabAudio]
                    )
                    for ((item, label) in tabs) {
                        val active = tab == item
                        Surface(
                            onClick = { tab = item },
                            color = if (active) actionFill else Color.Transparent,
                            contentColor = if (active) actionInk else muted,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                                .semantics { selected = active }
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                                Text(
                                    label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // Tab body
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (tab) {
                    PlayerMenuTab.Song -> {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            content = queueBar
                        )
                        MenuSectionCard(content = songActions)
                        MenuSectionCard {
                            edit()
                            MenuAction(false, R.drawable.oh_chevron_down, language[InterfaceLabel.ClosePlayer], click = collapse)
                        }
                    }
                    PlayerMenuTab.Mix -> {
                        mixActions()
                    }
                    PlayerMenuTab.Audio -> {
                        audioActions()
                    }
                }
            }
        }
    }
}

@Composable
internal fun RowScope.QueuePillButton(
    label: String,
    @DrawableRes icon: Int,
    click: () -> Unit
) {
    Surface(
        onClick = click,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = lettering,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, muted.copy(alpha = .2f)),
        modifier = Modifier.weight(1f).heightIn(min = 44.dp)
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(painterResource(icon), null, Modifier.size(16.dp), tint = lime)
            Text(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun MenuSectionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = lettering,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, muted.copy(alpha = .18f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            content = content
        )
    }
}

@Composable
internal fun MenuRowDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 10.dp), color = muted.copy(alpha = .16f))
}

@Composable
private fun ActionGroup(title: String, @DrawableRes icon: Int, actions: @Composable () -> Unit) {
    val language = LocalLanguage.current.active
    var open by remember { mutableStateOf(false) }
    HorizontalDivider(color = muted.copy(alpha = .32f))
    TextButton(
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { stateDescription = if (open) language[InterfaceLabel.SignalExpanded] else language[InterfaceLabel.SignalCollapsed] },
        colors = ButtonDefaults.textButtonColors(contentColor = lettering),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Icon(painterResource(icon), null, Modifier.size(19.dp))
        Text(title, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold)
        Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp).rotate(if (open) 180f else 0f))
    }
    if (open) actions()
}

/** Keep common song actions in reach inside a bottom sheet matching Now Playing's menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneTrackMenu(track: Track, close: () -> Unit, actions: @Composable () -> Unit, extra: @Composable () -> Unit) {
    val language = LocalLanguage.current.active
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = panel,
        contentColor = lettering,
        dragHandle = {
            BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
        }
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
            Text(track.title, Modifier.padding(horizontal = 10.dp, vertical = 10.dp), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                actions()
                ActionGroup(language[InterfaceLabel.More], R.drawable.oh_ellipsis_vertical, extra)
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.End) {
                TextButton(close) { Text(language[InterfaceLabel.Close]) }
            }
        }
    }
}
