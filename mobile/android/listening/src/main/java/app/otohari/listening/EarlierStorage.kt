package app.otohari.listening

import android.content.Context
import app.otohari.core.DroppedNeedle
import app.otohari.core.EarlierPlaybackOwner
import app.otohari.core.EarlierSignIn
import app.otohari.playback.PlaybackPreferences

/** Optional, local-only bridge. Never register the reader on TV or a separate phone release. */
internal class EarlierStorage(
    val description: String,
    val restoreSettings: suspend (Context, DroppedNeedle.Session, String?, PlaybackPreferences) -> Unit,
    val playlistPins: suspend (Context, EarlierPlaybackOwner) -> String?,
    val pins: suspend (Context, EarlierPlaybackOwner) -> String?,
    val home: suspend (Context, EarlierPlaybackOwner) -> String?,
    val library: suspend (Context, EarlierPlaybackOwner) -> String?,
    val discover: suspend (Context, EarlierPlaybackOwner) -> String?,
    val layouts: suspend (Context, EarlierPlaybackOwner, Boolean, Int) -> String,
    val queues: suspend (Context, EarlierPlaybackOwner, String) -> String
)

internal val Context.earlierStorage: EarlierStorage?
    get() = importer?.takeIf { EarlierSignIn.hasLegacyContainer(packageName) }
