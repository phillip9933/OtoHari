package app.otohari.listening

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.otohari.playback.PlaybackPreferences
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// The only endpoint and byte ranges come from this build, never a shared layout.
// Read exactly the pinned length and reject both truncated and oversized responses.
internal fun InputStream.checkedArt(size: Int, sha: String, active: () -> Unit): ByteArray {
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        active()
        val length = read(bytes, offset, minOf(size - offset, 65536))
        check(length > 0)
        offset += length
    }
    check(read() == -1)
    check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == sha)
    return bytes
}

private object PlayerArt {
    // Enable only after this build's pinned package is available on Community.
    const val published = false
    val installed = MutableStateFlow<Boolean?>(null)
    private val guard = Mutex()
    private fun store(context: Context) = AtomicFile(File(context.noBackupFilesDir, "community-player.ohart"))

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        guard.withLock {
            if (installed.value != null) return@withLock
            val file = store(context)
            val job = currentCoroutineContext()
            installed.value = try {
                file.openRead().use { it.checkedArt(FinishIndex.size, FinishIndex.sha) { job.ensureActive() } }
                true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        }
    }

    suspend fun change(context: Context, remove: Boolean, prefs: PlaybackPreferences) = withContext(Dispatchers.IO) {
        guard.withLock {
            val file = store(context)
            if (remove) {
                file.delete()
                check(!file.baseFile.exists())
            } else {
                val job = currentCoroutineContext()
                fun checkActive() { job.ensureActive(); check(!prefs.offlineOnly.value) }
                checkActive()
                val request = URL(FinishIndex.url).openConnection() as HttpURLConnection
                val bytes = try {
                    request.instanceFollowRedirects = false
                    request.useCaches = false
                    request.connectTimeout = 10000
                    request.readTimeout = 20000
                    request.setRequestProperty("Accept-Encoding", "identity")
                    check(request.responseCode == 200)
                    check(request.contentLengthLong in listOf(-1L, FinishIndex.size.toLong()))
                    request.inputStream.use { it.checkedArt(FinishIndex.size, FinishIndex.sha, ::checkActive) }
                } finally { request.disconnect() }
                checkActive()
                val output = file.startWrite()
                try {
                    output.write(bytes)
                    checkActive()
                    file.finishWrite(output)
                } catch (e: Throwable) { file.failWrite(output); throw e }
            }
            installed.value = !remove
        }
    }

    suspend fun load(context: Context, id: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val (start, length) = FinishIndex.slots[id] ?: return@withContext null
        try {
            val data = ByteArray(length)
            RandomAccessFile(store(context).baseFile, "r").use { it.seek(start.toLong()); it.readFully(data) }
            BitmapFactory.decodeByteArray(data, 0, length)?.asImageBitmap()
        } catch (_: java.io.IOException) { null }
    }
}

@Composable private fun optionalArt(id: Int): ImageBitmap? {
    if (id !in FinishIndex.slots) return null
    val context = LocalContext.current.applicationContext
    val ready by PlayerArt.installed.collectAsState()
    if (ready == null) LaunchedEffect(context) { PlayerArt.refresh(context) }
    if (ready != true) return null
    return key(id) { produceState<ImageBitmap?>(null, id) { value = PlayerArt.load(context, id) }.value }
}

@Composable internal fun finishBitmap(id: Int): ImageBitmap =
    optionalArt(id) ?: ImageBitmap.imageResource(id)

@Composable internal fun finishPainter(id: Int): Painter {
    val image = optionalArt(id) ?: return painterResource(id)
    return remember(image) { BitmapPainter(image) }
}

@Composable internal fun FinishDownload(prefs: PlaybackPreferences) {
    val context = LocalContext.current.applicationContext
    val offline by prefs.offlineOnly.collectAsState()
    val installed by PlayerArt.installed.collectAsState()
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(context) { PlayerArt.refresh(context) }
    LaunchedEffect(offline) { if (offline && installed == false) job?.cancel() }
    val has = installed == true
    if (!PlayerArt.published && !has) return
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("HD player artwork", color = lettering, style = MaterialTheme.typography.titleSmall)
            Text(when {
                job != null -> "Updating artwork…"
                failed -> "Couldn't update artwork. Your layouts are safe."
                has -> "Available offline · 9.2 MB"
                offline -> "Compact artwork · Offline"
                else -> "Optional · 9.2 MB from Community"
            }, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        SecondaryButton(enabled = installed != null && (!offline || has), onClick = {
            if (job != null) job?.cancel() else {
                failed = false
                job = scope.launch {
                    try { PlayerArt.change(context, has, prefs) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                    finally { job = null }
                }
            }
        }) { Text(if (job != null) "Cancel" else if (has) "Remove" else if (failed) "Retry" else "Download") }
    }
}
