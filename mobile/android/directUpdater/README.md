# Direct phone updates

Only the Android Direct flavor builds this module. The phone and tablet package uses the existing Android channel, app ID, update settings and signing policy. The Android TV release page and Google Play path remain separate.

The 1.0.0 upstream feed requires exactly one APK in a release. This module uses the pinned archive verified by [the bundle check](../gradle/android-updater.gradle) and builds its Android library from source. The only source change is a checked substitution in AndroidUpdateFeed.kt. It counts files matching the configured phone APK name, requires the single match to have the exact expected spelling, and requires a SHA-256 digest when there are multiple APKs. All original URL, size, version, package, SDK, signature, debug and installation checks still apply. The upstream manifest, file provider, worker and license ship with the library.

Keep distributing one phone APK and a TV ZIP until older clients have upgraded. Android Direct 2.1 beta 1 and earlier skip an otherwise valid release when another APK is attached.

When upgrading the library, check upstream multi-APK behavior first. Prefer the published artifact as soon as it handles these cases. Otherwise recheck the upstream dependencies, manifest and generated source difference before updating the hashes. Run the Direct tests from mobile/android.

```sh
./gradlew -Potohari.direct=true :phone:testDirectReleaseUnitTest --tests '*DirectFeedTest' --tests '*DirectUpdatesTest' --tests '*UpdateScreenTest'
```
