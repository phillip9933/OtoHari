#if os(iOS)
import Foundation
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct HomeSwipeSample: Equatable {
    let owner: String
    let shelf: HomeShelf
    let pins: [Pin]
}

enum LibraryNavRoute: Hashable {
    case category(Destination)
    case playlistFolder(PlaylistFolderScope)
    case section(key: String, returnHome: Bool, historyIndex: Int)
    case detail(id: String, kind: Pin.Kind, historyIndex: Int)
    case boardBlock(LibraryBlock, saved: Bool)
    case boardItem(String)
    case fileSearch
    case fileSearchBlock(LibraryBlock)
    case fileSearchItem(String)
    case playlistDiscovery
    case byEar
    case explore(String)
    case catalog(String)
    case weekly(WeeklyTab)
    case weeklySettings
    case discoverChoices
    case taste
    case recap(Int)
    case builder
    case smart
    case editions(String)
    case albumTransfers(String)
    case history
}

struct LibraryNavState: Equatable {
    struct HistoryEntry: Equatable {
        let destination: Destination
        let detail: Pin?
        let sectionKey: String?
        let returnHome: Bool
        let shelf: String?
        let fromSmart: Bool
        let hasByEar: Bool
        let guideID: String?
    }

    let tab: Destination
    let detail: Pin?
    let sectionKey: String?
    let returnHome: Bool
    let historyShelf: HomeShelf?
    let phoneSearch: Bool
    let requests: Bool
    let onBoard: Bool
    let downloadedHome: Bool
    let boardBlock: LibraryBlock?
    let boardSelected: String?
    let fileSearchActive: Bool
    let fileSearchBlock: LibraryBlock?
    let fileSearchSelected: String?
    let history: [HistoryEntry]
    let editionsPinID: String?
    let albumTransfers: String?
    let playlistDiscovery: Bool
    let byEarActive: Bool
    let exploreID: String?
    let catalogKey: String?
    let weekly: WeeklyTab?
    let weeklySettings: Bool
    let discoverChoices: Bool
    let taste: Bool
    let recap: Int?
    let builderActive: Bool
    let smart: Bool
    let historyOpen: Bool
    var playlistPath: [PlaylistFolderScope] = []
}

enum LibraryNavSync {
    static func rootTab(for state: LibraryNavState) -> Destination? {
        if state.requests { return nil }
        if state.phoneSearch || state.tab == .all { return .all }
        if let first = state.history.first {
            switch first.destination {
            case .home: return .home
            case .discover: return .discover
            case .all: return .all
            default: return .collection
            }
        }
        if state.tab == .home || state.returnHome { return .home }
        if state.tab == .discover { return .discover }
        if state.tab == .queue { return .queue }
        return .collection
    }

    static func path(for state: LibraryNavState) -> [LibraryNavRoute] {
        if state.requests { return [] }
        var routes: [LibraryNavRoute] = []
        if state.fileSearchActive {
            routes.append(.fileSearch)
            if let block = state.fileSearchBlock {
                routes.append(.fileSearchBlock(block))
                if let selected = state.fileSearchSelected {
                    routes.append(.fileSearchItem(selected))
                }
            }
            return routes
        }
        if state.onBoard || state.downloadedHome {
            if let block = state.boardBlock {
                routes.append(.boardBlock(block, saved: state.downloadedHome))
                if let selected = state.boardSelected {
                    routes.append(.boardItem(selected))
                }
            }
            appendSubpages(for: state, into: &routes)
            return routes
        }

        let isLibraryCategory: (Destination, Bool, String?) -> Bool = { dest, returnHome, sectionKey in
            !returnHome && sectionKey == nil && !state.phoneSearch &&
                (Destination.library.contains(dest) || dest == .downloads || dest == .added)
        }

        if !state.history.isEmpty {
            for (idx, entry) in state.history.enumerated() {
                if idx == 0 && entry.detail == nil && isLibraryCategory(entry.destination, entry.returnHome, entry.sectionKey) {
                    routes.append(.category(entry.destination))
                }
                if entry.fromSmart {
                    routes.append(.smart)
                }
                if entry.hasByEar {
                    routes.append(.byEar)
                } else if entry.detail == nil, let guideID = entry.guideID {
                    routes.append(.explore(guideID))
                }
                if entry.detail == nil && (entry.sectionKey != nil || entry.returnHome) {
                    let key = entry.sectionKey ?? entry.shelf ?? entry.destination.rawValue
                    routes.append(.section(key: key, returnHome: entry.returnHome, historyIndex: idx))
                }
                if let pin = entry.detail {
                    routes.append(.detail(id: pin.id, kind: pin.kind, historyIndex: idx))
                }
            }
        }

        if let pin = state.detail {
            if state.history.isEmpty && isLibraryCategory(state.tab, state.returnHome, state.sectionKey) {
                routes.append(.category(state.tab))
            }
            routes.append(.detail(id: pin.id, kind: pin.kind, historyIndex: state.history.count))
        } else if state.sectionKey != nil || state.returnHome {
            let key = state.sectionKey ?? state.historyShelf?.rawValue ?? state.tab.rawValue
            routes.append(.section(key: key, returnHome: state.returnHome, historyIndex: state.history.count))
        } else if isLibraryCategory(state.tab, state.returnHome, state.sectionKey) {
            routes.append(.category(state.tab))
        }

        // Keep the folder chain below a playlist detail so native interactive
        // Back and the header arrow both return one level at a time.
        if !state.playlistPath.isEmpty, let first = routes.first {
            let inPlaylists = first == .category(.playlists) || state.returnHome ||
                (state.history.first?.destination == .playlists && state.history.first?.returnHome == true)
            if inPlaylists {
                // Match the detail history bound. Older parents remain reachable as the window moves.
                routes.insert(contentsOf: state.playlistPath.suffix(8).map(LibraryNavRoute.playlistFolder), at: 1)
            }
        }
        appendSubpages(for: state, into: &routes)
        return routes
    }

    private static func appendSubpages(for state: LibraryNavState, into routes: inout [LibraryNavRoute]) {
        if let pinID = state.editionsPinID {
            routes.append(.editions(pinID))
        } else if let transfers = state.albumTransfers {
            routes.append(.albumTransfers(transfers))
        } else if state.playlistDiscovery {
            routes.append(.playlistDiscovery)
        } else if state.byEarActive {
            routes.append(.byEar)
        } else if let exploreID = state.exploreID {
            routes.append(.explore(exploreID))
        } else if let catalogKey = state.catalogKey {
            routes.append(.catalog(catalogKey))
        } else if let weekly = state.weekly {
            routes.append(.weekly(weekly))
        } else if state.weeklySettings {
            routes.append(.weeklySettings)
        } else if state.discoverChoices {
            routes.append(.discoverChoices)
        } else if state.taste {
            routes.append(.taste)
        } else if let year = state.recap {
            routes.append(.recap(year))
        } else if state.builderActive {
            routes.append(.builder)
        } else if state.smart {
            routes.append(.smart)
        } else if state.historyOpen {
            routes.append(.history)
        }
    }
}
#endif
