import Foundation

public enum SeekStyle: String, CaseIterable, Codable, Sendable {
    case standard, animated, waveform, fader, meter, glow, lcd
    public var title: String {
        switch self {
        case .animated: return "Animated wave"
        case .waveform: return "Song waveform"
        case .lcd: return "LCD"
        default: return rawValue.capitalized
        }
    }
}

/// Keep omitted tile options distinct from explicitly selected defaults during export.
public struct TimelineOptions: Codable, Equatable, Sendable {
    public var seekStyle: SeekStyle?
    public var showElapsed, showDuration, showRemaining: Bool?
    public init(seekStyle: SeekStyle? = nil, showElapsed: Bool? = nil, showDuration: Bool? = nil, showRemaining: Bool? = nil) {
        self.seekStyle = seekStyle
        self.showElapsed = showElapsed
        self.showDuration = showDuration
        self.showRemaining = showRemaining
    }

    public var style: SeekStyle { seekStyle ?? .standard }
    public var elapsed: Bool { showElapsed ?? true }
    public var duration: Bool { showDuration ?? true }
    public var remaining: Bool { showRemaining ?? false }

    public func stamp(position: Double, length: Double) -> String {
        func clock(_ seconds: Double) -> String {
            guard seconds.isFinite, seconds >= 0, seconds < 1e9 else { return "–:––" }
            return String(format: "%d:%02d", Int(seconds) / 60, Int(seconds) % 60)
        }
        let known = length.isFinite && length > 0 && length < 1e9
        let now = position.isFinite ? max(0, position) : 0
        let current = known ? min(length, now) : now
        var parts = [String]()
        if elapsed { parts.append(clock(current)) }
        if duration { parts.append(known ? clock(length) : "–:––") }
        if remaining { parts.append(known ? "−" + clock(length - current) : "–:––") }
        return parts.joined(separator: " / ")
    }
}
