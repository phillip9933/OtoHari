package app.otohari.listening

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaDescription
import android.media.browse.MediaBrowser.MediaItem
import android.net.Uri
import android.os.Bundle
import androidx.media3.session.MediaConstants
import app.otohari.core.CarLayout
import app.otohari.core.QuickMusic
import app.otohari.core.QuickMusic.CarIcon
import app.otohari.core.QuickRow

private val QuickRow.carDrawable: Int
    get() = when (folder?.carIcon ?: CarIcon.Tracks) {
        CarIcon.Home -> R.drawable.oh_house
        CarIcon.Library -> R.drawable.oh_library_big
        CarIcon.Playlists -> R.drawable.oh_list_music
        CarIcon.Pinned -> R.drawable.oh_pin
        CarIcon.Discover -> R.drawable.oh_compass
        CarIcon.Queue -> R.drawable.oh_list_end
        CarIcon.Downloads -> R.drawable.oh_download
        CarIcon.Favorites -> R.drawable.oh_heart
        CarIcon.Recent -> R.drawable.oh_clock_arrow_left
        CarIcon.Albums -> R.drawable.oh_disc_3
        CarIcon.Artists -> R.drawable.oh_user_round
        CarIcon.Tracks -> R.drawable.oh_eighth_note
        CarIcon.Genres -> R.drawable.oh_tags
        CarIcon.Rated -> R.drawable.oh_star
        CarIcon.Shuffle -> R.drawable.oh_shuffle
        CarIcon.Mixes -> R.drawable.oh_audio_lines
        CarIcon.Radio -> R.drawable.oh_radio
        CarIcon.More -> R.drawable.oh_chevron_right
    }

private fun QuickMusic?.grid(layout: CarLayout) = layout.gridBrowse &&
    (this === QuickMusic.Lists || this === QuickMusic.Pins || this === QuickMusic.Discover)

// Navigation uses local, tintable vectors. Root IDs are tab positions, never artwork handles.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Context.carMediaItem(id: String, row: QuickRow, layout: CarLayout, parent: QuickMusic? = null): MediaItem {
    val extras = Bundle()
    if (row.folder != null) {
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            if (row.folder.grid(layout)) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
            else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
    }
    val icon = if (layout.showArtwork && row.hasCarArt) {
        CarArtworkProvider.uri(packageName, id)
    } else {
        if (row.folder != null) {
            extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                if (parent.grid(layout)) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_GRID_ITEM
                else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM)
        }
        Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE).authority(packageName)
            .appendPath("drawable").appendPath(resources.getResourceEntryName(row.carDrawable)).build()
    }
    val description = MediaDescription.Builder()
        .setMediaId(id).setTitle(row.title.take(256)).setSubtitle(row.detail.take(256))
        .setExtras(extras).setIconUri(icon).build()
    return MediaItem(description, if (row.folder != null) MediaItem.FLAG_BROWSABLE else MediaItem.FLAG_PLAYABLE)
}

// A cover advertised to Auto may still be unavailable on the road. Return a legible
// thumbnail for that live row instead of a broken content URI.
internal fun Context.carPlaceholder(row: QuickRow): Bitmap {
    val tile = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
    tile.eraseColor(Color.rgb(31, 41, 35))
    requireNotNull(getDrawable(row.carDrawable)).mutate().apply {
        setTint(Color.WHITE)
        setBounds(36, 36, 124, 124)
        draw(Canvas(tile))
    }
    return tile
}
