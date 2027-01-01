package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

enum class StationVote { More, Less }

/** Votes belong to this listening session only. Never mutate account ratings or favorites. */
@ConsistentCopyVisibility
data class Station private constructor(
    internal val pin: Pin, val pattern: SoundPattern?, private val seed: Track?,
    internal val more: List<String>, internal val less: List<String>
) {
    constructor(radio: Pin) : this(radio, null, null, emptyList(), emptyList()) { require(radio.kind == Kind.Radio) }
    constructor(pattern: SoundPattern, seed: Track) : this(seed.pin(), pattern, seed, emptyList(), emptyList())

    fun patternFor(trackId: String): SoundPattern? = pattern?.takeIf { seed?.id == trackId }

    val isSoundRadio get() = pin.kind == Kind.Radio && pin.id.startsWith("sound:")
    val label get() = (pattern?.label ?: pin.detail.ifBlank { "Radio" }) + " · " + pin.title

    fun voting(id: String, vote: StationVote): Station {
        require(pattern == null)
        fun updating(list: List<String>, choice: StationVote) =
            ((list - id) + listOfNotNull(id.takeIf { vote == choice })).takeLast(50)
        return Station(pin, null, null, updating(more, StationVote.More), updating(less, StationVote.Less))
    }

    internal fun request(queue: List<Track>): JSONObject {
        return pin.radioRequest().put("count", 15).withRadioHistory(queue)
            .put("more_like", JSONArray(more)).put("not_this", JSONArray(less))
    }

    suspend fun next(session: DroppedNeedle.Session, queue: List<Track>): List<Track> {
        if (pattern == null) {
            val planned = session.planRadio(request(queue))
            return newSongs(queue, planned).filterNot { it.id in less }.take(15)
        }
        val original = requireNotNull(seed)
        val anchor = if (pattern.followsLastTrack) queue.lastOrNull() ?: original else original
        return neighbours(pattern, anchor, queue) { id ->
            session.similar(id, limit = 50, allowMissing = id != anchor.id, place = anchor.membership)
        }
    }
}

// Only the last committed choices belong to the queue. Planning and retry jobs are transient.
data class StationResume(val station: Station, val exhausted: Boolean) {
    internal fun json() = JSONObject().put("version", 1)
        .put("seed", Pins.encode(listOf(station.pin))).put("pattern", station.pattern?.name)
        .put("more", JSONArray(station.more)).put("less", JSONArray(station.less)).put("exhausted", exhausted)

    companion object {
        internal fun decode(data: JSONObject): StationResume? = runCatching {
            require(data.getInt("version") == 1)
            val pin = Pins.decode(data.getString("seed")).single()
            fun votes(key: String): List<String> {
                val array = data.getJSONArray(key)
                require(array.length() <= 50)
                return List(array.length()) { identifier(array.get(it) as String) }
            }
            val more = votes("more")
            val less = votes("less")
            require((more + less).distinct().size == more.size + less.size)
            val station = if (data.has("pattern")) {
                require(pin.kind == Kind.Track && more.isEmpty() && less.isEmpty())
                identifier(pin.id)
                if (pin.albumId.isNotEmpty()) identifier(pin.albumId)
                Station(SoundPattern.valueOf(data.getString("pattern")), pin.track())
            } else {
                pin.radioRequest()
                var restored = Station(pin)
                for (id in more) restored = restored.voting(id, StationVote.More)
                for (id in less) restored = restored.voting(id, StationVote.Less)
                restored
            }
            StationResume(station, data.get("exhausted") as Boolean)
        }.getOrNull()
    }
}
