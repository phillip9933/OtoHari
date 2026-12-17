import XCTest
@testable import OtoHariCore

final class InlineTrackRulesTests: XCTestCase {
    private let a = Track(id: "a", title: "Café Moon", artistName: "Return", albumId: "x", albumTitle: "Other")
    private let b = Track(id: "b", title: "First", artistName: "CAFE", albumId: "y", albumTitle: "Moon")

    func testNameMatchesOnlyTitleAcrossLiveAndSavedTracks() throws {
        var draft = try XCTUnwrap(InlineTrackRules(SmartRules()))
        draft.rows.append(.init())
        XCTAssertNil(draft.applying(to: SmartRules()))
        draft.rows[0].value = " CAFE "
        for (op, matches) in [(SmartCondition.titleContains, [a]), (.titleIs, []), (.titleIsNot, [a, b])] {
            draft.rows[0].condition = op
            let rules = try XCTUnwrap(draft.applying(to: SmartRules()))
            let merge = try SmartMerge(rules)
            XCTAssertEqual(merge.main.params["q"], op == .titleIsNot ? nil : "cafe")
            XCTAssertEqual([a, b].filter { merge.matches($0, nil, 0) }, matches)
            var section = FilteredSection()
            section.name = "Test"
            section.rules = rules
            let saved = DownloadedLibrary([a, b], index: nil, feedback: FeedbackLedger())
            XCTAssertEqual(saved.filtered(section)?.songs(), matches)
            XCTAssertEqual(try FilteredSection.decode(FilteredSection.encode([section])), [section])
        }
    }

    func testTitleHintPreservesSearchAndMembershipStreams() throws {
        let title = SmartRules(extras: [.titleContains: "Café Moonlight"])
        let other = SmartRules(extras: [.notGenre: "Rock"])
        var rules = SmartRules(groups: [title, other])
        let plan = try SmartMerge(rules)
        XCTAssertEqual(plan.main.params["q"], "moonlight")
        XCTAssertEqual(plan.others.first?.1.params["q"], "moonlight")
        rules.any = true
        XCTAssertNil(try SmartMerge(rules).main.params["q"])
        rules.any = false
        rules.extras = [.query: "search"]
        XCTAssertEqual(try SmartMerge(rules).main.params["q"], "search")
        XCTAssertNil(try SmartMerge(SmartRules(extras: [.titleContains: "Hi"])).main.params["q"])
    }

    func testNumericRulesRoundTripInCompactEditor() throws {
        let rules = SmartRules()
        var draft = try XCTUnwrap(InlineTrackRules(rules))
        for field in [InlineTrackRules.Field.plays, .last, .rating] {
            var row = InlineTrackRules.Row()
            row.field = field
            row.value = "4"
            draft.rows.append(row)
        }
        let saved = try XCTUnwrap(draft.applying(to: rules))
        let opened = try XCTUnwrap(InlineTrackRules(saved))
        XCTAssertEqual(opened.rows.map { $0.condition }, [.plays, .within, .exactRating])
        XCTAssertEqual(opened.applying(to: saved), saved)
    }

    func testAnyLeavesFavoritesAndRatingOutsideGroup() throws {
        var quick = SmartRules()
        quick.filter.favorites = true
        quick.filter.rating = 4
        var draft = try XCTUnwrap(InlineTrackRules(quick))
        draft.rows = [.init(), .init()]
        draft.rows[0].value = "cafe"
        draft.rows[1].condition = .albumIs
        draft.rows[1].value = "moon"
        var section = FilteredSection()
        section.name = "My favorite tracks"
        let marks = try FeedbackLedger().editing("a", .favorite, 1).editing("a", .rating, 5).editing("b", .rating, 5)
        let saved = DownloadedLibrary([a, b], index: nil, feedback: marks)
        section.rules = try XCTUnwrap(draft.applying(to: quick))
        XCTAssertEqual(saved.filtered(section)?.songs(), [])
        draft.any = true
        section.rules = try XCTUnwrap(draft.applying(to: quick))
        XCTAssertEqual(saved.filtered(section)?.songs(), [a])
        let merge = try SmartMerge(section.rules)
        XCTAssertEqual(merge.main.params["favorites"], "true")
        XCTAssertEqual(merge.main.params["rating"], "4")
        var reopened = try XCTUnwrap(InlineTrackRules(section.rules))
        XCTAssertTrue(reopened.any)
        reopened.rows = []
        XCTAssertEqual(reopened.applying(to: section.rules), quick)
        XCTAssertNil(InlineTrackRules(SmartRules(extras: [.notFavorite: "true"])))
    }
}
