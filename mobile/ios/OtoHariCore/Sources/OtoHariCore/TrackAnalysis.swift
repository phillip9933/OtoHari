import Foundation
import CoreFoundation

/// Optional DN 3.6 measurements of the library file, independent of output and Smart Fade edges.
public struct TrackAnalysis: Sendable {
    public let loudness: Loudness
    public let waveform: [Float]
    private let dr, range, peak: Double?
    private let depth: Int?
    private let integrity: InterfaceLabel?

    init(_ row: Row) {
        loudness = Loudness(row)
        func number(_ raw: Any?, _ limits: ClosedRange<Double>) -> Double? {
            guard let n = raw as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                  limits.contains(n.doubleValue) else { return nil }
            return n.doubleValue
        }
        func envelope(_ key: String) -> [Float]? {
            guard let values = row[key] as? [Any], values.count == 80 else { return nil }
            var bins: [Float] = []
            for raw in values {
                guard let value = number(raw, 0...255), value.rounded() == value else { return nil }
                bins.append(Float(value) / 255)
            }
            return bins
        }
        let peaks = envelope("waveform_peaks")
        let rms = envelope("waveform_rms")
        if let peaks, let rms {
            waveform = zip(peaks, rms).map { pair in (pair.0 + pair.1) / 2 }
        } else { waveform = peaks ?? rms ?? [] }
        dr = number(row["dr_score"], 0...100)
        range = number(row["lra_lu"], 0...150)
        peak = number(row["true_peak_dbtp"], -200...50)
        depth = number(row["effective_bit_depth"], 1...64).flatMap { Int(exactly: $0) }
        switch row["flac_md5_status"] as? String {
        case "pass": integrity = .signalFlacVerified
        case "fail": integrity = .signalFlacMismatch
        default: integrity = nil
        }
    }

    public func summary(_ language: AppLanguage) -> String {
        func decimal(_ n: Double) -> String {
            String(format: "%.1f", locale: Locale(identifier: language.rawValue), n)
        }
        var items: [String] = []
        if let dr { items.append(language[.signalDynamicRange] + " DR " + decimal(dr)) }
        if let range { items.append("LRA " + decimal(range) + " LU") }
        if let peak { items.append(language[.signalTruePeak] + " " + decimal(peak) + " dBTP") }
        if let depth { items.append(language[.signalEffectiveDepth] + " " + String(depth)) }
        if let integrity { items.append(language[integrity]) }
        return items.joined(separator: " · ")
    }
}

// A short, session-scoped cache shared by ReplayGain, waveform and Signal Path.
// Coalesce concurrent requests without making a different track wait for this one.
actor TrackAnalysisCache {
    private var entries: [String: (loaded: TimeInterval, value: TrackAnalysis)] = [:]
    private var pending: [String: Task<TrackAnalysis, Error>] = [:]

    func read(_ id: String, fetch: @escaping () async throws -> TrackAnalysis) async throws -> TrackAnalysis {
        try Task.checkCancellation()
        if let entry = entries[id], ProcessInfo.processInfo.systemUptime - entry.loaded < 60 { return entry.value }
        if let task = pending[id] { return try await task.value }
        let task = Task { try await fetch() }
        pending[id] = task
        defer { pending[id] = nil }
        let value = try await task.value
        if entries.count >= 16, let oldest = entries.min(by: { $0.value.loaded < $1.value.loaded }) {
            entries[oldest.key] = nil
        }
        entries[id] = (ProcessInfo.processInfo.systemUptime, value)
        return value
    }
}
