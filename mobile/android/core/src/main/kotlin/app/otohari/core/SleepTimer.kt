package app.otohari.core

/** Editing neither changes a running timer nor discards the other mode's selection. */
data class SleepDraft(
    val minutes: Boolean = true, val finish: Boolean = false,
    private val duration: Int = 15, private val tracks: Int = 1
) {
    init { require(duration in 1..240 && tracks in 1..99) }
    val count get() = if (minutes) duration else tracks
    val limit get() = if (minutes) 240 else 99
    fun selecting(value: Int) = if (minutes) copy(duration = value.coerceIn(1, limit))
        else copy(tracks = value.coerceIn(1, limit))
}

/** Elapsed real time, independent of playback speed or wall-clock changes. */
class SleepTimer {
    var deadline: Long? = null
        private set
    var tracks = 0
        private set
    var finishTrack = false
        private set

    fun minutes(count: Int, finish: Boolean, now: Long) {
        require(count in 1..240)
        tracks = 0
        deadline = now + count * 60000L
        finishTrack = finish
    }

    fun afterTracks(count: Int) {
        require(count in 1..99)
        cancel()
        tracks = count
    }

    fun cancel() {
        deadline = null
        tracks = 0
        finishTrack = false
    }

    /** Return true when playback should pause immediately. */
    fun check(now: Long, playing: Boolean): Boolean {
        if (now < (deadline ?: return false)) return false
        if (finishTrack && playing) { afterTracks(1); return false }
        cancel()
        return true
    }

    /** Count occurrences, including repeats. A manual selection abandons the track count. */
    fun transition(automatic: Boolean): Boolean {
        if (tracks == 0) return false
        if (!automatic) { cancel(); return false }
        tracks--
        return tracks == 0
    }

    fun label(now: Long): String? = when {
        tracks == 1 -> "End of track"
        tracks > 1 -> "$tracks tracks"
        else -> deadline?.let {
            val minutes = ((it - now + 59999) / 60000).coerceAtLeast(1)
            "$minutes min" + if (finishTrack) " + finish track" else ""
        }
    }
}
