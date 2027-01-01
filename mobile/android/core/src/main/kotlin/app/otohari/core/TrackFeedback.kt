package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

enum class FeedbackField { Favorite, Rating }
enum class FeedbackState { Waiting, Blocked, Confirmed }
class FeedbackRejected : IOException()

/** One visible Now Playing field. A null target asks for an explicit choice in the song menu. */
data class PlaybackMark(val id: String, val field: FeedbackField, val value: Int?, val state: FeedbackState? = null) {
    fun target(current: String?, star: Int? = null): Int? {
        if (current != id || value == null || state == FeedbackState.Blocked) return null
        return when (field) {
            FeedbackField.Favorite -> if (value == 1) 0 else 1
            FeedbackField.Rating -> star?.takeIf { it in 1..5 }?.let { if (it == value) 0 else it }
        }
    }

    fun label(star: Int?): String = when {
        state == FeedbackState.Blocked -> "Review declined changes"
        field == FeedbackField.Favorite -> when (value) {
            1 -> "Remove favorite"
            0 -> "Add to favorites"
            else -> "Choose favorite status"
        }
        star == null || value == null -> "Rate song"
        star == value -> "Clear rating"
        star == 1 -> "Rate 1 star"
        else -> "Rate $star stars"
    }
}
@ConsistentCopyVisibility
data class SongEdit internal constructor(val id: String, val field: FeedbackField, val value: Int,
    val state: FeedbackState, val revision: UUID = UUID.randomUUID()) {
    init {
        require(identifier(id).length <= 512)
        require(value in 0..(if (field == FeedbackField.Rating) 5 else 1))
    }
}

/** Last absolute choice per field. Keep confirmed values for offline display.
 * In-flight reads and writes may only replace the exact revision they started with. */
class FeedbackLedger private constructor(private val entries: Map<Pair<String, FeedbackField>, SongEdit>,
                                         val generation: Long) {
    constructor() : this(emptyMap(), 0)
    operator fun get(id: String, field: FeedbackField) = entries[id to field]
    val outstanding = entries.values.filter { it.state != FeedbackState.Confirmed }
    fun batch(manual: Boolean) = outstanding.filter { manual || it.state == FeedbackState.Waiting }
    fun summary(id: String): String = buildList {
        if (get(id, FeedbackField.Favorite)?.value == 1) add("♥")
        get(id, FeedbackField.Rating)?.value?.takeIf { it > 0 }?.let { add("★".repeat(it)) }
    }.joinToString("  ")

    private fun replacing(edit: SongEdit): FeedbackLedger {
        val next = entries + ((edit.id to edit.field) to edit)
        require(next.size <= 20000)
        return FeedbackLedger(next, generation + 1)
    }
    fun editing(id: String, field: FeedbackField, value: Int) =
        replacing(SongEdit(id, field, value, FeedbackState.Waiting))

    fun observed(id: String, field: FeedbackField, value: Int, before: SongEdit?): FeedbackLedger {
        if (this[id, field] != before || before != null && (before.state != FeedbackState.Confirmed || before.value == value))
            return this
        return replacing(SongEdit(id, field, value, FeedbackState.Confirmed))
    }

    // Merge one complete server snapshot in one disk transaction. Never infer an
    // unfavorite from the automatic-download source, which only has 25 entries.
    fun refreshed(before: FeedbackLedger, ratings: Map<String, Int>, favorites: Set<String>): FeedbackLedger {
        val next = entries.toMutableMap()
        for ((id, stars) in ratings) {
            for (field in FeedbackField.entries) {
                val key = id to field
                val old = entries[key]
                if (old != before[id, field] || old != null && old.state != FeedbackState.Confirmed) continue
                val value = if (field == FeedbackField.Rating) stars else if (id in favorites) 1 else 0
                if (old?.value != value) next[key] = SongEdit(id, field, value, FeedbackState.Confirmed)
            }
        }
        require(next.size <= 20000)
        return if (next == entries) this else FeedbackLedger(next, generation + 1)
    }

    fun settled(edit: SongEdit, accepted: Boolean): FeedbackLedger {
        if (this[edit.id, edit.field] != edit || edit.state == FeedbackState.Confirmed) return this
        return replacing(edit.copy(state = if (accepted) FeedbackState.Confirmed else FeedbackState.Blocked))
    }

    internal fun encode(): ByteArray {
        val rows = JSONArray()
        for (edit in entries.values) rows.put(JSONObject().put("id", edit.id).put("field", edit.field.name)
            .put("value", edit.value).put("state", edit.state.name).put("revision", edit.revision.toString()))
        return JSONObject().put("version", 1).put("rows", rows).toString().toByteArray()
    }

    companion object {
        internal fun decode(data: ByteArray): FeedbackLedger {
            val json = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            require(json.get("version") == 1)
            val rows = json.getJSONArray("rows")
            require(rows.length() <= 20000)
            val edits = linkedMapOf<Pair<String, FeedbackField>, SongEdit>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val edit = SongEdit(row.get("id") as String, FeedbackField.valueOf(row.getString("field")),
                    row.get("value") as Int, FeedbackState.valueOf(row.getString("state")), UUID.fromString(row.getString("revision")))
                require(edits.put(edit.id to edit.field, edit) == null)
            }
            return FeedbackLedger(edits, 0)
        }
    }
}
