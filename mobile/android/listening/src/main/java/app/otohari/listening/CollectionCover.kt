package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import app.otohari.core.Kind
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.otohari.core.Pin
import app.otohari.core.PlaylistArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.otohari.core.DroppedNeedle

/** One jacket, two vertical crops, or a tiled square with a full-width last row. */
@Composable
internal fun CollectionCover(session: DroppedNeedle.Session, parts: List<String>, modifier: Modifier,
                             cacheOnly: app.otohari.playback.SavedMusic? = null, pin: Pin? = null,
                             placeholder: (@Composable () -> Unit)? = null) {
    val store = LocalPortraits.current
    val key = remember(store, pin) { PlaylistArtwork.key(store?.owner, pin) }
    val revision = store?.revision(key)
    if (key != null && store != null) {
        var ready by remember(key, revision) { mutableStateOf(false) }
        var image by remember(key, revision) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(key, revision) {
            image = store.read(key)?.let { bytes ->
                withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024) null else {
                        bounds.inJustDecodeBounds = false
                        bounds.inSampleSize = if (bounds.outWidth >= 768) 2 else 1
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    }
                }
            }
            ready = true
        }
        if (!ready) { Spacer(modifier); return }
        image?.let {
            Image(it.asImageBitmap(), null, modifier.clip(RoundedCornerShape(14)), contentScale = ContentScale.Crop)
            return
        }
    }
    if (parts.isEmpty()) {
        if (placeholder != null) placeholder()
        else if (pin != null) {
            val glyph = when (pin.kind) {
                Kind.Radio -> R.drawable.oh_radio
                Kind.CustomMix -> R.drawable.oh_shuffle
                Kind.Mix -> R.drawable.oh_audio_lines
                Kind.Genre -> R.drawable.oh_tags
                Kind.Playlist, Kind.Smart, Kind.LocalSmart -> R.drawable.oh_list_music
                else -> R.drawable.oh_eighth_note
            }
            Box(modifier.clip(RoundedCornerShape(14)).background(panel)
                .background(Brush.linearGradient(listOf(lime.copy(alpha = .18f), lime.copy(alpha = .02f)))),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(glyph), null, Modifier.fillMaxSize(.46f), tint = lime)
            }
        }
        return
    }
    Column(modifier.clip(RoundedCornerShape(14))) {
        for (row in parts.take(4).chunked(2)) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                for (part in row) {
                    val album = if (cacheOnly != null && part.startsWith("album:")) part.removePrefix("album:") else ""
                    Cover(session, album, Modifier.weight(1f).fillMaxHeight(), cacheOnly, tile = part, cacheOnly = cacheOnly != null)
                }
            }
        }
    }
}
