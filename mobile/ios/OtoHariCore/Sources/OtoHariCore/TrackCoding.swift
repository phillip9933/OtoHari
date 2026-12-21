import Foundation
import CoreFoundation

// Older saves have only the five display fields. Malformed optional tags
// must never prevent the rest of an album or queue from decoding.
extension Track {
    // Keep prefetch hits across codec padding, but invalidate on a changed
    // source or a materially different decoder timeline under the same ID.
    package func waveformKey(duration: Double) -> String {
        func milliseconds(_ value: Double?) -> Int? {
            guard let value, value > 0, value <= 604800 else { return nil }
            return Int(value * 1000)
        }
        let measured = milliseconds(duration) ?? 0
        let expected = milliseconds(durationSeconds) ?? measured
        let normalized = abs(expected - measured) <= 250 ? expected : measured
        let audio = sourceAudio
        let timeline = "wave3/\(id)/\(expected)/\(normalized)/\(format ?? "")"
        let source = "\(audio?.fileSizeBytes ?? 0)/\(audio?.sampleRate ?? 0)/\(audio?.bitDepth ?? 0)/\(audio?.channels ?? 0)"
        return "\(timeline)/\(source)"
    }

    /// Translate only the metadata written by OfflineFiles.Track. Never import stream or artwork URLs.
    public static func earlierDownload(_ row: [String: Any]) throws -> Track {
        guard let id = row["id"] as? String, validID(id), let title = row["title"] as? String else {
            throw DNError.invalidResponse
        }
        var values: [String: Any] = ["id": id, "title": title,
            "albumId": (row["albumId"] as? String).flatMap { validID($0) ? $0 : nil } ?? "",
            "albumTitle": row["album"] as? String ?? "", "artistName": row["artist"] as? String ?? ""]
        for key in ["artistId", "albumArtistId", "trackNumber", "discNumber", "artistMbid",
                    "recordingMbid", "releaseGroupMbid", "genre", "dateAdded", "year", "format"] {
            values[key] = row[key]
        }
        values["sampleRate"] = row["sourceSampleRate"]
        values["bitDepth"] = row["sourceBitDepth"]
        values["bitRate"] = row["sourceBitrate"]
        values["durationSeconds"] = row["duration"]
        values["albumArtistName"] = row["albumArtist"]
        values["replaygainTrackGain"] = row["replayGainTrackDb"]
        values["replaygainAlbumGain"] = row["replayGainAlbumDb"]
        values["replaygainTrackPeak"] = row["replayGainTrackPeak"]
        values["replaygainAlbumPeak"] = row["replayGainAlbumPeak"]
        let data = try JSONSerialization.data(withJSONObject: values)
        guard data.count <= 65536 else { throw DNError.invalidResponse }
        return try JSONDecoder().decode(Track.self, from: data)
    }

    private enum Keys: String, CodingKey {
        case id, title, artistName, albumId, albumTitle, loudness, seed, durationSeconds
        case artistId, dateAdded, albumArtistId, albumArtistName, year, format, coverTile, coverUrl
        case sourceAudio, sampleRate, bitDepth, bitRate, channels, fileSizeBytes
        case artistMbid, releaseGroupMbid, recordingMbid, genre, trackNumber, discNumber
        case replaygainTrackGain, replaygainTrackPeak, replaygainAlbumGain, replaygainAlbumPeak
    }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: Keys.self)
        func tag(_ key: Keys) -> Double? { try? values.decode(Double.self, forKey: key) }
        func local(_ key: Keys) -> String? {
            (try? values.decode(String.self, forKey: key)).flatMap { validID($0) ? $0 : nil }
        }
        let albumArtist = (try? values.decode(String.self, forKey: .albumArtistName))?.trimmingCharacters(in: .whitespacesAndNewlines)
        // Local queues nest the original metadata. DN sends the tags on each file row.
        let audio = (try? values.nestedContainer(keyedBy: Keys.self, forKey: .sourceAudio)) ?? values
        let source = SourceAudio(rate: try? audio.decode(Int.self, forKey: .sampleRate),
                                 depth: try? audio.decode(Int.self, forKey: .bitDepth),
                                 bitrate: try? audio.decode(Int.self, forKey: .bitRate),
                                 channels: try? audio.decode(Int.self, forKey: .channels),
                                 bytes: try? audio.decode(Int64.self, forKey: .fileSizeBytes))
        self.init(id: try values.decode(String.self, forKey: .id), title: try values.decode(String.self, forKey: .title),
                  artistName: try values.decode(String.self, forKey: .artistName),
                  albumId: try values.decode(String.self, forKey: .albumId),
                  albumTitle: try values.decode(String.self, forKey: .albumTitle),
                  loudness: (try? values.decode(Loudness.self, forKey: .loudness)) ??
                    Loudness(trackGain: tag(.replaygainTrackGain), trackPeak: tag(.replaygainTrackPeak),
                             albumGain: tag(.replaygainAlbumGain), albumPeak: tag(.replaygainAlbumPeak)),
                  seed: (try? values.decode(RadioSeed.self, forKey: .seed)) ?? RadioSeed([
                      "artist_mbid": (try? values.decode(String.self, forKey: .artistMbid)) ?? "",
                      "recording_mbid": (try? values.decode(String.self, forKey: .recordingMbid)) ?? "",
                      "release_group_mbid": (try? values.decode(String.self, forKey: .releaseGroupMbid)) ?? "",
                      "genre": (try? values.decode(String.self, forKey: .genre)) ?? ""
                  ]), durationSeconds: validDuration(tag(.durationSeconds)),
                  trackNumber: (try? values.decode(Int.self, forKey: .trackNumber)).flatMap { $0 > 0 ? $0 : nil },
                  discNumber: (try? values.decode(Int.self, forKey: .discNumber)).flatMap { $0 > 0 ? $0 : nil },
                  artistId: local(.artistId), dateAdded: tag(.dateAdded).flatMap { $0 > 0 && $0.isFinite ? $0 : nil },
                  albumArtistId: local(.albumArtistId), albumArtistName: albumArtist?.isEmpty == false ? albumArtist : nil,
                  year: (try? values.decode(Int.self, forKey: .year)).flatMap { (1...9999).contains($0) ? $0 : nil },
                  format: sourceFormatLabel(try? values.decode(String.self, forKey: .format)),
                  coverTile: (try? values.decode(String.self, forKey: .coverTile)).flatMap(CollectionArt.trackTile)
                    ?? (try? values.decode(String.self, forKey: .coverUrl)).flatMap(CollectionArt.trackCover),
                  sourceAudio: source)
    }
}

func validDuration(_ seconds: Double?) -> Double? {
    guard let seconds, seconds > 0, seconds <= 604800 else { return nil }
    return seconds
}

// Original library tags, independent of the selected streaming profile.
private func sourceFormatLabel(_ raw: String?) -> String? {
    guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), value.utf8.count <= 32,
          value.range(of: #"^[A-Za-z0-9][A-Za-z0-9_.+-]{0,31}$"#, options: .regularExpression) != nil else { return nil }
    return value.lowercased()
}

extension Dictionary where Key == String, Value == Any {
    var releaseYear: Int? { positiveNumber("year").flatMap { $0 <= 9999 ? $0 : nil } }
    var sourceFormat: String? { sourceFormatLabel(self["format"] as? String) }

    // Daily mixes and library radio use file_format in DN v3. Library rows use format.
    var discoverFormat: String? { sourceFormatLabel(self["file_format"] as? String) ?? sourceFormat }

    func positiveNumber(_ key: String) -> Int? {
        guard let value = self[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(),
              let number = value as? Int, number > 0, number <= Int32.max else { return nil }
        return number
    }

    var trackLength: Double? {
        for key in ["duration_seconds", "duration", "duration_s"] {
            guard let value = self[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() else { continue }
            if let seconds = validDuration(value.doubleValue) { return seconds }
        }
        return nil
    }
}
