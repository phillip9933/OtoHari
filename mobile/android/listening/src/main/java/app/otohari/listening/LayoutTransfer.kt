package app.otohari.listening

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EditorBack(label: String, television: Boolean, back: () -> Unit) {
    if (television) Key(label, click = back)
    else androidx.compose.material3.IconButton(onClick = back) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_arrow_left),
            label, Modifier.size(23.dp), tint = lettering)
    }
}

@Composable
internal fun LayoutTransfer(grid: PlayerGrid, television: Boolean, close: () -> Unit, load: (PlayerGrid) -> Unit) {
    var input by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<PlayerGrid?>(null) }
    var error by remember { mutableStateOf("") }
    var showCode by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val code = remember(grid) { PlayerLayoutCode.encode(grid) }
    fun review(value: String?) {
        parsed = value?.let(PlayerLayoutCode::read)
        error = if (parsed == null) "Use a single supported OtoHari layout or QR code. The draft is unchanged." else ""
    }
    fun share(text: String) {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try { context.startActivity(Intent.createChooser(intent, "Share layout")) }
        catch (_: android.content.ActivityNotFoundException) { error = "No sharing app available." }
    }
    if (showCode && code != null) {
        androidx.activity.compose.BackHandler { showCode = false }
        val image by produceState<Bitmap?>(null, code) {
            value = withContext(Dispatchers.Default) { runCatching { renderCode(code) }.getOrNull() }
            if (value == null) { error = "Unable to display QR code."; showCode = false }
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            EditorBack("Back to sharing", television) { showCode = false }
            if (!television && image != null) ShareImage("Share QR image") { renderCode(code) }
            image?.let { Image(it.asImageBitmap(), "Player layout QR code",
                Modifier.weight(1f).fillMaxWidth().padding(12.dp), filterQuality = FilterQuality.None) }
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (television) {
            EditorBack("Back to editing", true, close)
            Heading("Share draft")
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EditorBack("Back to editing", false, close)
                Text("Share & import layout", Modifier.weight(1f).semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
        if (grid.usesStudio) Text("Layout v6 requires the updated Android player or Community editor. Older builds and iOS cannot open this file yet.", color = muted)
        if (television) {
            if (grid.hasDeviceAppearance) Text("Deck and tape colors and the knob-only option stay on this device when sharing a file or QR code.", color = muted)
            Text("Includes layout settings and custom text.", color = muted)
            if (code != null) Key("Show QR code") { showCode = true }
            else Text("This layout is too large for one QR code.", color = muted)
            Heading("Import layout")
            Text("Paste a code using your phone’s TV remote keyboard.", color = muted)
        } else {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Heading("Share draft")
                    if (grid.hasDeviceAppearance) Text("Deck and tape colors and the knob-only option stay on this device when sharing a file or QR code.",
                        color = muted, style = MaterialTheme.typography.bodySmall)
                    Text("Includes layout settings and custom text.", color = muted, style = MaterialTheme.typography.bodySmall)
                    if (code != null) {
                        PrimaryButton(onClick = { showCode = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("Show QR code", fontWeight = FontWeight.Bold)
                        }
                        SecondaryButton(onClick = { share(code) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)) { Text("Share layout code") }
                    } else Text("This layout is too large for one QR code.", color = muted)
                    SecondaryButton(onClick = { share(grid.encode()) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)) { Text("Share layout text") }
                    LayoutFiles(grid, { input = ""; review(it) }, { error = it; parsed = null })
                }
            }
        }
        OutlinedTextField(input, {
            parsed = null
            if (it.length <= 65536 && it.toByteArray().size <= 65536) {
                input = it
                error = ""
            } else { error = "Use a layout up to 64 KiB."; input = "" }
        }, label = { Text("Paste layout code or JSON") }, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(), minLines = 1, maxLines = 4)
        if (input.isNotBlank()) {
            if (television) Key("Review layout") { review(input) }
            else SecondaryButton(onClick = { review(input) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)) { Text("Review layout") }
        }
        if (error.isNotBlank()) Text(error, color = warning)
        parsed?.let { layout ->
            if (television) {
                Text(layout.tiles.joinToString(" · ") { it.editorTitle })
                if (layout.item(PlayerField.Timeline)?.timeline?.style == SeekStyle.Waveform)
                    Text("Song waveform can use extra data for streamed tracks.", color = muted)
                layout.tiles.filter { it.field == PlayerField.Text }.forEach { Text(it.template, color = muted) }
                Key("Load into draft") { load(layout) }
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, lime.copy(alpha = .55f))) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(layout.tiles.joinToString(" · ") { it.editorTitle }, color = lettering, fontWeight = FontWeight.Medium)
                        if (layout.item(PlayerField.Timeline)?.timeline?.style == SeekStyle.Waveform)
                            Text("Song waveform can use extra data for streamed tracks.", color = muted, style = MaterialTheme.typography.bodySmall)
                        layout.tiles.filter { it.field == PlayerField.Text }.forEach { Text(it.template, color = muted, style = MaterialTheme.typography.bodySmall) }
                        PrimaryButton(onClick = { load(layout) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("Load into draft", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutFiles(grid: PlayerGrid, review: (String) -> Unit, error: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    require(uri.scheme == "content")
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(grid.encode().encodeToByteArray()) }
                }.isSuccess
            }
            if (!saved) error("Could not save the layout.")
        }
    }
    SecondaryButton(onClick = {
        try { save.launch("OtoHari-layout.json") }
        catch (_: android.content.ActivityNotFoundException) { error("No file picker available.") }
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
        Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Save draft as file")
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = muted.copy(alpha = .25f))
    Heading("Import layout")
    OpenLayout("OTOHARI1:", review, error)
}

@Composable
private fun OpenLayout(prefix: String, review: (String) -> Unit, error: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val latestReview by rememberUpdatedState(review)
    var busy by remember { mutableStateOf(false) }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) { runCatching { readLayout(resolver, uri, prefix) }.getOrNull() }
            busy = false
            if (result == null) error("Choose a layout file or a clear PNG or JPEG with the entire QR code.")
            else latestReview(result)
        }
    }
    if (busy) Text("Reading layout…", color = muted) else {
        SecondaryButton(onClick = {
            try { select.launch(arrayOf("application/json", "text/plain", "image/png", "image/jpeg")) }
            catch (_: android.content.ActivityNotFoundException) { error("No file picker available.") }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
            Icon(painterResource(R.drawable.oh_upload), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Open layout file or QR image")
        }
    }
}

fun readQrImage(resolver: ContentResolver, uri: Uri): String = readLayout(resolver, uri, "", imageOnly = true)

private fun readLayout(resolver: ContentResolver, uri: Uri, prefix: String, imageOnly: Boolean = false): String {
    require(uri.scheme == "content")
    val image = resolver.getType(uri) in setOf("image/png", "image/jpeg")
    require(!imageOnly || image)
    val limit = if (image) 12 * 1024 * 1024 else 65536
    val bytes = checkNotNull(resolver.openInputStream(uri)).use { file ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = file.read(buffer)
            if (n < 0) break
            require(n > 0 && output.size() + n <= limit)
            output.write(buffer, 0, n)
        }
        output.toByteArray()
    }
    if (!image) return bytes.decodeToString(throwOnInvalidSequence = true)
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    require(opts.outMimeType in setOf("image/png", "image/jpeg"))
    require(opts.outWidth in 1..10000 && opts.outHeight in 1..10000 && opts.outWidth * opts.outHeight <= 40000000)
    opts.inJustDecodeBounds = false
    opts.inSampleSize = 1
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2048) opts.inSampleSize *= 2
    val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts))
    try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return LayoutBarcode.read(bitmap.width, bitmap.height, pixels, prefix)
    } finally {
        bitmap.recycle()
    }
}

internal fun renderCode(code: String): Bitmap {
    return Bitmap.createBitmap(LayoutBarcode.render(code), LayoutBarcode.size, LayoutBarcode.size, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun HomeLayoutTransfer(code: String, television: Boolean, review: (String) -> Unit) {
    var showing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    Key("Show Home QR code") { showing = true }
    if (!television) {
        OpenLayout(HomeSetup.QR_PREFIX, { error = ""; review(it.trim()) }, { review(""); error = it })
    }
    if (error.isNotBlank()) Text(error, color = warning)
    if (showing) androidx.compose.ui.window.Dialog(onDismissRequest = { showing = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val image by produceState<Bitmap?>(null, code) {
            value = withContext(Dispatchers.Default) { runCatching { renderCode(HomeSetup.QR_PREFIX + code) }.getOrNull() }
            if (value == null) { error = "Unable to display QR code."; showing = false }
        }
        androidx.compose.material3.Surface {
            Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Key("Back to Home layout") { showing = false }
                image?.let { bitmap ->
                    Image(bitmap.asImageBitmap(), "Home layout QR code", Modifier.weight(1f).fillMaxWidth(),
                        filterQuality = FilterQuality.None)
                    if (!television) ShareImage("Share Home QR image") { renderCode(HomeSetup.QR_PREFIX + code) }
                }
            }
        }
    }
}
