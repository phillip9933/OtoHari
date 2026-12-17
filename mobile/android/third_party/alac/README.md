# Android Apple Lossless decoding

OtoHari ships Media3 1.8.0's FFmpeg audio renderer. It uses Android's
platform decoders first and enables only ALAC in FFmpeg. Media3 still
handles the M4A container, seeking, and audio output.

The Java files and JNI wrapper come from [AndroidX Media3
1.8.0](https://github.com/androidx/media/tree/1.8.0/libraries/decoder_ffmpeg/src/main).
The decoder class explicitly opts in to Media3's unstable API for lint.
The renderer reuses its decoder only when the ALAC configuration, per-stream
sound data and metadata match and neither format needs encoder trimming.
New occurrences rebind gain and fade state through Media3’s normal
decoder initialization and trimming. The library advertises only ALAC to match the build. Keep these sources
in sync with the Media3 dependency in `app/build.gradle`.

Gradle runs `build.sh` with Android NDK 28.2.13676358 on Linux or macOS.
The script downloads the [FFmpeg 9.1 source release](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz),
checks its pinned SHA-256, and builds the dynamic codec libraries for
ARM and x86 (32- and 64-bit). The exact archive can also be placed in
`app/build/intermediates/alac/ffmpeg-9.1.tar.xz` for an offline build.
The first build needs Bash, make, tar with xz support, and curl.

Use the same NDK to build replacement libraries.

```sh
bash build.sh /path/to/android/ndk/28.2.13676358 /path/to/work /path/to/output
```

The script shows the FFmpeg configuration. Compatible replacement
libraries can be packed into a rebuilt APK under `lib/<abi>/`. An APK
with replaced libraries can be signed and installed with your own
Android signing key. License texts and the corresponding source link
are included in the APK under `assets/licenses/alac/`.
