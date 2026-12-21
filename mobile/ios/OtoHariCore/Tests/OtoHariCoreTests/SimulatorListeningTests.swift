#if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator) && (os(iOS) || os(tvOS))
import Foundation
#if os(iOS)
import CryptoKit
#endif
import XCTest
@testable import OtoHariCore
import OtoHariHome
@testable import OtoHariPlayback

/// Requires the disposable simulator and HTTPS server from simulator-listening.py.
final class SimulatorListeningTests: XCTestCase {
    private let root = "https://127.0.0.1:37230/dn"
    private struct Evidence: Decodable {
        let events: [String]
        let streams: [String]
        let refused: Int
        let tailWaiting: Bool
        let cityWrites: Int
    }

    @MainActor private func checkQueueSearch(_ player: LibraryPlayer, label: QueueName, song: Track,
                                             session: DroppedNeedle.LibrarySession) async throws {
        let next = QueueContinuation(cursor: "finder-page", favorites: false, recent: false, source: nil,
                                     extent: QueueExtent(consumed: 2, total: 3))
        let state = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 2400, repeatMode: 0, next: next)
        let before = try await evidence()
        let previous = try XCTUnwrap(player.manualQueueID)
        player.load(label, state: state, session: session)
        let original = player.occurrence
        XCTAssertFalse(player.enqueueQuick(origin: previous, song: song, placement: .next))
        XCTAssertEqual(player.queue.count, 2)
        XCTAssertTrue(player.upcomingPositions.isEmpty)
        XCTAssertTrue(player.canPageForward)
        XCTAssertEqual(player.queueCount.position(index: player.index, language: .en), "2 of 3 · 2 loaded")
        let early = try await searchQueue(player.queue, query: "#3")
        XCTAssertTrue(early.isEmpty)
        player.loadMoreSongs(origin: player.queueID)
        for _ in 0..<100 where player.queueRefill != .retry {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertEqual(player.queueRefill, .retry)
        XCTAssertEqual(player.queueCount.label, "3")
        XCTAssertFalse(player.playing)
        player.retryRefill()
        for _ in 0..<100 where player.queue.count != 3 {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        let hits = try await searchQueue(player.queue, query: "#3")
        XCTAssertEqual(hits.map(\.position), [2])
        XCTAssertEqual(player.queue.last?.id, "1")
        XCTAssertEqual(player.occurrence, original)
        XCTAssertFalse(player.hasMoreSongs)
        XCTAssertEqual(player.queueCount.position(index: player.index, language: .en), "2 of 3")
        let queue = try XCTUnwrap(player.manualQueueID)
        XCTAssertTrue(player.enqueueQuick(origin: queue, song: song, placement: .upNext))
        XCTAssertEqual(player.queue.map(\.id), [song.id, song.id, song.id, "1"])
        XCTAssertEqual(player.queueCount.label, "4")
        XCTAssertEqual(player.occurrence, original)
        XCTAssertFalse(player.playing)
        XCTAssertEqual(player.index, 1)
        XCTAssertEqual(player.position, 2.4, accuracy: 0.01)
        let after = try await evidence()
        XCTAssertEqual(after.streams, before.streams)
        XCTAssertEqual(after.events, before.events)
        player.restorePrevious()
    }

    private func setFirstSong(available: Bool) async throws {
        let url = try XCTUnwrap(URL(string: root + "/fixture/first-song"))
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data((available ? "ready" : "missing").utf8)
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
    }

    private func evidence() async throws -> Evidence {
        let url = try XCTUnwrap(URL(string: root + "/fixture/evidence"))
        let (data, _) = try await URLSession.shared.data(from: url)
        return try JSONDecoder().decode(Evidence.self, from: data)
    }

    @MainActor private func waitForPlayback(_ player: LibraryPlayer, id: String, past seconds: Double) async throws {
        let deadline = ProcessInfo.processInfo.systemUptime + 35
        while !player.failed && ProcessInfo.processInfo.systemUptime < deadline {
            if player.current?.id == id && player.playing && player.position > seconds { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTFail("Expected song \(id) past \(seconds)s, got \(player.current?.id ?? "none") at \(player.position)s, failed \(player.failed), \(player.fixtureTransport)")
        throw DNError.invalidResponse
    }

    #if os(iOS)
    @MainActor private func checkEarlierQueue(_ player: LibraryPlayer, store: SavedQueues, folder: URL,
                                              session: DroppedNeedle.LibrarySession) async throws {
        let listener = try await session.homeScope()
        let fields = try JSONDecoder().decode([String].self, from: listener)
        let user = try XCTUnwrap(fields.last)
        let scope = SHA256.hash(data: Data((root + "\n" + user).utf8)).map { String(format: "%02x", $0) }.joined()
        let archive = folder.appendingPathComponent("DNPlayback").appendingPathComponent(scope)
        try FileManager.default.createDirectory(at: archive, withIntermediateDirectories: true)
        let file = archive.appendingPathComponent("queue.json")
        let cursor = archive.appendingPathComponent("cursor.json")
        let revision = UUID().uuidString
        func position(_ index: Int, _ seconds: Double) -> [String: Any] {
            ["revision": revision, "index": index, "position": seconds, "repeatMode": "all"]
        }
        let tracks: [[String: Any]] = ["1", "2", "1"].map {
            ["id": $0, "title": "Earlier " + $0, "artist": "Band", "duration": 8,
             "streamUrl": "/api/v3/stream/local/" + $0]
        }
        let original = try JSONSerialization.data(withJSONObject: ["tracks": tracks, "cursor": position(0, 0)] as [String: Any])
        let checkpoint = try JSONSerialization.data(withJSONObject: position(2, 3.5))
        try original.write(to: file)
        try checkpoint.write(to: cursor)
        let available = try await store.earlierQueues(session)
        let reviewed = try XCTUnwrap(available.first)
        try await player.resumeEarlierQueue(reviewed, from: store, session: session)
        XCTAssertEqual(player.queue.map(\.id), ["1", "2", "1"])
        XCTAssertEqual(player.index, 2)
        XCTAssertEqual(player.position, 3.5, accuracy: 0.01)
        XCTAssertEqual(player.repeatMode, 2)
        XCTAssertFalse(player.playing)
        XCTAssertNil(player.queueName)
        let saved = try await store.list()
        XCTAssertTrue(saved.isEmpty)
        XCTAssertEqual(try Data(contentsOf: file), original)
        XCTAssertEqual(try Data(contentsOf: cursor), checkpoint)
        player.restorePrevious()
    }
    #endif

    @MainActor private func checkAccountTheme(_ session: DroppedNeedle.LibrarySession) async throws {
        let key = "fixture.theme." + UUID().uuidString
        defer {
            for suffix in [".theme", ".accountTheme", ".followTheme"] {
                UserDefaults.standard.removeObject(forKey: key + suffix)
            }
        }
        let prefs = PlaybackPreferences()
        prefs.connect(key)
        prefs.setTheme(.preset(.ocean))
        prefs.followTheme(true)
        let selected = try await session.followedTheme(dark: true)
        XCTAssertEqual(selected, .preset(.midnight))
        prefs.applyAccountTheme(selected)
        let restored = PlaybackPreferences()
        restored.connect(key)
        XCTAssertTrue(restored.followsTheme)
        XCTAssertEqual(restored.theme, .preset(.midnight))
        restored.applyAccountTheme(nil)
        XCTAssertEqual(restored.theme, .preset(.ocean))
        restored.selectTheme(.preset(.light))
        restored.applyAccountTheme(selected)
        XCTAssertFalse(restored.followsTheme)
        XCTAssertEqual(restored.theme, .preset(.light))
    }

    private func checkConcertCityRetry(_ session: DroppedNeedle.LibrarySession) async throws {
        let initial = try await session.concertCities()
        var draft = try XCTUnwrap(initial)
        XCTAssertEqual(draft.items.count, 49)
        let results = try await session.searchCities(" Osaka ")
        let match = try XCTUnwrap(results.first)
        XCTAssertEqual(match.label, "Osaka, Japan")
        draft.add(match.city)
        draft.resize(match.city, km: 80)
        XCTAssertTrue(draft.full)
        do {
            try await session.saveConcertCities(draft)
            XCTFail("Missing save confirmation")
        } catch DNError.invalidResponse {}
        try await session.saveConcertCities(draft)
        let saved = try await session.concertCities()
        XCTAssertEqual(saved?.items, draft.items)
        let writes = try await evidence()
        XCTAssertEqual(writes.cityWrites, 1)
    }

    @MainActor func testPairedDailyMixPlaybackAndRecovery() async throws {
        #if os(tvOS)
        let clientID = "otohari-tv"
        #else
        let clientID = "otohari"
        #endif
        let client = try DroppedNeedle(address: root, clientID: clientID)
        var codes = [String]()
        let session = try await client.link(name: "Simulator") { codes.append($0.code) }
        XCTAssertEqual(codes, ["ABC-234"])
        let scan = root + "/connect/device#code=DEF-567"
        let review = try await session.reviewDevice(scan)
        #if os(iOS)
        let pending = try XCTUnwrap(review)
        XCTAssertEqual(pending.name, "Lounge")
        XCTAssertEqual(pending.code, "DEF-567")
        try await session.decideDevice(pending, approve: false)
        #else
        // A restricted registration gets the same result even for a code that never existed.
        XCTAssertNil(review)
        let unknown = try await session.reviewDevice(root + "/connect/device#code=XYZ-987")
        XCTAssertNil(unknown)
        #endif
        try await checkAccountTheme(session)
        let preferences = try await session.listeningPreferences()
        XCTAssertNil(preferences?.source)
        XCTAssertEqual(preferences?.flags[.lastFM], false)
        XCTAssertEqual(preferences?.flags[.listenBrainz], true)
        let refresh = try await session.refreshPersonalMix()
        XCTAssertEqual(refresh, .started)
        let flames = try await session.albumFlameSetting()
        XCTAssertEqual(flames, .standouts)
        let home = HomeModel()
        _ = try await home.connect(session)
        let owner = try XCTUnwrap(home.storageKey)
        let rows = try await session.discover()
        let mix = try XCTUnwrap(rows.first { $0.pin.kind == .mix })
        XCTAssertEqual(mix.pin.title, "Morning")
        let entries = try XCTUnwrap(mix.mix?.entries)
        XCTAssertEqual(entries.map { $0.queueIndex }, [0, nil, 1])
        XCTAssertEqual(entries[1].reason, "Near Sunset")
        let firstSample = try XCTUnwrap(entries.first?.sample)
        let recommendation = try XCTUnwrap(entries.first { $0.queueIndex == nil }?.request)
        XCTAssertEqual(recommendation.title, "Distant signal")
        let receipt = try await session.requestRecording(recommendation)
        XCTAssertEqual(receipt, "Awaiting approval")
        let afterRequest = try await evidence()
        XCTAssertTrue(afterRequest.streams.isEmpty && afterRequest.events.isEmpty)
        XCTAssertFalse(home.layout.contains(mix.pin))
        home.toggle(mix.pin.remembering(mix.tracks))
        let reopened = HomeModel()
        _ = try await reopened.connect(session)
        let pin = try XCTUnwrap(reopened.layout.pins.first { $0.id == mix.pin.id })
        defer { reopened.toggle(pin) }
        let tracks = try await session.open(pin).items
        XCTAssertEqual(tracks.map(\.id), ["1", "2"])

        let player = LibraryPlayer()
        player.connectQueue(owner: owner, session: session, names: nil)
        await player.awaitQueueRestore()
        let settings = UserDefaults.standard
        let previousSpeed = settings.object(forKey: "playback.speed")
        defer {
            player.stop()
            settings.set(previousSpeed, forKey: "playback.speed")
        }
        player.setSpeed(1)
        let meter = player.observeVisuals()
        defer { player.stopVisuals(meter) }
        // Refuse every speculative read until the app actually reports failure.
        try await setFirstSong(available: false)
        player.play(tracks, at: 0, session: session)
        for _ in 0..<200 {
            if player.failed { break }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        let refusal = try await evidence()
        try await setFirstSong(available: true)
        XCTAssertGreaterThan(refusal.refused, 0)
        XCTAssertTrue(refusal.events.isEmpty)
        XCTAssertEqual(player.historyRevision, 0)
        XCTAssertTrue(player.failed)
        XCTAssertFalse(player.playing)
        XCTAssertEqual(player.current?.id, "1")
        player.toggle()
        try await waitForPlayback(player, id: "1", past: 0.25)
        let firstPlay = player.occurrence
        let delivery = try XCTUnwrap(player.streamInfo?.delivery)
        XCTAssertEqual(delivery.requested, "Original")
        XCTAssertEqual(delivery.response, "Original file")
        player.setSpeed(1.25)
        try await waitForPlayback(player, id: "1", past: player.position + 1)
        XCTAssertEqual(player.lyricSpeed, 1.25, accuracy: 0.01)
        XCTAssertEqual(player.occurrence, firstPlay)
        try await waitForPlayback(player, id: "2", past: 0.5)
        let secondPlay = player.occurrence
        let song = try XCTUnwrap(player.current)
        let report = try await session.trackReport(song)
        XCTAssertEqual(report?.album, "Signals")
        XCTAssertEqual(report?.albumArtist, "Various artists")
        XCTAssertEqual(report?.number, 2)
        XCTAssertEqual(report?.audio, "WAV · 16-bit · 44100 Hz · Mono")
        XCTAssertEqual(report?.bytes, 32 * 44100 * 2 + 44)
        XCTAssertEqual(player.occurrence, secondPlay)
        func browse(_ route: QuickMusic?) async throws -> [QuickRow] {
            try await XCTUnwrap(route).load(session, layout: reopened.layout, includeSamples: true)
        }
        let context = try await browse(QuickMusic.fromSong(song).folder)
        let actions = try await browse(context.first { $0.title == "Genre" }?.explore)
        let sections = try await browse(actions.first { $0.title == "Discover genre" }?.folder)
        let choices = try await browse(sections.first { $0.title == "Popular albums" }?.folder)
        XCTAssertEqual(choices.first?.sample?.title, "Guest record")
        XCTAssertNil(choices.first?.selection)
        try await waitForPlayback(player, id: "2", past: player.position + 0.25)
        XCTAssertEqual(player.occurrence, secondPlay)
        XCTAssertEqual(player.queue.map(\.id), ["1", "2"])
        XCTAssertEqual(player.lyricSpeed, 1.25, accuracy: 0.01)
        player.pause()
        player.setSpeed(1)
        XCTAssertFalse(player.playing)
        XCTAssertTrue(player.canSeek)
        let sheet = try await session.lyrics(song).lyricSheet()
        XCTAssertEqual(sheet.count, 4)
        let timeline = LyricTimeline(sheet)
        let chorus = try XCTUnwrap(timeline.browseIndex(at: 9))
        XCTAssertEqual(chorus, 2)
        XCTAssertNil(sheet.last?.seekTarget(duration: 32))
        let target = try XCTUnwrap(sheet[chorus].seekTarget(duration: player.duration))
        // The UI publishes the desired time immediately. Check the actual
        // paused media clock after a forward scrub and a rapid reversal.
        for destination in [28.0, target] {
            player.seek(to: 4, for: secondPlay)
            player.seek(to: destination, for: secondPlay)
            for _ in 0..<200 where player.fixtureSettledPosition == nil && !player.failed {
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            let landed = try XCTUnwrap(player.fixtureSettledPosition, player.fixtureTransport)
            XCTAssertEqual(landed, destination, accuracy: 0.1)
            XCTAssertEqual(player.position, landed, accuracy: 0.1)
            XCTAssertFalse(player.playing)
            XCTAssertEqual(player.lyricPosition, destination, accuracy: 0.1)
            player.resume()
            try await waitForPlayback(player, id: "2", past: destination + 0.5)
            XCTAssertEqual(player.lyricSpeed, 1, accuracy: 0.01)
            // Track 2 has a distinct level from 23 seconds onward. Require
            // several fresh readings, not a single buffer from before the seek.
            let expected = destination >= 23 ? 0.003...0.008 : 0.0003...0.0015
            var matched = 0
            for _ in 0..<20 {
                let level = player.visualSample(bands: false)?.first ?? 0
                matched = expected.contains(level) ? matched + 1 : 0
                if matched >= 3 { break }
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            XCTAssertEqual(matched, 3, "Decoded audio did not match the seek to \(destination)s")
            player.pause()
            XCTAssertEqual(player.occurrence, secondPlay)
        }
        let saved = try XCTUnwrap(player.snapshot())
        XCTAssertEqual(saved.index, 1)
        XCTAssertGreaterThanOrEqual(saved.offsetMs, 9500)
        player.stop()

        let restored = LibraryPlayer()
        defer { restored.stop(forget: true) }
        restored.connectQueue(owner: owner, session: session, names: nil)
        await restored.awaitQueueRestore()
        XCTAssertEqual(restored.queue.map(\.id), ["1", "2"])
        XCTAssertEqual(restored.current?.id, "2")
        XCTAssertEqual(restored.position, Double(saved.offsetMs) / 1000, accuracy: 0.3)
        XCTAssertFalse(restored.playing)
        // The weekly Home card can have a valid lookup but no playable clips.
        let beforePreview = try await evidence()
        let homeCards = try await session.homePicks([.week])
        let shelf = try XCTUnwrap(homeCards.previews[.week])
        XCTAssertEqual(shelf.summary(.en), "1/2 answered · From your library")
        let card = try XCTUnwrap(shelf.cards.first)
        XCTAssertEqual(card.recommendationDetail, "Near The Harbour")
        let arrival = try XCTUnwrap(shelf.cards.last)
        XCTAssertNil(arrival.sampleItem)
        let arrivalSongs = try await session.weeklyTracks(XCTUnwrap(arrival.weekly))
        XCTAssertEqual(arrivalSongs.map(\.title), ["Northbound"])
        XCTAssertEqual(Array(shelf.cards.reversed()).returnIndex(arrival.returnKey(1), capacity: 2), 0)
        let sample = try XCTUnwrap(card.sampleItem)
        XCTAssertEqual(sample.title, "Outside")
        restored.preview.open(sample, session: session, player: restored, weekly: card.weekly)
        for _ in 0..<100 where restored.preview.loading {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertFalse(restored.preview.loading)
        XCTAssertFalse(restored.preview.failed)
        XCTAssertTrue(restored.preview.clips.isEmpty)
        XCTAssertFalse(restored.preview.playing)
        restored.preview.close()
        XCTAssertNil(restored.preview.item)
        XCTAssertFalse(restored.playing)
        let afterPreview = try await evidence()
        XCTAssertEqual(afterPreview.streams, beforePreview.streams)
        XCTAssertEqual(afterPreview.events, beforePreview.events)
        // Browsing the same recommendation via the player should also preserve the paused queue.
        let week = try XCTUnwrap(QuickMusic.shortcuts(HomeLayout(shelves: [.week])).first?.folder)
        let picks = try await browse(week)
        XCTAssertEqual(picks.first?.sample?.title, "Outside")
        let artist = try await browse(picks.first?.explore)
        let band = try XCTUnwrap(card.weekly?.catalogArtist)
        let previewAlbums = try await session.artistHighlights(band)
        XCTAssertEqual(previewAlbums.map(\.sample.title), ["Signals", "Return Trip", "Last Train"])
        let owned = try await session.libraryAlbum(XCTUnwrap(previewAlbums.first))
        XCTAssertEqual(owned.key, "copy")
        let allAlbums = try await session.artistPage(band, section: .topAlbums)
        XCTAssertEqual(allAlbums.entries.last?.sample.title, "Starboard")
        let album = try XCTUnwrap(previewAlbums.first { $0.sample.title == "Return Trip" }?.sample)
        let versions = try await session.albumEditions(album)
        let deluxe = try XCTUnwrap(versions.first)
        let listing = try await session.editionSongs(album, edition: deluxe)
        XCTAssertEqual(listing.first?.duration, "3:18")
        let samples = deluxe.songPreviews(listing, library: [], artist: album.artist, album: album.title)
        let songSample = try XCTUnwrap(samples[0])
        XCTAssertEqual(songSample.title, "A & B")
        let clips = try await session.previews(songSample)
        XCTAssertTrue(clips.isEmpty)
        try await checkConcertCityRetry(session)
        let afterChart = try await evidence()
        XCTAssertEqual(afterChart.events, afterPreview.events)
        XCTAssertEqual(afterChart.streams, afterPreview.streams)
        let localSample = try XCTUnwrap(arrival.weekly?.expandedSample)
        let occurrence = restored.occurrence
        let offset = restored.position
        XCTAssertTrue(restored.preview.open(localSample, session: session, player: restored, weekly: arrival.weekly))
        for _ in 0..<100 where restored.preview.position < 0.2 && !restored.preview.failed {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertTrue(restored.preview.playing)
        XCTAssertGreaterThanOrEqual(restored.preview.position, 0.2)
        XCTAssertEqual(restored.preview.clips.first?.title, "Northbound")
        restored.preview.close()
        XCTAssertEqual(restored.occurrence, occurrence)
        XCTAssertEqual(restored.position, offset, accuracy: 0.01)
        XCTAssertFalse(restored.playing)
        let afterLocal = try await evidence()
        XCTAssertEqual(afterLocal.events, afterChart.events)
        XCTAssertEqual(afterLocal.streams, afterChart.streams + ["track-record01"])
        let hits = try await browse(artist.first { $0.title == "Top songs" }?.folder)
        XCTAssertEqual(hits.first?.sample?.title, "Preview only")
        XCTAssertNil(hits.first?.selection)
        XCTAssertEqual(hits.last?.selection?.tracks.map(\.id), ["1"])
        let chartSong = try XCTUnwrap(hits.last?.selection?.tracks.first)
        XCTAssertEqual(chartSong.artworkKey, "group:33333333-3333-4333-8333-333333333333")
        XCTAssertEqual(chartSong.trackNumber, 1)
        XCTAssertEqual(chartSong.discNumber, 1)
        XCTAssertEqual(restored.current?.id, "2")
        XCTAssertEqual(restored.queue.map(\.id), ["1", "2"])
        XCTAssertEqual(restored.position, Double(saved.offsetMs) / 1000, accuracy: 0.3)
        // A duplicate title must not select a different saved queue or lose the stored occurrence.
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let names = try XCTUnwrap(SavedQueues(owner: owner, root: folder))
        #if os(iOS)
        try await checkEarlierQueue(restored, store: names, folder: folder, session: session)
        XCTAssertEqual(restored.queue.map(\.id), ["1", "2"])
        XCTAssertEqual(restored.position, Double(saved.offsetMs) / 1000, accuracy: 0.3)
        XCTAssertFalse(restored.playing)
        #endif
        let twice = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 4000, repeatMode: 0, next: nil)
        _ = try await names.save("Evening", queue: saved)
        let evening = try await names.save("Evening", queue: twice)
        let reviewed = try await names.load(evening.id)
        let start = try XCTUnwrap(reviewed.savedStart(QueueHit(1, song)))
        restored.load(evening, state: start, session: session)
        let ordered = try await names.list(currentID: restored.queueName?.id)
        XCTAssertEqual(ordered.first, evening)
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual([song, song].playingRow(in: restored.queue, at: restored.index), 1)
        XCTAssertEqual(restored.position, 4)
        XCTAssertFalse(restored.playing)
        restored.restorePrevious()
        XCTAssertEqual(restored.queue.map(\.id), ["1", "2"])
        XCTAssertNil(restored.queueName)
        XCTAssertEqual(restored.position, Double(saved.offsetMs) / 1000, accuracy: 0.3)
        XCTAssertFalse(restored.playing)
        let pausedSong = restored.occurrence
        restored.previous()
        XCTAssertEqual(restored.occurrence, pausedSong)
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual(restored.position, 0)
        XCTAssertFalse(restored.playing)
        var log = try await evidence()
        for _ in 0..<50 where !log.events.contains("skip:2") {
            try await Task.sleep(nanoseconds: 100_000_000)
            log = try await evidence()
        }
        // The reporter sends events in order. By the time the fixture sees the
        // second stop, the first song's confirmed listen must have reached the UI.
        XCTAssertEqual(player.historyRevision, 1)
        XCTAssertEqual(Set(log.streams), ["1", "2", "track-record01"])
        XCTAssertEqual(log.events.filter { !$0.hasPrefix("progress:") }, ["start:1", "count:1", "start:2", "skip:2"])
        XCTAssertFalse(restored.playing)

        try await checkQueueSearch(restored, label: evening, song: song, session: session)
        XCTAssertEqual(restored.queue.map(\.id), ["1", "2"])
        XCTAssertFalse(restored.playing)

        // The first station request fails. A manual retry after the last song ends
        // must move to the newly loaded song without playing or reporting it.
        let seed = try XCTUnwrap(restored.current)
        let radio = try XCTUnwrap(seed.soundRadio)
        restored.startStation(Station(radio: radio), tracks: [seed], session: session)
        try await waitForPlayback(restored, id: "2", past: 0.25)
        for _ in 0..<100 {
            if restored.stationStatus?.phase == .failed && restored.canSeek { break }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTAssertEqual(restored.stationStatus?.phase, .failed)
        XCTAssertNil(restored.manualQueueID)
        XCTAssertFalse(restored.enqueueQuick(origin: restored.queueID, song: song, placement: .end))
        XCTAssertEqual(restored.stationStatus?.phase, .failed)
        XCTAssertTrue(restored.canSeek)
        restored.seek(to: 31)
        for _ in 0..<100 where restored.playing {
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTAssertFalse(restored.playing)
        XCTAssertFalse(restored.failed)
        XCTAssertEqual(restored.progress, 1)
        XCTAssertTrue(restored.canRequestStationNext)
        restored.next()
        restored.next()
        for _ in 0..<100 where restored.queue.count == 1 {
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTAssertEqual(restored.current?.id, "1")
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual(restored.position, 0)
        XCTAssertFalse(restored.playing)
        let afterRetry = try await evidence()
        XCTAssertEqual(afterRetry.events.filter { $0 == "start:1" }.count, 1)
        restored.resume()
        try await waitForPlayback(restored, id: "1", past: 0.25)
        restored.pause()

        // A visible prefix can end on the second occurrence. Next must reach the hidden tail.
        let repeatedSongs = [tracks[1], tracks[1], tracks[0]].map { Pick($0.pin, "Songs") }
        let second = try XCTUnwrap(shelfSong(Array(repeatedSongs.prefix(2)), at: 1, loaded: repeatedSongs, next: nil))
        restored.play(second.tracks, at: second.index, session: session)
        try await waitForPlayback(restored, id: "2", past: 0.25)
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual(second.tracks.playingRow(in: restored.queue, at: restored.index), 1)
        restored.next()
        try await waitForPlayback(restored, id: "1", past: 0.25)
        XCTAssertEqual(restored.index, 2)
        restored.pause()

        try await checkPlayerDiscovery(restored, tracks: tracks, names: names, session: session, mixSample: firstSample)
        try await checkPausedAutoplayRetry(restored, song: tracks[1], names: names, session: session)
        try await checkUnbufferedSeek(restored, song: tracks[1], session: session)
        try await checkSmartTransition(restored, session: session)
        try await checkGenreStation(restored, session: session)
    }

    @MainActor private func checkGenreStation(_ player: LibraryPlayer,
                                              session: DroppedNeedle.LibrarySession) async throws {
        let guide = try XCTUnwrap(genreGuide("Jazz"))
        let radio = try XCTUnwrap(guide.playbackStation)
        let previous = player.queueID
        let tracks = try await session.open(radio).items
        XCTAssertEqual(tracks.map(\.id), ["2", "1"])
        XCTAssertEqual(player.queueID, previous)
        XCTAssertFalse(player.playing)
        player.startStation(Station(radio: radio), tracks: tracks, session: session)
        defer {
            player.finishStation()
            player.pause()
        }
        try await waitForPlayback(player, id: "2", past: 0.25)
        // The fixture returns the same songs again. Stop refilling and
        // keep the original order instead of duplicating either song.
        for _ in 0..<100 where player.stationStatus?.phase == .loading {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertEqual(player.stationStatus?.phase, .exhausted)
        XCTAssertEqual(player.queue.map(\.id), ["2", "1"])
    }

    @MainActor private func checkSmartTransition(_ player: LibraryPlayer,
                                                session: DroppedNeedle.LibrarySession) async throws {
        let maximum = player.preferences.smartFade
        let meter = player.observeVisuals()
        defer {
            player.pause()
            player.stopVisuals(meter)
            player.setSmartFade(maximum)
        }
        // Simulate playlist entries without durations. The first file is
        // 20 s with 3 s of trailing zeros. The other has a distinct RMS level.
        let tail = Track(id: "fade-tail", title: "Tail", artistName: "", albumId: "", albumTitle: "")
        let head = Track(id: "fade-head", title: "Head", artistName: "", albumId: "", albumTitle: "")
        player.setSmartFade(2000)
        player.play([tail, head], at: 0, session: session, start: 9)
        try await waitForPlayback(player, id: tail.id, past: 9.25)
        var prepared = false
        var mixed = false
        var matched = 0
        for _ in 0..<320 {
            if player.failed { break }
            if player.smartFadeStatus == .fadePrepared { prepared = true }
            if player.fixtureMixing && player.current?.id == head.id {
                mixed = true
                let level = player.visualSample(bands: false)?.first ?? 0
                matched = (0.003...0.008).contains(level) ? matched + 1 : 0
                if matched >= 3 { break }
            } else if player.current?.id == head.id { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertTrue(prepared, "Signal path never reported a prepared handoff. " + player.fixtureTransport)
        XCTAssertTrue(mixed, "Fell back to end-of-file advance. " + player.fixtureTransport)
        XCTAssertEqual(matched, 3, "Incoming PCM missing during overlap. " + player.fixtureTransport)
        try await waitForPlayback(player, id: head.id, past: 2.25)
        XCTAssertFalse(player.fixtureMixing)
        XCTAssertEqual(player.index, 1)

        // Both tails fill the six-second scan, one with digital silence
        // and one with low-level residual PCM plus a ReplayGain tag.
        let silent = Track(id: "fade-long", title: "Silent ending", artistName: "", albumId: "", albumTitle: "")
        var residual = Track(id: "fade-residual", title: "Tagged ending", artistName: "", albumId: "", albumTitle: "")
        residual.loudness = Loudness(trackGain: -6)
        // Stronger test tones on both sides force a short splice, with a
        // single residual peak before the three-second silent remainder.
        let decay = Track(id: "fade-decay", title: "Soft ending", artistName: "", albumId: "", albumTitle: "")
        let floor = Track(id: "fade-floor", title: "Quiet ending", artistName: "", albumId: "", albumTitle: "")
        let ringing = Track(id: "fade-ring", title: "Short residual", artistName: "", albumId: "", albumTitle: "")
        let clean = Track(id: "fade-ring-head", title: "Clean intro", artistName: "", albumId: "", albumTitle: "")
        // An incoming seek must use the buffered range at 2 s, not the
        // original range at zero. Normal queue advance would play both gaps.
        let short = Track(id: "fade-short", title: "Short tail", artistName: "", albumId: "", albumTitle: "")
        let intro = Track(id: "fade-intro", title: "Silent intro", artistName: "", albumId: "", albumTitle: "")
        let retry = Track(id: "fade-retry", title: "Busy source", artistName: "", albumId: "", albumTitle: "")
        // Seek both before the ordinary pre-roll deadline and into the
        // measured silent ending. Neither should require a second scan.
        let cases: [(Track, Track, Double, Double?)] = [
            (silent, head, 20, 21.5), (silent, head, 20, 27),
            // A seek into the six-second tail forces late preparation.
            // The standby must also skip two seconds of silent intro.
            (silent, intro, 20, 27),
            // 880 ms before the original cue. The whole quiet tail has
            // residual audio, so a late cut cannot rescue a missed handoff.
            (floor, clean, 20, 28.1),
            (ringing, clean, 20, 28.5), (decay, clean, 20, 28.5),
            (residual, head, 20, nil), (short, intro, 13, nil), (short, intro, 13, 14.5),
            (silent, retry, 12, nil)
        ]
        for (blank, incoming, offset, seek) in cases {
            let before = player.fixtureHandoffs
            player.play([blank, incoming], at: 0, session: session, start: offset)
            try await waitForPlayback(player, id: blank.id, past: offset + 0.25)
            if incoming.id == retry.id {
                // Wait until the queued decoder failed and the player scheduled
                // its one additional attempt. A request-level retry cannot pass.
                for _ in 0..<180 {
                    if player.fixtureWaitingForNextRetry || player.failed || player.current?.id != blank.id { break }
                    try await Task.sleep(nanoseconds: 50_000_000)
                }
                XCTAssertTrue(player.fixtureWaitingForNextRetry, player.fixtureTransport)
                XCTAssertEqual(player.current?.id, blank.id)
                XCTAssertFalse(player.failed)
                var request = URLRequest(url: try XCTUnwrap(URL(string: root + "/fixture/fade-retry")))
                request.httpMethod = "POST"
                request.httpBody = Data("release".utf8)
                let (_, response) = try await URLSession.shared.data(for: request)
                XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
            }
            if let seek {
                for _ in 0..<60 {
                    if player.smartFadeStatus == .fadePrepared || player.failed { break }
                    try await Task.sleep(nanoseconds: 50_000_000)
                }
                XCTAssertEqual(player.smartFadeStatus, .fadePrepared, player.fixtureTransport)
                player.seek(to: seek)
            }
            let scans = player.fixtureScans
            var lastTailTime = player.position
            var lastTailState = player.fixtureTransport
            for _ in 0..<360 {
                if player.failed || player.current?.id != blank.id { break }
                lastTailTime = max(lastTailTime, player.position)
                lastTailState = player.fixtureTransport
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            XCTAssertEqual(player.current?.id, incoming.id, player.fixtureTransport)
            // A normal queue advance can also change the title and start
            // audio. Require the mixing controller to make exactly one swap.
            XCTAssertEqual(player.fixtureHandoffs, before + 1, lastTailState)
            if seek != nil { XCTAssertEqual(player.fixtureScans, scans, "Re-read both edges after a seek") }
            let expected: ClosedRange<Double>
            // The soft tone must play until 29 s. Allow one position tick of tolerance.
            if incoming.id == intro.id {
                let incomingTime = try XCTUnwrap(player.fixtureSettledPosition, player.fixtureTransport)
                XCTAssertTrue((1.99...2.5).contains(incomingTime), "Incorrect intro cue. " + player.fixtureTransport)
            }
            if blank.id == short.id { expected = 18.25...19.4 }
            else if blank.id == floor.id { expected = 28.65...29.15 }
            else if blank.id == decay.id { expected = 28.75...30.9 }
            else if let seek, seek >= 26 { expected = seek...30.9 }
            else { expected = 25...27 }
            XCTAssertTrue(expected.contains(lastTailTime), "Skipped music or waited for EOF: " + String(lastTailTime))
            try await waitForPlayback(player, id: incoming.id, past: incoming.id == intro.id ? 2.5 : 0.5)
            XCTAssertGreaterThan(player.visualSample(bands: false)?.first ?? 0, 0.003, player.fixtureTransport)
        }
    }

    @MainActor private func checkUnbufferedSeek(_ player: LibraryPlayer, song: Track,
                                                session: DroppedNeedle.LibrarySession) async throws {
        func gate(_ command: String) async throws {
            var request = URLRequest(url: try XCTUnwrap(URL(string: root + "/fixture/audio-tail")))
            request.httpMethod = "POST"
            request.httpBody = Data(command.utf8)
            let (_, response) = try await URLSession.shared.data(for: request)
            XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
        }

        let meter = player.observeVisuals()
        defer { player.stopVisuals(meter) }
        try await gate("hold")
        do {
            player.setSpeed(1)
            player.play([song], at: 0, session: session)
            try await waitForPlayback(player, id: song.id, past: 0.5)
            XCTAssertTrue(player.canSeek)
            XCTAssertLessThan(player.bufferedProgress, 26.0 / 32.0)
            player.seek(to: 26, for: player.occurrence)
            try await Task.sleep(nanoseconds: 1_200_000_000)
            let blocked = try await evidence()
            XCTAssertTrue(blocked.tailWaiting)
            XCTAssertTrue(player.buffering, player.fixtureTransport)
            XCTAssertEqual(player.position, 26, accuracy: 0.15)
        } catch {
            try? await gate("release")
            throw error
        }
        try await gate("release")
        try await waitForPlayback(player, id: song.id, past: 26.5)
        var matched = 0
        for _ in 0..<30 {
            let level = player.visualSample(bands: false)?.first ?? 0
            matched = (0.003...0.008).contains(level) ? matched + 1 : 0
            if matched >= 3 { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertEqual(matched, 3, player.fixtureTransport)
        XCTAssertFalse(player.buffering)
        player.pause()
    }

    @MainActor private func checkPausedAutoplayRetry(_ player: LibraryPlayer, song: Track, names: SavedQueues,
                                                     session: DroppedNeedle.LibrarySession) async throws {
        let held = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 2000, repeatMode: 0, next: nil)
        let label = try await names.save("Retry after failure", queue: held)
        let enabled = player.preferences.autoplay
        defer { player.setAutoplay(enabled) }
        player.load(label, state: held, session: session)
        player.setAutoplay(true)
        let origin = player.queueID
        let token = player.occurrence
        XCTAssertTrue(player.canAutoplayNext)
        player.next()
        for _ in 0..<100 where player.radioStatus == .finding {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertEqual(player.radioStatus, .failed)
        XCTAssertFalse(player.playing)
        XCTAssertEqual(player.position, 2, accuracy: 0.15)
        player.retryAutoplay(origin: UUID(), token: token)
        player.retryAutoplay(origin: origin, token: UUID())
        XCTAssertEqual(player.radioStatus, .failed)
        player.retryAutoplay(origin: origin, token: token)
        player.retryAutoplay(origin: origin, token: token)
        for _ in 0..<100 where player.radioStatus == .finding {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertNil(player.radioStatus)
        XCTAssertEqual(player.queue.map(\.id), ["2", "2", "1"])
        XCTAssertEqual(player.index, 2)
        XCTAssertEqual(player.position, 0, accuracy: 0.15)
        XCTAssertFalse(player.playing)
    }

    @MainActor private func checkPlayerDiscovery(_ restored: LibraryPlayer, tracks: [Track], names: SavedQueues,
                                                 session: DroppedNeedle.LibrarySession, mixSample: CatalogItem) async throws {
        // The player shortcuts have different semantics. Suggestions append once
        // to the paused queue, while choosing a sound match starts a station there.
        let held = QueueSnapshot(tracks: [tracks[1]], index: 0, offsetMs: 2000, repeatMode: 0, next: nil)
        let label = try await names.save("Radio check", queue: held)
        restored.load(label, state: held, session: session)
        let origin = restored.queueID
        let choices = try await session.autoplay(restored.queue)
        XCTAssertEqual(choices.map(\.id), ["1"])
        let song = try XCTUnwrap(choices.first)
        // Even after the Daily Mix rotates, the displayed row still refers to track 1.
        for sample in [mixSample, session.suggestionPreview(song)] {
            let before = try await evidence()
            XCTAssertTrue(restored.preview.open(sample, session: session, player: restored))
            for _ in 0..<100 where restored.preview.position < 0.2 && !restored.preview.failed {
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            XCTAssertTrue(restored.preview.playing)
            XCTAssertGreaterThanOrEqual(restored.preview.position, 0.2)
            restored.preview.close()
            let after = try await evidence()
            XCTAssertEqual(after.streams, before.streams + ["1"])
            XCTAssertEqual(after.events, before.events)
            XCTAssertEqual(restored.queueID, origin)
            XCTAssertEqual(restored.queue.map(\.id), ["2"])
            XCTAssertEqual(restored.position, 2, accuracy: 0.15)
            XCTAssertFalse(restored.playing)
        }
        XCTAssertTrue(restored.enqueueSuggestion(origin: origin, song: song))
        XCTAssertFalse(restored.enqueueSuggestion(origin: origin, song: song))
        XCTAssertEqual(restored.queue.map(\.id), ["2", "1"])
        XCTAssertFalse(restored.playing)
        XCTAssertNil(restored.stationStatus)
        let rotation = Station(.artists, seed: tracks[1])
        let preview = try await rotation.next(session, queue: [])
        XCTAssertEqual(preview.map(\.id), ["1"])
        XCTAssertTrue(unqueuedMixTracks([tracks[1]] + preview, queue: restored.queue).isEmpty)
        XCTAssertEqual(restored.position, 2, accuracy: 0.15)
        restored.startStation(rotation, tracks: [tracks[1]] + preview, session: session, index: 1)
        try await waitForPlayback(restored, id: "1", past: 0.25)
        XCTAssertEqual(restored.stationStatus?.station.patternFor("2"), .artists)
        XCTAssertNil(restored.stationStatus?.station.patternFor("1"))
        restored.finishStation()
        XCTAssertNil(restored.stationStatus)
        let queue = restored.queueID
        let home = try await session.homePicks([.stations])
        let station = try XCTUnwrap(home.stations.first)
        let stationPage = try await session.guidePage(station)
        XCTAssertEqual(stationPage.items.map(\.title), ["Dusk", "Dawn", "Dawn", "Miles", "Cool jazz"])
        XCTAssertEqual(restored.queueID, queue)
        XCTAssertTrue(restored.playing)
        XCTAssertEqual(restored.queue.map(\.id), ["2", "1"])
        restored.pause()
    }
}
#endif
