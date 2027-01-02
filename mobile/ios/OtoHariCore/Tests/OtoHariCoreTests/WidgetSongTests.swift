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

    private let saved = PlayerWidgetSnapshot(scope: "hash", occurrence: "first", access: UUID(),
        title: "Title", artist: "Artist", playing: true, canNext: true, artwork: nil)

    func testCompanionFavoriteAndStarActionsUseTheDisplayedState() throws {
        var card = CompanionState(favorite: false, rating: 0)
        let add = try XCTUnwrap(card.change(.favorite))
        XCTAssertEqual(add.to, 1)
        XCTAssertTrue(card.accepts(add, access: saved.access, saved: saved))
        card.favorite = true
        XCTAssertFalse(card.accepts(add, access: saved.access, saved: saved))
        XCTAssertEqual(card.change(.favorite)?.to, 0)
        for value in 1...5 {
            let rate = try XCTUnwrap(card.change(.rating, star: value))
            XCTAssertEqual(rate.to, value)
            XCTAssertTrue(card.accepts(rate, access: saved.access, saved: saved))
            card.rating = value
            XCTAssertFalse(card.accepts(rate, access: saved.access, saved: saved))
            let clear = try XCTUnwrap(card.change(.rating, star: value))
            XCTAssertEqual(clear.to, 0)
            XCTAssertTrue(card.accepts(clear, access: saved.access, saved: saved))
        }
        XCTAssertNil(card.change(.rating, star: 0))
        XCTAssertNil(card.change(.rating, star: 6))
    }

    func testCompanionOnlyChangesTheDisplayedQueueAndRestoresShuffle() throws {
        var card = CompanionState(shuffled: false, repeatMode: 0, upNext: "Next")
        let shuffle = try XCTUnwrap(card.change(.shuffle))
        XCTAssertEqual(shuffle.to, 1)
        XCTAssertTrue(card.accepts(shuffle, access: saved.access, saved: saved))
        card.shuffled = true
        XCTAssertFalse(card.accepts(shuffle, access: saved.access, saved: saved))
        XCTAssertEqual(card.change(.shuffle)?.to, 0)
        for next in [1, 2, 0] {
            let change = try XCTUnwrap(card.change(.repeatMode))
            XCTAssertEqual(change.to, next)
            XCTAssertTrue(card.accepts(change, access: saved.access, saved: saved))
            card.repeatMode = next
            XCTAssertFalse(card.accepts(change, access: saved.access, saved: saved))
        }
        XCTAssertNil(CompanionState.Field(rawValue: "next"))
        XCTAssertNil(CompanionState.Field(rawValue: "pause"))
    }

    func testCompanionRejectsUnavailableControlsAndOldOrMalformedEdits() throws {
        let card = CompanionState(favorite: true, rating: 3, shuffled: false, repeatMode: 1)
        for field in [CompanionState.Field.favorite, .rating, .shuffle, .repeatMode] {
            let action = try XCTUnwrap(card.change(field, star: 4))
            XCTAssertNil(CompanionState().change(field, star: 4))
            XCTAssertFalse(card.accepts(action, access: UUID(), saved: saved))
            XCTAssertFalse(card.accepts(action, access: saved.access, saved: nil))
            XCTAssertFalse(card.accepts(.init(field: field, from: action.from, to: 6),
                                        access: saved.access, saved: saved))
        }
        XCTAssertEqual(try JSONDecoder().decode(CompanionState.self, from: JSONEncoder().encode(card)), card)
    }

    func testCompanionClockTracksPlaybackSpeedAndFreezesDuringBuffering() throws {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var state = PlaybackActivityAttributes.ContentState(
            title: "Title", artist: "Artist", album: "", playing: true, canNext: true,
            position: 20, duration: 100, updatedAt: start, miniWaveform: [],
            artworkPath: nil, accessToken: UUID().uuidString, rate: 2)
        let later = start.addingTimeInterval(10)
        XCTAssertEqual(state.projectedPosition(at: later), 40)
        XCTAssertEqual(state.progress(at: later), 0.4, accuracy: 0.001)
        XCTAssertEqual(state.timerRange(), start.addingTimeInterval(-10)...start.addingTimeInterval(40))
        XCTAssertEqual(state.projectedPosition(at: start.addingTimeInterval(60)), 100)
        state.rate = 0
        XCTAssertEqual(state.projectedPosition(at: later), 20)
        XCTAssertNil(state.timerRange())
        state.rate = nil
        let previousBuild = try JSONDecoder().decode(PlaybackActivityAttributes.ContentState.self,
                                                      from: JSONEncoder().encode(state))
        XCTAssertEqual(previousBuild.projectedPosition(at: later), 30)
        state.playing = false
        XCTAssertEqual(state.projectedPosition(at: later), 20)
        XCTAssertNil(state.timerRange())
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
