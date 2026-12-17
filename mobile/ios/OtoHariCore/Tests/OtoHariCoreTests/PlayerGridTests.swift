import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class PlayerGridTests: XCTestCase {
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
            XCTAssertEqual(target.editorBase([:], bar: bar).item(.timeline)?.timeline, bar)
            let saved = PlayerGrid.starter(wide: target.wide)
            XCTAssertEqual(target.editorBase([target: saved], bar: bar), saved)
            if let fallback = target.fallback {
                XCTAssertEqual(target.editorBase([fallback: saved], bar: bar), saved)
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
                XCTAssertTrue(art.hasTransport)
                XCTAssertTrue(grid.needsToggle)
                XCTAssertNotNil(grid.item(.lyrics)?.keyStyle(art))
                XCTAssertNotNil(grid.item(.title)?.infoStyle)
                var invalid = try XCTUnwrap(grid.item(.repeatMode))
                invalid.infoStyle = .label
                XCTAssertNil(grid.putting(invalid))
                XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
                if !designs.contains(art) { designs.append(art) }
            }
            XCTAssertEqual(designs.count, 7)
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
                XCTAssertTrue(grid.needsToggle)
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
        XCTAssertEqual(8, title.dragged(dx: .max, dy: 0, resize: false).x)
        XCTAssertEqual(17, title.dragged(dx: -5, dy: 0, resize: true).w)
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
}
