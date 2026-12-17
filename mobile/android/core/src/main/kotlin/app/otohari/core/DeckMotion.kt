package app.otohari.core

import kotlin.math.sqrt

/** Radii in the faceplate's 1000-unit coordinate system. Tape area is conserved
 * as it transfers between hubs. Both reels move the same length of tape per second. */
class TapeWind(progress: Double) {
    private val fraction = if (progress.isFinite()) progress.coerceIn(0.0, 1.0) else 0.0
    private val area = 115.0 * 115 - 69.0 * 69
    val supply = sqrt(69.0 * 69 + area * (1 - fraction))
    val takeup = sqrt(69.0 * 69 + area * fraction)
}

data class DeckMotion(val first: Double = 0.0, val second: Double = 0.0) {
    /** Advance only during active playback. Ignore stale elapsed time after suspension. */
    fun advance(seconds: Double, tape: TapeWind? = null): DeckMotion {
        if (!seconds.isFinite() || seconds <= 0 || seconds > 0.25) return this
        if (tape == null) return DeckMotion((first + seconds * 360 / 2.2) % 360)
        val length = seconds * 360 * 92 / 3.7
        return DeckMotion((first + length / tape.supply) % 360, (second + length / tape.takeup) % 360)
    }
}
