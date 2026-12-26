import Foundation
import CoreFoundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private let signalValues: [String: InterfaceLabel] = Dictionary(uniqueKeysWithValues:
    [InterfaceLabel.signalManual, .signalAuto, .signalCache, .signalConverted, .signalOriginal, .signalNetwork, .signalDN,
     .signalMobile, .signalUnknownMobile, .signalRequestOriginal,
     .signalFileDirect, .signalFileLive, .signalFileDeclined,
     .signalDisabled, .pinTrack, .miniAlbum]
        .map { (AppLanguage.en[$0], $0) })

public extension AppLanguage {
    func signalValue(_ source: String) -> String { signalValues[source].map { self[$0] } ?? source }
}

/// Only actual file, decoder or output metadata belongs here. A requested bitrate is a ceiling.
public func audioDescription(_ codec: String?, rate: Int = 0, channels: Int = 0, depth: Int = 0, kbps: Int = 0) -> String {
    var parts = [String]()
    if let codec, !codec.isEmpty { parts.append(codec) }
    if (1...64).contains(depth) { parts.append("\(depth)-bit") }
    if (1...1_000_000).contains(rate) { parts.append("\(rate) Hz") }
    switch channels {
    case 1: parts.append("Mono")
    case 2: parts.append("Stereo")
    case 3...64: parts.append("\(channels) ch")
    default: break
    }
    if (1...100_000).contains(kbps) { parts.append("\(kbps) kbps") }
    return parts.joined(separator: " · ")
}

/// Measurements of the original library file, independent of delivery or output.
struct SourceAudio: Encodable, Equatable, Sendable {
    let sampleRate, bitDepth, bitRate, channels: Int?
    let fileSizeBytes: Int64?

    init?(rate: Int?, depth: Int?, bitrate: Int?, channels: Int?, bytes: Int64?) {
        sampleRate = rate.flatMap { (1...1_000_000).contains($0) ? $0 : nil }
        bitDepth = depth.flatMap { (1...64).contains($0) ? $0 : nil }
        bitRate = bitrate.flatMap { (1...100_000).contains($0) ? $0 : nil }
        self.channels = channels.flatMap { (1...64).contains($0) ? $0 : nil }
        fileSizeBytes = bytes.flatMap { $0 > 0 ? $0 : nil }
        if sampleRate == nil && bitDepth == nil && bitRate == nil && self.channels == nil && fileSizeBytes == nil { return nil }
    }

    init?(_ row: Row) {
        let size = row["file_size_bytes"] as? NSNumber
        self.init(rate: row.positiveNumber("sample_rate"), depth: row.positiveNumber("bit_depth"),
                  bitrate: row.positiveNumber("bit_rate"), channels: row.positiveNumber("channels"),
                  bytes: size.flatMap { CFGetTypeID($0) == CFBooleanGetTypeID() ? nil : $0 as? Int64 })
    }
}

private let losslessAlbumFormats: Set<String> = ["FLAC", "ALAC", "WAV", "PCM", "AIFF", "APE", "WAVPACK-LOSSLESS"]

/// Evaluate each file or decoder format independently, before its measurements become display text.
public enum SignalFidelity: Sendable {
    case unknown, standard, lossless, hiRes

    public var isLossless: Bool { self == .lossless || self == .hiRes }

    public init(_ codec: String?, rate: Int?, depth: Int?) {
        let name = codec?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() ?? ""
        if losslessAlbumFormats.contains(name) || name == "DSD" {
            self = (17...64).contains(depth ?? 0) || (48_001...1_000_000).contains(rate ?? 0) ? .hiRes : .lossless
        } else {
            self = ["MP3", "AAC", "OPUS", "VORBIS"].contains(name) ? .standard : .unknown
        }
    }
}

/// Use every known file in the album. A partial page cannot establish album-wide quality.
public func albumQuality(_ tracks: [Track], language: AppLanguage, paged: Bool, total: Int?) -> String? {
    guard !paged, !tracks.isEmpty, (total ?? 0) <= tracks.count else { return nil }
    let formats = Set(tracks.map { $0.format?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() ?? "" })
    guard !formats.contains("") else { return nil }
    if !formats.isSubset(of: losslessAlbumFormats) { return formats.count == 1 ? formats.first : nil }
    let high = tracks.allSatisfy { ($0.sourceAudio?.bitDepth ?? 0) > 16 || ($0.sourceAudio?.sampleRate ?? 0) > 48_000 }
    return language[high ? .albumHiRes : .albumLossless]
}

/// A read-only view of a single file. The current stream may be converted.
public struct TrackReport: Sendable {
    public let artist, album, albumArtist, genre, codec: String?
    public let year, disc, number, sampleRate, channels, depth, bitrate: Int?
    public let added, duration: Double?
    public let bytes: Int64?
    public var hasCredits: Bool {
        artist != nil || album != nil || albumArtist != nil || genre != nil ||
            year != nil || disc != nil || number != nil || added != nil
    }
    public var fidelity: SignalFidelity { SignalFidelity(codec, rate: sampleRate, depth: depth) }
    public var audio: String {
        audioDescription(codec, rate: sampleRate ?? 0, channels: channels ?? 0, depth: depth ?? 0, kbps: bitrate ?? 0)
    }

    public init(_ track: Track, stored: Track? = nil) {
        self.init(track, stored: stored, row: [:])
    }

    init(_ track: Track, stored: Track?, row: Row) {
        let saved = stored.flatMap { item in
            item.id == track.id && (track.albumId.isEmpty || item.albumId.isEmpty || item.albumId == track.albumId) ? item : nil
        }
        func text(_ fields: String?...) -> String? {
            fields.compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty }
        }
        func positive(_ key: String) -> Double? {
            guard let raw = row[key] as? NSNumber, CFGetTypeID(raw) != CFBooleanGetTypeID(),
                  raw.doubleValue.isFinite, raw.doubleValue > 0 else { return nil }
            return raw.doubleValue
        }
        artist = text(row["artist_name"] as? String, track.artistName, saved?.artistName)
        album = text(row["album_title"] as? String, track.albumTitle, saved?.albumTitle)
        albumArtist = text(row["album_artist_name"] as? String, track.albumArtistName, saved?.albumArtistName)
        genre = text(RadioSeed(row)?.genre, track.seed?.genre, saved?.seed?.genre)
        year = row.releaseYear ?? track.year ?? saved?.year
        disc = row.positiveNumber("disc_number") ?? track.discNumber ?? saved?.discNumber
        number = row.positiveNumber("track_number") ?? track.trackNumber ?? saved?.trackNumber
        added = (positive("date_added") ?? track.dateAdded ?? saved?.dateAdded).flatMap { $0 > 0 && $0 < 253402300800 ? $0 : nil }
        duration = row.trackLength ?? track.durationSeconds ?? saved?.durationSeconds
        let encoding = [row["format"] as? String, row["file_format"] as? String, track.format, saved?.format]
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { $0.range(of: "^[a-zA-Z0-9+._ -]{1,32}$", options: .regularExpression) != nil }?.uppercased()
        codec = encoding
        func metadata(_ song: Track?) -> SourceAudio? {
            guard encoding == nil || song?.format?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() == encoding
                else { return nil }
            return song?.sourceAudio
        }
        let original = SourceAudio(row) ?? metadata(track) ?? metadata(saved)
        sampleRate = original?.sampleRate
        channels = original?.channels
        depth = original?.bitDepth
        bitrate = original?.bitRate
        bytes = original?.fileSizeBytes
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Only the server can grant aggregate counts. A missing endpoint is different from zero plays.
    func serverPlays(_ track: Track) async throws -> Int64? {
        struct Totals: Decodable { let tracks: [String: Int64] }
        guard !offlineOnly, validID(track.id), try await read("me")["role"] as? String == "admin" else { return nil }
        var call = request("library/play-totals")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["tracks": [track.id]])
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 200 else { return nil }
        let count = try reply.decode(Totals.self).tracks[track.id] ?? 0
        return count >= 0 ? count : nil
    }

    func trackReport(_ track: Track, stored: Track? = nil) async throws -> TrackReport? {
        guard !offlineOnly, let row = try await trackDetails(track) else { return nil }
        if !track.albumId.isEmpty, let album = row["album_id"], !(album is NSNull),
           album as? String != track.albumId { return nil }
        return TrackReport(track, stored: stored, row: row)
    }

    func libraryAudio(_ track: Track) async throws -> String? {
        guard let description = try await trackReport(track)?.audio else { return nil }
        return description.isEmpty ? nil : description
    }
}
