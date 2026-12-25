import XCTest
@testable import OtoHariCore

final class AlbumTurnClientTests: ClientFixture {
    @MainActor
    func testAlbumReadUsesSelectedLibraryIDAndReturnsFailureToCommittedPage() async throws {
        let document = """
        {"items":[{"id":"song","title":"Night Train","album_id":"record02","album_title":"Return Trip",
          "artist_name":"Band","file_format":"wav","track_number":1,"duration_seconds":8}],"next":"more"}
        """
        let api = try fixture(document, "expired-session")
        let session = DroppedNeedle.LibrarySession(client: api, token: "fixture", device: "Phone")
        let turn = AlbumTurn<String>()
        let album = Pin(.album, "record02", "Return Trip")
        let ticket = turn.begin(album, session: session)
        let preview = try await ticket.preview()
        XCTAssertEqual(preview.tracks.map(\.title), ["Night Train"])
        XCTAssertEqual(turn.commit(album, revision: 1)?.next, "more")
        let first = try await turn.take(album, revision: 1)
        XCTAssertEqual(first?.tracks.map(\.id), ["song"])
        XCTAssertEqual(calls.count, 1)
        let url = try XCTUnwrap(calls.first?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/library/tracks")
        XCTAssertEqual(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?
            .first { $0.name == "album_id" }?.value, "record02")
        let failed = turn.begin(album, session: session)
        _ = try? await failed.preview()
        _ = turn.commit(album, revision: 2)
        do {
            _ = try await turn.take(album, revision: 2)
            XCTFail("A committed page still handles an expired session")
        } catch DNError.signedOut {}
        XCTAssertEqual(calls.count, 2)
    }
}

final class DetailSequenceTests: XCTestCase {
    func testPlayerPanesAreAdjacentAndHorizontalOrShortDragsDoNothing() {
        XCTAssertEqual(PlayerPane.mini.swipe(dx: 1, dy: -56), .playing)
        XCTAssertEqual(PlayerPane.playing.swipe(dx: -40, dy: -65), .queue)
        XCTAssertEqual(PlayerPane.queue.swipe(dx: -4, dy: 75), .playing)
        XCTAssertEqual(PlayerPane.playing.swipe(dx: 0, dy: 57), .mini)
        XCTAssertNil(PlayerPane.mini.swipe(dx: 0, dy: 90))
        XCTAssertNil(PlayerPane.queue.swipe(dx: 0, dy: -90))
        for pane in [PlayerPane.mini, .playing, .queue] {
            XCTAssertNil(pane.swipe(dx: 0, dy: 55))
            XCTAssertNil(pane.swipe(dx: 100, dy: -60))
            XCTAssertNil(pane.swipe(dx: -65, dy: 70))
            XCTAssertNil(pane.swipe(dx: 0, dy: .nan))
        }
    }

    @MainActor
    func testAlbumTurnTransfersReadyPageOnceAndKeepsPagingCursor() async throws {
        let turn = AlbumTurn<String>()
        var requests = 0
        let read = turn.begin(b) {
            requests += 1
            return BrowsePage(next: "next-page")
        }
        let preview = try await read.preview()
        XCTAssertEqual(preview.next, "next-page")
        XCTAssertNil(turn.commit(a, revision: 2))
        XCTAssertEqual(turn.commit(b, revision: 2)?.next, "next-page")
        turn.dismiss(read)
        let old = try await turn.take(a, revision: 1)
        XCTAssertNil(old)
        let page = try await turn.take(b, revision: 2)
        XCTAssertEqual(page?.next, "next-page")
        let duplicate = try await turn.take(b, revision: 2)
        XCTAssertNil(duplicate)
        XCTAssertEqual(requests, 1)
    }

    @MainActor
    func testCoverReadSurvivesCommitAndOnlyPublishesForItsAlbumAndRevision() async throws {
        let turn = AlbumTurn<String>()
        let read = turn.begin(b) { BrowsePage() }
        let started = expectation(description: "Cover started")
        var finish: CheckedContinuation<String?, Never>?
        var requests = 0
        let preview = Task { @MainActor in
            await read.cover.resolve {
                requests += 1
                return await withCheckedContinuation { finish = $0; started.fulfill() }
            }
        }
        await fulfillment(of: [started], timeout: 2)
        _ = turn.commit(b, revision: 4)
        turn.dismiss(read)
        preview.cancel()
        _ = try await turn.take(b, revision: 4)
        XCTAssertNil(turn.cover(for: a, revision: 4))
        XCTAssertNil(turn.cover(for: b, revision: 3))
        let destination = try XCTUnwrap(turn.cover(for: b, revision: 4))
        let live = Task { @MainActor in
            await destination.resolve { requests += 1; return "duplicate" }
        }
        finish?.resume(returning: "original")
        let result = await live.value
        XCTAssertEqual(result, "original")
        XCTAssertEqual(destination.image, "original")
        XCTAssertEqual(requests, 1)
        turn.discard(before: 5)
        XCTAssertNil(destination.image)
        XCTAssertNil(turn.cover(for: b, revision: 4))
    }

    @MainActor
    func testReversalNewTurnAndSignOutDiscardCoverEvenAfterLateCompletion() async throws {
        let turn = AlbumTurn<String>()
        let read = turn.begin(a) { BrowsePage() }
        turn.dismiss(read)
        let cancelled = await read.cover.resolve { XCTFail("Cancelled read"); return "wrong" }
        XCTAssertNil(cancelled)
        let next = turn.begin(b) { BrowsePage() }
        _ = turn.commit(b, revision: 2)
        let started = expectation(description: "Pending cover")
        var finish: CheckedContinuation<String?, Never>?
        let pending = Task { @MainActor in
            await next.cover.resolve { await withCheckedContinuation { finish = $0; started.fulfill() } }
        }
        await fulfillment(of: [started], timeout: 2)
        let last = turn.begin(a) { BrowsePage() }
        _ = turn.commit(a, revision: 3)
        let ready = await last.cover.resolve { "last" }
        XCTAssertEqual(ready, "last")
        XCTAssertEqual(turn.cover(for: a, revision: 3)?.image, "last")
        finish?.resume(returning: "late")
        let stale = await pending.value
        XCTAssertNil(stale)
        XCTAssertNil(next.cover.image)
        XCTAssertEqual(last.cover.image, "last")
        turn.cancel()
        XCTAssertNil(last.cover.image)
        XCTAssertNil(turn.cover(for: a, revision: 3))
    }

    @MainActor
    func testAlbumTurnTransfersPendingReadAndRejectsCancelledOrStaleTurns() async throws {
        let turn = AlbumTurn<String>()
        let cancelled = turn.begin(a) { try Task.checkCancellation(); return BrowsePage() }
        turn.dismiss(cancelled)
        do {
            _ = try await cancelled.preview()
            XCTFail("A reversed drag must cancel the pending page")
        } catch is CancellationError {}
        let pending = turn.begin(b) { try Task.checkCancellation(); return BrowsePage(next: "second") }
        XCTAssertNil(turn.commit(b, revision: 3))
        turn.dismiss(pending)
        let page = try await turn.take(b, revision: 3)
        XCTAssertEqual(page?.next, "second")
        _ = turn.begin(a) { BrowsePage(next: "first") }
        _ = turn.commit(a, revision: 4)
        let stale = try await turn.take(a, revision: 5)
        XCTAssertNil(stale)
        _ = turn.begin(b) { BrowsePage(next: "private") }
        _ = turn.commit(b, revision: 6)
        turn.cancel()
        let signedOut = try await turn.take(b, revision: 6)
        XCTAssertNil(signedOut)
    }

    let a = Pin(.album, "one", "Same title")
    let b = Pin(.album, "two", "Same title")
    let artist = Pin(.artist, "one", "Same title")

    func testTheOriginIsFrozenWithStableIDsAndMixedKinds() throws {
        var pins = [b, artist, b, a, Pin(.artist, "two", "Same title")]
        let order = try XCTUnwrap(DetailSequence(a, pins: pins))
        let artists = try XCTUnwrap(DetailSequence(artist, pins: pins))
        pins.removeAll()
        XCTAssertEqual(order.count, 2)
        XCTAssertEqual(order.sourceIndex, 3)
        XCTAssertEqual(order.previous, b)
        XCTAssertNil(order.next)
        XCTAssertNil(order.moved(1))
        XCTAssertNil(order.moved(-2))
        let previous = try XCTUnwrap(order.moved(-1))
        XCTAssertNil(previous.previous)
        XCTAssertEqual(previous.sourceIndex, 0)
        XCTAssertEqual(previous.next, a)
        XCTAssertEqual(order.current, a)
        XCTAssertEqual(artists.moved(1)?.sourceIndex, 4)
        XCTAssertEqual(artists.next?.kind, .artist)
    }

    func testExtendWhileMovingKeepsCurrentAndUpdatesParentOrder() throws {
        let pins = (0..<40).map { Pin(.album, String($0), "Same") }
        let picks = pins.map { Pick($0, "Albums") }
        let source = BrowseSource(.added)
        let run = try XCTUnwrap(DetailSequence(pins[36], pins: pins, source: source, picks: picks, cursor: "A"))
        XCTAssertFalse(run.nearEnd)
        let moved = try XCTUnwrap(run.moved(1))
        XCTAssertTrue(moved.nearEnd)
        let ticket = try XCTUnwrap(moved.request)
        let page = BrowsePage(picks: [picks[39], Pick(b, "Albums"), Pick(b, "Albums")], next: "B")
        let update = try XCTUnwrap(moved.moved(1)?.extending(ticket, page: page))
        let parent = picks + update.fresh
        XCTAssertEqual(update.run.request?.cursor, "B")
        XCTAssertEqual(parent.count, 41)
        XCTAssertEqual(update.run.current, pins[38])
        let last = try XCTUnwrap(update.run.moved(1)?.moved(1))
        XCTAssertEqual(last.sourceIndex, 40)
        XCTAssertEqual(b, parent[last.sourceIndex].pin)
        XCTAssertEqual(pins.last, last.previous)
        XCTAssertNil(last.extending(ticket, page: page))
        let other = try XCTUnwrap(DetailSequence(pins[39], pins: pins, source: source, picks: picks, cursor: "A"))
        XCTAssertNil(other.extending(ticket, page: page))
    }

    func testSparsePageRequiresOptInAndCursorLoopStops() throws {
        let rows = [Pick(a, "Albums")]
        let source = BrowseSource(.artists, detail: artist, artistSection: .albums, release: .eps)
        let first = try XCTUnwrap(DetailSequence(a, pins: [a], source: source, picks: rows, cursor: "a"))
        let ticket = try XCTUnwrap(first.request)
        XCTAssertTrue(ticket.automatic)
        let sparse = try XCTUnwrap(first.extending(ticket, page: BrowsePage(next: "b"))?.run)
        let retry = try XCTUnwrap(sparse.request)
        XCTAssertFalse(retry.automatic)
        let finished = try XCTUnwrap(sparse.extending(retry, page: BrowsePage(picks: [Pick(b, "Albums")], next: "a")))
        XCTAssertEqual(finished.run.next, b)
        XCTAssertNil(finished.run.request)
    }

    func testPreviewsAndDirectLinksNeverInheritParentCursors() {
        let rows = [Pick(a, "Albums"), Pick(b, "Albums")]
        XCTAssertNil(DetailSequence(a, pins: [a], source: BrowseSource(.albums), picks: rows, cursor: "after"))
        XCTAssertNil(DetailSequence(a, pins: [], source: BrowseSource(.albums), picks: rows, cursor: "after"))
        XCTAssertNil(DetailSequence(a, pins: [a,b], source: BrowseSource(.home), picks: rows, cursor: "after")?.request)
        XCTAssertNil(DetailSequence(a, pins: [b,a], source: BrowseSource(.albums), picks: rows, cursor: "after")?.request)
        XCTAssertNil(DetailSequence(a, pins: [a,b], source: BrowseSource(.albums, detail: a), picks: rows, cursor: "after")?.request)
    }

    func testNoNavigationForMissingOriginSingleCardsAndOtherKinds() {
        XCTAssertNil(DetailSequence(a, pins: []))
        XCTAssertNil(DetailSequence(a, pins: [a, a, artist]))
        XCTAssertNil(DetailSequence(a, pins: [b, Pin(.album, "three", "Third")]))
        let song = Pin(.track, "song", "Song")
        XCTAssertNil(DetailSequence(song, pins: [song, Pin(.track, "other", "Song")]))
        XCTAssertNil(DetailSequence(a, pins: Array([a, b].prefix(1))))
    }

    func testPagedResultsKeepTheirSourceIndex() throws {
        let pins = (0..<120).map { Pin(.album, String($0), "Album") }
        var run = try XCTUnwrap(DetailSequence(pins[39], pins: pins))
        for _ in 1...77 { run = try XCTUnwrap(run.moved(1)) }
        XCTAssertEqual(run.sourceIndex, 116)
        XCTAssertEqual(run.current.key, "116")
        XCTAssertEqual(run.previous?.key, "115")
    }

    func testSettingsSwipeKeepsVerticalScrollingAndLeadingEdgeSeparate() {
        XCTAssertTrue(SwipeOrigin.leadingEdge(x: 20, width: 375, rtl: false))
        XCTAssertFalse(SwipeOrigin.leadingEdge(x: 25, width: 375, rtl: false))
        XCTAssertTrue(SwipeOrigin.leadingEdge(x: 370, width: 375, rtl: true))
        XCTAssertFalse(SwipeOrigin.leadingEdge(x: -2, width: 375, rtl: false))
        XCTAssertTrue(SwipeOrigin.settings.commits(-1, dx: 193, dy: 69, velocity: 0))
        XCTAssertTrue(SwipeOrigin.browsing.commits(1, dx: -193, dy: -69, velocity: 0))
        XCTAssertFalse(SwipeOrigin.settings.commits(-1, dx: 70, dy: 150, velocity: 650))
    }

    func testSwipeDirectionDistanceAndVelocity() {
        let track = SwipeOrigin.page(SwipePage(id: "track", label: "Track", previous: true, next: true))
        let horizontal = SwipeOrigin.vector(x: -9, y: 0.8, vx: -500, vy: 40)
        XCTAssertEqual(track.step(dx: horizontal.0, dy: horizontal.1), 1)
        let vertical = SwipeOrigin.vector(x: 0.7, y: -10, vx: 42, vy: -580)
        XCTAssertNil(track.step(dx: vertical.0, dy: vertical.1))
        let fast = SwipeOrigin.vector(x: 0, y: 0, vx: 490, vy: 8)
        XCTAssertEqual(track.step(dx: fast.0, dy: fast.1), -1)
        XCTAssertEqual(SwipePage.swipe(dx: -52, dy: 8, velocity: 0), 1)
        XCTAssertEqual(SwipePage.swipe(dx: 32, dy: 1, velocity: 450), -1)
        XCTAssertEqual(SwipePage.swipe(dx: 31, dy: 0, velocity: 1600), 0)
        XCTAssertEqual(SwipePage.swipe(dx: -51, dy: 0, velocity: -449), 0)
        XCTAssertEqual(SwipePage.swipe(dx: -45, dy: 0, velocity: 900), 0)
        XCTAssertEqual(SwipePage.swipe(dx: 92, dy: -99, velocity: 1200), 0)
        XCTAssertEqual(SwipePage.swipe(dx: .nan, dy: 0, velocity: 1200), 0)
    }

    func testNewOccurrenceOrMissingNeighborCancelsPendingSkip() {
        let page = SwipePage(id: "7", label: "track", previous: false, next: true)
        XCTAssertTrue(page.accepts(origin: "7", step: 1))
        XCTAssertFalse(page.accepts(origin: "7", step: -1))
        XCTAssertFalse(page.accepts(origin: "7", step: 0))
        XCTAssertFalse(page.accepts(origin: "6", step: 1))
        XCTAssertFalse(SwipePage(id: "7", label: "track", previous: true, next: false).accepts(origin: "7", step: 1))
    }

    func testMainAndSettingsOnlyAcceptOppositeHorizontalGestures() {
        XCTAssertEqual(SwipeOrigin.browsing.step(dx: -14, dy: 1), 1)
        XCTAssertEqual(SwipeOrigin.settings.step(dx: 14, dy: 1), -1)
        XCTAssertNil(SwipeOrigin.browsing.step(dx: 14, dy: 1))
        XCTAssertNil(SwipeOrigin.settings.step(dx: -14, dy: 1))
        XCTAssertNil(SwipeOrigin.browsing.step(dx: -14, dy: 14))
        XCTAssertFalse(SwipeOrigin.settings.commits(-1, dx: 25, dy: 1, velocity: 1200))
        XCTAssertTrue(SwipeOrigin.browsing.commits(1, dx: -57, dy: 2, velocity: 0))
        XCTAssertFalse(SwipeOrigin.browsing.commits(1, dx: .infinity, dy: 0, velocity: 0))
    }

    func testRepeatedAlbumAndArtistTurnsRespectBothEndsAndReversal() throws {
        for kind in [Pin.Kind.artist, .album] {
            let pins = (0...3).map { Pin(kind, String($0), "Item") }
            var run = try XCTUnwrap(DetailSequence(pins[0], pins: pins))
            for step in [1, 1, 1, -1, -1, -1] {
                let page = SwipePage(id: run.current.id, label: "", previous: run.previous != nil, next: run.next != nil)
                let origin = SwipeOrigin.page(page)
                if run.position == 0 || run.position == 3 {
                    XCTAssertNil(origin.step(dx: Double(15 * step), dy: 1))
                }
                XCTAssertEqual(origin.step(dx: Double(-15 * step), dy: 1), step)
                XCTAssertFalse(origin.commits(step, dx: Double(87 * step), dy: 1, velocity: 0))
                XCTAssertTrue(origin.commits(step, dx: Double(-87 * step), dy: 1, velocity: 0))
                run = try XCTUnwrap(run.moved(step))
            }
            XCTAssertEqual(run.position, 0)
        }
    }

    func testRefillPreservesPendingTurnButOccurrenceAndTargetStillMatter() {
        let started = SwipeOrigin.page(SwipePage(id: "2", label: "album", previous: true, next: false))
        let extended = SwipeOrigin.page(SwipePage(id: "2", label: "album", previous: true, next: true))
        let changed = SwipeOrigin.page(SwipePage(id: "3", label: "album", previous: true, next: false))
        XCTAssertTrue(extended.accepts(started, step: -1))
        XCTAssertFalse(extended.accepts(started, step: 1))
        XCTAssertFalse(started.accepts(extended, step: 1))
        XCTAssertFalse(changed.accepts(started, step: -1))
    }

    func testRailTapAndHorizontalDragSeekWithoutChangingPanes() {
        var tap = SeekGesture.undecided
        XCTAssertFalse(tap.accepts(dx: 1, dy: -1, ended: false))
        XCTAssertTrue(tap.accepts(dx: 2, dy: -1, ended: true))
        var drag = SeekGesture.undecided
        XCTAssertTrue(drag.accepts(dx: -12, dy: 1, ended: false))
        XCTAssertNil(SwipeOrigin.player(.playing).step(dx: -12, dy: 1))
        XCTAssertTrue(drag.accepts(dx: -19, dy: -80, ended: true))
    }

    func testShortPlayerAllowsAnUpwardSwipeOnlyAtTheBottom() {
        let tall = PlayerScroll(height: 704, bottom: 704, viewport: 840)
        XCTAssertTrue(tall.allows(1))
        XCTAssertTrue(tall.allows(-1))
        let middle = PlayerScroll(height: 704, bottom: 520, viewport: 418)
        XCTAssertFalse(middle.allows(1))
        XCTAssertFalse(middle.allows(-1))
        let edge = PlayerScroll(height: 704, bottom: 418.25, viewport: 418)
        XCTAssertTrue(edge.allows(1))
        XCTAssertFalse(edge.allows(-1))
        XCTAssertFalse(PlayerScroll(height: .infinity, bottom: 0, viewport: 400).allows(1))
    }

    func testVerticalDragOverRailCannotAlsoSeek() {
        for dy in [-16.0, 16.0] {
            var drag = SeekGesture.undecided
            XCTAssertFalse(drag.accepts(dx: 2, dy: dy, ended: false))
            XCTAssertNotNil(SwipeOrigin.player(.playing).step(dx: 2, dy: dy))
            XCTAssertFalse(drag.accepts(dx: 150, dy: dy, ended: true))
        }
        var short = SeekGesture.undecided
        XCTAssertFalse(short.accepts(dx: 3, dy: 12, ended: true))
        var invalid = SeekGesture.undecided
        XCTAssertFalse(invalid.accepts(dx: .nan, dy: 0, ended: true))
    }

    func testPlayerDragLocksDirectionAndLeavesTrackSwipesAlone() {
        XCTAssertNil(SwipeOrigin.player(.mini).step(dx: 0, dy: 16))
        XCTAssertNil(SwipeOrigin.player(.queue).step(dx: 0, dy: -16))
        let player = SwipeOrigin.player(.playing)
        XCTAssertNil(player.step(dx: 20, dy: 4))
        XCTAssertEqual(player.step(dx: 4, dy: -20), 1)
        XCTAssertFalse(player.commits(1, dx: 1, dy: 90, velocity: 0))
        XCTAssertTrue(player.commits(-1, dx: 1, dy: 90, velocity: 0))
    }

    func testDockSectionSwipeFollowsNeighborBoundsAndHorizontalAxis() {
        let first = SwipeOrigin.section(SwipePage(id: "dock:home", label: "home", previous: false, next: true))
        let middle = SwipeOrigin.section(SwipePage(id: "dock:library", label: "library", previous: true, next: true))
        let last = SwipeOrigin.section(SwipePage(id: "dock:requests", label: "requests", previous: true, next: false))

        XCTAssertEqual(first.step(dx: -16, dy: 2), 1)
        XCTAssertNil(first.step(dx: 16, dy: 2))
        XCTAssertEqual(middle.step(dx: 16, dy: 2), -1)
        XCTAssertEqual(middle.step(dx: -16, dy: 2), 1)
        XCTAssertNil(middle.step(dx: -12, dy: 14))
        XCTAssertEqual(last.step(dx: 16, dy: 2), -1)
        XCTAssertNil(last.step(dx: -16, dy: 2))

        XCTAssertTrue(middle.commits(-1, dx: 60, dy: 4, velocity: 0))
        XCTAssertTrue(middle.commits(1, dx: -36, dy: 2, velocity: -500))
        XCTAssertFalse(first.commits(-1, dx: 60, dy: 4, velocity: 0))
        XCTAssertTrue(middle.accepts(middle, step: -1))
        XCTAssertFalse(last.accepts(middle, step: 1))
    }
}
