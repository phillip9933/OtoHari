# OtoHari Watch Companion

Apple Watch companion UI and `WatchConnectivity` client built on top of OtoHari's shared playback bridge (`OtoHariPlayback/WatchCompanion.swift`).

## Architecture

- **iPhone bridge (`OtoHariPlayback/WatchCompanion.swift`)**
  - Portable `Foundation`-only models & codec (`WatchPlaybackSnapshot`, `WatchQueueItem`, `WatchCommand`, `WatchCommandKind`, `WatchPayloadCodec`, `WatchCommandExecutor`, `WatchCommandDispatcher`).
  - `PhoneWatchSessionBridge` (`#if os(iOS) && canImport(WatchConnectivity) && canImport(AVFoundation)`), started from `OtoHariNative.swift`, observes `LibraryPlayer` via `OtoHariIntentBridge`, pushes throttled `WatchPlaybackSnapshot` application contexts (bounded to 25 queue items), and executes incoming Watch commands (`playPause`, `next`, `previous`, `toggleFavorite`, `setRating`, `startRadio`, `setGuestDJ`, `jumpToQueueIndex`, `requestSync`).
- **watchOS companion (`mobile/ios/OtoHariWatch/`)**
  - `WatchSessionStore.swift`: `WCSessionDelegate` client, optimistic local updates, and OtoHari Dark palette (`#090e0b` canvas, `#b8ef64` accent).
  - `WatchNowPlayingView.swift`: Now Playing card with live progress `TimelineView`, transport controls, Favorite toggle, 1–5 Star Rating sheet, and Radio/Guest DJ sheet.
  - `WatchQueueView.swift`: Up Next list with tap-to-jump queue selection.
  - `WatchLibraryView.swift`: Offline Mix (`offlineLocal`), Track Radio, Guest DJ modes, and iPhone bridge status/sync.
  - `OtoHariWatchApp.swift`: watchOS `@main` entry point (`#if os(watchOS)`).

## Adding the Xcode watchOS Target

The existing `OtoHariNative.xcodeproj` and SwiftPM `Package.swift` intentionally keep iOS/tvOS targets isolated until watchOS signing assets are configured. To enable the watchOS companion build in Xcode on macOS:

1. Open `mobile/ios/OtoHariNative/OtoHariNative.xcodeproj` in Xcode.
2. Choose **File → New → Target… → watchOS → App** and name it `OtoHariWatch` (`WKCompanionAppBundleIdentifier` set to `$(PRODUCT_BUNDLE_IDENTIFIER)` of the host iOS app, e.g. `app.otohari.phone.watchkitapp`).
3. Add all `.swift` files under `mobile/ios/OtoHariWatch/` to the `OtoHariWatch` target's **Compile Sources**.
4. Either:
   - Add `mobile/ios/OtoHariCore/Sources/OtoHariPlayback/WatchCompanion.swift` directly to the `OtoHariWatch` target's **Compile Sources** (its portable types import `Foundation` only), **or**
   - Add `.watchOS(.v9)` to `mobile/ios/OtoHariCore/Package.swift` and link the `OtoHariPlayback` library product to `OtoHariWatch`.
5. Ensure **Embed Watch Content** is enabled on the `OtoHariNative` / `OtoHariNativeWidgets` host target and configure signing & bundle identifiers for distribution.
