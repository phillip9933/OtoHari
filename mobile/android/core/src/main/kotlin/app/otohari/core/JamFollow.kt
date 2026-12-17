package app.otohari.core

import kotlin.math.abs

// Only subtract timestamps from DN. The listener's wall clock can be hours off.
internal data class JamClock(val now: Long, val at: Long, val position: Long) {
    init { require(position in 0..604800000L) }
}

val Jam.canListenAlong get() = !host && clock != null

sealed interface JamMove {
    data object Stop : JamMove
    data object Wait : JamMove
    data object Stay : JamMove
    data class Start(val track: Track, val offsetMs: Long) : JamMove
    data class Seek(val offsetMs: Long) : JamMove
}

/** One follower per explicit opt-in. DN occurrence IDs distinguish back-to-back copies. */
class JamFollow(private val id: String) {
    private var occurrence: Long? = null
    private var revision = 0L
    private var anchor: Long? = null
    private var corrections = 0
    private var lastMove = 0L

    // Rejoining needs a new clock target but must still reject stale snapshots.
    fun rejoin() { occurrence = null }

    fun next(jam: Jam?, now: Long, roundTrip: Long, position: Long, running: Boolean,
             converted: Boolean, ended: Boolean): JamMove {
        if (jam == null || jam.id != id || jam.host || jam.revision < revision) return JamMove.Stop
        val clock = jam.clock ?: return JamMove.Stop
        revision = jam.revision
        val song = jam.upcoming.first()
        val track = song.track
        val age = (clock.now - clock.at).coerceAtLeast(0)
        if (!jam.playing || track == null || age > 604800000L || roundTrip !in 0..5000) {
            occurrence = null
            return JamMove.Wait
        }
        val target = clock.position + age + roundTrip / 2
        val length = track.durationSeconds?.let { (it * 1000).toLong() } ?: 604800000L
        if (target >= length) {
            occurrence = null
            return JamMove.Wait
        }
        val changed = anchor != clock.at
        if (changed) {
            anchor = clock.at
            corrections = 0
        }
        if (occurrence != song.id || (ended && changed)) {
            occurrence = song.id
            lastMove = now
            corrections = 0
            return JamMove.Start(track, target)
        }
        // Never loop on an ended file or repeatedly restart a transcoder to chase small drift.
        if (!running || ended || length - target < 2000 || corrections >= 3 ||
            abs(target - position) <= (if (converted) 2000 else 250) ||
            (!changed && now - lastMove < (if (converted) 10000 else 1500))) return JamMove.Stay
        lastMove = now
        corrections++
        return JamMove.Seek(target)
    }
}
