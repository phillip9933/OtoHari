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
    AmbientHalo("ambient.halo", "Ambient halo"),
    Stargate3D("stargate.3d", "Stargate 3D"),
    NebulaWarp("nebula.warp", "Nebula warp"),
    FrequencyPeaks("frequency.peaks", "3D frequency peaks"),
    SilkPhase("silk.phase", "Silk phase scope"),
    CoronaHalo("corona.halo", "Solar corona"),
    Kaleidoscope("kaleidoscope", "Crystal kaleidoscope"),
    GalaxyDrift("galaxy.drift", "Spiral galaxy"),
    Spectrogram("spectrogram", "Hi-res spectrogram"),
    LaserGrid("laser.grid", "Synthwave grid"),
    FloatingDiscs3D("discs.3d", "Floating discs 3D"),
    EmberFlow("ember.flow", "Ember flow"),
    PrismBloom("prism.bloom", "Prism bloom");

    val turntable get() = this == Walnut || this == Studio || this == Ivory
    val cassette get() = this == Tape || this == Portable || this == Deck
    val disc get() = this == ClearCD || this == PortableCD
    val audioReactive get() = this != None && !turntable && !cassette && !disc
    val legacy get() = this in legacyEntries
    val upgraded get() = when (this) {
        Stereo -> SilkPhase
        Spectrum -> WinampBars
        Mirror -> FrequencyPeaks
        Radial -> CoronaHalo
        History -> Spectrogram
        Aurora -> NebulaWarp
        Prism -> Kaleidoscope
        else -> this
    }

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
        Stargate3D -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Portail 3D"
            AppLanguage.es -> "Portal estelar 3D"
            AppLanguage.de -> "Sternentor 3D"
            AppLanguage.it -> "Portale 3D"
            AppLanguage.ja -> "スターゲイト 3D"
        }
        NebulaWarp -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Distorsion nébulaire"
            AppLanguage.es -> "Distorsión nebular"
            AppLanguage.de -> "Nebel-Warp"
            AppLanguage.it -> "Distorsione nebulosa"
            AppLanguage.ja -> "ネビュラワープ"
        }
        FrequencyPeaks -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Crêtes de fréquence 3D"
            AppLanguage.es -> "Cimas de frecuencia 3D"
            AppLanguage.de -> "3D-Frequenzgipfel"
            AppLanguage.it -> "Picchi di frequenza 3D"
            AppLanguage.ja -> "3D 周波数ピーク"
        }
        SilkPhase -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Oscilloscope de phase soyeux"
            AppLanguage.es -> "Osciloscopio de fase sedoso"
            AppLanguage.de -> "Seiden-Phasenoszilloskop"
            AppLanguage.it -> "Oscilloscopio di fase setoso"
            AppLanguage.ja -> "シルク位相スコープ"
        }
        CoronaHalo -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Couronne solaire"
            AppLanguage.es -> "Corona solar"
            AppLanguage.de -> "Sonnenkorona"
            AppLanguage.it -> "Corona solare"
            AppLanguage.ja -> "太陽コロナ"
        }
        Kaleidoscope -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Kaléidoscope cristallin"
            AppLanguage.es -> "Caleidoscopio cristalino"
            AppLanguage.de -> "Kristall-Kaleidoskop"
            AppLanguage.it -> "Caleidoscopio cristallino"
            AppLanguage.ja -> "クリスタル万華鏡"
        }
        GalaxyDrift -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Galaxie spirale"
            AppLanguage.es -> "Galaxia espiral"
            AppLanguage.de -> "Spiralgalaxie"
            AppLanguage.it -> "Galassia a spirale"
            AppLanguage.ja -> "渦巻銀河"
        }
        Spectrogram -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Spectrogramme HD"
            AppLanguage.es -> "Espectrograma HD"
            AppLanguage.de -> "HD-Spektrogramm"
            AppLanguage.it -> "Spettrogramma HD"
            AppLanguage.ja -> "高精細スペクトログラム"
        }
        LaserGrid -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Grille synthwave"
            AppLanguage.es -> "Cuadrícula synthwave"
            AppLanguage.de -> "Synthwave-Gitter"
            AppLanguage.it -> "Griglia synthwave"
            AppLanguage.ja -> "シンセウェーブグリッド"
        }
        FloatingDiscs3D -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Disques flottants 3D"
            AppLanguage.es -> "Discos flotantes 3D"
            AppLanguage.de -> "Schwebende Scheiben 3D"
            AppLanguage.it -> "Dischi fluttuanti 3D"
            AppLanguage.ja -> "フローティングディスク 3D"
        }
        EmberFlow -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Flux de braises"
            AppLanguage.es -> "Flujo de brasas"
            AppLanguage.de -> "Glutfluss"
            AppLanguage.it -> "Flusso di braci"
            AppLanguage.ja -> "エンバーフロー"
        }
        PrismBloom -> when (language) {
            AppLanguage.en -> title
            AppLanguage.fr -> "Réfraction du prisme"
            AppLanguage.es -> "Refracción de prisma"
            AppLanguage.de -> "Prismenbrechung"
            AppLanguage.it -> "Rifrazione del prisma"
            AppLanguage.ja -> "プリズムリフラクション"
        }
        else -> title
    }

    fun signal(last: Visualizer) = when {
        audioReactive -> upgraded
        last.audioReactive -> last.upgraded
        else -> WinampBars
    }

    val nextSignal: Visualizer get() {
        val index = signalCycle.indexOf(upgraded)
        return if (index < 0) signalCycle.first() else signalCycle[(index + 1) % signalCycle.size]
    }

    companion object {
        private val legacyEntries = setOf(Stereo, Spectrum, Mirror, Radial, History, Aurora, Prism)

        val activeSignals: List<Visualizer> = listOf(
            WinampBars, PhosphorScope, PlasmaFlow, AmbientHalo,
            Stargate3D, NebulaWarp, FrequencyPeaks, SilkPhase,
            CoronaHalo, Kaleidoscope, GalaxyDrift, Spectrogram, LaserGrid,
            FloatingDiscs3D, EmberFlow, PrismBloom
        )

        private val signalCycle = activeSignals

        fun restore(key: String?) = (entries.firstOrNull { it.key == key } ?: None).upgraded
    }
}

enum class VisualPalette(
    val key: String,
    val title: String,
    val primaryArgb: Int?,
    val secondaryArgb: Int?,
    val glowArgb: Int?
) {
    Auto("auto", "Theme", null, null, null),
    Lime("lime", "OtoHari Lime", 0xFFB8EF64.toInt(), 0xFF52F6B9.toInt(), 0xFFD1FA69.toInt()),
    Neon("neon", "Electric Neon", 0xFF49D5FF.toInt(), 0xFFFF6CD2.toInt(), 0xFFB266FF.toInt()),
    Amber("amber", "Warm Amber", 0xFFFFC253.toInt(), 0xFFFF6555.toInt(), 0xFFFFE082.toInt()),
    Cyan("cyan", "Ice Cyan", 0xFF58E0FF.toInt(), 0xFF6D69FF.toInt(), 0xFF74F9EB.toInt());

    companion object {
        fun restore(key: String?) = entries.firstOrNull { it.key == key } ?: Auto
    }
}

enum class VisualSpeed(val key: String, val title: String, val multiplier: Float) {
    Chill("chill", "Chill · 0.6×", 0.6f),
    Normal("normal", "Normal · 1.0×", 1.0f),
    Energetic("energetic", "Energetic · 1.5×", 1.5f);

    companion object {
        fun restore(key: String?) = entries.firstOrNull { it.key == key } ?: Normal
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
            Visualizer.Stargate3D -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                for (ring in 0..9) {
                    val z = 0.12 + ring * 0.095
                    val scale = 1.0 / (0.35 + z * 1.85)
                    val radius = (320.0 * scale * (1.0 + bass * 0.18 + curve(levels, ring / 9.0) * 0.12)).coerceIn(28.0, 465.0)
                    val rot = (if (ring % 2 == 0) 1.0 else -1.0) * (mid * 0.8 + ring * 0.22)
                    val sides = if (ring % 2 == 0) 8 else 32
                    val pts = (0..sides).map { v ->
                        val a = rot + v * (2.0 * PI / sides)
                        PlotPoint((500.0 + cos(a) * radius).coerceIn(20.0, 980.0), (500.0 + sin(a) * radius).coerceIn(20.0, 980.0))
                    }
                    val alpha = (0.92 - ring * 0.072).coerceIn(0.18, 0.96)
                    paths.add(LightPath(pts, if (ring % 3 == 0) Light.Cool else Light.Meter, (5.5 - ring * 0.35).coerceAtLeast(1.8), alpha))
                }
            }
            Visualizer.NebulaWarp -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                for (arm in 0..5) {
                    val baseAngle = arm * (PI / 3.0) + mid * 0.85
                    val trace = (0..32).map { step ->
                        val t = step / 32.0
                        val r = 28.0 + t * (390.0 + bass * 45.0)
                        val theta = baseAngle + t * (2.5 + bass * 1.4) + sin(t * 5.0) * (0.25 + mid * 0.3)
                        PlotPoint((500.0 + cos(theta) * r).coerceIn(20.0, 980.0), (500.0 + sin(theta) * r).coerceIn(20.0, 980.0))
                    }
                    paths.add(LightPath(trace, if (arm % 2 == 0) Light.Echo else Light.Cool, 4.5, 0.78))
                }
            }
            Visualizer.FrequencyPeaks -> {
                val rows = min(10, size)
                for (row in rows - 1 downTo 0) {
                    val data = if (row == 0) levels else frames[frames.lastIndex - row]
                    val z = if (rows <= 1) 0.0 else row / (rows - 1.0)
                    val persp = 1.0 / (1.0 + z * 2.1)
                    val baseY = 820.0 - (1.0 - persp) * 560.0
                    val halfSpan = 435.0 * (1.0 - z * 0.52)
                    val trace = (0..28).map { col ->
                        val t = col / 28.0
                        val peak = curve(data, t) * 320.0 * persp
                        val x = (500.0 + (t - 0.5) * 2.0 * halfSpan).coerceIn(20.0, 980.0)
                        val y = (baseY - peak).coerceIn(40.0, 950.0)
                        PlotPoint(x, y)
                    }
                    paths.add(LightPath(trace, if (row == 0) Light.Meter else Light.Cool, if (row == 0) 5.0 else 2.8, (0.95 - z * 0.65).coerceIn(0.2, 0.95), fill = 0.06, base = baseY.coerceIn(40.0, 950.0)))
                }
            }
            Visualizer.SilkPhase -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val treble = (levels[5] + levels[6] + levels[7]) / 3.0
                for (echo in min(5, size - 1) downTo 0) {
                    val data = if (echo == 0) levels else frames[frames.lastIndex - echo]
                    val eBass = (data[0] + data[1]) * 0.5
                    val eMid = (data[2] + data[3] + data[4]) / 3.0
                    val trace = (0..72).map { idx ->
                        val t = (idx / 72.0) * 2.0 * PI
                        val rx = 180.0 + eBass * 220.0
                        val ry = 180.0 + eMid * 220.0
                        val x = (500.0 + sin(2.0 * t + echo * 0.25 + bass) * rx).coerceIn(20.0, 980.0)
                        val y = (500.0 + sin(3.0 * t + echo * 0.18 + treble * 1.6 + mid) * ry).coerceIn(20.0, 980.0)
                        PlotPoint(x, y)
                    }
                    paths.add(LightPath(trace, if (echo == 0) Light.Cool else Light.Echo, if (echo == 0) 5.0 else 2.5, (0.92 - echo * 0.14).coerceIn(0.18, 0.92)))
                }
            }
            Visualizer.CoronaHalo -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val energy = levels.average()
                val coreR = 135.0 + bass * 45.0
                val ring = (0..64).map { idx ->
                    val t = idx / 64.0
                    val angle = t * 2.0 * PI
                    val r = (coreR + curve(levels, t, true) * 260.0).coerceIn(40.0, 465.0)
                    PlotPoint((500.0 + cos(angle) * r).coerceIn(20.0, 980.0), (500.0 + sin(angle) * r).coerceIn(20.0, 980.0))
                }
                paths.add(LightPath(ring, Light.Warm, 5.5, 0.92, fill = 0.08 + 0.08 * energy))
                for (i in 0 until 24) {
                    val t = i / 24.0
                    val angle = t * 2.0 * PI
                    val len = (coreR + 30.0 + curve(levels, t, true) * 290.0).coerceIn(coreR + 10.0, 470.0)
                    line(500.0 + cos(angle) * coreR, 500.0 + sin(angle) * coreR,
                        (500.0 + cos(angle) * len).coerceIn(20.0, 980.0), (500.0 + sin(angle) * len).coerceIn(20.0, 980.0),
                        Light.Warm, 4.0, 0.78)
                }
            }
            Visualizer.Kaleidoscope -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val treble = (levels[5] + levels[6] + levels[7]) / 3.0
                for (layer in 0..2) {
                    val pts = (0..32).map { step ->
                        val angle = step * (2.0 * PI / 32.0) + layer * 0.25 + mid * 0.4
                        val fold = abs(cos(angle * 4.0))
                        val r = ((110.0 + layer * 95.0) + fold * (90.0 + bass * 140.0 + treble * 70.0)).coerceIn(35.0, 465.0)
                        PlotPoint((500.0 + cos(angle) * r).coerceIn(20.0, 980.0), (500.0 + sin(angle) * r).coerceIn(20.0, 980.0))
                    }
                    paths.add(LightPath(pts, if (layer == 1) Light.Rainbow else Light.Cool, 4.0 - layer * 0.6, 0.88 - layer * 0.18, fill = 0.06))
                }
            }
            Visualizer.GalaxyDrift -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val energy = levels.average()
                for (arm in 0..2) {
                    val offset = arm * (2.0 * PI / 3.0) + energy * 0.9
                    val trace = (0..36).map { step ->
                        val t = step / 36.0
                        val r = 24.0 + t * (405.0 + bass * 40.0)
                        val theta = offset + t * 3.1
                        val x = (500.0 + cos(theta) * r).coerceIn(20.0, 980.0)
                        val y = (500.0 + sin(theta) * r * 0.72).coerceIn(20.0, 980.0)
                        PlotPoint(x, y)
                    }
                    paths.add(LightPath(trace, if (arm == 0) Light.Cool else Light.Rainbow, 5.5, 0.86))
                }
            }
            Visualizer.Spectrogram -> {
                val rows = min(8, size)
                for (row in 0 until rows) {
                    val data = if (row == 0) levels else frames[frames.lastIndex - row]
                    val yBase = 760.0 - row * 78.0
                    val trace = (0..32).map { col ->
                        val t = col / 32.0
                        val amp = curve(data, t) * (if (row == 0) 180.0 else 65.0)
                        PlotPoint(65.0 + t * 870.0, (yBase - amp).coerceIn(45.0, 920.0))
                    }
                    paths.add(LightPath(trace, Light.Meter, if (row == 0) 5.5 else 3.0, (0.95 - row * 0.09).coerceIn(0.25, 0.95), fill = if (row == 0) 0.14 else 0.04, base = yBase))
                }
            }
            Visualizer.LaserGrid -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val horizonY = 440.0
                line(60.0, horizonY, 940.0, horizonY, Light.Echo, 4.0, 0.92)
                for (i in -5..5) {
                    val endX = (500.0 + i * 88.0).coerceIn(40.0, 960.0)
                    line(500.0, horizonY, endX, 940.0, Light.Cool, 2.5, 0.7)
                }
                for (row in 1..6) {
                    val frac = row / 6.0
                    val y = horizonY + (940.0 - horizonY) * frac * frac
                    line(60.0, y, 940.0, y, Light.Echo, 2.5, (0.3 + 0.65 * frac).coerceIn(0.0, 1.0))
                }
                val sunR = 135.0 + bass * 48.0
                val sun = (0..40).map { step ->
                    val a = PI + (step / 40.0) * PI
                    PlotPoint((500.0 + cos(a) * sunR).coerceIn(40.0, 960.0), (horizonY - 6.0 + sin(a) * sunR).coerceIn(40.0, horizonY))
                }
                paths.add(LightPath(sun, Light.Warm, 5.0, 0.94, fill = 0.18 + 0.12 * mid, base = horizonY))
            }
            Visualizer.FloatingDiscs3D -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                for (disc in 0 until 14) {
                    val seed = (disc * 0.6180339) % 1.0
                    val z = 0.25 + 0.75 * seed
                    val persp = 1.0 / (0.45 + z * 0.95)
                    val angle = seed * 2.0 * PI * 3.0 + bass * 0.8 + mid * 0.5
                    val orbitR = (110.0 + 220.0 * seed) * (1.0 + 0.2 * bass)
                    val cx = 500.0 + cos(angle) * orbitR * persp
                    val cy = 500.0 + sin(angle * 0.85) * orbitR * 0.78 * persp
                    val band = curve(levels, disc / 13.0)
                    val r = (70.0 + 45.0 * (disc % 4) / 3.0) * persp * (0.85 + 0.45 * band)
                    val tilt = 0.45 + 0.45 * abs(cos(disc * 1.1 + mid))
                    val pts = (0..24).map { step ->
                        val a = step * (2.0 * PI / 24.0)
                        PlotPoint((cx + cos(a) * r).coerceIn(20.0, 980.0), (cy + sin(a) * r * tilt).coerceIn(20.0, 980.0))
                    }
                    paths.add(LightPath(pts, if (disc % 2 == 0) Light.Cool else Light.Echo, (2.2 + persp * 1.6).coerceAtLeast(1.5), (0.95 - z * 0.55).coerceIn(0.25, 0.95), fill = 0.08))
                }
            }
            Visualizer.EmberFlow -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val treble = (levels[5] + levels[6] + levels[7]) / 3.0
                for (ribbon in 0 until 7) {
                    val baseX = 500.0 + (ribbon - 3.0) * 86.0
                    val amp = curve(levels, ribbon / 6.0)
                    val topY = (140.0 + abs(ribbon - 3.0) * 45.0 - amp * 85.0 - bass * 35.0).coerceIn(55.0, 760.0)
                    val trace = (0..24).map { step ->
                        val t = step / 24.0
                        val y = 920.0 - t * (920.0 - topY)
                        val sway = sin(t * 4.2 + ribbon * 1.1 + mid * 2.2) * (32.0 + 48.0 * treble) * t
                        PlotPoint((baseX * (1.0 - 0.18 * t) + 500.0 * 0.18 * t + sway).coerceIn(20.0, 980.0), y.coerceIn(20.0, 980.0))
                    }
                    paths.add(LightPath(trace, Light.Warm, 4.5, (0.55 + 0.4 * amp).coerceIn(0.2, 0.95)))
                }
            }
            Visualizer.PrismBloom -> {
                val bass = (levels[0] + levels[1]) * 0.5
                val mid = (levels[2] + levels[3] + levels[4]) / 3.0
                val treble = (levels[5] + levels[6] + levels[7]) / 3.0
                val prismR = 135.0 + bass * 42.0
                val rot = mid * 0.85
                val crystal = (0..6).map { v ->
                    val a = rot + v * (2.0 * PI / 6.0)
                    PlotPoint((500.0 + cos(a) * prismR).coerceIn(20.0, 980.0), (500.0 + sin(a) * prismR).coerceIn(20.0, 980.0))
                }
                paths.add(LightPath(crystal, Light.White, 5.0, 0.92, fill = 0.12))
                for (ray in 0 until 12) {
                    val t = ray / 11.0
                    val a = rot + ray * (2.0 * PI / 12.0)
                    val len = (prismR + 90.0 + curve(levels, t, true) * 240.0 + treble * 60.0).coerceIn(prismR + 20.0, 470.0)
                    line(500.0 + cos(a) * prismR, 500.0 + sin(a) * prismR,
                        (500.0 + cos(a) * len).coerceIn(20.0, 980.0), (500.0 + sin(a) * len).coerceIn(20.0, 980.0),
                        Light.Rainbow, 4.0, 0.85)
                }
            }
        }
        return paths
    }
}
