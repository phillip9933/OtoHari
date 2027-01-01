package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Compact queue entry synchronized between the phone playback service and Wear OS companion.
 */
data class WearQueueItem(
    val id: String,
    val index: Int,
    val title: String,
    val artist: String,
    val isCurrent: Boolean = false,
) {
    fun sanitized(): WearQueueItem = copy(
        id = WearCodec.sanitizeId(id),
        index = index.coerceAtLeast(0),
        title = WearCodec.sanitizeText(title),
        artist = WearCodec.sanitizeText(artist),
    )
}

/**
 * Bounded, self-contained playback snapshot sent from phone to Wear OS.
 * Ratings are clamped to 0..5 and the queue slice is bounded to [MAX_QUEUE_ITEMS].
 */
class WearPlaybackSnapshot(
    trackId: String = "",
    title: String = "",
    artist: String = "",
    album: String = "",
    val isPlaying: Boolean = false,
    positionMs: Long = 0L,
    durationMs: Long = 0L,
    val isFavorite: Boolean = false,
    rating: Int = 0,
    guestDj: String = GuestDJMode.Off.key,
    val canPrevious: Boolean = false,
    val canNext: Boolean = false,
    queue: List<WearQueueItem> = emptyList(),
    updatedAtMs: Long = 0L,
) {
    val trackId: String = WearCodec.sanitizeId(trackId)
    val title: String = WearCodec.sanitizeText(title)
    val artist: String = WearCodec.sanitizeText(artist)
    val album: String = WearCodec.sanitizeText(album)
    val positionMs: Long = positionMs.coerceAtLeast(0L)
    val durationMs: Long = durationMs.coerceAtLeast(0L)
    val rating: Int = rating.coerceIn(0, 5)
    val guestDj: String = GuestDJMode.restore(guestDj).key
    val queue: List<WearQueueItem> = queue.take(MAX_QUEUE_ITEMS).map { it.sanitized() }
    val updatedAtMs: Long = updatedAtMs.coerceAtLeast(0L)

    /**
     * Projects the current playback position at [nowMs] using [positionMs] and [updatedAtMs]
     * while playing, clamped to `0..durationMs` when [durationMs] is positive.
     */
    fun projectedPositionMs(nowMs: Long = System.currentTimeMillis()): Long {
        val raw = if (isPlaying && updatedAtMs > 0L && nowMs > updatedAtMs) {
            positionMs + (nowMs - updatedAtMs)
        } else {
            positionMs
        }
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }

    /** Normalized playback progress in `0f..1f` at [nowMs]. */
    fun progress(nowMs: Long = System.currentTimeMillis()): Float {
        if (durationMs <= 0L) return 0f
        return (projectedPositionMs(nowMs).toDouble() / durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun copy(
        trackId: String = this.trackId,
        title: String = this.title,
        artist: String = this.artist,
        album: String = this.album,
        isPlaying: Boolean = this.isPlaying,
        positionMs: Long = this.positionMs,
        durationMs: Long = this.durationMs,
        isFavorite: Boolean = this.isFavorite,
        rating: Int = this.rating,
        guestDj: String = this.guestDj,
        canPrevious: Boolean = this.canPrevious,
        canNext: Boolean = this.canNext,
        queue: List<WearQueueItem> = this.queue,
        updatedAtMs: Long = this.updatedAtMs,
    ): WearPlaybackSnapshot = WearPlaybackSnapshot(
        trackId = trackId,
        title = title,
        artist = artist,
        album = album,
        isPlaying = isPlaying,
        positionMs = positionMs,
        durationMs = durationMs,
        isFavorite = isFavorite,
        rating = rating,
        guestDj = guestDj,
        canPrevious = canPrevious,
        canNext = canNext,
        queue = queue,
        updatedAtMs = updatedAtMs,
    )

    /** Compares playback state while ignoring wall-clock [updatedAtMs]. */
    fun sameStateAs(other: WearPlaybackSnapshot): Boolean =
        trackId == other.trackId &&
            title == other.title &&
            artist == other.artist &&
            album == other.album &&
            isPlaying == other.isPlaying &&
            positionMs == other.positionMs &&
            durationMs == other.durationMs &&
            isFavorite == other.isFavorite &&
            rating == other.rating &&
            guestDj == other.guestDj &&
            canPrevious == other.canPrevious &&
            canNext == other.canNext &&
            queue == other.queue

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WearPlaybackSnapshot) return false
        return sameStateAs(other) && updatedAtMs == other.updatedAtMs
    }

    override fun hashCode(): Int {
        var result = trackId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + artist.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + isPlaying.hashCode()
        result = 31 * result + positionMs.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + isFavorite.hashCode()
        result = 31 * result + rating
        result = 31 * result + guestDj.hashCode()
        result = 31 * result + canPrevious.hashCode()
        result = 31 * result + canNext.hashCode()
        result = 31 * result + queue.hashCode()
        result = 31 * result + updatedAtMs.hashCode()
        return result
    }

    override fun toString(): String =
        "WearPlaybackSnapshot(trackId=$trackId, title=$title, isPlaying=$isPlaying, " +
            "positionMs=$positionMs, durationMs=$durationMs, rating=$rating, " +
            "guestDj=$guestDj, queueSize=${queue.size})"

    companion object {
        const val MAX_QUEUE_ITEMS = 25
        const val MAX_TEXT_LENGTH = 160
        const val MAX_ID_LENGTH = 128
        val Empty = WearPlaybackSnapshot()
    }
}

/**
 * Remote control commands sent from the Wear OS companion to the phone playback bridge.
 */
sealed interface WearCommand {
    data object PlayPause : WearCommand
    data object Next : WearCommand
    data object Previous : WearCommand
    data object ToggleFavorite : WearCommand
    data class SetRating(val stars: Int) : WearCommand
    data object StartRadio : WearCommand
    data class SetGuestDj(val modeKey: String) : WearCommand
    data class JumpToQueueIndex(val index: Int) : WearCommand
    data object RequestSync : WearCommand
}

/** Listener invoked when a raw command JSON payload arrives from a connected watch. */
fun interface WearCommandListener {
    fun onCommand(json: String)
}

/** Reply only to the requesting node, even when other watches are viewing playback. */
fun interface WearLibraryListener {
    fun onRequest(node: String, command: String, reply: (String) -> Unit)
}

/**
 * Transport abstraction decoupling OtoHari's Wear protocol from Google Play Services DataLayer
 * (`MessageClient` / `DataClient`) so protocol, bridge, and UI remain testable offline.
 */
interface WearTransport {
    fun publishSnapshot(json: String)
    fun setCommandListener(listener: WearCommandListener?)
    fun setLibraryListener(listener: WearLibraryListener?) = Unit
}

/** Default transport used when no Wear DataLayer adapter is attached. */
object NoOpWearTransport : WearTransport {
    override fun publishSnapshot(json: String) = Unit
    override fun setCommandListener(listener: WearCommandListener?) = Unit
}

/**
 * Strict JSON encoder/decoder for Wear OS snapshots and commands.
 */
object WearCodec {
    const val SCHEMA_VERSION = 1
    const val SNAPSHOT_PATH = "/otohari/wear/snapshot"
    const val COMMAND_PATH = "/otohari/wear/command"
    const val MAX_SNAPSHOT_CHARS = 65_536
    const val MAX_COMMAND_CHARS = 4_096
    private const val MAX_QUEUE_INDEX = 100_000

    private val controlChars = Regex("[\\u0000-\\u001F\\u007F]")
    private val whitespace = Regex("\\s+")

    fun sanitizeText(value: String?, maxLength: Int = WearPlaybackSnapshot.MAX_TEXT_LENGTH): String {
        if (value.isNullOrEmpty() || maxLength <= 0) return ""
        val cleaned = value
            .replace(controlChars, " ")
            .replace(whitespace, " ")
            .trim()
        return if (cleaned.length <= maxLength) cleaned else cleaned.take(maxLength)
    }

    fun sanitizeId(value: String?, maxLength: Int = WearPlaybackSnapshot.MAX_ID_LENGTH): String {
        if (value.isNullOrEmpty() || maxLength <= 0) return ""
        val cleaned = value
            .replace(controlChars, "")
            .trim()
        return if (cleaned.length <= maxLength) cleaned else cleaned.take(maxLength)
    }

    fun encodeSnapshot(snapshot: WearPlaybackSnapshot): String {
        val queueArray = JSONArray()
        snapshot.queue.take(WearPlaybackSnapshot.MAX_QUEUE_ITEMS).forEach { rawItem ->
            val item = rawItem.sanitized()
            queueArray.put(
                JSONObject()
                    .put("id", item.id)
                    .put("index", item.index)
                    .put("title", item.title)
                    .put("artist", item.artist)
                    .put("isCurrent", item.isCurrent)
            )
        }
        return JSONObject()
            .put("version", SCHEMA_VERSION)
            .put("trackId", snapshot.trackId)
            .put("title", snapshot.title)
            .put("artist", snapshot.artist)
            .put("album", snapshot.album)
            .put("isPlaying", snapshot.isPlaying)
            .put("positionMs", snapshot.positionMs)
            .put("durationMs", snapshot.durationMs)
            .put("isFavorite", snapshot.isFavorite)
            .put("rating", snapshot.rating)
            .put("guestDj", snapshot.guestDj)
            .put("canPrevious", snapshot.canPrevious)
            .put("canNext", snapshot.canNext)
            .put("queue", queueArray)
            .put("updatedAtMs", snapshot.updatedAtMs)
            .toString()
    }

    fun decodeSnapshot(raw: String): WearPlaybackSnapshot? {
        if (raw.isBlank() || raw.length > MAX_SNAPSHOT_CHARS) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val version = (obj.opt("version") as? Number)?.toInt() ?: SCHEMA_VERSION
        if (version != SCHEMA_VERSION) return null

        val queueArray = obj.optJSONArray("queue")
        val queue = buildList {
            if (queueArray != null) {
                val limit = minOf(queueArray.length(), WearPlaybackSnapshot.MAX_QUEUE_ITEMS)
                for (i in 0 until limit) {
                    val itemObj = queueArray.optJSONObject(i) ?: continue
                    val id = sanitizeId(itemObj.opt("id") as? String)
                    if (id.isEmpty()) continue
                    val rawIndex = (itemObj.opt("index") as? Number)?.toInt() ?: i
                    val index = rawIndex.coerceIn(0, MAX_QUEUE_INDEX)
                    add(
                        WearQueueItem(
                            id = id,
                            index = index,
                            title = sanitizeText(itemObj.opt("title") as? String),
                            artist = sanitizeText(itemObj.opt("artist") as? String),
                            isCurrent = itemObj.opt("isCurrent") as? Boolean ?: false,
                        )
                    )
                }
            }
        }

        val guestKey = (obj.opt("guestDj") as? String)?.trim()?.lowercase()
        return WearPlaybackSnapshot(
            trackId = sanitizeId(obj.opt("trackId") as? String),
            title = sanitizeText(obj.opt("title") as? String),
            artist = sanitizeText(obj.opt("artist") as? String),
            album = sanitizeText(obj.opt("album") as? String),
            isPlaying = obj.opt("isPlaying") as? Boolean ?: false,
            positionMs = ((obj.opt("positionMs") as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
            durationMs = ((obj.opt("durationMs") as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
            isFavorite = obj.opt("isFavorite") as? Boolean ?: false,
            rating = ((obj.opt("rating") as? Number)?.toInt() ?: 0).coerceIn(0, 5),
            guestDj = GuestDJMode.restore(guestKey).key,
            canPrevious = obj.opt("canPrevious") as? Boolean ?: false,
            canNext = obj.opt("canNext") as? Boolean ?: false,
            queue = queue,
            updatedAtMs = ((obj.opt("updatedAtMs") as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
        )
    }

    fun encodeCommand(command: WearCommand): String {
        val obj = JSONObject().put("version", SCHEMA_VERSION)
        when (command) {
            WearCommand.PlayPause -> obj.put("type", "play_pause")
            WearCommand.Next -> obj.put("type", "next")
            WearCommand.Previous -> obj.put("type", "previous")
            WearCommand.ToggleFavorite -> obj.put("type", "toggle_favorite")
            is WearCommand.SetRating -> obj.put("type", "set_rating").put("stars", command.stars.coerceIn(0, 5))
            WearCommand.StartRadio -> obj.put("type", "start_radio")
            is WearCommand.SetGuestDj -> {
                val cleanKey = GuestDJMode.restore(command.modeKey.trim().lowercase()).key
                obj.put("type", "set_guest_dj").put("modeKey", cleanKey)
            }
            is WearCommand.JumpToQueueIndex -> obj.put("type", "jump_to_queue_index")
                .put("index", command.index.coerceIn(0, MAX_QUEUE_INDEX))
            WearCommand.RequestSync -> obj.put("type", "request_sync")
        }
        return obj.toString()
    }

    fun decodeCommand(raw: String): WearCommand? {
        if (raw.isBlank() || raw.length > MAX_COMMAND_CHARS) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val version = (obj.opt("version") as? Number)?.toInt() ?: SCHEMA_VERSION
        if (version != SCHEMA_VERSION) return null
        val type = (obj.opt("type") as? String)?.trim()?.lowercase() ?: return null
        return when (type) {
            "play_pause" -> WearCommand.PlayPause
            "next" -> WearCommand.Next
            "previous" -> WearCommand.Previous
            "toggle_favorite" -> WearCommand.ToggleFavorite
            "set_rating" -> {
                val stars = (obj.opt("stars") as? Number)?.toInt() ?: return null
                WearCommand.SetRating(stars.coerceIn(0, 5))
            }
            "start_radio" -> WearCommand.StartRadio
            "set_guest_dj" -> {
                val rawKey = (obj.opt("modeKey") as? String)?.trim()?.lowercase() ?: return null
                val mode = GuestDJMode.entries.firstOrNull { it.key == rawKey } ?: return null
                WearCommand.SetGuestDj(mode.key)
            }
            "jump_to_queue_index" -> {
                val index = (obj.opt("index") as? Number)?.toInt() ?: return null
                if (index !in 0..MAX_QUEUE_INDEX) return null
                WearCommand.JumpToQueueIndex(index)
            }
            "request_sync" -> WearCommand.RequestSync
            else -> null
        }
    }
}
