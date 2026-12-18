# OtoHari for Android phones · 2.0.0-beta.12

The GitHub beta is a native Kotlin and Compose phone app. The direct build can update the GitHub 1.8 package. The legacy app directory in this tag is retained for reference. This standalone phone snapshot builds without the Capacitor project.

Use JDK 21, Android SDK 36, NDK 28.2.13676358 and a Linux or macOS build host. Set ANDROID_HOME and run from mobile/android.

```sh
./gradlew --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx5g -XX:MaxMetaspaceSize=1g' -Potohari.native=true -Potohari.direct=true :phone:testDirectReleaseUnitTest :phone:lintDirectRelease :phone:assembleDirectRelease
```

The unsigned APK is in phone/build/outputs/apk/direct/release. Use your own key for a clean test install. Only an APK signed with the existing installation key can update an installed copy. To build the separate preview, omit the direct flag and run :phone:assembleDebug instead.

The [ALAC build script](third_party/alac/build.sh) downloads and verifies the FFmpeg 9.1 source before compiling the shared libraries. The [updater](third_party/android-updater/) includes the pinned library, source and licenses. See the [license](../../LICENSE) and [notices](../../NOTICE.md).

For the optional ART check on a disposable emulator, run the script from mobile/android with the mapping from the identical release build.

```sh
python3 ../scripts/verify-native-art.py "$APK" --emulator "$SERIAL" --direct-updates --player --mapping phone/build/outputs/mapping/directRelease/mapping.txt
```

## Google Play closed testing

To build the unsigned Play bundle for this beta, run from mobile/android with JDK 21.

```sh
./gradlew --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx5g -XX:MaxMetaspaceSize=1g' -Potohari.native=true -Potohari.play=true -Potohari.playVersionCode=66 :phone:testPlayReleaseUnitTest :phone:lintPlayRelease :phone:bundlePlayRelease
```

The Play app uses the original package and the 1.8 import reader. It includes the Play privacy policy and excludes the direct APK updater. Omitting the Play version code builds a separate preview that cannot update an existing Play installation. Google Play signs installations distributed through its testing track.
