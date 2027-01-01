package app.otohari.core

import java.util.Collections
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/** Validated, device-local peaking EQ. Importing never enables processing. */
class ParametricEQ(val preampDB: Double, bands: List<Band>) {
    class Problem(val line: Int, val reason: String) : IllegalArgumentException(reason)

    data class Band(val number: Int, val enabled: Boolean, val hz: Double, val gainDB: Double, val q: Double) {
        init {
            if (number !in 1..10) throw Problem(0, "number")
            checkValue(hz, 20.0, 20000.0, "frequency")
            checkValue(gainDB, -12.0, 12.0, "gain")
            checkValue(q, 0.1, 20.0, "q")
        }
    }

    override fun equals(other: Any?) = other is ParametricEQ && preampDB == other.preampDB && bands == other.bands
    override fun hashCode() = 31 * (if (preampDB == 0.0) 0 else preampDB.hashCode()) + bands.hashCode()
    val activeFilterCount get() = bands.count { it.enabled && it.gainDB != 0.0 }
    val headroomDB get() = maxOf(0.0, preampDB + bands.filter { it.enabled }.sumOf { maxOf(0.0, it.gainDB) })

    val bands: List<Band> = Collections.unmodifiableList(bands.toList())
    init {
        checkValue(preampDB, -12.0, 12.0, "preamp")
        if (this.bands.map { it.number }.toSet().size != this.bands.size) throw Problem(0, "duplicate")
    }

    companion object {
        private val decimal = Regex("""[+-]?[0-9]{1,5}(?:\.[0-9]{1,6})?""")
        private val index = Regex("""(?:[1-9]|10):""")
        private val gap = Regex("[ \t]+")
        private fun checkValue(v: Double, lo: Double, hi: Double, field: String) {
            if (!v.isFinite() || v < lo || v > hi || (v * 1e6).roundToLong() / 1e6 != v) throw Problem(0, field)
        }
        private fun format(v: Double): String {
            val units = (abs(v) * 1e6).roundToLong()
            val fraction = (units % 1000000).toString().padStart(6, '0').trimEnd('0')
            return (if (v < 0) "-" else "") + (units / 1000000).toString() +
                (if (fraction.isEmpty()) "" else ".$fraction")
        }

        private const val PROFILE_BYTES = 16_384
        fun fitsProfile(text: String): Boolean =
            text.length <= PROFILE_BYTES && text.toByteArray(Charsets.UTF_8).size <= PROFILE_BYTES

        /** Parse the complete file or throw. No partial result and no include resolution. */
        fun importAPO(text: String): ParametricEQ {
            if (!fitsProfile(text)) throw Problem(0, "size")
            var preamp: Double? = null
            val bands = mutableListOf<Band>()
            for ((offset, raw) in text.removePrefix("\uFEFF").lineSequence().withIndex()) {
                val line = offset + 1
                if (raw.toByteArray().size > 512) throw Problem(line, "size")
                val content = raw.substringBefore('#').trim(' ', '\t')
                if (content.isEmpty()) continue
                if (content.any { it != '\t' && it !in ' '..'~' }) throw Problem(line, "syntax")
                val p = content.lowercase(Locale.ROOT).split(gap)
                fun number(i: Int): Double {
                    if (!decimal.matches(p[i])) throw Problem(line, "number")
                    return p[i].toDouble()
                }
                try {
                    when {
                        p.size == 3 && p[0] == "preamp:" && p[2] == "db" -> {
                            if (preamp != null) throw Problem(line, "duplicate")
                            preamp = number(1)
                            checkValue(preamp, -12.0, 12.0, "preamp")
                        }
                        p.size == 12 && p[0] == "filter" && index.matches(p[1]) &&
                            (p[2] == "on" || p[2] == "off") && p[3] == "pk" && p[4] == "fc" &&
                            p[6] == "hz" && p[7] == "gain" && p[9] == "db" && p[10] == "q" -> {
                            val id = p[1].dropLast(1).toInt()
                            if (bands.any { it.number == id }) throw Problem(line, "duplicate")
                            bands.add(Band(id, p[2] == "on", number(5), number(8), number(11)))
                        }
                        else -> throw Problem(line, "syntax")
                    }
                } catch (e: Problem) { throw Problem(line, e.reason) }
            }
            if (bands.isEmpty() && preamp == null) throw Problem(0, "empty")
            return ParametricEQ(preamp ?: 0.0, bands)
        }
    }

    fun exportAPO(): String = buildString {
        append("Preamp: ${format(preampDB)} dB\n")
        for (b in bands) {
            val state = if (b.enabled) "ON" else "OFF"
            append("Filter ${b.number}: $state PK Fc ${format(b.hz)} Hz Gain ${format(b.gainDB)} dB Q ${format(b.q)}\n")
        }
    }

    class Section internal constructor(val b0: Double, val b1: Double, val b2: Double, val a2: Double) {
        val a1: Double get() = b1
    }
    enum class Bypass { DISABLED, FLAT, RATE, NYQUIST, UNSTABLE }
    class Plan internal constructor(val bypass: Bypass?, val scale: Double, sections: List<Section>,
                                    val possibleBoostDB: Double) {
        val sections: List<Section> = Collections.unmodifiableList(sections.toList())
    }

    /** Prepare off the render thread. Unsafe rates bypass the whole profile, including its preamp. */
    fun plan(sampleRate: Int, enabled: Boolean = false): Plan {
        fun bypass(reason: Bypass) = Plan(reason, 1.0, emptyList(), 0.0)
        if (!enabled) return bypass(Bypass.DISABLED)
        if (sampleRate !in 8000..384000) return bypass(Bypass.RATE)
        val sections = mutableListOf<Section>()
        var boost = preampDB
        for (band in bands) {
            if (!band.enabled || band.gainDB == 0.0) continue
            if (2 * band.hz >= sampleRate) return bypass(Bypass.NYQUIST)
            val omega = 2 * PI * band.hz / sampleRate
            val a = 10.0.pow(band.gainDB / 40)
            val alpha = sin(omega) / (2 * band.q)
            val a0 = 1 + alpha / a
            val section = Section((1 + alpha * a) / a0, -2 * cos(omega) / a0,
                                  (1 - alpha * a) / a0, (1 - alpha / a) / a0)
            if (!(abs(section.a2) < 1 && abs(section.a1) < 1 + section.a2)) return bypass(Bypass.UNSTABLE)
            sections.add(section)
            boost += maxOf(0.0, band.gainDB)
        }
        if (sections.isEmpty() && preampDB == 0.0) return bypass(Bypass.FLAT)
        return Plan(null, 10.0.pow(preampDB / 20), sections, maxOf(0.0, boost))
    }

    data class ResponsePoint(val hz: Double, val db: Double)

    /** Filter shape at 48 kHz, independent of preamp and output headroom. */
    val filterResponse: List<ResponsePoint>
        get() {
            val sampleRate = 48_000
            val sections = plan(sampleRate, enabled = true).sections
            val frequencies = (0..240).mapTo(sortedSetOf()) { 20.0 * 1000.0.pow(it / 240.0) }
            // A narrow peak can sit between adjacent log samples.
            for (band in bands) if (band.enabled && band.gainDB != 0.0) frequencies.add(band.hz)
            return frequencies.map { hz ->
                val omega = 2 * PI * hz / sampleRate
                val c = cos(omega)
                val s = sin(omega)
                // Squared magnitude of c0*exp(iω) + c1 + c2*exp(-iω).
                fun power(c0: Double, c1: Double, c2: Double): Double {
                    val real = (c0 + c2) * c + c1
                    val imag = (c0 - c2) * s
                    return real * real + imag * imag
                }
                val db = sections.sumOf { b ->
                    10 * log10(power(b.b0, b.b1, b.b2) / power(1.0, b.a1, b.a2))
                }
                ResponsePoint(hz, db)
            }
        }

    /** Reference render, one state vector per channel. Host applies the final limiter once. */
    class Processor(private val plan: Plan, private val channels: Int) {
        init { require(channels in 1..8) }
        private val z1 = DoubleArray(channels * plan.sections.size)
        private val z2 = DoubleArray(z1.size)
        fun reset() { z1.fill(0.0); z2.fill(0.0) }
        fun sample(channel: Int, input: Double): Double {
            if (channel !in 0 until channels) return 0.0
            var x = if (input.isFinite()) input else 0.0
            for (i in plan.sections.indices) {
                val b = plan.sections[i]
                val j = channels * i + channel
                val y = b.b0 * x + z1[j]
                z1[j] = b.b1 * (x - y) + z2[j]
                z2[j] = b.b2 * x - b.a2 * y
                if (!y.isFinite() || !z1[j].isFinite() || !z2[j].isFinite()) {
                    z1[j] = 0.0
                    z2[j] = 0.0
                    x = 0.0
                } else x = y
            }
            val out = x * plan.scale
            return if (out.isFinite()) out else 0.0
        }
    }
}
