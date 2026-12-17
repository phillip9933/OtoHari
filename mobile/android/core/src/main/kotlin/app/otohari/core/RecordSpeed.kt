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
            val distance = hypot(452.0, 349.0)
            val sweep = acos((distance * distance + 571 * 571 - radius * radius) / (2 * distance * 571))
            return Math.toDegrees(atan2(452.0, 349.0) - sweep)
        }
    }
}
