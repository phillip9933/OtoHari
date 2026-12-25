package app.otohari.listening

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key as RemoteKey
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.roundToInt

private object BookletCache {
    private const val MAX_BYTES = 64L * 1024L * 1024L
    private const val MAX_FILES = 20

    private fun directory(context: Context): File = File(context.cacheDir, "booklets")

    private fun keyFile(context: Context, session: DroppedNeedle.Session, asset: BookletAsset): File {
        val key = "${session.offlineScope}\u0000${asset.id}\u0000${asset.path}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory(context), "$digest.pdf")
    }

    private fun isPdfFile(file: File): Boolean {
        if (!file.isFile || file.length() < 5L) return false
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(5)
                input.read(header) == 5 &&
                    header[0] == '%'.code.toByte() &&
                    header[1] == 'P'.code.toByte() &&
                    header[2] == 'D'.code.toByte() &&
                    header[3] == 'F'.code.toByte() &&
                    header[4] == '-'.code.toByte()
            }
        }.getOrDefault(false)
    }

    suspend fun getOrFetch(
        context: Context,
        session: DroppedNeedle.Session,
        asset: BookletAsset
    ): File = withContext(Dispatchers.IO) {
        val target = keyFile(context, session, asset)
        if (isPdfFile(target)) {
            target.setLastModified(System.currentTimeMillis())
            return@withContext target
        }
        val bytes = session.downloadBooklet(asset)
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Unable to prepare booklet cache")
        val tmp = File.createTempFile("booklet-", ".tmp", dir)
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            target.setLastModified(System.currentTimeMillis())
            trimCache(dir)
            target
        } finally {
            tmp.delete()
        }
    }

    private fun trimCache(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".pdf") }
            ?.sortedBy { it.lastModified() }
            ?.toMutableList() ?: return
        var total = files.sumOf { it.length() }
        while (files.size > MAX_FILES || total > MAX_BYTES) {
            val oldest = files.removeFirstOrNull() ?: break
            total -= oldest.length()
            oldest.delete()
        }
    }
}

private class BookletPdfDocument(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer
) {
    private val lock = Mutex()
    val pageCount: Int get() = renderer.pageCount

    suspend fun renderPage(index: Int, targetWidthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        lock.withLock {
            require(index in 0 until renderer.pageCount)
            renderer.openPage(index).use { page ->
                val width = targetWidthPx.coerceIn(480, 2200)
                val height = ((width.toFloat() / page.width.coerceAtLeast(1)) * page.height)
                    .roundToInt()
                    .coerceIn(1, 3200)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    AndroidCanvas(bitmap).drawColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    fun close() {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }
}

@Composable
internal fun TrackCreditsDialog(
    session: DroppedNeedle.Session,
    track: Track,
    fallbackInfo: TrackReport,
    television: Boolean,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    var retry by remember(track.id) { mutableIntStateOf(0) }
    var loading by remember(track.id, retry) { mutableStateOf(true) }
    var payload by remember(track.id, retry) { mutableStateOf(TrackCreditsPayload.Empty) }
    var activeBooklet by remember(track.id) { mutableStateOf<BookletAsset?>(null) }

    LaunchedEffect(session, track.id, session.offlineOnly, retry) {
        loading = true
        payload = try {
            session.trackCredits(track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            TrackCreditsPayload.Empty
        } finally {
            loading = false
        }
    }

    if (activeBooklet != null) {
        BookletViewerDialog(
            session = session,
            asset = activeBooklet!!,
            close = { activeBooklet = null }
        )
    }

    val body: @Composable ColumnScope.() -> Unit = {
        TrackCreditsContent(
            track = track,
            fallbackInfo = fallbackInfo,
            loading = loading,
            payload = payload,
            offline = session.offlineOnly,
            onOpenBooklet = { activeBooklet = it },
            onRetry = { retry++ }
        )
    }

    if (television) {
        val focus = remember { FocusRequester() }
        val scroll = rememberScrollState()
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Credits & liner notes") },
            text = { Column(Modifier.verticalScroll(scroll), content = body) },
            confirmButton = {
                val target = Modifier.focusProperties { canFocus = true }
                    .focusRequester(focus)
                    .onPreviewKeyEvent {
                        val direction = when (it.key) {
                            RemoteKey.DirectionDown -> 1
                            RemoteKey.DirectionUp -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (it.type == KeyEventType.KeyDown) scroll.dispatchRawDelta(direction * scroll.viewportSize * 0.7f)
                        true
                    }
                Box(target) { Key(language[InterfaceLabel.Close], click = close) }
                LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
            }
        )
    } else {
        val scroll = rememberScrollState()
        Dialog(onDismissRequest = close) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = panel,
                border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
            ) {
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 20.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Credits & liner notes",
                            Modifier.weight(1f),
                            color = lettering,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(onClick = close) {
                            Icon(
                                painterResource(R.drawable.oh_x),
                                contentDescription = language[InterfaceLabel.Close],
                                tint = muted
                            )
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(end = 8.dp).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = body
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackCreditsContent(
    track: Track,
    fallbackInfo: TrackReport,
    loading: Boolean,
    payload: TrackCreditsPayload,
    offline: Boolean,
    onOpenBooklet: (BookletAsset) -> Unit,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val grouped = remember(payload) { payload.groupedByRole() }
    var selectedRole by remember(payload) { mutableStateOf<CreditRole?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(track.title, color = lettering, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        val subtitle = listOfNotNull(
            fallbackInfo.artist ?: track.artist.takeIf { it.isNotBlank() },
            fallbackInfo.album ?: track.album.takeIf { it.isNotBlank() },
            fallbackInfo.year?.toString()
        ).joinToString(" · ")
        if (subtitle.isNotEmpty()) {
            Text(subtitle, color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (loading) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = lime)
            Text("Loading credits & booklets…", color = muted, style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    if (payload.booklets.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading("Digital booklets")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = phoneRaised,
                border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
            ) {
                Column {
                    payload.booklets.forEachIndexed { index, asset ->
                        if (index > 0) HorizontalDivider(color = muted.copy(alpha = 0.22f))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .let { base ->
                                    if (asset.isPdf) {
                                        base.clickable(role = Role.Button, onClickLabel = "Open ${asset.title}") {
                                            onOpenBooklet(asset)
                                        }
                                    } else base
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(18.dp), tint = lime)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    asset.title,
                                    color = lettering,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = buildList {
                                    add(if (asset.isPdf) "PDF booklet" else asset.mime)
                                    asset.bytes?.let { add(Formatter.formatFileSize(context, it)) }
                                }.joinToString(" · ")
                                Text(meta, color = muted, style = MaterialTheme.typography.labelSmall)
                            }
                            if (asset.isPdf) {
                                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(16.dp), tint = muted)
                            }
                        }
                    }
                }
            }
        }
    }

    if (payload.linerNotes.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading("Liner notes")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = phoneRaised,
                border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
            ) {
                SelectionContainer {
                    Text(
                        payload.linerNotes,
                        modifier = Modifier.padding(12.dp),
                        color = lettering,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 19.sp
                    )
                }
            }
        }
    }

    if (grouped.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Track credits")
            if (grouped.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedRole == null,
                        onClick = { selectedRole = null },
                        label = { Text("All (${payload.credits.size})") },
                        colors = phoneChipColors()
                    )
                    grouped.forEach { (role, entries) ->
                        FilterChip(
                            selected = selectedRole == role,
                            onClick = { selectedRole = if (selectedRole == role) null else role },
                            label = { Text("${role.label} (${entries.size})") },
                            colors = phoneChipColors()
                        )
                    }
                }
            }

            val visibleGroups = if (selectedRole != null) {
                grouped.filterKeys { it == selectedRole }
            } else {
                grouped
            }

            visibleGroups.forEach { (role, entries) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = lime.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, lime.copy(alpha = 0.45f))
                    ) {
                        Text(
                            role.label.uppercase(),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            color = lime,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = phoneRaised,
                        border = BorderStroke(1.dp, muted.copy(alpha = 0.22f))
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            entries.forEachIndexed { index, entry ->
                                if (index > 0) HorizontalDivider(color = muted.copy(alpha = 0.18f))
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        entry.name,
                                        Modifier.weight(1f),
                                        color = lettering,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (!entry.detail.isNullOrBlank()) {
                                        Text(
                                            entry.detail!!,
                                            color = muted,
                                            style = MaterialTheme.typography.bodySmall,
                                            textAlign = TextAlign.End
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val hasReleaseFacts = !payload.label.isNullOrBlank() || !payload.catalogNumber.isNullOrBlank() || !payload.copyright.isNullOrBlank()
    if (hasReleaseFacts) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Heading("Release")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = phoneRaised,
                border = BorderStroke(1.dp, muted.copy(alpha = 0.22f))
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    payload.label?.let { CreditFactRow("Label", it) }
                    payload.catalogNumber?.let { CreditFactRow("Catalog number", it) }
                    payload.copyright?.let { CreditFactRow("Copyright", it) }
                }
            }
        }
    }

    if (payload.isEmpty) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = phoneRaised,
            border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        offline -> "Extended credits and digital booklets are unavailable in offline mode."
                        !payload.supported -> "This DroppedNeedle server does not expose extended track credits or digital booklets yet."
                        else -> "No extended credits, liner notes, or digital booklets are attached to this track yet."
                    },
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
                if (!offline) {
                    SecondaryButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                        Text("Check again")
                    }
                }
            }
        }
    }
}

@Composable
private fun CreditFactRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(0.42f), color = muted, style = MaterialTheme.typography.bodySmall)
        Text(value, Modifier.weight(0.58f), color = lettering, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
    }
}

@Composable
internal fun BookletViewerDialog(
    session: DroppedNeedle.Session,
    asset: BookletAsset,
    close: () -> Unit
) {
    val context = LocalContext.current
    val language = LocalLanguage.current.active
    var retry by remember(asset.path) { mutableIntStateOf(0) }
    var loading by remember(asset.path, retry) { mutableStateOf(true) }
    var error by remember(asset.path, retry) { mutableStateOf<String?>(null) }
    var document by remember(asset.path, retry) { mutableStateOf<BookletPdfDocument?>(null) }
    var pageIndex by remember(asset.path, retry) { mutableIntStateOf(0) }
    var pageBitmap by remember(asset.path, retry) { mutableStateOf<Bitmap?>(null) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(asset.path, pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(asset.path, pageIndex) { mutableStateOf(Offset.Zero) }

    DisposableEffect(document) {
        val opened = document
        onDispose { opened?.close() }
    }

    LaunchedEffect(session, asset.path, retry) {
        loading = true
        error = null
        pageBitmap = null
        document?.close()
        document = null
        try {
            val file = BookletCache.getOrFetch(context, session, asset)
            val opened = withContext(Dispatchers.IO) {
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val renderer = PdfRenderer(pfd)
                    if (renderer.pageCount <= 0) {
                        renderer.close()
                        throw IOException("Booklet has no pages")
                    }
                    BookletPdfDocument(pfd, renderer)
                } catch (t: Throwable) {
                    runCatching { pfd.close() }
                    throw t
                }
            }
            pageIndex = 0
            document = opened
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message?.takeIf { it.isNotBlank() } ?: "Couldn’t open digital booklet."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(document, pageIndex, viewport.width) {
        val opened = document ?: return@LaunchedEffect
        val targetWidth = if (viewport.width > 0) (viewport.width * 1.5f).roundToInt() else 1440
        try {
            pageBitmap = opened.renderPage(pageIndex, targetWidth)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Couldn’t render booklet page ${pageIndex + 1}."
        }
    }

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(panel)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = close) {
                        Icon(
                            painterResource(R.drawable.oh_x),
                            contentDescription = language[InterfaceLabel.Close],
                            tint = lettering
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            asset.title,
                            color = lettering,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val count = document?.pageCount ?: 0
                        if (count > 0) {
                            Text(
                                "Page ${pageIndex + 1} of $count",
                                color = muted,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    if (scale > 1.05f) {
                        TextButton(onClick = { scale = 1f; offset = Offset.Zero }) {
                            Text("Reset zoom", color = lime)
                        }
                    }
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                        .onSizeChanged { viewport = it }
                        .pointerInput(pageIndex, document?.pageCount) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.25f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.25f
                                    }
                                }
                            )
                        }
                        .pointerInput(pageIndex, document?.pageCount) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                if (nextScale <= 1.01f) {
                                    offset = Offset.Zero
                                } else {
                                    val maxX = ((viewport.width * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                                    val maxY = ((viewport.height * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                                    offset = Offset(
                                        x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                        y = (offset.y + pan.y).coerceIn(-maxY, maxY)
                                    )
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        loading -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(color = lime)
                                Text("Opening booklet…", color = muted)
                            }
                        }
                        error != null -> {
                            Column(
                                Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(error!!, color = lettering, textAlign = TextAlign.Center)
                                PrimaryButton(onClick = { retry++ }) {
                                    Text(language[InterfaceLabel.Retry])
                                }
                            }
                        }
                        pageBitmap != null -> {
                            Image(
                                bitmap = pageBitmap!!.asImageBitmap(),
                                contentDescription = "${asset.title}, page ${pageIndex + 1}",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .graphicsLayer(
                                        scaleX = scale,
                                        scaleY = scale,
                                        translationX = offset.x,
                                        translationY = offset.y
                                    ),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }
                }

                val count = document?.pageCount ?: 0
                if (count > 0) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(panel)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SecondaryButton(
                            onClick = { if (pageIndex > 0) pageIndex-- },
                            enabled = pageIndex > 0
                        ) {
                            Icon(painterResource(R.drawable.oh_chevron_left), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Previous")
                        }
                        Text(
                            "${pageIndex + 1} / $count",
                            color = lettering,
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace
                        )
                        SecondaryButton(
                            onClick = { if (pageIndex < count - 1) pageIndex++ },
                            enabled = pageIndex < count - 1
                        ) {
                            Text("Next")
                            Spacer(Modifier.width(4.dp))
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}
