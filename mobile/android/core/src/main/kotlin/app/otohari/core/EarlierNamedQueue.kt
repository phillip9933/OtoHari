package app.otohari.core

import app.otohari.core.EarlierDownloads.Companion.earlierTrack
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

fun interface EarlierNamedReader {
    suspend fun read(owner: EarlierPlaybackOwner, selected: String): String
}

/** Device queues use original indices for both the cursor and Up Next, even with repeated songs. */
@ConsistentCopyVisibility
data class EarlierNamedQueue private constructor(val item: QueueName, val snapshot: QueueSnapshot) {
    companion object {
        private val songID = Regex("[A-Za-z0-9_-]{1,128}")

        private fun number(value: Any, range: IntRange): Int {
            require(value is Int && value in range)
            return value
        }

        private fun header(row: JSONObject): QueueName {
            val id = row.get("id") as String
            val name = row.get("name") as String
            require(name.length in 1..100 && name == name.trim() && name.none(Char::isISOControl))
            return QueueName(UUID.fromString(id).also { require(it.toString() == id) }, name,
                number(row.get("count"), 1..QueueSnapshot.RESTORE_LIMIT))
        }

        internal fun names(text: String): List<QueueName> {
            require(text.toByteArray().size <= QueueSnapshot.MAX_BYTES)
            val rows = JSONArray(text)
            require(rows.length() <= 10000)
            return List(rows.length()) { header(rows.getJSONObject(it)) }
                .also { require(it.distinctBy(QueueName::id).size == it.size) }
                .sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
        }

        internal fun decode(text: String, expected: QueueName): EarlierNamedQueue {
            require(text.toByteArray().size <= QueueSnapshot.MAX_BYTES)
            val row = JSONObject(text)
            val item = header(row.getJSONObject("item"))
            require(item == expected)
            val ids = row.getJSONArray("ids")
            val songs = row.getJSONArray("songs")
            require(ids.length() == item.count && songs.length() in 1..item.count)
            val tracks = mutableMapOf<String, Track>()
            for (i in 0 until songs.length()) {
                val song = songs.getJSONObject(i)
                val id = song.get("id") as String
                require(songID.matches(id) && tracks.put(id, song.earlierTrack(id)) == null)
            }
            val indices = 0 until item.count
            val original = indices.map { tracks.getValue(ids.get(it) as String) }
            require(original.distinctBy { it.id }.size == tracks.size)
            fun positions(key: String): List<Int> {
                val values = row.getJSONArray(key)
                require(values.length() <= item.count)
                return List(values.length()) { number(values.get(it), indices) }
            }
            val shuffled = row.get("order") !== JSONObject.NULL
            val order = if (shuffled) positions("order") else indices.toList()
            require(order.size == item.count && order.toSet().size == item.count)
            val index = order.indexOf(number(row.get("cursor"), indices))
            val picks = positions("priority").toSet()
            val ranks = UpcomingOrder(shuffled, order.mapIndexed { slot, raw ->
                if (slot > index && raw in picks) -1 else raw + 1
            })
            val repeat = listOf("off", "one", "all").indexOf(row.get("repeat") as String)
            require(repeat >= 0)
            val offset = number(row.get("position"), 0..604800000).toLong()
            val state = QueueSnapshot(order.map { original[it] }, index, offset, repeat, null, ranks.snapshot())
            state.encode(named = true)
            return EarlierNamedQueue(item, state)
        }
    }
}
