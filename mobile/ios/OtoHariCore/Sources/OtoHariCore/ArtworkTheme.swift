import Foundation

public enum ArtworkScope: String, CaseIterable, Sendable {
    case off, player, app, frosted, frostedApp = "frosted-app"
    public var glass: Bool { self == .frosted || self == .frostedApp }
    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .off: return language[.artDisabled]
        case .player: return language[.artPlayer]
        case .app: return language[.artApp]
        case .frosted: return language[.artFrosted]
        case .frostedApp: return language[.artFrostedApp]
        }
    }
    public var label: String { label(.en) }
    public func active(player: Bool, queue: Bool) -> Bool {
        switch self {
        case .off: return false
        case .player: return player || queue
        case .frosted: return player
        case .app, .frostedApp: return true
        }
    }
}

/// One bounded, straight-alpha sRGB sample. The glass backdrop is an opaque, low-frequency 8 × 8 image.
public struct ArtworkTheme: Sendable {
    public static let sampleSize = 32, side = 8
    public let colors, glass: Palette
    public let backdrop: [UInt32]
    private static let white = 0xffffff, base = 0x16151b
    private static func channel(_ color: Int, _ index: Int) -> Int { (color >> (index * 8)) & 255 }
    private static func rgb(_ part: (Int) -> Int) -> Int { part(0) | (part(1) << 8) | (part(2) << 16) }
    private static func mix(_ a: Int, _ b: Int, _ amount: Double) -> Int {
        rgb { index in
            let start = channel(a, index)
            let delta = channel(b, index) - start
            return Int((Double(start) + Double(delta) * amount).rounded())
        }
    }
    private struct Bucket {
        var weight = 0.0
        var sums = [Double](repeating: 0, count: 3)
        mutating func add(_ color: Int, _ amount: Double) {
            weight += amount
            for i in 0..<3 { sums[i] += Double(channel(color, i)) * amount }
        }
        var mean: Int { rgb { Int((sums[$0] / weight).rounded()) } }
    }

    private static func readable(_ color: Int, _ surface: Int, _ ink: Int, _ ratio: Double) -> Int {
        let background = Palette.light(surface) + 0.05
        for step in 0..<16 {
            let candidate = mix(color, ink, Double(step) / 16)
            let light = Palette.light(candidate) + 0.05
            if ink == 0 ? background >= light * ratio : light >= background * ratio { return candidate }
        }
        return ink
    }

    public static func sample(_ pixels: [UInt32]) -> ArtworkTheme? {
        guard pixels.count == sampleSize * sampleSize else { return nil }
        var families = [Int: Int]()
        var buckets = [Bucket]()
        var blocks = [Bucket](repeating: Bucket(), count: side * side)
        for (i, pixel) in pixels.enumerated() {
            let color = Int(pixel), alpha = Double(pixel >> 24) / 255
            let block = (i / sampleSize / 4) * side + (i % sampleSize / 4)
            blocks[block].add(mix(base, color, alpha), 1)
            guard alpha >= 0.5 else { continue }
            let r = channel(color, 2), g = channel(color, 1), b = channel(color, 0)
            let weight = alpha * (1 + Double(max(r, g, b) - min(r, g, b)) / 255)
            let key = color & 0xe0e0e0
            let slot = families[key] ?? buckets.count
            if slot == buckets.count { families[key] = slot; buckets.append(Bucket()) }
            buckets[slot].add(color, weight)
        }
        let ranked = buckets.sorted { $0.weight > $1.weight }
        guard let top = ranked.first else { return nil }
        let main = top.mean
        var alternate = main
        for bucket in ranked.dropFirst() {
            guard bucket.weight >= top.weight * 0.15 else { break }
            let other = bucket.mean
            var distance = 0
            for i in 0..<3 {
                let delta = channel(main, i) - channel(other, i)
                distance += delta * delta
            }
            if distance >= 4900 { alternate = other; break }
        }
        let ink = Palette.light(main) > 0.17913 ? 0 : white
        let canvas = mix(main, white - ink, 0.25), raised = mix(canvas, ink, 0.1)
        let colors = Palette(canvas, mix(canvas, ink, 0.05), readable(mix(main, ink, 0.88), raised, ink, 7),
                             readable(main, raised, ink, 4.5), readable(alternate, raised, ink, 4.5))
        // Bound even a white cover. Controls and text must remain legible anywhere on the blur.
        let glass = Palette(base, 0x242329, white, 0xece8ef, readable(alternate, 0x515151, white, 4.5))
        let backdrop = blocks.indices.map { index -> UInt32 in
            var sum = Bucket()
            for dy in -1...1 {
                for dx in -1...1 {
                    let x = min(max(index % side + dx, 0), side - 1)
                    let y = min(max(index / side + dy, 0), side - 1)
                    let weight = (dx == 0 ? 2.0 : 1.0) * (dy == 0 ? 2.0 : 1.0)
                    sum.add(blocks[y * side + x].mean, weight)
                }
            }
            return UInt32(mix(0x06060a, sum.mean, 0.29)) | 0xff000000
        }
        return ArtworkTheme(colors: colors, glass: glass, backdrop: backdrop)
    }
}

/// Stored on the artwork tile. Only an expanded layout can override the device background.
public enum PlayerFinish: String, Codable, CaseIterable, Sendable {
    case theme, frosted, graphite, silver, walnut
    public var title: String {
        switch self {
        case .theme: return "Theme"
        case .frosted: return "Frosted glass"
        case .graphite: return "Graphite"
        case .silver: return "Brushed silver"
        case .walnut: return "Walnut"
        }
    }
    public var palette: Palette? {
        switch self {
        case .graphite: return Palette(0x292f33, 0x383e42, 0xf3f4f5, 0xd0d8db, 0xe3eef1)
        case .silver: return Palette(0xb2bcbc, 0xd5d9d6, 0x141d23, 0x273740, 0x1d313b)
        case .walnut: return Palette(0x412a1f, 0x513728, 0xfff1e0, 0xead3ba, 0xffdcaa)
        default: return nil
        }
    }
    public func scope(_ base: ArtworkScope) -> ArtworkScope {
        switch self {
        case .theme: return base
        case .frosted: return .frosted
        default: return .off
        }
    }
}
