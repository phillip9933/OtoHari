import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class BrowseTests: XCTestCase {
    private func json(_ value: String) throws -> Row {
        try XCTUnwrap(JSONSerialization.jsonObject(with: Data(value.utf8)) as? Row)
    }

    func testGenreThresholdUsesNumericCountAlongsideSearch() throws {
        let rows = try json(#"{"items":[{"name":"Rock","track_count":2},{"name":"Soft Rock","track_count":25},{"name":"Blues","track_count":100}]}"#)
        let picks = try BrowseSource(.genres, query: "rock").collections(rows, cursor: nil).picks
        XCTAssertEqual(picks.compactMap(\.genreTrackCount), [2, 25])
        XCTAssertEqual(picks.filter { ($0.genreTrackCount ?? 0) >= 10 }.map { $0.pin.title }, ["Soft Rock"])
    }

    func testDailyMixAndShelvesUseLibraryIds() throws {
        let rows = discoverRows(try json("""
        {"sections":[
          {"content":{"shape":"mixes","mixes":[{"id":"slot","name":"Mix","tracks":[
            {"title":"One","local_track_id":"a","album":{"local_id":"album","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}},
            {"title":"Remote","local_track_id":null},{"title":"Two","local_track_id":"b","album":{"musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}]}]}},
          {"content":{"shape":"shelf","shelf":{"title":"Try","items":[
            {"kind":"album","title":"Remote","musicbrainz_id":"not-local"},
            {"kind":"album","local_id":"album","title":"An album"},
            {"kind":"artist","local_id":"artist","name":"A"},
            {"kind":"genre","name":"Rock"}]}}},
          {"content":{"shape":"own_shelves","own_shelves":{"never_played":[
            {"album":{"title":"Duplicate","local_id":"album"}},{"album":{"title":"Rare","local_id":"rare"}}]}}},
          {"content":{"shape":"future"}}]}
        """))
        XCTAssertEqual(rows.map { $0.pin.key }, ["slot", "album", "artist", "Rock", "rare"])
        let first = try XCTUnwrap(rows.first)
        XCTAssertEqual(first.tracks.map(\.id), ["a", "b"])
        XCTAssertEqual(first.tracks.map { $0.artworkKey }, ["album:album", "group:22222222-2222-4222-8222-222222222222"])
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(first.pin), as: UTF8.self).contains("One"))
    }

    func testWaitingForApprovalPreservesSlotsAndSkipsLocalFiles() throws {
        let page = playlistPage(try json("""
        {"is_redacted":false,"is_owner":true,"tracks":[
            {"id":"one","place":"waiting","source_type":"local","track_source_id":"blocked","track_name":"Pending","artist_name":"Artist"},
            {"id":"two","place":"on_server","available_sources":["local"],"library_file_id":"shared","local_album_id":"live","album_id":"old"},
            {"id":"three","place":"waiting","source_type":"","album_id":"held"},
            {"id":"four","source_type":"local","track_source_id":"legacy","album_id":"legacyAlbum"}]}
        """))
        XCTAssertEqual(page.items.map(\.id), ["shared", "legacy"])
        XCTAssertEqual(page.items.map(\.albumId), ["live", "legacyAlbum"])
        let slots = try XCTUnwrap(page.playlistOrder)
        guard slots.count == 4, case .missing(let first) = slots[0], case .playable(0) = slots[1],
              case .missing(let second) = slots[2], case .playable(1) = slots[3] else { return XCTFail("Wrong order") }
        XCTAssertTrue([first, second].allSatisfy { $0.waiting && !$0.mayReview && $0.sample == nil })
    }

    func testMissingPlaylistRowsKeepSourcePositionsButNeverBecomeQueueOrDownloadItems() throws {
        let result = playlistPage(try json("""
        {"tracks":[
            {"id":"one","source_type":"local","track_source_id":"song"},
            {"id":"gap","track_name":" North ","artist_name":"River","album_name":"Dusk","source_type":"remote","library_file_id":"wrong"},
            {"id":"again","available_sources":["local"],"library_file_id":"song"},
            {"id":"silent","track_name":"Unknown","artist_name":"  "}]}
        """))
        XCTAssertEqual(result.items.map(\.id), ["song", "song"])
        let slots = try XCTUnwrap(BrowsePage(result).playlistOrder)
        guard slots.count == 4, case .playable(0) = slots[0], case .missing(let gap) = slots[1],
              case .playable(1) = slots[2], case .missing(let silent) = slots[3] else {
            return XCTFail("Expected the two separate queue positions around the missing song")
        }
        XCTAssertFalse(gap.mayReview)
        XCTAssertEqual(gap.album, "Dusk")
        XCTAssertEqual(gap.sample?.kind, .track)
        XCTAssertEqual(gap.sample?.title, "North")
        XCTAssertEqual(gap.sample?.artist, "River")
        XCTAssertNil(silent.sample)
        XCTAssertNil(playlistPage(try json(#"{"tracks":[{"source_type":"local","track_source_id":"song"}]}"#)).playlistOrder)
        let missing = playlistPage(try json(#"{"tracks":[{"track_name":"No file"}]}"#))
        XCTAssertTrue(missing.items.isEmpty)
        XCTAssertEqual(missing.playlistOrder?.count, 1)
    }

    func testPlaylistPreservesOrderAndDuplicates() throws {
        let rows = playlistTracks(try json("""
        {"tracks":[
          {"source_type":"local","track_source_id":"a"},
          {"source_type":"remote","track_source_id":"external","library_file_id":"bad"},
          {"available_sources":["local"],"library_file_id":"b"},
          {"source_type":"local","library_file_id":"a"}]}
        """))
        XCTAssertEqual(rows.map(\.id), ["a", "b", "a"])
        XCTAssertTrue(playlistRows(try json(#"{"playlists":[{"id":"x","is_redacted":true,"name":"secret"}]}"#)).isEmpty)
    }

    func testPinOrderAndIdentity() throws {
        let song = Track(id: "same", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Album")
        let pins = [try XCTUnwrap(song.albumPin), song.pin]
        XCTAssertNotEqual(pins[0].id, pins[1].id)
        XCTAssertEqual(try JSONDecoder().decode([Pin].self, from: JSONEncoder().encode(pins)), pins)
    }

    func testPauseAndSeekDoNotCountAsListening() {
        var history = PlaybackHistory()
        let id = UUID()
        XCTAssertEqual(history.observe(id, id: "track", position: 0, length: 100000, playing: true, now: 0).first?.operation, "start")
        XCTAssertEqual(history.observe(id, id: "track", position: 99000, length: 100000, playing: false, now: 1000).first?.paused, true)
        XCTAssertEqual(history.observe(id, id: "track", position: 99000, length: 100000, playing: true, now: 200000).first?.paused, false)
        let stop = history.finish(id, position: 0, length: nil, now: 201000, reason: .ended)
        XCTAssertEqual(stop.first?.position, 100000)
        XCTAssertEqual(stop.first?.ignoreScrobble, true)
        XCTAssertTrue(history.finish(id, position: nil, length: nil, now: 201001).isEmpty)
    }

    func testAudibleMediaTimeUsesPreviousRateAndExcludesPauses() {
        var history = PlaybackHistory()
        var clock = ListenClock()
        let id = UUID()
        _ = history.observe(id, id: "fast", position: 0, length: 60000, playing: true, now: clock.sample(0, speed: 2))
        _ = history.observe(id, id: "fast", position: 40000, length: 60000, playing: false, now: clock.sample(20000))
        _ = history.observe(id, id: "fast", position: 40000, length: 60000, playing: true, now: clock.sample(45000, speed: 0.5))
        _ = history.observe(id, id: "fast", position: 50000, length: 60000, playing: true, now: clock.sample(65000))
        let stop = history.finish(id, position: 0, length: nil, now: clock.sample(75000), reason: .ended)
        XCTAssertEqual(stop.first?.ignoreScrobble, false)
        let other = UUID()
        _ = history.observe(other, id: "slow", position: 0, length: 60000, playing: true, now: clock.sample(80000, speed: 0.5))
        XCTAssertEqual(history.finish(other, position: 60000, length: nil, now: clock.sample(140000)).first?.ignoreScrobble, true)
    }

    func testRetryPreservesOneListenAcrossAnErrorAndRateChange() throws {
        let song = Track(id: "one", title: "Song", artistName: "Band", albumId: "", albumTitle: "")
        var timeline = ListenTimeline()
        XCTAssertTrue(timeline.interrupt(track: song, position: 0, now: 0).isEmpty)
        let first = try XCTUnwrap(timeline.observe(track: song, position: 0, duration: 12000, playing: true,
                                                   speed: 2, now: 1000).first)
        XCTAssertEqual(first.operation, "start")
        let pause = try XCTUnwrap(timeline.interrupt(track: song, position: 6000, now: 4000).first)
        XCTAssertEqual(pause.paused, true)
        XCTAssertEqual(pause.position, 6000)
        XCTAssertTrue(timeline.interrupt(track: song, position: 6000, now: 40000).isEmpty)
        let resumed = try XCTUnwrap(timeline.observe(track: song, position: 6000, duration: 0, playing: true,
                                                     speed: 1, now: 60000).first)
        XCTAssertEqual(resumed.operation, "progress")
        XCTAssertEqual(resumed.paused, false)
        let stop = try XCTUnwrap(timeline.finish(position: 0, duration: nil, ended: true, now: 66000).first)
        XCTAssertEqual([pause, resumed, stop].map(\.occurrence), Array(repeating: first.occurrence, count: 3))
        XCTAssertEqual(stop.position, 12000)
        XCTAssertEqual(stop.ignoreScrobble, false)
        XCTAssertTrue(timeline.finish(position: nil, duration: nil, ended: false, now: 67000).isEmpty)
    }

    func testAbandoningFailedItemExcludesWaitAndSeparatesDuplicateSongs() throws {
        let song = Track(id: "one", title: "Song", artistName: "Band", albumId: "", albumTitle: "")
        var timeline = ListenTimeline()
        let first = try XCTUnwrap(timeline.observe(track: song, position: 0, duration: 12000, playing: true,
                                                   speed: 1, now: 0).first)
        _ = timeline.interrupt(track: song, position: 11900, now: 900)
        let abandoned = try XCTUnwrap(timeline.finish(position: nil, duration: nil, ended: false, now: 80000).first)
        XCTAssertEqual(abandoned.operation, "stop")
        XCTAssertEqual(abandoned.position, 11900)
        XCTAssertEqual(abandoned.ignoreScrobble, true)
        let next = try XCTUnwrap(timeline.observe(track: song, position: 0, duration: 12000, playing: true,
                                                  speed: 1, now: 81000).first)
        XCTAssertEqual(next.operation, "start")
        XCTAssertNotEqual(next.occurrence, first.occurrence)
    }

    func testOfflineRetryKeepsTheOriginalRouteAfterReconnect() throws {
        let song = Track(id: "one", title: "Song", artistName: "Band", albumId: "", albumTitle: "")
        let route = PlaybackHistory.Route.offline(.init(account: "demo", revision: 2, timestamp: 1100,
                                                        title: "Song", artist: "Band", album: ""))
        var timeline = ListenTimeline()
        XCTAssertTrue(timeline.observe(track: song, position: 0, duration: 12000, playing: true,
                                       speed: 1, now: 0, route: route).isEmpty)
        XCTAssertTrue(timeline.interrupt(track: song, position: 5000, now: 5000).isEmpty)
        XCTAssertTrue(timeline.observe(track: song, position: 5000, duration: 12000, playing: true,
                                       speed: 1, now: 24000, route: .live).isEmpty)
        let result = try XCTUnwrap(timeline.finish(position: 0, duration: nil, ended: true, now: 31000).first)
        XCTAssertEqual(result.operation, "submit")
        guard case .offline(let original) = result.route else { return XCTFail("Expected offline submission") }
        XCTAssertEqual(original.timestamp, 1100)
    }

    func testCompleteListenAndRepeat() {
        var history = PlaybackHistory()
        for _ in 0..<2 {
            let id = UUID()
            XCTAssertEqual(history.observe(id, id: "same", position: 0, length: 20000, playing: true, now: 0).first?.operation, "start")
            let stop = history.finish(id, position: 0, length: nil, now: 20000, reason: .ended)
            XCTAssertEqual(stop.first?.ignoreScrobble, false)
        }
    }
}
