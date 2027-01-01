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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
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
internal fun PhoneHeader(offline: Boolean, title: String? = null, showBrand: Boolean = true,
                         showSettings: Boolean = true, settings: () -> Unit) {
    if (!showBrand && !showSettings && title == null && !offline) return
    val language = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showBrand) Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(40.dp, 26.dp), tint = lime)
        // A non-filling weighted title stranded unused width after the menu button.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Box(Modifier.weight(1f, fill = false)) { PageTitle(false, title) }
            if (offline) Text(language[InterfaceLabel.Offline],
                Modifier.background(lime.copy(alpha = .12f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                color = lime, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showSettings) PhoneIcon(language[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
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
    if (television) Heading(title)
    else if (LocalNeedleStyle.current) DisplayTitle(title, 30.sp, maxLines = 2)
    else Text(title, Modifier.semantics { heading() },
        color = headingInk, fontWeight = FontWeight.Bold,
        fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-0.6).sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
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
    Surface(onClick = click, color = Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f).semantics { heading() }, color = lettering,
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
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
internal fun InterfaceAppearance.visiblePhoneTabs(downloads: Boolean, requestsAllowed: Boolean = serverRequestsAllowed): List<PhoneTab> =
    phoneTabs(downloads).filter { requestsAllowed || it != PhoneTab.Requests }

@Composable
internal fun Modifier.dockedBarPanel(fill: Color, style: InterfaceAppearance = LocalInterface.current,
                                    bottom: Boolean = false): Modifier {
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f)
    val edges = LocalDockEdges.current
    val base = extendDock(edges, bottom).clipToBounds()
    val surfaced = when (style.surface) {
        PanelSurface.Solid -> base.background(fill)
        PanelSurface.Glass -> base.background(fill.copy(alpha = .82f))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = .08f), Color.Transparent)))
        PanelSurface.Blur -> base.dockBlur(style.blur)
            .background(fill.copy(alpha = .77f + style.blur * .005f))
            .background(Brush.verticalGradient(listOf(lime.copy(alpha = .045f), Color.Transparent)))
    }
    return surfaced.drawBehind {
        drawLine(hairline, Offset.Zero, Offset(size.width, 0f), strokeWidth = 0.5.dp.toPx().coerceAtLeast(1f))
    }.insetDockControls(edges, bottom)
}

internal fun activePhoneTab(tab: Destination?, tabs: List<PhoneTab>, inSettings: Boolean): PhoneTab? = when {
    inSettings -> PhoneTab.Settings
    tab == null -> PhoneTab.Requests
    else -> tabs.firstOrNull { it.route == tab } ?: when (tab) {
        Destination.Artists, Destination.Tracks, Destination.Playlists, Destination.Genres, Destination.Albums,
        Destination.Favorites, Destination.Added, Destination.Downloads -> PhoneTab.Library
        else -> null
    }
}

@Composable
internal fun PhoneNavigation(tab: Destination?, offline: Boolean, requests: () -> Unit, settings: () -> Unit = {},
                             downloads: Boolean = true, inSettings: Boolean = false, go: (Destination) -> Unit) {
    val language = LocalLanguage.current.active
    val style = LocalInterface.current
    val showRequests = serverRequestsAllowed
    val tabs = style.visiblePhoneTabs(downloads, showRequests)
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
    val active = activePhoneTab(tab, tabs, inSettings)
    val corners = LocalDeviceStyle.current?.corners ?: 12
    val floating = style.floating
    val bar = if (floating) Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)
        .phonePanel(phoneRaised, RoundedCornerShape((corners + 10).dp)).padding(5.dp)
    else Modifier.fillMaxWidth().dockedBarPanel(phoneRaised, style, bottom = true)
    val gap = if (floating) 2.dp else 0.dp
    BoxWithConstraints(bar.selectableGroup()) {
        // Reflow only when targets and their gaps cannot fit.
        // A narrow multi-window pane can require more than two rows.
        val minTarget = if (floating) 50.dp else 48.dp
        val columns = ((maxWidth + gap) / minTarget).toInt().coerceIn(1, tabs.size)
        val rows = (tabs.size + columns - 1) / columns
        val perRow = (tabs.size + rows - 1) / rows
        val cell = (maxWidth - gap * (perRow - 1)) / perRow
        val compact = cell < 68.dp
        val iconsOnly = cell.value / LocalDensity.current.fontScale < 44
        val tabShape = if (floating) RoundedCornerShape((corners + 5).dp) else RectangleShape
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (line in tabs.chunked(perRow)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (item in line) {
                        val selected = item == active
                        // Muted labels can lose contrast as bright covers pass behind the bar.
                        val color = if (selected) actionInk else if (style.surface == PanelSurface.Solid) muted else lettering
                        Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = minTarget)
                            .clip(tabShape)
                            .background(if (selected) actionFill else Color.Transparent)
                            .drawBehind {
                                if (selected) {
                                    val y = size.height - (if (floating) 4.dp else 2.5.dp).toPx()
                                    drawLine(color, Offset(center.x - 6.5.dp.toPx(), y),
                                        Offset(center.x + 6.5.dp.toPx(), y),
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
                            .padding(top = if (floating) 4.dp else 2.dp, bottom = if (floating) 8.dp else 3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(if (floating) 3.dp else 2.dp, Alignment.CenterVertically)) {
                            val label = language[item.label]
                            val glyph = if (iconsOnly) Modifier.size(if (floating) 26.dp else 24.dp).semantics { text = AnnotatedString(label) }
                                else Modifier.size(if (floating) 21.dp else 19.dp)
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
