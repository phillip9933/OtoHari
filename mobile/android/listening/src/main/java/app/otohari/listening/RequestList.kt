package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import app.otohari.playback.LibraryPlayer
import java.text.DateFormat
import java.util.Date
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class Decision(val label: String, val effect: String, val send: suspend () -> Unit)

@Composable
internal fun ColumnScope.RequestList(account: DroppedNeedle.Session, player: app.otohari.playback.LibraryPlayer, television: Boolean, foreground: Boolean,
                                     expired: () -> Unit, close: () -> Unit) =
    RequestList(account, player, television, foreground, expired, null, close)

@Composable
internal fun ColumnScope.RequestList(account: DroppedNeedle.Session, player: app.otohari.playback.LibraryPlayer, television: Boolean,
                                     foreground: Boolean, expired: () -> Unit, launch: PlaylistLaunch?, close: () -> Unit) {
    var lane by remember { mutableStateOf(launch?.requestLane ?: RequestLane.Mine) }
    var page by remember { mutableIntStateOf(1) }
    var refresh by remember { mutableIntStateOf(0) }
    var entry by remember { mutableStateOf<RequestEntry?>(null) }
    var decision by remember { mutableStateOf<Decision?>(null) }
    var writing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var playlists by remember { mutableStateOf(false) }
    var wanted by remember { mutableStateOf(false) }
    var downloads by remember { mutableStateOf(false) }
    var historyPage by remember { mutableIntStateOf(1) }
    var filter by remember { mutableStateOf(RequestHistoryFilter()) }
    var expanded by remember { mutableStateOf(false) }
    if (RequestAlerts.preview && !television && launch != null) LaunchedEffect(launch.requestLane) {
        val destination = launch.requestLane ?: return@LaunchedEffect
        launch.dismiss()
        downloads = false
        playlists = false
        wanted = false
        lane = destination
        page = 1
        historyPage = 1
        filter = RequestHistoryFilter()
        refresh++
    }
    if (downloads) {
        ServerDownloadList(account, player, television, foreground, expired) { downloads = false; refresh++ }
        return
    }
    fun submit(send: suspend () -> Unit) {
        if (writing) return
        writing = true
        decision = null
        scope.launch {
            try {
                send()
                message = "Request updated."
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: RequestChanged) { message = "The request changed. Check the latest status before trying again." }
            catch (_: Exception) { message = "Couldn’t confirm the change. Check DroppedNeedle before trying again." }
            finally {
                entry = null
                refresh++
                writing = false
            }
        }
    }
    if (writing) {
        BackHandler {}
        Text("Updating request…")
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    decision?.let { action ->
        AlertDialog(onDismissRequest = { decision = null }, title = { Text(action.label) }, text = { Text(action.effect) },
            confirmButton = {
                if (television) Key(action.label) { submit(action.send) }
                else PrimaryButton(onClick = { submit(action.send) }) { Text(action.label) }
            },
            dismissButton = {
                if (television) Key("Back") { decision = null }
                else SecondaryButton(onClick = { decision = null }) { Text("Back") }
            })
    }
    if (playlists) {
        PlaylistApprovals(account, expired, message, { decision = it }) { playlists = false; refresh++; message = "" }
        return
    }
    if (wanted) {
        WantedScreen(account, player, television, foreground && decision == null, expired, message,
            { decision = it }, { wanted = false; message = ""; refresh++ })
        return
    }
    key(lane, page, refresh) {
        val scroll = rememberLazyListState()
        var result by remember { mutableStateOf<RequestActivity?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                val response = account.requestActivity(lane, page)
                ensureActive()
                result = response
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (_: Exception) { failed = true }
        }
        val inlineHistory = !television && lane == RequestLane.Mine
        var history by remember(historyPage, filter) { mutableStateOf<RequestActivity?>(null) }
        var historyFailed by remember(historyPage, filter) { mutableStateOf(false) }
        if (inlineHistory) LaunchedEffect(historyPage, filter) {
            try {
                val response = account.requestActivity(RequestLane.History, historyPage, filter)
                ensureActive()
                history = response
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (_: Exception) { ensureActive(); historyFailed = true }
        }
        fun confirm(row: RequestEntry, action: RequestAction) {
            val handle = row.request ?: return
            decision = Decision(action.label, row.title + "\n" + row.detail + "\n\n" + action.effect) {
                account.changeRequest(handle, action)
            }
        }
        val reviewing = entry
        if (reviewing != null) {
            ReviewMatches(account, reviewing.title, { account.releaseReview(requireNotNull(reviewing.request)) },
                television, expired, { entry = null }, { decision = it }, ::submit)
        } else {
            BackHandler(onBack = close)
            val activity = result
            val lanes = RequestLane.entries.filter { it == RequestLane.Mine || it == RequestLane.History || activity?.admin == true || it == lane }
            fun select(section: RequestLane) {
                lane = section
                page = 1
                message = ""
            }
            fun showDownloads() { downloads = true; message = "" }
            fun reload() { refresh++; message = "" }
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EntryKey("Back", television, click = close)
                    Text("Requests", Modifier.weight(1f), color = lime)
                    Key("Refresh", click = ::reload)
                }
                LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Key("DN downloads", click = ::showDownloads) }
                    item { Key("Wanted") { wanted = true; message = "" } }
                    items(lanes) { section -> Key(section.label, lane == section) { select(section) } }
                }
                if (lane == RequestLane.Approvals) Key("Playlist and library approvals") { playlists = true; message = "" }
            } else PhoneRequestHeader(false, close, ::showDownloads)
            if (television && message.isNotEmpty()) Text(message, color = muted)
            if (failed && television) {
                val language = LocalLanguage.current.active
                Text(language[InterfaceLabel.RequestLoadFailed], color = muted)
                if (page > 1) Key(language[InterfaceLabel.FirstRequestPage]) { page = 1 }
            } else if (!failed && activity == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!television || activity != null) {
                val empty = if (lane == RequestLane.Approvals) "No individual approvals." else "No requests here."
                if (television && activity?.items?.isEmpty() == true) Text(empty, color = muted)
                BrowseViewport(!television, activity == null && !failed && refresh > 0, ::reload) {
                    val showAlerts = RequestAlerts.preview && inlineHistory && player.downloads != null
                    val showMessage = !television && message.isNotEmpty()
                    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(
                        top = if (television) 14.dp else 0.dp,
                        bottom = 14.dp + LocalDockInset.current)) {
                        if (!television) {
                            if (showMessage) item { Text(message, color = muted) }
                            if (showAlerts) item { RequestAlertSwitch(account) }
                            if (lane != RequestLane.History) item {
                                RequestLink("Wanted watches", R.drawable.oh_eye) { wanted = true; message = "" }
                            }
                            if (lane == RequestLane.Approvals) item {
                                RequestLink("Playlist and library approvals", R.drawable.oh_list_music) { playlists = true; message = "" }
                            }
                            item {
                                Row(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (lane == RequestLane.Mine) "Active" else lane.label,
                                        Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold, color = lime)
                                    if (activity?.pages == 1) Text(activity.items.size.toString(), Modifier.padding(end = 6.dp),
                                        style = MaterialTheme.typography.labelLarge, color = muted)
                                    if (!inlineHistory || activity?.admin == true) Box {
                                        var options by remember { mutableStateOf(false) }
                                        IconButton(onClick = { options = true }) {
                                            Icon(painterResource(R.drawable.oh_sliders_horizontal), "Request views", tint = muted)
                                        }
                                        ListeningMenu(options, onDismissRequest = { options = false }) {
                                            for (section in lanes) DropdownMenuItem(text = { Text(section.label) }, onClick = {
                                                options = false
                                                select(section)
                                            })
                                        }
                                    }
                                }
                            }
                            if (failed) item {
                                val language = LocalLanguage.current.active
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(language[InterfaceLabel.RequestLoadFailed], color = muted)
                                    SecondaryButton(onClick = ::reload) { Text(language[InterfaceLabel.Retry]) }
                                    if (page > 1) TextButton(onClick = { page = 1 }) {
                                        Text(language[InterfaceLabel.FirstRequestPage])
                                    }
                                }
                            } else if (activity?.items?.isEmpty() == true) item { Text(empty, color = muted) }
                        }
                        items(activity?.items.orEmpty()) { row ->
                            val handle = row.request
                            val passive = handle == null || (!handle.canReview && handle.actions.isEmpty())
                            if (!television) PhoneRequestRow(account, player, expired, row, lane == RequestLane.History,
                                { entry = row }) { confirm(row, it) }
                            else RequestRow(passive) {
                                Text(row.title, style = MaterialTheme.typography.titleMedium)
                                if (row.detail.isNotEmpty()) Text(row.detail, color = muted)
                                if (row.requester.isNotBlank()) Text("Requested by " + row.requester, color = muted)
                                RequestStatusChip(row, television = true)
                                row.progress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth()) }
                                if (handle != null && !passive) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (handle.canReview) Key("Review") { entry = row }
                                    handle.actions.forEach { action -> Key(action.label) { confirm(row, action) } }
                                }
                            }
                            HorizontalDivider()
                        }
                        if (inlineHistory) {
                            val past = history
                            item(key = "history") {
                                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("History", Modifier.weight(1f).semantics { heading() }, color = lime,
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    (past?.total ?: past?.items?.size?.takeIf { past.pages == 1 })?.let {
                                        Text(it.toString(), Modifier.padding(end = 6.dp), style = MaterialTheme.typography.labelLarge, color = muted)
                                    }
                                }
                                RequestFilters(filter, past?.admin == true || activity?.admin == true, account.libraryAccess?.admin == true, expanded,
                                    { expanded = !expanded }) { filter = it; historyPage = 1 }
                                when {
                                    historyFailed -> {
                                        Text("Couldn’t load request history.", color = muted)
                                        if (historyPage > 1) Key("First page") { historyPage = 1 }
                                        else TextButton(onClick = ::reload) { Text("Retry history") }
                                    }
                                    past == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                    past.items.isEmpty() -> Text(if (filter.status == RequestHistoryStatus.Any)
                                        "No request history yet." else "No requests match this status.", Modifier.padding(vertical = 12.dp), color = muted)
                                }
                            }
                            items(past?.items.orEmpty()) { row ->
                                PhoneRequestRow(account, player, expired, row, true, { entry = row }) { confirm(row, it) }
                                HorizontalDivider()
                            }
                            if (past != null && past.pages > 1) item {
                                fun go(number: Int) {
                                    historyPage = number
                                    // Wanted, Active and its rows precede History, plus optional notices.
                                    val header = 2 + (activity?.items?.size ?: 0) + listOf(showAlerts, showMessage).count { it }
                                    scope.launch { scroll.scrollToItem(header) }
                                }
                                RequestPages(past.page, "${past.page} / ${past.pages}", past.page < past.pages, ::go)
                            }
                        } else if (!television) {
                            if (activity != null && activity.pages > 1) item {
                                RequestPages(page, "$page / ${activity.pages}", page < activity.pages) {
                                    page = it
                                    message = ""
                                }
                            }
                            if (lane == RequestLane.History) item {
                                RequestLink("Wanted watches", R.drawable.oh_eye) { wanted = true; message = "" }
                            }
                            item { RequestLink("My active", R.drawable.oh_list_checks) { select(RequestLane.Mine) } }
                        }
                    }
                }
                if (television && activity != null && activity.pages > 1) Row(
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (page > 1) Key("Previous") { page--; message = "" }
                    Text("$page / " + activity.pages)
                    if (page < activity.pages) Key("Next") { page++; message = "" }
                }
            }
        }
    }
}

/** On a phone the pager scrolls with its rows. A fixed footer can consume the
 * entire space between the header and the player in a short window. */
@Composable
internal fun RequestPages(page: Int, label: String, more: Boolean, go: (Int) -> Unit) {
    val language = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            TextButton({ go(page - 1) }, enabled = page > 1) { Text(language[InterfaceLabel.Previous]) }
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = muted)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            TextButton({ go(page + 1) }, enabled = more) { Text(language[InterfaceLabel.Next]) }
        }
    }
}

@Composable
internal fun PhoneRequestHeader(downloads: Boolean, back: () -> Unit, switchTab: () -> Unit) {
    val language = LocalLanguage.current.active
    val title = language[InterfaceLabel.Requests]
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxHeight - LocalDockInset.current < 300.dp
        val showTitle = maxWidth >= 500.dp
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().then(if (compact) Modifier.semantics { paneTitle = title }
                else Modifier.padding(top = 8.dp, bottom = 16.dp)), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) {
                    Icon(painterResource(R.drawable.oh_arrow_left), language[InterfaceLabel.Back], tint = lettering)
                }
                if (!compact) Box(Modifier.weight(1f)) { PageTitle(false, title) }
                else {
                    if (showTitle) Text(title, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = lime)
                    Box(Modifier.weight(2f)) { RequestTabs(downloads, switchTab) }
                }
            }
            if (!compact) RequestTabs(downloads, switchTab)
        }
    }
}

@Composable
private fun RequestTabs(downloads: Boolean, switchTab: () -> Unit) {
    val language = LocalLanguage.current.active
    val corners = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp)
    val labels = listOf(language[InterfaceLabel.RequestActivityTab], language[InterfaceLabel.Downloads])
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().background(panel, corners).padding(3.dp)) {
        // Keep equal tabs when possible. Reserve both bold widths so switching
        // tabs never shifts the labels or splits words like Téléchargements.
        val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
        val gutter = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
        val widths = labels.map { measurer.measure(it, style, maxLines = 1).size.width + gutter }
        val equal = widths.max() * 2 <= constraints.maxWidth
        val textStyle = if (widths.sum() <= constraints.maxWidth) style else MaterialTheme.typography.labelMedium
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            labels.forEachIndexed { index, label ->
                val active = (index == 1) == downloads
                Box(Modifier.weight(if (equal) 1f else widths[index].toFloat()).fillMaxHeight().heightIn(min = 44.dp)
                    .clip(corners).background(if (active) actionFill else Color.Transparent)
                    .selectable(active, role = Role.Tab) { if (!active) switchTab() },
                    contentAlignment = Alignment.Center) {
                    Text(label, Modifier.fillMaxWidth(), color = if (active) actionInk else lettering, style = textStyle,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun RequestLink(title: String, icon: Int, disclosure: Boolean? = null, open: () -> Unit) {
    val corners = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp)
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().padding(top = if (disclosure == null) 14.dp else 0.dp), shape = corners, color = panel) {
        Row(Modifier.heightIn(min = 50.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(icon), null, Modifier.size(19.dp), tint = lettering)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = lettering)
            Icon(painterResource(if (disclosure == null) R.drawable.oh_chevron_right else R.drawable.oh_chevron_down),
                null, Modifier.size(18.dp).rotate(if (disclosure == true) 180f else 0f), tint = muted)
        }
    }
}

@Composable
private fun RequestFilters(filter: RequestHistoryFilter, admin: Boolean, owners: Boolean, expanded: Boolean, toggle: () -> Unit,
                           change: (RequestHistoryFilter) -> Unit) {
    RequestLink("Filter and sort history", R.drawable.oh_filter, expanded, toggle)
    if (expanded) {
        RequestChoice("History status", filter.status.label,
            RequestHistoryStatus.entries.filter { admin || it != RequestHistoryStatus.Reimportable }, { it.label }) {
            change(filter.copy(status = it))
        }
        if (admin && owners) RequestChoice("Requested by", filter.owner.label, HistoryOwner.entries, { it.label }) {
            change(filter.copy(owner = it))
        }
        RequestChoice("History order", filter.order.label, RequestHistoryOrder.entries, { it.label }) {
            change(filter.copy(order = it))
        }
    } else if (filter != RequestHistoryFilter()) {
        Text(listOfNotNull(filter.owner.takeIf { it != HistoryOwner.All }?.label, filter.status.takeIf { it != RequestHistoryStatus.Any }?.label,
            filter.order.takeIf { it != RequestHistoryOrder.Newest }?.label).joinToString(" · "),
            Modifier.padding(vertical = 6.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun <T> RequestChoice(title: String, selected: String, choices: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = muted)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text(selected)
                Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp))
            }
            ListeningMenu(expanded, onDismissRequest = { expanded = false }) {
                for (choice in choices) DropdownMenuItem(text = { Text(label(choice)) }, onClick = {
                    expanded = false
                    choose(choice)
                })
            }
        }
    }
}

@Composable
private fun RequestStatusChip(row: RequestEntry, television: Boolean) {
    val tone = row.state.tone
    val pair = statusColors(tone)
    val tint = when (tone) {
        StatusTone.Success -> lime
        StatusTone.Warning -> Color(0xFFF39B32)
        StatusTone.Error -> warning
        StatusTone.Info -> Color(0xFF398CE8)
        null -> muted
    }
    val icon = when (row.state) {
        RequestStatus.Completed, RequestStatus.Fulfilled, RequestStatus.Imported -> R.drawable.oh_check
        RequestStatus.Failed, RequestStatus.Rejected, RequestStatus.AwaitingReview, RequestStatus.AwaitingApproval,
        RequestStatus.Incomplete, RequestStatus.Partial, RequestStatus.HeldForReview, RequestStatus.NoDownloadSource,
        RequestStatus.RequestQuotaFull, RequestStatus.StorageFull, RequestStatus.SettingsUnreadable -> R.drawable.oh_info
        RequestStatus.Processing, RequestStatus.Downloading, RequestStatus.Importing -> R.drawable.oh_download
        RequestStatus.Watching -> R.drawable.oh_eye
        RequestStatus.Searching -> R.drawable.oh_search
        RequestStatus.Retrying -> R.drawable.oh_refresh_cw
        RequestStatus.Cancelled, RequestStatus.Cancelling, RequestStatus.Stopped -> R.drawable.oh_minus
        RequestStatus.Pending, RequestStatus.Queued, RequestStatus.Scheduled, RequestStatus.WaitingToStart, RequestStatus.Unknown -> R.drawable.oh_timer
    }
    val glyph = pair?.second ?: tint
    val size = if (television) 22.dp else 14.dp
    // Reuse the bundled outline shapes for circle-check and circle-alert.
    val mark = when (icon) {
        R.drawable.oh_check -> Modifier.border(if (television) 2.dp else 1.dp, glyph, CircleShape).padding(if (television) 4.dp else 2.dp)
        R.drawable.oh_info -> Modifier.rotate(180f)
        else -> Modifier
    }
    Row(Modifier.background(pair?.first ?: tint.copy(alpha = .14f), RoundedCornerShape(if (television) 20.dp else 12.dp))
        .padding(horizontal = if (television) 14.dp else 7.dp, vertical = if (television) 6.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (television) 8.dp else 4.dp)) {
        Icon(painterResource(icon), null, Modifier.size(size).then(mark), tint = glyph)
        Text(row.status + (row.progress?.let { " · $it%" } ?: ""), color = pair?.second ?: lettering,
            style = if (television) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PhoneRequestRow(account: DroppedNeedle.Session, player: LibraryPlayer, expired: () -> Unit,
                            row: RequestEntry, historical: Boolean, review: () -> Unit, act: (RequestAction) -> Unit) {
    val handle = row.request
    val actions = handle?.actions.orEmpty()
    val media = row.media
    val imported = row.state == RequestStatus.Imported
    val sample = remember(media, imported) { if (imported) null else media?.sample() }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 4.dp).size(56.dp).clip(RoundedCornerShape(12.dp))) {
            val group = media?.group
            if (group != null) Cover(account, "", Modifier.fillMaxSize(), tile = "group:" + group)
            else Box(Modifier.fillMaxSize().background(panel), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(24.dp), tint = muted)
            }
            if (sample != null && !account.offlineOnly && player.downloads?.online != false && player.listeningAlong.collectAsState().value == null) {
                var showing by remember(sample) { mutableStateOf(false) }
                // The entire cover previews the track, even though the badge is small.
                Box(Modifier.fillMaxSize().clickable(role = Role.Button) {
                    if (!account.offlineOnly && player.downloads?.online != false && player.listeningAlong.value == null) {
                        showing = player.preview.open(sample)
                    }
                }.padding(5.dp), contentAlignment = Alignment.BottomEnd) {
                    Icon(painterResource(R.drawable.oh_headphones), LocalLanguage.current.active[InterfaceLabel.PreviewMusic] + " " + sample.title,
                        Modifier.size(30.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(50)).padding(6.dp),
                        tint = lime)
                }
                if (showing) SampleDialog(sample, player, false, expired) { showing = false }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
            val kind = when (media?.kind) {
                CatalogKind.Album -> "Album"
                CatalogKind.Track -> "Track"
                null -> ""
            }
            val detail = listOf(row.detail, kind).filter(String::isNotEmpty).joinToString(" · ")
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = muted)
            if (row.requester.isNotBlank()) Text("Requested by " + row.requester, style = MaterialTheme.typography.bodyMedium, color = muted)
            RequestStatusChip(row, television = false)
            row.progress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth()) }
            if (handle?.canReview == true) TextButton(onClick = review) {
                Icon(painterResource(R.drawable.oh_eye), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Review")
            }
            if (historical && media != null) media.timestamp?.let {
                val label = if (media.completed) "Finished " else "Requested "
                Text(label + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it * 1000)),
                    style = MaterialTheme.typography.bodyMedium, color = muted)
            }
        }
        if (actions.isNotEmpty()) {
            var expanded by remember(row) { mutableStateOf(false) }
            Box {
                IconButton(onClick = { expanded = true }) {
                    Icon(painterResource(R.drawable.oh_ellipsis_vertical), "Actions for " + row.title, tint = muted)
                }
                ListeningMenu(expanded, onDismissRequest = { expanded = false }) {
                    for (action in actions) DropdownMenuItem(text = { Text(action.label) }, leadingIcon = {
                        val icon = when (action) {
                            RequestAction.Approve -> R.drawable.oh_check
                            RequestAction.SearchNow -> R.drawable.oh_search
                            RequestAction.Retry -> R.drawable.oh_refresh_cw
                            else -> R.drawable.oh_x
                        }
                        Icon(painterResource(icon), null, Modifier.size(18.dp))
                    }, onClick = { expanded = false; act(action) })
                }
            }
        }
    }
}

@Composable
internal fun RequestRow(focusable: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().onFocusChanged { focused = it.hasFocus }.focusable(focusable)
        .background(if (focused) panel else Color.Transparent)
        .padding(horizontal = 8.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
internal fun ColumnScope.ReviewMatches(account: DroppedNeedle.Session, title: String,
                                      load: suspend () -> ReleaseReview, television: Boolean,
                                      expired: () -> Unit, close: () -> Unit, confirm: (Decision) -> Unit,
                                      submit: (suspend () -> Unit) -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var response by remember(refresh) { mutableStateOf<ReleaseReview?>(null) }
    var failed by remember(refresh) { mutableStateOf(false) }
    var selected by remember(refresh) { mutableStateOf<ReleaseMatch?>(null) }
    val scroll = rememberLazyListState()
    fun back() { if (selected != null) selected = null else close() }
    BackHandler { back() }
    LaunchedEffect(refresh) {
        try {
            val job = load()
            ensureActive()
            response = job
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { failed = true }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Back", click = ::back)
            Text(title, Modifier.weight(1f), maxLines = 2, color = lime)
            if (selected == null) Key("Refresh") { refresh++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = lettering, maxLines = 2)
            if (selected == null) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { refresh++ }
        }
    }
    if (failed) { Text("Couldn’t load matches. Refresh requests to check the current status.", color = muted); return }
    val job = response
    if (job == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val pick = selected
    if (pick != null) {
        LazyColumn(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(top = if (television) 0.dp else 6.dp, bottom = LocalDockInset.current)) {
            item {
                if (television) {
                    RequestRow(television) { MatchInfo(pick) }
                    if (pick.canPick) Key(if (pick.warnings.isEmpty()) "Start download" else "Download anyway") {
                        submit { account.selectRelease(job, pick, pick.warnings.isNotEmpty()) }
                    } else Text("Check this match in DroppedNeedle before downloading.")
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MatchInfo(pick)
                            if (pick.canPick) {
                                PrimaryButton(onClick = { submit { account.selectRelease(job, pick, pick.warnings.isNotEmpty()) } },
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(if (pick.warnings.isEmpty()) "Start download" else "Download anyway")
                                }
                            } else {
                                Text("Check this match in DroppedNeedle before downloading.", style = MaterialTheme.typography.bodyMedium, color = muted)
                            }
                        }
                    }
                }
            }
            if (!television && pick.files.isNotEmpty()) item {
                Text("Files (${pick.files.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = lime)
            }
            items(pick.files) { file ->
                if (television) RequestRow(television) { Text(file) }
                else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Text(file, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = lettering)
                }
            }
        }
    } else {
        LazyColumn(Modifier.weight(1f), state = scroll,
            verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(top = if (television) 0.dp else 6.dp, bottom = LocalDockInset.current)) {
            if (job.reason.isNotEmpty()) item { Text(job.reason, color = muted) }
            if (job.matches.isEmpty()) item {
                Text(when (job.status) {
                    "searching" -> "Search in progress."
                    "completed" -> "No matches found."
                    "matched" -> "A download already started."
                    "failed" -> "The search failed."
                    else -> "Search closed."
                }, color = muted)
            }
            items(job.matches) { match ->
                if (television) {
                    RequestRow(false) {
                        MatchInfo(match)
                        Key("View match") { selected = match }
                    }
                    HorizontalDivider()
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MatchInfo(match)
                            SecondaryButton(onClick = { selected = match }) { Text("View match") }
                        }
                    }
                }
            }
            items(job.choices) { action ->
                val choose = { confirm(Decision(action.label, title + "\n\n" + action.effect) { account.endSearch(job, action) }) }
                if (television) Key(action.label, click = choose)
                else SecondaryButton(onClick = choose, modifier = Modifier.fillMaxWidth()) { Text(action.label) }
            }
        }
    }
}

@Composable
private fun MatchInfo(match: ReleaseMatch) {
    Text(match.label, color = lime)
    Text(match.title, style = MaterialTheme.typography.titleMedium)
    for (text in listOf(match.source, match.summary, match.note)) if (text.isNotEmpty()) Text(text, color = muted)
    match.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
}
