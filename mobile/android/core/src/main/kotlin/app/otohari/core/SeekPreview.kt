package app.otohari.core

/** A preview never drives the decoder until Select commits the change. */
class SeekPreview(val start: Long, val length: Long) {
    init { require(length in 1..604800000) }
    val initial = start.coerceIn(0, length - 1)
    fun move(from: Long, forward: Boolean, large: Boolean): Long {
        val step = if (large) 30000L else 5000L
        return (from + if (forward) step else -step).coerceIn(0, length - 1)
    }
    fun commit(target: Long, currentLength: Long): Long? =
        target.takeIf { it != initial && it in 0 until minOf(length, currentLength) }
}
