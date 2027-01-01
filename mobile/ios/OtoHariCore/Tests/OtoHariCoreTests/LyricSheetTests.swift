import XCTest
@testable import OtoHariCore
#if os(tvOS) || os(iOS)
@testable import OtoHariListening
#endif

final class LyricSheetTests: XCTestCase {
    func testNativeCuePartsRoundTripWithSeparatorsAndStopAtLineEnd() throws {
        let lines = try LyricLine.decoded(Data("""
            {"lines":[{"text":"Hé llo (hi)","start_seconds":1,"end_seconds":2,
              "cue_lines":[{"agent":0,"text":"Hé llo","words":[
                {"text":"Hé","start_seconds":1,"end_seconds":1.5},
                {"text":" ","start_seconds":1.5,"end_seconds":1.5},
                {"text":"llo","start_seconds":1.5,"end_seconds":2}]},
                {"agent":1,"text":"(hi)","words":[{"text":"(hi)","start_seconds":2,"end_seconds":2.5}]}]},
              {"text":"Fallback","start_seconds":4,"end_seconds":5,
               "cue_lines":[{"text":"Fallback","words":[{"text":"Fallback","start_seconds":4,"end_seconds":3}]}]}]}
            """.utf8))
        let cached = try JSONDecoder().decode([LyricLine].self, from: JSONEncoder().encode(lines))
        let rows = cached.lyricSheet()
        XCTAssertEqual(rows[0].phrases.map(\.text).joined(), "Hé llo (hi)")
        XCTAssertTrue(rows[1].phrases.isEmpty)
        let timeline = LyricTimeline(rows)
        XCTAssertEqual(timeline.syncLabel, .wordSynced)
        XCTAssertEqual(timeline.frame(at: 1.5, rate: 1).word, 2)
        XCTAssertEqual(timeline.frame(at: 2.01, rate: 1).word, 4)
        XCTAssertNil(timeline.frame(at: 2.5, rate: 1).current)
        XCTAssertEqual(timeline.frame(at: 4.25, rate: 1).current, 1)
        XCTAssertNil(timeline.frame(at: 5, rate: 1).current)
        let old = try JSONDecoder().decode([LyricLine].self, from: Data(#"[{"text":"Original","start":1}]"#.utf8))
        XCTAssertEqual(old.first?.start, 1)
    }

    func testSyncLabelRequiresRealWordChangesAndFallsBackToSuppliedLineTiming() {
        let line = LyricLine(text: "Alpha beta", start: 1)
        let enhanced = LyricLine(text: "<00:01.00>Alpha <00:01.50>beta<00:01.90>", start: 1)
        let rows = [enhanced, LyricLine(text: "Gamma delta", start: 2)].lyricSheet()
        let timeline = LyricTimeline(rows)
        XCTAssertEqual(timeline.syncLabel, .wordSynced)
        XCTAssertEqual(timeline.frame(at: 1.499, rate: 1).word, 0)
        XCTAssertEqual(timeline.frame(at: 1.5, rate: 1).word, 1)
        XCTAssertNil(timeline.frame(at: 1.9, rate: 1).word)
        XCTAssertEqual(timeline.frame(at: 2.2, rate: 1).current, 1)
        XCTAssertNil(timeline.frame(at: 2.2, rate: 1).word)
        #if os(iOS)
        XCTAssertEqual(karaokeLineState(for: rows[0], at: 1.499, fallbackWord: nil).activeWord, 0)
        XCTAssertEqual(karaokeLineState(for: rows[0], at: 1.5, fallbackWord: nil).activeWord, 1)
        XCTAssertTrue(karaokeLineState(for: rows[1], at: 2.2, fallbackWord: nil).phases.isEmpty)
        #endif

        let regular = LyricTimeline([line].lyricSheet())
        XCTAssertEqual(regular.syncLabel, .lineSynced)
        XCTAssertEqual(regular.frame(at: 1.5, rate: 1).current, 0)
        XCTAssertNil(regular.frame(at: 1.5, rate: 1).word)
        for text in ["<00:01>Alpha beta<00:02>", "<00:01>Alpha <00:01>beta", "<00:02>Alpha <00:01>beta"] {
            XCTAssertEqual(LyricTimeline([LyricLine(text: text, start: 1)].lyricSheet()).syncLabel, .lineSynced)
        }
        let plain = LyricTimeline([LyricLine(text: line.text, start: nil)].lyricSheet())
        XCTAssertEqual(plain.syncLabel, .plainLyrics)
        XCTAssertNil(plain.frame(at: 1.5, rate: 1).current)
    }

    func testBrowseUsesTimedRowsAndCannotSeekPastAnEarlierEndingEdition() {
        let rows = [LyricLine(text: "translation", start: nil), LyricLine(text: "late", start: 12),
                    LyricLine(text: "first", start: 2.5), LyricLine(text: "second", start: 5.6)].lyricSheet()
        let clock = LyricTimeline(rows)
        XCTAssertEqual(clock.browseIndex(at: 0), 2)
        XCTAssertEqual(clock.browseIndex(at: 5.7), 3)
        XCTAssertEqual(clock.browseIndex(at: 2.5), 2)
        XCTAssertNil(LyricTimeline(Array(rows.prefix(1))).browseIndex(at: 0))
        XCTAssertNil(rows[0].seekTarget(duration: 12))
        XCTAssertNil(rows[1].seekTarget(duration: 12))
        XCTAssertNil(rows[1].seekTarget(duration: 11))
        XCTAssertEqual(rows[1].seekTarget(duration: 12.001), 12)
        XCTAssertEqual(rows[2].seekTarget(duration: 0), 2.5)
        XCTAssertEqual(AppLanguage.ja[.fullLyrics], "歌詞を全画面表示")
    }

    func testClockFollowsWordAndLineBoundariesAcrossChangesOfSpeedAndSeeks() {
        let timeline = LyricTimeline([LyricLine(text: "<00:01.120>two <00:01.200>words<00:01.280>", start: 1),
                                     LyricLine(text: "line", start: 1.4)].lyricSheet())
        let intro = timeline.frame(at: 0.9, rate: 2)
        XCTAssertNil(intro.current)
        XCTAssertEqual(intro.next, 0)
        XCTAssertEqual(intro.waitMs, 50)
        XCTAssertEqual(timeline.frame(at: 1, rate: 1).waitMs, 120)
        XCTAssertEqual(timeline.frame(at: 1.12, rate: 2).waitMs, 40)
        XCTAssertEqual(timeline.frame(at: 1.2, rate: 0.5).waitMs, 160)
        XCTAssertEqual(timeline.frame(at: 1.2, rate: 0.5).word, 1)
        XCTAssertEqual(timeline.frame(at: 1.279, rate: 1).waitMs, 16)
        XCTAssertNil(timeline.frame(at: 1.28, rate: 1).word)
        XCTAssertEqual(timeline.frame(at: 1.28, rate: 1).waitMs, 120)
        XCTAssertNil(timeline.frame(at: 1.5, rate: 1).next)
        XCTAssertEqual(timeline.frame(at: 1.13, rate: 1).word, 0)
        XCTAssertEqual(timeline.frame(at: 1.15, rate: 0).waitMs, 200)
        XCTAssertEqual(timeline.frame(at: 1.15, rate: .nan).waitMs, 200)
    }

    func testTimelineIntroTranslationTiedCuesAndReverseSeek() {
        let timeline = LyricTimeline([LyricLine(text: "later", start: 6), LyricLine(text: "first", start: 1),
                                      LyricLine(text: "note", start: nil), LyricLine(text: "echo", start: 1)].lyricSheet())
        XCTAssertNil(timeline.at(0.9).current)
        XCTAssertEqual(timeline.at(0.9).next, 1)
        XCTAssertEqual(timeline.at(1).current, 3)
        XCTAssertEqual(timeline.at(1).next, 0)
        XCTAssertEqual(timeline.at(6.1).current, 0)
        XCTAssertNil(timeline.at(6.1).next)
        XCTAssertEqual(timeline.at(5.999).current, 3)
        XCTAssertFalse(LyricTimeline([LyricLine(text: "note", start: nil)].lyricSheet()).timed)
    }

    func testAbsoluteTimesStopAtNextTimedLineOrEmptyStamp() {
        let sheet = [LyricLine(text: "🎵 <00:02.5>one <00:02.55>two", start: 2), LyricLine(text: "translation", start: nil),
                     LyricLine(text: "<00:03.100>三<00:04>", start: 3), LyricLine(text: "<00:05>", start: 5)].lyricSheet()
        XCTAssertEqual(sheet.map(\.text), ["🎵 one two", "translation", "三"])
        let words = sheet[0].phrases
        XCTAssertTrue(words[0].active(at: 2.499))
        XCTAssertFalse(words[0].active(at: 2.5))
        XCTAssertTrue(words[1].active(at: 2.5))
        XCTAssertTrue(words[2].active(at: 2.999))
        XCTAssertFalse(words[2].active(at: 3))
        XCTAssertFalse(sheet[2].phrases[0].active(at: 4))
    }

    func testWordOnlyTimestampsCanDriveFollowingAndSeeking() {
        let rows = [LyricLine(text: "<00:01.2>One <00:01.5>two", start: nil),
                    LyricLine(text: "<00:03>Three", start: nil),
                    LyricLine(text: "<00:07>bad<00:06>order", start: nil)].lyricSheet()
        let clock = LyricTimeline(rows)
        XCTAssertNil(clock.frame(at: 1.199, rate: 1).current)
        XCTAssertEqual(rows[0].seekTarget(duration: 5), 1.2)
        XCTAssertEqual(clock.frame(at: 1.2, rate: 1).word, 0)
        XCTAssertEqual(clock.frame(at: 1.5, rate: 1).word, 1)
        XCTAssertEqual(rows[0].phrases.last?.end, 3)
        XCTAssertEqual(clock.frame(at: 3, rate: 1).current, 1)
        XCTAssertNil(rows[2].start)
    }

    func testMalformedStampsKeepTextButNeverHighlightAcrossLines() {
        let rows = [LyricLine(text: "<00:04>A<00:03>B", start: 2), LyricLine(text: "C<00:09>D", start: 5),
                    LyricLine(text: "E <00:72>F", start: 8)].lyricSheet()
        XCTAssertEqual(rows.map(\.text), ["AB", "CD", "E <00:72>F"])
        XCTAssertTrue(rows.allSatisfy { $0.phrases.isEmpty })
    }

    #if os(tvOS) || os(iOS)
    func testKaraokeWordPhaseAndProgressInterpolation() {
        let rows = [
            LyricLine(text: "<00:01.000>One <00:02.000>two <00:03.000>three<00:04.000>", start: 1.0),
            LyricLine(text: "Line only", start: 5.0),
            LyricLine(text: "<00:06.000>Final", start: 6.0)
        ].lyricSheet()

        let beforeStart = karaokeLineState(for: rows[0], at: 0.9, fallbackWord: nil)
        XCTAssertEqual(beforeStart.phases, [.upcoming, .upcoming, .upcoming])
        XCTAssertFalse(beforeStart.completed)

        let midSecond = karaokeLineState(for: rows[0], at: 2.5, fallbackWord: 1)
        XCTAssertFalse(midSecond.completed)
        XCTAssertEqual(midSecond.activeWord, 1)
        XCTAssertEqual(midSecond.phases.count, 3)
        XCTAssertEqual(midSecond.phases[0], .past)
        if case .current(let progress) = midSecond.phases[1] {
            XCTAssertEqual(progress, 0.5, accuracy: 0.001)
        } else {
            XCTFail("Expected current phase for word 1")
        }
        XCTAssertEqual(midSecond.phases[2], .upcoming)

        let afterLast = karaokeLineState(for: rows[0], at: 4.2, fallbackWord: nil)
        XCTAssertEqual(afterLast.phases, [.past, .past, .past])
        XCTAssertTrue(afterLast.completed)

        let lineTimed = karaokeLineState(for: rows[1], at: 5.2, fallbackWord: nil)
        XCTAssertTrue(lineTimed.phases.isEmpty)

        let unbounded = karaokeLineState(for: rows[2], at: 6.225, fallbackWord: 0)
        if case .current(let progress) = unbounded.phases.first {
            XCTAssertEqual(progress, 0.5, accuracy: 0.01)
        } else {
            XCTFail("Expected smooth bounded progress for final phrase")
        }
    }
    #endif
}
