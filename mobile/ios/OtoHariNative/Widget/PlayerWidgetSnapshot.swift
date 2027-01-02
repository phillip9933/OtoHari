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

/// A tap describes an explicit change from the state that was visible. A repeated
/// or delayed tap must never toggle a newer choice back or edit a different song.
struct CompanionState: Codable, Hashable, Sendable {
    enum Field: String, Sendable { case favorite, rating, shuffle, repeatMode }

    struct Change: Equatable, Sendable {
        let field: Field
        let from: Int
        let to: Int
    }

    var favorite: Bool?
    var rating: Int?
    var shuffled: Bool?
    var repeatMode: Int?
    var upNext: String?
    var failed = false

    func change(_ field: Field, star: Int? = nil) -> Change? {
        switch field {
        case .favorite:
            guard let favorite else { return nil }
            return Change(field: field, from: favorite ? 1 : 0, to: favorite ? 0 : 1)
        case .rating:
            guard let rating, (0...5).contains(rating), let star, (1...5).contains(star) else { return nil }
            return Change(field: field, from: rating, to: star == rating ? 0 : star)
        case .shuffle:
            guard let shuffled else { return nil }
            return Change(field: field, from: shuffled ? 1 : 0, to: shuffled ? 0 : 1)
        case .repeatMode:
            guard let repeatMode, (0...2).contains(repeatMode) else { return nil }
            return Change(field: field, from: repeatMode, to: (repeatMode + 1) % 3)
        }
    }

    func accepts(_ request: Change, access: UUID, saved: PlayerWidgetSnapshot?) -> Bool {
        guard saved?.access == access else { return false }
        let star = request.to == 0 ? request.from : request.to
        return change(request.field, star: star) == request
    }
}

#if os(iOS) && DN_PLAYER_WIDGET && canImport(AppIntents)
import AppIntents

/// LiveActivityIntent executes in the host without opening its window. These
/// edits are deliberately separate from the Home Screen widget's URL actions.
@available(iOS 17.0, *)
struct PlaybackCardIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Update song or queue"
    static var isDiscoverable: Bool { false }
    static var openAppWhenRun: Bool { false }
    @MainActor static var dispatch: (@MainActor (CompanionState.Change, UUID) async -> Void)?

    @Parameter(title: "Control") var control: String
    @Parameter(title: "Previous value") var original: Int
    @Parameter(title: "Value") var target: Int
    @Parameter(title: "Item") var item: String

    init() {}
    init(_ change: CompanionState.Change, item: String) {
        control = change.field.rawValue
        original = change.from
        target = change.to
        self.item = item
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        if let field = CompanionState.Field(rawValue: control),
           let token = UUID(uuidString: item), PlayerWidgetSnapshot.read()?.access == token {
            await Self.dispatch?(.init(field: field, from: original, to: target), token)
        }
        return .result()
    }
}
#endif

struct PlaybackActivityAttributes: Codable {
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
        // Older activities only recorded play intent. Zero freezes the clock during buffering.
        var rate: Double?
        var companion: CompanionState?
        var runningRate: Double { playing ? (rate ?? 1) : 0 }

        func projectedPosition(at date: Date = Date()) -> Double {
            let base = duration > 0 ? min(position, duration) : position
            guard runningRate > 0 else { return max(0, base) }
            let advanced = base + max(0, date.timeIntervalSince(updatedAt)) * runningRate
            return duration > 0 ? min(duration, advanced) : advanced
        }

        func progress(at date: Date = Date()) -> Double {
            guard duration > 0 else { return 0 }
            return min(1, max(0, projectedPosition(at: date) / duration))
        }

        func timerRange() -> ClosedRange<Date>? {
            guard runningRate > 0, duration > 0 else { return nil }
            let start = updatedAt.addingTimeInterval(-position / runningRate)
            let end = start.addingTimeInterval(duration / runningRate)
            guard end > start else { return nil }
            return start...end
        }
    }

    var scope: String
}

#if os(iOS) && canImport(ActivityKit)
import ActivityKit

@available(iOS 16.2, *)
extension PlaybackActivityAttributes: ActivityAttributes {}
#endif
