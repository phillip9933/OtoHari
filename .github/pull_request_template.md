## Summary
<!-- Briefly explain what changed and why. -->

## Platform(s)
- [ ] Android Phone / Tablet / Auto
- [ ] Android TV
- [ ] Wear OS
- [ ] iOS / iPadOS / CarPlay
- [ ] Apple TV (tvOS)
- [ ] Apple Watch (watchOS)

## Verification Checklist
- [ ] Reviewed against [DESIGN.md](DESIGN.md) and ran `cd mobile && node scripts/check-design.mjs`
- [ ] Added or updated unit / UI tests
- [ ] Android: `./gradlew :core:test :playback:testDebugUnitTest :phone:testDebugUnitTest :listening:compileDebugKotlin :phone:compileDebugKotlin` (plus `-Potohari.tvOnly=true :tv:compileDebugKotlin` / `-Potohari.wearOnly=true :wear:compileDebugKotlin` as applicable)
- [ ] Apple: `verify-widget.mjs`, `verify-projects.mjs`, Python checks, and `swift test --package-path mobile/ios/OtoHariCore` on macOS
- [ ] Confirmed no signing keys, credentials, or unrelated files are included
