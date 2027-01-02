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
        guard item.exists || item.waitForExistence(timeout: 18) else {
            let tree = app.debugDescription
            print("Missing \(step) in simulator\n\(tree.prefix(3200))\n\(tree.suffix(6000))")
            XCTFail("Missing \(step)")
            throw JourneyError.missing
        }
    }

    private enum JourneyError: Error { case missing, focus }

    #if os(tvOS)
    private func select(_ label: String, toward directions: [XCUIRemote.Button] = []) throws {
        try moveFocus(to: label, toward: directions)
        XCUIRemote.shared.press(.select)
    }

    private func moveFocus(to label: String, toward directions: [XCUIRemote.Button] = []) throws {
        let item = button(label)
        try requireVisible(item, label)
        // A remote press can scroll the destination out of a lazy shelf. Undo
        // that move before asking XCTest for an unmounted button's frame.
        func move(_ direction: XCUIRemote.Button) {
            XCUIRemote.shared.press(direction)
            if !item.exists {
                let reverse: XCUIRemote.Button = direction == .up ? .down : direction == .down ? .up
                    : direction == .left ? .right : .left
                XCUIRemote.shared.press(reverse)
            }
        }
        for direction in directions {
            if !item.exists || item.hasFocus { break }
            move(direction)
        }
        // An async shelf can leave focus on a different row. Use the actual focus
        // and frames for the remaining moves, never a direct tap on tvOS.
        var attempts = [String: Int]()
        for _ in 0..<18 {
            try requireVisible(item, label)
            if item.hasFocus { break }
            // Content can take focus while the server response replaces loading UI.
            // A focused text field or collection cell is also a valid starting point.
            let focused = app.descendants(matching: .any).matching(NSPredicate(format: "hasFocus == true")).firstMatch
            guard focused.waitForExistence(timeout: 2) else { break }
            let current = focused
            let here = current.frame
            guard item.exists else { continue }
            let goal = item.frame
            print("Seeking \(label) from \(current.label)")
            // Short rows can end before the focused column. If vertical movement
            // stalls, align horizontally before trying to move between rows again.
            let key = "\(current.label)@\(Int(here.midX)),\(Int(here.midY))"
            let attempt = attempts[key, default: 0]
            attempts[key] = attempt + 1
            guard attempt < 4 else { break }
            let horizontal: XCUIRemote.Button = here.midX < goal.midX ? .right : .left
            let vertical: XCUIRemote.Button = here.midY < goal.midY ? .down : .up
            let sameRow = here.minY < goal.maxY && here.maxY > goal.minY
            let moves: [XCUIRemote.Button] = sameRow
                ? [horizontal, vertical, vertical == .up ? .down : .up, horizontal == .left ? .right : .left]
                : [vertical, horizontal, horizontal == .left ? .right : .left, vertical == .up ? .down : .up]
            move(moves[attempt])
        }
        guard item.hasFocus else {
            print("Could not focus \(label)\n\(app.debugDescription.prefix(4500))")
            throw JourneyError.focus
        }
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

    // An accessible but empty button passed the old check. Look for contrast inside
    // the menu button, excluding the round background edge and surrounding content.
    private func requireMenuGlyph() throws {
        let image = try XCTUnwrap(button("Settings").screenshot().image.cgImage)
        let center = try XCTUnwrap(image.cropping(to: CGRect(x: CGFloat(image.width) / 4,
            y: CGFloat(image.height) / 4, width: CGFloat(image.width) / 2, height: CGFloat(image.height) / 2)))
        var values = [UInt8](repeating: 0, count: 32 * 32)
        try values.withUnsafeMutableBytes { buffer in
            let context = try XCTUnwrap(CGContext(data: buffer.baseAddress, width: 32, height: 32,
                bitsPerComponent: 8, bytesPerRow: 32, space: CGColorSpaceCreateDeviceGray(),
                bitmapInfo: CGImageAlphaInfo.none.rawValue))
            context.draw(center, in: CGRect(x: 0, y: 0, width: 32, height: 32))
        }
        values.sort()
        XCTAssertGreaterThan(Int(values[990]) - Int(values[32]), 50, "Missing menu icon")
    }

    private func swipeBackInSettings(from previous: String, to destination: String) throws {
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.72))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.78, dy: 0.72))
        start.press(forDuration: 0.05, thenDragTo: end)
        // Wait for the pop to finish, not just the underlying view to appear.
        let closed = expectation(for: NSPredicate { [self] _, _ in
            !button(previous).exists && button(destination).isHittable
        }, evaluatedWith: app)
        wait(for: [closed], timeout: 8)
        try requireVisible(button(destination), "edge back to " + destination)
    }

    private func checkIconColors() throws {
        try tap("Appearance")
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
            let selected = expectation(for: NSPredicate { [self] _, _ in button(color).isSelected }, evaluatedWith: app)
            wait(for: [selected], timeout: 5)
            // Leave from the edge and re-open. Read the platform selection in a fresh view.
            try swipeBackInSettings(from: color, to: "Themes")
            try tap("Themes")
            try requireVisible(button(color), "restored icon")
            XCTAssertTrue(button(color).isSelected)
        }
        try tap("Default")
        try tap("Settings")
        try tap("Settings")
    }

    private func openLowerSettingsCard(_ title: String) throws {
        let card = button(title)
        for _ in 0..<3 {
            if card.waitForExistence(timeout: 1) && card.isHittable { break }
            app.swipeUp()
        }
        try tap(title)
    }

    @MainActor private func checkPhoneSettings() throws {
        try tap("Settings")
        try tap("Layouts")
        try requireVisible(button("Home layout"), "Layouts category")
        try swipeBackInSettings(from: "Home layout", to: "Layouts")
        app.swipeDown()
        try requireVisible(button("Layouts"), "pulling down must not close Settings")
        try swipeBackInSettings(from: "Layouts", to: "Settings")
        try tap("Settings")
        try tap("Layouts")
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
        try tap("Settings")
        try tap("Appearance")
        try tap("Themes")
        let printed = app.switches["dropped-needle-style"].firstMatch
        try requireVisible(printed, "optional DroppedNeedle style")
        let previousStyle = printed.value as? String
        printed.tap()
        XCTAssertNotEqual(printed.value as? String, previousStyle)
        try tap("Show theme previews")
        try tap("Show theme menu")
        try tap("Settings")
        try tap("Themes")
        try requireVisible(printed, "restore appearance preference")
        XCTAssertNotEqual(printed.value as? String, previousStyle)
        printed.tap()
        XCTAssertEqual(printed.value as? String, previousStyle)
        try tap("Settings")
        // Keep the mini-player and navigation floating through the album paging check.
        try tap("Navigation bar and start screen")
        try tap("Docked")
        XCTAssertTrue(button("Docked").isSelected)
        try tap("Floating")
        XCTAssertTrue(button("Floating").isSelected)
        if #available(iOS 18.0, *), UIDevice.current.userInterfaceIdiom == .phone {
            let minimize = app.switches["phone-minimize-dock"].firstMatch
            try requireVisible(minimize, "minimize floating navigation while scrolling")
            XCTAssertEqual(minimize.value as? String, "1")
            try setMinimize(minimize, to: false)
            try setMinimize(minimize, to: true)
        }
        try tap("Settings")
        try tap("Settings")
        try tap("Layouts")
        try tap("Now Playing layout")
        try requireVisible(button("Add item"), "phone editor opens directly")
        #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
        try tap("Layout library")
        try tap("Studio 33")
        try tap("Finish only")
        try tap("Next layout")
        try requireVisible(app.staticTexts["Tape deck"].firstMatch, "paging reaches Tape deck")
        XCTAssertTrue(button("Finish only").isSelected)
        try tap("Previous layout")
        XCTAssertTrue(button("Finish only").isSelected)
        try tap("Full layout")
        try tap("Next layout")
        XCTAssertTrue(button("Full layout").isSelected)
        try tap("Apply to draft")
        try tap("Style")
        try tap("Lock Artwork")
        try requireVisible(button("Unlock Artwork"), "layer lock survives on the draft")
        try tap("Unlock Artwork")
        try tap("Use changes")
        try requireVisible(button("Undo"), "undo the whole tape deck in one step")
        try tap("Undo")
        for name in ["Add item", "Edit item", "Style", "Buttons"] {
            let action = button(name)
            try requireVisible(action, name)
            XCTAssertTrue(action.isHittable, name)
            XCTAssertGreaterThanOrEqual(action.frame.width, 44, name)
            XCTAssertGreaterThanOrEqual(action.frame.height, 44, name)
        }
        try tap("Preview")
        let rail = app.descendants(matching: .any)["preview-player-timeline"].firstMatch
        try requireVisible(rail, "full-width timeline in the unedited preview")
        XCTAssertGreaterThan(rail.frame.width, app.frame.width * 0.75)
        XCTAssertFalse(app.descendants(matching: .any)["preview-sleep-timer"].firstMatch.exists)
        do {
            let menu = app.descendants(matching: .any)["player-sample-text"].firstMatch
            let caption = app.descendants(matching: .any)["preview-player-title"].firstMatch
            try requireVisible(menu, "preview text selector")
            XCTAssertTrue(menu.isHittable)
            XCTAssertGreaterThanOrEqual(menu.frame.height, 44)
            menu.tap()
            try tap("Long title")
            try requireVisible(caption, "title in preview")
            XCTAssertEqual(caption.value as? String, "A bright new morning in a small room overlooking the Pacific")
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let last = app.descendants(matching: .any)["preview-player-queue"].firstMatch
            try requireVisible(last, "last portrait row on a short landscape screen")
            XCTAssertGreaterThan(last.frame.height, 0)
            XCTAssertLessThanOrEqual(last.frame.maxY, app.frame.maxY + 1)
            XCTAssertTrue(button("Back to editing").isHittable)
            XCTAssertTrue(menu.isHittable)
            menu.tap()
            try tap("Standard")
            XCTAssertEqual(caption.value as? String, "Midnight Lines")
        }
        try tap("Back to editing")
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
        XCTAssertTrue(title.isSelected)
        try tap("Undo")
        XCTAssertTrue(title.isSelected)
        XCTAssertEqual(title.frame.midY, titleY, accuracy: 1)
        XCTAssertEqual(artist.frame.midY, artistY, accuracy: 1)
        try tap("Edit item")
        try tap("Apply item")
        try requireVisible(button("Add item"), "edited item returns to layout")
        try tap("Add item")
        try tap("Category")
        try tap("Artwork & widgets")
        try tap("Clock")
        try tap("Apply item")
        try requireVisible(button("Undo"), "added item returns to layout")
        XCTAssertTrue(button("Clock").isSelected)
        try tap("Undo")
        XCTAssertTrue(title.isSelected)
        try tap("Redo")
        XCTAssertTrue(button("Clock").isSelected)
        try tap("Remove Clock")
        try tap("Undo")
        XCTAssertTrue(button("Clock").isSelected)
        try tap("Apply layout")
        try tap("Now Playing layout")
        try requireVisible(button("Clock"), "clock persisted on reopening the layout")
        try tap("Exit")
        try tap("Settings")
        try tap("Playback")
        try tap("Streaming quality")
        let cellularBuffer = app.switches["Buffer full songs on cellular"].firstMatch
        try requireVisible(cellularBuffer, "cellular buffering preference")
        XCTAssertEqual(cellularBuffer.value as? String, "1")
        cellularBuffer.tap()
        XCTAssertEqual(cellularBuffer.value as? String, "0")
        try tap("Settings")
        try tap("Streaming quality")
        XCTAssertEqual(cellularBuffer.value as? String, "0")
        cellularBuffer.tap()
        XCTAssertEqual(cellularBuffer.value as? String, "1")
        try tap("Check conversion again")
        try requireVisible(app.staticTexts["DN can convert streams for both profiles."], "conversion recheck")
        try tap("Settings")
        try tap("Settings")
        try openLowerSettingsCard("App")
        try tap("Siri & Shortcuts")
        try requireVisible(app.staticTexts["Set Music EQ"], "listener music preset shortcut")
        try tap("Music presets")
        try requireVisible(app.staticTexts["Bass Boost"], "built-in preset options")
        try tap("Close")
        try tap("Troubleshooting")
        try requireVisible(button("Review report"), "diagnostics consent")
        XCTAssertFalse(button("Save file").exists)
        try tap("Review report")
        try requireVisible(button("Save file"), "reviewed report")
        try tap("Close")
        try tap("Settings")
        try openLowerSettingsCard("Server administration")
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
        try tap("Settings")
        try openLowerSettingsCard("App")
        try tap("Library statistics")
        let trackTotal = app.descendants(matching: .any).matching(
            NSPredicate(format: "label BEGINSWITH %@", "Playable tracks")).firstMatch
        try requireVisible(trackTotal, "library statistics from DN")
        try tap("Close")
        try tap("Settings")
        try openLowerSettingsCard("Account")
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
        try tap("Exit")
        #endif
        try tap("Settings")
        try tap("Back")
    }

    private func checkPlayerVisualizer(_ more: XCUIElement, rail: XCUIElement) throws {
        let before = rail.frame
        more.tap()
        try tap("Audio")
        try tap("Playback visualizer")
        try tap("Immersive")
        try requireVisible(button("Silk Current"), "live visual styles")
        XCTAssertFalse(button("Turntable · Walnut").exists)
        XCTAssertFalse(button("CD · Clear lid").exists)
        XCTAssertFalse(button("Cassette · Original").exists)
        try tap("Silk Current")
        // Use the paused fixture. Style changes should never start playback.
        let surface = app.descendants(matching: .any)["playback-visualizer"].firstMatch
        try requireVisible(surface, "configured visualizer on the artwork tile")
        XCTAssertEqual(rail.frame.width, before.width, accuracy: 1)
        XCTAssertEqual(rail.frame.minY, before.minY, accuracy: 1)
        surface.press(forDuration: 0.8)
        try tap("Old School")
        try tap("Vector Scope")
        try requireVisible(surface, "alternate style")
        XCTAssertEqual(surface.label, "Vector Scope")
        surface.press(forDuration: 0.8)
        try requireVisible(button("Peak Parade"), "return to active category")
        try tap("Use layout or cover")
        let restored = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: surface)
        XCTAssertEqual(XCTWaiter.wait(for: [restored], timeout: 5), .completed)
        try requireVisible(more, "back to artwork")
        XCTAssertEqual(rail.frame.width, before.width, accuracy: 1)
        XCTAssertEqual(rail.frame.minY, before.minY, accuracy: 1)
        XCTAssertFalse(button("Pause").exists)
    }

    private func checkPlayerAudio(_ more: XCUIElement) throws {
        let favorite = app.buttons["song-favorite"].firstMatch
        let stars = (1...5).map { button($0 == 1 ? "Rate 1 star" : "Rate \($0) stars") }
        let controls = [favorite] + stars
        for item in controls { try requireVisible(item, "favorite and rating controls") }
        for (index, item) in controls.enumerated() {
            XCTAssertGreaterThanOrEqual(item.frame.width, 44)
            XCTAssertGreaterThanOrEqual(item.frame.height, 44)
            for previous in controls.prefix(index) {
                XCTAssertTrue(item.frame.intersection(previous.frame).isEmpty, "Feedback targets overlap")
            }
        }
        try tap("Audio")
        try requireVisible(button("Sleep timer"), "timer remains available in More > Audio")
        try tap("Signal path")
        try tap("Streaming quality")
        try requireVisible(app.switches["Buffer full songs on cellular"], "quality shortcut opens the detail")
        try tap("Settings")
        try requireVisible(app.textFields["Search settings"], "back to the settings directory from Signal path")
        try requireVisible(button("Playback"), "playback category after closing the quality shortcut")
        try tap("Back")
        try requireVisible(more, "return from audio settings to the paused player")
        XCTAssertFalse(button("Mix").exists, "the dismissed player menu must stay closed")
    }

    private func checkOfflineSwitch() throws {
        try tap("Settings")
        let shortcut = app.buttons["settings-storage-shortcut"].firstMatch
        try requireVisible(shortcut, "online status opens Downloads & storage")
        XCTAssertGreaterThanOrEqual(shortcut.frame.height, 44)
        shortcut.tap()
        let mode = app.switches["Offline mode"].firstMatch
        try requireVisible(mode, "offline switch in Storage")
        XCTAssertEqual(mode.value as? String, "0")
        for value in ["1", "0"] {
            mode.tap()
            let updated = expectation(for: NSPredicate { _, _ in
                mode.exists && mode.isHittable && mode.value as? String == value
            }, evaluatedWith: mode)
            wait(for: [updated], timeout: 8)
            XCTAssertFalse(shortcut.exists && shortcut.isHittable, "the open category must not link to itself")
            try requireVisible(app.staticTexts["Downloads & storage"].firstMatch, "storage remains open")
        }
        try tap("Settings")
        try requireVisible(shortcut, "status shortcut on the settings directory")
        try tap("Back")
    }

    // SwiftUI can expose the entire labeled row as the switch. Its center
    // falls between the label and the actual thumb on a narrow iPhone.
    private func setMinimize(_ toggle: XCUIElement, to enabled: Bool) throws {
        XCTAssertTrue(toggle.isHittable)
        let right = toggle.coordinate(withNormalizedOffset: CGVector(dx: 1, dy: 0.5))
        right.withOffset(CGVector(dx: -22, dy: 0)).tap()
        let changed = expectation(for: NSPredicate(format: "value == %@", enabled ? "1" : "0"), evaluatedWith: toggle)
        wait(for: [changed], timeout: 5)
    }

    @MainActor private func checkDockSwipes(_ mini: XCUIElement, paused: String) throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return }
        let home = app.buttons["phone-tab-home"]
        let library = app.buttons["phone-tab-library"]
        try requireVisible(home, "Home dock button")
        try requireVisible(library, "Library dock button")
        home.tap()
        let settings = button("Settings")
        try requireVisible(settings, "Home header before switching sections")
        let tabFrame = home.frame
        let miniFrame = mini.frame
        let tabs = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "phone-tab-")).allElementsBoundByIndex
        XCTAssertGreaterThanOrEqual(tabs.count, 2)
        for tab in tabs {
            XCTAssertTrue(tab.isHittable)
            XCTAssertGreaterThanOrEqual(tab.frame.width, 44)
            XCTAssertGreaterThanOrEqual(tab.frame.height, 44)
            XCTAssertTrue(app.frame.insetBy(dx: -1, dy: -1).contains(tab.frame))
            XCTAssertLessThanOrEqual(miniFrame.maxY, tab.frame.minY + 1)
        }
        // Use the header so horizontal album shelves retain their own gestures.
        let y = settings.frame.midY - app.frame.minY
        let left = app.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 0)).withOffset(CGVector(dx: 0, dy: y))
        let right = left.withOffset(CGVector(dx: app.frame.width * 0.45, dy: 0))
        for (start, end, target) in [(right, left, library), (left, right, home)] {
            start.press(forDuration: 0.08, thenDragTo: end)
            let selected = expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: target)
            wait(for: [selected], timeout: 5)
            XCTAssertEqual(home.frame.midX, tabFrame.midX, accuracy: 1)
            XCTAssertEqual(home.frame.midY, tabFrame.midY, accuracy: 1)
            XCTAssertEqual(mini.frame, miniFrame)
            XCTAssertEqual(mini.value as? String, paused)
            XCTAssertTrue(mini.isHittable)
        }
    }

    private func checkPlayerSwipes(_ mini: XCUIElement, paused: String) throws {
        mini.tap()
        let rail = app.descendants(matching: .any)["player-seek-rail"]
        try requireVisible(rail, "seekable paused song")
        try tap("Rate 3 stars")
        try tap("Clear rating")
        try requireVisible(button("Rate 3 stars"), "restored unrated player")
        try tap("Add to favorites")
        try tap("Remove favorite")
        try requireVisible(button("Add to favorites"), "restored unliked player")
        let art = app.coordinate(withNormalizedOffset: CGVector(dx: 0.48, dy: 0.41))
        art.press(forDuration: 0.08, thenDragTo: art.withOffset(CGVector(dx: 0, dy: -135)))
        try requireVisible(button("Queue options"), "swipe up on artwork")
        try tap("Back")
        try requireVisible(rail, "return to paused player after artwork swipe")
        app.swipeUp(velocity: .fast)
        try requireVisible(button("Queue options"), "fast swipe up on Now Playing")
        try tap("Back")
        try requireVisible(rail, "return to paused player after fast swipe")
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

    @MainActor private func checkSearchCategory() throws {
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
        try checkAbovePlayer(button("More for Northbound"), "album opened from Search", swipes: 4)
        try tap("Home")
        try tap("Search")
        try requireVisible(button("More for Northbound"), "return to open Search album")
        try tap("Back")
        try requireVisible(button("First Light"), "return to Search results")
        XCTAssertEqual(picker.value as? String, "Albums")
        XCTAssertEqual(field.value as? String, "First")
        try tap("Clear search")
        try requireVisible(button("Return Trip"), "all albums after clearing the query")
        try checkAlbumPaging(withAlphabet: false)
        XCTAssertEqual(picker.value as? String, "Albums")
        picker.tap()
        try tap("Top results")
        XCTAssertEqual(picker.value as? String, "Top results")
    }

    private func checkArtistNavigation() throws {
        try tap("Artists")
        try tap("Band")
        let back = app.buttons["artist-navigation-back"]
        let pin = app.buttons["artist-navigation-pin"]
        try requireVisible(back, "artist overview navigation")
        XCTAssertFalse(pin.exists, "the overview already has Pin in Artist actions")
        let all = app.buttons["artist-library-all"]
        try checkAbovePlayer(all, "artist album list shortcut", swipes: 5)
        all.tap()
        try requireVisible(pin, "pin on the secondary artist page")
        let category = app.buttons["artist-section-picker"]
        try requireVisible(category, "artist categories in one menu")
        XCTAssertTrue(category.isHittable)
        XCTAssertEqual(category.value as? String, "Albums")
        XCTAssertGreaterThanOrEqual(category.frame.height, 44)
        let release = button("Release type · All releases")
        try requireVisible(release, "artist album section")
        XCTAssertTrue(release.isHittable, "the list starts at its own controls")
        let first = button("First Light")
        try checkAbovePlayer(first, "first artist album", swipes: 4)
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.68))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
        for _ in 0..<4 where first.isHittable {
            start.press(forDuration: 0.06, thenDragTo: end)
        }
        XCTAssertFalse(first.isHittable, "the scroll must actually move the list")
        XCTAssertTrue(back.isHittable)
        XCTAssertTrue(pin.isHittable)
        XCTAssertLessThan(back.frame.minX - app.frame.minX, 64)
        XCTAssertEqual(back.frame.midY, pin.frame.midY, accuracy: 2)
        back.tap()
        try requireVisible(button("Band"), "return to the artist list")
        try tap("Back")
        try requireVisible(button("Albums"), "return to Library")
    }

    @MainActor private func checkLibraryFilter() throws {
        for enabled in [true, false] {
            try tap("Library filters")
            let option = button("Show offline music")
            try requireVisible(option, "offline library menu item")
            XCTAssertTrue(option.isEnabled)
            option.tap()
            let notice = app.staticTexts["Offline music only"].firstMatch
            let changed = expectation(for: NSPredicate { _, _ in notice.exists == enabled }, evaluatedWith: notice)
            wait(for: [changed], timeout: 8)
        }
    }

    @MainActor private func checkGenreActions() throws {
        try tap("Genres")
        try tap("Jazz")
        try requireVisible(button("More for Second signal"), "genre track loaded")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label MATCHES %@", "More for [0-9]+ tracks?")).firstMatch.exists)
        try tap("More actions")
        for action in ["Genre radio", "Explore genre", "Select tracks", "Play next",
                       "Add to Up Next", "Add to queue", "Add to playlist"] {
            try requireVisible(button(action), "genre action: " + action)
            XCTAssertTrue(button(action).isEnabled)
        }
        try tap("Select tracks")
        try tap("Cancel selection")
        try tap("Back")
        try requireVisible(button("Jazz"), "genre list after Back")
        try tap("Back")
        try requireVisible(button("Albums"), "Library after closing Genres")
    }

    @MainActor private func checkRecentlyAdded() throws {
        let link = button("Recently added")
        try checkAbovePlayer(link, "Recently added in Library", swipes: 4)
        link.tap()
        let title = app.staticTexts["Recently added"]
        let back = button("Back")
        try requireVisible(title, "Recently added category title")
        try requireVisible(back, "Back chevron in the category header")
        XCTAssertLessThan(back.frame.maxX, title.frame.minX)
        XCTAssertEqual(back.frame.midY, title.frame.midY, accuracy: 2)
        let first = button("First Light")
        let second = button("Return Trip")
        try requireVisible(first, "first added album")
        try requireVisible(second, "second added album")
        XCTAssertEqual(first.frame.minY, second.frame.minY, accuracy: 2, "default album grid")
        try requireVisible(button("More options"), "album toolbar")
        XCTAssertFalse(button("Sort").exists, "Recently added keeps newest-first order")
        // Exercise the real menu twice, including its checked state, and restore the fixture.
        let regularHeight = first.frame.height
        for compact in [true, false] {
            try tap("More options")
            let rows = button("Compact rows")
            try requireVisible(rows, "density menu item")
            XCTAssertTrue(rows.isEnabled)
            rows.tap()
            let resized = expectation(for: NSPredicate { _, _ in
                guard first.exists, first.frame.height > 0 else { return false }
                return compact ? first.frame.height < regularHeight : abs(first.frame.height - regularHeight) < 1
            }, evaluatedWith: first)
            wait(for: [resized], timeout: 8)
        }
        back.tap()
        try requireVisible(button("Albums"), "Back from Recently added returns to Library")
    }

    @MainActor private func checkAlbumTurns() throws {
        try tap("Library")
        try checkLibraryFilter()
        try checkArtistNavigation()
        try checkGenreActions()
        try checkRecentlyAdded()
        try tap("Albums")
        let first = button("First Light")
        let second = button("Return Trip")
        try requireVisible(first, "first selectable album")
        try requireVisible(second, "second selectable album")
        first.press(forDuration: 0.7, thenDragTo: second)
        try requireVisible(app.staticTexts["2 selected"], "select two albums in the grid")
        try checkAbovePlayer(button("More selection actions"), "album selection overflow")
        try checkAbovePlayer(button("Cancel selection"), "cancel selection")
        if UIDevice.current.userInterfaceIdiom == .phone {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let cancel = button("Cancel selection")
            let overflow = button("More selection actions")
            let compact = expectation(for: NSPredicate { [self] _, _ in
                app.frame.width > app.frame.height && cancel.isHittable && overflow.isHittable &&
                    abs(cancel.frame.midY - overflow.frame.midY) < 4
            }, evaluatedWith: app)
            wait(for: [compact], timeout: 8)
            try checkAbovePlayer(overflow, "compact selection actions")
            overflow.tap()
            try requireVisible(button("Play next"), "Play next in compact overflow")
            try tap("Clear")
            try requireVisible(app.staticTexts["0 selected"], "clear the selection without playing")
        }
        try tap("Cancel selection")
        try requireVisible(first, "return to the same category")
        try tap("More options")
        try requireVisible(button("Play next"), "category queue action")
        try tap("Play next")
        try requireVisible(button("Cancel"), "confirm the batch before changing the queue")
        try tap("Cancel")
        try tap("First Light")
        try requireVisible(button("More for Northbound"), "first album song")
        let albumBack = app.buttons["album-navigation-back"]
        try requireVisible(albumBack, "library album navigation")
        XCTAssertLessThan(albumBack.frame.minX - app.frame.minX, 64)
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
        if #available(iOS 18.0, *), UIDevice.current.userInterfaceIdiom == .phone {
            let expand = app.buttons["phone-dock-expand"]
            start.press(forDuration: 0.08, thenDragTo: end)
            try requireVisible(expand, "scrolling albums minimizes the bar")
            XCTAssertTrue(expand.isHittable)
            end.press(forDuration: 0.08, thenDragTo: start)
            try requireVisible(app.buttons["phone-tab-library"], "scrolling back expands the bar")
        }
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

        if UIDevice.current.userInterfaceIdiom == .phone {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let mini = app.buttons["mini-player-track"]
            let landscape = expectation(for: NSPredicate { [self] _, _ in
                app.frame.width > app.frame.height && mini.isHittable
            }, evaluatedWith: app)
            wait(for: [landscape], timeout: 8)
            try checkAlbumPaging(withAlphabet: true)
        } else {
            try checkAlbumPaging(withAlphabet: true)
        }
    }

    // A footer can be in the accessibility tree or visible during a bounce
    // but still be covered once the scroll view has settled.
    private func checkAbovePlayer(_ item: XCUIElement, _ label: String, swipes: Int = 0) throws {
        let mini = app.buttons["mini-player-track"]
        try requireVisible(mini, "mini-player for " + label)
        // The landscape mini-player may begin above 69% of the screen.
        let safeStart = (mini.frame.minY - app.frame.minY - 12) / max(1, app.frame.height)
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: min(0.69, safeStart)))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.30))
        for _ in 0..<swipes {
            if item.exists && item.isHittable && item.frame.maxY <= mini.frame.minY { break }
            start.press(forDuration: 0.06, thenDragTo: end)
        }
        try requireVisible(item, label)
        XCTAssertTrue(item.isHittable, label)
        XCTAssertLessThanOrEqual(item.frame.maxY, mini.frame.minY, label)
    }

    @MainActor private func revealRequestItem(_ item: XCUIElement, in list: XCUIElement,
                                              mini: XCUIElement, footer: Bool) throws {
        try requireVisible(list, "Requests scroll surface")
        try requireVisible(mini, "Requests mini-player")
        // The track button is inset inside the mini-player. Starting a drag
        // at its top edge hits the player itself, especially in landscape.
        // Recalculate the usable strip after the dock changes height.
        if !footer { _ = item.waitForExistence(timeout: 2) }
        for _ in 0..<(footer ? 30 : 12) {
            let viewport = list.frame
            let height = min(viewport.maxY, mini.frame.minY - 8) - viewport.minY
            guard height >= 44 else {
                XCTFail("No room to reach a request action")
                throw JourneyError.missing
            }
            let frame = item.exists ? item.frame : .zero
            if !frame.isEmpty && (!footer || item.isHittable) &&
                frame.minY >= viewport.minY && frame.maxY <= viewport.minY + height { return }
            let top = app.coordinate(withNormalizedOffset: .zero).withOffset(
                CGVector(dx: viewport.midX - app.frame.minX, dy: viewport.minY - app.frame.minY))
            let low = top.withOffset(CGVector(dx: 0, dy: height * 0.80))
            let high = top.withOffset(CGVector(dx: 0, dy: height * 0.10))
            let middle = top.withOffset(CGVector(dx: 0, dy: height * 0.45))
            // Two admin links follow History. A fast swipe can pass its pager.
            if (!frame.isEmpty && frame.minY < viewport.minY) ||
                (frame.isEmpty && footer && button("Approvals").exists && button("Approvals").isHittable) {
                high.press(forDuration: 0.06, thenDragTo: middle, withVelocity: .slow, thenHoldForDuration: 0.2)
            } else if !footer || (!frame.isEmpty && frame.minY < viewport.minY + height) {
                low.press(forDuration: 0.06, thenDragTo: middle, withVelocity: .slow, thenHoldForDuration: 0.2)
            } else {
                low.press(forDuration: 0.06, thenDragTo: high, withVelocity: .fast, thenHoldForDuration: 0)
            }
        }
        XCTFail("Could not reach Requests item \(item)")
        throw JourneyError.missing
    }

    @MainActor private func checkRequestPaging(_ mini: XCUIElement, paused: String) throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return }
        try tap("Requests")
        let activity = app.scrollViews["request-activity-scroll"].firstMatch
        try revealRequestItem(app.staticTexts["Waiting for Signal"], in: activity, mini: mini, footer: false)
        do {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let landscape = expectation(for: NSPredicate { [self] _, _ in
                app.frame.width > app.frame.height && mini.isHittable
            }, evaluatedWith: app)
            wait(for: [landscape], timeout: 8)
            // My active is unpaged. History and DN Downloads have independent pages.
            for (list, pager, title) in [(activity, "request-history", "Imported album"),
                                         (app.scrollViews["dn-download-scroll"].firstMatch, "dn-download", "Finished album")] {
                if pager == "dn-download" { try tap("Downloads") }
                for (action, expected) in [("next", 31), ("previous", 1)] {
                    let control = app.buttons[pager + "-" + action].firstMatch
                    try revealRequestItem(control, in: list, mini: mini, footer: true)
                    try checkAbovePlayer(control, pager + " " + action)
                    XCTAssertTrue(control.isEnabled)
                    control.tap()
                    let row = app.staticTexts[title + " " + String(expected)]
                    try revealRequestItem(row, in: list, mini: mini, footer: false)
                }
                XCTAssertEqual(mini.value as? String, paused)
            }
            try tap("Activity")
            try requireVisible(activity, "return from DN Downloads")
        }
        try tap("Home")
        try requireVisible(button("Settings"), "Home after the Requests round trip")
    }

    @MainActor private func checkAlbumPaging(withAlphabet: Bool) throws {
        if withAlphabet {
            let alphabet = app.descendants(matching: .any).matching(
                NSPredicate(format: "label == %@", "Jump to letter")
            ).firstMatch
            try requireVisible(alphabet, "album alphabet index")
            XCTAssertLessThanOrEqual(alphabet.frame.maxY, app.buttons["mini-player-track"].frame.minY)
        }
        let more = app.buttons["library-results-load-more"]
        try checkAbovePlayer(more, "album paging button", swipes: 22)
        more.tap()
        let last = button("Studio take 43")
        try checkAbovePlayer(last, "last album after loading the second page", swipes: 4)
        XCTAssertFalse(more.exists)
        let expand = app.buttons["phone-dock-expand"]
        if expand.exists {
            let mini = app.buttons["mini-player-track"]
            XCTAssertTrue(expand.isHittable)
            XCTAssertGreaterThanOrEqual(expand.frame.width, 44)
            XCTAssertLessThanOrEqual(expand.frame.maxX, mini.frame.minX)
            expand.tap()
            try requireVisible(app.buttons["phone-tab-home"], "tap the compact tab to reopen navigation")
            XCTAssertTrue(mini.isHittable)
            // A corrective swipe would hide the regression by minimizing again.
            try checkAbovePlayer(last, "last album stays visible when the full dock returns")
            XCTAssertFalse(expand.exists)
        }
    }

    @MainActor private func checkPlaylistCreationSheet() throws {
        try tap("Library")
        try tap("Playlists")
        try requireVisible(button("A smart mix"), "DN smart playlist in main list")
        try requireVisible(button("Z studio set"), "regular playlist in main list")
        XCTAssertFalse(app.staticTexts["DN smart playlists"].exists)
        let selected = app.staticTexts["1 selected"]
        button("Z studio set").press(forDuration: 0.8)
        try requireVisible(selected, "hold selects a regular playlist without opening it on release")
        try tap("More selection actions")
        try tap("Move to folder")
        try requireVisible(button("New folder"), "new folder offered for the selected playlist")
        try tap("Close")
        try requireVisible(button("A smart mix"), "dismiss folder choice to the same grid")
        XCTAssertFalse(selected.exists)
        button("A smart mix").press(forDuration: 0.7)
        try requireVisible(selected, "select the smart playlist before sorting")
        try tap("Title ↑")
        try requireVisible(button("Title ↓"), "playlist order reversed")
        XCTAssertFalse(selected.exists, "a batch must not refer to the previous visible order")
        try tap("Title ↓")
        button("A smart mix").press(forDuration: 0.7)
        try requireVisible(selected, "select the smart playlist before changing folders")
        try tap("Playlist folders")
        try requireVisible(button("Studio folder"), "folders appear alongside unfiled playlists")
        try requireVisible(button("A smart mix"), "smart playlists remain at the root")
        try tap("Studio folder")
        try requireVisible(button("Folder order"), "folder ordering")
        XCTAssertFalse(selected.exists, "changing folders must end the previous selection")
        try requireVisible(button("Z studio set"), "filed playlist")
        XCTAssertFalse(button("A smart mix").isHittable, "A smart playlist sharing a raw ID must stay outside the folder")
        try tap("Import playlist")
        try requireVisible(button("Choose playlist file"), "file import remains the default")
        let spotify = app.segmentedControls.buttons["Spotify"]
        try requireVisible(spotify, "Spotify source")
        spotify.tap()
        try tap("Show playlists")
        try requireVisible(button("Liked Songs"), "linked account likes")
        try tap("Morning playlist")
        try requireVisible(button("Replace songs"), "replacement must be confirmed")
        try tap("Cancel")
        try tap("Close")
        try requireVisible(button("Folder order"), "cancelled import returns to the same folder")
        try tap("Back")
        try requireVisible(button("A smart mix"), "folder Back returns to the playlist root")
        try requireVisible(button("Studio folder"), "root still shows folders")
        try tap("Playlist folders")
        try requireVisible(button("Z studio set"), "exit folder view to see all playlists")
        for _ in 0..<2 {
            try tap("More playlist options")
            let compact = button("Compact rows")
            try requireVisible(compact, "playlist density control")
            XCTAssertTrue(compact.isEnabled)
            compact.tap()
            XCTAssertTrue(compact.waitForNonExistence(timeout: 5))
        }
        try tap("More playlist options")
        try tap("New folder")
        try requireVisible(app.textFields["Folder name"], "create directly from the playlist menu")
        try tap("Close")
        try tap("More for A smart mix")
        try tap("Edit smart playlist")
        let existing = app.textFields["Playlist name"].firstMatch
        try requireVisible(existing, "direct edit of the selected DN smart playlist")
        XCTAssertEqual(existing.value as? String, "A smart mix")
        try requireVisible(button("Save to DN"), "legacy DN rating editor")
        XCTAssertFalse(button("Save on device").exists)
        try tap("Cancel")
        try requireVisible(button("New playlist"), "cancel returns directly to Playlists")
        try tap("A smart mix")
        try tap("Playlist actions")
        try tap("Edit smart playlist")
        try requireVisible(existing, "edit within the playlist action sheet")
        XCTAssertEqual(existing.value as? String, "A smart mix")
        // Saving unchanged legacy rules rechecks the original without a write.
        try tap("Save to DN")
        try requireVisible(button("More for First signal"), "save returns directly to the playlist tracks")
        try tap("Back")
        try requireVisible(button("New playlist"), "return to the playlist browser")
        try tap("New playlist")
        let regular = app.segmentedControls.buttons["Regular"]
        try requireVisible(regular, "regular playlist default")
        XCTAssertTrue(regular.isSelected)
        XCTAssertFalse(button("Create playlist").isEnabled)
        let smart = app.segmentedControls.buttons["Smart"]
        try requireVisible(smart, "smart playlist option")
        smart.tap()
        let name = app.textFields["Playlist name"].firstMatch
        try requireVisible(name, "new playlist name")
        name.tap()
        name.typeText("Mixed test")
        try tap("Set rules")
        try requireVisible(button("Favorites, audio and sort"), "rules within the sheet")
        XCTAssertEqual(name.value as? String, "Mixed test")
        try tap("Cancel")
        try requireVisible(button("New playlist"), "same Playlists screen after cancellation")
        try tap("Back")
        try tap("Home")
    }

    private func revealShortcuts(_ label: String = "By ear") throws {
        // The lazy grid only mounts visible rows. The mini-player also reduces
        // the usable height after returning with a queue.
        let target = button(label)
        for _ in 0..<6 {
            if target.waitForExistence(timeout: 1), target.isHittable { return }
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.64))
            let distance: CGFloat = target.exists && target.frame.midY < app.frame.midY ? 180 : -180
            start.press(forDuration: 0.08, thenDragTo: start.withOffset(CGVector(dx: 0, dy: distance)))
        }
        try requireVisible(target, "Discover shortcut " + label)
        XCTAssertTrue(target.isHittable, label)
    }

    private func checkDiscoverGenres() throws {
        try revealShortcuts("Find a genre")
        try requireVisible(button("Electronic"), "first genre shortcut")
        XCTAssertFalse(button("Ambient").exists, "The complete genre list belongs in the picker")
        try tap("Find a genre")
        let field = app.textFields["Genre name"]
        try requireVisible(field, "filter all genres")
        field.tap()
        field.typeText("cafe")
        try requireVisible(button("Café"), "accent-insensitive genre match")
        try tap("Clear search")
        field.tap()
        field.typeText("jazz")
        try requireVisible(button("Acid Jazz"), "substring genre match")
        try tap("Jazz")
        try requireVisible(button("Library tracks"), "selected genre guide")
        try tap("Back")
        try revealShortcuts("Find a genre")
    }

    private func tapSoundMatch(_ title: String) throws {
        // A plain SwiftUI button can have an empty spacer at its midpoint.
        // Hit the actual song title, including on wide simulators.
        let label = button(title).staticTexts[title].firstMatch
        try requireVisible(label, title)
        label.tap()
    }

    private func tap(_ label: String) throws {
        // The underlying Home toolbar remains mounted during a Settings push.
        // Only the foreground Settings button can navigate back to its parent.
        let item = label == "Settings"
            ? app.buttons.matching(NSPredicate(format: "label == %@ AND isEnabled == true", label)).firstMatch
            : button(label)
        if ["Home", "Library", "Discover", "Requests", "Search"].contains(label), !item.exists || !item.isHittable {
            let expand = app.buttons["phone-dock-expand"]
            if expand.exists && expand.isHittable { expand.tap() }
        }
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
        try select("Filter", toward: [.left, .left, .down])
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
        let list = "Show all · This week"
        let external = "Preview Outside · Band"
        #if os(tvOS)
        let owned = "Preview First Light · Band"
        try select(list)
        try select(external)
        #else
        // The header arrives before the async shelf. Verify it can actually
        // be tapped after the page has settled, not just found in the tree.
        let shelf = button(list)
        try requireVisible(shelf, "weekly shelf")
        if app.frame.width >= 768 {
            // The iPad cover is capped at 520 points. Its leading corner
            // can be hundreds of points away from the navigation target.
            let pick = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Outside")).firstMatch
            try requireVisible(pick, "Discover album on the iPad shelf")
            pick.tap()
            try requireVisible(button("More options for Outside"), "opened the recommendation")
            let back = app.buttons["album-navigation-back"]
            try requireVisible(back, "pinned album navigation")
            XCTAssertTrue(back.isHittable)
            XCTAssertLessThan(back.frame.minX - app.frame.minX, 64)
            let origin = back.frame.origin
            app.swipeUp()
            XCTAssertEqual(back.frame.minY, origin.y, accuracy: 2)
            XCTAssertTrue(back.isHittable)
            back.tap()
            try requireVisible(shelf, "return to Discover from the recommendation")
        }
        let ready = expectation(for: NSPredicate { _, _ in shelf.isHittable }, evaluatedWith: shelf)
        wait(for: [ready], timeout: 8)
        shelf.tap()
        try requireVisible(button(external), "preview is the primary action on an unowned pick")
        try requireVisible(button("Save for later · Outside · Band"), "bookmark on an eligible pick")
        try tap("More actions · Outside · Band")
        try requireVisible(button("Know it already"), "feedback directly available in the pick menu")
        try tap("Artist")
        try tap("Pin to Home")
        try tap("Unpin from Home")
        try requireVisible(button("Pin to Home"), "catalog pin toggled without leaving the artist")
        try tap("Artist view")
        try tap("Top songs")
        let hit = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "First signal")).firstMatch
        try requireVisible(hit, "playable chart entry after a preview")
        XCTAssertFalse(button("Follow on DN").exists)
        try tap("Reload follow status")
        try tap("Following on DN")
        let pending = app.alerts.firstMatch
        try requireVisible(pending.staticTexts["Unfollowing also cancels the pending request for automatic downloads on DN."],
                           "pending automatic download request")
        pending.buttons["Cancel"].tap()
        try requireVisible(hit, "follow retry kept the selected artist chart")
        // Wait for the confirmation alert to finish dismissing before holding
        // the playable row. Aim inside the row, away from accessory controls.
        let dismissed = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: pending)
        wait(for: [dismissed], timeout: 5)
        XCTAssertTrue(hit.isHittable)
        hit.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.5)).press(forDuration: 1.1)
        let count = app.staticTexts["1 selected"]
        try requireVisible(count, "long press in artist chart")
        try tap("Select loaded")
        try requireVisible(count, "preview excluded from selection")
        XCTAssertFalse(app.staticTexts["2 selected"].exists)
        try tap("Back")
        try requireVisible(hit, "Back cancels without closing artist")
        XCTAssertFalse(button("Cancel selection").exists)
        XCTAssertFalse(app.buttons["mini-player-track"].exists)
        try tap("Back")
        try tap(external)
        #endif
        try requireVisible(app.staticTexts["No sample available for this selection."], "unavailable catalog preview")
        #if os(tvOS)
        try select("Close")
        let dismissed = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: button("Close"))
        wait(for: [dismissed], timeout: 5)
        try select(owned, toward: [.down])
        #else
        try tap("Close")
        try requireVisible(button("Play album First Light · Band"), "owned album's primary action")
        try tap("More actions · First Light · Band")
        try tap("Preview")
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
        // Opt in with TEST_RUNNER_OTOHARI_WEEKLY_REFRESH_TEST=1 on xcodebuild.
        if ProcessInfo.processInfo.environment["OTOHARI_WEEKLY_REFRESH_TEST"] == "1" {
            try checkPreparingWeek(list, external)
        }
    }

    private func checkPreparingWeek(_ list: String, _ external: String) throws {
        #if os(tvOS)
        try select(list)
        #else
        try tap(list)
        #endif
        try requireVisible(button(external), "current picks before a manual refresh")
        try setFixture("prepare-week", body: "prepare")
        #if os(tvOS)
        try select("Refresh")
        #else
        try tap("Refresh")
        #endif
        let previous = button("Preview Previous choice · Band")
        try requireVisible(previous, "prior set while new picks are being prepared")
        #if os(iOS)
        try requireVisible(button("Save for later · Previous choice · Band"), "bookmark before refresh")
        #endif
        XCTAssertTrue(button("Show new picks").waitForExistence(timeout: 25))
        XCTAssertTrue(previous.exists)
        #if os(iOS)
        XCTAssertFalse(button("Save for later · Previous choice · Band").exists)
        #endif
        XCTAssertFalse(button(external).exists)
        #if os(tvOS)
        try select("Show new picks")
        #else
        try tap("Show new picks")
        #endif
        try requireVisible(button(external), "listener switched to the fresh set")
        XCTAssertFalse(previous.exists)
        #if os(tvOS)
        XCUIRemote.shared.press(.menu)
        #else
        try tap("Back")
        #endif
        try requireVisible(button(list), "weekly shelf after checking for new picks")
    }

    private func checkByEar() throws {
        #if os(tvOS)
        try select("By ear")
        try requireVisible(button("Sunrise"), "initial sound match")
        try select("Listening clock")
        try requireVisible(button("Early light · 1"), "Clock mix on TV")
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Sunrise"), "Clock returns to the selected match")
        try select("Change song")
        try requireVisible(app.textFields["Song or artist"], "choose a library song")
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Sunrise"), "Menu returns to matches")
        XCTAssertTrue(button("Change song").hasFocus)
        try select("Browse radio")
        try requireVisible(button("Start station"), "preview the selected match radio")
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Browse radio"), "return to the selected match")
        let focus = expectation(for: NSPredicate(format: "hasFocus == true"), evaluatedWith: button("Browse radio"))
        wait(for: [focus], timeout: 5)
        XCUIRemote.shared.press(.menu)
        #else
        try tap("By ear")
        try tapSoundMatch("Sunset")
        try tap("Listening clock")
        try tap("Early light · 1")
        try requireVisible(button("Add to playlist"), "Explore without replacing playback")
        try tap("Back")
        try tap("Back")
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
        try tapSoundMatch("River road")
        try requireVisible(button("Quiet bay"), "matches for the new song")
        try tap("Back")
        #endif
        // Daily Mix is on a lazy shelf below This week. Bring it into the hierarchy
        // before asserting on the specific mix we are about to rotate.
        #if os(iOS)
        try revealShortcuts()
        #endif
        try requireVisible(button("By ear"), "return to Discover without playing")
        for _ in 0..<7 {
            if button("Morning").exists { break }
            #if os(tvOS)
            XCUIRemote.shared.press(.down)
            #else
            app.swipeUp()
            #endif
        }
        try requireVisible(button("Morning"), "Daily Mix on Discover")
    }

    private func rotateDisplayedMix() throws {
        try requireVisible(button("Morning"), "original Daily Mix")
        try setFixture("rotate-mix", body: "rotate")
    }

    private func setFixture(_ route: String, body: String) throws {
        let url = try XCTUnwrap(URL(string: "https://127.0.0.1:37230/dn/fixture/" + route))
        var request = URLRequest(url: url, timeoutInterval: 5)
        request.httpMethod = "POST"
        request.httpBody = Data(body.utf8)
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
        // Give a cold simulator time to initialize trust services. A timeout
        // here occurs before OtoHari has even launched.
        let probe = expectation(description: "Reach the isolated HTTPS fixture")
        let endpoint = try XCTUnwrap(URL(string: "https://127.0.0.1:37230/dn/fixture/evidence"))
        URLSession.shared.dataTask(with: URLRequest(url: endpoint, timeoutInterval: 45)) { _, response, error in
            XCTAssertNil(error)
            XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
            probe.fulfill()
        }.resume()
        wait(for: [probe], timeout: 50)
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
        if app.frame.width < 768 {
            XCTAssertGreaterThan(button("Settings").frame.midX, app.frame.minX + app.frame.width * 0.8,
                                 "Home settings should stay at the trailing edge")
        }
        try requireMenuGlyph()
        try tap("Settings")
        try checkIconColors()
        try tap("Back")
        try checkHomeResume()
        try checkPlaylistCreationSheet()
        try tap("Discover")
        try requireVisible(button("Settings"), "Discover settings")
        XCTAssertFalse(button("Play queue").exists, "The Discover header omits the queue action")
        try checkWeeklySamples()
        try checkDiscoverGenres()
        try revealShortcuts()
        try requireVisible(button("By ear"), "first shortcuts stay available")
        XCTAssertFalse(button("Weekly settings").exists)
        try tap("Show all · Shortcuts")
        try requireVisible(button("Show less · Shortcuts"), "expanded shortcut section")
        try revealShortcuts("Weekly settings")
        try requireVisible(button("Weekly settings"), "last shortcut after expansion")
        XCTAssertLessThanOrEqual(button("Weekly settings").frame.maxY, button("Discover").frame.minY)
        try tap("Show less · Shortcuts")
        try requireVisible(button("Show all · Shortcuts"), "shortcuts collapsed")
        XCTAssertFalse(button("Weekly settings").exists)
        try checkByEar()
        try rotateDisplayedMix()
        try tap("Morning")
        try tap("Pin to Home")
        #endif
        #if os(tvOS)
        let removeMixPin = button("Unpin")
        #else
        let removeMixPin = button("Unpin from Home")
        #endif
        try requireVisible(removeMixPin, "saved pin")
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
        // Move across the header before going down. Under Home, the remote
        // lands on the first full-width shelf and scrolls the pin tools away.
        try select("Arrange pins", toward: [.right, .right, .right, .right, .right, .down])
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
        try select("Morning", toward: [.left, .left, .left, .down])
        try requireVisible(removeMixPin, "reopened pinned mix")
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
        try requireVisible(removeMixPin, "reopened pinned mix")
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
        // The last editor returns to Discover. Navigate back to the pinned Home shelf.
        if !button("Arrange pins").exists { try select("Home", toward: [.up, .up, .up, .left, .left]) }
        try requireVisible(button("Arrange pins"), "Home pins after layout settings")
        try select("Morning", toward: [.left, .left, .left, .down])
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
        // The mix detail has a split player in place of the Home mini-player.
        // Check the time and song on both sides of the return to Home.
        let seek = button("Seek")
        try requireVisible(seek, "paused TV split player after enqueue")
        try requireVisible(button("Second signal"), "current song after enqueue")
        XCTAssertEqual(seek.value as? String, paused)
        XCTAssertFalse(button("Pause").exists)
        XCUIRemote.shared.press(.menu)
        try requireVisible(button("Morning"), "Home after enqueue")
        #else
        try checkDockSwipes(mini, paused: paused)
        try checkPlayerSwipes(mini, paused: paused)
        try checkRequestPaging(mini, paused: paused)
        try tap("Discover")
        try revealShortcuts()
        try tap("By ear")
        try tapSoundMatch("Sunset")
        try tap("Compare sound")
        try requireVisible(button("Hide comparison"), "expanded comparison")
        try tap("Browse radio")
        try requireVisible(button("Start station"), "preview sound radio")
        try requireVisible(button("Play this mix once"), "one-time playback")
        try tap("New radio mix")
        try requireVisible(app.staticTexts["Couldn’t refresh. Showing previous results."], "failed mix refresh")
        try requireVisible(button("More for First signal"), "keep previous mix")
        try tap("New radio mix")
        try requireVisible(button("More for Fresh signal"), "replace mix on retry")
        XCTAssertFalse(button("More for First signal").exists)
        XCTAssertEqual(mini.value as? String, paused)
        try tap("Back")
        try requireVisible(button("Hide comparison"), "comparison after browsing radio")
        try requireVisible(app.staticTexts["Warm synths"], "same radio seed")
        XCTAssertEqual(mini.value as? String, paused)
        mini.tap()
        try tap("Back to music")
        try requireVisible(button("Hide comparison"), "comparison after closing Now Playing")
        try requireVisible(app.staticTexts["Warm synths"], "same selected match")
        XCTAssertEqual(mini.value as? String, paused)
        try tap("Back")
        let station = button("Sundown")
        for _ in 0..<8 {
            if station.waitForExistence(timeout: 1), station.isHittable { break }
            app.swipeUp()
        }
        try requireVisible(station, "Discover station")
        station.tap()
        try requireVisible(button("Start station"), "station preview")
        try requireVisible(mini, "station mini-player")
        XCTAssertTrue(button("Discover").isSelected)
        mini.tap()
        try tap("Back to music")
        try requireVisible(button("View station queue"), "return to station preview")
        XCTAssertEqual(mini.value as? String, paused)
        XCTAssertTrue(mini.label.contains("Second signal"))
        XCTAssertFalse(button("Pause").exists)
        // Headers omit the Play queue action. Exercise the Library route.
        try tap("Library")
        try tap("Play queue")
        try requireVisible(button("Move track 2 · Second signal"), "queue drag handle before editing")
        let queueFirst = app.buttons["queue-play-0"]
        let queueSecond = app.buttons["queue-play-1"]
        try requireVisible(queueFirst, "first queue song")
        try requireVisible(queueSecond, "current queue song")
        XCTAssertEqual(queueFirst.value as? String, "Position 1")
        XCTAssertEqual(queueSecond.value as? String, "Now Playing · Position 2")
        XCTAssertTrue(queueSecond.isSelected)
        do {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let queueScroll = app.scrollViews["queue-scroll"]
            let autoplay = app.switches["queue-autoplay"]
            try requireVisible(queueScroll, "main queue above the dock")
            for _ in 0..<4 {
                if autoplay.waitForExistence(timeout: 1) && autoplay.isHittable { break }
                queueScroll.swipeDown()
            }
            XCTAssertTrue(autoplay.isHittable, "Autoplay remains reachable at the top of the queue")
            for _ in 0..<4 {
                if queueSecond.waitForExistence(timeout: 1) && queueSecond.isHittable { break }
                queueScroll.swipeUp()
            }
            XCTAssertTrue(queueSecond.isHittable, "notices and the dock must leave the final song reachable")
            XCTAssertTrue(queueSecond.isSelected)
        }
        try tap("Move track 2 · Second signal")
        try requireVisible(app.textFields["move-position"], "position editor")
        try tap("First")
        try requireVisible(button("Move to 1"), "preview the first slot before committing")
        try tap("Cancel")
        try requireVisible(queueSecond, "queue after canceling move")
        XCTAssertTrue(queueSecond.isSelected)
        XCTAssertEqual(queueSecond.value as? String, "Now Playing · Position 2")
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
        let close = app.buttons["queue-find-close"]
        try requireVisible(close, "dismiss without jumping")
        close.tap()
        try requireVisible(queueSecond, "queue after closing search")
        XCTAssertTrue(queueSecond.isSelected)
        try tap("Queue options")
        try tap("Find in queue")
        do {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            try requireVisible(search, "landscape queue search input")
            search.tap()
            search.typeText("Fresh")
            let result = app.buttons["queue-result-1"]
            let scroll = app.scrollViews["queue-find-scroll"]
            try requireVisible(scroll, "scrollable search and queue results")
            for _ in 0..<3 {
                if result.waitForExistence(timeout: 1) && result.isHittable { break }
                scroll.swipeUp()
            }
            try requireVisible(result, "first song by title")
            XCTAssertTrue(result.isHittable, "the keyboard must not trap queue results")
            XCTAssertEqual(result.value as? String, "Position 1")
            result.tap()
        }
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
        let queueSong = app.buttons["queue-play-1"]
        try requireVisible(queueSong, "TV queue current occurrence")
        XCTAssertTrue(queueSong.isSelected)
        XCTAssertEqual(queueSong.value as? String, "Now Playing · Position 2")
        let keys = ["expand", "lyrics", "rate", "shuffle", "repeatMode", "more"]
        var previous: CGRect?
        for key in keys {
            let control = app.buttons["split-player-" + key]
            try requireVisible(control, "split player " + key)
            XCTAssertTrue(app.frame.contains(control.frame))
            XCTAssertFalse(control.label.isEmpty)
            // Compare the 78-point circles and their 16-point gaps, not the
            // expanded focus frames that XCTest reports for tvOS buttons.
            let frame = control.frame
            print("TV split control", key, frame)
            XCTAssertGreaterThanOrEqual(frame.width, 78)
            XCTAssertGreaterThanOrEqual(frame.height, 78)
            if let previous {
                XCTAssertGreaterThanOrEqual(frame.midX - previous.midX, 93)
                XCTAssertEqual(frame.midY, previous.midY, accuracy: 2)
            }
            previous = frame
        }
        let expand = app.buttons["split-player-expand"]
        try select(expand.label)
        try requireVisible(button("Back to music"), "expanded TV player")
        let output = app.descendants(matching: .any).matching(identifier: "player-audio-output").firstMatch
        try requireVisible(output, "system audio output in the TV player")
        XCUIRemote.shared.press(.menu)
        let returned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            expand.exists && expand.hasFocus
        }, object: app)
        let restoredExpand = XCTWaiter.wait(for: [returned], timeout: 5) == .completed
        if !restoredExpand {
            // Distinguish a misplaced focus from controls unreachable by remote.
            print("Expand focus was not restored automatically")
            try moveFocus(to: expand.label)
        }
        // Confirm distinct remote targets as well as visual separation.
        for key in ["lyrics", "rate", "lyrics", "expand"].enumerated() {
            XCUIRemote.shared.press(key.offset < 2 ? .right : .left)
            let target = app.buttons["split-player-" + key.element]
            let reached = expectation(for: NSPredicate(format: "hasFocus == true"), evaluatedWith: target)
            wait(for: [reached], timeout: 5)
        }
        // Record the failure even when the remote can recover, but let the
        // remaining playback checks run once navigation has been reestablished.
        continueAfterFailure = true
        XCTAssertTrue(restoredExpand, "Expand should regain focus without additional remote presses")
        continueAfterFailure = false
        XCTAssertFalse(button("Pause").exists)
        #else
        mini.tap()
        // checkPhoneSettings saved the portrait starter with an unrelated Clock edit.
        // Verify the live control frames, not just the editor's sample or the saved JSON.
        let editedRail = app.descendants(matching: .any)["player-seek-rail"].firstMatch
        try requireVisible(editedRail, "seek bar after applying the edited portrait layout")
        XCTAssertGreaterThan(editedRail.frame.width, app.frame.width * 0.75, "Times should sit below the rail")
        XCTAssertFalse(button("Sleep timer").exists, "Sleep timer should not be hardcoded in the Now Playing header")
        let routeButtons = app.buttons.matching(identifier: "player-audio-output")
        try requireVisible(routeButtons.firstMatch, "intentional AirPlay tile")
        XCTAssertEqual(routeButtons.count, 1, "An extra header button would duplicate the chosen AirPlay tile")
        XCTAssertGreaterThan(routeButtons.firstMatch.frame.midY, editedRail.frame.midY, "AirPlay stays in the lower controls")
        if UIDevice.current.userInterfaceIdiom == .phone {
            let previous = XCUIDevice.shared.orientation
            defer { XCUIDevice.shared.orientation = previous }
            XCUIDevice.shared.orientation = .landscapeLeft
            let wide = expectation(for: NSPredicate { [self] _, _ in
                app.frame.width > app.frame.height && editedRail.exists && routeButtons.count == 0
            }, evaluatedWith: app)
            wait(for: [wide], timeout: 8)
            XCTAssertFalse(button("Sleep timer").exists, "the unedited landscape layout has no timer tile")
        }
        try requireVisible(routeButtons.firstMatch, "restore the edited portrait controls after rotation")
        let more = app.buttons["player-more-actions"]
        try requireVisible(more, "Now Playing actions")
        try checkPlayerVisualizer(more, rail: editedRail)
        more.tap()
        try checkPlayerAudio(more)
        more.tap()
        try tap("Mix")
        do {
            let scroll = app.scrollViews["player-menu-scroll"]
            try requireVisible(scroll, "Now Playing Mix panel")
            // Scroll within the sheet in small steps. A full swipe can skip a
            // mode or stop with only the bottom of its button showing.
            let upper = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.55, dy: 0.28))
            let lower = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.55, dy: 0.72))
            @MainActor func revealMixRow(_ item: XCUIElement, _ title: String) throws {
                for _ in 0..<10 {
                    let frame = item.exists ? item.frame : .zero
                    if !frame.isEmpty && item.isHittable && frame.minY >= scroll.frame.minY && frame.maxY <= scroll.frame.maxY { return }
                    if !frame.isEmpty && frame.minY < scroll.frame.minY {
                        upper.press(forDuration: 0.06, thenDragTo: lower)
                    } else {
                        lower.press(forDuration: 0.06, thenDragTo: upper)
                    }
                }
                XCTFail("Queue Mix row hidden: " + title)
                throw JourneyError.missing
            }
            // Inspect without selecting a mode. The queue must remain unchanged for radio.
            for (id, title) in [("off", "Off"), ("deepCuts", "Overlooked Tracks"), ("offlineLocal", "Offline Picks")] {
                let mode = app.buttons["queue-mix-" + id]
                try revealMixRow(mode, title)
                XCTAssertEqual(mode.label, title)
                XCTAssertGreaterThanOrEqual(mode.frame.height, 44)
            }
            let radio = button("Track radio")
            try revealMixRow(radio, "Track radio")
            radio.tap()
        }
        try requireVisible(button("Start radio queue"), "radio preview available")
        try requireVisible(button("Radio mode"), "radio pattern picker")
        try requireVisible(button("First signal"), "sound match from the current song")
        try tap("Back")
        try requireVisible(more, "back to the paused song")
        more.tap()
        try tap("Mix")
        try tap("Find similar tracks")
        let empty = app.staticTexts["No new library matches for this queue."]
        try requireVisible(empty, "both recommendations already in the queue")
        try tap("Refresh suggestions")
        try requireVisible(empty, "refresh still excludes both queued songs")
        try tap("Back")
        try requireVisible(more, "return after checking suggestions")
        XCTAssertFalse(button("Pause").exists)
        #endif
        // Only replace the queue after all assertions about the restored paused song.
        #if os(tvOS)
        try select("Discover")
        try select("By ear", toward: [.down])
        try select("Sunset")
        try select("Play")
        try requireVisible(button("Back to music"), "now playing the selected sound match")
        try requireVisible(button("Pause"), "playing the selected match")
        XCUIRemote.shared.press(.menu)
        let restoredPlay = expectation(for: NSPredicate { [self] _, _ in
            button("Play").hasFocus && !button("Back to music").exists
        }, evaluatedWith: app)
        wait(for: [restoredPlay], timeout: 5)
        #else
        try tap("Back to music")
        try tap("Discover")
        try revealShortcuts()
        try tap("Show all · Shortcuts")
        try revealShortcuts("Weekly settings")
        try checkAbovePlayer(button("Weekly settings"), "last Discover shortcut", swipes: 3)
        try revealShortcuts("Show less · Shortcuts")
        try tap("Show less · Shortcuts")
        try revealShortcuts()
        try tap("By ear")
        try tapSoundMatch("Sunset")
        let matchPlay = app.buttons["by-ear-play"].firstMatch
        try requireVisible(matchPlay, "selected match Play button")
        matchPlay.tap()
        try requireVisible(button("Pause"), "playing the selected match")
        try tap("Back to music")
        try requireVisible(mini, "mini-player after playing a match")
        XCTAssertTrue(mini.label.contains("Sunset"))
        #endif
        try requireVisible(app.staticTexts["Warm synths"], "selected match retained after playing")
        #if os(tvOS)
        XCUIRemote.shared.press(.menu)
        try select("Sundown", toward: [.down])
        try select("Start station")
        try requireVisible(button("Back to music"), "station opens Now Playing")
        XCUIRemote.shared.press(.menu)
        let stationReturn = expectation(for: NSPredicate(format: "hasFocus == true"),
                                        evaluatedWith: button("Start station"))
        wait(for: [stationReturn], timeout: 5)
        #else
        try tap("Back")
        for _ in 0..<8 {
            if station.waitForExistence(timeout: 1), station.isHittable { break }
            app.swipeUp()
        }
        try tap("Sundown")
        try tap("Start station")
        try tap("Back to music")
        try requireVisible(button("View station queue"), "back to the playing station")
        XCTAssertTrue(button("Discover").isSelected)
        try requireVisible(mini, "station remains in the mini-player")
        try tap("Back")
        try tap("Search")
        let linkField = app.textFields["Search"]
        try requireVisible(linkField, "song link field")
        linkField.tap()
        linkField.typeText("https://music.apple.com/jp/song/407\n")
        try tap("Look up")
        let songPlay = app.buttons["catalog-play-0"]
        try requireVisible(songPlay, "play a matched song")
        songPlay.tap()
        try tap("Back to music")
        try requireVisible(app.staticTexts["Song matches"], "approved results after playback")
        try requireVisible(songPlay, "same playable song after returning")
        try requireVisible(mini, "mini-player on the catalog page")
        try checkAbovePlayer(songPlay, "catalog playback action", swipes: 3)
        mini.tap()
        try tap("Back to music")
        try requireVisible(songPlay, "return to the same results from the mini-player")
        try tap("Back")
        try requireVisible(linkField, "search after closing song results")
        try tap("Home")
        try checkOfflineSwitch()
        #endif
        XCTAssertEqual(app.state, .runningForeground)
        #else
        throw XCTSkip("Run with the simulator listening fixture")
        #endif
    }
}
