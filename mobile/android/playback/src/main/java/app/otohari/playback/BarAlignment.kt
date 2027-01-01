package app.otohari.playback

import kotlin.math.abs

/** Each bin spans 10 ms in playback order. Never infer metre from tempo alone. */
internal object BarAlignment {
    private const val MAX_BINS = 1200
    private const val PREROLL_BINS = 20
    private class Grid(val hits: List<Int>, val phase: Int, val spacing: Double)
    private fun beats(x: FloatArray): Grid? {
        if (x.size !in 400..MAX_BINS || x.any { it !in 0f..1f }) return null
        val peak = x.max()
        if (peak < .04) return null
        fun before(i: Int) = (x[i-3].toDouble() + x[i-2] + x[i-1]) / 3
        val hits = mutableListOf<Int>()
        for (i in 3 until x.size - 2) {
            val baseline = before(i)
            if (x[i] - baseline < .2 * peak || x[i] < 1.6 * baseline || i - (hits.lastOrNull() ?: -12) < 12) continue
            if (hits.size == 48) return null
            hits.add(i)
        }
        if (hits.size < 9) return null
        val spacing = (hits.last() - hits[0]).toDouble() / hits.lastIndex
        if (spacing !in 32.0..95.0 || hits.indices.any { abs(hits[it] - hits[0] - spacing * it) > 1.6 }) return null
        val accents = hits.map { x[it] - before(it) }
        val strength = (0..3).map { phase -> (phase..hits.lastIndex step 4).map { accents[it] }.average() }
        val phase = strength.indices.maxBy { strength[it] }
        if (strength.indices.any { it != phase && strength[phase] < 1.3 * strength[it] }) return null
        if ((phase..hits.lastIndex step 4).any { accents[it] < .8 * strength[phase] }) return null
        return Grid(hits, phase, spacing)
    }

    @JvmStatic fun overlap(tail: FloatArray?, head: FloatArray?, cap: Int): Int {
        if (tail == null || tail.size > MAX_BINS + PREROLL_BINS) return 0
        // A full outgoing window includes 200 ms of muted AudioTrack startup. Keep
        // the final 12 seconds so every beat remains anchored to the track end.
        val outgoing = if (tail.size > MAX_BINS) tail.copyOfRange(tail.size - MAX_BINS, tail.size) else tail
        val a = beats(outgoing) ?: return 0
        val b = beats(head ?: return 0) ?: return 0
        if (abs(a.spacing - b.spacing) > .012 * minOf(a.spacing, b.spacing)) return 0
        for (i in a.phase..a.hits.lastIndex step 4) {
            val bins = outgoing.size - a.hits[i] + b.hits[b.phase]
            if (bins !in 40..minOf(outgoing.size, head.size) || bins * 10 > cap) continue
            var pairs = 0
            for (j in b.hits.indices) {
                val k = i + j - b.phase
                if (k !in a.hits.indices || b.hits[j] >= bins) continue
                if (abs(outgoing.size - a.hits[k] + b.hits[j] - bins) > 2) { pairs = 0; break }
                pairs++
            }
            if (pairs >= 4) return bins * 10
        }
        return 0
    }
}
