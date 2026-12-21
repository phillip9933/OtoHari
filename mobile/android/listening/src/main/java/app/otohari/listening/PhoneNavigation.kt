package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.sp
import app.otohari.core.Destination
import app.otohari.core.DiscoverBlock
import app.otohari.core.LibraryBlock
import app.otohari.core.InterfaceLabel
import app.otohari.core.InterfaceAppearance
import app.otohari.core.PanelSurface

@Composable
internal fun PhoneHeader(offline: Boolean, queue: (() -> Unit)?, settings: () -> Unit) {
    val language = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(54.dp, 34.dp), tint = lime)
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (offline) Text(language[InterfaceLabel.Offline],
                Modifier.background(lime.copy(alpha = .12f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
                color = lime, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (queue != null) PhoneIcon(language[InterfaceLabel.PlayQueue], R.drawable.oh_list_music, queue)
        PhoneIcon(language[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
    }
}

@Composable
internal fun PhoneIcon(label: String, @DrawableRes icon: Int, click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(48.dp)) {
        Box(Modifier.size(44.dp).phonePanel(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), label, Modifier.size(23.dp), tint = lettering)
        }
    }
}

internal val phoneRaised @Composable get() = MaterialTheme.colorScheme.run {
    if (surfaceContainerHigh == surface) onSurfaceVariant.copy(alpha = .12f).compositeOver(surface)
    else surfaceContainerHigh
}

@Composable
internal fun PageTitle(television: Boolean, title: String) {
    if (television) Heading(title) else Text(title, color = headingInk, fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.headlineLarge, letterSpacing = (-1.1).sp)
}

// Keep the native TV key and its focus order. Phone action sheets use labeled, full-width rows.
@Composable
internal fun MenuAction(television: Boolean, @DrawableRes icon: Int, label: String,
                        active: Boolean = false, click: () -> Unit) {
    if (television) return Key(label, active, click)
    TextButton(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (active) lime else lettering),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Icon(painterResource(icon), null, Modifier.size(19.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun PageAction(television: Boolean, label: String, @DrawableRes icon: Int, click: () -> Unit) {
    if (television) Key(label, click = click) else PhoneIcon(label, icon, click)
}

private val LocalShortcutWidth = compositionLocalOf { Dp.Unspecified }

@Composable
internal fun ShortcutGrid(television: Boolean, content: @Composable () -> Unit) {
    if (television) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val gap = 8.dp
        val minimum = 138.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val count = ((maxWidth + gap) / (minimum + gap)).toInt().coerceIn(1, 4)
        val width = with(LocalDensity.current) {
            ((constraints.maxWidth - gap.roundToPx() * (count - 1)) / count).toDp()
        }
        CompositionLocalProvider(LocalShortcutWidth provides width) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                content()
            }
        }
    }
}

internal val DiscoverBlock.glyph get() = when (this) {
    DiscoverBlock.Week -> R.drawable.oh_calendar_days
    DiscoverBlock.Later -> R.drawable.oh_bookmark
    DiscoverBlock.Past -> R.drawable.oh_clock_arrow_left
    DiscoverBlock.ByEar -> R.drawable.oh_headphones
    DiscoverBlock.Taste -> R.drawable.oh_heart
    DiscoverBlock.Charts -> R.drawable.oh_chart_no_axes_combined
    DiscoverBlock.Year -> R.drawable.oh_calendar_plus
    DiscoverBlock.Requests -> R.drawable.oh_list_checks
    DiscoverBlock.Settings -> R.drawable.oh_sliders_horizontal
    DiscoverBlock.Playlist -> R.drawable.oh_list_music
    else -> R.drawable.oh_compass
}

@Composable
internal fun LibrarySection(television: Boolean, block: LibraryBlock, title: String, click: () -> Unit) {
    if (television) {
        Key(title + "  ›", click = click)
        return
    }
    DirectoryLink(title, block.icon, click = click)
}

internal val LibraryBlock.icon get() = when (this) {
        LibraryBlock.Albums -> R.drawable.oh_disc_3
        LibraryBlock.Artists -> R.drawable.oh_users_round
        LibraryBlock.Tracks -> R.drawable.oh_eighth_note
        LibraryBlock.Playlists -> R.drawable.oh_list_music
        LibraryBlock.Genres -> R.drawable.oh_tags
        LibraryBlock.Favorites -> R.drawable.oh_heart
        LibraryBlock.Added -> R.drawable.oh_calendar_plus
        LibraryBlock.Played -> R.drawable.oh_clock_arrow_left
}

@Composable
internal fun PhoneSection(label: String, expanded: Boolean? = null, click: () -> Unit) {
    Surface(onClick = click, color = androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = lettering, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Icon(painterResource(R.drawable.oh_chevron_right), LocalLanguage.current.active[if (expanded == true) InterfaceLabel.HomeShowLess else InterfaceLabel.HomeShowAll],
                Modifier.size(18.dp).rotate(when (expanded) { true -> -90f; false -> 90f; null -> 0f }), tint = muted)
        }
    }
}

@Composable
internal fun DirectoryLink(label: String, @DrawableRes icon: Int, category: Boolean = false,
                           subtitle: String? = null, value: String? = null, highlightValue: Boolean = false,
                           click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = click, color = androidx.compose.ui.graphics.Color.Transparent) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = if (category) 66.dp else 48.dp)
                .padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (category) {
                    Box(Modifier.size(42.dp).phonePanel(phoneRaised,
                        RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp)), contentAlignment = Alignment.Center) {
                        Icon(painterResource(icon), null, Modifier.size(23.dp), tint = lime)
                    }
                } else Icon(painterResource(icon), null, Modifier.size(20.dp), tint = lettering)
                Column(Modifier.weight(1f).padding(vertical = if (subtitle == null) 0.dp else 8.dp)) {
                    Text(label, style = MaterialTheme.typography.titleMedium,
                        fontSize = if (category) 17.sp else 16.sp, fontWeight = FontWeight.SemiBold, color = lettering)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                if (!value.isNullOrBlank()) {
                    Text(value, style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (highlightValue) lime else muted,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 132.dp))
                }
                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(if (category) 18.dp else 16.dp), tint = muted)
            }
            if (category) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .38f))
        }
    }
}

@Composable
internal fun LibraryShortcut(television: Boolean, label: String, @DrawableRes icon: Int, click: () -> Unit) {
    if (television) Key(label, click = click)
    else Surface(onClick = click, modifier = Modifier.width(LocalShortcutWidth.current), color = panel, shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 14).dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(icon), null, Modifier.size(19.dp), tint = lime)
            Text(label, color = lettering, style = MaterialTheme.typography.labelLarge, lineHeight = 18.sp)
        }
    }
}

internal enum class PhoneTab(val label: InterfaceLabel, @field:DrawableRes val icon: Int, val route: Destination?) {
    Home(InterfaceLabel.Home, R.drawable.oh_house, Destination.Home),
    Library(InterfaceLabel.Library, R.drawable.oh_library_big, Destination.Library),
    Search(InterfaceLabel.Search, R.drawable.oh_search, Destination.All),
    Discover(InterfaceLabel.Discover, R.drawable.oh_compass, Destination.Discover),
    Requests(InterfaceLabel.Requests, R.drawable.oh_list_checks, null),
    Downloads(InterfaceLabel.Downloads, R.drawable.oh_download, Destination.Downloads),
    Queue(InterfaceLabel.Queue, R.drawable.oh_list_music, Destination.Queue),
    Playlists(InterfaceLabel.NavPlaylists, R.drawable.oh_list_music, Destination.Playlists),
    Artists(InterfaceLabel.NavArtists, R.drawable.oh_users_round, Destination.Artists),
    Albums(InterfaceLabel.NavAlbums, R.drawable.oh_disc_3, Destination.Albums),
    Tracks(InterfaceLabel.NavTracks, R.drawable.oh_eighth_note, Destination.Tracks),
    Genres(InterfaceLabel.NavGenres, R.drawable.oh_tags, Destination.Genres),
    Settings(InterfaceLabel.Settings, R.drawable.oh_menu, null);

    val key get() = if (this == Downloads) "offline" else name.lowercase()

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun from(key: String) = byKey.getValue(key)
    }
}

internal val onlineTabs = listOf(PhoneTab.Home, PhoneTab.Library, PhoneTab.Search, PhoneTab.Discover, PhoneTab.Requests)
// Settings shortcuts are independent of the listener’s navigation bar.
internal val offlineTabs = listOf(PhoneTab.Home, PhoneTab.Library, PhoneTab.Search, PhoneTab.Downloads, PhoneTab.Queue)

private fun InterfaceAppearance.phoneTabs(downloads: Boolean) =
    tabs.map { PhoneTab.from(it) }.filter { downloads || it != PhoneTab.Downloads }

@Composable
internal fun PhoneNavigation(tab: Destination?, offline: Boolean, requests: () -> Unit, settings: () -> Unit = {},
                             downloads: Boolean = true, inSettings: Boolean = false, go: (Destination) -> Unit) {
    val language = LocalLanguage.current.active
    val style = LocalInterface.current
    val showRequests = serverRequestsAllowed
    val tabs = style.phoneTabs(downloads).filter { showRequests || it != PhoneTab.Requests }
    if (tabs.isEmpty()) return
    val offlineNotice = remember(offline) { mutableStateOf(false) }
    if (offlineNotice.value) AlertDialog(
        onDismissRequest = { offlineNotice.value = false },
        title = { Text(language[InterfaceLabel.Offline]) },
        text = { Text(language[InterfaceLabel.OnlineRequired]) },
        confirmButton = {
            TextButton(onClick = { offlineNotice.value = false }) { Text(language[InterfaceLabel.Close]) }
        }
    )
    val active = when {
        inSettings -> PhoneTab.Settings
        tab == null -> PhoneTab.Requests
        else -> tabs.firstOrNull { it.route == tab } ?: when (tab) {
            Destination.Artists, Destination.Tracks, Destination.Playlists, Destination.Genres, Destination.Albums,
            Destination.Favorites, Destination.Added, Destination.Downloads -> PhoneTab.Library
            else -> null
        }
    }
    val corners = LocalDeviceStyle.current?.corners ?: 12
    val base = Modifier.fillMaxWidth().padding(top = 4.dp)
    val bar = if (style.floating) base.padding(bottom = 6.dp)
        .phonePanel(phoneRaised, RoundedCornerShape((corners + 10).dp)).padding(5.dp)
    else base.phonePanel(phoneRaised, RoundedCornerShape(corners.dp)).padding(5.dp)
    BoxWithConstraints(bar.selectableGroup()) {
        // Reflow only when 48 dp targets and their two-dp gaps cannot fit.
        // A narrow multi-window pane can require more than two rows.
        val columns = ((maxWidth + 2.dp) / 50.dp).toInt().coerceIn(1, tabs.size)
        val rows = (tabs.size + columns - 1) / columns
        val perRow = (tabs.size + rows - 1) / rows
        val cell = (maxWidth - 2.dp * (perRow - 1)) / perRow
        val compact = cell < 68.dp
        val iconsOnly = cell.value / LocalDensity.current.fontScale < 44
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (line in tabs.chunked(perRow)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (item in line) {
                        val selected = item == active
                        // Muted labels can lose contrast as bright covers pass behind the bar.
                        val color = if (selected) actionInk else if (style.surface == PanelSurface.Solid) muted else lettering
                        Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 50.dp)
                            .clip(RoundedCornerShape(if (style.floating) (corners + 5).dp else (corners * .8f).dp))
                            .background(if (selected) actionFill else androidx.compose.ui.graphics.Color.Transparent)
                            .drawBehind {
                                if (selected) {
                                    val y = size.height - 4.dp.toPx()
                                    drawLine(color, androidx.compose.ui.geometry.Offset(center.x - 6.5.dp.toPx(), y),
                                        androidx.compose.ui.geometry.Offset(center.x + 6.5.dp.toPx(), y),
                                        2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                                }
                            }
                            .selectable(selected, role = Role.Tab) {
                                if (offline && (item == PhoneTab.Requests || item == PhoneTab.Discover)) {
                                    offlineNotice.value = true
                                } else when (item) {
                                    PhoneTab.Requests -> requests()
                                    PhoneTab.Settings -> settings()
                                    else -> go(checkNotNull(item.route))
                                }
                            }
                            .padding(top = 4.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                            val label = language[item.label]
                            val glyph = if (iconsOnly) Modifier.size(26.dp).semantics { text = AnnotatedString(label) }
                                else Modifier.size(21.dp)
                            Icon(painterResource(item.icon), null, glyph, tint = color)
                            if (!iconsOnly) Text(label, color = color, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                                fontSize = if (compact) 10.sp else 11.sp, lineHeight = 13.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
