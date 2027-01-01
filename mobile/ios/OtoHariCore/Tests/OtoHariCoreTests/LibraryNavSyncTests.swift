#if os(iOS)
import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class LibraryNavSyncTests: XCTestCase {
    private func makeState(
        tab: Destination = .home,
        detail: Pin? = nil,
        sectionKey: String? = nil,
        returnHome: Bool = false,
        historyShelf: HomeShelf? = nil,
        phoneSearch: Bool = false,
        requests: Bool = false,
        onBoard: Bool = false,
        downloadedHome: Bool = false,
        boardBlock: LibraryBlock? = nil,
        boardSelected: String? = nil,
        fileSearchActive: Bool = false,
        fileSearchBlock: LibraryBlock? = nil,
        fileSearchSelected: String? = nil,
        history: [LibraryNavState.HistoryEntry] = [],
        editionsPinID: String? = nil,
        albumTransfers: String? = nil,
        playlistDiscovery: Bool = false,
        byEarActive: Bool = false,
        exploreID: String? = nil,
        catalogKey: String? = nil,
        weekly: WeeklyTab? = nil,
        weeklySettings: Bool = false,
        discoverChoices: Bool = false,
        taste: Bool = false,
        recap: Int? = nil,
        builderActive: Bool = false,
        smart: Bool = false,
        historyOpen: Bool = false
    ) -> LibraryNavState {
        LibraryNavState(
            tab: tab,
            detail: detail,
            sectionKey: sectionKey,
            returnHome: returnHome,
            historyShelf: historyShelf,
            phoneSearch: phoneSearch,
            requests: requests,
            onBoard: onBoard,
            downloadedHome: downloadedHome,
            boardBlock: boardBlock,
            boardSelected: boardSelected,
            fileSearchActive: fileSearchActive,
            fileSearchBlock: fileSearchBlock,
            fileSearchSelected: fileSearchSelected,
            history: history,
            editionsPinID: editionsPinID,
            albumTransfers: albumTransfers,
            playlistDiscovery: playlistDiscovery,
            byEarActive: byEarActive,
            exploreID: exploreID,
            catalogKey: catalogKey,
            weekly: weekly,
            weeklySettings: weeklySettings,
            discoverChoices: discoverChoices,
            taste: taste,
            recap: recap,
            builderActive: builderActive,
            smart: smart,
            historyOpen: historyOpen
        )
    }

    func testRootTabsProduceEmptyPathsAndExpectedRootTabs() {
        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .home)), [])
        XCTAssertEqual(LibraryNavSync.rootTab(for: makeState(tab: .home)), .home)

        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .collection, onBoard: true)), [])
        XCTAssertEqual(LibraryNavSync.rootTab(for: makeState(tab: .collection, onBoard: true)), .collection)

        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .all, phoneSearch: true)), [])
        XCTAssertEqual(LibraryNavSync.rootTab(for: makeState(tab: .all, phoneSearch: true)), .all)

        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .discover)), [])
        XCTAssertEqual(LibraryNavSync.rootTab(for: makeState(tab: .discover)), .discover)

        XCTAssertEqual(LibraryNavSync.path(for: makeState(requests: true)), [])
        XCTAssertNil(LibraryNavSync.rootTab(for: makeState(requests: true)))
    }

    func testLibraryCategoryAndNestedDetailsTrackHistoryIndices() {
        let album = Pin(.album, "alb1", "First Light")
        let artist = Pin(.artist, "art1", "Band")

        let categoryState = makeState(tab: .albums)
        XCTAssertEqual(LibraryNavSync.rootTab(for: categoryState), .collection)
        XCTAssertEqual(LibraryNavSync.path(for: categoryState), [.category(.albums)])

        let albumState = makeState(
            tab: .albums,
            detail: album,
            history: [
                .init(destination: .albums, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: albumState), .collection)
        XCTAssertEqual(LibraryNavSync.path(for: albumState), [
            .category(.albums),
            .detail(id: album.id, kind: .album, historyIndex: 1)
        ])

        let artistState = makeState(
            tab: .albums,
            detail: artist,
            history: [
                .init(destination: .albums, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil),
                .init(destination: .albums, detail: album, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: artistState), .collection)
        XCTAssertEqual(LibraryNavSync.path(for: artistState), [
            .category(.albums),
            .detail(id: album.id, kind: .album, historyIndex: 1),
            .detail(id: artist.id, kind: .artist, historyIndex: 2)
        ])
    }

    func testSearchCategoryAndDetailStayRootedAtSearchTab() {
        let album = Pin(.album, "alb1", "First Light")
        let filteredSearch = makeState(tab: .albums, phoneSearch: true)
        XCTAssertEqual(LibraryNavSync.rootTab(for: filteredSearch), .all)
        XCTAssertEqual(LibraryNavSync.path(for: filteredSearch), [])

        let searchDetail = makeState(
            tab: .albums,
            detail: album,
            phoneSearch: true,
            history: [
                .init(destination: .albums, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: searchDetail), .all)
        XCTAssertEqual(LibraryNavSync.path(for: searchDetail), [
            .detail(id: album.id, kind: .album, historyIndex: 1)
        ])
    }

    func testHomeShelfAndDetailPreserveSectionAndHomeRoot() {
        let album = Pin(.album, "alb2", "Return Trip")
        let shelfState = makeState(
            tab: .added,
            returnHome: true,
            historyShelf: .recent,
            history: [
                .init(destination: .home, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: shelfState), .home)
        XCTAssertEqual(LibraryNavSync.path(for: shelfState), [
            .section(key: HomeShelf.recent.rawValue, returnHome: true, historyIndex: 1)
        ])

        let detailFromShelf = makeState(
            tab: .added,
            detail: album,
            returnHome: true,
            history: [
                .init(destination: .home, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil),
                .init(destination: .added, detail: nil, sectionKey: nil, returnHome: true,
                      shelf: "rows:Recent", fromSmart: false, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: detailFromShelf), .home)
        XCTAssertEqual(LibraryNavSync.path(for: detailFromShelf), [
            .section(key: "rows:Recent", returnHome: true, historyIndex: 1),
            .detail(id: album.id, kind: .album, historyIndex: 2)
        ])
    }

    func testByEarAndSmartKeepUnderlyingDestinationWhenOpeningDetail() {
        let radio = Pin(.radio, "rad1", "Sound Radio")
        let byEarDetail = makeState(
            tab: .discover,
            detail: radio,
            history: [
                .init(destination: .discover, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: true, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.rootTab(for: byEarDetail), .discover)
        XCTAssertEqual(LibraryNavSync.path(for: byEarDetail), [
            .byEar,
            .detail(id: radio.id, kind: .radio, historyIndex: 1)
        ])

        let smartPin = Pin(.smart, "sm1", "Favorites Mix")
        let smartDetail = makeState(
            tab: .playlists,
            detail: smartPin,
            history: [
                .init(destination: .playlists, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: true, hasByEar: false, guideID: nil)
            ]
        )
        XCTAssertEqual(LibraryNavSync.path(for: smartDetail), [
            .category(.playlists),
            .smart,
            .detail(id: smartPin.id, kind: .smart, historyIndex: 1)
        ])
    }

    func testFolderNavigationPreservesAncestryBelowPlaylistDetails() {
        var state = makeState(tab: .playlists)
        state.playlistPath = [.folder("parent"), .folder("child")]
        let folderRoutes: [LibraryNavRoute] = [
            .category(.playlists), .playlistFolder(.folder("parent")), .playlistFolder(.folder("child"))
        ]
        XCTAssertEqual(LibraryNavSync.path(for: state), folderRoutes)
        let playlist = Pin(.playlist, "p", "Shared list")
        var opened = makeState(tab: .playlists, detail: playlist, history: [
            .init(destination: .playlists, detail: nil, sectionKey: nil, returnHome: false,
                  shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
        ])
        opened.playlistPath = state.playlistPath
        XCTAssertEqual(LibraryNavSync.path(for: opened), folderRoutes + [
            .detail(id: playlist.id, kind: .playlist, historyIndex: 1)
        ])
        state.playlistPath = [.unfiled]
        XCTAssertEqual(LibraryNavSync.path(for: state), [.category(.playlists), .playlistFolder(.unfiled)])
    }

    func testOfflineBoardAndFileSearchPaths() {
        let boardItem = makeState(tab: .collection, onBoard: true, boardBlock: .albums, boardSelected: "album:id:1")
        XCTAssertEqual(LibraryNavSync.path(for: boardItem), [
            .boardBlock(.albums, saved: false),
            .boardItem("album:id:1")
        ])

        let searchDownloads = makeState(
            tab: .collection,
            onBoard: true,
            fileSearchActive: true,
            fileSearchBlock: .tracks,
            fileSearchSelected: "track:1"
        )
        XCTAssertEqual(LibraryNavSync.path(for: searchDownloads), [
            .fileSearch,
            .fileSearchBlock(.tracks),
            .fileSearchItem("track:1")
        ])
    }

    func testSubpagesAndEditionsAppendOnTop() {
        let album = Pin(.album, "alb1", "First Light")
        let editionsState = makeState(
            tab: .albums,
            detail: album,
            history: [
                .init(destination: .albums, detail: nil, sectionKey: nil, returnHome: false,
                      shelf: nil, fromSmart: false, hasByEar: false, guideID: nil)
            ],
            editionsPinID: album.id
        )
        XCTAssertEqual(LibraryNavSync.path(for: editionsState), [
            .category(.albums),
            .detail(id: album.id, kind: .album, historyIndex: 1),
            .editions(album.id)
        ])

        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .discover, weekly: .week)), [.weekly(.week)])
        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .discover, exploreID: "charts")), [.explore("charts")])
        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .all, phoneSearch: true, catalogKey: "miles")), [.catalog("miles")])
        XCTAssertEqual(LibraryNavSync.path(for: makeState(tab: .discover, recap: 2026)), [.recap(2026)])
    }
}
#endif
