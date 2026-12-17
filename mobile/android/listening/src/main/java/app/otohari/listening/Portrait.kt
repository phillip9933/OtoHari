package app.otohari.listening

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import app.otohari.playback.SavedMusic
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

internal val LocalPortraits = staticCompositionLocalOf<Portraits?> { null }

internal class Portraits(context: Context, val owner: String) {
    private val directory = File(context.noBackupFilesDir, "portraits")
    private val lock = Mutex()
    private val changes = mutableStateMapOf<String, Int>()
    // A shared playlist cover can be replaced without changing its URL.
    var sharedCoverRevision by mutableIntStateOf(0)
    fun revision(key: String?) = key?.let { changes[it] } ?: 0
    fun changed(key: String) { changes[key] = revision(key) + 1 }

    suspend fun read(key: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            try { AtomicFile(File(directory, key)).openRead().use(ArtistPortrait::read) }
            catch (_: java.io.IOException) { null }
            catch (_: IllegalArgumentException) { null }
        }
    }

    suspend fun save(key: String, image: Bitmap?) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(directory.isDirectory || directory.mkdirs())
                val file = AtomicFile(File(directory, key))
                if (image == null) {
                    file.delete()
                    check(!file.baseFile.exists())
                } else {
                    val out = file.startWrite()
                    try {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                        ensureActive()
                        file.finishWrite(out)
                    } catch (error: Throwable) {
                        file.failWrite(out)
                        throw error
                    }
                }
            }
        }
        changed(key)
    }
}

// Limit allocation before decoding. Normalize orientation and discard EXIF, including location.
internal fun portraitBitmap(data: ByteArray, square: Boolean = false): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    require(ArtistPortrait.valid(options.outWidth, options.outHeight))
    val side = maxOf(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (side >= ArtistPortrait.SIDE * 2 * options.inSampleSize) options.inSampleSize *= 2
    val decoded = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options))
    val orientation = runCatching {
        ExifInterface(data.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
    }.getOrDefault(1)
    val scale = minOf(1f, ArtistPortrait.SIDE.toFloat() / maxOf(decoded.width, decoded.height))
    val transform = Matrix().apply {
        setScale(scale, scale)
        when (orientation) {
            2 -> postScale(-1f, 1f)
            3 -> postRotate(180f)
            4 -> postScale(1f, -1f)
            5 -> { postRotate(90f); postScale(-1f, 1f) }
            6 -> postRotate(90f)
            7 -> { postRotate(90f); postScale(1f, -1f) }
            8 -> postRotate(-90f)
        }
    }
    val cropped = if (square) minOf(decoded.width, decoded.height) else null
    val w = cropped ?: decoded.width
    val h = cropped ?: decoded.height
    return Bitmap.createBitmap(decoded, (decoded.width - w) / 2, (decoded.height - h) / 2, w, h, transform, true)
}

@Composable
internal fun ArtistPicture(account: DroppedNeedle.Session, name: String, side: Dp, television: Boolean,
                           link: PortraitLink?, artist: Pin? = null, tile: String? = null,
                           saved: SavedMusic? = null, cachedAlbum: String? = null) {
    val store = LocalPortraits.current
    val key = remember(store, artist, tile) { ArtistPortrait.key(store?.owner, artist, tile) }
    var open by remember(account, artist, tile) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    Cover(account, cachedAlbum ?: artist?.id.orEmpty(), Modifier.size(side).onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(3.dp, lime, CircleShape) else Modifier)
        .semantics { contentDescription = "Photo of $name" }
        .clickable(onClickLabel = "View photo") { open = true }, downloads = saved, artist = artist, tile = tile, cacheOnly = saved != null)
    if (open) key(key) {
        PortraitViewer(account, name, artist, tile, link, television, store, key, saved, cachedAlbum) { open = false }
    }
}

@Composable
private fun PortraitViewer(account: DroppedNeedle.Session, name: String, artist: Pin?, tile: String?,
                           link: PortraitLink?, television: Boolean, store: Portraits?, key: String?,
                           saved: SavedMusic?, cachedAlbum: String?, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var custom by remember { mutableStateOf(false) }
    val revision = store?.revision(key)
    LaunchedEffect(key, revision) { custom = store != null && key != null && store.read(key) != null }
    fun close() {
        if (saving) return
        pending?.cancel()
        pending = null
        if (editing) { picture = null; message = null; editing = false } else dismiss()
    }
    fun preview(bytes: suspend () -> ByteArray) {
        if (pending != null || saving) return
        message = null
        pending = scope.launch {
            try {
                val image = withContext(Dispatchers.IO) { portraitBitmap(bytes()) }
                ensureActive()
                picture = image
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { message = "Couldn’t read the photo. Choose a still image up to 12 MiB and 20 megapixels." }
            finally { if (isActive) pending = null }
        }
    }
    fun save(image: Bitmap?) {
        if (store == null || key == null || saving || pending != null) return
        saving = true
        scope.launch {
            try {
                store.save(key, image)
                message = null
                picture = null
                editing = false
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { message = "Couldn’t save the photo on this device." }
            finally { saving = false }
        }
    }
    val picker = if (television) null else rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri?.scheme == "content" && editing) preview {
            requireNotNull(context.contentResolver.openInputStream(uri)).use(ArtistPortrait::read)
        }
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = ink) {
            Column(Modifier.padding(if (television) 36.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Key(if (editing) "Cancel" else "Close", click = ::close)
                }
                val frame = Modifier.fillMaxWidth().weight(1f)
                val draft = picture
                if (draft == null) Cover(account, cachedAlbum ?: artist?.id.orEmpty(), frame, saved, artist, tile,
                    cacheOnly = saved != null, portraitFull = true)
                else Image(draft.asImageBitmap(), "Preview", frame, contentScale = ContentScale.Fit)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.End) {
                    message?.let { Text(it, color = lettering) }
                    when {
                        saving || pending != null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        !editing -> if (key != null && (picker != null || link != null || custom)) Key("Edit photo") { editing = true }
                        draft != null -> FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Key("Choose another") { picture = null; message = null }
                            Key("Save on this device", true) { save(draft) }
                        }
                        else -> {
                            Text("Only for this listener on this device.", color = muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (picker != null) Key("Choose photo") { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                                if (link != null) Key("Preview Wikimedia photo") { preview { account.linkedPortrait(link) } }
                                if (custom) Key("Use original") { save(null) }
                            }
                        }
                    }
                }
            }
        }
    }
}
