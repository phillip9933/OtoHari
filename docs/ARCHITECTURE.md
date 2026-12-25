# OtoHari 2.1 Architecture Overview

OtoHari is a pure-native client suite for [DroppedNeedle](https://github.com/phillip9933/DroppedNeedle) v3 servers spanning **Android / Android TV / Android Auto / Wear OS** and **iOS / iPadOS / tvOS / CarPlay / watchOS**.

---

## 1. Layered Module Architecture

Both platforms mirror the same four-layer boundary so domain logic, offline rules, and visual layouts stay aligned 1:1:

| Layer | Android (`mobile/android/`) | Apple (`mobile/ios/OtoHariCore/Sources/`) | Responsibility |
| :--- | :--- | :--- | :--- |
| **Core** | `:core` | `OtoHariCore` (+ `LayoutCompression`) | Pure domain models, DroppedNeedle v3 API client, Dual LAN/WAN `ServerRoute` failover, offline search/queue/policy, `PlayerGrid` layout schema, `Visualizer` (20 audio-reactive modes), `ArtistLayout`, `GuestDJMode`, `TrackCredits`, `WearCompanion`. Zero UI framework dependencies. |
| **Home** | `:home` | `OtoHariHome` | Home, Library, and Discover board models, pinned sections, saved filters, and layout editors. |
| **Playback** | `:playback` | `OtoHariPlayback` (+ `OtoHariDSP`) | Media3/ExoPlayer (`LibraryPlayer`, `LibraryPlayerQueue`, `LibraryPlayerSessions`) and AVFoundation/CoreAudio (`LibraryPlayer`, `LibraryPlayerQueue`, `LibraryPlayerTransitions`), Smart Fades edge analysis, DSP chain (Crossfeed, Mono, Balance, ReplayGain Preamp, Soft-Knee Limiter, Silence Skipping, Android USB DAC Exclusive mode), waveform decoding, offline playback cache (`SavedMusic`), `LiveActivityState`, `OtoHariIntentBridge`, `CarPlayActions`, `WatchCompanion`. |
| **Listening UI** | `:listening` | `OtoHariListening` | Jetpack Compose & SwiftUI screens (`Library`, `LibraryState`/`LibraryRoutes`, `LibraryShelves`, `LibraryChrome`/`LibrarySearch`, `LibraryOverlays`/`LibraryActions`), Caldera-inspired TV stage, `TabletNavigation`, `PlayerVisual` + `PlayerVisualVibes`, `GridEditor`, `SignalPath`, `BookletViewer`, `DownloadBadge` / `DownloadRingBadge`, CarPlay/Auto & Tasker/Wear bridges. |
| **App Hosts** | `:phone`, `:tv`, `:wear` | `OtoHariNative` (+ Widget/Live Activity/Share), `OtoHariTV`, `OtoHariWatch` | Thin platform entrypoints, manifests/entitlements, ActivityKit/WidgetKit extensions, App Intents / Tasker broadcast receivers, and watch companions. |

---

## 2. Key Cross-Platform Flows

- **Dual Server URL (`ServerRoute`):** Maintains separate LAN and WAN profiles (with per-route quality/proxy/Cloudflare Access rules) under a single canonical `offlineScope` so downloads, playback cache, and pending feedback survive seamless Wi-Fi ↔ cellular switching.
- **Offline-First & Playback Cache:** `SavedMusic` initializes fresh installs with a 2 GiB LRU playback cache (`DownloadPolicy.freshInstallDefault`) while keeping manual/automatic downloads untouched. Offline search, ad-hoc queue building, and `GuestDJMode.OfflineLocal` operate with zero network round-trips.
- **Smart Fades & Signal Path:** Edge analysis begins immediately after track start (targeting transition plans within 5–10s), caches analyzed edges, and exposes every audio stage (Source → DSP → Smart Fade → Output) as interactive Signal Path detail popups.
- **Navigation & Gestures:** Follows native platform HIG—`NavigationStack` + `.sheet` (iOS) and Material 3 `ModalBottomSheet` + `BackHandler` (Android)—while keeping dock-order section swiping, MiniPlayer swipe-up, and `trackSwipe` left/right song skip intact.
- **Ecosystem Integrations:** Lock Screen / Dynamic Island / StandBy Live Activities (`ActivityKit`), Siri Shortcuts / App Intents (`OtoHariIntentBridge`), Android Tasker Intent API (`docs/TASKER_API.md`), CarPlay & Android Auto quick actions (Favorite, Star Rating, Radio/Offline DJ), and Apple Watch (`OtoHariWatch`) / Wear OS (`:wear`) companions.
