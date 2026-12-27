import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class PlayerGridTests: XCTestCase {
    func testStudioUsesEditableSharedTilesAndOneUndoStep() throws {
        for wide in [false, true] {
            let grid = PlayerGrid.studio(wide: wide)
            XCTAssertFalse(grid.needsToggle)
            XCTAssertEqual(grid.transportKeys.count, 3)
            let next = grid.skin(material: .graphite, keys: .gold, text: .engraved)
            XCTAssertEqual(next, PlayerGrid.decode(try next.encode()))
            XCTAssertTrue(next.transportKeys.allSatisfy { $0.buttonFinish == .gold })
            XCTAssertEqual(next.item(.artwork)?.finishLinked, true)
            XCTAssertEqual(grid.item(.more), next.item(.more))
            var history = GridHistory(grid)
            history.edit(next)
            history.undo()
            XCTAssertEqual(grid, history.grid)
        }
    }

    func testEditedPortraitRetainsGridBarAndHeaderAfterSaving() throws {
        let starter = LayoutTarget.phonePortrait.playerGrid([:], bar: TimelineOptions())
        let edited = try XCTUnwrap(starter.removing(.rating))
        let saved = try XCTUnwrap(PlayerGrid.decode(edited.encode()))
        let live = LayoutTarget.phonePortrait.playerGrid([.phonePortrait: saved], bar: TimelineOptions())
        XCTAssertEqual(live, edited)
        XCTAssertEqual(live.tiles, starter.tiles.filter { $0.field != .rating })
        for grid in [starter, edited, live] {
            let bar = try XCTUnwrap(grid.item(.timeline))
            XCTAssertTrue(bar.phoneTimesBelow)
            XCTAssertTrue(grid.overlayHeader)
            XCTAssertEqual(grid.minimumPlayerHeight, 480)
            XCTAssertTrue(try XCTUnwrap(grid.item(.artwork)).phoneCoverFade)
            XCTAssertEqual(grid.item(.more)?.phoneGlyph(), "ellipsis_vertical")
            XCTAssertEqual(grid.item(.toggle)?.phoneGlyph(playing: false), "play_filled")
            XCTAssertEqual(grid.item(.previous)?.phoneGlyph(), "skip_back")
            XCTAssertFalse(grid.needsQueueShortcut)
        }
        XCTAssertTrue(try XCTUnwrap(live.removing(.queue)).needsQueueShortcut)
        let landscape = PlayerGrid.starter(wide: true)
        XCTAssertFalse(landscape.needsQueueShortcut)
        XCTAssertEqual(landscape.minimumPlayerHeight, 320)
        XCTAssertFalse(try XCTUnwrap(landscape.item(.timeline)).phoneTimesBelow)
        XCTAssertFalse(try XCTUnwrap(landscape.item(.artwork)).phoneCoverFade)
        var bar = try XCTUnwrap(live.item(.timeline))
        bar.timeline.seekStyle = .waveform
        XCTAssertTrue(bar.phoneTimesBelow)
        bar.rotary = true
        XCTAssertFalse(bar.phoneTimesBelow)
        bar.rotary = false
        bar.timeline.seekStyle = .fader
        XCTAssertFalse(bar.phoneTimesBelow)
    }

    func testFullDeckHousingLeavesTransportAndQueueClear() throws {
        for preset in MediaPreset.allCases {
            for wide in [false, true] {
                let grid = PlayerGrid.deck(wide: wide, preset: preset)
                if preset == .turntable {
                    XCTAssertNil(grid.deckWindow)
                    continue
                }
                let window = try XCTUnwrap(grid.deckWindow, preset.rawValue)
                let toggle = try XCTUnwrap(grid.item(.toggle))
                XCTAssertTrue(window.bottom <= toggle.y || window.right <= toggle.x)
                if wide { XCTAssertLessThanOrEqual(window.right, try XCTUnwrap(grid.item(.queuePanel)).x) }
                XCTAssertEqual(window.vertical, grid.item(.artwork)?.artwork.vertical)
                XCTAssertEqual(window.cropped, preset != .halo)
            }
        }
    }

    func testCaptionMenuFieldsMatchRenderedTokensAndRoundTrip() throws {
        let tokens = PlayerCaptionField.allCases
        XCTAssertEqual(tokens.map(\.rawValue), ["{title}", "{artist}", "{album}", "{position}", "{count}",
                                               "{elapsed}", "{duration}", "{remaining}"])
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(tokens.map { language[$0.label] }.filter { !$0.isEmpty }).count, tokens.count)
        }
        let raw = #"{"format":"droppedneedle-player-layout","version":3,"sections":[{"id":"player-text","title":"","preview":true,"grid":{"x":0,"y":0,"w":24,"h":4}}]}"#
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        var tile = try XCTUnwrap(grid.item(.text))
        tile.template = tokens.map(\.rawValue).joined(separator: "\n") + " {unknown}"
        let edited = try XCTUnwrap(grid.putting(tile))
        XCTAssertEqual(try PlayerGrid.decode(edited.encode())?.item(.text)?.template, tile.template)
        XCTAssertEqual(tile.caption(title: "{duration}", artist: "Mira", album: "Night Signals", index: 1, count: 12,
                                    position: 84, duration: 222, moreUnknown: true),
                       "{duration}\nMira\nNight Signals\n2\n12+\n1:24\n3:42\n2:18 {unknown}")
    }

    func testCaptionInsertionReplacesSelectionAndRestoresUTF16Caret() throws {
        let original = "🌗\nOld · Artist"
        let selected = NSRange(location: 3, length: 3)
        let first = try XCTUnwrap(PlayerCaptionField.title.inserting(in: original, replacing: selected))
        XCTAssertEqual(first.text, "🌗\n{title} · Artist")
        XCTAssertEqual(first.caret, 10)
        let next = try XCTUnwrap(PlayerCaptionField.elapsed.inserting(in: first.text, replacing: NSRange(location: first.caret, length: 0)))
        XCTAssertEqual(next.text, "🌗\n{title}{elapsed} · Artist")
        XCTAssertEqual(next.caret, 19)
        XCTAssertEqual(PlayerCaptionField.album.inserting(in: original)?.text, original + "{album}")
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: original, replacing: NSRange(location: 1, length: 0)))
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: original, replacing: NSRange(location: 0, length: 1)))
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: "e\u{301}", replacing: NSRange(location: 1, length: 0)))
        XCTAssertEqual(PlayerCaptionField.title.inserting(in: original, replacing: NSRange(location: 0, length: 2))?.text,
                       "{title}\nOld · Artist")
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: original, replacing: NSRange(location: NSNotFound, length: 0)))
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: original, replacing: NSRange(location: 1, length: Int.max)))
    }

    func testCaptionLimitCountsUTF16AfterReplacementAndRejectsWholeToken() throws {
        let base = String(repeating: "🎶", count: 252)
        let exact = try XCTUnwrap(PlayerCaptionField.artist.inserting(in: base))
        XCTAssertEqual(exact.text.utf16.count, 512)
        XCTAssertEqual(exact.caret, 512)
        XCTAssertNil(PlayerCaptionField.artist.inserting(in: base + "x"))
        XCTAssertNil(PlayerCaptionField.remaining.inserting(in: exact.text, replacing: NSRange(location: 504, length: 8)))
        XCTAssertEqual(PlayerCaptionField.artist.inserting(in: base + "12345678", replacing: NSRange(location: 504, length: 8))?.text, exact.text)
    }

    func testRepeatedTextKeepsItsIdentityAndRendersAllShippingTimeTokens() throws {
        let raw = """
{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-text-12","title":"","preview":true,"grid":{"x":0,"y":0,"w":15,"h":4},"maxLines":0,"reserveLines":true,"template":"{title} {elapsed}/{duration} −{remaining} {unknown}"},
{"id":"player-text","title":"","preview":true,"grid":{"x":15,"y":0,"w":15,"h":4}},
{"id":"player-text-2","title":"","preview":true,"grid":{"x":0,"y":4,"w":15,"h":4},"template":"{position}/{count}"}]}
"""
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        var top = try XCTUnwrap(grid.item(id: "player-text-12"))
        XCTAssertEqual(top.caption(title: "{duration}", artist: "B", album: "C", index: 1, count: 4, position: 84, duration: 222),
                       "{duration} 1:24/3:42 −2:18 {unknown}")
        XCTAssertEqual(top.caption(title: "A", artist: "B", album: "C", index: 1, count: 4), "A 0:00/–:–– −–:–– {unknown}")
        XCTAssertEqual(grid.item(id: "player-text")?.caption(title: "A", artist: "B", album: "C", index: 1, count: 4), "A · B")
        XCTAssertEqual(top.maxLines, 0)
        XCTAssertEqual(grid.item(id: "player-text")?.maxLines, 0)
        var invalid = top
        for limit in [-1, 9] {
            invalid.maxLines = limit
            XCTAssertNil(grid.putting(invalid))
        }
        XCTAssertEqual(grid.free(.text)?.id, "player-text-3")
        XCTAssertNil(grid.adding(top))
        top.x = 15
        let swapped = try XCTUnwrap(grid.placing(top))
        XCTAssertEqual(swapped.item(id: "player-text")?.x, 0)
        XCTAssertEqual(swapped.item(id: top.id)?.x, 15)
        let gap = try XCTUnwrap(swapped.removing(id: "player-text-2"))
        var next = try XCTUnwrap(gap.suggestedItem(.text))
        XCTAssertEqual(next.id, "player-text-2")
        next.template = "new"
        let saved = try XCTUnwrap(gap.adding(next))
        XCTAssertEqual(saved.item(id: next.id)?.template, "new")
        XCTAssertEqual(saved.item(id: top.id)?.template, top.template)
        XCTAssertEqual(saved, try PlayerGrid.decode(saved.encode()))
        XCTAssertEqual(saved, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(saved))))
        for bad in ["player-text-2", "player-text-0", "player-text-1", "player-text-02", "player-text-", "player-text-２", "player-title-3"] {
            XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: top.id, with: bad).utf8)), bad)
        }
    }

    func testShippingPlayerOptionsSurviveGroupedControlsDraftsAndQR() throws {
        let raw = """
{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":20,"h":20},"artworkStyle":"turntable","deckDesign":"listening-room","armDesign":"listening-room"},
{"id":"player-track","title":"","preview":true,"grid":{"x":20,"y":0,"w":10,"h":20},"textOrientation":"vertical","maxLines":3,"reserveLines":true},
{"id":"player-timeline","title":"","preview":true,"grid":{"x":0,"y":20,"w":30,"h":6},"controlColorMode":"custom","controlFaceColor":"#aBcD12","controlIndicatorColor":"#ffeedd"},
{"id":"player-transport","title":"","preview":true,"grid":{"x":0,"y":26,"w":20,"h":8},"buttonHaptics":"firm"},
{"id":"player-volume","title":"","preview":true,"grid":{"x":20,"y":26,"w":10,"h":8},"controlColorMode":"theme","rotary":true,"buttonHaptics":"off"}]}
"""
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        let art = try XCTUnwrap(grid.item(.artwork)).artwork
        XCTAssertEqual(art.deckDesign, "listening-room")
        XCTAssertEqual(art.armDesign, "listening-room")
        let title = try XCTUnwrap(grid.displayTiles.first { $0.field == .title }).appearance
        XCTAssertEqual(title.textOrientation, "vertical")
        XCTAssertEqual(title.reserveLines, true)
        XCTAssertEqual(grid.displayTiles.first { $0.field == .toggle }?.appearance.buttonHaptics, "firm")
        XCTAssertEqual(grid.item(.volume)?.appearance.buttonHaptics, "off")
        var bar = try XCTUnwrap(grid.item(.timeline))
        XCTAssertEqual(bar.appearance.controlFaceColor, "#aBcD12")
        XCTAssertEqual(bar.appearance.controlIndicatorColor, "#ffeedd")
        XCTAssertEqual(bar.appearance.controlColorMode, "custom")
        XCTAssertEqual(grid, try PlayerGrid.decode(grid.encode()))
        XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
        bar.appearance.textOrientation = "vertical"
        XCTAssertNil(grid.putting(bar))
        for bad in ["vertical", "firm", "#aBcD12", "#ffeedd", "listening-room", "custom", "reserveLines", "buttonHaptics"] {
            XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: bad, with: "invalid").utf8)), bad)
        }
    }

    func testPlayerClockKeepsTheSelectedFormatAcrossTicksAndLayoutChanges() {
        let formatter = DateFormatter()
        formatter.locale = .autoupdatingCurrent
        for offset in [0, 1, 3600] {
            let date = Date(timeIntervalSince1970: Double(offset))
            for seconds in [true, false] {
                formatter.dateFormat = seconds ? "HH:mm:ss" : "HH:mm"
                XCTAssertEqual(ClockFormat.twentyFour.clockLabel(date, seconds: seconds), formatter.string(from: date))
                formatter.dateFormat = seconds ? "h:mm:ss a" : "h:mm a"
                XCTAssertEqual(ClockFormat.twelve.clockLabel(date, seconds: seconds), formatter.string(from: date))
                XCTAssertEqual(ClockFormat.system.clockLabel(date, seconds: seconds),
                               date.formatted(date: .omitted, time: seconds ? .standard : .shortened))
            }
        }
    }

    func testFullWideLayoutCanMakeRoomAndUndoBothChangesTogether() throws {
        let base = PlayerGrid.starter(wide: true)
        let tile = try XCTUnwrap(base.suggestedItem(.clock))
        XCTAssertNil(base.free(.clock))
        XCTAssertNil(base.placing(tile))
        let next = try XCTUnwrap(base.adding(tile))
        XCTAssertEqual(next.item(.queuePanel)?.h, 22)
        XCTAssertEqual(base.item(.queuePanel)?.h, 28)
        var history = GridHistory(base)
        history.edit(next)
        history.undo()
        XCTAssertEqual(history.grid, base)
        var invalid = tile
        invalid.y = 10
        XCTAssertNil(base.adding(invalid))
        invalid = tile
        invalid.x = 14
        XCTAssertNil(base.adding(invalid))
        XCTAssertNil(base.suggestedItem(.transport))
        let extra = try XCTUnwrap(next.suggestedItem(.favorite))
        XCTAssertTrue(next.accepts(extra))
        XCTAssertEqual(next.item(.queuePanel), next.adding(extra)?.item(.queuePanel))
    }

    func testEditorStartsWithThePlayingBarUnlessTheLayoutOwnsIt() {
        let bar = TimelineOptions(seekStyle: .animated, showElapsed: false, showDuration: true, showRemaining: true)
        for target in LayoutTarget.allCases {
            for options in [TimelineOptions(), bar] {
                XCTAssertEqual(target.playerGrid([:], bar: options),
                               PlayerGrid.defaultGrid(for: target, grids: [:], bar: options), target.title)
            }
            XCTAssertEqual(target.playerGrid([:], bar: bar).item(.timeline)?.timeline, bar)
            let saved = PlayerGrid.starter(wide: target.wide)
            XCTAssertEqual(target.playerGrid([target: saved], bar: bar), saved)
            if let fallback = target.fallback {
                XCTAssertEqual(target.playerGrid([fallback: saved], bar: bar), saved)
            }
        }
    }

    func testQueueShortcutAndDownloadPreserveDialSizingAcrossEdits() throws {
        let raw = """
{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-up-next","title":"","preview":false,"grid":{"x":0,"y":0,"w":10,"h":5},"buttonStyle":"deck"},
{"id":"player-download","title":"","preview":true,"grid":{"x":10,"y":0,"w":5,"h":5},"iconSize":64},
{"id":"player-volume","title":"","preview":true,"grid":{"x":0,"y":6,"w":10,"h":9},"rotary":true,"iconMode":"fill","knobSize":12},
{"id":"player-seek","title":"","preview":true,"grid":{"x":11,"y":6,"w":10,"h":9},"rotary":false,"iconMode":"fixed","knobSize":512}]}
"""
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        var queue = try XCTUnwrap(grid.item(.upNext))
        XCTAssertFalse(queue.preview)
        XCTAssertEqual(queue.buttonStyle, .deck)
        XCTAssertEqual(grid.item(.download)?.iconSize, 64)
        var volume = try XCTUnwrap(grid.item(.volume))
        XCTAssertEqual(volume.appearance.iconMode, "fill")
        XCTAssertEqual(grid.item(.seek)?.appearance.iconMode, "fixed")
        XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
        XCTAssertEqual(grid, PlayerLayoutCode.readScan(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
        XCTAssertNil(PlayerLayoutCode.readScan(raw))
        XCTAssertNil(PlayerLayoutCode.readScan("https://example.invalid/approve"))
        XCTAssertNil(PlayerLayoutCode.readScan("OTOHARI1:" + String(repeating: "A", count: 1200)))
        queue.preview = true
        let expanded = try XCTUnwrap(grid.putting(queue))
        XCTAssertEqual(expanded, try PlayerGrid.decode(expanded.encode()))
        XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "player-up-next", with: "player-queue").utf8)))
        XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "fill", with: "stretch").utf8)))
        volume.appearance.buttonColor = "#778899"
        XCTAssertNil(grid.putting(volume))
    }

    func testMaterialLinkIsInferredFromExistingFieldsAndOnlyForHardware() throws {
        let grid = PlayerGrid.record(wide: false, halo: false)
        var art = try XCTUnwrap(grid.item(.artwork))
        art.artwork.finish = "silver"
        art.playerFinish = .walnut
        XCTAssertFalse(art.finishLinked)
        art.extendFinish(true)
        XCTAssertTrue(art.finishLinked)
        XCTAssertEqual(art.playerFinish, .silver)
        let data = try XCTUnwrap(grid.putting(art)).encode()
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("extendFinish"))
        var saved = try XCTUnwrap(PlayerGrid.decode(data)?.item(.artwork))
        XCTAssertTrue(saved.finishLinked)
        saved.setBackground(.graphite)
        XCTAssertEqual(saved.artwork.finish, "graphite")
        saved.setArtworkFinish("walnut")
        XCTAssertEqual(saved.playerFinish, .walnut)
        saved.setArtworkFinish("theme")
        XCTAssertEqual(saved.playerFinish, .theme)
        saved = art
        saved.setBackground(.frosted)
        XCTAssertEqual(saved.artwork.finish, "silver")
        saved = art
        saved.setArtworkFinish("berry")
        XCTAssertFalse(saved.finishLinked)
        XCTAssertEqual(saved.playerFinish, .silver)
        saved.extendFinish(true)
        XCTAssertEqual(saved, art)
        saved.extendFinish(false)
        XCTAssertEqual(saved.playerFinish, .theme)
        XCTAssertEqual(saved.artwork.finish, "silver")
        saved.artwork.style = "cover"
        XCTAssertNil(saved.extendMaterial)
    }

    func testVisualsInheritDeckKeysUnlessExplicitAndRotaryHidesInactiveFader() throws {
        let raw = """
        {"format":"droppedneedle-player-layout","version":3,"sections":[
        {"id":"player-levels","title":"","preview":true,"grid":{"x":0,"y":0,"w":5,"h":5},"buttonStyle":"outline"},
        {"id":"player-seek","title":"","preview":true,"grid":{"x":0,"y":6,"w":30,"h":5},"seekStyle":"fader","rotary":true,"knobSize":512,"showRemaining":true},
        {"id":"player-volume","title":"","preview":true,"grid":{"x":0,"y":12,"w":30,"h":5},"rotary":false}]}
        """
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        var key = try XCTUnwrap(grid.item(.levels))
        var art = GridArtwork()
        art.style = "cd"
        art.cd = "portable"
        art.behind = true
        XCTAssertEqual(key.keyStyle(art), .outline)
        key.buttonStyle = nil
        XCTAssertEqual(key.keyStyle(art), .recessed)
        art.behind = false
        XCTAssertNil(key.keyStyle(art))
        let dial = try XCTUnwrap(grid.item(.seek))
        XCTAssertFalse(dial.showsFader)
        XCTAssertEqual(dial.timeline.style, .fader)
        XCTAssertEqual(grid.item(.volume)?.rotary, false)
        for style in SeekStyle.allCases {
            var next = dial
            next.setSeekStyle(style)
            XCTAssertEqual(next.rotary, false)
            XCTAssertEqual(next.diameter, 512)
            XCTAssertTrue(next.timeline.remaining)
            XCTAssertEqual(next.showsFader, style == .fader)
            let layout = try XCTUnwrap(grid.putting(next))
            XCTAssertEqual(layout, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(layout))))
        }
    }

    func testGroupedKeysKeepTheirGridAndFinishThroughJSONAndQR() throws {
        let raw = """
{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":40},"artworkStyle":"cassette","artworkFinish":"berry","artworkBehind":true},
{"id":"player-track","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":7},"textSize":"small","vAlign":"end"},
{"id":"player-timeline","title":"","preview":true,"grid":{"x":0,"y":20,"w":30,"h":5},"seekStyle":"fader","faderOpacity":0},
{"id":"player-transport","title":"","preview":true,"grid":{"x":1,"y":27,"w":28,"h":6},"buttonColor":"#247976","buttonIconColor":"#fff2d9","buttonStyle":"piano","buttonOrientation":"vertical","iconMode":"fill","icon":"play"},
{"id":"player-modes","title":"","preview":true,"grid":{"x":0,"y":34,"w":30,"h":6},"buttonStyle":"glass"}]}
"""
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        XCTAssertEqual(grid.tiles.count, 5)
        XCTAssertFalse(grid.needsToggle)
        let toggle = try XCTUnwrap(grid.displayTiles.first { $0.field == .toggle })
        XCTAssertEqual(toggle.x, 10)
        XCTAssertEqual(toggle.appearance.buttonColor, "#247976")
        XCTAssertEqual(grid.item(.timeline)?.appearance.faderOpacity, 0)
        XCTAssertEqual(grid.item(.artwork)?.artwork.finish, "berry")
        XCTAssertNil(grid.free(.toggle))
        XCTAssertEqual(grid.tiles, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid)))?.tiles)
        for (key, invalid) in [("#247976", "red"), ("berry", "unknown"), ("Opacity\":0", "Opacity\":101"),
                               ("player-modes", "player-next"), ("droppedneedle-player-layout", "otohari-layout-variants")] {
            XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: key, with: invalid).utf8)))
        }
    }

    func testPlayerTargetsUseWindowAndFallbackWithoutCopying() {
        XCTAssertEqual(LayoutTarget.automatic(width: 400, height: 800, television: true), .tv)
        XCTAssertEqual(LayoutTarget.automatic(width: 420, height: 900, television: false), .phonePortrait)
        XCTAssertEqual(LayoutTarget.automatic(width: 540, height: 300, television: false), .phoneLandscape)
        XCTAssertEqual(LayoutTarget.automatic(width: 834, height: 1112, television: false), .tabletPortrait)
        XCTAssertEqual(LayoutTarget.automatic(width: 900, height: 600, television: false), .tabletLandscape)
        var grids = [LayoutTarget.phonePortrait: PlayerGrid.starter(wide: false)]
        XCTAssertNil(LayoutTarget.tv.resolve(grids))
        XCTAssertEqual(LayoutTarget.tabletPortrait.source(in: grids), .phonePortrait)
        grids[.phoneLandscape] = .starter(wide: true)
        XCTAssertEqual(LayoutTarget.tabletLandscape.source(in: grids), .phoneLandscape)
        XCTAssertEqual(LayoutTarget.tv.source(in: grids), .phoneLandscape)
        grids[.tv] = .starter(wide: true, focus: true)
        XCTAssertEqual(LayoutTarget.tv.source(in: grids), .tv)
        XCTAssertEqual(LayoutTarget.phonePortrait.suffix, ".player")
        XCTAssertEqual(LayoutTarget.phoneLandscape.suffix, ".player-wide")
        XCTAssertEqual(Set(LayoutTarget.allCases.map(\.suffix)).count, 5)
        XCTAssertNil(LayoutTarget(rawValue: "future"))
    }

    func testEveryMechanismHasPlayablePhoneAndTvLayoutsWithPortableStyling() throws {
        for wide in [false, true] {
            var designs = [GridArtwork]()
            for preset in MediaPreset.allCases {
                let grid = PlayerGrid.deck(wide: wide, preset: preset)
                let art = try XCTUnwrap(grid.item(.artwork)?.artwork)
                XCTAssertEqual(art.hasTransport, art.style != "turntable")
                XCTAssertFalse(grid.needsToggle)
                XCTAssertNotNil(grid.item(.lyrics)?.keyStyle(art))
                XCTAssertEqual(grid.item(.title)?.infoStyle != nil, art.style != "cassette")
                XCTAssertEqual(grid.item(.artist) != nil, art.style != "cassette")
                XCTAssertEqual(grid.item(.queuePanel) != nil, wide)
                XCTAssertEqual(grid.item(.volume)?.rotary, wide || preset == .turntable || preset == .cassette)
                XCTAssertEqual(grid.item(.artwork)?.h, preset == .turntable ? (wide ? 21 : 22) : 40)
                XCTAssertEqual(grid.item(.artwork)?.w, preset == .turntable && wide ? 13 : 30)
                XCTAssertEqual(art.behind, true)
                for field: PlayerField in [.previous, .toggle, .next] {
                    XCTAssertNotNil(grid.item(field)?.buttonStyle)
                }
                XCTAssertEqual(try PlayerGrid.decode(grid.encode()), grid)
                var invalid = try XCTUnwrap(grid.item(.repeatMode))
                invalid.infoStyle = .label
                XCTAssertNil(grid.putting(invalid))
                XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
                if !designs.contains(art) { designs.append(art) }
            }
            XCTAssertEqual(designs.count, 9)
        }
    }

    func testHardwarePresetsRestoreMechanismSpecificPositionsAndControls() throws {
        let pocket = PlayerGrid.deck(wide: false, preset: .portable)
        let play = try XCTUnwrap(pocket.item(.toggle))
        XCTAssertEqual([play.x, play.y, play.w, play.h], [23, 5, 6, 6])
        XCTAssertEqual(play.buttonLabel, "PLAY / PAUSE")
        XCTAssertEqual(play.buttonStyle, .piano)
        XCTAssertEqual(play.appearance.buttonColor, "#c76722")
        XCTAssertEqual(pocket.item(.artwork)?.artwork.finish, "cobalt")
        let studio = PlayerGrid.deck(wide: false, preset: .studio)
        XCTAssertEqual(studio.item(.toggle)?.y, 31)
        XCTAssertEqual(studio.item(.toggle)?.buttonStyle, .keycap)
        XCTAssertEqual(studio.item(.timeline)?.timeline.showElapsed, false)
        XCTAssertEqual(studio.item(.elapsed)?.infoStyle, .display)
        let disc = PlayerGrid.deck(wide: false, preset: .disc)
        XCTAssertEqual(disc.item(.toggle)?.y, 23)
        XCTAssertEqual(disc.item(.toggle)?.buttonStyle, .recessed)
        XCTAssertEqual(disc.item(.timeline)?.timeline, TimelineOptions(seekStyle: .lcd, showElapsed: true, showDuration: true))
        let wide = PlayerGrid.deck(wide: true, preset: .cassette)
        XCTAssertEqual(wide.item(.volume)?.x, 16)
        XCTAssertEqual(wide.item(.queuePanel)?.x, 18)
        for halo in [false, true] {
            let original = PlayerGrid.deck(wide: false, preset: halo ? .halo : .turntable)
            XCTAssertNotEqual(original, PlayerGrid.record(wide: false, halo: halo))
            XCTAssertEqual(original.item(.timeline)?.timeline.seekStyle, halo ? .fader : .glow)
        }
    }

    func testRecordControlsCanOverlayOnlyTheBackdropAndPreserveOverrides() throws {
        for wide in [false, true] {
            for halo in [false, true] {
                let grid = PlayerGrid.record(wide: wide, halo: halo)
                XCTAssertEqual(try PlayerGrid.decode(grid.encode()), grid)
                XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
                var art = try XCTUnwrap(grid.item(.artwork))
                var favorite = try XCTUnwrap(grid.item(.favorite))
                XCTAssertEqual(art.artwork.halo, halo)
                XCTAssertEqual(favorite.keyStyle(art.artwork), halo ? .glass : .push)
                XCTAssertFalse(grid.needsToggle)
                XCTAssertEqual(grid.item(.queuePanel) != nil, wide)
                XCTAssertNil(grid.putting(PlayerTile(.shuffle, favorite.x, favorite.y, favorite.w, favorite.h)))
                var invalid = favorite
                invalid.artwork = art.artwork
                XCTAssertNil(grid.putting(invalid))
                var front = art
                front.artwork.behind = false
                if !wide { XCTAssertNil(grid.putting(front)) }
                art.buttonStyle = .round
                XCTAssertNil(grid.putting(art))
                for style in DeckKeyStyle.allCases {
                    favorite.buttonStyle = style
                    favorite.buttonFinish = .bronze
                    let data = try XCTUnwrap(grid.putting(favorite)).encode()
                    let read = try XCTUnwrap(PlayerGrid.decode(data)?.item(.favorite))
                    XCTAssertEqual(favorite, read)
                    XCTAssertEqual(read.keyStyle(art.artwork), style)
                    let bad = String(decoding: data, as: UTF8.self).replacingOccurrences(of: "bronze", with: "unknown")
                    XCTAssertNil(PlayerGrid.decode(Data(bad.utf8)))
                }
            }
        }
    }


    func testLyricsDisplayTravelsWithItsButtonAndFallsBackWithoutUsableSpace() throws {
        for wide in [false, true] {
            let grid = PlayerGrid.starter(wide: wide)
            var button = try XCTUnwrap(grid.item(.lyrics))
            var title = try XCTUnwrap(grid.item(.title))
            XCTAssertNil(button.lyricsMode)
            for mode in [LyricsMode.sheet, .artwork] {
                button.lyricsMode = mode
                let next = try XCTUnwrap(grid.putting(button))
                XCTAssertEqual(next, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(next))))
                let raw = String(decoding: try next.encode(), as: UTF8.self)
                XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "\"" + mode.rawValue + "\"", with: "\"other\"").utf8)))
                title.lyricsMode = mode
                XCTAssertNil(grid.putting(title))
            }
        }
        XCTAssertTrue(LyricsMode.artwork.fits(width: 300, height: 180, television: false))
        XCTAssertTrue(LyricsMode.artwork.fits(width: 480, height: 400, television: true))
        XCTAssertFalse(LyricsMode.artwork.fits(width: 0, height: 0, television: false))
        XCTAssertFalse(LyricsMode.artwork.fits(width: 300, height: 140, television: false))
        XCTAssertFalse(LyricsMode.artwork.fits(width: 190, height: 400, television: true))
        XCTAssertFalse(LyricsMode.sheet.fits(width: 900, height: 900, television: true))
    }

    func testLayoutKeepsInactiveDesignsAndIndependentMotion() throws {
        let grid = PlayerGrid.starter(wide: false)
        var art = try XCTUnwrap(grid.item(.artwork))
        art.artwork.style = "cd"
        art.artwork.cassette = "portable"
        art.artwork.cd = "portable"
        art.artwork.orientation = "vertical"
        art.artwork.spin = false
        art.artwork.rpm = 33.5
        art.artwork.mediaLabel = "track"
        art.artwork.recordCoverage = "full"
        XCTAssertTrue(art.artwork.trackLabel && art.artwork.fullRecord)
        XCTAssertFalse(GridArtwork().trackLabel || GridArtwork().fullRecord)
        let changed = try XCTUnwrap(grid.putting(art))
        XCTAssertEqual(changed, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(changed))))
        var other = try XCTUnwrap(grid.item(.title))
        other.artwork = art.artwork
        XCTAssertNil(grid.putting(other))
        XCTAssertEqual(art.artwork.mode(nil), .portableCD)
        art.artwork.style = "cassette"
        XCTAssertEqual(art.artwork.mode(nil), .portable)
        let off = RecordSpeed.restore("off")
        XCTAssertEqual(art.artwork.effectiveSpeed(.normal).rpm, 0)
        art.artwork.spin = true
        XCTAssertEqual(art.artwork.effectiveSpeed(off).rpm, 33.5)
        art.artwork.rpm = nil
        XCTAssertEqual(art.artwork.effectiveSpeed(off).rpm, RecordSpeed.normal.rpm)
        XCTAssertEqual(GridArtwork().effectiveSpeed(off).rpm, 0)
    }

    func testLegacyDeckImportsValidateBeforeReplacingTheLayout() {
        let raw = #"{"format":"droppedneedle-player-layout","version":3,"sections":[{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":12,"h":12},"artworkStyle":"record","recordSpeed":"single"}]}"#
        func art(_ value: String) -> GridArtwork? {
            PlayerGrid.decode(Data(raw.replacingOccurrences(of: "single", with: value).utf8))?.item(.artwork)?.artwork
        }
        XCTAssertEqual(art("single")?.style, "turntable")
        XCTAssertEqual(art("single")?.rpm, 45)
        XCTAssertEqual(art("lp")?.rpm, RecordSpeed.normal.rpm)
        XCTAssertEqual(art("ludicrous")?.rpm, 180)
        for bad in ["180", "4", "46", #""30""#, #"45,"spinArtwork":1"#, #"45,"cdDesign":"future""#,
                    #"45,"mediaLabel":true"#, #"45,"mediaLabel":"other""#, #"45,"recordCoverage":1"#, #"45,"recordCoverage":"other""#] {
            XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: #""single""#, with: bad).utf8)))
        }
    }

    func testPortableDeckLayoutsFitAndLeaveRoomForTheQueue() throws {
        for wide in [true, false] {
            for disc in [true, false] {
                let grid = PlayerGrid.deck(wide: wide, disc: disc)
                let tile = try XCTUnwrap(grid.item(.artwork))
                XCTAssertEqual(tile.artwork.mode(tile.playerFinish), disc ? .portableCD : .portable)
                XCTAssertEqual(tile.artwork.vertical, !disc)
                XCTAssertNotNil(grid.item(wide ? .queuePanel : .queue))
                XCTAssertFalse(grid.needsToggle)
                XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
            }
        }
    }

    func testBackgroundFinishStaysWithTheArtwork() throws {
        let grid = PlayerGrid.starter(wide: false)
        var art = try XCTUnwrap(grid.item(.artwork))
        XCTAssertNil(art.playerFinish)
        var other = try XCTUnwrap(grid.tiles.first { $0.field != .artwork })
        for finish in PlayerFinish.allCases {
            art.playerFinish = finish
            let changed = try XCTUnwrap(grid.putting(art))
            XCTAssertEqual(changed, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(changed))))
            XCTAssertTrue(finish.palette?.readable != false)
            other.playerFinish = finish
            XCTAssertNil(grid.putting(other))
        }
        XCTAssertEqual(ArtworkScope.app, PlayerFinish.theme.scope(.app))
        XCTAssertEqual(ArtworkScope.frosted, PlayerFinish.frosted.scope(.off))
        XCTAssertEqual(ArtworkScope.off, PlayerFinish.walnut.scope(.frostedApp))
    }

    func testSeparateKeysFitBothOrientationsAndFitAShareCode() throws {
        for wide in [false, true] {
            let grid = PlayerGrid.separateKeys(wide: wide)
            XCTAssertTrue(grid.splitTransport)
            XCTAssertEqual(wide, grid.item(.queuePanel) != nil)
            XCTAssertEqual(!wide, grid.item(.queue) != nil)
            XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
        }
    }

    func testDedicatedKeysAndSeekRoundTripWithFallbackForIncompletePairs() throws {
        let raw = """
        {"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-play","title":"","preview":true,"grid":{"x":0,"y":0,"w":4,"h":5},"icon":"play"},
            {"id":"player-pause","title":"","preview":true,"grid":{"x":4,"y":0,"w":4,"h":5}},
            {"id":"player-track-radio","title":"","preview":true,"grid":{"x":8,"y":0,"w":4,"h":5}},
            {"id":"player-seek","title":"","preview":true,"grid":{"x":0,"y":5,"w":30,"h":3},"showDuration":false,"seekStyle":"fader"}]}
        """
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        XCTAssertTrue(grid.splitTransport)
        XCTAssertFalse(grid.usesWaveform)
        XCTAssertTrue(try XCTUnwrap(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "fader", with: "waveform").utf8))).usesWaveform)
        XCTAssertFalse(grid.needsToggle)
        XCTAssertTrue(try XCTUnwrap(grid.removing(.pause)).needsToggle)
        XCTAssertTrue(try XCTUnwrap(grid.removing(.play)).needsToggle)
        let combined = try XCTUnwrap(grid.putting(PlayerTile(.toggle, 12, 0, 4, 5)))
        XCTAssertFalse(combined.needsToggle)
        XCTAssertFalse(combined.splitTransport)
        XCTAssertEqual(grid.item(.seek)?.timeline, TimelineOptions(seekStyle: .fader, showDuration: false))
        XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
        XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "player-seek", with: "player-next").utf8)))
    }

    func testLayoutCodesMatchShippingRawDeflateAndRejectDamagedAndOversizedStreams() throws {
        let legacy = "OTOHARI1:Lcw7DoMwEADRu0y9FKBUe5UoBYo3iSUHW4uBIOS7R_lU0zzNwS37c6wowXMpFiazkKwradzNuzTueakIq_kc84QOwmzXGvM0o-eDGFD-usaaDOFXBaG4rdE2tPpiwt0__uCF9sL-3W1ofxIe6NDapb0B"
        XCTAssertEqual(28, PlayerLayoutCode.read(legacy)?.tiles.first?.w)
        for bad in [String(legacy.dropLast(3)), legacy + "AAAA", "OTOHARI1:!", "OTOHARI1:7cw7asNAGIXRrZi_Hhc2qWYrIYWIJo5AkcRobMcI7T3ksYpwTnObj7vF21w_uhY5-jovS-mnUvqxHJexe5R6HLvHfG2R4lbqOsxT5HOKtby2YZ7WyM9bDH3k-Kvb0MYSKX43R6RYarkN5R651WtJcanf_RafkU8pHj9398inpxTvkc_7_rIfAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgMN_8wU",
                    "OTOHARI1:" + String(repeating: "a", count: 1192)] {
            XCTAssertNil(PlayerLayoutCode.read(bad))
        }
        for wide in [false, true] {
            let grid = PlayerGrid.starter(wide: wide)
            let payload = try XCTUnwrap(PlayerLayoutCode.encode(grid))
            XCTAssertEqual(grid, PlayerLayoutCode.read(payload))
            XCTAssertEqual(grid, PlayerLayoutCode.read(String(decoding: try grid.encode(), as: UTF8.self)))
        }
    }

    func testAllPresetsRoundTripWithoutOverlappingAndCanBeEdited() throws {
        for wide in [true, false] {
            for focus in [true, false] {
                let grid = PlayerGrid.starter(wide: wide, focus: focus)
                XCTAssertEqual(grid, PlayerGrid.decode(try grid.encode()))
                var art = try XCTUnwrap(grid.item(.artwork))
                art.h += 1
                XCTAssertNil(grid.putting(art))
                art.x = .max
                XCTAssertNil(grid.putting(art))
                XCTAssertNil(grid.free(.artwork))
                let gap = try XCTUnwrap(grid.removing(.artwork))
                var tile = try XCTUnwrap(gap.free(.text))
                tile.template = "{artist} · {title} {position}/{count}"
                let updated = try XCTUnwrap(gap.putting(tile))
                XCTAssertEqual("{title} · Song 2/9", tile.caption(title: "Song", artist: "{title}", album: "Album", index: 1, count: 9))
                XCTAssertEqual(updated, PlayerGrid.decode(try updated.encode()))
                var history = GridHistory(grid)
                history.edit(gap)
                history.edit(updated)
                history.undo()
                XCTAssertEqual(history.grid, gap)
                history.redo()
                XCTAssertEqual(history.grid, updated)
                history.undo()
                history.edit(grid)
                XCTAssertFalse(history.canRedo)
            }
        }
    }

    func testExactEditorSwapIsOneUndoableMoveAndNeverOverwrites() throws {
        let grid = PlayerGrid.starter(wide: false)
        let title = try XCTUnwrap(grid.item(.title))
        var artist = try XCTUnwrap(grid.item(.artist))
        var drop = title
        drop.y = artist.y
        XCTAssertNil(grid.putting(drop))
        XCTAssertNil(grid.placing(drop.dragged(dx: 0, dy: -1, resize: false)))
        XCTAssertNil(grid.placing(drop.dragged(dx: -1, dy: 0, resize: true)))
        XCTAssertNil(grid.placing(PlayerTile(.download, drop.x, drop.y, drop.w, drop.h)))
        let swapped = try XCTUnwrap(grid.placing(drop))
        artist.y = title.y
        XCTAssertEqual(swapped.item(.artist), artist)
        XCTAssertEqual(swapped.item(.title), drop)
        XCTAssertEqual(swapped.tiles.map(\.field), grid.tiles.map(\.field))
        var history = GridHistory(grid)
        history.edit(swapped)
        history.undo()
        XCTAssertEqual(grid, history.grid)
        history.redo()
        XCTAssertEqual(swapped, history.grid)
    }

    func testDraggingStaysInsideCanvasAndCannotOverwriteAnotherTile() throws {
        let grid = PlayerGrid.starter(wide: false)
        let title = try XCTUnwrap(grid.item(.title))
        XCTAssertNil(grid.putting(title.dragged(dx: 0, dy: -5, resize: false)))
        XCTAssertNil(grid.putting(title.dragged(dx: 0, dy: 1, resize: true)))
        XCTAssertEqual(1, title.dragged(dx: .min, dy: 0, resize: true).w)
        XCTAssertEqual(30 - title.w, title.dragged(dx: .max, dy: 0, resize: false).x)
        XCTAssertEqual(title.w - 5, title.dragged(dx: -5, dy: 0, resize: true).w)
    }

    func testOlderCoordinatesDoubleAndUnknownOrBrokenLayoutsFailClosed() throws {
        let row = #"{"id":"player-title","title":"","preview":true,"grid":{"x":1,"y":2,"w":14,"h":2}}"#
        func read(_ data: String) -> PlayerGrid? {
            PlayerGrid.decode(Data((#"{"format":"droppedneedle-player-layout","version":2,"sections":["# + data + "]}").utf8))
        }
        XCTAssertNil(read(String(repeating: " ", count: 65536) + row))
        let grid = try XCTUnwrap(read(row))
        let title = PlayerTile(.title, 2, 4, 28, 4)
        XCTAssertEqual(grid.tiles, [title])
        XCTAssertEqual(grid.free(.album, below: title), PlayerTile(.album, 2, 8, 28, 2))
        XCTAssertNil(grid.removing(.title))
        XCTAssertNil(read(row + "," + row))
        XCTAssertNil(read(row + "," + row.replacingOccurrences(of: "player-title", with: "player-album")))
        for bad in ["0","15","-1","true","1.2","99999999999"] {
            XCTAssertNil(read(row.replacingOccurrences(of: "14", with: bad)))
        }
        XCTAssertNil(read(row.replacingOccurrences(of: "player-title", with: "player-future")))
        XCTAssertNil(read(row.replacingOccurrences(of: "\"grid\"", with: "\"future\":1,\"grid\"")))
    }

    func testTextCurveBoxLayerVisibilityAndBackdropRoundTripAndLegacyCompatibility() throws {
        // Legacy v3 layout without any new keys decodes cleanly with nil defaults.
        let legacyRaw = """
        {"format":"droppedneedle-player-layout","version":3,"sections":[
        {"id":"player-title","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":4}},
        {"id":"player-toggle","title":"","preview":true,"grid":{"x":12,"y":30,"w":6,"h":5}}]}
        """
        let legacy = try XCTUnwrap(PlayerGrid.decode(Data(legacyRaw.utf8)))
        XCTAssertNil(legacy.backgroundTreatment)
        XCTAssertNil(legacy.backdropDim)
        XCTAssertNil(legacy.backdropBlur)
        let legacyTitle = try XCTUnwrap(legacy.item(.title))
        XCTAssertNil(legacyTitle.fontWeight)
        XCTAssertNil(legacyTitle.letterSpacing)
        XCTAssertNil(legacyTitle.curveAngle)
        XCTAssertNil(legacyTitle.curveRadius)
        XCTAssertNil(legacyTitle.visibility)
        XCTAssertTrue(legacyTitle.isVisible(playing: false, lyricsVisible: true, online: false))
        let legacyJSON = String(decoding: try legacy.encode(), as: UTF8.self)
        XCTAssertFalse(legacyJSON.contains("backgroundTreatment"))
        XCTAssertFalse(legacyJSON.contains("curveAngle"))

        // Expanded v3 layout with all new text, curve, box, layer, visibility, and backdrop fields.
        var grid = legacy
        grid.backgroundTreatment = .albumBlur
        grid.backdropDim = 0.45
        grid.backdropBlur = 0.8
        var title = legacyTitle
        title.fontWeight = .semibold
        title.letterSpacing = 2.5
        title.textShadow = true
        title.textOutline = true
        title.marquee = false
        title.curveAngle = 95
        title.curveRadius = 1.4
        title.cornerRadius = 16
        title.backgroundTint = "#247976"
        title.backgroundOpacity = 0.65
        title.borderWidth = 2.0
        title.zIndex = -3
        title.visibility = .whenPlaying

        let updated = try XCTUnwrap(grid.putting(title))
        XCTAssertEqual(updated.backgroundTreatment, .albumBlur)
        XCTAssertEqual(updated.backdropDim, 0.45)
        XCTAssertEqual(updated.backdropBlur, 0.8)

        let decoded = try XCTUnwrap(PlayerGrid.decode(try updated.encode()))
        XCTAssertEqual(decoded, updated)
        XCTAssertEqual(decoded, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(updated))))

        let decodedTitle = try XCTUnwrap(decoded.item(.title))
        XCTAssertEqual(decodedTitle.fontWeight, .semibold)
        XCTAssertEqual(decodedTitle.letterSpacing, 2.5)
        XCTAssertEqual(decodedTitle.textShadow, true)
        XCTAssertEqual(decodedTitle.textOutline, true)
        XCTAssertEqual(decodedTitle.marquee, false)
        XCTAssertEqual(decodedTitle.curveAngle, 95)
        XCTAssertEqual(decodedTitle.curveRadius, 1.4)
        XCTAssertEqual(decodedTitle.cornerRadius, 16)
        XCTAssertEqual(decodedTitle.backgroundTint, "#247976")
        XCTAssertEqual(decodedTitle.backgroundOpacity, 0.65)
        XCTAssertEqual(decodedTitle.borderWidth, 2.0)
        XCTAssertEqual(decodedTitle.zIndex, -3)
        XCTAssertEqual(decodedTitle.visibility, .whenPlaying)
        XCTAssertFalse(decodedTitle.backdrop)
        XCTAssertEqual(decodedTitle.layer, -3)

        // All enum cases round-trip, and unknown enum values or invalid tint hex fail closed.
        for weight in TileFontWeight.allCases {
            var copy = decodedTitle
            copy.fontWeight = weight
            XCTAssertEqual(try PlayerGrid.decode(try XCTUnwrap(updated.putting(copy)).encode())?.item(.title)?.fontWeight, weight)
        }
        for treatment in GridBackgroundTreatment.allCases {
            var copy = updated
            copy.backgroundTreatment = treatment
            XCTAssertEqual(try PlayerGrid.decode(try copy.encode())?.backgroundTreatment, treatment)
        }
        for vis in TileVisibility.allCases {
            var copy = decodedTitle
            copy.visibility = vis
            XCTAssertEqual(try PlayerGrid.decode(try XCTUnwrap(updated.putting(copy)).encode())?.item(.title)?.visibility, vis)
        }
        var badTint = decodedTitle
        badTint.backgroundTint = "red"
        XCTAssertNil(updated.putting(badTint))

        let encodedString = String(decoding: try updated.encode(), as: UTF8.self)
        XCTAssertNil(PlayerGrid.decode(Data(encodedString.replacingOccurrences(of: "albumBlur", with: "invalidTreatment").utf8)))
        XCTAssertNil(PlayerGrid.decode(Data(encodedString.replacingOccurrences(of: "whenPlaying", with: "invalidVisibility").utf8)))
        XCTAssertNil(PlayerGrid.decode(Data(encodedString.replacingOccurrences(of: "semibold", with: "ultraThin").utf8)))
        XCTAssertNil(PlayerGrid.decode(Data(encodedString.replacingOccurrences(of: "#247976", with: "#123").utf8)))
    }

    func testCurveLetterSpacingBoxAndBackdropValuesClampSafely() throws {
        var tile = PlayerTile(.title, 0, 0, 30, 4)
        tile.curveAngle = 320
        XCTAssertEqual(tile.curveAngle, 180)
        tile.curveAngle = -275
        XCTAssertEqual(tile.curveAngle, -180)
        tile.curveAngle = .nan
        XCTAssertEqual(tile.curveAngle, 0)

        tile.curveRadius = 0.1
        XCTAssertEqual(tile.curveRadius, 0.6)
        tile.curveRadius = 9.0
        XCTAssertEqual(tile.curveRadius, 2.5)

        tile.letterSpacing = -4.5
        XCTAssertEqual(tile.letterSpacing, -1)
        tile.letterSpacing = 14
        XCTAssertEqual(tile.letterSpacing, 6)

        tile.cornerRadius = -5
        XCTAssertEqual(tile.cornerRadius, 0)
        tile.cornerRadius = 120
        XCTAssertEqual(tile.cornerRadius, 48)

        tile.backgroundOpacity = -0.3
        XCTAssertEqual(tile.backgroundOpacity, 0)
        tile.backgroundOpacity = 1.8
        XCTAssertEqual(tile.backgroundOpacity, 1)

        tile.borderWidth = -2
        XCTAssertEqual(tile.borderWidth, 0)
        tile.borderWidth = 20
        XCTAssertEqual(tile.borderWidth, 8)

        tile.zIndex = -99
        XCTAssertEqual(tile.zIndex, -20)
        tile.zIndex = 99
        XCTAssertEqual(tile.zIndex, 20)

        // Decoding JSON with out-of-range numeric values clamps cleanly.
        let outOfRangeJSON = """
        {"format":"droppedneedle-player-layout","version":3,"backgroundTreatment":"mesh","backdropDim":2.5,"backdropBlur":-0.4,"sections":[
        {"id":"player-title","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":4},
         "letterSpacing":15.0,"curveAngle":-240.0,"curveRadius":0.2,"cornerRadius":80.0,"backgroundOpacity":3.0,"borderWidth":12.0,"zIndex":50}]}
        """
        let decoded = try XCTUnwrap(PlayerGrid.decode(Data(outOfRangeJSON.utf8)))
        XCTAssertEqual(decoded.backdropDim, 1)
        XCTAssertEqual(decoded.backdropBlur, 0)
        let decodedTitle = try XCTUnwrap(decoded.item(.title))
        XCTAssertEqual(decodedTitle.letterSpacing, 6)
        XCTAssertEqual(decodedTitle.curveAngle, -180)
        XCTAssertEqual(decodedTitle.curveRadius, 0.6)
        XCTAssertEqual(decodedTitle.cornerRadius, 48)
        XCTAssertEqual(decodedTitle.backgroundOpacity, 1)
        XCTAssertEqual(decodedTitle.borderWidth, 8)
        XCTAssertEqual(decodedTitle.zIndex, 20)
    }

    func testVisibilityConditionEvaluationAndBackdropOrdering() {
        var title = PlayerTile(.title, 0, 0, 20, 4)
        XCTAssertTrue(title.isVisible(playing: false, lyricsVisible: true, online: false))

        title.visibility = .always
        XCTAssertTrue(title.isVisible(playing: false, lyricsVisible: true, online: false))

        title.visibility = .whenPlaying
        XCTAssertTrue(title.isVisible(playing: true, lyricsVisible: true, online: false))
        XCTAssertFalse(title.isVisible(playing: false, lyricsVisible: false, online: true))

        title.visibility = .whenLyricsHidden
        XCTAssertTrue(title.isVisible(playing: false, lyricsVisible: false, online: false))
        XCTAssertFalse(title.isVisible(playing: true, lyricsVisible: true, online: true))

        title.visibility = .whenOnline
        XCTAssertTrue(title.isVisible(playing: false, lyricsVisible: true, online: true))
        XCTAssertFalse(title.isVisible(playing: true, lyricsVisible: false, online: false))

        // Negative zIndex on a normal tile never turns it into a backdrop or puts it behind artwork/fireplace.
        title.zIndex = -20
        var art = PlayerTile(.artwork, 0, 0, 30, 40)
        art.artwork.behind = true
        let fire = PlayerTile(.fireplace, 0, 0, 30, 40)
        XCTAssertFalse(title.backdrop)
        XCTAssertTrue(art.backdrop)
        XCTAssertTrue(fire.backdrop)
        XCTAssertGreaterThan(title.layer, art.layer)
        XCTAssertGreaterThan(art.layer, fire.layer)
    }

    func testDefaultTabletAndTVPresetsAreValidNonOverlappingAndComplete() throws {
        let targets: [LayoutTarget] = [.tabletPortrait, .tabletLandscape, .tv]
        for target in targets {
            let grid = PlayerGrid.starter(for: target)
            let tiles = grid.displayTiles
            for tile in tiles {
                XCTAssertTrue(tile.valid, "\(target.rawValue) tile \(tile.id) invalid")
                XCTAssertGreaterThanOrEqual(tile.x, 0)
                XCTAssertGreaterThanOrEqual(tile.y, 0)
                XCTAssertLessThanOrEqual(tile.x + tile.w, 30)
                XCTAssertLessThanOrEqual(tile.y + tile.h, 40)
            }
            for i in tiles.indices {
                for j in (i + 1)..<tiles.count where !tiles[i].backdrop && !tiles[j].backdrop {
                    XCTAssertFalse(tiles[i].overlaps(tiles[j]),
                                   "\(target.rawValue): \(tiles[i].id) overlaps \(tiles[j].id)")
                }
            }
            for required: PlayerField in [.artwork, .title, .artist, .album, .timeline, .toggle, .previous, .next, .queue, .more] {
                XCTAssertNotNil(grid.item(required), "\(target.rawValue) missing \(required.rawValue)")
            }
            XCTAssertFalse(grid.needsToggle)
            XCTAssertFalse(grid.needsQueueShortcut)
            XCTAssertEqual(try PlayerGrid.decode(try grid.encode()), grid)
            XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), grid)
        }

        let portrait = PlayerGrid.tabletPortrait()
        XCTAssertEqual(portrait.backgroundTreatment, .albumGradient)
        XCTAssertTrue(portrait.usesWaveform)
        XCTAssertFalse(try XCTUnwrap(portrait.item(.artwork)).phoneCoverFade)
        XCTAssertTrue(try XCTUnwrap(portrait.item(.timeline)).phoneTimesBelow)
        XCTAssertNotNil(portrait.item(.shuffle))
        XCTAssertNotNil(portrait.item(.repeatMode))
        XCTAssertNotNil(portrait.item(.favorite))
        XCTAssertNotNil(portrait.item(.lyrics))
        XCTAssertNotNil(portrait.item(.output))

        let landscape = PlayerGrid.tabletLandscape()
        XCTAssertEqual(landscape.backgroundTreatment, .albumGradient)
        XCTAssertTrue(landscape.usesWaveform)
        XCTAssertTrue(try XCTUnwrap(landscape.item(.upNext)).preview)
        let art = try XCTUnwrap(landscape.item(.artwork))
        XCTAssertLessThan(art.x + art.w,
                          try XCTUnwrap(landscape.item(.title)).x)
        XCTAssertNotNil(landscape.item(.shuffle))
        XCTAssertNotNil(landscape.item(.repeatMode))
        XCTAssertNotNil(landscape.item(.favorite))
        XCTAssertNotNil(landscape.item(.lyrics))
        XCTAssertNotNil(landscape.item(.output))

        let tv = PlayerGrid.tvStarter()
        let prev = try XCTUnwrap(tv.item(.previous))
        let toggle = try XCTUnwrap(tv.item(.toggle))
        let next = try XCTUnwrap(tv.item(.next))
        XCTAssertEqual(prev.y, toggle.y)
        XCTAssertEqual(toggle.y, next.y)
        XCTAssertLessThan(prev.x, toggle.x)
        XCTAssertLessThan(toggle.x, next.x)
        for utility: PlayerField in [.lyrics, .queue, .favorite, .quality, .more] {
            XCTAssertNotNil(tv.item(utility), "tv missing \(utility.rawValue)")
        }
    }

    func testDefaultGridPreservesCustomLayoutsAndAppliesTimelinePreferences() throws {
        let custom = PlayerGrid.dials(wide: true)
        let savedGrids: [LayoutTarget: PlayerGrid] = [.tabletLandscape: custom]
        XCTAssertEqual(PlayerGrid.defaultGrid(for: .tabletLandscape, grids: savedGrids, bar: TimelineOptions()), custom)

        // Fallback custom layout on phoneLandscape is preserved for tabletLandscape.
        let fallbackGrids: [LayoutTarget: PlayerGrid] = [.phoneLandscape: custom]
        XCTAssertEqual(PlayerGrid.defaultGrid(for: .tabletLandscape, grids: fallbackGrids, bar: TimelineOptions()), custom)

        // Empty custom grids return elevated defaults and preserve waveform on tablet unless overridden.
        let defaultTablet = PlayerGrid.defaultGrid(for: .tabletLandscape, grids: [:], bar: TimelineOptions())
        XCTAssertEqual(defaultTablet, PlayerGrid.tabletLandscape())
        XCTAssertTrue(defaultTablet.usesWaveform)

        let customBar = TimelineOptions(seekStyle: .animated, showElapsed: false, showDuration: true, showRemaining: true)
        let overridden = PlayerGrid.defaultGrid(for: .tabletPortrait, grids: [:], bar: customBar)
        XCTAssertEqual(overridden.item(.timeline)?.timeline, customBar)

        XCTAssertEqual(PlayerGrid.defaultGrid(for: .phonePortrait, grids: [:], bar: customBar),
                       LayoutTarget.phonePortrait.playerGrid([:], bar: customBar))
        XCTAssertEqual(PlayerGrid.defaultGrid(for: .phoneLandscape, grids: [:], bar: customBar),
                       LayoutTarget.phoneLandscape.playerGrid([:], bar: customBar))
    }

    func testAdaptiveLayoutMetricsTransitionsAndMultiColumnCounts() {
        let phone = AdaptiveLayoutMetrics(regularWidth: false, width: 390, height: 844)
        XCTAssertFalse(phone.isTabletLayout)
        XCTAssertFalse(phone.showsSplitPlayer)
        XCTAssertEqual(phone.gridColumns, 2)

        let phoneLandscape = AdaptiveLayoutMetrics(regularWidth: false, width: 844, height: 390)
        XCTAssertFalse(phoneLandscape.isTabletLayout)
        XCTAssertFalse(phoneLandscape.showsSplitPlayer)
        XCTAssertEqual(phoneLandscape.gridColumns, 2)

        let narrowRegular = AdaptiveLayoutMetrics(regularWidth: true, width: 759, height: 1024)
        XCTAssertFalse(narrowRegular.isTabletLayout)
        XCTAssertEqual(narrowRegular.gridColumns, 2)

        let ipadPortrait = AdaptiveLayoutMetrics(regularWidth: true, width: 834, height: 1112)
        XCTAssertTrue(ipadPortrait.isTabletLayout)
        XCTAssertFalse(ipadPortrait.showsSplitPlayer)
        XCTAssertFalse(ipadPortrait.prefersExpandedSidebar)
        XCTAssertEqual(ipadPortrait.gridColumns, 3)

        let largePortrait = AdaptiveLayoutMetrics(regularWidth: true, width: 1024, height: 1366)
        XCTAssertTrue(largePortrait.isTabletLayout)
        XCTAssertFalse(largePortrait.showsSplitPlayer)
        XCTAssertTrue(largePortrait.prefersExpandedSidebar)
        XCTAssertEqual(largePortrait.gridColumns, 4)

        let ipadLandscape = AdaptiveLayoutMetrics(regularWidth: true, width: 1194, height: 834)
        XCTAssertTrue(ipadLandscape.isTabletLayout)
        XCTAssertTrue(ipadLandscape.showsSplitPlayer)
        XCTAssertTrue(ipadLandscape.prefersExpandedSidebar)
        XCTAssertTrue((3...5).contains(ipadLandscape.adaptiveColumns(splitActive: false)))
        XCTAssertTrue((3...5).contains(ipadLandscape.adaptiveColumns(splitActive: true)))

        let largeLandscape = AdaptiveLayoutMetrics(regularWidth: true, width: 1366, height: 1024)
        XCTAssertTrue(largeLandscape.showsSplitPlayer)
        XCTAssertEqual(largeLandscape.adaptiveColumns(splitActive: false, railExpanded: true), 5)
        XCTAssertTrue((3...5).contains(largeLandscape.adaptiveColumns(splitActive: true, railExpanded: true)))

        let tv = AdaptiveLayoutMetrics(regularWidth: true, width: 1920, height: 1080, television: true)
        XCTAssertFalse(tv.isTabletLayout)
        XCTAssertFalse(tv.showsSplitPlayer)
        XCTAssertEqual(tv.gridColumns, 2)
    }
}
