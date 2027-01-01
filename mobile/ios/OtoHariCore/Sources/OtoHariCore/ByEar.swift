import Foundation
import CoreFoundation

func soundBool(_ value: Any?) -> Bool {
    guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return false }
    return number.boolValue
}

public struct SoundStatus: Sendable {
    public let enabled: Bool
    public let indexing: Bool
    public let analysed: Int
    public let mapped: Int
}

public extension DroppedNeedle.LibrarySession {
    func soundStatus() async throws -> SoundStatus {
        guard !offlineOnly else { throw DNError.denied }
        let row = try await read("sound/status")
        return SoundStatus(enabled: soundBool(row["enabled"]), indexing: soundBool(row["is_indexing"]),
                           analysed: requestCount(row["analysed_count"]) ?? 0, mapped: requestCount(row["albums_mapped"]) ?? 0)
    }
}

// New Sound endpoints must assert access. Only the older bench may omit the fields.
func playableSoundTrack(_ row: Row) -> Track? {
    guard soundBool(row["playable"]), row.local("album_id") != nil,
          ["yours", "on_server"].contains(row.text("place")), !row.text("title").isEmpty else { return nil }
    return benchTrack(row)
}


public enum SoundUnavailable: String, Error {
    case noData = "DN has no sound analysis for this track yet."
    case disabled = "Sound analysis is off in DroppedNeedle."
    public var label: InterfaceLabel { self == .disabled ? .earOff : .earNoData }
}

public struct SoundMatch: Sendable {
    public let track: Track
    private let similarity: InterfaceLabel?
    public var closeness: String { closeness(in: .en) }
    public func closeness(in language: AppLanguage) -> String { similarity.map { language[$0] } ?? "" }
    public let tags: [String]

    init(track: Track, row: Row) {
        self.track = track
        switch row.text("closeness") {
        case "very_close": similarity = .earVeryClose
        case "close": similarity = .earClose
        case "further": similarity = .earFurther
        default: similarity = nil
        }
        var seen = Set<String>()
        tags = Array((row["shared_tags"] as? [String] ?? []).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(6))
    }
}

func benchTrack(_ row: Row) -> Track? {
    if row["playable"] != nil && !soundBool(row["playable"]) { return nil }
    if row["place"] != nil && !["yours", "on_server"].contains(row.text("place")) { return nil }
    guard let id = row.local("track_id") else { return nil }
    return Track(id: id, title: row.text("title"), artistName: row.text("artist_name"),
                 albumId: row.local("album_id") ?? "", albumTitle: row.text("album_title"),
                 loudness: Loudness(row, library: true), seed: RadioSeed(row), durationSeconds: row.trackLength,
                 trackNumber: requestCount(row["track_number"]).flatMap { $0 > 0 ? $0 : nil },
                 discNumber: requestCount(row["disc_number"]).flatMap { $0 > 0 ? $0 : nil },
                 artistId: row.local("artist_id"),
                 year: row.releaseYear, format: row.sourceFormat, sourceAudio: SourceAudio(row),
                 membership: AlbumPlace(rawValue: row.text("place")))
}

func soundSeed(_ document: Row) -> Track? {
    let section = document.rows("sections").map { $0.row("content") }.first { $0.text("shape") == "sound_bench" }
    return benchTrack(section?.row("sound_bench").row("seed") ?? [:])
}

/// The same scale on both traces. These are model measurements, not a playback timeline.
public struct SoundComparison: Sendable {
    public let seed, match: [Double]

    init(_ first: [Double], _ second: [Double]) throws {
        let values = first + second
        guard first.count == 200, second.count == 200, values.allSatisfy({ $0.isFinite }),
              let low = values.min(), let high = values.max(), (high - low).isFinite else { throw DNError.invalidResponse }
        func normalize(_ value: Double) -> Double { low == high ? 0.5 : (value - low) / (high - low) }
        seed = first.map(normalize)
        match = second.map(normalize)
    }
}

public extension DroppedNeedle.LibrarySession {
    func compareSound(_ first: String, _ second: String) async throws -> SoundComparison {
        async let a = measures(first)
        async let b = measures(second)
        return try await SoundComparison(a, b)
    }

    private func measures(_ id: String) async throws -> [Double] {
        guard validID(id) else { throw DNError.invalidResponse }
        let data = try await read("library/tracks/" + id + "/sound")
        guard let values = data["measures"] as? [NSNumber], values.count == 200,
              values.allSatisfy({ CFGetTypeID($0) != CFBooleanGetTypeID() }) else { throw DNError.invalidResponse }
        return values.map { $0.doubleValue }
    }
}
