package app.otohari.playback

import android.app.Activity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.otohari.core.SavedTrack
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request

/** Only the phone installs a sender. TV continues to use its own audio output. */
interface SpeakerHost {
    fun speakers(local: Player, client: OkHttpClient, media: (MediaItem) -> SpeakerMedia?): SpeakerRoute
}

// Requests never enter Compose state, the queue snapshot or the receiver's metadata.
class SpeakerMedia(
    val selected: Request, val original: Request,
    private val quality: app.otohari.core.StreamQuality, private val wifi: Boolean?,
    val downloaded: () -> SavedTrack?
) {
    fun report(mime: String, saved: SavedTrack?, declined: Boolean, ranges: String?): StreamInfo {
        if (saved != null) return StreamInfo(saved.playbackSource, mime)
        val converted = selected.url != original.url && ranges?.trim().equals("none", ignoreCase = true)
        val response = StreamDelivery.opened(quality, wifi, converted, declined,
            ranges?.trim().equals("bytes", ignoreCase = true))
        return StreamInfo("Network stream", mime, response)
    }
}

data class SpeakerChoice(val key: String, val name: String, val kind: String)
data class SpeakerRoom(val key: String, val name: String, val group: String?, val groupName: String,
                       val members: Int, val leaders: Set<String>, val volume: Int?)

interface SpeakerRooms {
    suspend fun list(): List<SpeakerRoom>
    suspend fun volume(room: SpeakerRoom, percent: Int)
    suspend fun group(room: SpeakerRoom, leader: SpeakerRoom?)
}

data class SpeakerState(
    val destination: String? = null, val generation: Int = 0, val volume: Int? = null,
    val muted: Boolean = false, val choices: List<SpeakerChoice> = emptyList(),
    val hidden: List<SpeakerChoice> = emptyList(),
    val scanning: Boolean = false, val connecting: Boolean = false,
    val confirmGroup: String? = null, val message: String? = null, val connectingName: String? = null
)

interface SpeakerRoute {
    val player: Player
    val state: StateFlow<SpeakerState>
    val connected: Boolean
    val sonos: Boolean
    val duration: Long
    val streamInfo: StreamInfo? get() = null
    var onAdvance: ((repeatSame: Boolean) -> Unit)?
    fun scan(activity: Activity)
    fun select(activity: Activity, key: String)
    fun confirm()
    fun hidden(choice: SpeakerChoice, hide: Boolean)
    suspend fun roomControls(): SpeakerRooms
    fun dismiss()
    fun disconnect()
    fun pauseAtEnd(enabled: Boolean)
    fun close()
}
