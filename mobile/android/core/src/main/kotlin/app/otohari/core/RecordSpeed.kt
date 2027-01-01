package app.otohari.core

import kotlin.math.*

/** Display only. Changes never adjust audio rate or take a PCM tap. */
class RecordSpeed private constructor(val key: String, val title: String, val rpm: Double) {
    fun advance(angle: Double, seconds: Double): Double =
        (angle + 6 * rpm * seconds.coerceIn(0.0, 0.1)) % 360

    companion object {
        val normal = RecordSpeed("lp", "33⅓ RPM", 100.0 / 3)
        val choices = buildList {
            add(RecordSpeed("off", "Stationary", 0.0))
            for (i in 5..45) {
                add(RecordSpeed(i.toString(), "$i RPM", i.toDouble()))
                if (i == 33) add(normal)
            }
            add(RecordSpeed("ludicrous", "Ludicrous", 180.0))
        }
        internal fun layout(rpm: Double): RecordSpeed = choices.firstOrNull { it.rpm == rpm }
            ?: RecordSpeed(rpm.toString(), "$rpm RPM", rpm)

        fun restore(key: String?) = choices.firstOrNull { it.key == key } ?: normal

        // Pivot (870,166), spindle (418,515), arm length 571 in a 1000-unit square.
        fun armAngle(progress: Double): Double {
            val radius = 349 - 169 * (if (progress.isFinite()) progress.coerceIn(0.0, 1.0) else 0.0)
            return angleAtRadius(radius, 571.0)
        }

        // The red stylus in design/Turntable.cpp is 40 units past the head
        // joint, turned 0.21 rad from the shaft. Follow the grooves on this
        // platter (r=369..174) rather than the shorter arm on the classic decks.
        fun studioAngle(progress: Double): Double {
            val fraction = if (progress.isFinite()) progress.coerceIn(0.0, 1.0) else 0.0
            val left = 40 * sin(.21)
            val down = 554 + 40 * cos(.21)
            return angleAtRadius(369 - 195 * fraction, hypot(left, down)) - Math.toDegrees(atan2(left, down))
        }

        private fun angleAtRadius(radius: Double, length: Double): Double {
            val distance = hypot(452.0, 349.0)
            val sweep = acos((distance * distance + length * length - radius * radius) / (2 * distance * length))
            return Math.toDegrees(atan2(452.0, 349.0) - sweep)
        }
    }
}
