import Foundation
import CoreFoundation

/// DN can serve a partial board while a background build finishes.
public struct DiscoverProgress: Sendable {
    public let refreshing: Bool
    private let states: [String: String]

    static func flag(_ document: Row) -> Bool? {
        guard let value = document["refreshing"] as? NSNumber, CFGetTypeID(value) == CFBooleanGetTypeID() else { return nil }
        return value.boolValue
    }

    init(_ document: Row) {
        refreshing = Self.flag(document) == true
        states = document.rows("section_states").reduce(into: [:]) {
            $0[$1.text("key")] = $1.text("state")
        }
    }

    public func notice(_ layout: DiscoverLayout, empty: Bool, language: AppLanguage = .en) -> String? {
        if refreshing { return language[.discoverUpdating] }
        for block in layout.sections {
            let title = layout.label(block, language)
            switch states[block.rawValue] {
            case "kept": return language[.discoverKeptVersion].replacingOccurrences(of: "{title}", with: title)
            case "source_down": return language[.discoverUnavailableNow].replacingOccurrences(of: "{title}", with: title)
            case "building": return language[.pinPreparing].replacingOccurrences(of: "{title}", with: title)
            case "needs_taste" where empty: return language[.discoverListenMore].replacingOccurrences(of: "{title}", with: title)
            case "needs_link" where empty: return language[.discoverLinkService].replacingOccurrences(of: "{title}", with: title)
            default: continue
            }
        }
        return nil
    }

    /// Only read the existing build. Never request a second rebuild or replace rows on timeout.
    public func settled(_ session: DroppedNeedle.LibrarySession, includeDeck: Bool, includeLounge: Bool = false,
                        wait: (UInt64) async throws -> Void = { try await Task.sleep(nanoseconds: $0 * 1_000_000_000) }) async throws -> BrowsePage? {
        guard refreshing else { return nil }
        guard let document = try await session.awaitBoard("discover", wait: wait) else { return nil }
        return try await session.discoverPage(document, includeDeck: includeDeck, includeLounge: includeLounge)
    }
}

extension DroppedNeedle.LibrarySession {
    func awaitBoard(_ path: String, historyOnly: Bool = false, wait: (UInt64) async throws -> Void) async throws -> Row? {
        for seconds: UInt64 in [2, 3, 5, 8, 12] {
            if offlineOnly { return nil }
            try await wait(seconds)
            try Task.checkCancellation()
            if offlineOnly { return nil }
            let document = try await read(path)
            try Task.checkCancellation()
            guard let pending = DiscoverProgress.flag(document), document["sections"] is [Row] else { throw DNError.invalidResponse }
            if !pending || (historyOnly && !historyPending(document)) { return document }
        }
        return nil
    }

    func discoverPage(_ document: Row, includeDeck: Bool, includeLounge: Bool = false) async throws -> BrowsePage {
        let guides = try await boardGuides(document, includeDeck: includeDeck)
        let visible = includeLounge ? try await withLounge(document, guides) : guides
        return BrowsePage(picks: discoverRows(document, separateStations: true, owner: sessionScope), soundSeed: soundSeed(document),
                   guides: visible, progress: DiscoverProgress(document))
    }
}
