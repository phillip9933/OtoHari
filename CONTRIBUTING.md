# Contributing to OtoHari

Thank you for your interest in contributing to OtoHari! As of **2.1**, OtoHari is a pure-native client codebase (Kotlin + Jetpack Compose + Media3 on Android/Android TV, Swift + SwiftUI + AVFoundation on iOS/iPadOS/tvOS) with all legacy 1.8 WebView/Capacitor code removed.

## Repository Layout

```text
OtoHari/
├── DESIGN.md                      # Shared design language, control limits & theme rules
├── design/                        # Interactive theme gallery & design specs
├── docs/
│   ├── ARCHITECTURE.md            # Layered native architecture & cross-platform flows
│   ├── BRANCH_CLEANUP_PLAN.md     # Audited branch/worktree housekeeping checklist
│   ├── RELEASE_METHODOLOGY.md     # Release tracks, soak periods & promotion gates
│   └── TASKER_API.md              # Android Tasker broadcast & automation API
└── mobile/
    ├── brand/                     # Canonical SVG brand marks & shared graphic assets
    ├── scripts/                   # Zero-dependency design & release verification scripts
    ├── android/                   # Android Phone, Tablet, Auto, TV & Wear OS (Gradle / Kotlin)
    │   ├── core/                  # Pure Kotlin domain models, DN v3 API client & offline logic
    │   ├── home/                  # Home/Discover layout editors & pins
    │   ├── playback/              # Media3 playback engine, DSP, Smart Fades, waveforms & cache
    │   ├── listening/             # Jetpack Compose UI screens & Robolectric UI journey tests
    │   ├── phone/                 # Android phone/tablet app shell (Direct & Play variants)
    │   ├── tv/                    # Android TV app shell
    │   ├── wear/                  # Wear OS companion app (opt-in via -Potohari.wearOnly=true)
    │   ├── shared/                # Shared playback/phone audio & MediaSession helpers
    │   └── third_party/           # Vendored ALAC decoder & Android updater
    └── ios/                       # iPhone, iPad, CarPlay, Apple TV & Apple Watch (SwiftPM / Xcode)
        ├── OtoHariCore/           # Swift package: OtoHariCore, OtoHariHome, OtoHariPlayback, OtoHariListening, OtoHariDSP
        ├── OtoHariNative/         # iOS/iPadOS app, CarPlay, Live Activities, NowPlayingWidget & ShareSong
        ├── OtoHariTV/             # tvOS app target
        ├── OtoHariWatch/          # watchOS companion SwiftUI app & WatchConnectivity store
        └── SimulatorTests/        # Xcode project verifier & simulator journey tests
```

## Prerequisites

- **Shared checks:** Node.js 22+ and Python 3.11+ (no `npm install` or `pnpm` required).
- **Android:** JDK 21, Android SDK, and Android NDK `28.2.13676358` (for the ALAC decoder).
- **Apple:** macOS with Xcode 26+ (iOS 16+ / tvOS 16+ SDKs).

## Running Checks & Tests

### Design & Brand Checks (Both Platforms)
```bash
cd mobile
node scripts/check-design.mjs
```

### Android
```bash
cd mobile/android
./gradlew :core:test :playback:testDebugUnitTest :listening:testDebugUnitTest
./gradlew -Potohari.direct=true :phone:testDirectReleaseUnitTest :phone:assembleDirectRelease
./gradlew -Potohari.play=true :phone:assemblePlayRelease
./gradlew -Potohari.tvOnly=true :tv:assembleRelease
./gradlew -Potohari.wearOnly=true :wear:compileDebugKotlin
```

### Apple (iOS / iPadOS / tvOS)
```bash
# Cross-platform project & script checks (Linux or macOS)
node mobile/ios/OtoHariNative/verify-widget.mjs
node mobile/ios/SimulatorTests/verify-projects.mjs
python3 -m unittest discover -s mobile/ios/OtoHariNative -p 'test_verify_signed.py'
python3 -m unittest discover -s mobile/scripts -p 'test_simulator_listening.py'

# Swift tests & builds (macOS / Xcode)
swift test --package-path mobile/ios/OtoHariCore
```

## Design & API Guidelines

1. **Read [DESIGN.md](DESIGN.md) before changing UI.** Reuse established control roles (`PrimaryButton` / `.listeningPrimary()`, `SecondaryButton` / `.listeningSecondary()`, theme palette tokens) and keep Android and Apple behavior aligned.
2. **DroppedNeedle (DN) v3 API compatibility:** Check account scope, stable IDs, older-server fallbacks, and offline behavior before modifying server-backed features. Keep physical Now Playing layouts device-specific unless the user opts into a shared setting.
3. **Keep components focused:** Prefer small, single-responsibility files and extract helpers rather than growing monolithic view or controller files.
4. **Commits & PRs:**
   - Use [Conventional Commits](https://www.conventionalcommits.org/) (`feat(android): ...`, `fix(ios): ...`, `refactor(core): ...`) and explain *why* in the commit body.
   - Include unit or UI tests covering the new behavior or regression fix.
   - Never commit signing keys, provisioning profiles, or personal server credentials.
