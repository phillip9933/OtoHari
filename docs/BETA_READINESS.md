# OtoHari 2.1 beta checklist

Start each block at the repository root on the indicated branch. Use Node.js from `.github/node-version` and Python 3.11+. Skip legacy instructions involving pnpm, Capacitor sync or the Gradle `:app` module.

These checks require no distribution credentials. Keep release keys, provisioning profiles and store tokens out of the checkout. Leave existing releases, tags and store submissions untouched.

## Android and Android TV

Use `development/2.1-android` with JDK 21, Android SDK 36 and NDK `28.2.13676358`.

```sh
(cd mobile && node scripts/check-design.mjs)
cd mobile/android
./gradlew :core:test :playback:testDebugUnitTest :phone:assembleDebugAndroidTest
./gradlew -Potohari.direct=true :phone:testDirectReleaseUnitTest :listening:testDebugUnitTest :phone:assembleDirectRelease
./gradlew -Potohari.play=true :phone:assemblePlayRelease
./gradlew -Potohari.tvOnly=true :tv:assembleRelease
```

Keep Direct and Play in separate Gradle invocations. Omit `otohari.playVersionCode` for a rehearsal. Check the app updater is available only in Direct.

## iPhone, iPad and Apple TV

Use `development/2.1-apple`. Run the Node and Python checks on Linux or macOS. For Swift and app builds use a Mac with Xcode 26+ and the iOS and tvOS SDKs.

```sh
(cd mobile && node scripts/check-design.mjs)
node mobile/ios/SimulatorTests/verify-projects.mjs
node mobile/ios/OtoHariNative/verify-widget.mjs
python3 -m unittest discover -s mobile/scripts -p 'test_simulator_listening.py'
python3 -m unittest discover -s mobile/ios/OtoHariNative -p 'test_verify_signed.py'
swift test --package-path mobile/ios/OtoHariCore
cd mobile/ios
xcodebuild -project OtoHariNative/OtoHariNative.xcodeproj -scheme OtoHariNativeWidgets -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
xcodebuild -project OtoHariTV/OtoHariTV.xcodeproj -scheme OtoHariTV -configuration Release -destination 'generic/platform=tvOS' CODE_SIGNING_ALLOWED=NO build
```

For iOS and tvOS simulator journeys, follow the `journeys` job in `.github/workflows/native-apple.yml`. The Python tests check the harness and signing rules.

## Before inviting external testers

- [ ] Record the tested commits, devices, OS versions and results. Review both native CI workflows and the design checks.
- [ ] Use approved preview installs for 2–3 days of listening on Wi-Fi, cellular and offline. Exercise sign-in, relaunch, playback, seeking, fades, downloads and reconnection.
- [ ] With music playing, check both visualizer collections, long-press switching, pause and resume, and returning to artwork. Verify the player controls stay in place.
- [ ] On a connected Android Auto head unit, open Playlists, Pinned, Library and Discover. Verify folder icons and real covers including a custom playlist, compare Recently played and Now Playing, then repeat with artwork off and downloaded music only. Reopen Pinned after reconnecting.
- [ ] Complete the physical-device checks in `docs/RELEASE_METHODOLOGY.md`. Resolve critical crashes, dropouts and offline regressions before promotion.
