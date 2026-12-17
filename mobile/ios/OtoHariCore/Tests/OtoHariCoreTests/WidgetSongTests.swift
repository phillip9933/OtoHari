import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class WidgetSongTests: XCTestCase {
    private let track = Track(id: "track", title: "Title", artistName: "Artist", albumId: "", albumTitle: "")
    private let host = "app.otohari.phone"

    func testWidgetAcceptsNextAtThePageBoundary() throws {
        let song = try XCTUnwrap(WidgetSong(track: track, occurrence: UUID(), index: 0, count: 1, repeatMode: 0,
                                             playing: false, preview: false, more: true))
        XCTAssertTrue(song.accepts("next"))
    }

    func testAutoplayOffersNextOnTheLastSongWithoutEnablingPreviewActions() throws {
        let token = UUID()
        func snapshot(autoplay: Bool, preview: Bool = false) -> WidgetSong? {
            WidgetSong(track: track, occurrence: token, index: 1, count: 2, repeatMode: 0,
                       playing: false, preview: preview, autoplay: autoplay)
        }
        let on = try XCTUnwrap(snapshot(autoplay: true))
        let off = try XCTUnwrap(snapshot(autoplay: false))
        XCTAssertTrue(on.canNext)
        XCTAssertTrue(on.accepts("next"))
        XCTAssertFalse(off.accepts("next"))
        XCTAssertFalse(off.replaces(on))
        XCTAssertNil(snapshot(autoplay: true, preview: true))
    }

    func testQueueBoundsAndPreviewSuppression() {
        for index in [-1, 2] {
            XCTAssertNil(WidgetSong(track: track, occurrence: UUID(), index: index, count: 2, repeatMode: 0,
                                    playing: false, preview: false))
        }
        XCTAssertNil(WidgetSong(track: nil, occurrence: UUID(), index: 0, count: 1, repeatMode: 0,
                                playing: false, preview: false))
        XCTAssertNil(WidgetSong(track: track, occurrence: UUID(), index: 0, count: 1, repeatMode: 0,
                                playing: true, preview: true))
    }

    func testPlayPauseAreExplicitAndNextFollowsQueueRepeat() throws {
        let occurrence = UUID()
        let paused = try XCTUnwrap(WidgetSong(track: track, occurrence: occurrence, index: 1, count: 2,
                                              repeatMode: 0, playing: false, preview: false))
        let playing = try XCTUnwrap(WidgetSong(track: track, occurrence: occurrence, index: 1, count: 2,
                                               repeatMode: 2, playing: true, preview: false))
        XCTAssertFalse(playing.replaces(paused))
        XCTAssertTrue(paused.accepts("play"))
        XCTAssertFalse(paused.accepts("pause"))
        XCTAssertFalse(paused.accepts("next"))
        XCTAssertTrue(playing.accepts("next"))
        XCTAssertTrue(playing.accepts("pause"))
        XCTAssertFalse(playing.accepts("play"))
        XCTAssertTrue(playing.accepts("previous"))
        XCTAssertTrue(playing.accepts("open"))
        XCTAssertFalse(playing.accepts("toggle"))
    }

    func testReplacedQueueInvalidatesControlEvenForTheSameSongAndIndex() throws {
        let first = try XCTUnwrap(WidgetSong(track: track, occurrence: UUID(), index: 0, count: 2,
                                             repeatMode: 0, playing: false, preview: false))
        let replacement = try XCTUnwrap(WidgetSong(track: track, occurrence: UUID(), index: 0, count: 2,
                                                   repeatMode: 0, playing: false, preview: false))
        XCTAssertTrue(replacement.replaces(first))
        XCTAssertFalse(replacement.replaces(nil))
    }

    func testWidgetLinksAreScopedToCurrentSnapshotAndCannotCarryOtherActions() throws {
        let value = PlayerWidgetSnapshot(scope: "hash", occurrence: "first", access: UUID(),
            title: "Title", artist: "Artist", playing: false, canNext: true, artwork: nil)
        let base = host + ".widgets://player"
        let query = "?item=" + value.access.uuidString
        let action = { (link: String, occurrence: String?) in
            PlayerWidgetSnapshot.action(link, hostID: self.host, occurrence: occurrence, saved: value)
        }
        for verb in ["play", "pause", "next", "previous"] {
            let url = base + "/" + verb + query
            XCTAssertEqual(action(url, "first"), verb)
            XCTAssertNil(action(url, "same-song-at-another-index"))
            XCTAssertNil(action(url, nil))
            XCTAssertNil(PlayerWidgetSnapshot.action(url, hostID: host, occurrence: "first", saved: nil))
        }
        XCTAssertEqual(action(base + "/open", nil), "open")
        for invalid in ["/pause", "/open" + query, "/load" + query, "/next" + query + "&extra=1",
                        "/next" + query + "#frag", "/play?item=" + UUID().uuidString] {
            XCTAssertNil(action(base + invalid, "first"))
        }
        XCTAssertNil(action("other.widgets://player/play" + query, "first"))
        XCTAssertNil(action(host + ".widgets://user@player/play" + query, "first"))
        XCTAssertNil(action(base + ":8080/play" + query, "first"))
        let record = try JSONEncoder().encode(value)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: record) as? [String: Any])
        XCTAssertEqual(Set(object.keys), ["scope", "occurrence", "access", "title", "artist", "playing", "canNext"])
    }
}
