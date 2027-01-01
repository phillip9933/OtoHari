import Foundation

public enum StationVote: Sendable { case more, less }

/// Votes belong to this listening session only. Never mutate account ratings or favorites.
public struct Station: Equatable, Sendable {
    fileprivate let pin: Pin
    public let pattern: SoundPattern?
    private let seed: Track?
    private(set) var more = [String]()
    private(set) var less = [String]()

    public init(radio: Pin) {
        pin = radio
        pattern = nil
        seed = nil
    }

    public init(_ pattern: SoundPattern, seed: Track) {
        pin = seed.pin
        self.pattern = pattern
        self.seed = seed
    }

    public func patternFor(_ trackID: String) -> SoundPattern? {
        seed?.id == trackID ? pattern : nil
    }

    public var isSoundRadio: Bool { pin.kind == .radio && pin.key.hasPrefix("sound:") }

    public var label: String {
        (pattern?.label ?? (pin.detail.isEmpty ? "Radio" : pin.detail)) + " · " + pin.title
    }

    public func voting(_ id: String, _ vote: StationVote) -> Station {
        guard pattern == nil else { return self }
        var copy = self
        copy.more = Array((more.filter { $0 != id } + (vote == .more ? [id] : [])).suffix(50))
        copy.less = Array((less.filter { $0 != id } + (vote == .less ? [id] : [])).suffix(50))
        return copy
    }

    func request(_ queue: [Track]) throws -> Row {
        var request = try pin.radioRequest()
        request["count"] = 15
        request["more_like"] = more
        request["not_this"] = less
        return radioHistory(request, queue: queue)
    }

    public func next(_ session: DroppedNeedle.LibrarySession, queue: [Track]) async throws -> [Track] {
        if let pattern, let seed {
            let anchor = pattern.followsLastTrack ? queue.last ?? seed : seed
            return try await neighbours(pattern, seed: anchor, queue: queue) { id in
                try await session.similar(id, limit: 50, allowMissing: id != anchor.id, place: anchor.membership)
            }
        }
        let planned = try await session.planRadio(request(queue))
        return Array(QueueSuggestions(planned).newSongs(in: queue).filter { !less.contains($0.id) }.prefix(15))
    }
}

extension Pin {
    func radioRequest(excludeTrackIDs: [String] = []) throws -> Row {
        let parts = key.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        guard kind == .radio, parts.count == 2 else { throw DNError.invalidResponse }
        let type = parts[0] == "sound" ? "track" : parts[0]
        guard Pin.station(type: type, seed: parts[1], title: title) != nil else { throw DNError.invalidResponse }
        var request: Row = ["seed_type": type, "seed_id": parts[1]]
        if parts[0] == "sound" { request["sound_only"] = true }
        var seen = Set<String>()
        let excluded = excludeTrackIDs.filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(100)
        if !excluded.isEmpty {
            request["station_tracks"] = excluded.map { ["local_track_id": $0] }
        }
        return request
    }
}

/// Only committed choices belong to a remembered queue. In-flight votes and retry jobs are transient.
public struct StationResume: Codable, Equatable, Sendable {
    public let station: Station
    public let exhausted: Bool

    public init(_ station: Station, exhausted: Bool) {
        self.station = station
        self.exhausted = exhausted
    }

    private enum Keys: String, CodingKey { case version, seed, pattern, more, less, exhausted }

    public func encode(to encoder: Encoder) throws {
        var fields = encoder.container(keyedBy: Keys.self)
        try fields.encode(1, forKey: .version)
        try fields.encode(station.pin, forKey: .seed)
        try fields.encodeIfPresent(station.pattern?.rawValue, forKey: .pattern)
        try fields.encode(station.more, forKey: .more)
        try fields.encode(station.less, forKey: .less)
        try fields.encode(exhausted, forKey: .exhausted)
    }

    public init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: Keys.self)
        guard try fields.decode(Int.self, forKey: .version) == 1 else { throw DNError.invalidResponse }
        let pin = try fields.decode(Pin.self, forKey: .seed)
        let more = try fields.decode([String].self, forKey: .more)
        let less = try fields.decode([String].self, forKey: .less)
        guard more.count <= 50, less.count <= 50, Set(more + less).count == more.count + less.count,
              (more + less).allSatisfy(validID) else { throw DNError.invalidResponse }
        if fields.contains(.pattern) {
            let key = try fields.decode(String.self, forKey: .pattern)
            guard let pattern = SoundPattern(rawValue: key),
                  pin.kind == .track, let song = pin.track, song.id == pin.key, validID(song.id),
                  song.albumId.isEmpty || validID(song.albumId), more.isEmpty, less.isEmpty else { throw DNError.invalidResponse }
            station = Station(pattern, seed: song)
        } else {
            _ = try pin.radioRequest()
            var restored = Station(radio: pin)
            for id in more { restored = restored.voting(id, .more) }
            for id in less { restored = restored.voting(id, .less) }
            station = restored
        }
        exhausted = try fields.decode(Bool.self, forKey: .exhausted)
    }
}
