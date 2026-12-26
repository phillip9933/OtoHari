import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore
@testable import OtoHariHome
@testable import OtoHariPlayback

private final class ImmediateOfflineTransport: @unchecked Sendable {
    private let lock = NSLock()
    private var requests = [URLRequest]()

    var callCount: Int { lock.withLock { requests.count } }

    func recordAndThrow(_ request: URLRequest) throws -> Reply {
        lock.withLock { requests.append(request) }
        XCTFail("Unexpected network round-trip in offline mode: \(request.url?.absoluteString ?? "<nil>")")
        throw URLError(.notConnectedToInternet)
    }
}

final class OfflineSearchAndQueueTests: XCTestCase {
    private var tempRoot: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        tempRoot = FileManager.default.temporaryDirectory.appendingPathComponent("OfflineSearchAndQueue-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: tempRoot)
        try super.tearDownWithError()
    }

    private func makeOfflineSession(transport: ImmediateOfflineTransport) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari-phone", fetch: { request, _ in
            try transport.recordAndThrow(request)
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "offline-token", device: "Phone")
        session.policy.offlineOnly = true
        return session
    }

    private func makeSampleAudio(name: String) throws -> (url: URL, bytes: Int64) {
        let data = Data("fLaC".utf8) + Data(repeating: 0x2A, count: 1024)
        let url = tempRoot.appendingPathComponent(name)
        try data.write(to: url)
        return (url, Int64(data.count))
    }

    private func makeFixtureInventory(in libraryDir: URL) async throws -> (
        disk: OfflineLibrary,
        downloaded: Track,
        automatic: Track,
        cached: Track,
        library: DownloadedLibrary,
        smartList: DeviceList,
        cachedRuleList: DeviceList,
        mix: LibraryMix,
        layout: HomeLayout
    ) {
        let disk = OfflineLibrary(directory: libraryDir)
        var index = DownloadIndex()
        index.policy.cachePlayback = true

        let artistOneMBID = "11111111-1111-4111-8111-111111111111"
        let albumOneMBID = "22222222-2222-4222-8222-222222222222"
        let artistTwoMBID = "33333333-3333-4333-8333-333333333333"
        let albumTwoMBID = "44444444-4444-4444-8444-444444444444"

        var downloaded = Track(
            id: "track-dl-1",
            title: "Velvet Morning",
            artistName: "Slowdive",
            albumId: "alb-dl-1",
            albumTitle: "Souvlaki"
        )
        downloaded.seed = RadioSeed(["artist_mbid": artistOneMBID, "release_group_mbid": albumOneMBID, "genre": "Shoegaze"])
        downloaded.durationSeconds = 240
        downloaded.trackNumber = 1
        downloaded.discNumber = 1
        downloaded.artistId = "art-dl-1"
        downloaded.dateAdded = 1000
        downloaded.albumArtistId = "art-dl-1"
        downloaded.albumArtistName = "Slowdive"
        downloaded.year = 1993
        downloaded.format = "flac"

        var automatic = Track(
            id: "track-auto-2",
            title: "Alison",
            artistName: "Slowdive",
            albumId: "alb-dl-1",
            albumTitle: "Souvlaki"
        )
        automatic.seed = RadioSeed(["artist_mbid": artistOneMBID, "release_group_mbid": albumOneMBID, "genre": "Shoegaze"])
        automatic.durationSeconds = 230
        automatic.trackNumber = 2
        automatic.discNumber = 1
        automatic.artistId = "art-dl-1"
        automatic.dateAdded = 1100
        automatic.albumArtistId = "art-dl-1"
        automatic.albumArtistName = "Slowdive"
        automatic.year = 1993
        automatic.format = "flac"

        var cached = Track(
            id: "track-cache-3",
            title: "Midnight Echo",
            artistName: "Guest Vocalist",
            albumId: "alb-cache-2",
            albumTitle: "Café Nocturne"
        )
        cached.seed = RadioSeed(["artist_mbid": artistTwoMBID, "release_group_mbid": albumTwoMBID, "genre": "Ambient"])
        cached.durationSeconds = 185
        cached.trackNumber = 1
        cached.discNumber = 1
        cached.artistId = "art-guest-3"
        cached.dateAdded = 1200
        cached.albumArtistId = "art-main-2"
        cached.albumArtistName = "Main Band"
        cached.year = 2021
        cached.format = "m4a"

        let playlist = try XCTUnwrap(DownloadCollection(Pin(.playlist, "pl-1", "Night Drive")))
        index.policy.sources = [playlist]
        index.members[playlist.id] = [downloaded.id, cached.id]
        try await disk.saveIndex(index)

        let dlPart = try makeSampleAudio(name: "dl.flac")
        let savedDL = try await disk.store(downloaded, from: dlPart.url, expected: dlPart.bytes)

        let autoPart = try makeSampleAudio(name: "auto.flac")
        let savedAuto = try await disk.store(automatic, from: autoPart.url, expected: autoPart.bytes, automaticBudget: autoPart.bytes)

        let cacheAudio = try CapturedAudio(bytes: dlPart.bytes)
        try Data(contentsOf: savedDL.file).write(to: cacheAudio.url)
        let afterCache = try await disk.installCache(cacheAudio, track: cached, protected: [])
        XCTAssertNotNil(afterCache)

        var ledger = FeedbackLedger()
        ledger = try ledger.editing(cached.id, .favorite, 1)
        ledger = try ledger.editing(downloaded.id, .rating, 5)
        try await disk.updateFeedback { _ in ledger }

        let smartList = DeviceList(title: "Late Ambient", rules: SmartRules(extras: [.genre: "Ambient"]))
        var playFilter = TrackFilter()
        playFilter.sort = .plays
        let cachedRuleList = DeviceList(title: "Cached Plays", rules: SmartRules(filter: playFilter, limit: 25))
        XCTAssertTrue(cachedRuleList.valid)
        try await disk.rememberMatches(cachedRuleList, songs: [cached, downloaded])

        _ = try await disk.savePlayed(
            [savedDL.track.id: savedDL, savedAuto.track.id: savedAuto],
            times: [savedDL.track.id: 200, savedAuto.track.id: 100]
        )

        let scanned = await disk.scan()
        XCTAssertEqual(scanned.count, 3)
        XCTAssertTrue(scanned.contains(where: { $0.track.id == cached.id && $0.cached }))
        XCTAssertTrue(scanned.contains(where: { $0.track.id == downloaded.id && !$0.cached && !$0.automatic }))
        XCTAssertTrue(scanned.contains(where: { $0.track.id == automatic.id && $0.automatic }))

        var mix = LibraryMix(
            title: "Offline Shoegaze + Cache",
            mode: .artists,
            seeds: [
                MixSeed(id: artistOneMBID, title: "Slowdive", artist: "Slowdive", artistId: artistOneMBID),
                MixSeed(id: artistTwoMBID, title: "Main Band", artist: "Main Band", artistId: artistTwoMBID)
            ]
        )
        mix.lastPlan = [downloaded.id, "missing-remote-track", cached.id]

        let library = DownloadedLibrary(
            scanned.map(\.track),
            index: try await disk.loadIndex(),
            feedback: try await disk.loadFeedback(),
            played: (try await disk.loadPlayed(scanned)) ?? []
        )

        let pins: [Pin] = [
            Pin(.album, "alb-cache-2", "Café Nocturne", "Main Band", radioID: albumTwoMBID),
            Pin(.artist, "art-dl-1", "Slowdive", "", radioID: artistOneMBID),
            Pin(.playlist, "pl-1", "Night Drive"),
            Pin(.genre, "Ambient", "Ambient"),
            smartList.pin,
            mix.pin,
            Pin(.radio, "genre:Ambient", "Ambient", "Library radio"),
            Pin.catalog(.catalogAlbum, key: "55555555-5555-4555-8555-555555555555", title: "Remote Only", detail: "Nobody")!
        ]
        let layout = HomeLayout(pins: pins, recent: true, shelves: [.played, .listens, .favorites, .rated, .shuffle, .savedMixes, .smart], mixes: [mix], smart: [smartList, cachedRuleList])
        return (disk, downloaded, automatic, cached, library, smartList, cachedRuleList, mix, layout)
    }

    func testOfflineSearchIndexesDownloadedAndPlaybackCachedTracksWithZeroNetworkCalls() async throws {
        let transport = ImmediateOfflineTransport()
        let session = try makeOfflineSession(transport: transport)
        let fixture = try await makeFixtureInventory(in: tempRoot.appendingPathComponent("library"))

        // 1. DownloadSearch matches both downloaded and playback-cached tracks across all blocks.
        let cachedMatches = [fixture.cachedRuleList.id: await fixture.disk.matches(fixture.cachedRuleList)]
        let index = try await DownloadSearch(fixture.library, lists: fixture.layout.smart, matches: cachedMatches)
        let trackHits = try await index.results("echo cafe 2021", scope: .tracks)
        XCTAssertEqual(trackHits[.tracks]?.songs.map(\.id), [fixture.cached.id])

        let albumHits = try await index.results("nocturne", scope: .albums)
        XCTAssertEqual(albumHits[.albums]?.picks.first?.tracks.map(\.id), [fixture.cached.id])

        let genreHits = try await index.results("ambient", scope: .genres)
        XCTAssertEqual(genreHits[.genres]?.picks.first?.tracks.map(\.id), [fixture.cached.id])

        let playlistHits = try await index.results("night", scope: .playlists)
        XCTAssertEqual(playlistHits[.playlists]?.picks.first?.tracks.map(\.id), [fixture.downloaded.id, fixture.cached.id])

        // 2. QuickMusic.search works offline for EVERY QuickMusic.searchBlocks (not just .tracks).
        let tracksRows = try await QuickMusic.search("echo").load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(tracksRows.compactMap { $0.selection?.song.id }, [fixture.cached.id])
        XCTAssertTrue(tracksRows.allSatisfy { $0.selection?.downloaded == true })

        let albumRows = try await QuickMusic.search("cafe", in: .albums).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(albumRows.map(\.title), ["Café Nocturne"])
        let albumSongs = try await XCTUnwrap(albumRows.first?.folder).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(albumSongs.compactMap { $0.selection?.song.id }, [fixture.cached.id])

        let artistRows = try await QuickMusic.search("Guest Vocalist", in: .artists).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(artistRows.map(\.title), ["Guest Vocalist"])
        let contributorSongs = try await XCTUnwrap(artistRows.first?.folder).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(contributorSongs.compactMap { $0.selection?.song.id }, [fixture.cached.id])

        let genreRows = try await QuickMusic.search("shoegaze", in: .genres).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(genreRows.map(\.title), ["Shoegaze"])

        let playlistRows = try await QuickMusic.search("drive", in: .playlists).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(playlistRows.map(\.title), ["Night Drive"])

        let favRows = try await QuickMusic.search("echo", in: .favorites).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(favRows.compactMap { $0.selection?.song.id }, [fixture.cached.id])

        // 3. QuickMusic.searchAll and QuickMusic.repeatSearch work offline with zero network calls.
        let searchAllRows = try await XCTUnwrap(QuickMusic.searchAll("cafe")).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertTrue(searchAllRows.contains { $0.title == "Café Nocturne" && $0.folder != nil })
        XCTAssertTrue(searchAllRows.contains { $0.selection?.song.id == fixture.cached.id && $0.selection?.downloaded == true })

        let hint = try XCTUnwrap(SearchHint("Guest Vocalist", .artists, scope: .all))
        let repeated = try await XCTUnwrap(QuickMusic.repeatSearch(hint)).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(repeated.map(\.title), ["Guest Vocalist"])

        // 4. QuickMusic.offlineCatalogSearch matches both downloaded and cached tracks across buckets and strips "id:" pins.
        let topCatalog = try await QuickMusic.offlineCatalogSearch("cafe", downloads: fixture.library, layout: fixture.layout)
        XCTAssertEqual(topCatalog.local.map(\.id), [fixture.cached.id])
        XCTAssertEqual(topCatalog.collections.first?.kind, .album)
        XCTAssertEqual(topCatalog.collections.first?.key, "alb-cache-2")

        let artistBucket = try await QuickMusic.offlineCatalogSearch("Guest", page: CatalogPage(.artists), downloads: fixture.library, layout: fixture.layout)
        XCTAssertTrue(artistBucket.local.isEmpty)
        XCTAssertEqual(artistBucket.collections.map(\.key), ["art-guest-3"])

        let songLinkOffline = try await QuickMusic.offlineCatalogSearch("https://open.spotify.com/track/123", downloads: fixture.library)
        XCTAssertNotNil(songLinkOffline.notice)

        XCTAssertEqual(transport.callCount, 0)
    }

    func testOfflineAdHocQueueBuildingAndSavedQueuesUseZeroNetworkCalls() async throws {
        let transport = ImmediateOfflineTransport()
        let session = try makeOfflineSession(transport: transport)
        let fixture = try await makeFixtureInventory(in: tempRoot.appendingPathComponent("queue-lib"))

        // 1. Pinned offline items (album, artist, playlist, genre, localSmart, customMix, radio) resolve locally; catalog pins excluded.
        let pinRows = try await QuickMusic.pins.load(session, layout: fixture.layout, downloads: fixture.library, includeSamples: true)
        XCTAssertFalse(pinRows.contains { $0.title == "Remote Only" })
        XCTAssertTrue(pinRows.contains { $0.title == "Café Nocturne" })
        XCTAssertTrue(pinRows.contains { $0.title == "Night Drive" })

        for row in pinRows {
            let folder = try XCTUnwrap(row.folder)
            let tracks = try await folder.load(session, layout: fixture.layout, downloads: fixture.library)
            XCTAssertFalse(tracks.isEmpty)
            XCTAssertTrue(tracks.allSatisfy { $0.selection?.downloaded == true })
        }

        // 2. QuickMusic.fromPin / BrowseSource resolves album, artist, playlist, customMix, localSmart, radio locally.
        let cachedAlbumPin = Pin(.album, "alb-cache-2", "Café Nocturne")
        let cachedAlbumRows = try await QuickMusic.fromPin(cachedAlbumPin).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(cachedAlbumRows.compactMap { $0.selection?.song.id }, [fixture.cached.id])
        XCTAssertTrue(cachedAlbumRows.allSatisfy { $0.selection?.downloaded == true })

        let playlistPin = Pin(.playlist, "pl-1", "Night Drive")
        let playlistRows = try await QuickMusic.fromPin(playlistPin).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(playlistRows.compactMap { $0.selection?.song.id }, [fixture.downloaded.id, fixture.cached.id])

        // 3. Ad-hoc queue building: Play, Play Next, Up Next, Add to Queue, reorder, save & restore local queue.
        let initialQueue = [fixture.downloaded, fixture.automatic]
        let selection = try XCTUnwrap(QuickSelection.fromDownloads(initialQueue + [fixture.cached], at: 0) { id in
            [fixture.downloaded, fixture.automatic, fixture.cached].first { $0.id == id }
        })
        XCTAssertEqual(selection.tracks.count, 3)
        XCTAssertTrue(selection.downloaded)
        do {
            _ = try await selection.shuffledStart(session)
            XCTFail("shuffledStart must reject downloaded/offline selections without network calls")
        } catch {}

        let queueID = UUID()
        var order = UpcomingOrder(count: initialQueue.count)
        var queue = initialQueue
        let nextPos = try XCTUnwrap(order.pickPosition(origin: queueID, queueID: queueID, size: queue.count, current: 0, streamingRadio: false, placement: .next))
        order.insert(at: nextPos, count: 1, playNext: true)
        queue.insert(fixture.cached, at: nextPos)
        XCTAssertEqual(queue.map(\.id), [fixture.downloaded.id, fixture.cached.id, fixture.automatic.id])

        let upNextPos = try XCTUnwrap(order.pickPosition(origin: queueID, queueID: queueID, size: queue.count, current: 0, streamingRadio: false, placement: .upNext))
        order.insert(at: upNextPos, count: 1, playNext: true)
        queue.insert(fixture.downloaded, at: upNextPos)
        XCTAssertEqual(queue.map(\.id), [fixture.downloaded.id, fixture.cached.id, fixture.downloaded.id, fixture.automatic.id])

        let endPos = try XCTUnwrap(order.pickPosition(origin: queueID, queueID: queueID, size: queue.count, current: 0, streamingRadio: false, placement: .end))
        order.insert(at: endPos, count: 1, playNext: false)
        queue.insert(fixture.cached, at: endPos)
        XCTAssertEqual(queue.count, 5)

        let token = UUID()
        let edit = try XCTUnwrap(UpcomingEdit(4, current: 0, occurrence: token, queue: queue, order: order))
        let moved = try XCTUnwrap(edit.change(to: 1, prioritize: true))
        XCTAssertEqual(moved.queue[1].id, fixture.cached.id)

        let owner = "pins.v1." + String(repeating: "a", count: 64)
        let savedQueues = try XCTUnwrap(SavedQueues(owner: owner, root: tempRoot))
        let snapshot = QueueSnapshot(
            tracks: moved.queue + [Track(id: "missing-track", title: "Remote", artistName: "Nobody", albumId: "x", albumTitle: "Y")],
            index: 1,
            offsetMs: 12000,
            repeatMode: 0,
            next: nil,
            order: nil
        )
        let savedItem = try await savedQueues.save("Offline Mix Queue", queue: snapshot)
        let listed = try await savedQueues.list(currentID: savedItem.id)
        XCTAssertEqual(listed.map(\.name), ["Offline Mix Queue"])
        let loaded = try await savedQueues.load(savedItem.id)
        let localIDs: Set<String> = [fixture.downloaded.id, fixture.automatic.id, fixture.cached.id]
        let filteredQueue = try XCTUnwrap(loaded.downloaded(localIDs, restoringSavedQueue: true))
        XCTAssertEqual(filteredQueue.tracks.count, moved.queue.count)
        XCTAssertFalse(filteredQueue.tracks.contains { $0.id == "missing-track" })

        XCTAssertEqual(transport.callCount, 0)
    }

    func testOfflineSmartMixesAndLocalShuffleFilterStrictlyToPlayableLocalFilesWithoutServerStalls() async throws {
        let transport = ImmediateOfflineTransport()
        let session = try makeOfflineSession(transport: transport)
        let fixture = try await makeFixtureInventory(in: tempRoot.appendingPathComponent("mix-lib"))

        // 1. LibraryMix.downloaded and DownloadedMixIndex include downloaded + cached tracks and exclude missing IDs.
        let planned = fixture.mix.downloaded { id in
            [fixture.downloaded, fixture.automatic, fixture.cached].first { $0.id == id }
        }
        XCTAssertEqual(planned.map(\.id), [fixture.downloaded.id, fixture.cached.id])

        let mixIndex = DownloadedMixIndex(fixture.library.saved, shuffleSeed: 42)
        var unseededMix = fixture.mix
        unseededMix.lastPlan = nil
        let indexedIDs = mixIndex.matches(unseededMix)
        XCTAssertEqual(Set(indexedIDs), [fixture.downloaded.id, fixture.automatic.id, fixture.cached.id])

        // 2. DeviceList & FilteredSection filter strictly to local files (downloaded + cached).
        let ambientSongs = fixture.library.deviceSongs(fixture.smartList)
        XCTAssertEqual(ambientSongs.map(\.id), [fixture.cached.id])

        let cachedOrder = await fixture.disk.matches(fixture.cachedRuleList)
        let serverRuleSongs = fixture.library.deviceSongs(fixture.cachedRuleList, cached: cachedOrder)
        XCTAssertEqual(serverRuleSongs.map(\.id), [fixture.cached.id, fixture.downloaded.id])

        var filteredSection = FilteredSection()
        filteredSection.name = "Ambient Local"
        filteredSection.kind = .songs
        filteredSection.rules = SmartRules(extras: [.genre: "Ambient"])
        let filteredDownloads = try XCTUnwrap(fixture.library.filtered(filteredSection))
        XCTAssertEqual(filteredDownloads.songs().map(\.id), [fixture.cached.id])

        // 3. Offline QuickMusic shelves (shuffle, savedMixes, smart, favorites, rated, lists, discover) operate locally.
        let shuffleRows = try await QuickMusic.forCarTab(.library).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertFalse(shuffleRows.isEmpty)

        let listsMenu = try await QuickMusic.lists.load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertFalse(listsMenu.contains { $0.title == HomeShelf.mixes.title })
        for folderRow in listsMenu {
            let folder = try XCTUnwrap(folderRow.folder)
            let entries = try await folder.load(session, layout: fixture.layout, downloads: fixture.library)
            XCTAssertFalse(entries.isEmpty)
        }

        let discoverMenu = try await QuickMusic.forCarTab(.discover).load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertFalse(discoverMenu.isEmpty)
        for shelfRow in discoverMenu {
            let shelf = try XCTUnwrap(shelfRow.folder)
            let entries = try await shelf.load(session, layout: fixture.layout, downloads: fixture.library)
            XCTAssertTrue(entries.allSatisfy { $0.selection?.downloaded == true || $0.folder != nil })
        }

        // 4. Server radio/similarity/discover/catalog QuickMusic routes never stall or touch the network when offline.
        let selection = QuickSelection(tracks: [fixture.downloaded], index: 0, next: nil, station: nil, downloaded: false)
        let exploreMenu = QuickMusic.songOptions(selection)
        let offlineOptions = try await exploreMenu.load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertEqual(offlineOptions.map(\.title), ["Play from here"])

        // Verify collectionOptions offline omits radio/discover.
        let artistOptionsPin = Pin(.artist, "art-dl-1", "Slowdive", "", radioID: "11111111-1111-4111-8111-111111111111")
        let artistCollectionMenu = QuickMusic.collectionOptions(artistOptionsPin)
        let collectionOptions = try await artistCollectionMenu.load(session, layout: fixture.layout, downloads: fixture.library)
        XCTAssertFalse(collectionOptions.contains { $0.title.localizedCaseInsensitiveContains("radio") })

        // Verify catalog route returns empty immediately without hitting network.
        let catalogRoute = try XCTUnwrap(QuickMusic.catalog("Slowdive"))
        let catalogOffline = try await catalogRoute.load(session, layout: fixture.layout, downloads: fixture.library, includeSamples: true)
        XCTAssertTrue(catalogOffline.isEmpty)

        // Verify byEar / soundMix / board routes return empty immediately without hitting network.
        let byEarHome = HomeLayout(recent: false, shelves: [.byEar])
        let byEarShortcut = try XCTUnwrap(QuickMusic.shortcuts(byEarHome).first?.folder)
        let byEarOffline = try await byEarShortcut.load(session, layout: byEarHome, downloads: fixture.library, playing: fixture.downloaded, includeSamples: true)
        XCTAssertTrue(byEarOffline.isEmpty)

        // Verify OfflineLibrary download & upcomingAudio refuse network immediately when offlineOnly.
        do {
            _ = try await fixture.disk.download(session: session, track: fixture.downloaded) { _ in }
            XCTFail("Expected immediate offline error")
        } catch let error as URLError {
            XCTAssertEqual(error.code, .notConnectedToInternet)
        }
        do {
            var ahead = ReadAhead()
            ahead.count = 1
            let profile = AheadProfile(cellular: false, quality: StreamQuality(), settings: ahead)
            _ = try await fixture.disk.upcomingAudio(session: session, track: fixture.downloaded, profile: profile, room: 1_048_576, opusSupported: true)
            XCTFail("Expected immediate offline error")
        } catch let error as URLError {
            XCTAssertEqual(error.code, .notConnectedToInternet)
        }

        XCTAssertEqual(transport.callCount, 0)
    }

    #if canImport(Combine) && canImport(CryptoKit) && canImport(Network)
    @MainActor
    func testSavedMusicOfflineSearchMixesAndSmartListsWithZeroNetworkCalls() async throws {
        let transport = ImmediateOfflineTransport()
        let session = try makeOfflineSession(transport: transport)
        let storageDir = tempRoot.appendingPathComponent("saved-music-store")
        let fixture = try await makeFixtureInventory(in: storageDir)

        let prefs = PlaybackPreferences()
        let store = try XCTUnwrap(SavedMusic(
            session: session,
            network: prefs,
            directory: storageDir,
            inUse: { [] },
            queued: { [] }
        ))
        await store.awaitInitialScan()

        XCTAssertTrue(store.ready)
        XCTAssertTrue(store.offlineOnly)
        XCTAssertFalse(store.online)
        XCTAssertEqual(store.songs.count, 3)

        let mixTracks = store.downloaded(fixture.mix)
        XCTAssertEqual(mixTracks.map(\.id), [fixture.downloaded.id, fixture.cached.id])

        let smartTracks = await store.smartSongs(fixture.smartList)
        XCTAssertEqual(smartTracks.map(\.id), [fixture.cached.id])

        let searchResults = try await store.search("echo", lists: [fixture.smartList])
        XCTAssertEqual(searchResults[.tracks]?.songs.map(\.id), [fixture.cached.id])

        let selected = store.selection([fixture.downloaded, fixture.cached], at: 1)
        XCTAssertEqual(selected?.song.id, fixture.cached.id)
        XCTAssertEqual(selected?.downloaded, true)

        store.refreshPlayed()
        store.refreshDetails()
        store.refreshMarks()
        XCTAssertEqual(store.message, "Turn off offline mode to refresh.")
        XCTAssertEqual(transport.callCount, 0)
    }
    #endif
}
