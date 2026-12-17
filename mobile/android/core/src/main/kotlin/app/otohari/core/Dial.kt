package app.otohari.core

import kotlin.math.atan2
import kotlin.math.hypot

/** Relative turns avoid jumps on touch-down. Ignore the centre and re-anchor on exit. */
class Dial(initial: Double) {
    private var angle: Double? = null
    val start = initial.coerceIn(0.0, 1.0)
    var value = start
        private set
    init { require(initial.isFinite()) }

    fun turn(x: Double, y: Double): Double {
        val last = angle
        if (!x.isFinite() || !y.isFinite() || hypot(x, y) < 3) {
            angle = null
            return value
        }
        val at = Math.toDegrees(atan2(x, -y))
        angle = at
        if (last != null) {
            val delta = (at - last + 540) % 360 - 180
            value = (value + delta / 270).coerceIn(0.0, 1.0)
        }
        return value
    }
}
