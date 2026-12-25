import Foundation

/// Both targets use this small, credential-free display record. The normal app does not request a shared container.
struct PlayerWidgetSnapshot: Codable, Equatable {
    static let kind = "DNNowPlaying"
    static var hostID: String? {
        #if DN_PLAYER_WIDGET
        guard let bundle = Bundle.main.bundleIdentifier, !bundle.isEmpty else { return nil }
        return bundle.hasSuffix(".NowPlayingWidget") ? String(bundle.dropLast(".NowPlayingWidget".count)) : bundle
        #else
        return nil
        #endif
    }
    static var containerURL: URL? {
        #if os(iOS)
        guard let hostID else { return nil }
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group." + hostID)
        #else
        return nil
        #endif
    }
    static var url: URL? {
        containerURL?.appendingPathComponent("now-playing.json", isDirectory: false)
    }
    static var liveActivityArtworkDirectory: URL? {
        containerURL?.appendingPathComponent("live-activity-artwork", isDirectory: true)
    }
    static func liveActivityArtworkURL(occurrence: String) -> URL? {
        guard let dir = liveActivityArtworkDirectory else { return nil }
        let filtered = occurrence.unicodeScalars.filter {
            ($0 >= "0" && $0 <= "9") || ($0 >= "a" && $0 <= "z") || ($0 >= "A" && $0 <= "Z") || $0 == "-" || $0 == "_"
        }
        let stem = String(String.UnicodeScalarView(filtered)).prefix(64)
        return dir.appendingPathComponent((stem.isEmpty ? "current" : String(stem)) + ".jpg", isDirectory: false)
    }
    let scope: String, occurrence: String, access: UUID
    let title: String, artist: String, playing: Bool, canNext: Bool, artwork: Data?
    static func read() -> Self? {
        guard let url, let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 300_000,
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }
    static func action(_ raw: String, hostID: String, occurrence: String?, saved: Self?) -> String? {
        guard let link = URLComponents(string: raw), link.scheme == hostID + ".widgets", link.host == "player",
              link.user == nil, link.password == nil, link.port == nil, link.fragment == nil else { return nil }
        if link.path == "/open" && link.query == nil { return "open" }
        guard ["/play", "/pause", "/previous", "/next"].contains(link.path), let saved, saved.occurrence == occurrence,
              link.queryItems == [URLQueryItem(name: "item", value: saved.access.uuidString)] else { return nil }
        return String(link.path.dropFirst())
    }
    static func link(_ action: String = "open", access: UUID? = nil) -> URL? {
        guard let hostID else { return nil }
        var link = URLComponents()
        link.scheme = hostID + ".widgets"; link.host = "player"; link.path = "/" + action
        if let access { link.queryItems = [URLQueryItem(name: "item", value: access.uuidString)] }
        return link.url
    }
}

#if os(iOS) && canImport(ActivityKit)
import ActivityKit

@available(iOS 16.2, *)
struct PlaybackActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var title: String
        var artist: String
        var album: String
        var playing: Bool
        var canNext: Bool
        var position: Double
        var duration: Double
        var updatedAt: Date
        var miniWaveform: [Double]
        var artworkPath: String?
        var accessToken: String?

        func projectedPosition(at date: Date = Date()) -> Double {
            let base = duration > 0 ? min(position, duration) : position
            guard playing else { return max(0, base) }
            let advanced = base + max(0, date.timeIntervalSince(updatedAt))
            return duration > 0 ? min(duration, advanced) : advanced
        }

        func progress(at date: Date = Date()) -> Double {
            guard duration > 0 else { return 0 }
            return min(1, max(0, projectedPosition(at: date) / duration))
        }

        func timerRange(at date: Date = Date()) -> ClosedRange<Date>? {
            guard playing, duration > 0 else { return nil }
            let current = projectedPosition(at: date)
            let start = date.addingTimeInterval(-current)
            let end = start.addingTimeInterval(duration)
            guard end > start else { return nil }
            return start...end
        }
    }

    var scope: String
}
#endif
