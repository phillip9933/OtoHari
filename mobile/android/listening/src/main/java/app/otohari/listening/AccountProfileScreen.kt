package app.otohari.listening

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

@Composable
internal fun AccountProfileScreen(session: DroppedNeedle.Session, television: Boolean,
                                  expired: () -> Unit, close: () -> Unit) = key(session) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf<AccountProfile?>(null) }
    var connected by remember { mutableStateOf<ConnectedPlaylists?>(null) }
    var flames by remember { mutableStateOf<AlbumFlameSetting?>(null) }
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var draftPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var field by remember { mutableStateOf<ProfileField?>(null) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun resetDraft() {
        field = null
        draft = ""
        draftPhoto = null
        message = ""
    }
    val editing = field != null || draftPhoto != null
    fun back() {
        if (!saving) {
            if (editing) resetDraft() else close()
        }
    }
    BackHandler { back() }

    fun runChange(write: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        saving = write
        message = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (e: ProfileProblem) { message = e.explanation }
            catch (_: Exception) {
                message = if (write) "Couldn’t confirm the change. Refresh to check your DN profile."
                    else "Couldn’t load the profile. Try refreshing."
            } finally { saving = false; busy = false }
        }
    }
    fun refresh() = runChange {
        resetDraft()
        val fresh = session.accountProfile()
        profile = fresh
        photo = null
        if (!television) {
            flames = try { session.albumFlameSetting() }
            catch (e: CancellationException) { throw e }
            catch (e: SessionExpired) { throw e }
            catch (_: Exception) { message = "Couldn’t load popular track flames. Refresh to try again."; null }
        }
        connected = try { session.connectedPlaylists() }
        catch (e: CancellationException) { throw e }
        catch (e: SessionExpired) { throw e }
        catch (_: Exception) { message = "Couldn’t load connected app playlists. Refresh to try again."; null }
        if (fresh.hasPhoto) {
            try {
                photo = withContext(Dispatchers.Default) {
                    session.profilePhoto(fresh)?.let { portraitBitmap(it, square = true) }
                }
            } catch (e: CancellationException) { throw e }
              catch (e: SessionExpired) { throw e }
              catch (_: Exception) { message = "Couldn’t display your photo. Refresh to try again." }
        }
    }
    LaunchedEffect(session) { refresh() }
    fun savePlaylistOption(current: ConnectedPlaylists, option: ConnectedPlaylist, enabled: Boolean) {
        runChange(write = true) {
            connected = session.setConnectedPlaylist(current, option, enabled)
        }
    }
    val picker = if (television) null else rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri?.scheme == "content") runChange {
            try {
                draftPhoto = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use(ArtistPortrait::read)
                    portraitBitmap(requireNotNull(bytes), square = true)
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { message = "Choose a still image up to 12 MiB and 20 megapixels." }
        }
    }
    var showAddress by remember { mutableStateOf(false) }
    val entry = profile
    val change = field
    val preview = draftPhoto
    val focus = remember { FocusRequester() }
    if (television) LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!television) AccountToolbar("DN profile", editing, busy, saving, ::back, ::refresh)
        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.focusRequester(focus)) {
                if (!saving) Key(if (editing) "Cancel" else "Back", click = ::back)
            }
            Spacer(Modifier.weight(1f))
            if (!editing && (television || !busy)) Key("Refresh") { refresh() }
        }
        if (television) Heading("DN profile")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = muted)
        if (television) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    photo?.let { ProfilePhoto(it) }
                    entry?.let { Text(it.name, color = lime, maxLines = 2) }
                    Text("Scan to edit your DN profile on your phone.")
                    Text(session.accountPage, color = muted)
                }
                remember(session) { linkQR(session.accountPage) }?.let {
                    Image(it, "Edit DN profile", Modifier.weight(1f).aspectRatio(1f))
                }
            }
            connected?.let { ConnectedPlaylistOptions(it, busy, television, ::savePlaylistOption) }
        } else if (entry != null) key(change, preview) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when {
                    change != null -> {
                        OutlinedTextField(draft, { draft = it; message = "" }, enabled = !busy,
                            singleLine = true, label = { Text(change.label) }, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = if (change == ProfileField.Email)
                                KeyboardType.Email else KeyboardType.Text))
                        val next = change.normalized(draft)
                        var listed by remember(entry, change) { mutableStateOf<Boolean?>(null) }
                        LaunchedEffect(entry, change) {
                            if (change == ProfileField.Name) {
                                try { listed = session.isDisplayNameListed(entry) }
                                catch (e: CancellationException) { throw e }
                                catch (_: SessionExpired) { expired() }
                                catch (_: Exception) { /* Older servers can still change a name. */ }
                            }
                        }
                        val shareName = change == ProfileField.Name && listed == false && next == entry.name
                        Text(when (change) {
                            ProfileField.Name -> "Everyone on this DN server can see the name you save for Jam invitations and playlist sharing. Use up to 64 characters."
                            ProfileField.Username -> "Use 3–32 letters, digits, periods, underscores or hyphens. This changes your DN sign-in name."
                            ProfileField.Email -> "Leave blank to remove your email from DN."
                        }, color = muted)
                        if (change == ProfileField.Name && listed != null)
                            Text(if (listed == true) "Listed in the listener directory" else "Your current name is private.", color = muted)
                        PrimaryButton(enabled = !busy && next != null && (next != entry.value(change) || shareName), onClick = {
                            runChange(write = true) {
                                val saved = session.updateProfile(entry, change, draft, shareCurrentName = shareName)
                                if (saved.avatarChanged(entry)) photo = null
                                profile = saved
                                resetDraft()
                                message = "Profile saved to DN."
                            }
                        }) {
                            Text(when {
                                shareName -> "Show this name to listeners"
                                next == "" -> "Remove email from DN"
                                else -> "Save to DN"
                            })
                        }
                    }
                    preview != null -> {
                        ProfilePhoto(preview)
                        Text("This photo will replace your DN profile photo on all devices.")
                        PrimaryButton(enabled = !busy, onClick = {
                            runChange(write = true) {
                                profile = withContext(Dispatchers.Default) {
                                    val out = ByteArrayOutputStream()
                                    check(preview.compress(Bitmap.CompressFormat.PNG, 100, out))
                                    session.setProfilePhoto(entry, out.toByteArray())
                                }
                                photo = preview
                                resetDraft()
                                message = "Profile photo saved to DN."
                            }
                        }) { Text("Save photo to DN") }
                    }
                    else -> {
                        AccountCard {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                photo?.let { ProfilePhoto(it) } ?: Surface(shape = CircleShape, color = lime.copy(alpha = .12f)) {
                                    Icon(painterResource(R.drawable.oh_user_round), null, Modifier.size(72.dp).padding(18.dp), tint = lime)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, style = MaterialTheme.typography.titleLarge)
                                    if (entry.photoSupported && picker != null && !busy) TextButton(onClick = {
                                        picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                                    }, contentPadding = PaddingValues(0.dp)) { Text("Change photo") }
                                }
                                if (!busy) EditProfileIcon(ProfileField.Name) {
                                    resetDraft()
                                    field = ProfileField.Name
                                    draft = entry.name
                                }
                            }
                            for (item in listOf(ProfileField.Username, ProfileField.Email)) {
                                val value = entry.value(item) ?: continue
                                HorizontalDivider(color = muted.copy(alpha = .2f))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.label, color = muted, style = MaterialTheme.typography.labelMedium)
                                        Text(value.ifBlank { "Not set" })
                                    }
                                    if (!busy) EditProfileIcon(item) {
                                        resetDraft()
                                        field = item
                                        draft = value
                                    }
                                }
                            }
                        }
                        entry.libraryAccess?.let { access ->
                            Text(if (access.own) "Personal library" else "Whole library", color = lettering,
                                style = MaterialTheme.typography.titleMedium)
                            Text(when {
                                access.restricted -> "An admin must approve albums you add from this server."
                                access.own -> "You can add albums from this server without approval."
                                else -> "New albums appear automatically. Albums you remove stay on the server."
                            }, color = muted, style = MaterialTheme.typography.bodyMedium)
                        }
                        connected?.let { AccountCard { ConnectedPlaylistOptions(it, busy, television, ::savePlaylistOption) } }
                        RatingSharing(session, expired)
                        Text("Profile changes apply across your DroppedNeedle devices.", color = muted,
                            style = MaterialTheme.typography.bodySmall)
                        session.serverQrAddress?.let { address ->
                            SecondaryButton(onClick = { showAddress = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Show server QR code")
                            }
                            if (showAddress) AlertDialog(onDismissRequest = { showAddress = false },
                                title = { Text("Server address") }, text = {
                                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        remember(address) { linkQR(address) }?.let {
                                            Image(it, "Server address QR code", Modifier.fillMaxWidth().aspectRatio(1f))
                                        }
                                        Text(address)
                                        Text("Only the address is shared. Sign in on the other device.")
                                    }
                                }, confirmButton = { TextButton(onClick = { showAddress = false }) { Text("Close") } })
                        }
                        flames?.let { current ->
                            HorizontalDivider()
                            Text("Popular track flames", style = MaterialTheme.typography.titleMedium)
                            Text("Use ListenBrainz play counts to highlight tracks in OtoHari and DN web.",
                                color = muted, style = MaterialTheme.typography.bodyMedium)
                            PhoneChoice("Popular track flames", AlbumFlameSetting.entries, current, { it.title }) { next ->
                                if (next != current) runChange(write = true) {
                                    try {
                                        session.saveAlbumFlameSetting(current, next)
                                        flames = next
                                    } catch (_: AnswerChanged) {
                                        flames = null
                                        message = "Flames changed on another device. Refresh to see the latest setting."
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfilePhoto(photo: Bitmap) {
    Image(photo.asImageBitmap(), "Profile photo", Modifier.size(88.dp).clip(CircleShape))
}

@Composable
private fun EditProfileIcon(item: ProfileField, edit: () -> Unit) {
    IconButton(onClick = edit) {
        Icon(painterResource(R.drawable.oh_pencil), "Edit " + item.label.lowercase(), Modifier.size(19.dp), tint = lime)
    }
}

@Composable
internal fun AccountToolbar(title: String, editing: Boolean, busy: Boolean, saving: Boolean,
                            back: () -> Unit, refresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (editing) TextButton(onClick = back, enabled = !saving) { Text("Cancel") }
        else AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = back)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = lime)
        if (!editing && !busy) AlbumIcon("Refresh", R.drawable.oh_refresh_cw, raised = false, click = refresh)
    }
}

@Composable
internal fun AccountCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = panel, contentColor = lettering, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun ConnectedPlaylistOptions(current: ConnectedPlaylists, busy: Boolean, television: Boolean,
                                     save: (ConnectedPlaylists, ConnectedPlaylist, Boolean) -> Unit) {
    Text("Playlists in connected apps", style = MaterialTheme.typography.titleMedium)
    Text("Only affects OpenSubsonic and Jellyfin apps on your DN account.", color = muted,
        style = MaterialTheme.typography.bodyMedium)
    for (option in ConnectedPlaylist.entries) {
        val enabled = current[option] ?: continue
        if (television) {
            Key(option.title + if (enabled) " · On" else " · Off") { if (!busy) save(current, option, !enabled) }
        } else {
            Row(Modifier.fillMaxWidth().toggleable(enabled, enabled = !busy, role = Role.Switch,
                onValueChange = { save(current, option, it) }), verticalAlignment = Alignment.CenterVertically) {
                Text(option.title, Modifier.weight(1f))
                ListeningSwitch(enabled, null, enabled = !busy)
            }
        }
    }
}
