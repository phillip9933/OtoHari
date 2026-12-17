package app.otohari.core

import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal data class JamAsk(val songId: Long, val atMs: Long, val does: String, val positionMs: Long)

val Jam.canHostHere get() = host && clock != null && upcoming.firstOrNull()?.track != null
sealed interface JamCommand {
    data object Check : JamCommand
    data object Next : JamCommand
    data object Previous : JamCommand
    data object ReportSeek : JamCommand
    data object Stop : JamCommand
    data class Select(val from: Long, val song: Long) : JamCommand
}
data class JamFrame(val page: JamPage, val move: JamMove)

/** One explicit transfer of control. A new visit gets a different player ID so delayed
 * reports (including the final pause) cannot steer a newer visit on the same phone. */
class JamHost(private val source: JamPage, internal val player: String = UUID.randomUUID().toString()) {
    private val original = requireNotNull(source.jam).also { require(it.canHostHere) }

    suspend fun update(session: DroppedNeedle.Session, current: JamPage, song: Long?, position: Long,
                       paused: Boolean, ended: Boolean, sounding: Boolean, command: JamCommand): JamFrame {
        val jam = current.jam ?: throw JamChanged()
        val clock = jam.clock ?: throw JamChanged()
        val first = jam.upcoming.first()
        val taking = song == null && command != JamCommand.Stop
        if (current.session !== source.session || current.session !== session.sessionScope ||
            session.offlineOnly || !jam.canHostHere || jam.id != original.id ||
            (if (taking) jam.revision != original.revision || jam.playerID != original.playerID || paused
             else jam.playerID != player || (song != null && song != first.id))) throw JamChanged()

        // A delayed selection must never acquire the player or skip a newer song.
        if (taking && command is JamCommand.Select) throw JamChanged()
        val selected = (command as? JamCommand.Select)?.takeIf { it.from == first.id }?.let { pick ->
            jam.upcoming.drop(1).find { it.id == pick.song && it.track != null }
        }
        val elapsed = if (jam.playing) (clock.now - clock.at).coerceIn(0, 604800000) else 0L
        val expected = (clock.position + elapsed).coerceAtMost(604800000)
        val request = jam.asked?.takeIf { !taking && !paused && jam.playing && it.songId == song &&
            clock.now - it.atMs in 0L until 8000L }
        val next = jam.upcoming.drop(1).firstOrNull { it.track != null }
        val local = position.coerceIn(0, 604800000)
        var target = first
        var spot = local
        var play = !paused
        var move: JamMove = JamMove.Stay
        val length = first.track?.durationSeconds?.let { (it * 1000).toLong() }
        when {
            command == JamCommand.Stop || paused -> {
                if (!jam.playing) return JamFrame(current, JamMove.Wait)
                play = false
                move = JamMove.Wait
            }
            taking -> {
                spot = if (length != null && expected >= length - 250) 0 else expected
                move = JamMove.Start(checkNotNull(first.track), spot)
            }
            selected != null -> {
                target = selected
                spot = 0
                move = JamMove.Start(checkNotNull(selected.track), 0)
            }
            command == JamCommand.Next || command == JamCommand.Previous ||
                request?.does == "previous" || request?.does == "next" || ended -> {
                val back = command == JamCommand.Previous ||
                    (command != JamCommand.Next && request?.does == "previous")
                val destination = if (back) jam.previousSong ?: first else next
                if (destination != null) {
                    target = destination
                    spot = 0
                    move = JamMove.Start(checkNotNull(target.track), 0)
                } else if (ended) {
                    if (!jam.playing) return JamFrame(current, JamMove.Wait)
                    play = false
                    move = JamMove.Wait
                } else if (request == null) return JamFrame(current, JamMove.Stay)
            }
            request?.does == "seek" && request.positionMs in 0 until (length ?: 604800000L) -> {
                spot = request.positionMs
                move = JamMove.Seek(spot)
            }
            !jam.playing -> move = JamMove.Start(checkNotNull(first.track), local)
            command != JamCommand.ReportSeek && request == null &&
                (!sounding || abs(expected - local) <= 1500) -> return JamFrame(current, JamMove.Stay)
        }
        val body = JSONObject().put("player", player).put("take", taking)
            .put("song_id", target.id).put("position_ms", spot).put("is_playing", play)
        if (request != null) body.put("answered_at_ms", request.atMs)
        currentCoroutineContext().ensureActive()
        val reply = session.mutate("PUT", listOf("jam", "playing"), body)
        if (reply.status != 200) throw JamChanged()
        currentCoroutineContext().ensureActive()
        val after = session.jams(following = current) ?: throw JamChanged()
        val confirmed = after.jam ?: throw JamChanged()
        if (!confirmed.canHostHere || confirmed.id != jam.id || confirmed.revision <= jam.revision ||
            confirmed.playerID != player || confirmed.upcoming.first().id != target.id ||
            confirmed.playing != play) throw JamChanged()
        return JamFrame(after, move)
    }

    suspend fun release(session: DroppedNeedle.Session) {
        if (session.offlineOnly) return
        val fresh = session.jams(following = source) ?: return
        val jam = fresh.jam ?: return
        val clock = jam.clock ?: return
        if (jam.playerID == player && jam.playing)
            update(session, fresh, null, clock.position + (clock.now - clock.at).coerceIn(0, 604800000),
                true, false, false, JamCommand.Stop)
    }
}
