package app.otohari.listening

import android.graphics.Bitmap
import androidx.core.graphics.scale
import androidx.compose.runtime.*
import app.otohari.core.PlayerFinish
import app.otohari.core.ArtworkScope
import app.otohari.core.ArtworkTheme
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalCoverAlbum = compositionLocalOf { "" }
internal val LocalCoverPlayer = staticCompositionLocalOf<LibraryPlayer?> { null }
internal val LocalPlayerBackground = compositionLocalOf { false }
internal data class ArtworkSurface(val album: String = "", val player: Boolean = false, val queue: Boolean = false,
                                   val finish: PlayerFinish = PlayerFinish.Theme, val immersive: Boolean = false,
                                   val fullscreenFireplace: Boolean = false, val landscapeSkin: Boolean = false)
internal class AlbumColors(val theme: ArtworkTheme, val blur: Bitmap)

@Composable
internal fun currentTheme(player: LibraryPlayer?, surface: ArtworkSurface, scope: ArtworkScope, foreground: Boolean): AlbumColors? {
    if (player == null || surface.album.isBlank() || !scope.active(surface.player, surface.queue)) return null
    val id = surface.album
    var result by remember(player, id) { mutableStateOf<AlbumColors?>(null) }
    LaunchedEffect(player, id, foreground) {
        if (!foreground || result != null) return@LaunchedEffect
        try {
            val cover = player.currentArtwork(id) ?: return@LaunchedEffect
            val colors = withContext(Dispatchers.Default) {
                val side = ArtworkTheme.SAMPLE
                val small = cover.scale(side, side)
                val pixels = IntArray(side * side)
                small.getPixels(pixels, 0, side, 0, 0, side, side)
                val theme = ArtworkTheme.sample(pixels) ?: return@withContext null
                AlbumColors(theme, Bitmap.createBitmap(theme.backdrop, ArtworkTheme.SIDE, ArtworkTheme.SIDE, Bitmap.Config.ARGB_8888))
            }
            if (player.current?.artworkId == id) result = colors
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep the listener's base theme when the cover cannot be sampled. */ }
    }
    return result
}
