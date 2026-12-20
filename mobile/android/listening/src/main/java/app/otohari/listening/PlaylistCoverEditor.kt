package app.otohari.listening

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import app.otohari.playback.SavedMusic
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

@Composable
internal fun PlaylistCoverButton(session: DroppedNeedle.Session, pin: Pin, tracks: List<Track>, television: Boolean,
                                 expired: () -> Unit, saved: SavedMusic? = null, menu: Boolean = false, pencil: Boolean = false, changed: (Pick) -> Unit = {}) {
    if (!pin.hasCoverEditor) return
    var open by remember(session, pin.key) { mutableStateOf(false) }
    if (pencil) {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                Surface(shape = CircleShape, color = panel, contentColor = lettering) {
                    Icon(painterResource(R.drawable.oh_pencil), "Edit playlist artwork", Modifier.padding(7.dp).size(18.dp))
                }
            }
        }
    } else if (menu) MenuAction(false, R.drawable.oh_palette, "Artwork") { open = true }
    else Key("Artwork") { open = true }
    if (open) key(pin.key) {
        PlaylistCoverEditor(session, pin, tracks, television, saved, expired, changed) { open = false }
    }
}

private enum class Publication { Replace, Remove }

@Composable
private fun PlaylistCoverEditor(session: DroppedNeedle.Session, pin: Pin, tracks: List<Track>, television: Boolean,
                                saved: SavedMusic?, expired: () -> Unit, changed: (Pick) -> Unit, close: () -> Unit) {
    val store = LocalPortraits.current
    val key = remember(pin, store) { PlaylistArtwork.key(store?.owner, pin) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val albums = remember(tracks) { tracks.filter { it.albumId.isNotEmpty() }.distinctBy { it.albumId } }
    val automatic = remember(tracks) { CollectionArt.from(tracks) }
    var local by remember { mutableStateOf<Bitmap?>(null) }
    var draft by remember { mutableStateOf<Bitmap?>(null) }
    var remote by remember { mutableStateOf<PlaylistArtwork?>(null) }
    var sharedImage by remember { mutableStateOf<Bitmap?>(null) }
    var checking by remember { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Publication?>(null) }
    val online = saved == null && pin.kind == Kind.Playlist
    LaunchedEffect(session, key, revision) {
        checking = true
        remote = null
        sharedImage = null
        message = null
        if (key != null && store != null) {
            val data = store.read(key)
            local = withContext(Dispatchers.Default) {
                data?.let { runCatching { portraitBitmap(it, square = true) }.getOrNull() }
            }
        }
        if (online) {
            try {
                val result = session.playlistArtwork(pin)
                sharedImage = withContext(Dispatchers.Default) {
                    result.photo()?.let { runCatching { portraitBitmap(it, square = true) }.getOrNull() }
                }
                ensureActive()
                remote = result
                val art = result.art.takeIf { it.parts.isNotEmpty() } ?: automatic
                changed(Pick(result.pin, "", art = art))
                if (key != null) store?.changed(key)
                if (result.custom && sharedImage == null) message = "Couldn’t display the current DN cover."
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { message = "DN artwork unavailable. Device changes are still available." }
        }
        checking = false
    }

    fun preview(bytes: suspend () -> ByteArray?) {
        if (saving || loading) return
        picking = false
        loading = true
        message = null
        scope.launch {
            try {
                draft = withContext(Dispatchers.IO) { portraitBitmap(requireNotNull(bytes()), square = true) }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { message = "Couldn’t open that image. Choose a still image up to 12 MiB and 20 megapixels." }
            finally { loading = false }
        }
    }

    fun device(image: Bitmap?) {
        if (key == null || store == null || saving) return
        saving = true
        scope.launch {
            try {
                store.save(key, image)
                close()
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { message = "Couldn’t save artwork on this device." }
            finally { saving = false }
        }
    }

    fun publish(action: Publication) {
        val before = remote ?: return
        if (saving || !before.owned) return
        val image = if (action == Publication.Replace) draft ?: return else null
        saving = true
        confirm = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val png = image?.let {
                        val out = ByteArrayOutputStream()
                        check(it.compress(Bitmap.CompressFormat.PNG, 100, out))
                        out.toByteArray()
                    }
                    session.setPlaylistArtwork(before, png)
                }
                ensureActive()
                val art = result.art.takeIf { it.parts.isNotEmpty() } ?: automatic
                changed(Pick(result.pin, "", art = art))
                if (local != null && key != null && store != null) {
                    try { store.save(key, null) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        draft = null
                        remote = null
                        message = "Saved to DN. Remove the device artwork to see the change here."
                        return@launch
                    }
                } else if (key != null) store?.changed(key)
                close()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) {
                remote = null
                message = "Couldn’t confirm the change. Reload DN artwork before trying again."
            } finally { saving = false }
        }
    }

    val picker = if (television) null else rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri?.scheme == "content") preview { context.contentResolver.openInputStream(uri)?.use(ArtistPortrait::read) }
    }
    fun back() {
        when {
            saving -> Unit
            confirm != null -> confirm = null
            picking -> picking = false
            draft != null && !loading -> draft = null
            else -> close()
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = ink, contentColor = lettering) {
            Column(Modifier.safeDrawingPadding().padding(if (television) 32.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val subview = confirm != null || picking || draft != null
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(remote?.pin?.title ?: pin.title, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!saving) Key(if (subview) "Back" else "Close", click = ::back)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!saving) {
                            AlbumIcon(if (subview) "Back" else "Close",
                                if (subview) R.drawable.oh_arrow_left else R.drawable.oh_x, raised = false, click = ::back)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(if (picking) "Choose album artwork" else (remote?.pin?.title ?: pin.title),
                                Modifier.semantics { heading() }, color = lettering,
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Playlist artwork", color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (picking) {
                    if (television) Text("Choose album artwork", color = lime)
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 8.dp)) {
                        items(albums, key = { it.albumId }) { song ->
                            if (television) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Cover(session, song.albumId, Modifier.size(52.dp), saved, cacheOnly = saved != null)
                                    MusicRow(song.album.ifBlank { "Untitled album" }, song.artist, false) {
                                        preview { if (saved != null) saved.cover(song.albumId) else session.cover(song.albumId) }
                                    }
                                }
                            } else {
                                Surface(onClick = {
                                    preview { if (saved != null) saved.cover(song.albumId) else session.cover(song.albumId) }
                                }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                                    color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                    Row(Modifier.fillMaxWidth().padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Cover(session, song.albumId, Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)), saved, cacheOnly = saved != null)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(song.album.ifBlank { "Untitled album" }, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (song.artist.isNotBlank()) Text(song.artist, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val preview: @Composable (Modifier) -> Unit = { size ->
                        Box(size, contentAlignment = Alignment.Center) {
                            val photo = if (confirm == Publication.Remove) null else draft ?: local ?: sharedImage
                            val frame = if (television) Modifier.aspectRatio(1f)
                                else Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp))
                            if (photo != null) Image(photo.asImageBitmap(), "Playlist artwork", frame)
                            else CollectionCover(session, automatic.parts, frame, saved)
                        }
                    }
                    val actions: @Composable (Modifier) -> Unit = { size ->
                        Column(size.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            message?.let { Text(it, color = lettering) }
                            val action = confirm
                            val selected = draft
                            when {
                                checking || loading || saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                action != null -> {
                                    sharedImage?.let { image ->
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Image(image.asImageBitmap(), null, Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)))
                                            Text("Current DN artwork", color = muted)
                                        }
                                    }
                                    Text("Everyone who can open this playlist will see the change.", color = lettering)
                                    if (local != null) Text("This also removes your device override.", color = muted)
                                    if (television) {
                                        Key(if (action == Publication.Remove) "Remove DN artwork" else "Save to DN", true) { publish(action) }
                                        Key("Cancel") { confirm = null }
                                    } else {
                                        PrimaryButton(onClick = { publish(action) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                            Text(if (action == Publication.Remove) "Remove DN artwork" else "Save to DN", fontWeight = FontWeight.Bold)
                                        }
                                        SecondaryButton(onClick = { confirm = null }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            shape = RoundedCornerShape(12.dp)) { Text("Cancel") }
                                    }
                                }
                                else -> {
                                    if (online && remote == null) {
                                        if (television) Key("Reload DN artwork") { revision++ }
                                        else SecondaryButton(onClick = { revision++ }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            shape = RoundedCornerShape(12.dp)) { Text("Reload DN artwork") }
                                    }
                                    if (selected != null) {
                                        if (television) {
                                            if (key != null) Key("Save on this device", true) { device(selected) }
                                            if (remote?.owned == true) Key("Share on DN") { confirm = Publication.Replace }
                                            Key("Choose another") { draft = null }
                                        } else {
                                            if (key != null) PrimaryButton(onClick = { device(selected) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                                Text("Save on this device", fontWeight = FontWeight.Bold)
                                            }
                                            if (remote?.owned == true) SecondaryButton(onClick = { confirm = Publication.Replace },
                                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                                                Text("Share on DN")
                                            }
                                            TextButton(onClick = { draft = null }, modifier = Modifier.fillMaxWidth()) { Text("Choose another") }
                                        }
                                    } else {
                                        Text(when {
                                            local != null -> "Device artwork for this listener"
                                            remote?.custom == true -> "DN artwork"
                                            else -> "Automatic artwork"
                                        }, color = muted, style = MaterialTheme.typography.bodyMedium)
                                        if (television) {
                                            if (key != null || remote?.owned == true) {
                                                if (picker != null) Key("Choose photo") { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                                                if (albums.isNotEmpty()) Key("Choose album artwork") { picking = true }
                                            }
                                            if (local != null) {
                                                if (remote?.owned == true) Key("Share device artwork on DN") { draft = local }
                                                Key("Remove device artwork") { device(null) }
                                            } else if (sharedImage != null && key != null) {
                                                Key("Keep a device copy") { device(sharedImage) }
                                            }
                                            if (remote?.owned == true && remote?.custom == true)
                                                Key("Use automatic artwork on DN") { confirm = Publication.Remove }
                                        } else {
                                            if (key != null || remote?.owned == true) {
                                                if (picker != null) {
                                                    PrimaryButton(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                                        Icon(painterResource(R.drawable.oh_upload), null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text("Choose photo", fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                                if (albums.isNotEmpty()) {
                                                    SecondaryButton(onClick = { picking = true },
                                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                                                        Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text("Choose album artwork")
                                                    }
                                                }
                                            }
                                            if (local != null) {
                                                if (remote?.owned == true) {
                                                    SecondaryButton(onClick = { draft = local },
                                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                                                        Text("Share device artwork on DN")
                                                    }
                                                }
                                                TextButton(onClick = { device(null) }, modifier = Modifier.fillMaxWidth()) {
                                                    Text("Remove device artwork", color = MaterialTheme.colorScheme.error)
                                                }
                                            } else if (sharedImage != null && key != null) {
                                                SecondaryButton(onClick = { device(sharedImage) },
                                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                                                    Text("Keep a device copy")
                                                }
                                            }
                                            if (remote?.owned == true && remote?.custom == true) {
                                                TextButton(onClick = { confirm = Publication.Remove }, modifier = Modifier.fillMaxWidth()) {
                                                    Text("Use automatic artwork on DN", color = MaterialTheme.colorScheme.error)
                                                }
                                            }
                                        }
                                        if (remote?.owned != true) Text("Artwork changes stay on this device.", color = muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val actionHeight = maxHeight * 0.52f
                        if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            preview(Modifier.weight(1f).fillMaxHeight())
                            actions(Modifier.weight(1f))
                        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            preview(Modifier.weight(1f).fillMaxWidth())
                            actions(Modifier.fillMaxWidth().heightIn(max = actionHeight))
                        }
                    }
                }
            }
        }
    }
}
