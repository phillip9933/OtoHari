package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import app.otohari.core.Track

// The body owns pulls that start over an action. Do not feed leftover drag/fling
// back into the sheet when the list hits either end. The title and handle retain
// Material's native swipe-to-dismiss gesture.
private object MenuScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        Velocity(0f, available.y)
}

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
    collapse: (() -> Unit)?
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

            Row(
                Modifier.fillMaxWidth().selectableGroup()
                    .phonePanel(phoneRaised, RoundedCornerShape(14.dp)).padding(4.dp),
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
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .semantics { selected = active; role = Role.Tab }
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

            // Keep each tab at its start when switching from a long panel.
            val contentScroll = key(track.id, tab) { rememberScrollState() }
            Column(
                Modifier.fillMaxWidth().nestedScroll(MenuScrollBoundary)
                    .verticalScroll(contentScroll, overscrollEffect = null)
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Keep feedback mounted across tabs, but let it scroll off the screen.
                // Offline status and large text can otherwise consume the whole sheet.
                Column(Modifier.fillMaxWidth().phonePanel(phoneRaised, RoundedCornerShape(12.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)) { feedback() }
                when (tab) {
                    PlayerMenuTab.Song -> {
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            content = queueBar
                        )
                        MenuSectionCard(content = songActions)
                        if (collapse != null) MenuSectionCard {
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
        color = Color.Transparent,
        contentColor = lettering,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
            .phonePanel(phoneRaised, RoundedCornerShape(12.dp))
    ) {
        Column(
            Modifier.padding(horizontal = 3.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(painterResource(icon), null, Modifier.size(16.dp), tint = lime)
            Text(
                label,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun MenuSectionCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().phonePanel(phoneRaised, RoundedCornerShape(14.dp))
        .padding(4.dp), content = content)
}

@Composable
internal fun PlayerVisualizerRow(value: String? = null, click: () -> Unit) {
    MenuSectionCard {
        Box(Modifier.padding(horizontal = 7.dp)) {
            DirectoryLink(LocalLanguage.current.active[InterfaceLabel.PlaybackVisual],
                R.drawable.oh_chart_no_axes_combined, subtitle = value, click = click)
        }
    }
}

@Composable
internal fun MenuRowDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 10.dp), color = muted.copy(alpha = .16f))
}
