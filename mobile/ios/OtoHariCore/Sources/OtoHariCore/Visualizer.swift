import Foundation

public enum Visualizer: String, CaseIterable, Sendable {
    case none
    case walnut = "vinyl.walnut", studio = "vinyl.studio", ivory = "vinyl.ivory"
    case tape = "tape.original", portable = "tape.portable", deck = "tape.deck"
    case clearCD = "cd.clear", portableCD = "cd.portable"
    case stereo, spectrum, mirror, radial, history, aurora, prism
    public var cassette: Bool { self == .tape || self == .portable || self == .deck }
    public var disc: Bool { self == .clearCD || self == .portableCD }
    public var turntable: Bool { self == .walnut || self == .studio || self == .ivory }
    public var audioReactive: Bool { self != .none && !turntable && !cassette && !disc }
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
        default: return title
        }
    }

    public func signal(last: Visualizer) -> Visualizer {
        audioReactive ? self : last.audioReactive ? last : .spectrum
    }

    public func toggled(last: Visualizer, artwork: Visualizer) -> Visualizer {
        if audioReactive { return artwork.audioReactive ? .none : artwork }
        return signal(last: last)
    }

    public var nextSignal: Visualizer {
        let signals = Self.allCases.filter(\.audioReactive)
        guard let i = signals.firstIndex(of: self) else { return .spectrum }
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
        }
        return paths
    }
}
