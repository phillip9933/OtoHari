import Foundation

/// The remote's location belongs to the artwork screen, independent of track changes.
/// Rating and playlist edits keep their selection. Lyrics and controls follow the current song.
public enum ArtworkPane: Equatable, Sendable {
    public enum Action: Hashable, Sendable { case browser, timer, lyrics, suggestions, savedQueues, rating, playlist }
    public enum PlaylistSource: Sendable { case current, browser, savedQueues }
    case playlist([Track], from: PlaylistSource)
    case display, controls(Action?), browser, timer, lyrics, suggestions, savedQueues, rating(Track)

    public func back() -> Self {
        switch self {
        case .browser: return .controls(.browser)
        case .timer: return .controls(.timer)
        case .lyrics: return .controls(.lyrics)
        case .suggestions: return .controls(.suggestions)
        case .savedQueues: return .controls(.savedQueues)
        case .rating: return .controls(.rating)
        case .playlist(_, .current): return .controls(.playlist)
        case .playlist(_, .browser): return .browser
        case .playlist(_, .savedQueues): return .savedQueues
        case .controls, .display: return .display
        }
    }

    public func focus(station: Bool) -> Action? {
        guard case .controls(let button) = self else { return nil }
        return station && button == .suggestions ? nil : button
    }
}

/// Focus by occurrence. The same track can appear more than once in a playlist.
public enum QuickTarget: Hashable, Sendable {
    case row(Int, enqueue: Bool = false), shortcut(Int), explore(Int), category(LibraryBlock)
    case recent(String), all, catalog, search, query, play, shuffle, queueAll, back, retry, placement
}

public struct QuickPage: Identifiable, Sendable {
    public let id = UUID()
    fileprivate let isWindow: Bool
    private let pinOffset: Int?
    public var followsPins: Bool { pinOffset != nil }
    public func visibleRows(_ pins: [Pin], limit: Int = 41) -> [QuickRow] {
        guard let pinOffset else { return rows }
        return QuickMusic.pinRows(pins, offset: pinOffset, limit: limit)
    }
    public let title: String
    public let rows: [QuickRow]
    public let empty: String
    public let tracks: [Track]
    public let start: QuickSelection?
    public fileprivate(set) var query: String?
    public fileprivate(set) var target: QuickTarget

    fileprivate init(_ folder: QuickMusic? = nil, rows: [QuickRow] = [], empty: String? = nil, query: String? = nil, opened: Pin? = nil) {
        isWindow = folder?.isWindow ?? false
        pinOffset = folder?.pinOffset
        title = opened?.title ?? folder?.title ?? (query == nil ? "Choose music" : "Search")
        self.rows = rows
        self.empty = empty ?? folder?.emptyMessage ?? "No music here yet."
        tracks = folder?.completeTracks(rows) ?? []
        start = folder?.pagedStart(rows)
        self.query = query
        target = query == nil ? .row(0) : .query
    }

    public func recent(_ searches: RecentSearches) -> [SearchHint] {
        searches.matching(query ?? "", destination: .all, scope: .all).filter { QuickMusic.searchTerm($0.term) != nil }
    }

    public func destination(_ visible: [QuickRow], station: Bool, recent: [SearchHint] = []) -> QuickTarget {
        if let query {
            if case .recent(let id) = target, recent.contains(where: { $0.id == id }) { return target }
            if target == .catalog, QuickMusic.catalog(query) != nil { return target }
            if target == .all, QuickMusic.searchTerm(query) != nil { return target }
            if case .category = target, QuickMusic.searchTerm(query) != nil { return target }
            return .query
        }
        if target == .search { return target }
        if visible.isEmpty { return .back }
        if (target == .play || target == .shuffle) && (start != nil || !tracks.isEmpty) { return target }
        if target == .queueAll && !station && !tracks.isEmpty { return target }
        if case .shortcut(let index) = target {
            let slots = visible.indices.filter { visible[$0].folder?.isPins != true }
            return .row(slots.indices.contains(index) ? slots[index] : visible.count - 1)
        }
        if case .explore(let index) = target {
            let position = min(max(0, index), visible.count - 1)
            return visible[position].explore == nil ? .row(position) : .explore(position)
        }
        guard case .row(let index, let enqueue) = target else { return .row(0) }
        let position = min(max(0, index), visible.count - 1)
        return .row(position, enqueue: enqueue && !station && visible[position].selection != nil)
    }
}

/// Lives with the artwork session. Pending loads and queue mutations stay in the view.
public struct QuickHistory: Sendable {
    private var pages = [QuickPage()]
    private var lastQuery = ""
    public init() {}
    public var current: QuickPage { pages[pages.count - 1] }
    public var atRoot: Bool { pages.count == 1 }

    private mutating func push(_ page: QuickPage) {
        if let query = current.query { lastQuery = SongLink.present(query) ? "" : query }
        if pages.count >= 20 { pages.remove(at: 1) }
        pages.append(page)
    }

    public mutating func remember(_ target: QuickTarget) { pages[pages.count - 1].target = target }
    // The first pin adds a shortcut while we're inside another folder.
    // Store a root slot without Pins. Deeper lists still use exact occurrences.
    public mutating func rememberRow(_ index: Int, rows: [QuickRow]) {
        guard atRoot else { remember(.row(index)); return }
        let slots = rows.indices.filter { rows[$0].folder?.isPins != true }
        if let slot = slots.firstIndex(of: index) { remember(.shortcut(slot)) }
        else { remember(.row(index)) }
    }

    public mutating func beginSearch() {
        remember(.search)
        push(QuickPage(query: lastQuery))
    }

    public mutating func editQuery(_ text: String) {
        guard current.query != nil else { return }
        let value = text.utf16.count > 128 ? SongLink.extract(text) : text
        guard let value else { return }
        pages[pages.count - 1].query = value
        remember(.query)
    }

    public mutating func open(_ folder: QuickMusic, rows: [QuickRow], empty: String? = nil, opened: Pin? = nil) {
        let page = QuickPage(folder, rows: rows, empty: empty, opened: opened)
        // A refreshed Discover board or catalog page replaces all of its local More windows.
        if folder.replacesPage {
            while !atRoot && current.isWindow { pages.removeLast() }
            if !atRoot { pages[pages.count - 1] = page; return }
        }
        push(page)
    }

    public mutating func back() -> Bool {
        guard !atRoot else { return false }
        if let query = current.query { lastQuery = SongLink.present(query) ? "" : query }
        pages.removeLast()
        return true
    }
}
