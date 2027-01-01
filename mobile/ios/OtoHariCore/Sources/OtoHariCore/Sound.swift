import Foundation
import CoreFoundation

public enum ReplayGain: String, CaseIterable, Codable, Sendable {
    case off = "Off", track = "Track", album = "Album"
}

public enum CrossfeedMode: String, CaseIterable, Codable, Hashable, Sendable {
    case off = "Off", subtle = "Subtle", natural = "Natural", strong = "Strong"

    public var parameters: CrossfeedParameters {
        switch self {
        case .off: return CrossfeedParameters(cutoffHz: 0, directLevel: 1, feedLevel: 0)
        case .subtle: return CrossfeedParameters(cutoffHz: 700, directLevel: 1 / 1.20, feedLevel: 0.20 / 1.20)
        case .natural: return CrossfeedParameters(cutoffHz: 700, directLevel: 1 / 1.35, feedLevel: 0.35 / 1.35)
        case .strong: return CrossfeedParameters(cutoffHz: 650, directLevel: 1 / 1.55, feedLevel: 0.55 / 1.55)
        }
    }
}

public struct CrossfeedParameters: Equatable, Sendable {
    public let cutoffHz: Double
    public let directLevel: Double
    public let feedLevel: Double

    public var isActive: Bool { cutoffHz > 0 && feedLevel > 0 }

    public init(cutoffHz: Double, directLevel: Double, feedLevel: Double) {
        self.cutoffHz = cutoffHz
        self.directLevel = directLevel
        self.feedLevel = feedLevel
    }
}

public struct StereoBalanceParameters: Equatable, Sendable {
    public let leftGain: Double
    public let rightGain: Double

    public var isActive: Bool { leftGain < 0.9999 || rightGain < 0.9999 }

    public init(balance: Double) {
        let clamped = balance.isFinite ? min(1, max(-1, balance)) : 0
        self.leftGain = clamped > 0 ? 1 - clamped : 1
        self.rightGain = clamped < 0 ? 1 + clamped : 1
    }
}

public struct SilenceSpan: Equatable, Sendable {
    public let start: Double
    public let end: Double
    public var duration: Double { max(0, end - start) }

    public init(start: Double, end: Double) {
        let safeStart = start.isFinite ? max(0, start) : 0
        let safeEnd = end.isFinite ? max(safeStart, end) : safeStart
        self.start = safeStart
        self.end = safeEnd
    }
}

public enum SilenceSkipAction: Equatable, Sendable {
    case seek(to: Double)
    case advanceToEnd(Double)
}

public struct SilenceScanner: Sendable {
    public let thresholdDB: Double
    public let minMs: Int
    public let windowSeconds: Double
    private let thresholdLinear: Double
    private var rate: Double = 0
    private var channels: Int = 0
    private var windowFrames: Int = 0
    private var frameIndex: Int = 0
    private var sumSquares: Double = 0
    private var sampleCount: Int = 0
    private var silentRunStart: Double?
    private var currentTime: Double = 0
    private(set) public var spans: [SilenceSpan] = []

    public init(thresholdDB: Double, minMs: Int, windowSeconds: Double = 0.05) {
        self.thresholdDB = SoundSettings.clampSilenceThreshold(thresholdDB)
        self.minMs = SoundSettings.clampSilenceMinMs(minMs)
        self.windowSeconds = max(0.01, windowSeconds)
        self.thresholdLinear = pow(10, self.thresholdDB / 20)
    }

    public mutating func addSamples(_ samples: UnsafeBufferPointer<Float>, rate: Double, channels: Int) {
        guard rate.isFinite, rate > 0, channels > 0, samples.count >= channels else { return }
        if self.rate != rate || self.channels != channels {
            self.rate = rate
            self.channels = channels
            self.windowFrames = max(1, Int((rate * windowSeconds).rounded()))
        }
        let frames = samples.count / channels
        for f in 0..<frames {
            for ch in 0..<channels {
                let s = Double(samples[f * channels + ch])
                if s.isFinite {
                    sumSquares += s * s
                }
            }
            sampleCount += channels
            frameIndex += 1
            if frameIndex >= windowFrames {
                flushWindow()
            }
        }
    }

    public mutating func finish() -> [SilenceSpan] {
        if frameIndex > 0 {
            flushWindow()
        }
        closeRun(at: currentTime)
        return spans
    }

    private mutating func flushWindow() {
        guard rate > 0, sampleCount > 0 else { return }
        let windowDuration = Double(frameIndex) / rate
        let rms = sqrt(sumSquares / Double(sampleCount))
        let start = currentTime
        let end = start + windowDuration
        if rms <= thresholdLinear {
            if silentRunStart == nil { silentRunStart = start }
        } else {
            closeRun(at: start)
        }
        currentTime = end
        frameIndex = 0
        sumSquares = 0
        sampleCount = 0
    }

    private mutating func closeRun(at end: Double) {
        guard let start = silentRunStart else { return }
        silentRunStart = nil
        let minDuration = Double(minMs) / 1000.0
        if end - start >= minDuration {
            spans.append(SilenceSpan(start: start, end: end))
        }
    }

    public static func skipAction(at position: Double, duration: Double, spans: [SilenceSpan],
                                  minMs: Int, lastSkippedEnd: Double?) -> SilenceSkipAction? {
        guard position.isFinite, position >= 0, duration.isFinite, duration > 0 else { return nil }
        let minSec = Double(SoundSettings.clampSilenceMinMs(minMs)) / 1000.0
        for span in spans {
            guard span.duration >= minSec else { continue }
            if let lastSkippedEnd, span.end <= lastSkippedEnd + 0.05 { continue }
            guard position >= span.start, position < span.end - 0.08 else { continue }
            if span.end >= duration - 0.15 {
                let target = max(position, duration - 0.05)
                return .advanceToEnd(target)
            }
            let target = min(duration - 0.1, max(position + 0.05, span.end - 0.04))
            return .seek(to: target)
        }
        return nil
    }
}

public struct SignalPathDSPStage: Equatable, Sendable {
    public let id: String
    public let name: String
    public let value: String
    public let active: Bool

    public init(id: String, name: String, value: String, active: Bool) {
        self.id = id
        self.name = name
        self.value = value
        self.active = active
    }
}

public struct SignalPathDSPSummary: Equatable, Sendable {
    public let active: Bool
    public let stages: [SignalPathDSPStage]
    public var activeStages: [SignalPathDSPStage] { stages.filter(\.active) }
    public var headline: String {
        let names = activeStages.map(\.name)
        return names.isEmpty ? "Bit-untouched bypass" : names.joined(separator: " · ")
    }

    public init(active: Bool, stages: [SignalPathDSPStage]) {
        self.active = active
        self.stages = stages
    }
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
        factor(mode, replayGainPreampDB: 0, untaggedPreampDB: 0, preventClipping: true)
    }

    public func factor(_ mode: ReplayGain, replayGainPreampDB: Double, untaggedPreampDB: Double,
                       preventClipping: Bool) -> Double {
        guard mode != .off else { return 1 }
        let album = mode == .album && albumGain != nil
        let peak = album ? albumPeak ?? trackPeak : trackPeak ?? albumPeak
        let taggedDB = album ? albumGain : trackGain
        let preamp = taggedDB != nil
            ? SoundSettings.clampPreamp(replayGainPreampDB)
            : SoundSettings.clampPreamp(untaggedPreampDB)
        let db = (taggedDB ?? 0) + preamp
        let scale = pow(10, min(60, max(-60, db)) / 20)
        guard preventClipping, let peak else { return scale }
        return min(scale, 1 / peak)
    }
}

public struct SoundSettings: Equatable, Codable, Sendable {
    package static let bandFrequencies = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    public static let bands = bandFrequencies.map { $0 < 1000 ? String($0) : "\($0 / 1000)k" }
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

    public static let balanceRange: ClosedRange<Double> = -1...1
    public static let preampRange: ClosedRange<Double> = -12...12
    public static let silenceThresholdRange: ClosedRange<Double> = -60...(-30)
    public static let silenceMinMsRange: ClosedRange<Int> = 150...1000

    public var gain: ReplayGain
    public var enabled: Bool
    public private(set) var levels: [Int]
    // Listener-only processing assembled at playback time. Never exported with a device calibration.
    public var parametric: ParametricEQ? = nil
    public var active: [Int] { enabled ? levels : Self.presets[0].levels }

    public var crossfeed: CrossfeedMode
    public var monoDownmix: Bool
    public var balance: Double {
        didSet { balance = Self.clampBalance(balance) }
    }
    public var replayGainPreampDB: Double {
        didSet { replayGainPreampDB = Self.clampPreamp(replayGainPreampDB) }
    }
    public var untaggedPreampDB: Double {
        didSet { untaggedPreampDB = Self.clampPreamp(untaggedPreampDB) }
    }
    public var preventClipping: Bool
    public var skipSilence: Bool
    public var silenceThresholdDB: Double {
        didSet { silenceThresholdDB = Self.clampSilenceThreshold(silenceThresholdDB) }
    }
    public var silenceMinMs: Int {
        didSet { silenceMinMs = Self.clampSilenceMinMs(silenceMinMs) }
    }

    public init(gain: ReplayGain = .off,
                enabled: Bool = false,
                levels: [Int] = [],
                crossfeed: CrossfeedMode = .off,
                monoDownmix: Bool = false,
                balance: Double = 0,
                replayGainPreampDB: Double = 0,
                untaggedPreampDB: Double = 0,
                preventClipping: Bool = true,
                skipSilence: Bool = false,
                silenceThresholdDB: Double = -46,
                silenceMinMs: Int = 300) {
        self.gain = gain
        self.enabled = enabled
        self.levels = levels.count == 10 ? levels.map { min(12, max(-12, $0)) } : Self.presets[0].levels
        self.crossfeed = crossfeed
        self.monoDownmix = monoDownmix
        self.balance = Self.clampBalance(balance)
        self.replayGainPreampDB = Self.clampPreamp(replayGainPreampDB)
        self.untaggedPreampDB = Self.clampPreamp(untaggedPreampDB)
        self.preventClipping = preventClipping
        self.skipSilence = skipSilence
        self.silenceThresholdDB = Self.clampSilenceThreshold(silenceThresholdDB)
        self.silenceMinMs = Self.clampSilenceMinMs(silenceMinMs)
    }

    enum CodingKeys: String, CodingKey {
        case gain, enabled, levels, crossfeed, monoDownmix, balance
        case replayGainPreampDB, untaggedPreampDB, preventClipping
        case skipSilence, silenceThresholdDB, silenceMinMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let gain = try c.decodeIfPresent(ReplayGain.self, forKey: .gain) ?? .off
        let enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        let levels = try c.decodeIfPresent([Int].self, forKey: .levels) ?? []
        let crossfeed = try c.decodeIfPresent(CrossfeedMode.self, forKey: .crossfeed) ?? .off
        let monoDownmix = try c.decodeIfPresent(Bool.self, forKey: .monoDownmix) ?? false
        let balance = try c.decodeIfPresent(Double.self, forKey: .balance) ?? 0
        let replayGainPreampDB = try c.decodeIfPresent(Double.self, forKey: .replayGainPreampDB) ?? 0
        let untaggedPreampDB = try c.decodeIfPresent(Double.self, forKey: .untaggedPreampDB) ?? 0
        let preventClipping = try c.decodeIfPresent(Bool.self, forKey: .preventClipping) ?? true
        let skipSilence = try c.decodeIfPresent(Bool.self, forKey: .skipSilence) ?? false
        let silenceThresholdDB = try c.decodeIfPresent(Double.self, forKey: .silenceThresholdDB) ?? -46
        let silenceMinMs = try c.decodeIfPresent(Int.self, forKey: .silenceMinMs) ?? 300
        self.init(gain: gain, enabled: enabled, levels: levels, crossfeed: crossfeed, monoDownmix: monoDownmix,
                  balance: balance, replayGainPreampDB: replayGainPreampDB, untaggedPreampDB: untaggedPreampDB,
                  preventClipping: preventClipping, skipSilence: skipSilence,
                  silenceThresholdDB: silenceThresholdDB, silenceMinMs: silenceMinMs)
    }

    public mutating func adjust(_ band: Int, by delta: Int) {
        guard levels.indices.contains(band), (-1...1).contains(delta) else { return }
        levels[band] = min(12, max(-12, levels[band] + delta))
    }

    public func withDsp(from other: SoundSettings) -> SoundSettings {
        SoundSettings(gain: gain, enabled: enabled, levels: levels,
                      crossfeed: other.crossfeed, monoDownmix: other.monoDownmix, balance: other.balance,
                      replayGainPreampDB: other.replayGainPreampDB, untaggedPreampDB: other.untaggedPreampDB,
                      preventClipping: other.preventClipping, skipSilence: other.skipSilence,
                      silenceThresholdDB: other.silenceThresholdDB, silenceMinMs: other.silenceMinMs)
    }

    public var crossfeedParameters: CrossfeedParameters {
        monoDownmix ? CrossfeedMode.off.parameters : crossfeed.parameters
    }

    public var balanceParameters: StereoBalanceParameters {
        StereoBalanceParameters(balance: balance)
    }

    public func gainFactor(for tags: Loudness) -> Double {
        tags.factor(gain, replayGainPreampDB: replayGainPreampDB,
                    untaggedPreampDB: untaggedPreampDB, preventClipping: preventClipping)
    }

    public var hasActiveEqualizer: Bool {
        parametric != nil || (enabled && levels.contains { $0 != 0 })
    }

    public var hasCrossfeed: Bool {
        crossfeed != .off && !monoDownmix
    }

    public var hasBalance: Bool {
        abs(balance) > 0.001
    }

    public var hasPreamp: Bool {
        gain != .off && (abs(replayGainPreampDB) > 0.01 || abs(untaggedPreampDB) > 0.01)
    }

    public var hasDspEnhancements: Bool {
        hasCrossfeed || monoDownmix || hasBalance || hasPreamp || !preventClipping || skipSilence
    }

    public var dspSettingsSummary: String {
        var parts: [String] = []
        if monoDownmix { parts.append("Mono") }
        else if crossfeed != .off { parts.append(crossfeed.rawValue) }
        if hasBalance { parts.append(Self.balanceLabel(balance)) }
        if hasPreamp { parts.append("Preamp") }
        if skipSilence { parts.append("Skip silence") }
        if !preventClipping { parts.append("Limiter off") }
        return parts.isEmpty ? "Standard" : parts.joined(separator: " · ")
    }

    public func signalPathSummary(speed: Double = 1.0) -> SignalPathDSPSummary {
        let speedActive = speed.isFinite && abs(speed - 1.0) > 0.01
        let speedText = String(format: "%g×", speed.isFinite ? speed : 1.0)
        let crossfeedValue = (monoDownmix && crossfeed != .off) ? "Bypassed (Mono)" : crossfeed.rawValue
        let eqActive = hasActiveEqualizer
        let gainActive = gain != .off
        let limiterEngaged = preventClipping && (gainActive || eqActive || hasCrossfeed || monoDownmix)
        let preampValue: String = {
            guard gainActive else { return "Off (ReplayGain off)" }
            return String(format: "%+.1f dB / %+.1f dB", replayGainPreampDB, untaggedPreampDB)
        }()
        let silenceValue = skipSilence ? "\(Int(silenceThresholdDB.rounded())) dB · \(silenceMinMs) ms" : "Off"

        let stages: [SignalPathDSPStage] = [
            SignalPathDSPStage(id: "speed", name: "Speed", value: speedText, active: speedActive),
            SignalPathDSPStage(id: "mono", name: "Mono downmix", value: monoDownmix ? "On" : "Off", active: monoDownmix),
            SignalPathDSPStage(id: "crossfeed", name: "Headphone crossfeed", value: crossfeedValue, active: hasCrossfeed),
            SignalPathDSPStage(id: "balance", name: "L/R balance", value: Self.balanceLabel(balance), active: hasBalance),
            SignalPathDSPStage(id: "equalizer", name: "Equalizer", value: eqActive ? "On" : "Off", active: eqActive),
            SignalPathDSPStage(id: "gain", name: "ReplayGain", value: gain.rawValue, active: gainActive),
            SignalPathDSPStage(id: "preamp", name: "ReplayGain preamp", value: preampValue, active: hasPreamp),
            SignalPathDSPStage(id: "limiter", name: "Clipping limiter",
                               value: preventClipping ? (limiterEngaged ? "Soft-knee (-1 dBFS)" : "Standby") : "Off",
                               active: limiterEngaged),
            SignalPathDSPStage(id: "silence", name: "Skip silence", value: silenceValue, active: skipSilence),
        ]
        let overallActive = speedActive || monoDownmix || hasCrossfeed || hasBalance || eqActive || gainActive || skipSilence
        return SignalPathDSPSummary(active: overallActive, stages: stages)
    }

    public static func balanceLabel(_ value: Double) -> String {
        let clamped = clampBalance(value)
        let percent = Int((abs(clamped) * 100).rounded())
        if percent == 0 { return "Center" }
        return clamped < 0 ? "L \(percent)%" : "R \(percent)%"
    }

    static func clampBalance(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        let clamped = min(balanceRange.upperBound, max(balanceRange.lowerBound, value))
        return abs(clamped) < 1e-9 ? 0 : clamped
    }

    static func clampPreamp(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        let clamped = min(preampRange.upperBound, max(preampRange.lowerBound, value))
        return abs(clamped) < 1e-9 ? 0 : clamped
    }

    static func clampSilenceThreshold(_ value: Double) -> Double {
        guard value.isFinite else { return -46 }
        return min(silenceThresholdRange.upperBound, max(silenceThresholdRange.lowerBound, value))
    }

    static func clampSilenceMinMs(_ value: Int) -> Int {
        min(silenceMinMsRange.upperBound, max(silenceMinMsRange.lowerBound, value))
    }
}
