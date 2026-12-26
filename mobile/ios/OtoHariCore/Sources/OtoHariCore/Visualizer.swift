import Foundation

public enum Visualizer: String, CaseIterable, Sendable, Identifiable {
    public var id: String { rawValue }
    case none
    case walnut = "vinyl.walnut", studio = "vinyl.studio", ivory = "vinyl.ivory"
    case tape = "tape.original", portable = "tape.portable", deck = "tape.deck"
    case clearCD = "cd.clear", portableCD = "cd.portable"
    case stereo, spectrum, mirror, radial, history, aurora, prism
    case winampBars, phosphorScope, plasmaFlow, ambientHalo
    case stargate3D = "stargate.3d"
    case nebulaWarp = "nebula.warp"
    case frequencyPeaks = "frequency.peaks"
    case silkPhase = "silk.phase"
    case coronaHalo = "corona.halo"
    case kaleidoscope = "kaleidoscope"
    case galaxyDrift = "galaxy.drift"
    case spectrogram = "spectrogram"
    case laserGrid = "laser.grid"
    case floatingDiscs3D = "discs.3d"
    case emberFlow = "ember.flow"
    case prismBloom = "prism.bloom"
    public var cassette: Bool { self == .tape || self == .portable || self == .deck }
    public var disc: Bool { self == .clearCD || self == .portableCD }
    public var turntable: Bool { self == .walnut || self == .studio || self == .ivory }
    public var isLegacy: Bool {
        switch self {
        case .stereo, .spectrum, .mirror, .radial, .history, .aurora, .prism:
            return true
        default:
            return false
        }
    }
    public var upgraded: Visualizer {
        switch self {
        case .stereo: return .silkPhase
        case .spectrum: return .winampBars
        case .mirror: return .frequencyPeaks
        case .radial: return .coronaHalo
        case .history: return .spectrogram
        case .aurora: return .nebulaWarp
        case .prism: return .kaleidoscope
        default: return self
        }
    }
    public var audioReactive: Bool { self != .none && !turntable && !cassette && !disc }
    // Playback can replace the artwork with a live signal. Decks belong to a
    // saved artwork tile, even on devices with an old global deck preference.
    public var playbackMode: Visualizer { audioReactive ? upgraded : .none }
    public static var activeSignals: [Visualizer] {
        allCases.filter { $0.audioReactive && !$0.isLegacy }
    }
    public static func restore(_ rawValue: String?) -> Visualizer {
        guard let rawValue, let mode = Visualizer(rawValue: rawValue) else { return .none }
        return mode.upgraded
    }
    public static let preference = "otohari.player.visualizer-mode"
    public static let signalPreference = preference + ".signal"
    public static let artworkPreference = preference + ".artwork"

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .none: return language[.visualNone]
        case .stereo: return language[.visualStereo]
        case .spectrum: return language[.visualSpectrum]
        case .mirror: return language[.visualMirror]
        case .radial: return language[.visualRadial]
        case .history: return language[.visualHistory]
        case .aurora: return language[.visualAurora]
        case .prism: return language[.visualPrism]
        case .winampBars:
            switch language {
            case .en: return title
            case .fr: return "Barres rétro à crête"
            case .es: return "Barras clásicas con pico"
            case .de: return "Klassische Peak-Hold-Balken"
            case .it: return "Barre classiche peak-hold"
            case .ja: return "クラシックピークホールド"
            }
        case .phosphorScope:
            switch language {
            case .en: return title
            case .fr: return "Oscilloscope phosphore"
            case .es: return "Osciloscopio de fósforo"
            case .de: return "Phosphor-Oszilloskop"
            case .it: return "Oscilloscopio al fosforo"
            case .ja: return "蛍光オシロスコープ"
            }
        case .plasmaFlow:
            switch language {
            case .en: return title
            case .fr: return "Flux plasma"
            case .es: return "Flujo de plasma"
            case .de: return "Plasmafluss"
            case .it: return "Flusso plasma"
            case .ja: return "プラズマフロー"
            }
        case .ambientHalo:
            switch language {
            case .en: return title
            case .fr: return "Halo ambiant"
            case .es: return "Halo ambiental"
            case .de: return "Ambient-Halo"
            case .it: return "Alone ambientale"
            case .ja: return "アンビエントハロー"
            }
        case .stargate3D:
            switch language {
            case .en: return title
            case .fr: return "Portail 3D Stargate"
            case .es: return "Portal 3D Stargate"
            case .de: return "3D-Stargate-Tunnel"
            case .it: return "Portale 3D Stargate"
            case .ja: return "スターゲイト 3D"
            }
        case .nebulaWarp:
            switch language {
            case .en: return title
            case .fr: return "Distorsion nébuleuse"
            case .es: return "Distorsión nebular"
            case .de: return "Nebel-Warp"
            case .it: return "Distorsione nebulosa"
            case .ja: return "星雲ワープ"
            }
        case .frequencyPeaks:
            switch language {
            case .en: return title
            case .fr: return "Crêtes de fréquences 3D"
            case .es: return "Picos de frecuencia 3D"
            case .de: return "3D-Frequenzgipfel"
            case .it: return "Picchi di frequenza 3D"
            case .ja: return "3D 周波数ピーク"
            }
        case .silkPhase:
            switch language {
            case .en: return title
            case .fr: return "Oscilloscope soie en phase"
            case .es: return "Osciloscopio de fase seda"
            case .de: return "Seiden-Phasenoszilloskop"
            case .it: return "Oscilloscopio di fase seta"
            case .ja: return "シルク位相スコープ"
            }
        case .coronaHalo:
            switch language {
            case .en: return title
            case .fr: return "Couronne solaire"
            case .es: return "Corona solar"
            case .de: return "Sonnenkorona"
            case .it: return "Corona solare"
            case .ja: return "太陽コロナ"
            }
        case .kaleidoscope:
            switch language {
            case .en: return title
            case .fr: return "Kaléidoscope cristal"
            case .es: return "Caleidoscopio cristal"
            case .de: return "Kristall-Kaleidoskop"
            case .it: return "Caleidoscopio cristallo"
            case .ja: return "クリスタル万華鏡"
            }
        case .galaxyDrift:
            switch language {
            case .en: return title
            case .fr: return "Galaxie spirale"
            case .es: return "Galaxia espiral"
            case .de: return "Spiralgalaxie"
            case .it: return "Galassia a spirale"
            case .ja: return "渦巻銀河"
            }
        case .spectrogram:
            switch language {
            case .en: return title
            case .fr: return "Spectrogramme haute déf."
            case .es: return "Espectrograma HD"
            case .de: return "Hi-Res-Spektrogramm"
            case .it: return "Spettrogramma HD"
            case .ja: return "高精細スペクトログラム"
            }
        case .laserGrid:
            switch language {
            case .en: return title
            case .fr: return "Grille synthwave"
            case .es: return "Rejilla synthwave"
            case .de: return "Synthwave-Raster"
            case .it: return "Griglia synthwave"
            case .ja: return "シンセウェーブグリッド"
            }
        case .floatingDiscs3D:
            switch language {
            case .en: return title
            case .fr: return "Disques flottants 3D"
            case .es: return "Discos flotantes 3D"
            case .de: return "Schwebende 3D-Scheiben"
            case .it: return "Dischi fluttuanti 3D"
            case .ja: return "フローティングディスク 3D"
            }
        case .emberFlow:
            switch language {
            case .en: return title
            case .fr: return "Flux de braises"
            case .es: return "Flujo de brasas"
            case .de: return "Glutstrom"
            case .it: return "Flusso di braci"
            case .ja: return "エンバーフロー"
            }
        case .prismBloom:
            switch language {
            case .en: return title
            case .fr: return "Éclat de prisme"
            case .es: return "Refracción de prisma"
            case .de: return "Prismen-Refraktion"
            case .it: return "Rifrazione prismatica"
            case .ja: return "プリズム・ブルーム"
            }
        default: return title
        }
    }

    public func signal(last: Visualizer) -> Visualizer {
        if audioReactive { return upgraded }
        if last.audioReactive { return last.upgraded }
        return .winampBars
    }

    public func toggled(last: Visualizer, artwork _: Visualizer = .none) -> Visualizer {
        // Clearing an override always gives control back to the current layout.
        audioReactive ? .none : signal(last: last)
    }

    public var nextSignal: Visualizer {
        let signals = Self.activeSignals
        guard let i = signals.firstIndex(of: upgraded) else { return signals.first ?? .winampBars }
        return signals[(i + 1) % signals.count]
    }

    public var bands: Bool { self != .stereo && self != .history && audioReactive }
    public var title: String {
        switch self {
        case .none: return "Use layout or cover"
        case .walnut: return "Turntable · Walnut"
        case .studio: return "Turntable · Studio"
        case .ivory: return "Turntable · Ivory"
        case .tape: return "Cassette · Original"
        case .portable: return "Cassette · Portable"
        case .deck: return "Cassette · Silver deck"
        case .clearCD: return "CD · Clear lid"
        case .portableCD: return "CD · Portable"
        case .stereo: return "Stereo levels"
        case .spectrum: return "Frequency spectrum"
        case .mirror: return "Mirrored bars"
        case .radial: return "Radial spectrum"
        case .history: return "Level history"
        case .aurora: return "Aurora ribbons"
        case .prism: return "Prism bloom"
        case .winampBars: return "Classic peak-hold bars"
        case .phosphorScope: return "Phosphor oscilloscope"
        case .plasmaFlow: return "Plasma flow"
        case .ambientHalo: return "Ambient halo"
        case .stargate3D: return "Stargate 3D"
        case .nebulaWarp: return "Nebula warp"
        case .frequencyPeaks: return "3D frequency peaks"
        case .silkPhase: return "Silk phase scope"
        case .coronaHalo: return "Solar corona"
        case .kaleidoscope: return "Crystal kaleidoscope"
        case .galaxyDrift: return "Spiral galaxy"
        case .spectrogram: return "Hi-res spectrogram"
        case .laserGrid: return "Synthwave grid"
        case .floatingDiscs3D: return "Floating discs 3D"
        case .emberFlow: return "Ember flow"
        case .prismBloom: return "Prism bloom"
        }
    }

    public enum PickerGroup: CaseIterable, Sendable {
        case artwork, vibes, retro, modern

        public var title: String {
            switch self {
            case .artwork: return "Artwork & Media"
            case .vibes: return "MilkDrop & Vibralizer Vibes"
            case .retro: return "Retro / Winamp-Inspired"
            case .modern: return "Modern Reactive"
            }
        }

        public var styles: [Visualizer] {
            Visualizer.allCases.filter { !$0.isLegacy && $0.pickerGroup == self }
        }
    }

    public var pickerGroup: PickerGroup {
        switch self {
        case .none, .walnut, .studio, .ivory, .tape, .portable, .deck, .clearCD, .portableCD:
            return .artwork
        case .stargate3D, .nebulaWarp, .frequencyPeaks, .silkPhase, .coronaHalo,
             .kaleidoscope, .galaxyDrift, .spectrogram, .laserGrid,
             .floatingDiscs3D, .emberFlow, .prismBloom:
            return .vibes
        case .winampBars, .phosphorScope, .stereo, .spectrum, .mirror:
            return .retro
        case .plasmaFlow, .ambientHalo, .aurora, .prism, .radial, .history:
            return .modern
        }
    }

    public var tagline: String {
        switch self {
        case .none: return "Follow saved layout"
        case .walnut: return "Warm wood deck"
        case .studio: return "Matte slate platter"
        case .ivory: return "Cream minimalist deck"
        case .tape: return "Classic smoke shell"
        case .portable: return "Vertical Walkman deck"
        case .deck: return "Brushed aluminum deck"
        case .clearCD: return "Transparent jewel lid"
        case .portableCD: return "Compact disc player"
        case .stargate3D: return "Receding 3D portal rings"
        case .nebulaWarp: return "Fluid curl spiral vortex"
        case .frequencyPeaks: return "3D scrolling terrain ridges"
        case .silkPhase: return "Harmonic Lissajous trails"
        case .coronaHalo: return "Solar flare spectrum rays"
        case .kaleidoscope: return "8-fold crystal mandala"
        case .galaxyDrift: return "3-arm spiral starfield"
        case .spectrogram: return "Rolling waterfall heatmap"
        case .laserGrid: return "Neon horizon & bass sun"
        case .floatingDiscs3D: return "3D spinning harmonic discs"
        case .emberFlow: return "Laminar flames & rising sparks"
        case .prismBloom: return "Faceted crystal light refraction"
        case .winampBars: return "LED segments & peak caps"
        case .phosphorScope: return "CRT wave & glow trails"
        case .stereo: return "Dual-channel VU bars"
        case .spectrum: return "48-band analyzer"
        case .mirror: return "Symmetrical equalizer"
        case .plasmaFlow: return "Swirling MilkDrop ribbons"
        case .ambientHalo: return "Breathing rings & petals"
        case .aurora: return "Layered harmonic curtains"
        case .prism: return "Expanding floral waves"
        case .radial: return "Circular bar burst"
        case .history: return "Rolling stereo trace"
        }
    }
}

public enum VisualPalette: String, CaseIterable, Sendable {
    case auto, lime, neon, amber, cyan

    public static let preference = "otohari.player.visualizer-palette"

    public var title: String {
        switch self {
        case .auto: return "Auto"
        case .lime: return "Lime"
        case .neon: return "Neon"
        case .amber: return "Amber"
        case .cyan: return "Cyan"
        }
    }

    public var primaryRGB: (Double, Double, Double)? {
        switch self {
        case .auto: return nil
        case .lime: return (0.722, 0.937, 0.392)
        case .neon: return (0.94, 0.31, 0.83)
        case .amber: return (1.0, 0.73, 0.26)
        case .cyan: return (0.24, 0.90, 1.0)
        }
    }

    public var secondaryRGB: (Double, Double, Double)? {
        switch self {
        case .auto: return nil
        case .lime: return (0.14, 0.76, 0.45)
        case .neon: return (0.24, 0.90, 1.0)
        case .amber: return (1.0, 0.42, 0.28)
        case .cyan: return (0.36, 0.52, 0.98)
        }
    }

    public var highlightRGB: (Double, Double, Double) {
        switch self {
        case .auto: return (0.973, 0.961, 0.910)
        case .lime: return (0.94, 1.0, 0.84)
        case .neon: return (1.0, 0.84, 0.98)
        case .amber: return (1.0, 0.95, 0.80)
        case .cyan: return (0.86, 0.98, 1.0)
        }
    }

    public var lightColors: [Int]? {
        switch self {
        case .auto: return nil
        case .lime: return [0x1ea866, 0x52f6b9, 0xb8ef64, 0xe8ffbd]
        case .neon: return [0xf04fd4, 0x8f5cff, 0x3de6ff, 0xffd6fa]
        case .amber: return [0xff6b47, 0xffba42, 0xffe485, 0xfff5cc]
        case .cyan: return [0x5c85ff, 0x3de6ff, 0x74f9eb, 0xdbfaff]
        }
    }

    public func resolvedPrimaryRGB(fallback: (Double, Double, Double)) -> (Double, Double, Double) {
        primaryRGB ?? fallback
    }

    public func resolvedSecondaryRGB(fallback: (Double, Double, Double)) -> (Double, Double, Double) {
        secondaryRGB ?? fallback
    }
}

public enum VisualSpeed: String, CaseIterable, Sendable {
    case chill, normal, energetic

    public static let preference = "otohari.player.visualizer-speed"

    public var title: String {
        switch self {
        case .chill: return "Chill"
        case .normal: return "Normal"
        case .energetic: return "Energetic"
        }
    }

    public var multiplier: Double {
        switch self {
        case .chill: return 0.6
        case .normal: return 1.0
        case .energetic: return 1.5
        }
    }
}

public struct AudioEnergy: Sendable, Equatable {
    public let bass: Double
    public let mid: Double
    public let treble: Double
    public let overall: Double

    public init(bands: [Double]) {
        func clamped(_ value: Double) -> Double {
            value.isFinite ? min(1, max(0, value)) : 0
        }
        guard !bands.isEmpty else {
            bass = 0; mid = 0; treble = 0; overall = 0
            return
        }
        let safe = bands.map(clamped)
        let n = safe.count
        let bassEnd = max(1, n / 4)
        let midEnd = max(bassEnd + 1, (n * 5) / 8)
        let bassSlice = safe[0..<bassEnd]
        let midSlice = safe[bassEnd..<min(midEnd, n)]
        let trebleSlice = safe[min(midEnd, n)..<n]
        bass = bassSlice.reduce(0, +) / Double(bassSlice.count)
        mid = midSlice.isEmpty ? bass : midSlice.reduce(0, +) / Double(midSlice.count)
        treble = trebleSlice.isEmpty ? mid : trebleSlice.reduce(0, +) / Double(trebleSlice.count)
        overall = safe.reduce(0, +) / Double(n)
    }
}

public struct PeakHoldMeter: Sendable, Equatable {
    public private(set) var bars: [Double]
    public private(set) var peaks: [Double]
    private var velocities: [Double]
    private var holdTimers: [Double]

    public init(count: Int = 20) {
        let safeCount = max(1, count)
        bars = Array(repeating: 0, count: safeCount)
        peaks = Array(repeating: 0, count: safeCount)
        velocities = Array(repeating: 0, count: safeCount)
        holdTimers = Array(repeating: 0, count: safeCount)
    }

    public mutating func update(bands: [Double], dt: Double, reducedMotion: Bool = false) {
        guard !bands.isEmpty else { return }
        let safeDt = dt.isFinite ? min(0.1, max(0, dt)) : 0
        let n = bars.count
        for i in 0..<n {
            let t = n > 1 ? Double(i) / Double(n - 1) : 0
            let pos = t * Double(max(1, bands.count - 1))
            let left = Int(pos)
            let u = pos - Double(left)
            let a = bands[min(left, bands.count - 1)]
            let b = bands[min(left + 1, bands.count - 1)]
            let raw = a + (b - a) * u * u * (3 - 2 * u)
            let target = pow(raw.isFinite ? min(1, max(0, raw)) : 0, 1.08)

            if reducedMotion || safeDt == 0 {
                bars[i] = target
                peaks[i] = target
                velocities[i] = 0
                holdTimers[i] = 0
                continue
            }

            let alpha = target > bars[i] ? min(1, safeDt * 24) : min(1, safeDt * 11)
            bars[i] += (target - bars[i]) * alpha

            if bars[i] >= peaks[i] {
                peaks[i] = bars[i]
                velocities[i] = 0
                holdTimers[i] = 0.26
            } else if holdTimers[i] > 0 {
                holdTimers[i] = max(0, holdTimers[i] - safeDt)
            } else {
                velocities[i] += 2.6 * safeDt
                peaks[i] = max(bars[i], peaks[i] - velocities[i] * safeDt)
            }
        }
    }
}

public enum Light: CaseIterable, Sendable {
    case rainbow, cool, warm, echo, meter, white
    public var colors: [Int] {
        switch self {
        case .rainbow: return [0xff6555, 0xffc253, 0xd1fa69, 0x52f6b9, 0x49d5ff, 0x5e7eff, 0xb266ff, 0xff6cd2]
        case .cool: return [0x6d69ff, 0x63b8ff, 0x74f9eb]
        case .warm: return [0xff6fca, 0xff7c92, 0xffd16e]
        case .echo: return Light.warm.colors + Light.cool.colors
        case .meter: return [0x776dff, 0x5ecaff, 0x68ffd5, 0xb3fc84, 0xffce65, 0xff648d]
        case .white: return [0xf1f6ff, 0xf1f6ff]
        }
    }
}

public struct LightPath: Sendable {
    public let points: [CGPoint]
    public let light: Light
    public let width, alpha: Double
    public var dash = 0.0
    public var fill = 0.0
    public var base: Double?
}

/// Paths in a 1000-unit square, independent of the cover or TV display size.
public struct VisualTrace: Sendable {
    public let mode: Visualizer
    private var frames = [[Double]]()
    public var size: Int { frames.count }
    public init(_ mode: Visualizer) { self.mode = mode }

    /// Band bytes already encode -60 to 0 dB. Stereo input is linear RMS.
    public mutating func sample(_ values: [Double]?) {
        guard mode.audioReactive, let values, values.count == (mode.bands ? 8 : 2),
              values.allSatisfy({ $0.isFinite && (0...1).contains($0) }) else {
            frames.removeAll()
            return
        }
        frames.append(mode.bands ? values : values.map { 1 + log10(max(0.001, $0)) / 3 })
        if size > 48 { frames.removeFirst() }
    }

    private func curve(_ frame: [Double], _ t: Double, loop: Bool = false) -> Double {
        let pos = t * (loop ? 8.0 : 7.0)
        let left = Int(pos)
        let u = pos - Double(left)
        let a = frame[left % 8]
        return a + (frame[(left + 1) % 8] - a) * u * u * (3 - 2 * u)
    }

    public func paths(blend: Double = 1) -> [LightPath] {
        guard let target = frames.last else { return [] }
        let before = size > 1 ? frames[size - 2] : target
        let levels = zip(before, target).map { $0 + ($1 - $0) * blend }
        var paths = [LightPath]()
        func line(_ x: Double, _ y: Double, _ endX: Double, _ endY: Double,
                  _ light: Light, _ width: Double, _ alpha: Double, _ dash: Double = 0) {
            paths.append(LightPath(points: [CGPoint(x: x, y: y), CGPoint(x: endX, y: endY)],
                                   light: light, width: width, alpha: alpha, dash: dash))
        }
        switch mode {
        case .none, .walnut, .studio, .ivory, .tape, .portable, .deck, .clearCD, .portableCD: break
        case .stereo:
            for i in 0...1 {
                let y = 395.0 + 210 * Double(i)
                line(160, y, 880, y, .meter, 76, 0.12, 22.5)
                line(160, y, 160 + 720 * levels[i], y, .meter, 76, 1, 22.5)
            }
        case .spectrum, .mirror:
            let mirror = mode == .mirror
            let base = mirror ? 500.0 : 655.0
            line(64, base, 936, base, .rainbow, 3, 0.52)
            for i in 0..<48 {
                let x = 77.0 + 18 * Double(i)
                let h = pow(curve(levels, Double(i) / 47), 1.22) * (mirror ? 384 : 510)
                line(x, base - 5, x, base - 5 - h, .rainbow, 13, 0.98, 18)
                if h > 16 { line(x, base - 6 - h, x, base - 10 - h, .white, 13, 0.85) }
                line(x, base + 5, x, base + 5 + h * (mirror ? 1 : 0.47),
                     mirror ? .echo : .rainbow, 13, mirror ? 0.78 : 0.22, mirror ? 18 : 10)
            }
        case .radial:
            for i in 0..<72 {
                let t = Double(i) / 71
                let angle = Double.pi * (0.65 + t * 1.7)
                let x = cos(angle), y = sin(angle)
                let r = 196 + curve(levels, t) * 240
                line(500 + x * 190, 500 + y * 190, 500 + x * r, 500 + y * r, .rainbow, 11, 0.98)
                line(500 + x * 164, 500 + y * 164, 500 + x * 171, 500 + y * 171, .white, 4, 0.55)
            }
        case .history:
            line(65, 500, 935, 500, .white, 2, 0.26)
            if size > 1 {
                for channel in 0...1 {
                    let trace = frames.enumerated().map { i, frame -> CGPoint in
                        let height = pow((i == size - 1 ? levels : frame)[channel], 1.6)
                        let x = 935 - Double(size - 1 - i) * 870 / 47
                        return CGPoint(x: x, y: 500 + height * (channel == 0 ? -410 : 410))
                    }
                    paths.append(LightPath(points: trace, light: channel == 0 ? .cool : .warm, width: 5,
                                           alpha: 1, fill: 0.25, base: 500))
                }
            }
        case .aurora:
            for age in (0...min(10, size - 1)).reversed() {
                let data = age == 0 ? levels : frames[size - 1 - age]
                let depth = Double(age) / 10
                let base = 780 - depth * 390
                let trace = (0...80).map { i -> CGPoint in
                    let t = Double(i) / 80
                    let y = base - curve(data, t) * (505 - 200 * depth)
                    return CGPoint(x: 500 + (t - 0.5) * (860 - 190 * depth), y: y)
                }
                paths.append(LightPath(points: trace, light: .rainbow, width: age == 0 ? 6 : 3, alpha: 1 - 0.79 * depth,
                                       fill: 0.057 - depth * 0.04, base: base))
            }
        case .prism:
            for (i, age) in [8, 4, 2, 0].enumerated() where age < size {
                let layer = Double(i)
                let data = age == 0 ? levels : frames[size - 1 - age]
                let trace = (0...96).map { n -> CGPoint in
                    let t = Double(n) / 96
                    let angle = Double.pi * (2 * t - 0.5)
                    let radius = (0.70 + layer * 0.10) * (90 + 340 * curve(data, t, loop: true))
                    return CGPoint(x: 500 + cos(angle) * radius, y: 500 + sin(angle) * radius)
                }
                paths.append(LightPath(points: trace, light: .rainbow, width: 3 + layer, alpha: 0.34 + 0.21 * layer,
                                       fill: 0.045 + 0.036 * layer))
            }
        case .winampBars:
            let barCount = 20
            let baseline = 860.0
            let maxHeight = 680.0
            for i in 0..<barCount {
                let t = Double(i) / Double(barCount - 1)
                let x = 90.0 + t * 820.0
                let current = pow(curve(levels, t), 1.08)
                var peak = current
                for age in 1...min(10, size - 1) {
                    let decay = Double(age) * 0.045
                    peak = max(peak, pow(curve(frames[size - 1 - age], t), 1.08) - decay)
                }
                let h = max(12.0, current * maxHeight)
                line(x, baseline, x, baseline - h, .meter, 26, 0.96, 36)
                let capY = max(140.0, min(baseline - 8, baseline - peak * maxHeight - 10))
                line(x - 12, capY, x + 12, capY, .white, 7, 0.95)
            }
        case .phosphorScope:
            for age in (0...min(4, size - 1)).reversed() {
                let data = age == 0 ? levels : frames[size - 1 - age]
                let energy = AudioEnergy(bands: data)
                let trace = (0...96).map { i -> CGPoint in
                    let t = Double(i) / 96
                    let x = 70 + t * 860
                    let harmonic = (0..<4).reduce(0.0) { sum, band in
                        let weight = curve(data, Double(band) / 3.0)
                        let freq = Double(band + 1) * 2.0 * Double.pi
                        return sum + sin(t * freq + energy.mid * 3.0 + Double(band)) * weight
                    }
                    let y = min(920, max(80, 500 + (harmonic / 4.0) * 340))
                    return CGPoint(x: x, y: y)
                }
                let fade = 1.0 - Double(age) * 0.2
                paths.append(LightPath(points: trace, light: age == 0 ? .white : .meter,
                                       width: age == 0 ? 5 : 3, alpha: max(0.15, fade)))
            }
        case .plasmaFlow:
            let energy = AudioEnergy(bands: levels)
            for layer in 0..<4 {
                let phase = Double(layer) * 0.9 + energy.bass * 2.2
                let base = 660.0 - Double(layer) * 95.0
                let trace = (0...72).map { i -> CGPoint in
                    let t = Double(i) / 72
                    let x = 70 + t * 860
                    let wave = sin(t * Double.pi * (2.5 + Double(layer) * 0.6) + phase) * (40 + 180 * energy.mid)
                    let shimmer = cos(t * Double.pi * 6.0 - phase) * (20 + 110 * energy.treble)
                    let y = min(920, max(80, base - energy.overall * 180 + wave + shimmer))
                    return CGPoint(x: x, y: y)
                }
                paths.append(LightPath(points: trace, light: layer % 2 == 0 ? .echo : .rainbow,
                                       width: 5 - Double(layer) * 0.7, alpha: 0.9 - Double(layer) * 0.16,
                                       fill: 0.14 - Double(layer) * 0.025, base: 920))
            }
        case .ambientHalo:
            let energy = AudioEnergy(bands: levels)
            for ring in 0..<3 {
                let radius = 140.0 + Double(ring) * 95.0 + energy.bass * 45.0
                let trace = (0...72).map { n -> CGPoint in
                    let t = Double(n) / 72
                    let angle = t * 2.0 * Double.pi
                    let petal = curve(levels, abs(t * 2.0 - 1.0)) * (35.0 + Double(ring) * 28.0)
                    let r = min(450, max(60, radius + petal))
                    return CGPoint(x: 500 + cos(angle) * r, y: 500 + sin(angle) * r)
                }
                paths.append(LightPath(points: trace, light: ring == 0 ? .white : .cool,
                                       width: 5.5 - Double(ring), alpha: 0.9 - Double(ring) * 0.22,
                                       fill: 0.08))
            }
        case .stargate3D:
            let energy = AudioEnergy(bands: levels)
            for ring in 0..<6 {
                let depth = Double(ring) / 5.0
                let baseR = 95.0 + depth * 310.0 + energy.bass * 36.0
                let trace = (0...64).map { n -> CGPoint in
                    let t = Double(n) / 64
                    let angle = t * 2.0 * Double.pi + Double(ring) * 0.16
                    let warp = curve(levels, t, loop: true) * (24.0 + depth * 42.0)
                    let r = min(460, max(45, baseR + warp))
                    return CGPoint(x: 500 + cos(angle) * r, y: 500 + sin(angle) * r)
                }
                paths.append(LightPath(points: trace, light: ring % 2 == 0 ? .cool : .rainbow,
                                       width: 2.2 + depth * 3.0, alpha: min(1, 0.32 + depth * 0.65)))
            }
        case .nebulaWarp:
            let energy = AudioEnergy(bands: levels)
            for arm in 0..<5 {
                let baseAngle = Double(arm) * 2.0 * Double.pi / 5.0 + energy.bass * 1.4
                let trace = (0...60).map { i -> CGPoint in
                    let t = Double(i) / 60
                    let r = 35.0 + t * (340.0 + energy.overall * 80.0)
                    let curl = curve(levels, t) * 1.35 + sin(t * 6.0 + energy.mid * 3.0) * 0.25
                    let a = baseAngle + t * 3.4 + curl
                    let x = min(960, max(40, 500 + cos(a) * r))
                    let y = min(960, max(40, 500 + sin(a) * r))
                    return CGPoint(x: x, y: y)
                }
                paths.append(LightPath(points: trace, light: arm % 2 == 0 ? .echo : .cool,
                                       width: 4.5, alpha: 0.85))
            }
        case .frequencyPeaks:
            for age in (0...min(9, size - 1)).reversed() {
                let data = age == 0 ? levels : frames[size - 1 - age]
                let depth = Double(age) / 9.0
                let base = 820.0 - depth * 420.0
                let span = 860.0 - depth * 340.0
                let trace = (0...48).map { i -> CGPoint in
                    let t = Double(i) / 48
                    let x = 500 + (t - 0.5) * span
                    let lift = curve(data, t) * (270.0 - depth * 120.0)
                    return CGPoint(x: x, y: min(940, max(60, base - lift)))
                }
                paths.append(LightPath(points: trace, light: age == 0 ? .meter : .cool,
                                       width: age == 0 ? 5.0 : 2.8, alpha: 1.0 - depth * 0.72,
                                       fill: 0.10 - depth * 0.07, base: min(940, base)))
            }
        case .silkPhase:
            for age in (0...min(5, size - 1)).reversed() {
                let data = age == 0 ? levels : frames[size - 1 - age]
                let energy = AudioEnergy(bands: data)
                let trace = (0...96).map { i -> CGPoint in
                    let t = Double(i) / 96 * 2.0 * Double.pi
                    let env = 0.55 + 0.45 * curve(data, Double(i) / 96, loop: true)
                    let x = min(940, max(60, 500 + sin(t * 2.0 + energy.bass * 2.1) * 370 * env))
                    let y = min(940, max(60, 500 + cos(t * 3.0 + energy.treble * 2.5) * 370 * env))
                    return CGPoint(x: x, y: y)
                }
                let fade = 1.0 - Double(age) * 0.16
                paths.append(LightPath(points: trace, light: age == 0 ? .white : .cool,
                                       width: age == 0 ? 4.5 : 2.5, alpha: max(0.18, fade)))
            }
        case .coronaHalo:
            let energy = AudioEnergy(bands: levels)
            for i in 0..<72 {
                let t = Double(i) / 72
                let angle = t * 2.0 * Double.pi - Double.pi / 2.0
                let mirrorT = abs(t * 2.0 - 1.0)
                let ray = curve(levels, mirrorT) * (220.0 + energy.treble * 65.0)
                let innerR = 135.0 + energy.bass * 26.0
                let outerR = min(465.0, innerR + 30.0 + ray)
                line(500 + cos(angle) * innerR, 500 + sin(angle) * innerR,
                     500 + cos(angle) * outerR, 500 + sin(angle) * outerR,
                     i % 3 == 0 ? .warm : .meter, 7, 0.92)
            }
        case .kaleidoscope:
            let energy = AudioEnergy(bands: levels)
            for fold in 0..<8 {
                let baseA = Double(fold) * Double.pi / 4.0
                let sign = fold % 2 == 0 ? 1.0 : -1.0
                let trace = (0...24).map { i -> CGPoint in
                    let t = Double(i) / 24
                    let a = baseA + sign * (t - 0.5) * (Double.pi / 4.2)
                    let r = min(455, max(55, 110 + curve(levels, t) * (260 + energy.mid * 80)))
                    return CGPoint(x: 500 + cos(a) * r, y: 500 + sin(a) * r)
                }
                paths.append(LightPath(points: trace, light: fold % 2 == 0 ? .rainbow : .cool,
                                       width: 3.5, alpha: 0.88, fill: 0.14))
            }
        case .galaxyDrift:
            let energy = AudioEnergy(bands: levels)
            for arm in 0..<3 {
                let offset = Double(arm) * 2.0 * Double.pi / 3.0 + energy.mid * 0.9
                let trace = (0...56).map { i -> CGPoint in
                    let t = Double(i) / 56
                    let r = 32.0 + pow(t, 1.15) * (350.0 + curve(levels, t) * 75.0)
                    let angle = offset + t * 4.2 + energy.bass * 0.6
                    let x = min(950, max(50, 500 + cos(angle) * r))
                    let y = min(950, max(50, 500 + sin(angle) * r * 0.72))
                    return CGPoint(x: x, y: y)
                }
                paths.append(LightPath(points: trace, light: arm == 0 ? .white : .cool,
                                       width: 4.5, alpha: 0.88))
            }
        case .spectrogram:
            let columns = min(16, size)
            for col in 0..<columns {
                let data = col == columns - 1 ? levels : frames[size - columns + col]
                let x = 90.0 + Double(col) * (820.0 / 15.0)
                let trace = (0..<8).map { b -> CGPoint in
                    let t = Double(b) / 7.0
                    let y = 860.0 - t * 680.0 - data[b] * 35.0
                    return CGPoint(x: x, y: min(920, max(80, y)))
                }
                let fade = Double(col + 1) / Double(columns)
                paths.append(LightPath(points: trace, light: .meter, width: 14, alpha: 0.22 + 0.72 * fade))
            }
        case .laserGrid:
            let energy = AudioEnergy(bands: levels)
            let horizon = 460.0
            line(60, horizon, 940, horizon, .warm, 4, 0.92)
            for row in 1...6 {
                let depth = pow(Double(row) / 6.0, 1.55)
                let y = min(940, horizon + depth * 450.0 - energy.bass * 24.0 * depth)
                line(60, y, 940, y, .cool, 2.5 + depth * 2.0, 0.35 + depth * 0.55)
            }
            for col in -4...4 {
                let xBottom = 500.0 + Double(col) * 110.0
                let xTop = 500.0 + Double(col) * 26.0
                line(xTop, horizon, xBottom, 920, .cool, 2.5, 0.65)
            }
            let skyArc = (0...48).map { i -> CGPoint in
                let t = Double(i) / 48
                let x = 80 + t * 840
                let y = max(70, horizon - 20 - curve(levels, t) * 280)
                return CGPoint(x: x, y: y)
            }
            paths.append(LightPath(points: skyArc, light: .warm, width: 4.5, alpha: 0.9, fill: 0.14, base: horizon))
        case .floatingDiscs3D:
            let energy = AudioEnergy(bands: levels)
            for disc in 0..<7 {
                let depth = Double(disc) / 6.0
                let bVal = curve(levels, depth)
                let orbitA = Double(disc) * 1.15 + energy.bass * 1.6
                let cx = min(840, max(160, 500 + cos(orbitA) * (90 + depth * 120)))
                let cy = min(840, max(160, 500 + sin(orbitA * 1.3) * (80 + depth * 90)))
                let rx = 70.0 + depth * 95.0 + bVal * 55.0
                let ry = rx * (0.42 + 0.28 * abs(sin(orbitA + energy.mid)))
                let trace = (0...40).map { i -> CGPoint in
                    let a = Double(i) / 40 * 2.0 * Double.pi
                    let x = min(960, max(40, cx + cos(a) * rx))
                    let y = min(960, max(40, cy + sin(a) * ry))
                    return CGPoint(x: x, y: y)
                }
                paths.append(LightPath(points: trace, light: disc % 2 == 0 ? .cool : .rainbow,
                                       width: 2.5 + depth * 2.8, alpha: 0.36 + depth * 0.56,
                                       fill: 0.06 + depth * 0.07))
            }
        case .emberFlow:
            let energy = AudioEnergy(bands: levels)
            for ribbon in 0..<5 {
                let frac = Double(ribbon) / 4.0
                let bVal = curve(levels, frac)
                let baseX = 180.0 + frac * 640.0
                let topY = max(90.0, 760.0 - (220.0 + bVal * 340.0 + energy.bass * 120.0))
                let trace = (0...32).map { i -> CGPoint in
                    let t = Double(i) / 32
                    let y = 900.0 - t * (900.0 - topY)
                    let sway = sin(t * 5.2 + frac * 2.4 + energy.mid * 3.0) * (28.0 + energy.treble * 45.0) * t
                    let x = min(940, max(60, baseX + sway))
                    return CGPoint(x: x, y: y)
                }
                paths.append(LightPath(points: trace, light: ribbon % 2 == 0 ? .warm : .rainbow,
                                       width: 5.0 - frac * 0.8, alpha: 0.88))
            }
            for spark in 0..<6 {
                let sFrac = Double(spark) / 5.0
                let sx = 160.0 + sFrac * 680.0
                let sy = max(90.0, 560.0 - curve(levels, sFrac) * 380.0 - energy.treble * 60.0)
                line(sx, sy, min(940, sx + 10), max(60, sy - 24), .white, 4, 0.85)
            }
        case .prismBloom:
            let energy = AudioEnergy(bands: levels)
            let prismR = 95.0 + energy.bass * 35.0
            let prism = (0...3).map { i -> CGPoint in
                let a = Double(i % 3) * (2.0 * Double.pi / 3.0) - Double.pi / 2.0 + energy.mid * 0.5
                return CGPoint(x: 500 + cos(a) * prismR, y: 500 + sin(a) * prismR)
            }
            paths.append(LightPath(points: prism, light: .white, width: 5, alpha: 0.94, fill: 0.14))
            for beam in 0..<8 {
                let t = Double(beam) / 8.0
                let a = t * 2.0 * Double.pi + energy.treble * 0.8
                let len = 210.0 + curve(levels, t, loop: true) * 230.0
                line(500 + cos(a) * prismR * 0.85, 500 + sin(a) * prismR * 0.85,
                     min(950, max(50, 500 + cos(a) * len)), min(950, max(50, 500 + sin(a) * len)),
                     beam % 2 == 0 ? .rainbow : .cool, 6, 0.86)
            }
            let halo = (0...48).map { i -> CGPoint in
                let t = Double(i) / 48
                let a = t * 2.0 * Double.pi
                let r = min(450, max(120, 220 + curve(levels, t, loop: true) * 180 + energy.mid * 40))
                return CGPoint(x: 500 + cos(a) * r, y: 500 + sin(a) * r)
            }
            paths.append(LightPath(points: halo, light: .echo, width: 3.5, alpha: 0.72, fill: 0.06))
        }
        return paths
    }
}
