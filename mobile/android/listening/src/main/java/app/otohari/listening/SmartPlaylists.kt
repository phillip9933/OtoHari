package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.home.HomeModel
import kotlinx.coroutines.*
import java.util.UUID

internal sealed interface SmartDeletion {
    class Local(val list: DeviceList) : SmartDeletion
    class Account(val list: AccountList) : SmartDeletion
}

@Composable
internal fun SmartDeleteAction(pin: Pin, session: DroppedNeedle.Session, home: HomeModel, player: LibraryPlayer,
                              expired: () -> Unit, delete: (SmartDeletion) -> Unit) {
    var remote by remember(pin.key, session) { mutableStateOf<AccountList?>(null) }
    val online = !session.offlineOnly && player.downloads?.online != false
    LaunchedEffect(pin.key, session, online) {
        if (online && pin.kind == Kind.Smart) try {
            val list = session.accountLists()?.singleOrNull { it.pin.key == pin.key && it.editable }
            ensureActive()
            remote = list
        } catch (error: CancellationException) { throw error }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { remote = null }
    }
    val local = if (pin.kind == Kind.LocalSmart && home.canSaveSmart)
        home.layout.smart.singleOrNull { it.pin.key == pin.key } else null
    val item = local?.let { SmartDeletion.Local(it) } ?: remote?.takeIf { online }?.let { SmartDeletion.Account(it) } ?: return
    HorizontalDivider()
    MenuAction(false, R.drawable.oh_trash, "Delete playlist") { delete(item) }
}

@Composable
internal fun SmartDeleteDialog(item: SmartDeletion, session: DroppedNeedle.Session, home: HomeModel, player: LibraryPlayer,
                              expired: () -> Unit, cancel: () -> Unit, deleted: (Pin) -> Unit) {
    var saving by remember(item) { mutableStateOf(false) }
    var error by remember(item) { mutableStateOf<String?>(null) }
    val pin = when (item) {
        is SmartDeletion.Account -> item.list.pin
        is SmartDeletion.Local -> item.list.pin
    }
    if (saving) LaunchedEffect(item) {
        try {
            when (item) {
                is SmartDeletion.Local -> {
                    if (!home.canSaveSmart || item.list !in home.layout.smart) throw PlaylistChanged()
                    home.removeSmart(item.list)
                    if (home.layout.smart.any { it.id == item.list.id }) {
                        error = "Couldn’t delete this playlist from the device."
                        return@LaunchedEffect
                    }
                    player.downloads?.rememberMatches(item.list, emptyList())
                }
                is SmartDeletion.Account -> {
                    session.deleteAccountList(item.list)
                    ensureActive()
                    home.reconcilePlaylist(pin, true)
                }
            }
            deleted(pin)
        } catch (ex: CancellationException) { throw ex }
          catch (_: SessionExpired) { expired() }
          catch (_: PlaylistChanged) { error = "Playlist changed. Reopen it before editing." }
          catch (_: Exception) { error = "Couldn’t confirm the change. Check DN before retrying." }
        finally { saving = false }
    }
    AlertDialog(onDismissRequest = { if (!saving) cancel() },
        title = { Text("Delete “" + pin.title + "”?") },
        text = { Text(error ?: when {
            saving -> "Deleting playlist…"
            item is SmartDeletion.Local -> "Remove this smart playlist and its Home pin from this device?"
            else -> "Remove this smart playlist from your DN account on all devices?"
        }) },
        confirmButton = {
            if (error == null) TextButton(onClick = { saving = true }, enabled = !saving) {
                Text("Delete playlist", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = cancel, enabled = !saving) { Text(if (error == null) "Cancel" else "Close") } })
}

private data class SmartDraft(val title: String = "", val rules: SmartRules = SmartRules(),
                              val local: DeviceList? = null, val remote: AccountList? = null,
                              val account: AccountRules? = remote?.definition, val importedNames: Map<String, String>? = null,
                              val key: UUID = UUID.randomUUID())

private fun AccountList.editDraft() = SmartDraft(title, SmartRules(TrackFilter(rating = minimum)), remote = this)

@Composable
internal fun ColumnScope.SmartPlaylists(session: DroppedNeedle.Session, home: HomeModel, player: LibraryPlayer, initial: SmartRules?,
                                        expired: () -> Unit, select: (CollectionSelection) -> Unit, open: (Pin) -> Unit,
                                        target: Pin?, changed: (Pin, Boolean) -> Unit, close: () -> Unit, initialDN: AccountRules? = null,
                                        initialNames: Map<String, String> = emptyMap(), television: Boolean, creation: PlaylistCreation? = null, add: (List<Track>) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    fun saved(pin: Pin, deleted: Boolean) {
        if (player.downloads != null) home.storageKey?.let { PlaylistLaunch.reconcile(context, it, pin, deleted) }
        changed(pin, deleted)
    }
    var remote by remember { mutableStateOf<List<AccountList>?>(null) }
    var grouped by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    val direct = target?.takeIf { !television }
    var draft by remember(direct?.key) {
        mutableStateOf(when {
            direct?.kind == Kind.LocalSmart && home.canSaveSmart -> home.layout.smart
                .singleOrNull { it.pin.key == direct.key }?.let { SmartDraft(it.title, it.rules, local = it) }
            direct != null -> null // Fetch the current DN definition and revision before editing.
            initialDN != null -> SmartDraft(account = initialDN)
            else -> initial?.let { SmartDraft(rules = it) }
        })
    }
    var removal by remember { mutableStateOf<SmartDraft?>(null) }
    var saving by remember(creation) { creation?.saving ?: mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(revision, target?.key, creation?.smart) {
        if (direct == null && creation != null && !creation.smart) return@LaunchedEffect
        if (target?.kind == Kind.LocalSmart || initialDN != null) { loading = false; return@LaunchedEffect }
        loading = true
        failed = false
        try {
            val result = session.accountLists()
            ensureActive()
            grouped = when {
                result == null -> false
                direct != null -> result.singleOrNull { it.pin.key == direct.key }?.usesRuleGroup == true
                result.isNotEmpty() -> result.any { it.usesRuleGroup }
                else -> session.supportsRuleGroups()
            }
            ensureActive()
            remote = result
            if (direct != null && draft == null) {
                draft = result?.singleOrNull { it.pin.key == direct.key && it.editable }?.editDraft()
            }
            result?.forEach { home.reconcilePlaylist(it.pin, false) }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { failed = true; remote = null }
        loading = false
    }
    fun back() {
        if (saving) return
        message = ""
        if (direct != null || draft == null || initial != null || initialDN != null) close() else {
            if (creation != null) creation.name = draft?.title.orEmpty()
            draft = null
        }
    }
    fun write(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        message = ""
        scope.launch {
            try {
                action()
                ensureActive()
                draft = null
                if (initialDN != null) close()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: PlaylistChanged) {
                  message = "Playlist changed. Reopen it before editing."
                  if (direct == null) {
                      if (draft?.account == null) draft = null
                      revision++
                  }
              }
              catch (_: Exception) {
                  message = "Couldn’t confirm the change. Check DN before retrying."
                  if (direct == null) revision++
              }
            finally { saving = false }
        }
    }
    BackHandler { back() }
    val editor = draft
    if (creation != null) SideEffect {
        // Only complex rule editors need the tall sheet. Let a rating or retry fit its content.
        creation.editing = editor != null && (editor.remote == null || editor.account != null)
    }
    if (direct != null && editor == null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(direct.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            failed -> {
                Text("Couldn’t load this smart playlist.", color = muted)
                TextButton(onClick = { revision++ }) { Text("Retry") }
            }
            direct.kind == Kind.LocalSmart -> Text(if (home.canSaveSmart) "This playlist is no longer on this device."
                else "Couldn’t read saved smart playlists.", color = muted)
            remote.orEmpty().none { it.pin.key == direct.key } -> Text("This playlist is no longer available.", color = muted)
            else -> Text("This smart playlist is view only. Open it in DroppedNeedle to review its rules.", color = muted)
        }
        return
    }
    if (creation != null && direct == null) {
        if (editor == null) {
            NewPlaylistForm(creation, session, !loading && grouped && remote != null, loading, failed,
                message, expired, ::back, retry = { revision++ },
                regular = { name ->
                    write {
                        val created = session.createPlaylist(name)
                        currentCoroutineContext().ensureActive()
                        saved(created.pin, false)
                    }
                },
                smart = { name, account, names ->
                    message = ""
                    draft = SmartDraft(title = name, account = account, importedNames = names)
                })
            return
        }
    }
    if (saving) { Text("Saving to DroppedNeedle…"); return }
    if (editor != null) {
        fun save(title: String, rating: Int?, rules: AccountRules?) {
            write {
                val result = if (rules != null) session.saveAccountList(title, rules, editor.remote, editor.key)
                    else session.saveAccountList(title, requireNotNull(rating), editor.remote)
                currentCoroutineContext().ensureActive()
                remote = remote.orEmpty().filterNot { it.id == result.id } + result
                home.reconcilePlaylist(result.pin, false)
                saved(result.pin, false)
            }
        }
        fun update(next: SmartDraft) {
            message = ""
            draft = if (next == editor) editor else next.copy(key = UUID.randomUUID())
        }
        if (editor.account != null) {
            AccountEditor(session, editor.account, editor.title, editor.remote?.artistNames ?: editor.importedNames ?: initialNames, message, expired,
                ::back, { rules, title -> update(editor.copy(account = rules, title = title)) },
                { save(editor.title.trim(), null, editor.account) })
            return
        }
        SmartEditor(session, expired, editor, home.canSaveSmart, remote != null && !loading, grouped,
            session.libraryAccess != null || remote?.any { it.definition?.extended == true } == true, message, ::back, ::update,
            saveLocal = { title ->
                val previous = editor.local
                if (previous != null && previous !in home.layout.smart) {
                    message = "Playlist changed. Reopen it before editing."
                    if (direct == null) draft = null
                } else {
                    val list = DeviceList(title, editor.rules, previous?.id ?: UUID.randomUUID().toString())
                    home.saveSmart(list)
                    if (home.canSaveSmart && list in home.layout.smart) {
                        if (previous != null && previous.rules != list.rules)
                            player.downloads?.rememberMatches(previous, emptyList())
                        saved(list.pin, false)
                        draft = null
                    } else message = "Couldn’t save on this device."
                }
            },
            saveRemote = { title, rating -> save(title, rating, null) },
            review = { rules -> update(editor.copy(account = rules)) })
        return
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Back", click = ::back)
            Spacer(Modifier.weight(1f))
            if (target == null) Key("New smart playlist", true) { message = ""; draft = SmartDraft() }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text("Smart playlists", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!loading && remote != null) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { revision++ }
        }
        if (target == null) {
            PrimaryButton(onClick = { message = ""; draft = SmartDraft() },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New smart playlist", fontWeight = FontWeight.Bold)
            }
        }
    }
    if (message.isNotEmpty()) Text(message, color = muted)
    val local = home.layout.smart.filter { target == null || it.pin.key == target.key }
    val account = remote.orEmpty().filter { target == null || it.pin.key == target.key }
    val lists = local.map { Pick(it.pin, "") } + (if (loading) emptyList() else account.map { Pick(it.pin, "") })
    val choices = remember(lists) { CollectionSelection.from(lists)?.let(::InlineRows) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val selection = if (television) null else remember(choices) { InlineSelection(scroll) }
    SelectionViewport(selection) {
        LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
            if (television && lists.size > 1) item {
                Key("Select music") { CollectionSelection.from(lists)?.let(select) }
            }
            if (target?.kind != Kind.Smart) item { Heading("On this device") }
            if (target?.kind != Kind.Smart && local.isEmpty()) item {
                Text(when {
                    home.canSaveSmart && target != null -> "This playlist is no longer on this device."
                    home.canSaveSmart -> "Save a filter to keep its matches up to date."
                    home.canEdit -> "Couldn’t read saved smart playlists. They’re still on this device."
                    else -> "Device storage unavailable."
                }, color = muted)
            }
            items(local, key = { it.pin.key }) { list ->
                val value = SmartDraft(list.title, list.rules, local = list)
                SelectionCell(choices, choices?.index(list.pin)) { hold ->
                    SmartRow(session, list.pin, home, home.canSaveSmart, television, if (television) null else hold, open, { message = ""; draft = value }, { removal = value })
                }
                player.downloads?.let { store -> OfflineSmartButton(store, list) { player.play(it, 0); close() } }
            }
            if (target?.kind != Kind.LocalSmart) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Heading("DroppedNeedle")
                    if (target == null && !loading && grouped && remote != null) {
                        if (television) Key("New DN smart playlist") { message = ""; draft = SmartDraft(account = AccountRules()) }
                        else SecondaryButton(onClick = { message = ""; draft = SmartDraft(account = AccountRules()) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                            Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New DN smart playlist", fontWeight = FontWeight.SemiBold)
                        }
                        if (!television && session.libraryAccess != null && !session.offlineOnly) {
                            NspButton(session, expired) { report ->
                                message = ""
                                draft = SmartDraft(title = report.title, account = report.rules, importedNames = report.artists)
                            }
                        }
                    }
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        failed -> {
                            if (television) Key("Retry account playlists") { revision++ }
                            else SecondaryButton(onClick = { revision++ }, shape = RoundedCornerShape(12.dp)) {
                                Text("Retry account playlists")
                            }
                        }
                        remote == null -> Text("This server doesn’t offer account smart playlists.", color = muted)
                        account.isEmpty() && target != null -> Text("This playlist is no longer available.", color = muted)
                        account.isEmpty() -> Text("No account smart playlists yet.", color = muted)
                        television -> Key("Refresh") { revision++ }
                        else -> Unit
                    }
                }
            }
            if (!loading) items(account, key = { it.pin.key }) { list ->
                val value = list.editDraft()
                SelectionCell(choices, choices?.index(list.pin)) { hold ->
                    SmartRow(session, list.pin, home, list.editable, television, if (television) null else hold, open, { message = ""; draft = value }, { removal = value })
                }
            }
        }
    }
    if (selection?.rows != null) SelectionBar(selection, session, home.layout, player, expired, add)
    removal?.let { value ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("Delete “" + value.title + "”?") },
            text = { Text(if (value.remote != null) "This removes the playlist from your DN account on all devices." else "Remove this playlist and its Home pin from this device?") },
            confirmButton = {
                val perform = {
                    removal = null
                    value.local?.let { list ->
                        if (!home.canSaveSmart || list !in home.layout.smart) {
                            message = "Playlist changed. Reopen it before editing."
                            return@let
                        }
                        home.removeSmart(list)
                        if (home.layout.smart.any { it.id == list.id }) {
                            message = "Couldn’t delete on this device."
                            return@let
                        }
                        player.downloads?.rememberMatches(list, emptyList())
                        saved(list.pin, true)
                    }
                    value.remote?.let { list -> write {
                        session.deleteAccountList(list)
                        currentCoroutineContext().ensureActive()
                        home.reconcilePlaylist(list.pin, true)
                        remote = remote.orEmpty() - list
                        saved(list.pin, true)
                    } }
                    Unit
                }
                if (television) Key("Delete", click = perform)
                else TextButton(onClick = perform) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                if (television) Key("Cancel") { removal = null }
                else TextButton(onClick = { removal = null }) { Text("Cancel") }
            })
    }
}

@Composable
private fun SmartRow(session: DroppedNeedle.Session, pin: Pin, home: HomeModel, editable: Boolean, television: Boolean, hold: (() -> Unit)?, open: (Pin) -> Unit, edit: () -> Unit, delete: () -> Unit) {
    if (television) {
        Column {
            val tap = if (hold == null) Modifier else Modifier.fillMaxWidth().combinedClickable(
                onLongClick = hold, onLongClickLabel = "Select playlists", onClick = { open(pin) })
            Row(tap, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CollectionCover(session, home.gallery.art(pin.key).parts, Modifier.size(56.dp), pin = pin)
                Column {
                    Text(pin.title, style = MaterialTheme.typography.titleMedium)
                    Text(pin.detail, color = muted)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("View songs") { open(pin) }
                PinButton(pin, home) { label, click -> Key(label, click = click) }
                if (editable) { Key("Edit", click = edit); Key("Delete", click = delete) }
            }
        }
        return
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val tap = if (hold == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().combinedClickable(
                onLongClick = hold, onLongClickLabel = "Select playlists", onClick = { open(pin) })
            Row(tap, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CollectionCover(session, home.gallery.art(pin.key).parts, Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)), pin = pin)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(pin.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (pin.detail.isNotBlank()) Text(pin.detail, color = muted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SecondaryButton(onClick = { open(pin) }, shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("View songs") }
                PinButton(pin, home) { label, click ->
                    SecondaryButton(onClick = click, shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(label) }
                }
                if (editable) {
                    SecondaryButton(onClick = edit, shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Edit") }
                    TextButton(onClick = delete, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SmartEditor(session: DroppedNeedle.Session, expired: () -> Unit, draft: SmartDraft, local: Boolean, remote: Boolean, grouped: Boolean, extended: Boolean, message: String,
                                     cancel: () -> Unit, change: (SmartDraft) -> Unit,
                                     saveLocal: (String) -> Unit, saveRemote: (String, Int) -> Unit, review: (AccountRules) -> Unit) {
    val television = LocalTelevision.current
    val language = LocalLanguage.current.active
    val rules = draft.rules
    val accountCopy = if (remote && grouped && draft.remote == null) rules.accountRules(extended) else null
    val invalidHint = if (rules.count == 0 && rules.limit == null) language[InterfaceLabel.SmartWholeHint]
        else language[InterfaceLabel.SmartSetRule]
    val filter = rules.filter
    val name = draft.title.trim()
    val named = name.isNotBlank() && name.toByteArray().size <= 200 && name.none(Char::isISOControl)
    var filtering by remember { mutableStateOf(false) }
    fun update(value: SmartRules) { change(draft.copy(rules = value)) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    var editing by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf(false) }
    val index = editing
    if (index != null) {
        GroupEditor(rules, index, 0, { editing = null }, ::update)
        return
    }
    if (preview) {
        SmartPreview(session, rules, expired = expired) { preview = false }
        return
    }
    if (filtering) {
        TrackFilters(rules, rules.scope?.favorites == true, { filtering = false }) {
            filtering = false
            update(it)
        }
        return
    }
    @Composable fun choice(label: String, selected: Boolean, action: () -> Unit) {
        if (television) Key(label, selected, action)
        else FilterChip(selected, action, label = { Text(label) }, border = null, colors = phoneChipColors())
    }
    val headingText = if (draft.remote == null) language[InterfaceLabel.SmartList] else language[InterfaceLabel.SmartEditDN]
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key(language[InterfaceLabel.Cancel], click = cancel)
            Spacer(Modifier.weight(1f))
            Heading(headingText)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Cancel], R.drawable.oh_arrow_left, raised = false, click = cancel)
            Text(headingText, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    if (message.isNotEmpty()) Text(message, color = muted)
    LazyColumn(Modifier.weight(1f, fill = television || draft.remote == null), state = scroll,
        verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            OutlinedTextField(draft.title, { change(draft.copy(title = it)) }, label = { Text(language[InterfaceLabel.SmartName]) },
                singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                isError = name.isNotEmpty() && !named)
        }
        if (draft.remote == null) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rules.scope?.let { scope ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Within " + scope.label, Modifier.weight(1f), color = muted)
                        if (television) Key(language[InterfaceLabel.SmartRemoveScope]) { update(rules.copy(scope = null)) }
                        else TextButton(onClick = { update(rules.copy(scope = null)) }) { Text(language[InterfaceLabel.SmartRemoveScope]) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choice(language[InterfaceLabel.SmartAll], !rules.any) { update(rules.copy(any = false)) }
                    choice(language[InterfaceLabel.SmartAny], rules.any) { update(rules.copy(any = true)) }
                }
                if (television) Key(language[InterfaceLabel.SmartChooseFilters]) { filtering = true }
                else SecondaryButton(onClick = { filtering = true }, shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.SmartChooseFilters])
                }
                val summary = listOfNotNull(
                    if (filter.favorites) language[InterfaceLabel.SmartFavorites] else null,
                    if (filter.encoding != Encoding.Any) filter.encoding.label else null,
                    if (filter.sort != TrackSort.Default) filter.sort.label + if (filter.descending) " ↓" else " ↑" else null
                ).joinToString(" · ")
                if (summary.isNotEmpty()) Text(summary, color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Heading(language[InterfaceLabel.SmartRating])
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (stars in (if (draft.remote == null) 0 else 1)..5) {
                        val label = if (stars == 0) language[InterfaceLabel.SmartAnyRating] else "$stars ★"
                        val selected = filter.rating == stars
                        val choose = { update(rules.copy(filter = filter.copy(rating = stars))) }
                        if (television) Key(label, selected, choose)
                        else Surface(selected = selected, onClick = choose, shape = RoundedCornerShape(8.dp),
                            color = if (selected) actionFill else phoneRaised,
                            contentColor = if (selected) actionInk else lettering) {
                            Box(Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                                .padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(label, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                if (draft.remote == null && filter.rating > 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    choice(language[InterfaceLabel.SmartAtLeast], !filter.atMost) { update(rules.copy(filter = filter.copy(atMost = false))) }
                    choice(language[InterfaceLabel.SmartAtMost], filter.atMost) { update(rules.copy(filter = filter.copy(atMost = true))) }
                } else if (draft.remote != null) Text(language[InterfaceLabel.SmartMinimum], color = muted)
            }
        }
        if (draft.remote == null) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RuleFields(rules, true, 0, { editing = it }, ::update)
                OutlinedTextField(rules.limit?.toString().orEmpty(), { value ->
                    if (value.length <= 5 && value.all { it in '0'..'9' }) update(rules.copy(limit = value.toIntOrNull()))
                }, label = { Text(language[InterfaceLabel.SmartLimitLabel]) }, placeholder = { Text("1–10,000") },
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    singleLine = true, modifier = Modifier.fillMaxWidth(), isError = rules.limit != null && rules.limit !in 1..10000)
                if (rules.valid) {
                    if (rules.count == 0) Text(language[InterfaceLabel.SmartWhole], color = muted,
                        style = MaterialTheme.typography.bodySmall)
                    if (television) Key(language[InterfaceLabel.SmartPreview]) { preview = true }
                    else SecondaryButton(onClick = { preview = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.oh_eye), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(language[InterfaceLabel.SmartPreview])
                    }
                }
                if (remote && grouped && rules.valid && accountCopy == null)
                    Text(language[InterfaceLabel.SmartOnlyLocal], color = muted, style = MaterialTheme.typography.bodySmall)
                else if (remote && !grouped && rules.accountRating == null)
                    Text(language[InterfaceLabel.SmartRatingOnly], color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (television) {
        if (named && rules.valid) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (local && draft.remote == null) Key(language[InterfaceLabel.SmartLocalSave], true) { saveLocal(name) }
            if (remote && grouped && draft.remote == null) accountCopy?.let { Key(language[InterfaceLabel.SmartReview]) { review(it) } }
            else if (remote) rules.accountRating?.let { Key(if (draft.local == null) language[InterfaceLabel.SmartServerSave] else language[InterfaceLabel.SmartServerCopy]) { saveRemote(name, it) } }
        } else Text(if (!named) language[InterfaceLabel.SmartSetName] else invalidHint, color = muted)
    } else {
        HorizontalDivider(color = muted.copy(alpha = .25f))
        if (named && rules.valid) {
            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (local && draft.remote == null) {
                    PrimaryButton(onClick = { saveLocal(name) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(language[InterfaceLabel.SmartLocalSave], fontWeight = FontWeight.Bold)
                    }
                }
                if (remote && grouped && draft.remote == null) accountCopy?.let {
                    SecondaryButton(onClick = { review(it) }, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        Text(language[InterfaceLabel.SmartReview])
                    }
                } else if (remote) rules.accountRating?.let {
                    val label = if (draft.local == null) language[InterfaceLabel.SmartServerSave] else language[InterfaceLabel.SmartServerCopy]
                    if (draft.remote != null || !local) {
                        PrimaryButton(onClick = { saveRemote(name, it) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(label, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        SecondaryButton(onClick = { saveRemote(name, it) }, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                            Text(label)
                        }
                    }
                }
            }
        } else {
            Text(if (!named) language[InterfaceLabel.SmartSetName] else invalidHint,
                Modifier.padding(vertical = 10.dp), color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun ColumnScope.SmartPreview(session: DroppedNeedle.Session, rules: SmartRules, account: AccountRules? = null, expired: () -> Unit, close: () -> Unit) {
    val television = LocalTelevision.current
    var tracks by remember { mutableStateOf<List<Track>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    BackHandler { close() }
    LaunchedEffect(revision) {
        failed = false
        try {
            val result = if (account == null) session.previewSmart(rules) else session.previewAccount(account)
            ensureActive()
            tracks = result
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { failed = true }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key("Back to editor", click = close)
            Heading("Preview")
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back to editor", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Preview", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    val rows = tracks
    when {
        failed -> {
            if (television) Key("Couldn’t load tracks · Retry") { revision++ }
            else SecondaryButton(onClick = { revision++ }, shape = RoundedCornerShape(12.dp)) {
                Text("Couldn’t load tracks · Retry")
            }
        }
        rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        rows.isEmpty() -> Text("No matching tracks.", color = muted)
        else -> {
            Text("First matches · Up to 10 tracks", color = muted, style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 10.dp)) {
                items(rows, key = { it.id }) { track ->
                    var focused by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable(television),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(session, track.albumId, Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, color = if (focused) lime else lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
