package app.otohari.core

import kotlin.math.*

enum class Visualizer(val key: String, val title: String, val bands: Boolean = true) {
    None("none", "Use layout or cover", false),
    Walnut("vinyl.walnut", "Turntable · Walnut", false),
    Studio("vinyl.studio", "Turntable · Studio", false),
    Ivory("vinyl.ivory", "Turntable · Ivory", false),
    Tape("tape.original", "Cassette · Original", false),
    Portable("tape.portable", "Cassette · Portable", false),
    Deck("tape.deck", "Cassette · Silver deck", false),
    ClearCD("cd.clear", "CD · Clear lid", false),
    PortableCD("cd.portable", "CD · Portable", false),
    Stereo("stereo", "Stereo levels", false),
    Spectrum("spectrum", "Frequency spectrum"),
    Mirror("mirror", "Mirrored bars"),
    Radial("radial", "Radial spectrum"),
    History("history", "Level history", false),
    Aurora("aurora", "Aurora ribbons"),
    Prism("prism", "Prism bloom"),
    WinampBars("winamp.bars", "Classic peak-hold bars"),
    PhosphorScope("phosphor.scope", "Phosphor oscilloscope"),
    PlasmaFlow("plasma.flow", "Plasma flow"),
    AmbientHalo("ambient.halo", "Ambient halo");

    val turntable get() = this == Walnut || this == Studio || this == Ivory
    val cassette get() = this == Tape || this == Portable || this == Deck
    val disc get() = this == ClearCD || this == PortableCD
    val audioReactive get() = this != None && !turntable && !cassette && !disc

    fun label(language: AppLanguage) = when (this) {
        None -> language[InterfaceLabel.VisualNone]
        Stereo -> language[InterfaceLabel.VisualStereo]
        Spectrum -> language[InterfaceLabel.VisualSpectrum]
        Mirror -> language[InterfaceLabel.VisualMirror]
        Radial -> language[InterfaceLabel.VisualRadial]
        History -> language[InterfaceLabel.VisualHistory]
        Aurora -> language[InterfaceLabel.VisualAurora]
        Prism -> language[InterfaceLabel.VisualPrism]
        WinampBars -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Barres à crête classique"
            AppLanguage.es -> "Barras con pico clásico"
            AppLanguage.de -> "Klassische Peak-Hold-Balken"
            AppLanguage.it -> "Barre a picco classico"
            AppLanguage.ja -> "クラシックピークバー"
        }
        PhosphorScope -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Oscilloscope phosphore"
            AppLanguage.es -> "Osciloscopio de fósforo"
            AppLanguage.de -> "Phosphor-Oszilloskop"
            AppLanguage.it -> "Oscilloscopio al fosforo"
            AppLanguage.ja -> "蛍光オシロスコープ"
        }
        PlasmaFlow -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Flux plasma"
            AppLanguage.es -> "Flujo de plasma"
            AppLanguage.de -> "Plasmafluss"
            AppLanguage.it -> "Flusso al plasma"
            AppLanguage.ja -> "プラズマフロー"
        }
        AmbientHalo -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Halo ambiant"
            AppLanguage.es -> "Halo ambiental"
            AppLanguage.de -> "Umgebungs-Halo"
            AppLanguage.it -> "Alone ambientale"
            AppLanguage.ja -> "アンビエントハロー"
        }
        else -> title
    }

    fun signal(last: Visualizer) = when {
        audioReactive -> this
        last.audioReactive -> last
        else -> Spectrum
    }

    val nextSignal: Visualizer get() {
        val index = signalCycle.indexOf(this)
        return if (index < 0) signalCycle.first() else signalCycle[(index + 1) % signalCycle.size]
    }

    companion object {
        private val signalCycle = listOf(
            Stereo, Spectrum, Mirror, Radial, History,
            WinampBars, PhosphorScope, PlasmaFlow, AmbientHalo,
            Aurora, Prism
        )

        fun restore(key: String?) = entries.firstOrNull { it.key == key } ?: None
    }
}

enum class Light(val colors: List<Int>) {
    Rainbow(listOf(0xff6555, 0xffc253, 0xd1fa69, 0x52f6b9, 0x49d5ff, 0x5e7eff, 0xb266ff, 0xff6cd2)),
    Cool(listOf(0x6d69ff, 0x63b8ff, 0x74f9eb)),
    Warm(listOf(0xff6fca, 0xff7c92, 0xffd16e)),
    Echo(listOf(0xff6fca, 0xff7c92, 0xffd16e, 0x6d69ff, 0x63b8ff, 0x74f9eb)),
    Meter(listOf(0x776dff, 0x5ecaff, 0x68ffd5, 0xb3fc84, 0xffce65, 0xff648d)),
    White(listOf(0xf1f6ff, 0xf1f6ff))
}

/** 1000-unit square, so the same paths fit the phone cover and TV display. */
data class PlotPoint(val x: Double, val y: Double)
data class LightPath(val points: List<PlotPoint>, val light: Light, val width: Double, val alpha: Double,
                     val dash: Double = 0.0, val fill: Double = 0.0, val base: Double? = null)

class VisualTrace(val mode: Visualizer) {
    private val frames = ArrayDeque<DoubleArray>()
    val size get() = frames.size

    /** Band bytes are already scaled from -60 to 0 dB. Stereo input is linear RMS. */
    fun sample(values: DoubleArray?) {
        if (!mode.audioReactive || values == null || values.size != (if (mode.bands) 8 else 2) ||
            values.any { !it.isFinite() || it !in 0.0..1.0 }) {
            frames.clear()
            return
        }
        val value = if (mode.bands) values.copyOf() else
            DoubleArray(2) { (1 + log10(max(0.001, values[it])) / 3).coerceIn(0.0, 1.0) }
        frames.addLast(value)
        if (frames.size > 48) frames.removeFirst()
    }

    private fun curve(frame: DoubleArray, t: Double, loop: Boolean = false): Double {
        val pos = t * (if (loop) 8 else 7)
        val left = pos.toInt()
        val u = pos - left
        val a = frame[left % 8]
        return a + (frame[(left + 1) % 8] - a) * u * u * (3 - 2 * u)
    }

    fun paths(blend: Double = 1.0): List<LightPath> {
        val target = frames.lastOrNull() ?: return emptyList()
        val before = frames.getOrNull(frames.lastIndex - 1) ?: target
        val levels = DoubleArray(target.size) { before[it] + (target[it] - before[it]) * blend }
        val paths = mutableListOf<LightPath>()
        fun line(x: Double, y: Double, endX: Double, endY: Double, light: Light, width: Double, alpha: Double, dash: Double = 0.0) {
            paths.add(LightPath(listOf(PlotPoint(x, y), PlotPoint(endX, endY)), light, width, alpha, dash))
        }
        when (mode) {
            Visualizer.None, Visualizer.Walnut, Visualizer.Studio, Visualizer.Ivory,
            Visualizer.Tape, Visualizer.Portable, Visualizer.Deck, Visualizer.ClearCD, Visualizer.PortableCD -> Unit
            Visualizer.Stereo -> for (i in 0..1) {
                val y = 395.0 + 210 * i
                line(160.0, y, 880.0, y, Light.Meter, 76.0, 0.12, 22.5)
                line(160.0, y, 160 + 720 * levels[i], y, Light.Meter, 76.0, 1.0, 22.5)
            }
            Visualizer.Spectrum, Visualizer.Mirror -> {
                val mirror = mode == Visualizer.Mirror
                val base = if (mirror) 500.0 else 655.0
                line(64.0, base, 936.0, base, Light.Rainbow, 3.0, 0.52)
                for (i in 0..47) {
                    val x = 77.0 + 18 * i
                    val h = curve(levels, i / 47.0).pow(1.22) * (if (mirror) 384 else 510)
                    line(x, base - 5, x, base - 5 - h, Light.Rainbow, 13.0, 0.98, 18.0)
                    if (h > 16) line(x, base - 6 - h, x, base - 10 - h, Light.White, 13.0, 0.85)
                    line(x, base + 5, x, base + 5 + h * (if (mirror) 1.0 else 0.47),
                        if (mirror) Light.Echo else Light.Rainbow, 13.0, if (mirror) 0.78 else 0.22, if (mirror) 18.0 else 10.0)
                }
            }
            Visualizer.Radial -> for (i in 0..71) {
                val t = i / 71.0
                val angle = PI * (0.65 + t * 1.7)
                val x = cos(angle)
                val y = sin(angle)
                val r = 196 + curve(levels, t) * 240
                line(500 + x * 190, 500 + y * 190, 500 + x * r, 500 + y * r, Light.Rainbow, 11.0, 0.98)
                line(500 + x * 164, 500 + y * 164, 500 + x * 171, 500 + y * 171, Light.White, 4.0, 0.55)
            }
            Visualizer.History -> {
                line(65.0, 500.0, 935.0, 500.0, Light.White, 2.0, 0.26)
                if (size > 1) for (channel in 0..1) {
                    val trace = frames.mapIndexed { i, v ->
                        val height = (if (i == frames.lastIndex) levels else v)[channel].pow(1.6)
                        PlotPoint(935 - (frames.lastIndex - i) * 870.0 / 47, 500 + height * (if (channel == 0) -410 else 410))
                    }
                    paths.add(LightPath(trace, if (channel == 0) Light.Cool else Light.Warm, 5.0, 1.0, fill = 0.25, base = 500.0))
                }
            }
            Visualizer.Aurora -> for (age in min(10, size - 1) downTo 0) {
                val data = if (age == 0) levels else frames[frames.lastIndex - age]
                val depth = age / 10.0
                val base = 780 - depth * 390
                val trace = (0..80).map {
                    val t = it / 80.0
                    PlotPoint(500 + (t - 0.5) * (860 - 190 * depth), base - curve(data, t) * (505 - 200 * depth))
                }
                paths.add(LightPath(trace, Light.Rainbow, if (age == 0) 6.0 else 3.0, 1 - 0.79 * depth,
                    fill = 0.057 - depth * 0.04, base = base))
            }
            Visualizer.Prism -> for ((layer, age) in listOf(8, 4, 2, 0).withIndex()) {
                if (age >= size) continue
                val data = if (age == 0) levels else frames[frames.lastIndex - age]
                val trace = (0..96).map {
                    val t = it / 96.0
                    val angle = PI * (2 * t - 0.5)
                    val radius = (0.70 + layer * 0.10) * (90 + 340 * curve(data, t, true))
                    PlotPoint(500 + cos(angle) * radius, 500 + sin(angle) * radius)
                }
                paths.add(LightPath(trace, Light.Rainbow, 3.0 + layer, 0.34 + 0.21 * layer, fill = 0.045 + 0.036 * layer))
            }
            Visualizer.WinampBars -> {
                val base = 840.0
                val maxHeight = 680.0
                line(68.0, base, 932.0, base, Light.Meter, 3.0, 0.45)
                for (i in 0..23) {
                    val t = i / 23.0
                    val x = 94.0 + i * 35.3
                    val level = curve(levels, t).pow(1.15)
                    var peak = level
                    val lookback = min(14, size - 1)
                    for (age in 1..lookback) {
                        val past = curve(frames[frames.lastIndex - age], t).pow(1.15) - age * 0.038
                        if (past > peak) peak = past
                    }
                    val h = (level * maxHeight).coerceIn(0.0, maxHeight)
                    val peakY = (base - 14.0 - peak.coerceIn(0.0, 1.0) * maxHeight).coerceIn(120.0, base - 12.0)
                    if (h > 4.0) line(x, base - 6.0, x, base - 6.0 - h, Light.Meter, 22.0, 0.96, 28.0)
                    line(x - 11.0, peakY, x + 11.0, peakY, Light.White, 6.0, 0.94)
                }
            }
            Visualizer.PhosphorScope -> {
                line(70.0, 500.0, 930.0, 500.0, Light.Cool, 2.0, 0.22)
                for (age in min(4, size - 1) downTo 0) {
                    val data = if (age == 0) levels else frames[frames.lastIndex - age]
                    val decay = 1.0 - age * 0.2
                    val trace = (0..84).map { idx ->
                        val t = idx / 84.0
                        val wave = data.indices.sumOf { band ->
                            val freq = 1.0 + band * 1.4
                            val amp = data[band] * (0.42 - band * 0.032)
                            sin(t * PI * 2.0 * freq + age * 0.35 + band * 0.6) * amp
                        }
                        val y = (500.0 - wave * 320.0).coerceIn(80.0, 920.0)
                        PlotPoint(75.0 + t * 850.0, y)
                    }
                    paths.add(LightPath(trace, if (age == 0) Light.Cool else Light.Meter, if (age == 0) 5.0 else 3.0, (0.28 + 0.68 * decay).coerceIn(0.0, 1.0)))
                }
            }
            Visualizer.PlasmaFlow -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val treble = (levels[5] + levels[6] + levels[7]) / 3.0
                for (layer in 0..2) {
                    val light = when (layer) {
                        0 -> Light.Cool
                        1 -> Light.Warm
                        else -> Light.Echo
                    }
                    val base = 680.0 - layer * 130.0
                    val trace = (0..72).map { idx ->
                        val t = idx / 72.0
                        val carrier = sin(t * PI * (2.0 + layer) + bass * 2.4 + layer * 0.9) * (95.0 + 135.0 * bass)
                        val harmonic = cos(t * PI * (5.0 + layer * 2) - treble * 3.1) * (40.0 + 95.0 * mid)
                        val y = (base - curve(levels, t) * 180.0 + carrier + harmonic).coerceIn(70.0, 930.0)
                        PlotPoint(65.0 + t * 870.0, y)
                    }
                    paths.add(LightPath(trace, light, 5.0 + layer, 0.55 + 0.15 * layer, fill = 0.09 + 0.04 * layer, base = 930.0))
                }
            }
            Visualizer.AmbientHalo -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val energy = levels.average()
                for (ring in 0..3) {
                    val baseRadius = 115.0 + ring * 82.0 + bass * 42.0
                    val light = if (ring % 2 == 0) Light.Cool else Light.Rainbow
                    val trace = (0..96).map { idx ->
                        val t = idx / 96.0
                        val angle = PI * (2.0 * t - 0.5)
                        val petal = sin(angle * (6.0 + ring * 2)) * (12.0 + 38.0 * energy)
                        val r = (baseRadius + curve(levels, t, true) * 58.0 + petal).coerceIn(40.0, 460.0)
                        PlotPoint(500.0 + cos(angle) * r, 500.0 + sin(angle) * r)
                    }
                    paths.add(LightPath(trace, light, 3.0 + (3 - ring), (0.35 + 0.16 * (3 - ring)).coerceIn(0.0, 1.0), fill = 0.035 + 0.02 * ring))
                }
            }
        }
        return paths
    }
}
