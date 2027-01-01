package app.otohari.core

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Explain a rejected share. Only the account snapshot authorizes starting a Jam. */
fun jamQueueHint(songs: Int, radio: Boolean, partial: Boolean): InterfaceLabel = when {
    radio -> InterfaceLabel.JamQueueRadio
    songs > 500 -> InterfaceLabel.JamQueueLarge
    partial -> InterfaceLabel.JamQueuePartial
    songs == 0 -> InterfaceLabel.JamQueueEmpty
    else -> InterfaceLabel.JamQueueUnavailable
}

data class JamInvite(val id: String, val name: String, val host: String)
data class JamPerson(val id: Long, val name: String, val state: String, val host: Boolean,
                     val guest: Boolean, val self: Boolean) {
    val privateName get() = self && (name == "No display name" || name.isBlank())
    fun label(profile: AccountProfile?): String {
        if (!self) return name
        val local = if (privateName) profile?.name?.trim().orEmpty() else name
        return if (local.isBlank() || local == "No display name") "You" else "$local (you)"
    }
    val canAdmit get() = !host && !self && guest && state == "waiting"
    val canDismiss get() = !host && !self && (state == "joined" || state == "invited" || canAdmit)
}
data class JamSong(val id: Long, val track: Track?, val requester: JamPerson?)
data class JamListener(val id: String, val name: String)
class Jam internal constructor(
    val id: String, val name: String, internal val revision: Long, val host: Boolean,
    val canSteer: Boolean, val playing: Boolean, val upcoming: List<JamSong>, val waiting: List<JamSong>,
    val songsWait: Boolean, val membersSteer: Boolean, internal val people: Set<String>,
    internal val listener: String, internal val clock: JamClock?,
    internal val playerID: String, internal val previousSong: JamSong?, internal val asked: JamAsk?,
    val participants: List<JamPerson>
) {
    val approvableIDs = if (host) waiting.filter { it.track != null }.map { it.id } else emptyList()
    val upNextIDs = if (host) upcoming.drop(1).map { it.id } else emptyList()

    // Only the unplayed suffix is editable. DN gives every occurrence its own number.
    fun canRemove(id: Long): Boolean {
        if (upcoming.first().id == id) return false
        val song = upcoming.find { it.id == id } ?: waiting.find { it.id == id } ?: return false
        return host || song.requester?.self == true
    }

    fun moves(id: Long): List<JamAction.Move> {
        if (!host && !membersSteer) return emptyList()
        val index = upcoming.indexOfFirst { it.id == id }
        if (index < 1) return emptyList()
        return buildList {
            if (host && index > 2) add(JamAction.Move(id, upcoming.first().id, JamDirection.Next))
            if (index > 1) add(JamAction.Move(id, upcoming[index - 2].id, JamDirection.Earlier))
            if (index < upcoming.lastIndex) add(JamAction.Move(id, upcoming[index + 1].id, JamDirection.Later))
        }
    }
}
enum class JamDirection { Next, Earlier, Later }
class JamPage internal constructor(internal val session: Any, val jam: Jam?, val invites: List<JamInvite>,
                                   val myProfile: AccountProfile?)
class JamChanged : IOException()

sealed interface JamAction {
    data class Start(val queue: QueueSnapshot) : JamAction
    data class Answer(val invite: JamInvite, val join: Boolean) : JamAction
    data class Invite(val listener: JamListener) : JamAction
    data class Add(val track: Track, val next: Boolean = false) : JamAction
    data class ApproveAll(val ids: List<Long>) : JamAction
    data class ClearUpcoming(val ids: List<Long>) : JamAction
    data class Approve(val song: Long) : JamAction
    data class Decline(val song: Long) : JamAction
    data class RequireApproval(val enabled: Boolean) : JamAction
    data class AllowSteering(val enabled: Boolean) : JamAction
    data class Skip(val forward: Boolean) : JamAction
    data class Seek(val forward: Boolean) : JamAction
    data class Move(val song: Long, val after: Long, val direction: JamDirection) : JamAction
    data class Remove(val song: Long) : JamAction
    data class Manage(val person: JamPerson, val admit: Boolean) : JamAction
    data object Leave : JamAction
}

private fun Any.jamNumber(): Long = when (this) {
    is Int -> toLong()
    is Long -> this
    else -> throw IOException()
}.also { require(it > 0) }
private fun JSONObject.rows(field: String) = getJSONArray(field).let { array ->
    List(array.length()) { array.getJSONObject(it) }
}
private fun JSONObject.songIDs(field: String) = getJSONArray(field).let { array ->
    require(array.length() <= 520)
    List(array.length()) { array.get(it).jamNumber() }
}

private fun JSONObject.fullJam(listener: String): Jam {
    val people = rows("people")
    val me = people.single { it.opt("user_id") == listener && it.opt("state") == "joined" }
    val host = me.get("host") as Boolean
    val participants = people.mapNotNull { person ->
        if (!person.has("id")) return@mapNotNull null
        JamPerson(person.get("id").jamNumber(), person.get("name") as String, person.get("state") as String,
            person.get("host") as Boolean, person.isNull("user_id"), person === me)
    }
    val roster = participants.associateBy { it.id }
    require(roster.size == participants.size)
    val player = getJSONObject("playing")
    val playing = player.get("is_playing") as Boolean
    val clock = if (has("now_ms") && player.has("at_ms") && player.has("position_ms"))
        JamClock(get("now_ms").jamNumber(), player.get("at_ms").jamNumber(),
            when (val value = player.get("position_ms")) {
                is Long -> value
                is Int -> value.toLong()
                else -> throw IOException()
            }) else null
    val queue = songIDs("queue")
    val waiting = songIDs("waiting")
    val ids = queue + waiting
    require(ids.size <= 520 && ids.toSet().size == ids.size)
    val index = queue.indexOf(player.get("song_id").jamNumber())
    require(index >= 0)
    val files = mutableMapOf<Long, JamSong>()
    for (row in rows("songs")) {
        val id = row.get("id").jamNumber()
        val requester = if (row.isNull("added_by")) null else roster[row.get("added_by").jamNumber()]
        require(id in ids && files.put(id, JamSong(id, row.getJSONObject("track").libraryTrack(), requester)) == null)
    }
    // A missing file still has a place. A repeated track has a different Jam song ID.
    fun song(id: Long) = files[id] ?: JamSong(id, null, null)
    val asked = player.optJSONObject("asked")?.let {
        JamAsk(it.get("song_id").jamNumber(), it.get("at_ms").jamNumber(), it.getString("does"),
            it.optLong("position_ms", -1))
    }
    return Jam(identifier(get("id") as String), get("name") as String, get("revision").jamNumber(), host,
        playing && !(player.get("player") as String).startsWith("app:") && (host || get("members_steer") == true),
        playing, queue.drop(index).map(::song), waiting.map(::song),
        get("songs_wait") as Boolean, get("members_steer") as Boolean, people.mapNotNull { it.opt("user_id") as? String }.toSet(), listener, clock,
        player.getString("player"), queue.take(index).lastOrNull { it in files }?.let(::song), asked, participants)
}

suspend fun DroppedNeedle.Session.jams(following: JamPage? = null): JamPage? {
    if (following != null && following.session !== sessionScope) throw JamChanged()
    val reply = mutate("GET", listOf("jam"))
    if (reply.status in listOf(404, 405, 501)) return null
    if (reply.status != 200) throw IOException()
    val doc = reply.json()
    val invites = doc.rows("invites").map {
        JamInvite(identifier(it.get("jam_id") as String), it.get("name") as String, it.get("host_name") as String)
    }
    if (doc.get("jam") == JSONObject.NULL) return JamPage(sessionScope, null, invites, null)
    // The roster and song credits use only public names. Keep the private label
    // and photo on our own page, never on a participant or an invitation.
    val previous = following?.jam?.listener
    val me = if (previous == null) read("me") else null
    val listener = previous ?: identifier(requireNotNull(me).get("id") as String)
    val profile = if (me == null) following?.myProfile else AccountProfile(sessionScope,
        JSONObject().put("id", listener).put("display_name", (me.opt("display_name") as? String).orEmpty())
            .put("avatar_url", me.opt("avatar_url") as? String))
    return JamPage(sessionScope, doc.getJSONObject("jam").fullJam(listener), invites, profile)
}

/** A preview never opens a playlist for playback or resolves its missing sources on DN. */
@ConsistentCopyVisibility
data class JamPlaylist internal constructor(val queue: QueueSnapshot?, val unavailable: Int, val limited: Boolean)

suspend fun DroppedNeedle.Session.jamPlaylist(pin: Pin, layout: HomeLayout): JamPlaylist {
    require(!offlineOnly)
    val page = when (pin.kind) {
        Kind.Playlist -> {
            val document = read("playlists", pin.id)
            require(document.getString("id") == pin.id && !document.optBoolean("is_redacted"))
            playlistPage(document)
        }
        Kind.Smart -> TrackPage(resolveSmart(id = pin.id, takeFirst = 501), null)
        Kind.LocalSmart -> {
            val list = layout.smart.single { it.id == pin.id }
            TrackPage(resolveSmart(rules = list.rules, takeFirst = 501), null)
        }
        else -> throw IllegalArgumentException()
    }
    val unavailable = (page.playlistOrder?.size ?: page.tracks.size) - page.tracks.size
    val tracks = page.tracks.take(500)
    val queue = if (tracks.isEmpty()) null else QueueSnapshot(tracks, 0, 0, 0, null).also { require(it.canShareOnDN) }
    return JamPlaylist(queue, unavailable, page.tracks.size > tracks.size)
}

suspend fun DroppedNeedle.Session.jamListeners(page: JamPage): List<JamListener> {
    val jam = requireNotNull(page.jam)
    require(page.session === sessionScope && jam.host)
    return listenerDirectory().filterNot { it.id in jam.people }
}

// DN deliberately lists only accounts with a chosen display name. A user
// doesn't need to be online, and a login name is never an invitation target.
internal suspend fun DroppedNeedle.Session.listenerDirectory(): List<JamListener> =
    read("users/directory").rows("users").map {
        JamListener(identifier(it.get("id") as String), it.get("display_name") as String)
    }

// Only invites target a Jam by ID. Check membership and revision before acting on
// the account's current Jam. Mutation replies may be deltas, so always read back.
suspend fun DroppedNeedle.Session.changeJam(page: JamPage, action: JamAction): JamPage {
    if (page.session !== sessionScope) throw JamChanged()
    val latest = jams() ?: throw JamChanged()
    val jam = latest.jam
    if (jam?.id != page.jam?.id || jam?.revision != page.jam?.revision || jam?.host != page.jam?.host) throw JamChanged()
    currentCoroutineContext().ensureActive()
    val reply = when (action) {
        is JamAction.Answer -> {
            if (action.invite !in latest.invites || (action.join && jam != null)) throw JamChanged()
            mutate(if (action.join) "POST" else "DELETE", listOf("jam", "invites", action.invite.id))
        }
        is JamAction.Start -> {
            val source = action.queue
            require(jam == null && source.canShareOnDN)
            mutate("POST", listOf("jam"), JSONObject().put("player", UUID.randomUUID().toString())
                .put("is_playing", false).put("position_ms", source.offsetMs)
                .put("track_ids", JSONArray(source.tracks.drop(source.index).map { it.id })))
        }
        is JamAction.Invite -> {
            require(jam?.host == true && action.listener.id !in jam.people)
            mutate("POST", listOf("jam", "invites"), JSONObject().put("user_ids", JSONArray(listOf(action.listener.id))))
        }
        is JamAction.Add -> {
            if (jam == null || (action.next && !jam.host)) throw JamChanged()
            val body = JSONObject().put("track_ids", JSONArray(listOf(identifier(action.track.id))))
            if (action.next) body.put("next", true)
            mutate("POST", listOf("jam", "songs"), body)
        }
        is JamAction.ApproveAll -> {
            if (action.ids.isEmpty() || action.ids != jam?.approvableIDs) throw JamChanged()
            mutate("POST", listOf("jam", "songs", "place"), JSONObject().put("song_ids", JSONArray(action.ids)))
        }
        is JamAction.ClearUpcoming -> {
            if (action.ids.isEmpty() || action.ids != jam?.upNextIDs) throw JamChanged()
            mutate("DELETE", listOf("jam", "songs"), JSONObject().put("song_ids", JSONArray(action.ids)))
        }
        is JamAction.Approve -> {
            require(jam?.host == true && jam.waiting.any { it.id == action.song && it.track != null })
            mutate("POST", listOf("jam", "songs", "place"), JSONObject().put("song_ids", JSONArray(listOf(action.song))))
        }
        is JamAction.Decline -> {
            require(jam?.host == true && jam.waiting.any { it.id == action.song })
            mutate("DELETE", listOf("jam", "songs"), JSONObject().put("song_ids", JSONArray(listOf(action.song))))
        }
        is JamAction.RequireApproval -> {
            require(jam?.host == true)
            mutate("PATCH", listOf("jam"), JSONObject().put("songs_wait", action.enabled))
        }
        is JamAction.AllowSteering -> {
            require(jam?.host == true)
            mutate("PATCH", listOf("jam"), JSONObject().put("members_steer", action.enabled))
        }
        is JamAction.Skip, is JamAction.Seek -> {
            if (jam == null || page.jam == null) throw JamChanged()
            return steerJam(latest, page.jam, jam, action)
        }
        is JamAction.Move -> {
            if (jam == null || action !in jam.moves(action.song)) throw JamChanged()
            mutate("POST", listOf("jam", "songs", "place"),
                JSONObject().put("song_ids", JSONArray(listOf(action.song))).put("after", action.after))
        }
        is JamAction.Remove -> {
            if (jam?.canRemove(action.song) != true) throw JamChanged()
            mutate("DELETE", listOf("jam", "songs"), JSONObject().put("song_ids", JSONArray(listOf(action.song))))
        }
        is JamAction.Manage -> {
            val person = action.person
            if (jam?.host != true || person !in jam.participants ||
                !(if (action.admit) person.canAdmit else person.canDismiss)) throw JamChanged()
            mutate(if (action.admit) "POST" else "DELETE", listOf("jam", "people", person.id.toString()))
        }
        JamAction.Leave -> {
            require(jam != null)
            mutate("DELETE", listOf("jam"))
        }
    }
    if (reply.status !in listOf(200, 201, 204)) throw JamChanged()
    currentCoroutineContext().ensureActive()
    val result = jams() ?: throw JamChanged()
    if (action is JamAction.Move || action is JamAction.Remove || action is JamAction.Manage ||
        action is JamAction.ApproveAll || action is JamAction.ClearUpcoming || (action is JamAction.Add && action.next)) {
        val after = result.jam ?: throw JamChanged()
        if (jam == null || after.id != jam.id || after.revision <= jam.revision) throw JamChanged()
        val applied = when (action) {
            is JamAction.Add -> after.upcoming.getOrNull(1)?.let { added ->
                added.track?.id == action.track.id && (jam.upcoming + jam.waiting).none { it.id == added.id }
            } == true
            is JamAction.ApproveAll -> after.upcoming.map { it.id }.toSet().containsAll(action.ids)
            is JamAction.ClearUpcoming -> {
                val removed = action.ids.toSet()
                (after.upcoming + after.waiting).none { it.id in removed }
            }
            is JamAction.Move -> after.upcoming.zipWithNext().any { (a, b) -> a.id == action.after && b.id == action.song }
            is JamAction.Remove -> (after.upcoming + after.waiting).none { it.id == action.song }
            is JamAction.Manage -> {
                val person = after.participants.find { it.id == action.person.id }
                if (action.admit) person?.state == "joined" else person == null
            }
            else -> false
        }
        if (!applied) throw JamChanged()
    }
    return result
}
