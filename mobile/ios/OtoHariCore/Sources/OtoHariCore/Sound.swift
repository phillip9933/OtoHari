import Foundation
import CoreFoundation

public enum ReplayGain: String, CaseIterable, Sendable {
    case off = "Off", track = "Track", album = "Album"
}

public struct Loudness: Codable, Equatable, Sendable {
    public let trackGain, trackPeak, albumGain, albumPeak: Double?

    public init(trackGain: Double? = nil, trackPeak: Double? = nil,
                albumGain: Double? = nil, albumPeak: Double? = nil) {
        self.trackGain = trackGain.flatMap { $0.isFinite ? $0 : nil }
        self.albumGain = albumGain.flatMap { $0.isFinite ? $0 : nil }
        self.trackPeak = trackPeak.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
        self.albumPeak = albumPeak.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
    }

    init(_ row: Row, library: Bool = false) {
        func number(_ name: String) -> Double? {
            let key = library ? "replaygain_" + name.replacingOccurrences(of: "_db", with: "") : name
            guard let value = row[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() else { return nil }
            return value.doubleValue
        }
        self.init(trackGain: number("track_gain_db"), trackPeak: number("track_peak"),
                  albumGain: number("album_gain_db"), albumPeak: number("album_peak"))
    }

    public func filling(_ other: Loudness) -> Loudness {
        Loudness(trackGain: trackGain ?? other.trackGain, trackPeak: trackPeak ?? other.trackPeak,
                 albumGain: albumGain ?? other.albumGain, albumPeak: albumPeak ?? other.albumPeak)
    }

    public func factor(_ mode: ReplayGain) -> Double {
        let album = mode == .album && albumGain != nil
        guard mode != .off, let db = album ? albumGain : trackGain else { return 1 }
        let peak = album ? albumPeak ?? trackPeak : trackPeak ?? albumPeak
        let scale = pow(10, min(60, max(-60, db)) / 20)
        return peak.map { min(scale, 1 / $0) } ?? scale
    }
}

public struct SoundSettings: Equatable, Sendable {
    public static let bands = ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"]
    public static let presets: [(name: String, levels: [Int])] = [
        ("Flat", [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
        ("Rock", [5, 4, 3, 1, -1, 1, 3, 4, 5, 5]),
        ("Pop", [-1, 1, 3, 4, 3, 0, -1, -1, 2, 3]),
        ("Jazz", [3, 2, 1, 2, -1, -1, 0, 1, 3, 4]),
        ("Classical", [4, 3, 2, 1, -1, -1, 0, 2, 3, 4]),
        ("Bass Boost", [8, 6, 4, 2, 0, 0, 0, 0, 0, 0]),
        ("Treble Boost", [0, 0, 0, 0, 0, 0, 2, 4, 6, 8]),
        ("Vocal", [-2, -1, 0, 2, 4, 4, 3, 1, 0, -1]),
        ("Electronic", [5, 4, 2, 0, -2, 1, 3, 4, 5, 4]),
        ("Acoustic", [3, 2, 1, 1, 0, 0, 1, 2, 3, 2]),
    ]
    public var gain: ReplayGain
    public var enabled: Bool
    public private(set) var levels: [Int]
    public var active: [Int] { enabled ? levels : Self.presets[0].levels }

    public init(gain: ReplayGain = .off, enabled: Bool = false, levels: [Int] = []) {
        self.gain = gain
        self.enabled = enabled
        self.levels = levels.count == 10 ? levels.map { min(12, max(-12, $0)) } : Self.presets[0].levels
    }

    public mutating func adjust(_ band: Int, by delta: Int) {
        guard levels.indices.contains(band), (-1...1).contains(delta) else { return }
        levels[band] = min(12, max(-12, levels[band] + delta))
    }
}
