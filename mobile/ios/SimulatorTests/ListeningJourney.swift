import Foundation
import XCTest
#if os(iOS)
import UIKit
#endif

/// Run only via scripts/simulator-listening.py against a fresh simulator.
final class ListeningJourney: XCTestCase {
    private let app = XCUIApplication()

    private func button(_ label: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", label, label + ",")).firstMatch
    }

    private func requireVisible(_ item: XCUIElement, _ step: String) throws {
        guard item.waitForExistence(timeout: 18) else {
            print("Missing \(step) in simulator\n\(app.debugDescription.prefix(4500))")
            XCTFail("Missing \(step)")
            throw JourneyError.missing
        }
    }

    private enum JourneyError: Error { case missing, focus }

    #if os(tvOS)
    private func select(_ label: String, toward directions: [XCUIRemote.Button] = []) throws {
        let item = button(label)
        try requireVisible(item, label)
        for direction in directions {
            if item.hasFocus { break }
            XCUIRemote.shared.press(direction)
        }
        // An async shelf can leave focus on a different row. Use the actual focus
        // and frames for the remaining moves, never a direct tap on tvOS.
        var visited = Set<String>()
        for _ in 0..<10 {
            if item.hasFocus { break }
            // Content can take focus while the server response replaces loading UI.
            // A focused text field or collection cell is also a valid starting point.
            let focused = app.descendants(matching: .any).matching(NSPredicate(format: "hasFocus == true")).firstMatch
            guard focused.waitForExistence(timeout: 2) else { break }
            let current = focused
            let here = current.frame
            let goal = item.frame
            print("Seeking \(label) from \(current.label)")
            guard visited.insert(current.label).inserted else { break }
            if here.maxY <= goal.minY {
                XCUIRemote.shared.press(.down)
            } else if here.minY >= goal.maxY {
                XCUIRemote.shared.press(.up)
            } else {
                XCUIRemote.shared.press(here.midX < goal.midX ? .right : .left)
            }
        }
        guard item.hasFocus else {
            print("Could not focus \(label)\n\(app.debugDescription.prefix(4500))")
            throw JourneyError.focus
        }
        XCUIRemote.shared.press(.select)
    }

    private func checkLayoutShortcuts() throws {
        try select("Settings", toward: Array(repeating: .right, count: 8))
        for (index, name) in ["Home", "Library", "Discover"].enumerated() {
            let shortcut = name + " layout"
            try requireVisible(button(shortcut), shortcut)
            // Begin above the search field regardless of the restored shortcut.
            for _ in 0..<5 {
                if button("Back").hasFocus { break }
                XCUIRemote.shared.press(.up)
            }
            try select(shortcut, toward: Array(repeating: .down, count: index + 2))
            let title = name == "Home" ? "Edit Home" : name
            try requireVisible(app.staticTexts.matching(NSPredicate(format: "label == %@", title)).firstMatch, "editing " + name)
            try requireVisible(button("Cancel"), "cancel " + name)
            XCUIRemote.shared.press(.menu)
            try requireVisible(button(shortcut), "one Menu press returns to Settings")
        }
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Settings"), "return to navigation")
    }
    #else
    // Check the visible cover independently of the title. A late response can
    // leave the right track below the previous album's image.
    private func requireCover(channel: Int) throws {
        let deadline = Date().addingTimeInterval(6)
        repeat {
            guard let screen = app.screenshot().image.cgImage,
                  let context = CGContext(data: nil, width: 32, height: 64, bitsPerComponent: 8,
                    bytesPerRow: 128, space: CGColorSpaceCreateDeviceRGB(),
                    bitmapInfo: CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue),
                  let buffer = context.data else { throw JourneyError.missing }
            context.draw(screen, in: CGRect(x: 0, y: 0, width: 32, height: 64))
            let pixels = buffer.assumingMemoryBound(to: UInt8.self)
            var matches = 0
            for i in stride(from: 0, to: 32 * 64 * 4, by: 4) {
                if pixels[i + channel] > 165 && pixels[i + (channel + 1) % 3] < 95 &&
                    pixels[i + (channel + 2) % 3] < 95 { matches += 1 }
            }
            if matches > 100 { return }
            Thread.sleep(forTimeInterval: 0.1)
        } while Date() < deadline
        XCTFail("Album cover did not change to fixture channel \(channel)")
        throw JourneyError.missing
    }

    private func checkIconColors() throws {
        try tap("Themes")
        try tap("Custom")
        for color in ["Original", "Snow", "Ocean", "Honey", "Coral", "Iris", "Mint", "Rose"] {
            try requireVisible(button(color), "icon " + color)
        }
        XCTAssertTrue(button("Original").isSelected)
        for color in ["Ocean", "Original"] {
            try tap(color)
            let confirmation = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons["OK"]
            if confirmation.waitForExistence(timeout: 3) { confirmation.tap() }
            let selected = expectation(for: NSPredicate(format: "selected == true"), evaluatedWith: button(color))
            wait(for: [selected], timeout: 5)
            // Leave from the edge and re-open. Read the platform selection in a fresh view.
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.55))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.78, dy: 0.55))
            start.press(forDuration: 0.05, thenDragTo: end)
            try requireVisible(button("Home layout"), "edge back to Settings")
            try tap("Themes")
            try requireVisible(button(color), "restored icon")
            XCTAssertTrue(button(color).isSelected)
        }
        try tap("Default")
        try tap("Settings")
    }

    private func checkPhoneSettings() throws {
        try tap("Settings")
        try tap("Home layout")
        try requireVisible(button("Save layout"), "Home layout actions")
        let picker = button("Category")
        for _ in 0..<8 {
            if picker.exists && picker.isHittable { break }
            app.swipeUp()
        }
        try requireVisible(picker, "Home layout category picker")
        try tap("Pins & layouts")
        try tap("Add sections")
        try tap("Category")
        try tap("Discover")
        try requireVisible(app.textFields["Find a section"], "search the selected category")
        XCTAssertEqual(picker.value as? String, "Discover")
        app.swipeUp()
        XCTAssertTrue(button("Save layout").isHittable)
        XCTAssertTrue(button("Cancel").isHittable)
        try tap("Cancel")
        try tap("Themes")
        try tap("Show theme previews")
        try tap("Show theme menu")
        try tap("Settings")
        try tap("Now Playing layout")
        try requireVisible(button("Add item"), "phone editor opens directly")
        #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
        try tap("Add item")
        try tap("Category")
        try tap("Artwork & widgets")
        do {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            try tap("Fireplace")
            try tap("Cancel")
            try requireVisible(button("Clock"), "return to the chosen category")
            try tap("Cancel")
        }
        let title = button("Track title"), artist = button("Artist")
        try requireVisible(title, "title tile")
        try requireVisible(artist, "artist tile")
        let titleY = title.frame.midY, artistY = artist.frame.midY
        XCTAssertLessThan(titleY, artistY)
        title.press(forDuration: 0.65, thenDragTo: artist)
        try requireVisible(button("Undo"), "undo the placement")
        XCTAssertEqual(title.frame.midY, artistY, accuracy: 1)
        XCTAssertEqual(artist.frame.midY, titleY, accuracy: 1)
        try tap("Undo")
        XCTAssertEqual(title.frame.midY, titleY, accuracy: 1)
        XCTAssertEqual(artist.frame.midY, artistY, accuracy: 1)
        try tap("Exit")
        try tap("Streaming quality")
        try tap("Check conversion again")
        try requireVisible(app.staticTexts["DN can convert streams for both profiles."], "conversion recheck")
        try tap("Settings")
        try tap("Troubleshooting")
        try requireVisible(button("Review report"), "diagnostics consent")
        XCTAssertFalse(button("Save file").exists)
        try tap("Review report")
        try requireVisible(button("Save file"), "reviewed report")
        try tap("Close")
        try tap("Server diagnostics")
        try requireVisible(button("Refresh statistics"), "server diagnostics")
        try requireVisible(app.staticTexts["Audio"], "administrator work queues")
        try tap("Close")
        try tap("Library health and scans")
        try requireVisible(app.staticTexts["No scan running."], "initial library state")
        try tap("Scan for changes")
        try tap("Cancel")
        try tap("Refresh scans")
        try requireVisible(app.staticTexts["No scan running."], "scan cancelled")
        try tap("Scan for changes")
        try tap("Start scan")
        try requireVisible(app.staticTexts["Scan started."], "incremental scan confirmed")
        try tap("Close")
        try tap("Release types")
        try requireVisible(app.switches["Album"], "primary release type")
        try tap("Close")
        try tap("Edition preferences")
        try tap("Move Official down")
        try tap("Close")
        try tap("Discard")
        try tap("Library statistics")
        let trackTotal = app.descendants(matching: .any).matching(
            NSPredicate(format: "label BEGINSWITH %@", "Playable tracks")).firstMatch
        try requireVisible(trackTotal, "library statistics from DN")
        try tap("Close")
        try tap("Devices & services")
        try requireVisible(button("Scan TV QR code"), "TV scanner")
        try tap("Enter code in browser")
        try requireVisible(button("Open in-app browser"), "TV approval sheet")
        try requireVisible(button("Open default browser"), "TV approval in default browser")
        try tap("Cancel")
        try requireVisible(button("Enter code in browser"), "cancelled TV approval")
        try tap("Back")
        try tap("Profile")
        try requireVisible(button("Popular track flames"), "album flame menu")
        try tap("Back")
        try tap("Listening preferences")
        try requireVisible(button("Refresh personal mix"), "personal mix refresh")
        XCTAssertFalse(button("Discovery listening source").exists)
        try tap("Refresh personal mix")
        try requireVisible(app.staticTexts["Refreshing your personal mix in the background."], "refresh result")
        try tap("Cancel")
        #else
        try tap("Settings")
        #endif
        try tap("Back")
    }

    private func checkPlayerSwipes(_ mini: XCUIElement, paused: String) throws {
        mini.tap()
        let rail = app.descendants(matching: .any)["player-seek-rail"]
        try requireVisible(rail, "seekable paused song")
        // A vertical drag across the middle of the song must not seek to halfway.
        let middle = rail.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        middle.press(forDuration: 0.08, thenDragTo: middle.withOffset(CGVector(dx: 1, dy: -155)))
        try requireVisible(button("Queue options"), "swipe up across seek bar")
        try tap("Back")
        try requireVisible(rail, "return to player")
        let bottom = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.91))
        bottom.press(forDuration: 0.08, thenDragTo: bottom.withOffset(CGVector(dx: 0, dy: -165)))
        try requireVisible(button("Queue options"), "swipe up from lower controls")
        try tap("Back")
        try tap("Back to music")
        try requireVisible(mini, "player after both gestures")
        XCTAssertEqual(mini.value as? String, paused)
        XCTAssertFalse(button("Pause").exists)
    }

    private func checkSearchCategory() throws {
        try tap("Search")
        let field = app.textFields["Search"]
        try requireVisible(field, "search field")
        field.tap()
        field.typeText("First")
        let picker = app.buttons["search-category"]
        try requireVisible(picker, "category menu")
        picker.tap()
        try tap("Albums")
        try requireVisible(picker, "category after choosing albums")
        XCTAssertEqual(picker.value as? String, "Albums")
        XCTAssertEqual(field.value as? String, "First")
        try requireVisible(button("First Light"), "filtered album in Search")
        try tap("Home")
        try tap("Search")
        try requireVisible(button("First Light"), "restored album results after switching tabs")
        XCTAssertEqual(picker.value as? String, "Albums")
        XCTAssertEqual(field.value as? String, "First")
        XCTAssertFalse(button("Return Trip").exists)
        try tap("First Light")
        try requireVisible(button("More for Northbound"), "album opened from Search")
        try tap("Home")
        try tap("Search")
        try requireVisible(button("More for Northbound"), "return to open Search album")
        try tap("Back")
        try requireVisible(button("First Light"), "return to Search results")
        XCTAssertEqual(picker.value as? String, "Albums")
        XCTAssertEqual(field.value as? String, "First")
        try tap("Clear search")
        try requireVisible(button("Return Trip"), "all albums after clearing the query")
        XCTAssertEqual(picker.value as? String, "Albums")
        picker.tap()
        try tap("Top results")
        XCTAssertEqual(picker.value as? String, "Top results")
    }

    private func checkAlbumTurns() throws {
        try tap("Library")
        try tap("Albums")
        let first = button("First Light")
        let second = button("Return Trip")
        try requireVisible(first, "first selectable album")
        try requireVisible(second, "second selectable album")
        first.press(forDuration: 0.7, thenDragTo: second)
        try requireVisible(app.staticTexts["2 selected"], "select two albums in the grid")
        try requireVisible(button("More selection actions"), "selection overflow")
        try tap("Cancel selection")
        try requireVisible(first, "return to the same category")
        try tap("More options")
        try requireVisible(button("Play next"), "category queue action")
        try tap("Play next")
        try requireVisible(button("Cancel"), "confirm the batch before changing the queue")
        try tap("Cancel")
        try tap("First Light")
        try requireVisible(button("More for Northbound"), "first album song")
        try requireCover(channel: 0)
        try tap("Home")
        try tap("Library")
        try requireVisible(button("More for Northbound"), "resume the open album after switching tabs")
        try requireCover(channel: 0)
        for (left, song, channel) in [(true, "Night Train", 1), (true, "Open Sea", 2),
                                      (false, "Night Train", 1), (false, "Northbound", 0)] {
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: left ? 0.78 : 0.22, dy: 0.32))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: left ? 0.22 : 0.78, dy: 0.32))
            start.press(forDuration: 0.08, thenDragTo: end)
            try requireVisible(button("More for " + song), "album song " + song)
            try requireCover(channel: channel)
        }
        try tap("Back")
        try requireVisible(button("First Light"), "return to album list")

        // A lazy grid may keep off-screen buttons in the accessibility tree.
        // Verify an actual tap target after returning, not just its existence.
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.74))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
        for _ in 0..<2 { start.press(forDuration: 0.06, thenDragTo: end) }
        XCTAssertFalse(first.isHittable)
        let visible = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Studio take '"))
            .allElementsBoundByIndex.filter { $0.isHittable }
        guard let label = visible.min(by: { $0.frame.minY < $1.frame.minY })?.label else {
            XCTFail("No album tiles visible after scrolling")
            throw JourneyError.missing
        }
        try tap("Home")
        try tap("Library")
        let restored = expectation(for: NSPredicate { _, _ in
            self.button(label).isHittable && !first.isHittable
        }, evaluatedWith: app)
        wait(for: [restored], timeout: 8)
    }

    private func tap(_ label: String) throws {
        let item = button(label)
        try requireVisible(item, label)
        item.tap()
    }
    #endif

    #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
    private func checkPastWeeks() throws {
        #if os(tvOS)
        try select("Past weeks")
        #else
        let menu = app.buttons["weekly-section"]
        try requireVisible(menu, "weekly sections")
        menu.tap()
        try tap("Past weeks")
        #endif
        try requireVisible(app.staticTexts["Side Street"], "unfiltered past weeks")
        #if os(tvOS)
        try select("Filter")
        try select("Kept")
        try select("Apply")
        #else
        try tap("Filter")
        try tap("Kept")
        try tap("Apply")
        #endif
        try requireVisible(app.staticTexts["Kept"], "applied past weeks filter")
        try requireVisible(app.staticTexts["Blue Lantern"], "requested pick")
        XCTAssertFalse(app.staticTexts["Side Street"].exists)
        #if os(tvOS)
        let restored = expectation(for: NSPredicate { _, _ in
            self.button("Filter").hasFocus
        }, evaluatedWith: app)
        wait(for: [restored], timeout: 5)
        try select("Filter")
        try select("Later")
        XCUIRemote.shared.press(.menu)
        #else
        try tap("Filter")
        try tap("Later")
        try tap("Cancel")
        #endif
        try requireVisible(app.staticTexts["Kept"], "previous filter after cancel")
        XCTAssertFalse(app.staticTexts["Side Street"].exists)
    }

    private func checkWeeklySamples() throws {
        let list = "View all · This week"
        let owned = "Preview First Light · Band"
        let external = "Preview Outside · Band"
        #if os(tvOS)
        try select(list)
        try select(external)
        #else
        // The header arrives before the async shelf. Verify it can actually
        // be tapped after the page has settled, not just found in the tree.
        let shelf = button(list)
        try requireVisible(shelf, "weekly shelf")
        let ready = expectation(for: NSPredicate { _, _ in shelf.isHittable }, evaluatedWith: shelf)
        wait(for: [ready], timeout: 8)
        shelf.tap()
        try tap(external)
        #endif
        try requireVisible(app.staticTexts["No sample available for this selection."], "unavailable catalog preview")
        #if os(tvOS)
        XCUIRemote.shared.press(.menu)
        try select(owned, toward: [.down])
        #else
        try tap("Close")
        try tap(owned)
        #endif
        try requireVisible(app.staticTexts["Northbound"], "library sample from this album")
        try requireVisible(button("Pause"), "library preview starts without a second tap")
        #if os(tvOS)
        XCUIRemote.shared.press(.menu)
        let restored = expectation(for: NSPredicate { _, _ in
            self.button(owned).hasFocus
        }, evaluatedWith: app)
        wait(for: [restored], timeout: 5)
        try checkPastWeeks()
        XCUIRemote.shared.press(.menu)
        #else
        try tap("Close")
        try checkPastWeeks()
        try tap("Back")
        #endif
        try requireVisible(button(list), "return to the weekly shelf")
        XCTAssertFalse(app.buttons["mini-player-track"].exists)
    }

    private func checkByEar() throws {
        #if os(tvOS)
        try select("By ear", toward: [.down])
        try requireVisible(button("Sunrise"), "initial sound match")
        try select("Change song")
        try requireVisible(app.textFields["Song or artist"], "choose a library song")
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Sunrise"), "Menu returns to matches")
        XCTAssertTrue(button("Change song").hasFocus)
        XCUIRemote.shared.press(.menu)
        #else
        try tap("By ear")
        try tap("Sunset")
        try requireVisible(app.staticTexts["Warm synths"], "second match selected")
        try tap("Change song")
        try tap("Back")
        try requireVisible(app.staticTexts["Warm synths"], "Back retains the selected match")
        try tap("Change song")
        let field = app.textFields["Song or artist"]
        try requireVisible(field, "song search")
        field.tap()
        field.typeText("Rivers")
        // No Return or Search action. Results should appear as the listener types.
        try tap("River road")
        try requireVisible(button("Quiet bay"), "matches for the new song")
        try tap("Back")
        #endif
        try requireVisible(button("Morning"), "return to Discover without playing")
    }

    private func rotateDisplayedMix() throws {
        try requireVisible(button("Morning"), "original Daily Mix")
        let url = try XCTUnwrap(URL(string: "https://127.0.0.1:37230/dn/fixture/rotate-mix"))
        var request = URLRequest(url: url, timeoutInterval: 5)
        request.httpMethod = "POST"
        request.httpBody = Data("rotate".utf8)
        let rotated = expectation(description: "Change the next Discover response")
        URLSession.shared.dataTask(with: request) { _, response, error in
            XCTAssertNil(error)
            XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
            rotated.fulfill()
        }.resume()
        wait(for: [rotated], timeout: 8)
    }
    #endif

    #if os(iOS)
    @MainActor private func checkHomeResume() throws {
        // The dock can appear before the lazy Home sections have rendered.
        try requireVisible(app.staticTexts["Home"], "signed-in Home rows")
        // Activating a terminated app would hide a crash, so check its state first.
        XCUIDevice.shared.press(.home)
        let backgrounded = app.wait(for: .runningBackground, timeout: 4)
        XCTAssertTrue(backgrounded || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 6))
        try requireVisible(app.staticTexts["Home"], "Home after foregrounding")
    }
    #endif

    @MainActor func testDiscoverPinRelaunchAndPlay() throws {
        #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
        continueAfterFailure = false
        // The journey locates controls by their English accessibility labels.
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        try requireVisible(app.textFields.firstMatch, "server address")
        XCTAssertEqual(app.textFields.firstMatch.value as? String, "https://127.0.0.1:37230/dn")
        #if os(tvOS)
        try select("Continue", toward: [.down])
        try select("Discover", toward: [.right, .left, .left, .left, .left, .right])
        try checkWeeklySamples()
        try checkByEar()
        try rotateDisplayedMix()
        try select("Morning", toward: [.down, .left, .left, .left, .down, .down, .down, .down, .left, .left])
        try select("Pin", toward: [.left, .left, .left, .up, .right])
        #else
        try tap("Continue")
        XCTAssertFalse(app.switches.matching(NSPredicate(format: "label BEGINSWITH %@", "Stay signed in")).firstMatch.exists)
        if button("Use a password").waitForExistence(timeout: 3) {
            try tap("Use a password")
            let username = app.textFields["Username"]
            let password = app.secureTextFields["Password"]
            try requireVisible(username, "password sign-in")
            username.tap()
            username.typeText("listener")
            password.tap()
            password.typeText("fixture")
            try tap("Sign in")
        } else {
            try tap("Sign in with a code")
        }
        let tabs = ["Home", "Library", "Search", "Discover", "Requests"]
        for label in tabs {
            let tab = button(label)
            try requireVisible(tab, "phone navigation " + label)
            XCTAssertGreaterThanOrEqual(tab.frame.width, 44, label)
            XCTAssertGreaterThanOrEqual(tab.frame.height, 44, label)
            XCTAssertEqual(tab.frame.midY, button("Home").frame.midY, accuracy: 2, label)
        }
        try requireVisible(button("Settings"), "settings icon")
        try tap("Settings")
        try checkIconColors()
        try tap("Back")
        try checkHomeResume()
        try tap("Discover")
        try requireVisible(button("Settings"), "Discover settings")
        XCTAssertFalse(button("Play queue").exists, "The Discover header omits the queue action")
        try checkWeeklySamples()
        try checkByEar()
        try rotateDisplayedMix()
        try tap("Morning")
        try tap("Pin")
        #endif
        try requireVisible(button("Unpin"), "saved pin")
        // The displayed mix is a snapshot. Reopening a saved pin must read the current slot.
        try requireVisible(button("First signal"), "song from the displayed mix")
        app.terminate()
        app.launch()
        try requireVisible(button("Home"), "remembered Home")
        #if os(iOS)
        try requireVisible(button("Arrange pins"), "restored Home sections")
        try checkHomeResume()
        try requireVisible(button("Arrange pins"), "restored pins after foregrounding")
        #endif
        // Removing the only pin must stay in the draft until Save.
        #if os(tvOS)
        try select("Arrange pins")
        try select("Unpin")
        #else
        try tap("Arrange pins")
        try tap("Unpin Morning")
        #endif
        try requireVisible(app.staticTexts["Save to remove all pins from Home."], "empty pin draft")
        #if os(tvOS)
        XCUIRemote.shared.press(.menu)
        let returnedToPins = expectation(for: NSPredicate { [self] _, _ in
            button("Arrange pins").hasFocus
        }, evaluatedWith: app)
        wait(for: [returnedToPins], timeout: 5)
        #else
        try tap("Cancel")
        #endif
        #if os(tvOS)
        try select("Morning", toward: [.down, .left, .left, .down, .down, .left])
        try requireVisible(button("Unpin"), "reopened pinned mix")
        try select("Fresh signal", toward: [.left, .left, .left, .down, .down, .left, .left])
        try requireVisible(button("Now Playing"), "TV player shortcut")
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Morning"), "Back to pinned mix")
        let restored = expectation(for: NSPredicate { [self] _, _ in
            button("Morning").hasFocus
        }, evaluatedWith: app)
        wait(for: [restored], timeout: 5)
        #else
        try tap("Morning")
        try requireVisible(button("Unpin"), "reopened pinned mix")
        try tap("Fresh signal")
        try requireVisible(button("Pause"), "phone playback")
        try tap("Back")
        #endif

        // Check the actual transport, independent of duplicate titles in the track list.
        let mini = app.buttons["mini-player-track"]
        try requireVisible(mini, "mini player")
        let advanced = expectation(for: NSPredicate(format: "label CONTAINS %@ AND value MATCHES %@",
                                                    "Second signal", "0:(0[2-9]|[12][0-9]) / 0:32"),
                                   evaluatedWith: mini)
        wait(for: [advanced], timeout: 25)
        #if os(tvOS)
        XCUIRemote.shared.press(.playPause)
        #else
        try tap("Pause")
        #endif
        try requireVisible(button("Play"), "paused transport")
        XCTAssertFalse(button("Pause").exists)
        let paused = try XCTUnwrap(mini.value as? String)
        app.terminate()
        app.launch()
        try requireVisible(mini, "restored queue")
        XCTAssertTrue(mini.label.contains("Second signal"))
        XCTAssertEqual(mini.value as? String, paused)
        XCTAssertFalse(button("Pause").exists)
        try requireVisible(button("Play"), "paused after relaunch")
        #if os(tvOS)
        try checkLayoutShortcuts()
        try select("Morning", toward: [.down, .left, .left, .down, .down, .left])
        try requireVisible(button("Unpin"), "pinned mix with an existing queue")
        let menu = "More actions · Fresh signal"
        try select(menu)
        try requireVisible(button("Play next"), "TV song placements")
        try requireVisible(button("Add to Up Next"), "TV priority placement")
        XCUIRemote.shared.press(.menu)
        let restoredMenu = expectation(for: NSPredicate { [self] _, _ in
            button(menu).hasFocus && !button("Song options").exists
        }, evaluatedWith: app)
        wait(for: [restoredMenu], timeout: 5)
        try select(menu)
        try select("Add to queue", toward: [.down, .down])
        let queued = expectation(for: NSPredicate { [self] _, _ in
            button(menu).hasFocus && !button("Song options").exists
        }, evaluatedWith: app)
        wait(for: [queued], timeout: 5)
        XCTAssertEqual(mini.value as? String, paused)
        XCTAssertTrue(mini.label.contains("Second signal"))
        XCTAssertFalse(button("Pause").exists)
        #else
        try checkPlayerSwipes(mini, paused: paused)
        // Home omits the header queue action. Exercise the Library route.
        try tap("Library")
        try tap("Play queue")
        try requireVisible(button("Move track 2 · Second signal"), "queue drag handle before editing")
        let queueFirst = app.buttons["queue-play-0"]
        let queueSecond = app.buttons["queue-play-1"]
        try requireVisible(queueFirst, "first queue song")
        try requireVisible(queueSecond, "current queue song")
        queueFirst.press(forDuration: 0.7, thenDragTo: queueSecond)
        try requireVisible(app.staticTexts["2 selected"], "queue selection without starting the songs")
        try tap("Cancel selection")
        try tap("More actions for Second signal")
        try requireVisible(button("Song details"), "details in per-song actions")
        try tap("Cancel")
        try tap("Queue options")
        try tap("Find in queue")
        let search = app.textFields["queue-search"]
        try requireVisible(search, "queue search input")
        search.tap()
        search.typeText("Fresh")
        let result = app.buttons["queue-result-1"]
        try requireVisible(result, "first song by title")
        result.tap()
        try tap("Back")
        try requireVisible(mini, "queue after finding a different song")
        XCTAssertTrue(mini.label.contains("Second signal"))
        XCTAssertEqual(mini.value as? String, paused)
        try checkPhoneSettings()
        try checkSearchCategory()
        try checkAlbumTurns()
        #endif
        try requireVisible(mini, "queue after browsing")
        XCTAssertEqual(mini.value as? String, paused)
        XCTAssertTrue(mini.label.contains("Second signal"))
        XCTAssertFalse(button("Pause").exists)
        #if os(tvOS)
        // Inspect the split controls after the last mini-player assertion.
        try select("Queue")
        let keys = ["expand", "lyrics", "rate", "shuffle", "repeatMode", "more"]
        var previous: CGRect?
        for key in keys {
            let control = app.buttons["split-player-" + key]
            try requireVisible(control, "split player " + key)
            XCTAssertTrue(app.frame.contains(control.frame))
            XCTAssertFalse(control.label.isEmpty)
            if let previous {
                XCTAssertGreaterThan(control.frame.minX, previous.maxX)
                XCTAssertEqual(control.frame.midY, previous.midY, accuracy: 2)
            }
            previous = control.frame
        }
        let expand = app.buttons["split-player-expand"]
        try select(expand.label)
        try requireVisible(button("Back to music"), "expanded TV player")
        let output = app.descendants(matching: .any).matching(identifier: "player-audio-output").firstMatch
        try requireVisible(output, "system audio output in the TV player")
        XCUIRemote.shared.press(.menu)
        let returned = expectation(for: NSPredicate { _, _ in
            expand.exists && expand.hasFocus
        }, evaluatedWith: app)
        wait(for: [returned], timeout: 5)
        XCTAssertFalse(button("Pause").exists)
        #else
        mini.tap()
        let more = app.buttons["player-more-actions"]
        try requireVisible(more, "Now Playing actions")
        more.tap()
        try tap("Track radio")
        try requireVisible(button("Start radio queue"), "radio preview available")
        try requireVisible(button("Radio mode"), "radio pattern picker")
        try requireVisible(button("First signal"), "sound match from the current song")
        try tap("Back")
        try requireVisible(more, "back to the paused song")
        more.tap()
        try tap("Find similar tracks")
        let empty = app.staticTexts["No new library matches for this queue."]
        try requireVisible(empty, "both recommendations already in the queue")
        try tap("Refresh suggestions")
        try requireVisible(empty, "refresh still excludes both queued songs")
        try tap("Back")
        try requireVisible(more, "return after checking suggestions")
        XCTAssertFalse(button("Pause").exists)
        #endif
        XCTAssertEqual(app.state, .runningForeground)
        #else
        throw XCTSkip("Run with the simulator listening fixture")
        #endif
    }
}
