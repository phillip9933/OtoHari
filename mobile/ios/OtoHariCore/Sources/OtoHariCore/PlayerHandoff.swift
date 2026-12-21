import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum HandoffAction: String, Codable, Hashable, Sendable {
    case play, pause, next, previous, transfer
}

public struct HandoffDevice: Decodable, Identifiable, Equatable, Sendable {
    public let id, name: String
    public let playing, canTransfer, busy: Bool
    public let title, error: String?
}

public struct HandoffCommand: Equatable, Sendable {
    public let id: String
    public let action: HandoffAction
    public let queue: HandoffQueue?
    public let invalid: Bool

    public init(id: String, action: HandoffAction, queue: HandoffQueue? = nil, invalid: Bool = false) {
        self.id = id
        self.action = action
        self.queue = queue
        self.invalid = invalid
    }
}

public struct HandoffUpdate: Equatable, Sendable {
    public let devices: [HandoffDevice]
    public let command: HandoffCommand?
}

public struct HandoffReceipt: Equatable, Sendable {
    public let id: String
    public let queue: HandoffQueue?
    public let error: String?

    public init(id: String, queue: HandoffQueue? = nil, error: String? = nil) {
        self.id = id
        self.queue = queue
        self.error = error
    }
}

private func handoffUUID(_ id: String) -> Bool {
    id.utf8.count == 36 && UUID(uuidString: id)?.uuidString.lowercased() == id.lowercased()
}

private func handoffText(_ text: String, limit: Int) -> String {
    if text.utf8.count <= limit { return text }
    var size = 0
    return String(text.prefix { character in
        size += character.utf8.count
        return size <= limit
    })
}

// Never serialize Track or QueueSnapshot directly. Only the DN transfer fields
// can cross devices, never local filenames, queue paging or playback credentials.
private struct HandoffTrack: Codable {
    let id, title, artist, album: String
    let artistId, albumId, format: String?
    let trackNumber, discNumber: Int?
    let duration: Double?
    let artistMbid, releaseGroupMbid, recordingMbid: String?
    let replaygainTrackGain, replaygainAlbumGain, replaygainTrackPeak, replaygainAlbumPeak: Double?

    init(_ song: Track) {
        id = song.id
        title = song.title
        artist = song.artistName
        album = song.albumTitle
        artistId = song.artistId
        albumId = song.albumId.isEmpty ? nil : song.albumId
        format = song.format
        trackNumber = song.trackNumber
        discNumber = song.discNumber
        duration = song.durationSeconds
        func mbid(_ value: String?) -> String? { value.flatMap { handoffUUID($0) ? $0 : nil } }
        artistMbid = mbid(song.seed?.artist)
        releaseGroupMbid = mbid(song.seed?.album)
        recordingMbid = mbid(song.seed?.recording)
        replaygainTrackGain = song.loudness.trackGain
        replaygainAlbumGain = song.loudness.albumGain
        replaygainTrackPeak = song.loudness.trackPeak
        replaygainAlbumPeak = song.loudness.albumPeak
    }

    var valid: Bool {
        func local(_ value: String) -> Bool {
            (1...128).contains(value.utf8.count) && value.utf8.allSatisfy {
                (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
            }
        }
        return local(id) && [artistId, albumId].compactMap { $0 }.allSatisfy { $0.isEmpty || local($0) }
            && [artistMbid, releaseGroupMbid, recordingMbid].compactMap { $0 }.allSatisfy { $0.isEmpty || handoffUUID($0) }
            && [title, artist, album].allSatisfy { $0.utf8.count <= 1024 } && (format?.utf8.count ?? 0) <= 64
            && (0...604_800).contains(duration ?? 0)
            && [trackNumber, discNumber].compactMap { $0 }.allSatisfy { Int32(exactly: $0) != nil }
            && [replaygainTrackGain, replaygainTrackPeak, replaygainAlbumGain, replaygainAlbumPeak]
                .compactMap { $0 }.allSatisfy { $0.isFinite }
    }

    var song: Track {
        var track = Track(id: id, title: title, artistName: artist, albumId: albumId ?? "", albumTitle: album)
        track.artistId = artistId?.isEmpty == false ? artistId : nil
        track.format = format
        track.durationSeconds = validDuration(duration)
        track.trackNumber = trackNumber
        track.discNumber = discNumber
        track.seed = RadioSeed(["artist_mbid": artistMbid ?? "", "recording_mbid": recordingMbid ?? "",
                                "release_group_mbid": releaseGroupMbid ?? ""])
        track.loudness = Loudness(trackGain: replaygainTrackGain, trackPeak: replaygainTrackPeak,
                                  albumGain: replaygainAlbumGain, albumPeak: replaygainAlbumPeak)
        return track
    }
}

private struct TransferPayload: Codable {
    let tracks: [HandoffTrack]
    let index: Int
    let playing: Bool
    let positionMs: Int64

    var valid: Bool {
        tracks.count <= 2_000 && tracks.indices.contains(index) && (0...604_800_000).contains(positionMs)
            && tracks.allSatisfy(\.valid)
    }
}

private func handoffJSON<T: Encodable>(_ value: T) throws -> Data {
    let encoder = JSONEncoder()
    encoder.keyEncodingStrategy = .convertToSnakeCase
    encoder.outputFormatting = .withoutEscapingSlashes
    return try encoder.encode(value)
}

public struct HandoffQueue: Equatable, Sendable {
    public let snapshot: QueueSnapshot
    public let playing: Bool
    private static let limit = 700_000

    private init(_ snapshot: QueueSnapshot, playing: Bool) {
        self.snapshot = snapshot
        self.playing = playing
    }

    fileprivate var payload: TransferPayload {
        TransferPayload(tracks: snapshot.tracks.map(HandoffTrack.init), index: snapshot.index,
                        playing: playing, positionMs: snapshot.offsetMs)
    }

    public static func capture(_ snapshot: QueueSnapshot, playing: Bool) -> Self? {
        guard snapshot.next == nil, snapshot.windowStart == 0, snapshot.station == nil,
              snapshot.tracks.count <= 2_000, snapshot.tracks.indices.contains(snapshot.index) else { return nil }
        let result = Self(snapshot, playing: playing)
        let wire = result.payload
        guard wire.valid, let encoded = try? handoffJSON(wire), encoded.count <= limit else { return nil }
        return result
    }

    fileprivate static func receive(_ object: Any) -> Self? {
        // Include unknown fields in the bound, before decoding the allowed metadata.
        guard let row = object as? Row, let tracks = row["tracks"] as? [Any], tracks.count <= 2_000,
              let data = try? JSONSerialization.data(withJSONObject: row, options: .withoutEscapingSlashes),
              data.count <= limit else { return nil }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        guard let wire = try? decoder.decode(TransferPayload.self, from: data), wire.valid else { return nil }
        let queue = QueueSnapshot(tracks: wire.tracks.map(\.song), index: wire.index, offsetMs: wire.positionMs,
                                  repeatMode: 0, next: nil)
        return Self(queue, playing: wire.playing)
    }
}

private struct Heartbeat: Encodable {
    struct Receipt: Encodable {
        let id: String
        let queue: TransferPayload?
        let error: String?
    }

    let id, name: String
    let playing, canTransfer: Bool
    let title: String?
    let receipt: Receipt?
    let disconnect: Bool?
}

private struct DeviceControl: Encodable {
    let id = UUID().uuidString.lowercased()
    let target: String
    let action: HandoffAction
    let destination: String?
}

private extension HandoffUpdate {
    init(data: Data) throws {
        guard let row = try JSONSerialization.jsonObject(with: data) as? Row, let list = row["devices"] as? [Row]
        else { throw DNError.invalidResponse }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        devices = try decoder.decode([HandoffDevice].self, from: JSONSerialization.data(withJSONObject: list))
        guard devices.allSatisfy({ handoffUUID($0.id) }), Set(devices.map { $0.id.lowercased() }).count == devices.count
        else { throw DNError.invalidResponse }
        guard let incoming = row["command"], !(incoming is NSNull) else { command = nil; return }
        guard let instruction = incoming as? Row, let id = instruction["id"] as? String, handoffUUID(id),
              let action = HandoffAction(rawValue: instruction.text("action")) else { throw DNError.invalidResponse }

        // A transfer without a queue asks the source to pause and send its queue.
        // An invalid destination payload must never trigger that opposite action.
        if let value = instruction["queue"], !(value is NSNull) {
            let queue = action == .transfer ? HandoffQueue.receive(value) : nil
            command = HandoffCommand(id: id, action: action, queue: queue, invalid: queue == nil)
        } else { command = HandoffCommand(id: id, action: action) }
    }
}

public extension DroppedNeedle.LibrarySession {
    private func handoffPost<T: Encodable>(_ method: String, _ body: T, limit: Int) async throws -> Reply {
        try Task.checkCancellation()
        var call = request("playback/devices/" + method)
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try handoffJSON(body)
        let reply = try await client.fetch(call, limit)
        try Task.checkCancellation()
        guard reply.status != 401 else { throw DNError.signedOut }
        return reply
    }

    func handoffSync(id: String, name: String, playing: Bool, canTransfer: Bool, title: String?,
                     receipt: HandoffReceipt? = nil, disconnect: Bool = false) async throws -> HandoffUpdate? {
        let name = handoffText(name.trimmingCharacters(in: .whitespacesAndNewlines), limit: 60)
        guard handoffUUID(id), !name.isEmpty else { throw DNError.invalidResponse }
        var ack: Heartbeat.Receipt?
        if !disconnect, let receipt {
            guard handoffUUID(receipt.id), receipt.error == nil || receipt.queue == nil else { throw DNError.invalidResponse }
            ack = .init(id: receipt.id, queue: receipt.queue?.payload,
                        error: receipt.error.map { handoffText($0, limit: 180) })
        }
        let body = Heartbeat(id: id, name: name, playing: !disconnect && playing, canTransfer: !disconnect && canTransfer,
                             title: disconnect ? nil : title.map { handoffText($0, limit: 1024) },
                             receipt: ack, disconnect: disconnect ? true : nil)
        let reply = try await handoffPost("sync", body, limit: 1_048_576)
        switch reply.status {
        case 403, 404, 405, 501: return nil
        case 200: return try HandoffUpdate(data: reply.data)
        default: throw DNError.invalidResponse
        }
    }

    func handoffControl(target: String, action: HandoffAction, destination: String? = nil) async throws {
        guard handoffUUID(target) else { throw DNError.invalidResponse }
        if action == .transfer {
            guard let destination, handoffUUID(destination), destination.lowercased() != target.lowercased()
            else { throw DNError.invalidResponse }
        } else if destination != nil { throw DNError.invalidResponse }
        let body = DeviceControl(target: target, action: action, destination: destination)
        let reply = try await handoffPost("control", body, limit: 16_384)
        guard reply.status == 204 else { throw DNError.invalidResponse }
    }
}
