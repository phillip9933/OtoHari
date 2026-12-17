package app.otohari.listening

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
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
        Surface(Modifier.fillMaxSize(), color = ink) {
            Column(Modifier.padding(if (television) 32.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(remote?.pin?.title ?: pin.title, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!saving) Key(if (confirm != null || picking || draft != null) "Back" else "Close", click = ::back)
                }
                if (picking) {
                    Text("Choose album artwork", color = lime)
                    LazyColumn(Modifier.weight(1f)) {
                        items(albums, key = { it.albumId }) { song ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Cover(session, song.albumId, Modifier.size(52.dp), saved, cacheOnly = saved != null)
                                MusicRow(song.album.ifBlank { "Untitled album" }, song.artist, false) {
                                    preview { if (saved != null) saved.cover(song.albumId) else session.cover(song.albumId) }
                                }
                            }
                        }
                    }
                } else {
                    val preview: @Composable (Modifier) -> Unit = { size ->
                        Box(size, contentAlignment = Alignment.Center) {
                            val photo = if (confirm == Publication.Remove) null else draft ?: local ?: sharedImage
                            if (photo != null) Image(photo.asImageBitmap(), "Playlist artwork", Modifier.aspectRatio(1f))
                            else CollectionCover(session, automatic.parts, Modifier.aspectRatio(1f), saved)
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
                                            Image(image.asImageBitmap(), null, Modifier.size(60.dp))
                                            Text("Current DN artwork", color = muted)
                                        }
                                    }
                                    Text("Everyone who can open this playlist will see the change.", color = lettering)
                                    if (local != null) Text("This also removes your device override.", color = muted)
                                    Key(if (action == Publication.Remove) "Remove DN artwork" else "Save to DN", true) { publish(action) }
                                    Key("Cancel") { confirm = null }
                                }
                                else -> {
                                    if (online && remote == null) Key("Reload DN artwork") { revision++ }
                                    if (selected != null) {
                                        if (key != null) Key("Save on this device", true) { device(selected) }
                                        if (remote?.owned == true) Key("Share on DN") { confirm = Publication.Replace }
                                        Key("Choose another") { draft = null }
                                    } else {
                                        Text(when {
                                            local != null -> "Device artwork for this listener"
                                            remote?.custom == true -> "DN artwork"
                                            else -> "Automatic artwork"
                                        }, color = muted)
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
                                        if (remote?.owned != true) Text("Artwork changes stay on this device.", color = muted)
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
