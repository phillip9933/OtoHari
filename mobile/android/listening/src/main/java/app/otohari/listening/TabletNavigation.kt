package app.otohari.listening

import android.content.Context
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import app.otohari.core.AdaptiveLayoutMetrics
import app.otohari.core.Destination
import app.otohari.core.DroppedNeedle
import app.otohari.core.InterfaceLabel
import app.otohari.core.PanelSurface
import app.otohari.core.Track
import app.otohari.core.TrackLink
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer

private const val RAIL_EXPANDED_PREF_KEY = "tablet.rail.expanded"

@Composable
internal fun rememberAdaptiveLayoutMetrics(
    television: Boolean,
    sidebarExpandedPreference: Boolean? = null,
): AdaptiveLayoutMetrics {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val widthDp = with(density) { size.width.toDp().value }
    val heightDp = with(density) { size.height.toDp().value }
    return remember(widthDp, heightDp, television, sidebarExpandedPreference) {
        AdaptiveLayoutMetrics(widthDp, heightDp, television, sidebarExpandedPreference)
    }
}

/**
 * Collapsible left navigation rail/sidebar for tablet and wide viewports (`>= 760.dp`).
 * Displays the OH symbol at the top, visible user-configured destinations with
 * `actionFill`/`actionInk` pill highlights in the middle, and Settings + collapse/expand
 * toggle pinned at the bottom.
 */
@Composable
internal fun TabletNavigationRail(
    tab: Destination?,
    offline: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    requests: () -> Unit,
    settings: () -> Unit,
    downloads: Boolean = true,
    inSettings: Boolean = false,
    go: (Destination) -> Unit,
) {
    val language = LocalLanguage.current.active
    val style = LocalInterface.current
    val showRequests = serverRequestsAllowed
    val configuredTabs = style.visiblePhoneTabs(downloads, showRequests)
    val destinations = remember(configuredTabs) {
        configuredTabs.filterNot { it == PhoneTab.Settings }
    }
    val offlineNotice = remember(offline) { mutableStateOf(false) }
    if (offlineNotice.value) AlertDialog(
        onDismissRequest = { offlineNotice.value = false },
        title = { Text(language[InterfaceLabel.Offline]) },
        text = { Text(language[InterfaceLabel.OnlineRequired]) },
        confirmButton = {
            TextButton(onClick = { offlineNotice.value = false }) { Text(language[InterfaceLabel.Close]) }
        }
    )

    val active = activePhoneTab(tab, configuredTabs, inSettings)
    val railWidth by animateDpAsState(
        targetValue = if (expanded) AdaptiveLayoutMetrics.EXPANDED_RAIL_WIDTH_DP.dp
        else AdaptiveLayoutMetrics.COMPACT_RAIL_WIDTH_DP.dp,
        label = "tabletRailWidth"
    )
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f)
    val baseFill = phoneRaised
    val backgroundModifier = when (style.surface) {
        PanelSurface.Solid -> Modifier.background(baseFill)
        PanelSurface.Glass -> Modifier.background(baseFill.copy(alpha = .86f))
            .background(Brush.horizontalGradient(listOf(Color.White.copy(alpha = .06f), Color.Transparent)))
        PanelSurface.Blur -> Modifier.background(baseFill.copy(alpha = .84f))
            .background(Brush.verticalGradient(listOf(lime.copy(alpha = .04f), Color.Transparent)))
    }
    val pillShape = RoundedCornerShape(24.dp)

    Column(
        Modifier
            .width(railWidth)
            .fillMaxHeight()
            .then(backgroundModifier)
            .drawBehind {
                val stroke = 0.5.dp.toPx().coerceAtLeast(1f)
                val x = size.width - stroke / 2f
                drawLine(hairline, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
            }
            .padding(horizontal = if (expanded) 12.dp else 6.dp, vertical = 10.dp),
        horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally
    ) {
        if (expanded) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(38.dp, 24.dp), tint = lime)
                Text(
                    text = "OtoHari",
                    color = lettering,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(34.dp, 22.dp), tint = lime)
            }
        }

        Spacer(Modifier.height(6.dp))

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .selectableGroup()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            for (item in destinations) {
                val selected = item == active
                TabletRailItem(
                    item = item,
                    label = language[item.label],
                    selected = selected,
                    expanded = expanded,
                    solidSurface = style.surface == PanelSurface.Solid,
                    shape = pillShape,
                ) {
                    if (offline && (item == PhoneTab.Requests || item == PhoneTab.Discover)) {
                        offlineNotice.value = true
                    } else when (item) {
                        PhoneTab.Requests -> requests()
                        PhoneTab.Settings -> settings()
                        else -> go(checkNotNull(item.route))
                    }
                }
            }
        }

        HorizontalDivider(
            Modifier.padding(vertical = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f)
        )

        TabletRailItem(
            item = PhoneTab.Settings,
            label = language[PhoneTab.Settings.label],
            selected = active == PhoneTab.Settings,
            expanded = expanded,
            solidSurface = style.surface == PanelSurface.Solid,
            shape = pillShape,
            onClick = settings
        )

        Spacer(Modifier.height(4.dp))

        val toggleLabel = language[if (expanded) InterfaceLabel.AppCollapse else InterfaceLabel.AppExpand]
        val toggleIcon = if (expanded) R.drawable.oh_chevron_left else R.drawable.oh_chevron_right
        if (expanded) {
            Surface(
                onClick = onToggleExpand,
                shape = pillShape,
                color = Color.Transparent,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(painterResource(toggleIcon), null, Modifier.size(20.dp), tint = muted)
                    Text(
                        text = toggleLabel,
                        color = muted,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        } else {
            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(48.dp).semantics { contentDescription = toggleLabel }
            ) {
                Icon(painterResource(toggleIcon), toggleLabel, Modifier.size(20.dp), tint = muted)
            }
        }
    }
}

@Composable
private fun TabletRailItem(
    item: PhoneTab,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    solidSurface: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val iconColor = if (selected) actionInk else lettering
    val textColor = if (selected) actionInk else if (solidSurface) muted else lettering
    val container = if (selected) actionFill else Color.Transparent

    if (expanded) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(container)
                .selectable(selected, role = Role.Tab, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(painterResource(item.icon), null, Modifier.size(20.dp), tint = iconColor)
            Text(
                text = label,
                color = textColor,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(shape)
                .background(container)
                .selectable(selected, role = Role.Tab, onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
        ) {
            Icon(painterResource(item.icon), null, Modifier.size(20.dp), tint = iconColor)
            Text(
                text = label,
                color = textColor,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private enum class SplitPlayerTab { NowPlaying, Queue }

/**
 * Wide-landscape (`>= 1024.dp x 600.dp`) right-hand player panel with a leading hairline divider
 * and segmented `Now Playing` / `Queue` switcher.
 */
@Composable
internal fun TabletSplitPlayerPanel(
    account: DroppedNeedle.Session,
    library: LibraryPlayer,
    home: HomeModel,
    track: Track,
    queue: List<Track>,
    index: Int,
    foreground: Boolean,
    quickQueue: Boolean,
    onExpand: () -> Unit,
    onLyrics: () -> Unit,
    onActions: (Track) -> Unit,
    onRate: (Track) -> Unit,
    onFollow: (Track, TrackLink) -> Unit,
    onFeedbackChanged: () -> Unit,
    onSavePlaylist: (List<Track>) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val language = LocalLanguage.current.active
    var activeTab by rememberSaveable { mutableStateOf(SplitPlayerTab.NowPlaying) }
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f)

    Row(modifier.fillMaxHeight()) {
        Box(
            Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(hairline)
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(start = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(CircleShape)
                    .background(phoneRaised)
                    .padding(4.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (tab in SplitPlayerTab.entries) {
                    val selected = activeTab == tab
                    val label = language[
                        if (tab == SplitPlayerTab.NowPlaying) InterfaceLabel.NowPlaying else InterfaceLabel.Queue
                    ]
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(CircleShape)
                            .background(if (selected) actionFill else Color.Transparent)
                            .selectable(selected, role = Role.Tab) { activeTab = tab }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) actionInk else lettering,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            when (activeTab) {
                SplitPlayerTab.NowPlaying -> {
                    Deck(
                        account = account,
                        library = library,
                        track = track,
                        home = home,
                        expanded = false,
                        expand = onExpand,
                        lyrics = onLyrics,
                        actions = { onActions(track) },
                        rate = { onRate(track) },
                        follow = onFollow,
                        feedbackChanged = onFeedbackChanged,
                        touch = true,
                        visualActive = foreground && !quickQueue
                    )
                }
                SplitPlayerTab.Queue -> {
                    Queue(
                        library = library,
                        tracks = queue,
                        index = index,
                        television = false,
                        session = account,
                        expired = onSignOut,
                        savePlaylist = onSavePlaylist,
                        back = null,
                        jamLayout = home.layout,
                        more = onActions
                    )
                }
            }
        }
    }
}

/**
 * Adaptive browse shell that places [TabletNavigationRail] on the left for non-TV
 * tablet/wide viewports (`>= 760.dp`) while keeping phones and TV untouched.
 */
@Composable
internal fun ColumnScope.AdaptiveLibraryShell(
    adaptive: AdaptiveLayoutMetrics,
    tab: Destination?,
    offline: Boolean,
    downloads: Boolean,
    inSettings: Boolean = false,
    requests: () -> Unit,
    settings: () -> Unit,
    go: (Destination) -> Unit,
    content: @Composable ColumnScope.(effective: AdaptiveLayoutMetrics) -> Unit,
) {
    if (!adaptive.isTabletLayout) {
        Column(Modifier.weight(1f).fillMaxWidth(), content = { content(adaptive) })
        return
    }
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("install", Context.MODE_PRIVATE) }
    var railExpandedOverride by rememberSaveable {
        mutableStateOf(
            if (prefs.contains(RAIL_EXPANDED_PREF_KEY)) prefs.getBoolean(RAIL_EXPANDED_PREF_KEY, true) else null
        )
    }
    val effective = adaptive.withSidebarExpanded(railExpandedOverride)
    val railExpanded = effective.isSidebarExpanded
    Row(Modifier.weight(1f).fillMaxWidth()) {
        TabletNavigationRail(
            tab = tab,
            offline = offline,
            expanded = railExpanded,
            onToggleExpand = {
                val next = !railExpanded
                railExpandedOverride = next
                prefs.edit { putBoolean(RAIL_EXPANDED_PREF_KEY, next) }
            },
            requests = requests,
            settings = settings,
            downloads = downloads,
            inSettings = inSettings,
            go = go
        )
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp),
            content = { content(effective) }
        )
    }
}
